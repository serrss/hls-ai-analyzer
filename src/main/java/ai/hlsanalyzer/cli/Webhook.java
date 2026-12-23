package ai.hlsanalyzer.cli;

import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import ai.hlsanalyzer.report.JsonRenderer;
import ai.hlsanalyzer.security.Secrets;
import ai.hlsanalyzer.validate.Severity;
import ai.hlsanalyzer.watch.WatchListener;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Sends the problems that {@code --watch} sees to the address of {@code --webhook}, and when they are over. Slack and Discord
 * get a message, everything else the JSON of {@code --events}. This happens in the background, so that a slow server doesn't
 * delay the watch. The address is a secret: whoever has it can write there, so it is in no message.
 */
final class Webhook implements AutoCloseable {

  /** Who gets the messages. */
  enum Kind { JSON, SLACK, DISCORD }

  private record Message(String stream, WatchEvent event) {}

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration TIMEOUT = Duration.ofSeconds(10);
  /** Messages that wait. When there are more, something is so wrong that the first ones say enough. */
  private static final int MAX_WAITING = 200;
  /** Events in one chat message. Discord takes 2000 characters. */
  private static final int MAX_LINES = 5;
  private static final int MAX_LINE = 350;
  private static final int TRIES = 3;
  private static final Message END = new Message(null, null);

  private final URI address;
  private final Kind kind;
  private final Consumer<String> problem;
  private final long pauseMillis;
  private final Duration goodbye;
  private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
  private final BlockingQueue<Message> waiting = new ArrayBlockingQueue<>(MAX_WAITING + 1);
  private final Thread sender;
  private int dropped;
  private int failed;

  Webhook(URI address, Consumer<String> problem) {
    this(address, kind(address), problem, 1000, Duration.ofSeconds(15));
  }

  /**
   * @param problem     gets told when a message can't be delivered
   * @param pauseMillis before a second try; longer before the third
   * @param goodbye     how long to wait at the end for what is still on its way
   */
  Webhook(URI address, Kind kind, Consumer<String> problem, long pauseMillis, Duration goodbye) {
    this.address = address;
    this.kind = kind;
    this.problem = problem;
    this.pauseMillis = pauseMillis;
    this.goodbye = goodbye;
    this.sender = new Thread(this::run, "webhook");
    sender.setDaemon(true);
    sender.start();
  }

  /**
   * The address in the option: a URL, or {@code env:NAME} for one that shouldn't be in the list of processes.
   *
   * @throws IllegalArgumentException with a message for the user, which doesn't have the address
   */
  static URI address(String option, java.util.function.UnaryOperator<String> environment) {
    String text = option;
    if (option.startsWith("env:")) {
      text = environment.apply(option.substring(4));
      if (text == null || text.isBlank()) {
        throw new IllegalArgumentException("the environment variable " + option.substring(4) + " is not set");
      }
    }
    URI uri;
    try {
      uri = URI.create(text.strip());
    } catch (IllegalArgumentException e) {
      uri = null; // its message has the address
    }
    if (uri == null || uri.getHost() == null || uri.getPort() == 0 || uri.getPort() > 65_535 || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
      throw new IllegalArgumentException("expects an http or https address, or env:NAME");
    }
    return uri;
  }

  static Kind kind(URI address) {
    String host = address.getHost().toLowerCase(Locale.ROOT);
    String path = String.valueOf(address.getPath());
    return host.equals("hooks.slack.com") || host.equals("hooks.slack-gov.com") ? Kind.SLACK
        : (host.equals("discord.com") || host.equals("discordapp.com")) && path.startsWith("/api/webhooks/") ? Kind.DISCORD : Kind.JSON;
  }

  /** Hints aren't worth waking anybody up, so only warnings and errors are sent. */
  WatchListener of(String stream) {
    return e -> {
      if (e.severity() != Severity.INFO) {
        synchronized (this) {
          if (waiting.size() >= MAX_WAITING || !waiting.offer(new Message(stream == null ? null : Secrets.redact(stream), e.redacted()))) {
            dropped++;
          }
        }
      }
    };
  }

  private void run() {
    try {
      while (true) {
        List<Message> some = new ArrayList<>(List.of(waiting.take()));
        if (kind != Kind.JSON) {
          waiting.drainTo(some, MAX_LINES - 1);
        }
        boolean end = some.remove(END);
        if (!some.isEmpty()) {
          send(body(some), some.size());
        }
        if (end) {
          return;
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void send(String body, int events) throws InterruptedException {
    String why = null;
    for (int i = 0; i < TRIES; i++) {
      if (i > 0) {
        Thread.sleep(pauseMillis * (i == 1 ? 1 : 4));
      }
      CompletableFuture<HttpResponse<Void>> answer = null;
      try {
        answer = client.sendAsync(HttpRequest.newBuilder(address).timeout(TIMEOUT).header("Content-Type", "application/json")
            .header("User-Agent", "hls-analyzer").POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.discarding());
        HttpResponse<Void> r = answer.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS); // the timeout of the request ends with the headers
        if (r.statusCode() / 100 == 2) {
          return;
        }
        why = "HTTP " + r.statusCode();
        if (r.statusCode() != 429 && r.statusCode() < 500) {
          break; // it won't get better
        }
      } catch (ExecutionException e) {
        why = "the server can't be reached"; // the message of the exception may have the address
      } catch (TimeoutException e) {
        why = "the server took too long to answer";
      } catch (IllegalArgumentException e) {
        why = "the address can't be used";
        break;
      } finally {
        if (answer != null) {
          answer.cancel(true);
        }
      }
    }
    failed += events;
    if (failed == events) {
      problem.accept("--webhook: a message was not delivered: " + why);
    }
  }

  private String body(List<Message> some) {
    if (kind == Kind.JSON) {
      return JsonRenderer.line(some.get(0).stream(), some.get(0).event());
    }
    StringBuilder text = new StringBuilder();
    for (Message m : some) {
      String line = line(m);
      text.append(text.isEmpty() ? "" : "\n").append(line.length() <= MAX_LINE ? line : line.substring(0, MAX_LINE - 3) + "...");
    }
    ObjectNode out = JSON.createObjectNode();
    if (kind == Kind.SLACK) {
      // A playlist must not be able to call the whole channel or to hide a link.
      return out.put("text", text.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).toString();
    }
    out.put("content", text.toString()).putObject("allowed_mentions").putArray("parse");
    return out.toString();
  }

  private static String line(Message m) {
    WatchEvent e = m.event();
    return (e.over() ? "Over: " : e.severity() == Severity.ERROR ? "Error: " : "Warning: ") + e.code() + (m.stream() == null ? "" : " in " + m.stream()) + ", "
        + e.playlist() + ". " + e.message().replaceAll("\\s+", " ");
  }

  /** Waits for the last messages, but not forever. */
  @Override
  public void close() {
    if (!waiting.offer(END)) {
      sender.interrupt();
    }
    try {
      sender.join(goodbye.toMillis());
      if (sender.isAlive()) {
        sender.interrupt();
        problem.accept("--webhook: " + waiting.size() + " message(s) were not delivered in time");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    if (dropped > 0) {
      problem.accept("--webhook: " + dropped + " message(s) were left out, because too many came at once");
    }
    if (failed > 1) {
      problem.accept("--webhook: " + failed + " messages were not delivered");
    }
  }
}
