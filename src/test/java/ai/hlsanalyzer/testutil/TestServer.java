package ai.hlsanalyzer.testutil;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A loopback-only HTTP server for hermetic tests: binds 127.0.0.1 on an ephemeral port, routes by
 * exact path, and records every request it receives.
 */
public final class TestServer implements AutoCloseable {

  /** One request as the server saw it. */
  public record Request(String method, String path, String query, Map<String, List<String>> headers, String body) {
    public String header(String name) {
      for (Map.Entry<String, List<String>> e : headers.entrySet()) {
        if (e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) {
          return e.getValue().get(0);
        }
      }
      return null;
    }
  }

  /** Writes a response for one exchange. */
  @FunctionalInterface
  public interface Handler {
    void handle(HttpExchange exchange) throws IOException;
  }

  private final HttpServer server;
  private final ExecutorService executor;
  private final Map<String, Handler> routes = new ConcurrentHashMap<>();
  private final List<Request> requests = new CopyOnWriteArrayList<>();
  private final CountDownLatch release = new CountDownLatch(1);

  private TestServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    executor = Executors.newCachedThreadPool(r -> {
      Thread t = new Thread(r, "test-http-server");
      t.setDaemon(true);
      return t;
    });
    server.setExecutor(executor);
    server.createContext("/", this::dispatch);
    server.start();
  }

  public static TestServer start() throws IOException {
    return new TestServer();
  }

  private void dispatch(HttpExchange ex) throws IOException {
    try (ex) {
      byte[] body;
      try (InputStream in = ex.getRequestBody()) {
        body = in.readAllBytes();
      }
      Map<String, List<String>> headers = new java.util.LinkedHashMap<>();
      ex.getRequestHeaders().forEach((k, v) -> headers.put(k, List.copyOf(v)));
      requests.add(new Request(ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestURI().getRawQuery(),
          headers, new String(body, StandardCharsets.UTF_8)));
      Handler h = routes.get(ex.getRequestURI().getPath());
      if (h == null) {
        send(ex, 404, "text/plain", "not found".getBytes(StandardCharsets.UTF_8));
      } else {
        h.handle(ex);
      }
    } catch (IOException e) {
      // client went away (e.g. a truncated read); nothing to do
    }
  }

  public TestServer route(String path, Handler handler) {
    routes.put(path, handler);
    return this;
  }

  /** Serves {@code body} as an HLS playlist. */
  public TestServer playlist(String path, String body) {
    return route(path, text(200, "application/vnd.apple.mpegurl", body));
  }

  public int port() {
    return server.getAddress().getPort();
  }

  public String base() {
    return "http://127.0.0.1:" + port();
  }

  public URI uri(String path) {
    return URI.create(base() + path);
  }

  public List<Request> requests() {
    return new ArrayList<>(requests);
  }

  public List<Request> requests(String path) {
    return requests.stream().filter(r -> r.path().equals(path)).toList();
  }

  /** A handler that blocks until the server is closed; for timeout tests. */
  public Handler hang() {
    return ex -> {
      try {
        release.await(30, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      send(ex, 200, "text/plain", "late".getBytes(StandardCharsets.UTF_8));
    };
  }

  @Override
  public void close() {
    release.countDown();
    server.stop(0);
    executor.shutdownNow();
  }

  // ------------------------------------------------------------------ handler helpers

  public static Handler text(int status, String contentType, String body) {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    return ex -> send(ex, status, contentType, bytes);
  }

  /** Serves bytes; honours a {@code Range: bytes=a-b} / {@code bytes=a-} header with 206 when asked to. */
  public static Handler bytes(String contentType, byte[] body, boolean honourRange) {
    return ex -> {
      String range = ex.getRequestHeaders().getFirst("Range");
      if (honourRange && range != null && range.startsWith("bytes=")) {
        String[] p = range.substring(6).split("-", -1);
        int from = Integer.parseInt(p[0]);
        int to = p.length < 2 || p[1].isEmpty() ? body.length - 1 : Math.min(Integer.parseInt(p[1]), body.length - 1);
        byte[] slice = Arrays.copyOfRange(body, Math.min(from, body.length), Math.max(Math.min(from, body.length), to + 1));
        ex.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + body.length);
        send(ex, 206, contentType, slice);
      } else {
        send(ex, 200, contentType, body);
      }
    };
  }

  public static Handler redirect(int status, String location) {
    return ex -> {
      ex.getResponseHeaders().set("Location", location);
      send(ex, status, null, new byte[0]);
    };
  }

  /** Replies with each handler in turn; the last one repeats. */
  public static Handler sequence(Handler... handlers) {
    AtomicInteger n = new AtomicInteger();
    return ex -> handlers[Math.min(n.getAndIncrement(), handlers.length - 1)].handle(ex);
  }

  public static void send(HttpExchange ex, int status, String contentType, byte[] body) throws IOException {
    if (contentType != null) {
      ex.getResponseHeaders().set("Content-Type", contentType);
    }
    ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    if (body.length > 0) {
      try (OutputStream out = ex.getResponseBody()) {
        out.write(body);
      }
    }
  }

  /** Case-insensitive header lookup helper for assertions. */
  public static String lower(String s) {
    return s == null ? null : s.toLowerCase(Locale.ROOT);
  }
}
