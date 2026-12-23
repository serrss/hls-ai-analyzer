package ai.hlsanalyzer.cli;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import ai.hlsanalyzer.security.Secrets;
import ai.hlsanalyzer.watch.WatchListener;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * The file of {@code --metrics}: numbers about the watched playlists in the text format of Prometheus, for the textfile
 * collector of its node exporter. The file is replaced as a whole, so that nobody reads half of it.
 */
final class MetricsFile implements AutoCloseable {

  /** Low-latency playlists are loaded several times in a second, and nothing reads the file that often. */
  private static final long PAUSE_MILLIS = 1000;

  private static final class Stream {
    AnalysisReport.Counts findings;
    /** By address. */
    final Map<String, WatchListener.State> playlists = new LinkedHashMap<>();
    final Map<String, String> names = new LinkedHashMap<>();
    /** By the labels of the problem. */
    final Map<String, Long> problems = new TreeMap<>();
  }

  private final Path file;
  private final Path next;
  private final Consumer<String> problem;
  private final LongSupplier clock;
  private final Map<String, Stream> streams = new LinkedHashMap<>();
  private long written = Long.MIN_VALUE;
  private boolean broken;
  private boolean running = true;

  MetricsFile(Path file, Consumer<String> problem) throws IOException {
    this(file, problem, System::currentTimeMillis);
  }

  /** @param problem gets told once when nothing can be written anymore */
  MetricsFile(Path file, Consumer<String> problem, LongSupplier clock) throws IOException {
    this.file = file;
    this.next = file.resolveSibling(file.getFileName() + ".tmp"); // the collector reads only .prom
    this.problem = problem;
    this.clock = clock;
    replace(text());
  }

  /** @param name of the stream; credentials in it are hidden, because metrics are kept for a long time */
  WatchListener of(String name) {
    String label = Secrets.redact(name);
    return new WatchListener() {
      @Override
      public void event(WatchEvent e) {
        change(label, s -> {
          if (!e.over()) {
            s.problems.merge("playlist=" + quoted(nameOf(s, e.uri(), e.playlist())) + ",code=" + quoted(e.code()) + ",severity="
                + quoted(e.severity().name().toLowerCase(java.util.Locale.ROOT)), 1L, Long::sum);
          }
        });
      }

      @Override
      public void loaded(State state) {
        change(label, s -> {
          nameOf(s, state.uri(), state.playlist());
          s.playlists.put(state.uri(), state);
        });
      }

      @Override
      public void checked(AnalysisReport report) {
        change(label, s -> s.findings = report.counts());
      }
    };
  }

  /** Two playlists can have the same name, but not the same labels. */
  private static String nameOf(Stream s, String uri, String name) {
    return s.names.computeIfAbsent(uri, u -> {
      String clean = Secrets.redact(name);
      String unique = clean;
      for (int n = 2; s.names.containsValue(unique); n++) {
        unique = clean + " (" + n + ")";
      }
      return unique;
    });
  }

  private synchronized void change(String stream, Consumer<Stream> what) {
    what.accept(streams.computeIfAbsent(stream, k -> new Stream()));
    long now = clock.getAsLong();
    if (written == Long.MIN_VALUE || now - written >= PAUSE_MILLIS) {
      written = now;
      write();
    }
  }

  private void write() {
    if (broken) {
      return;
    }
    try {
      replace(text());
    } catch (IOException e) {
      broken = true; // a full disk is no reason to stop watching
      problem.accept("--metrics: " + e.getMessage());
    }
  }

