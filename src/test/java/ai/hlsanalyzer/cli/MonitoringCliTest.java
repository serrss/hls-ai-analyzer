package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code --metrics FILE} and {@code --webhook URL} through the command line. */
@Timeout(60)
class MonitoringCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String SECRET = "fake" + "-value-" + "e81b";
  private static final String HOOK = "/hook/" + SECRET;
  private static final String LIVE = lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:1", "#EXT-X-MEDIA-SEQUENCE:10", "#EXTINF:1.0,",
      "10.ts", "#EXTINF:1.0,", "11.ts", "#EXTINF:1.0,", "12.ts");

  @TempDir
  Path work;
  private TestServer server;
  private Path file;

  private record Run(int code, String out, String err) {}

  private static TestServer.Handler playlist(String text) {
    return TestServer.text(200, "application/vnd.apple.mpegurl", text);
  }

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
    file = work.resolve("hls.prom");
    // For the analysis, for the beginning of the watch, and then another segment and a number that goes back.
    for (String path : List.of("/a.m3u8", "/b.m3u8")) {
      server.route(path, TestServer.sequence(playlist(LIVE), playlist(LIVE), playlist(LIVE.replace("11.ts", "x.ts")), playlist(LIVE.replace("SEQUENCE:10", "SEQUENCE:5"))));
    }
    server.route(HOOK, TestServer.text(200, "text/plain", "ok"));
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

  private List<JsonNode> sent() throws IOException {
    List<JsonNode> out = new ArrayList<>();
    for (TestServer.Request r : server.requests(HOOK)) {
      out.add(JSON.readTree(r.body()));
    }
    return out;
  }

  private static List<String> codes(List<JsonNode> events) {
    return events.stream().map(e -> e.path("code").asText()).toList();
  }

  @Test
  void bothWithOneStream() throws IOException {
    String url = server.base() + "/a.m3u8?token=" + SECRET;
    Run r = run("--watch", "2s", "--metrics", file.toString(), "--webhook", server.base() + HOOK, "-f", "json", url);
    assertEquals(List.of("SEGMENT_CHANGED", "MEDIA_SEQUENCE_REGRESSED"), codes(sent()), r.err());
    String text = Files.readString(file);
    assertTrue(text.contains("hls_watch_running 0\n"), text);
    assertTrue(text.contains("stream=\"" + server.base() + "/a.m3u8?token=REDACTED\",playlist=") && text.contains(",code=\"MEDIA_SEQUENCE_REGRESSED\",severity=\"error\"} 1\n"), text);
    assertTrue(text.contains("hls_findings{"), text);
    assertFalse(text.contains(SECRET) || sent().toString().contains(SECRET), text + sent());
    assertFalse(r.out().contains("/hook") || r.err().contains("/hook"), "the address is a secret: " + r.err());
    assertEquals(List.of(), CompatibilityTest.problems(r.out()));
  }

  @Test
  void severalStreams() throws IOException {
    Files.writeString(work.resolve("list.txt"), server.base() + "/a.m3u8 News \"1\"\n" + server.base() + "/b.m3u8 Sport\n");
    run("--streams", "list.txt", "--watch", "2s", "--metrics", file.toString(), "--webhook", server.base() + HOOK, "-f", "json");
    assertEquals(Set.of("News \"1\"", "Sport"), sent().stream().map(e -> e.path("stream").asText()).collect(Collectors.toSet()));
    assertEquals(4, sent().size());
    String text = Files.readString(file);
    assertTrue(text.contains("hls_playlist_reloads_total{stream=\"News \\\"1\\\"\",") && text.contains("hls_playlist_reloads_total{stream=\"Sport\","), text);
  }

  @Test
  void ignoredChecksAreLeftOut() throws IOException {
    run("--watch", "2s", "--metrics", file.toString(), "--webhook", server.base() + HOOK, "--ignore", "SEGMENT_*", "-f", "json", server.base() + "/a.m3u8");
    assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED"), codes(sent()));
    assertFalse(Files.readString(file).contains("SEGMENT_CHANGED"));
    assertTrue(Files.readString(file).contains("MEDIA_SEQUENCE_REGRESSED"));
  }

  @Test
  void aReceiverThatFailsDoesntChangeTheResult() throws IOException {
    int code = run("--watch", "2s", "-f", "json", server.base() + "/a.m3u8").code();
    server.route(HOOK, TestServer.text(404, "text/plain", "no")).route("/a.m3u8", TestServer.sequence(playlist(LIVE), playlist(LIVE), playlist(LIVE.replace("11.ts", "x.ts")),
        playlist(LIVE.replace("SEQUENCE:10", "SEQUENCE:5"))));
    Run r = run("--watch", "2s", "--webhook", server.base() + HOOK, "-f", "json", server.base() + "/a.m3u8");
    assertEquals(code, r.code());
    assertEquals(2, JSON.readTree(r.out()).path("watch").path("events").size());
    assertTrue(r.err().contains("hls-analyzer: --webhook: a message was not delivered: HTTP 404"), r.err());
    assertFalse(r.err().contains(SECRET), r.err());
  }

  /** an EXTINF with 400 digits ended the watch with "Infinite or NaN". */
  @Test
  void aSegmentThatNeverEnds() throws IOException {
    String endless = LIVE.replace("SEQUENCE:10", "SEQUENCE:11") + "#EXTINF:" + "9".repeat(400) + ",\n13.ts\n";
    server.route("/c.m3u8", TestServer.sequence(playlist(LIVE), playlist(LIVE), playlist(endless)));
    Run r = run("--watch", "2s", "-f", "json", server.base() + "/c.m3u8");
    assertTrue(r.code() < 2, "without --metrics: " + r.code() + ": " + r.err());
    server.route("/c.m3u8", TestServer.sequence(playlist(LIVE), playlist(LIVE), playlist(endless)));
    r = run("--watch", "2s", "--metrics", file.toString(), "-f", "json", server.base() + "/c.m3u8");
    assertTrue(r.code() < 2, r.code() + ": " + r.err());
    assertTrue(Files.readString(file).contains("hls_watch_running 0\n"));
  }

  // ---------------------------------------------------------------- usage

  @Test
  void theyNeedWatch() {
    for (List<String> option : List.of(List.of("--metrics", file.toString()), List.of("--webhook", server.base() + HOOK))) {
      Run r = run(option.get(0), option.get(1), server.base() + "/a.m3u8");
      assertEquals(2, r.code());
      assertTrue(r.err().contains(option.get(0) + " goes with --watch"), r.err());
      assertFalse(r.err().contains(SECRET), r.err());
    }
    assertFalse(Files.exists(file));
    assertEquals(List.of(), server.requests());
  }

  @Test
  void whatCantBeUsedIsToldBeforeAnythingIsLoaded() {
    Run r = run("--watch", "2s", "--metrics", work.resolve("missing/hls.prom").toString(), server.base() + "/a.m3u8");
    assertEquals(2, r.code(), r.err());
    assertTrue(r.err().contains("--metrics: cannot write"), r.err());
    r = run("--watch", "2s", "--webhook", "example.com/" + SECRET, server.base() + "/a.m3u8");
    assertEquals(2, r.code(), r.err());
    assertTrue(r.err().contains("--webhook: expects an http or https address, or env:NAME"), r.err());
    assertFalse(r.err().contains(SECRET), r.err());
    r = run("--watch", "2s", "--webhook", "env:HLS_TEST_NOT_SET", server.base() + "/a.m3u8");
    assertEquals(2, r.code(), r.err());
    assertTrue(r.err().contains("--webhook: the environment variable HLS_TEST_NOT_SET is not set"), r.err());
    assertEquals(List.of(), server.requests());
  }
}
