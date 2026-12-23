package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Severity;
import ai.hlsanalyzer.watch.WatchListener;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The file of {@code --metrics}, in the text format of Prometheus. */
class MetricsFileTest {

  private static final String SECRET = "fake" + "-value-" + "5b3a";
  private static final String URL = "https://example.com/live/a.m3u8";
  /** One line of the format: a name, labels with escaped values, and a number. */
  private static final Pattern SAMPLE = Pattern.compile("[a-z_]+(?:\\{[a-z]+=\"(?:[^\"\\\\\n]|\\\\[\\\\\"n])*\"(?:,[a-z]+=\"(?:[^\"\\\\\n]|\\\\[\\\\\"n])*\")*})? (?:-?[0-9]+(?:\\.[0-9]+)?|[+]Inf)");

  @TempDir
  Path dir;
  private Path file;
  private final List<String> problems = new ArrayList<>();
  private long now;

  @BeforeEach
  void name() {
    file = dir.resolve("hls.prom");
  }

  private MetricsFile open() throws IOException {
    return new MetricsFile(file, problems::add, () -> now);
  }

  private static WatchListener.State state(String name, String uri, int reloads, double seconds) {
    return new WatchListener.State(Instant.ofEpochMilli(1_767_225_600_500L), name, uri, reloads, 1, 7, seconds, 120L, 6L, Instant.ofEpochMilli(1_767_225_596_000L), false,
        true, false);
  }

  private static WatchEvent event(Severity severity, String code, boolean over) {
    return new WatchEvent(Instant.EPOCH, severity, code, "360p", URL, "m", over, null);
  }

  /** The lines of the file without comments, after a look at all of them. */
  private List<String> samples() throws IOException {
    String text = Files.readString(file);
    assertTrue(text.endsWith("\n"), text);
    List<String> out = text.lines().filter(l -> !l.startsWith("# ")).toList();
    Set<String> series = new HashSet<>();
    for (String l : out) {
      assertTrue(SAMPLE.matcher(l).matches(), l);
      assertTrue(series.add(l.substring(0, l.lastIndexOf(' '))), "twice: " + l);
      assertTrue(text.contains("# TYPE " + l.split("[{ ]")[0] + " "), l);
    }
    List<String> types = text.lines().filter(l -> l.startsWith("# TYPE")).toList();
    assertEquals(types.size(), new HashSet<>(types).size(), "Prometheus rejects a file with a type twice");
    return out;
  }

  private String value(String series) throws IOException {
    return samples().stream().filter(l -> l.startsWith(series + " ")).map(l -> l.substring(series.length() + 1)).findFirst().orElse(null);
  }

  @Test
  void allNumbers() throws IOException {
    try (MetricsFile m = open()) {
      assertEquals(List.of("hls_watch_running 1"), samples(), "before the first load");
      WatchListener news = m.of("News");
      news.checked(Reports.report(Reports.finding(Severity.ERROR, "A", "m", "s", 1), Reports.finding(Severity.INFO, "B", "m", "s", 1)));
      news.event(event(Severity.ERROR, "STREAM_STALLED", false));
      news.event(event(Severity.ERROR, "STREAM_STALLED", true));
      news.event(event(Severity.ERROR, "STREAM_STALLED", false));
      now += 1000;
      news.loaded(state("360p", URL, 12, 42.5));
    }
    String labels = "{stream=\"News\",playlist=\"360p\"}";
    assertEquals(List.of("hls_watch_running 0", "hls_findings{stream=\"News\",severity=\"error\"} 1", "hls_findings{stream=\"News\",severity=\"warning\"} 0",
        "hls_findings{stream=\"News\",severity=\"info\"} 1", "hls_playlist_reloads_total" + labels + " 12", "hls_playlist_reload_failures_total" + labels + " 1",
        "hls_playlist_segments_total" + labels + " 7", "hls_playlist_media_seconds_total" + labels + " 42.5", "hls_playlist_media_sequence" + labels + " 120",
        "hls_playlist_target_duration_seconds" + labels + " 6", "hls_playlist_last_load_timestamp_seconds" + labels + " 1767225600.5",
        "hls_playlist_last_segment_timestamp_seconds" + labels + " 1767225596", "hls_playlist_failing" + labels + " 0", "hls_playlist_stalled" + labels + " 1",
        "hls_playlist_ended" + labels + " 0", "hls_problems_total{stream=\"News\",playlist=\"360p\",code=\"STREAM_STALLED\",severity=\"error\"} 2"), samples());
    assertEquals(List.of(), problems);
  }