  private void replace(String text) throws IOException {
    try {
      Files.writeString(next, text, StandardCharsets.UTF_8);
      try {
        Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(next, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException e) {
      try {
        Files.deleteIfExists(next);
      } catch (IOException again) {
        e.addSuppressed(again);
      }
      throw e;
    }
  }

  /** Writes the last numbers. They stay, and hls_watch_running says that they are old. */
  @Override
  public synchronized void close() {
    if (!running) {
      return;
    }
    running = false;
    write();
  }

  // ---------------------------------------------------------------- the text format

  private String text() {
    StringBuilder out = new StringBuilder(4096);
    head(out, "hls_watch_running", "gauge", "Whether hls-analyzer is still watching.");
    out.append("hls_watch_running ").append(running ? 1 : 0).append('\n');
    if (streams.values().stream().anyMatch(s -> s.findings != null)) {
      head(out, "hls_findings", "gauge", "Findings of the check before the watch.");
      streams.forEach((name, s) -> {
        if (s.findings != null) {
          String stream = "hls_findings{stream=" + quoted(name) + ",severity=";
          out.append(stream).append("\"error\"} ").append(s.findings.errors()).append('\n').append(stream).append("\"warning\"} ")
              .append(s.findings.warnings()).append('\n').append(stream).append("\"info\"} ").append(s.findings.info()).append('\n');
        }
      });
    }
    metric(out, "hls_playlist_reloads_total", "counter", "Loads of the playlist, also failed ones.", p -> (double) p.reloads());
    metric(out, "hls_playlist_reload_failures_total", "counter", "Loads of the playlist that failed.", p -> (double) p.failedReloads());
    metric(out, "hls_playlist_segments_total", "counter", "New segments since the start.", p -> (double) p.newSegments());
    metric(out, "hls_playlist_media_seconds_total", "counter", "Duration of the new segments.", WatchListener.State::newSeconds);
    metric(out, "hls_playlist_media_sequence", "gauge", "EXT-X-MEDIA-SEQUENCE of the last playlist.",
        p -> p.mediaSequence() == null ? null : (Double) (double) p.mediaSequence());
    metric(out, "hls_playlist_target_duration_seconds", "gauge", "EXT-X-TARGETDURATION of the last playlist.",
        p -> p.targetDuration() == null ? null : (Double) (double) p.targetDuration());
    metric(out, "hls_playlist_last_load_timestamp_seconds", "gauge", "When the playlist was last loaded or tried.", p -> seconds(p.time()));
    metric(out, "hls_playlist_last_segment_timestamp_seconds", "gauge", "When a new segment was last seen.", p -> seconds(p.lastSegment()));
    metric(out, "hls_playlist_failing", "gauge", "1 while the playlist can't be loaded.", p -> p.failing() ? 1.0 : 0);
    metric(out, "hls_playlist_stalled", "gauge", "1 while new segments are overdue.", p -> p.stalled() ? 1.0 : 0);
    metric(out, "hls_playlist_ended", "gauge", "1 after EXT-X-ENDLIST appeared.", p -> p.ended() ? 1.0 : 0);
    if (streams.values().stream().anyMatch(s -> !s.problems.isEmpty())) {
      head(out, "hls_problems_total", "counter", "Problems that began while watching, by check.");
      streams.forEach((name, s) -> s.problems.forEach((labels, n) -> out.append("hls_problems_total{stream=").append(quoted(name)).append(',')
          .append(labels).append("} ").append(n).append('\n')));
    }
    return out.toString();
  }

  private void metric(StringBuilder out, String name, String type, String help, Function<WatchListener.State, Double> value) {
    if (streams.values().stream().allMatch(s -> s.playlists.isEmpty())) {
      return;
    }
    head(out, name, type, help);
    streams.forEach((stream, s) -> s.playlists.forEach((uri, p) -> {
      Double v = value.apply(p);
      if (v != null) {
        out.append(name).append("{stream=").append(quoted(stream)).append(",playlist=").append(quoted(s.names.get(uri))).append("} ")
            .append(number(v)).append('\n');
      }
    }));
  }

  private static void head(StringBuilder out, String name, String type, String help) {
    out.append("# HELP ").append(name).append(' ').append(help).append('\n').append("# TYPE ").append(name).append(' ').append(type).append('\n');
  }

  private static Double seconds(Instant t) {
    return t.toEpochMilli() / 1000.0;
  }

  private static String number(double v) {
    if (!Double.isFinite(v)) {
      return Double.isNaN(v) ? "NaN" : v > 0 ? "+Inf" : "-Inf"; // a playlist can say anything
    }
    return BigDecimal.valueOf(v).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
  }

  private static String quoted(String s) {
    return '"' + String.valueOf(s).replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", " ") + '"';
  }
}
