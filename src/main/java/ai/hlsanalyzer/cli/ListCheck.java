package ai.hlsanalyzer.cli;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.analysis.StreamList;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.RequestHeaders;
import ai.hlsanalyzer.security.Secrets;
import ai.hlsanalyzer.validate.Baseline;
import ai.hlsanalyzer.watch.RecordedStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Checks the streams of a list ({@code --streams}), several at the same time. One that fails doesn't stop the others. */
final class ListCheck {

  /** What {@code --watch} says the moment it sees it. Everything else is too much for many streams. */
  private static final Pattern EVENT = Pattern.compile("\\d\\d:\\d\\d:\\d\\d .*", Pattern.DOTALL);

  private final StreamCheck check;
  private final List<String> headers;
  private final Monitoring monitoring;
  private final Path fix;
  private final Baseline.Streams known;
  private final Consumer<String> progress;

  /**
   * @param headers lines for the host of each stream
   * @param fix     where each stream gets its own folder for corrected playlists, or null
   * @param known   the findings of an earlier run, or null
   * @param monitoring who hears what happens with {@code --watch}, or null
   */
  ListCheck(StreamCheck check, List<String> headers, Path fix, Baseline.Streams known, Consumer<String> progress, Monitoring monitoring) {
    this.monitoring = monitoring;
    this.check = check;
    this.headers = headers;
    this.fix = fix;
    this.known = known;
    this.progress = progress;
  }

  /** @param parallel how many streams to check at the same time */
  Overview run(StreamList list, int parallel) throws InterruptedException {
    Instant startedAt = Instant.now();
    long start = System.nanoTime();
    List<StreamList.Entry> entries = list.streams();
    List<String> folders = folders(entries);
    AtomicInteger done = new AtomicInteger();
    ExecutorService pool = Executors.newFixedThreadPool(Math.min(parallel, entries.size()), r -> {
      Thread t = new Thread(r, "stream");
      t.setDaemon(true);
      return t;
    });
    List<Overview.Stream> streams = new ArrayList<>();
    try {
      List<Future<Overview.Stream>> results = new ArrayList<>();
      for (int i = 0; i < entries.size(); i++) {
        StreamList.Entry e = entries.get(i);
        Path folder = fix == null ? null : fix.resolve(folders.get(i));
        results.add(pool.submit(() -> {
          Overview.Stream s = one(e, folder);
          progress.accept("[" + done.incrementAndGet() + "/" + entries.size() + "] " + s.name() + ": " + result(s));
          return s;
        }));
      }
      for (Future<Overview.Stream> r : results) {
        streams.add(r.get());
      }
    } catch (ExecutionException e) {
      throw new IllegalStateException(e.getCause());
    } finally {
      pool.shutdownNow();
    }
    List<String> notes = list.repeated() == 0 ? List.of()
        : List.of(list.repeated() + (list.repeated() == 1 ? " address is" : " addresses are") + " in the list more than once and checked once.");
    return Overview.of(streams, startedAt, (System.nanoTime() - start) / 1_000_000, notes);
  }

  private Overview.Stream one(StreamList.Entry e, Path folder) throws InterruptedException {
    String error;
    URI uri = e.uri(); // the address in the list, also after a redirect, so that a later run finds the stream again
    try {
      RecordedStream recorded = RecordedStream.isRecording(uri) ? RecordedStream.open(uri, null) : null;
      uri = recorded == null ? uri : recorded.uri();
      RequestHeaders own = recorded == null ? RequestHeaders.parse(headers, uri) : RequestHeaders.none();
      AnalysisReport report = check.run(new StreamCheck.Target(uri, recorded, null, own, folder,
          known == null ? null : known.of(uri.toString(), e.name())), s -> event(e.name(), s),
          monitoring == null ? null : monitoring.of(e.name(), e.uri().toString()));
      return new Overview.Stream(e.name(), uri.toString(), null, report);
    } catch (FetchException | IOException x) {
      error = String.valueOf(x.getMessage());
    } catch (StreamCheck.NotWritten x) {
      error = "--fix: " + x.getCause().getMessage();
    } catch (RuntimeException x) {
      error = "unexpected error: " + x;
    }
    return new Overview.Stream(e.name(), e.uri().toString(), error.lines().findFirst().orElse(""), null);
  }

  private void event(String name, String text) {
    if (EVENT.matcher(text).matches()) {
      progress.accept(name + ": " + text);
    }
  }

  private static String result(Overview.Stream s) {
    if (s.report() == null) {
      return "not loaded, " + s.error();
    }
    var c = s.report().counts();
    return s.status() + (s.report().findings().isEmpty() ? "" : ", " + c.errors() + " error(s), " + c.warnings() + " warning(s), " + c.info() + " info");
  }

  /** A folder for each stream, with a name that works on every disk. */
  static List<String> folders(List<StreamList.Entry> entries) {
    Set<String> used = new HashSet<>();
    List<String> out = new ArrayList<>();
    for (StreamList.Entry e : entries) {
      String name = Secrets.redact(e.name()).replaceAll("[^\\p{Alnum}._-]+", "-").replaceAll("^[.-]+|[.-]+$", "");
      name = name.isEmpty() ? "stream" : name;
      String unique = name;
      for (int n = 2; !used.add(unique.toLowerCase(Locale.ROOT)); n++) {
        unique = name + "-" + n;
      }
      out.add(unique);
    }
    return out;
  }
}