  /** Alerts and charts about a number that nobody writes would stay silent. */
  @Test
  void theExamplesUseOnlyTheseNumbers() throws IOException {
    try (MetricsFile m = open()) {
      WatchListener news = m.of("News");
      news.checked(Reports.report());
      news.event(event(Severity.ERROR, "STREAM_STALLED", false));
      news.loaded(state("360p", URL, 12, 42.5));
    }
    Set<String> written = new HashSet<>();
    samples().forEach(l -> written.add(l.split("[{ ]")[0]));
    String alerts = Files.readString(Path.of("examples/prometheus/alerts.yml"));
    String dashboard = Files.readString(Path.of("examples/prometheus/dashboard.json"));
    for (String text : List.of(alerts, dashboard)) {
      Set<String> used = Pattern.compile("\\bhls_\\w+").matcher(text).results().map(r -> r.group()).collect(Collectors.toSet());
      assertTrue(used.size() > 5, used.toString());
      used.removeAll(written);
      assertEquals(Set.of(), used, "not written by --metrics");
    }
    JsonNode panels = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(dashboard).path("panels");
    assertTrue(panels.size() > 0, "no panels");
    // There is no YAML parser here, so this only looks at what is easy to get wrong.
    assertFalse(alerts.contains("\t"), "YAML allows no tabs");
    assertTrue(alerts.contains("\ngroups:\n"), alerts);
    long rules = alerts.lines().filter(l -> l.matches(" {6}- alert: [A-Za-z]+")).count();
    assertTrue(rules > 0, alerts);
    for (String key : List.of("expr", "labels", "annotations")) {
      assertEquals(rules, alerts.lines().filter(l -> l.startsWith("        " + key + ":")).count(), key);
    }
  }

  @Test
  void aPlaylistThatNeverLoaded() throws IOException {
    try (MetricsFile m = open()) {
      m.of("News").loaded(new WatchListener.State(Instant.EPOCH, "a", URL, 1, 1, 0, 0, null, null, Instant.EPOCH, true, false, false));
      assertEquals("1", value("hls_playlist_failing{stream=\"News\",playlist=\"a\"}"));
      assertFalse(samples().stream().anyMatch(l -> l.startsWith("hls_playlist_media_sequence") || l.startsWith("hls_playlist_target_duration")), "nothing is known");
    }
  }

  @Test
  void hostileNames() throws IOException {
    try (MetricsFile m = open()) {
      m.of("a\"} 1\nfake_metric 2\r\\").loaded(state("x\\\"\n# TYPE y gauge", URL, 1, 1));
    }
    assertFalse(Files.readString(file).lines().anyMatch(l -> l.startsWith("fake_metric") || l.startsWith("# TYPE y")), Files.readString(file));
    assertEquals("1", value("hls_playlist_reloads_total{stream=\"a\\\"} 1\\nfake_metric 2 \\\\\",playlist=\"x\\\\\\\"\\n# TYPE y gauge\"}"));
  }

  @Test
  void credentialsAreHidden() throws IOException {
    try (MetricsFile m = open()) {
      WatchListener l = m.of("https://example.com/live.m3u8?token=" + SECRET);
      l.loaded(state("https://example.com/a.m3u8?token=" + SECRET, "https://example.com/a.m3u8?token=" + SECRET, 1, 1));
      now += 1000;
      l.event(new WatchEvent(Instant.EPOCH, Severity.ERROR, "C", "x", "https://example.com/b.m3u8?token=" + SECRET, SECRET, false, null));
    }
    assertFalse(Files.readString(file).contains(SECRET), Files.readString(file));
    assertTrue(Files.readString(file).contains("token=REDACTED"));
  }

