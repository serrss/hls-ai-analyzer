package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code --events FILE} through the command line. */
@Timeout(60)
class EventsCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String SECRET = "fake" + "-value-" + "7d1e";
  private static final String LIVE = lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:1", "#EXT-X-MEDIA-SEQUENCE:10", "#EXTINF:1.0,",
      "10.ts", "#EXTINF:1.0,", "11.ts", "#EXTINF:1.0,", "12.ts");

  @TempDir
  Path work;
  private TestServer server;
  private Path file;

  private record Run(int code, String out, String err) {}

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
    file = work.resolve("events.jsonl");
    TestServer.Handler first = TestServer.text(200, "application/vnd.apple.mpegurl", LIVE);
    // For the analysis, for the beginning of the watch, and then a number that goes back and another segment.
    for (String path : List.of("/a.m3u8", "/b.m3u8", "/hdnts=exp=1~hmac=" + SECRET + "/a.m3u8")) {
      server.route(path, TestServer.sequence(first, first, TestServer.text(200, "application/vnd.apple.mpegurl",
          LIVE.replace("11.ts", "x.ts?token=" + SECRET)), TestServer.text(200, "application/vnd.apple.mpegurl", LIVE.replace("SEQUENCE:10", "SEQUENCE:5"))));
    }
    server.playlist("/master.m3u8", lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360", "a.m3u8",
        "#EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720", "b.m3u8"));
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private Run run(String... args) {
    Main main = new Main();
    main.env = Map.of();
    main.workingDir = work;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("--no-ai", "--segments", "0"));
    all.addAll(List.of(args));
    return new Run(cl.execute(all.toArray(String[]::new)), out.toString(), err.toString());
  }

  /** Too short for a stall, which would be one more event. */
  private Run watch(String path, String... more) {
    List<String> all = new ArrayList<>(List.of("--watch", "2s", "--events", file.toString(), "-f", "json", server.base() + path));
    all.addAll(List.of(more));
    return run(all.toArray(String[]::new));
  }

  private List<JsonNode> events() throws IOException {
    String text = Files.readString(file);
    assertTrue(text.isEmpty() || text.endsWith("\n"), text);
    List<JsonNode> out = new ArrayList<>();
    for (String line : text.lines().toList()) {
      JsonNode e = JSON.readTree(line);
      assertTrue(e.isObject() && e.has("time") && e.has("code") && e.has("message"), line);
      out.add(e);
    }
    return out;
  }

  private static List<String> codes(List<JsonNode> events) {
    return events.stream().map(e -> e.path("code").asText()).toList();
  }

  @Test
  void theFileAndTheReportSayTheSame() throws IOException {
    Run r = watch("/a.m3u8");
    assertEquals(List.of("SEGMENT_CHANGED", "MEDIA_SEQUENCE_REGRESSED"), codes(events()), r.err());
    JsonNode report = JSON.readTree(r.out());
    List<JsonNode> listed = new ArrayList<>();
    report.path("watch").path("events").forEach(listed::add);
    assertEquals(events(), listed);
    assertFalse(events().get(0).has("stream"));
    assertEquals(List.of(), CompatibilityTest.problems(r.out()));
  }

  @Test
  void aWatchThatIsStartedAgainGoesOnWithTheFile() throws IOException {
    Files.writeString(file, "{\"time\":\"x\",\"code\":\"OLD\",\"message\":\"\"}\n");
    watch("/a.m3u8");
    assertEquals(List.of("OLD", "SEGMENT_CHANGED", "MEDIA_SEQUENCE_REGRESSED"), codes(events()));
  }

  @Test
  void ignoredChecksAreLeftOut() throws IOException {
    Run r = watch("/a.m3u8", "--ignore", "SEGMENT_*");
    assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED"), codes(events()));
    assertEquals(1, JSON.readTree(r.out()).path("watch").path("events").size(), r.out());
  }

  @Test
  void tokensAreHiddenWithRedact() throws IOException {
    Run r = watch("/a.m3u8", "--redact");
    assertFalse(Files.readString(file).contains(SECRET), Files.readString(file));
    assertFalse(r.out().contains(SECRET) || r.err().contains(SECRET), r.out() + r.err());
    assertTrue(Files.readString(file).contains("token=REDACTED"));
  }

  @Test
  void playlistsAtTheSameTime() throws IOException {
    Run r = watch("/master.m3u8", "--variants", "all");
    assertEquals(Set.of("640x360", "1280x720"), events().stream().map(e -> e.path("playlist").asText().split(" ")[0]).collect(Collectors.toSet()), r.err());
    assertEquals(4, events().size());
    assertEquals(List.of(), CompatibilityTest.problems(r.out()));
  }

  @Test
  void streamsAtTheSameTime() throws IOException {
    Files.writeString(work.resolve("list.txt"), server.base() + "/a.m3u8 News \"1\"\n" + server.base() + "/b.m3u8 Sport\n");
    run("--streams", "list.txt", "--watch", "2s", "--events", file.toString(), "-f", "json");
    assertEquals(4, events().size());
    assertEquals(Set.of("News \"1\"", "Sport"), events().stream().map(e -> e.path("stream").asText()).collect(Collectors.toSet()));
  }

  /** the overview hides credentials in the name of a stream, and the file doesn't. */
  @Test
  void theNameOfAStreamIsRedactedToo() throws IOException {
    String url = server.base() + "/a.m3u8";
    Files.writeString(work.resolve("list.txt"), url + " " + url + "?token=" + SECRET + "\n");
    Run r = run("--streams", "list.txt", "--watch", "2s", "--events", file.toString(), "-f", "json", "--redact");
    assertFalse(r.out().contains(SECRET), r.out());
    assertFalse(events().isEmpty());
    assertFalse(Files.readString(file).contains(SECRET), Files.readString(file));
  }

  @Test
  void itNeedsWatch() {
    Run r = run("--events", file.toString(), server.base() + "/a.m3u8");
    assertEquals(2, r.code());
    assertTrue(r.err().contains("--events goes with --watch"), r.err());
    assertFalse(Files.exists(file));
    assertEquals(List.of(), server.requests());
  }

  @Test
  void aFileThatCantBeWrittenIsToldBeforeAnythingIsLoaded() {
    for (Path bad : List.of(work, work.resolve("missing/events.jsonl"))) {
      Run r = run("--watch", "2s", "--events", bad.toString(), server.base() + "/a.m3u8");
      assertEquals(2, r.code(), r.err());
      assertTrue(r.err().contains("--events: cannot write"), r.err());
    }
    assertEquals(List.of(), server.requests());
  }

  @Test
  void linesOfManyThreadsStayWhole() throws Exception {
    List<String> problems = new ArrayList<>();
    try (EventLog log = new EventLog(file, false, problems::add)) {
      List<Thread> threads = new ArrayList<>();
      for (int t = 0; t < 8; t++) {
        Consumer<WatchEvent> to = log.of("s" + t);
        threads.add(new Thread(() -> {
          for (int i = 0; i < 200; i++) {
            to.accept(new WatchEvent(Instant.EPOCH, Severity.INFO, "C", "p", "u", "x\n".repeat(200) + i, false, null));
          }
        }));
      }
      threads.forEach(Thread::start);
      for (Thread t : threads) {
        t.join();
      }
    }
    assertEquals(1600, events().size());
    assertEquals(List.of(), problems);
  }

  @Test
  void aFileThatFailsLaterIsToldOnce() throws IOException {
    List<String> problems = new ArrayList<>();
    EventLog log = new EventLog(file, false, problems::add);
    log.close();
    WatchEvent e = new WatchEvent(Instant.EPOCH, Severity.INFO, "C", "p", "u", "m", false, null);
    log.of(null).accept(e);
    log.of("x").accept(e);
    assertEquals(1, problems.size(), problems.toString());
    assertTrue(problems.get(0).startsWith("--events: "), problems.toString());
  }
}
