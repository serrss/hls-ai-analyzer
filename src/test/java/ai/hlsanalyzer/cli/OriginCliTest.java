package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --origin} through the command line, with one server for the playlists and another one for the segments. */
class OriginCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PAGE = "https://www.example.com";

  @TempDir
  Path work;

  private TestServer origin;
  private TestServer cdn;

  private record Run(int code, String out, String err) {
    JsonNode json() throws IOException {
      assertFalse(out.isEmpty(), err);
      return JSON.readTree(out);
    }
  }

  @BeforeEach
  void start() throws IOException {
    origin = TestServer.start();
    cdn = TestServer.start();
    file(origin, "/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\nv.m3u8\n", "*");
    file(origin, "/v.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n" + cdn.base() + "/1.ts\n#EXTINF:6,\n" + cdn.base() + "/2.ts\n#EXT-X-ENDLIST\n", "*");
    file(cdn, "/1.ts", "x", "*");
    file(cdn, "/2.ts", "x", "*");
  }

  @AfterEach
  void stop() {
    origin.close();
    cdn.close();
  }

  /** @param allowed the page that may load the file, or null */
  private static void file(TestServer server, String path, String body, String allowed) {
    server.route(path, ex -> {
      if (allowed != null) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", allowed);
      }
      TestServer.send(ex, 200, path.endsWith(".ts") ? "video/mp2t" : "application/vnd.apple.mpegurl", body.getBytes(StandardCharsets.UTF_8));
    });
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
    List<String> all = new ArrayList<>(List.of("--no-ai", "-q", "--segments", "0"));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private String master() {
    return origin.uri("/master.m3u8").toString();
  }

  private static List<String> texts(JsonNode list, String field, String prefix) {
    return StreamSupport.stream(list.spliterator(), false).map(n -> field == null ? n.asText() : n.get(field).asText()).filter(s -> s.startsWith(prefix)).toList();
  }

  private static List<String> pages(TestServer server) {
    return server.requests().stream().map(r -> r.header("Origin")).filter(h -> h != null).distinct().toList();
  }

  // ---------------------------------------------------------------- the check

  @Test
  void aStreamThatPagesMayLoad() throws Exception {
    Run r = run("--origin", PAGE, "-f", "json", master());
    assertEquals(Main.EXIT_OK, r.code(), r.err());
    assertEquals(List.of(), texts(r.json().get("findings"), "code", "CORS_"));
    assertEquals(List.of("--origin: requested 2 file(s) from " + origin.base() + ", " + cdn.base() + " the way a browser does for a page on " + PAGE + "."),
        texts(r.json().get("notes"), null, "--origin"));
    assertEquals(List.of(PAGE), pages(origin));
    assertEquals(List.of(PAGE), pages(cdn));
  }

  @Test
  void aStreamThatPagesMayNotLoad() {
    file(cdn, "/1.ts", "x", null);
    Run r = run("--origin", PAGE + "/player/index.html?autoplay=1", master());
    assertEquals(Main.EXIT_FINDINGS, r.code());
    String text = r.out().replaceAll("\\s+", " ");
    assertTrue(text.contains("CORS_BLOCKED"), r.out());
    assertTrue(text.contains("Browsers don't let a page on " + PAGE + " load the segments from " + cdn.base()
        + ": the answer has no Access-Control-Allow-Origin."), r.out());
  }

  @Test
  void plainHttpOnAnEncryptedPage() throws Exception {
    file(origin, "/v.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nhttp://cdn.example.net/1.ts\n#EXT-X-ENDLIST\n", "*");
    Run r = run("--origin", PAGE, "-f", "json", master());
    assertEquals(Main.EXIT_FINDINGS, r.code());
    assertEquals(List.of("MIXED_CONTENT_BLOCKED"), texts(r.json().get("findings"), "code", "MIXED_"));
  }

  /** Servers and their logs must not see a page that nobody has named. */
  @Test
  void withoutTheOptionNoPageIsNamed() throws Exception {
    file(cdn, "/1.ts", "x", null);
    Run r = run("-f", "json", "--segments", "1", master());
    assertEquals(List.of(), texts(r.json().get("findings"), "code", "CORS_"));
    assertEquals(List.of(), texts(r.json().path("notes"), null, "--origin"));
    assertEquals(List.of(), pages(origin));
    assertEquals(List.of(), pages(cdn));
  }

  @Test
  void eachStreamOfAList() throws Exception {
    file(origin, "/other.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n1.ts\n#EXT-X-ENDLIST\n", null);
    Files.writeString(work.resolve("list.txt"), master() + " good\n" + origin.uri("/other.m3u8") + " bad\n");
    Run r = run("--origin", PAGE, "-f", "json", "--streams", "list.txt");
    assertEquals(Main.EXIT_FINDINGS, r.code(), r.err());
    JsonNode streams = r.json().get("streams");
    assertEquals(List.of(), texts(streams.get(0).get("report").get("findings"), "code", "CORS_"));
    assertEquals(List.of("CORS_BLOCKED"), texts(streams.get(1).get("report").get("findings"), "code", "CORS_"));
  }

  // ---------------------------------------------------------------- what it needs

  private void unusable(Run r, String message) {
    assertEquals(Main.EXIT_USAGE, r.code(), r.out());
    assertEquals("hls-analyzer: " + message, r.err().strip());
    assertEquals("", r.out());
    assertEquals(List.of(), origin.requests());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "*", "null", "www.example.com", "localhost:3000", "https://", "https://www example.com", "file:///tmp/player.html",
      "ftp://www.example.com"})
  void aValueThatIsNoPage(String page) {
    unusable(run("--origin", page, master()), "--origin expects the address of a web page, such as https://www.example.com");
    unusable(run("--origin=" + page, "--streams", "list.txt"), "--origin expects the address of a web page, such as https://www.example.com");
  }

  private Path recording() {
    return new Har().playlist("https://video.example.com/a.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "1.ts", "#EXT-X-ENDLIST")
        .media("https://video.example.com/1.ts", new byte[] {0x47}, 0.1).write(work.resolve("player.har"));
  }

  @Test
  void aRecordingHasNoServersToAsk() {
    recording();
    unusable(run("--origin", PAGE, "player.har"), "--origin doesn't go with a recording: nothing is requested from the network");
  }

  /** In a list, a recording is checked like the others, but its report must not say that servers were asked. */
  @Test
  void aRecordingInAList() throws Exception {
    recording();
    Files.writeString(work.resolve("list.txt"), "player.har recorded\n" + master() + " live\n");
    JsonNode streams = run("--origin", PAGE, "-f", "json", "--streams", "list.txt").json().get("streams");
    assertEquals(1, texts(streams.get(1).get("report").get("notes"), null, "--origin: requested 2 file(s)").size());
    List<String> notes = texts(streams.get(0).get("report").path("notes"), null, "--origin");
    assertTrue(notes.stream().noneMatch(n -> n.startsWith("--origin: requested") || n.contains("can't be loaded")), notes.toString());
  }
}