  @Test
  void streamsAndPlaylistsWithTheSameName() throws IOException {
    try (MetricsFile m = open()) {
      m.of("News").loaded(state("360p", URL, 1, 1));
      m.of("News").loaded(state("360p", URL + "?b", 2, 1));
      m.of("Sport").loaded(state("360p", URL, 3, 1));
    }
    assertEquals("1", value("hls_playlist_reloads_total{stream=\"News\",playlist=\"360p\"}"));
    assertEquals("2", value("hls_playlist_reloads_total{stream=\"News\",playlist=\"360p (2)\"}"));
    assertEquals("3", value("hls_playlist_reloads_total{stream=\"Sport\",playlist=\"360p\"}"));
  }

  @Test
  void itIsNotWrittenForEveryPart() throws IOException {
    String series = "hls_playlist_reloads_total{stream=\"s\",playlist=\"p\"}";
    try (MetricsFile m = open()) {
      WatchListener l = m.of("s");
      l.loaded(state("p", URL, 1, 1));
      now += 999;
      l.loaded(state("p", URL, 2, 1));
      assertEquals("1", value(series));
      now += 1;
      l.loaded(state("p", URL, 3, 1));
      assertEquals("3", value(series));
      l.loaded(state("p", URL, 4, 1));
    }
    assertEquals("4", value(series), "the last numbers are always there");
    assertEquals("0", value("hls_watch_running"));
  }

  @Test
  void nobodyReadsHalfAFile() throws Exception {
    AtomicBoolean done = new AtomicBoolean();
    List<String> broken = new ArrayList<>();
    try (MetricsFile m = open()) {
      Thread reader = new Thread(() -> {
        while (!done.get()) {
          try {
            String text = Files.readString(file);
            if (!text.startsWith("# HELP hls_watch_running") || !text.endsWith("\n") || !text.contains("code=\"C499\"")) {
              broken.add(text);
            }
          } catch (IOException e) {
            broken.add(e.toString());
          }
        }
      });
      WatchListener l = m.of("s");
      for (int i = 0; i < 500; i++) {
        l.event(event(Severity.ERROR, "C" + i, false));
      }
      now += 1000;
      l.loaded(state("p", URL, 0, 1));
      reader.start();
      for (int i = 0; i < 300; i++) {
        now += 1000;
        l.loaded(state("p", URL, i, 1));
      }
      done.set(true);
      reader.join();
    }
    assertEquals(List.of(), broken);
    try (Stream<Path> files = Files.list(dir)) {
      assertEquals(List.of(file), files.toList());
    }
  }

  @Test
  void anOldFileIsReplaced() throws IOException {
    Files.writeString(file, "old 1\n");
    open().close();
    assertEquals(List.of("hls_watch_running 0"), samples());
  }

  @Test
  void whereNothingCanBeWritten() throws IOException {
    file = dir.resolve("missing/hls.prom");
    assertThrows(IOException.class, this::open);
    file = Files.createDirectory(dir.resolve("folder"));
    Files.writeString(file.resolve("x"), "");
    assertThrows(IOException.class, this::open);
  }

  /** a file with the end .tmp stayed next to the folder. */
  @Test
  void nothingIsLeftWhereNothingCanBeWritten() throws IOException {
    file = Files.createDirectory(dir.resolve("folder"));
    Files.writeString(file.resolve("x"), "");
    assertThrows(IOException.class, this::open);
    try (Stream<Path> files = Files.list(dir)) {
      assertEquals(List.of(file), files.toList());
    }
  }

  @Test
  void aFolderThatVanishesIsToldOnce() throws IOException {
    Path folder = Files.createDirectory(dir.resolve("gone"));
    file = folder.resolve("hls.prom");
    MetricsFile m = open();
    Files.delete(file);
    Files.delete(folder);
    for (int i = 0; i < 3; i++) {
      now += 1000;
      m.of("s").loaded(state("p", URL, i, 1));
    }
    m.close();
    assertEquals(1, problems.size(), problems.toString());
    assertTrue(problems.get(0).startsWith("--metrics: "), problems.toString());
  }

  /** "Infinite or NaN" ended the watch: an EXTINF with 400 digits is infinitely long. */
  @Test
  void aSegmentWithoutAnEnd() throws IOException {
    try (MetricsFile m = open()) {
      m.of("s").loaded(state("p", URL, 1, Double.POSITIVE_INFINITY));
    }
    assertEquals("1", samples().stream().filter(l -> l.startsWith("hls_playlist_reloads_total")).map(l -> l.split(" ")[1]).findFirst().orElse(null));
  }
}
