package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.mcp.AnalyzerTools;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.McpClient;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --simulate} on the command line, and the argument {@code simulate} of the MCP server. */
@Timeout(60)
class SimulateCliTest {

  private static final String SECRET = "fake" + "-simulate-" + "19c4";
  private static final String MASTER = lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=3000000,CODECS=\"avc1.4d401f\",RESOLUTION=1280x720", "b.m3u8",
      "#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS=\"avc1.4d401f\",RESOLUTION=640x360", "a.m3u8");

  @TempDir
  Path dir;

  private TestServer server;

  private record Run(int code, String out, String err) {
    JsonNode json() throws IOException {
      return new ObjectMapper().readTree(out);
    }
  }

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start().playlist("/m.m3u8", MASTER).playlist("/a.m3u8", media("a")).playlist("/b.m3u8", media("b"));
    for (int i = 0; i < 20; i++) {
      server.route("/a" + i + ".ts", segment(i >= 8 && i < 14 ? 2_700_000 : 600_000)).route("/b" + i + ".ts", segment(2_000_000));
    }
  }

  @AfterEach
  void stop() {
    server.close();
  }

  /** Says how long it is. Whoever loads it gets a short answer. */
  private static TestServer.Handler segment(int length) {
    return ex -> {
      if (ex.getRequestMethod().equals("HEAD")) {
        ex.getResponseHeaders().set("Content-Length", String.valueOf(length));
        ex.sendResponseHeaders(200, -1);
      } else {
        TestServer.send(ex, 404, null, new byte[0]);
      }
    };
  }

  private static String media(String name) {
    StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n");
    for (int i = 0; i < 20; i++) {
      b.append("#EXTINF:6,\n").append(name).append(i).append(".ts\n");
    }
    return b.append("#EXT-X-ENDLIST\n").toString();
  }

  private Run run(String... args) {
    Main main = new Main();
    main.env = Map.of();
    main.workingDir = dir;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("--no-ai", "--segments", "0", "--ffprobe", dir.resolve("no-ffprobe").toString()));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private static List<String> codes(JsonNode report) {
    List<String> out = new ArrayList<>();
    report.get("findings").forEach(f -> out.add(f.get("code").asText()));
    return out;
  }

  @Test
  void severalConnections() throws Exception {
    Run r = run("-f", "json", "--simulate", "3g, 4g,train,1mbps,5mbps*30s+0*10s/100ms", server.uri("/m.m3u8").toString());
    JsonNode s = r.json().get("simulation");
    List<String> names = new ArrayList<>();
    s.get("connections").forEach(c -> names.add(c.get("network").asText()));
    assertEquals(List.of("3g", "4g", "train", "1mbps", "5mbps*30s+0*10s/100ms"), names);
    assertEquals(120, s.get("seconds").asDouble());
    assertTrue(codes(r.json()).contains("PLAYBACK_STALLS"), "a scene far above the bandwidth on 1 Mbps: " + codes(r.json()));
    assertEquals(40, server.requests().stream().filter(q -> q.path().endsWith(".ts") && q.method().equals("HEAD")).count());
    assertEquals(0, r.code(), "warnings don't fail by default: " + r.err());
    assertEquals(1, run("--fail-on", "warning", "--simulate", "1mbps", server.uri("/m.m3u8").toString()).code());
  }

  @Test
  void theTextReport() {
    Run r = run("--simulate", "4g", server.uri("/m.m3u8").toString());
    assertTrue(r.out().contains("Playback, simulated") && r.out().contains("4g (9.0 Mbps)  starts after "), r.out());
    assertTrue(r.err().contains("Asking for the size of 40 segments"), r.err());
  }

  @Test
  void withoutTheOptionNothingIsAsked() throws Exception {
    Run r = run("-f", "json", server.uri("/m.m3u8").toString());
    assertFalse(r.json().has("simulation"));
    assertTrue(server.requests().stream().noneMatch(q -> q.path().endsWith(".ts")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "5", "3g,,4g", "3g;4g", "5mbps*0s", "11gbps", "3g,3g,3g,3g,3g,3g,3g,3g,3g,3g,3g", "\u001b[31m", "5mbps*1s+,3g"})
  void aMistakeEndsBeforeAnyRequest(String value) {
    Run r = run("--simulate", value, server.uri("/m.m3u8").toString());
    assertEquals(2, r.code(), r.out());
    assertTrue(r.err().contains("--simulate"), r.err());
    assertFalse(r.err().contains("\u001b"), "control characters");
    assertEquals(List.of(), server.requests());
  }

  /** Only commas are not a connection, so it must not look as if the simulation had been done. */
  @Test
  void onlyCommas() {
    assertEquals(2, run("--simulate", ",", server.uri("/m.m3u8").toString()).code());
  }

  @Test
  void theHeadersGoWithTheQuestions() {
    Run r = run("--header", "Authorization: Bearer " + SECRET, "--simulate", "4g", server.uri("/m.m3u8").toString());
    List<TestServer.Request> asked = server.requests().stream().filter(q -> q.method().equals("HEAD")).toList();
    assertEquals(40, asked.size());
    assertTrue(asked.stream().allMatch(q -> ("Bearer " + SECRET).equals(q.header("Authorization"))));
    assertFalse((r.out() + r.err()).contains(SECRET));
  }

  @Test
  void localFiles() throws Exception {
    Files.writeString(dir.resolve("a.m3u8"), media("a"));
    for (int i = 0; i < 20; i++) {
      Files.write(dir.resolve("a" + i + ".ts"), new byte[7500]);
    }
    JsonNode q = run("-f", "json", "--simulate", "4g", dir.resolve("a.m3u8").toString()).json().get("simulation").get("qualities").get(0);
    assertEquals("the only quality", q.get("name").asText());
    assertEquals(10, q.get("averageKbps").asInt());
  }

  @Test
  void recordings() throws Exception {
    String base = "https://cdn.example.com/live/";
    Har har = new Har().playlist(base + "m.m3u8", MASTER.split("\n")).playlist(base + "a.m3u8", media("a").split("\n"));
    for (int i = 0; i < 20; i++) {
      har.media(base + "a" + i + ".ts", new byte[7500], 0.1);
    }
    Run r = run("-f", "json", "--simulate", "4g", har.write(dir.resolve("s.har")).toString());
    JsonNode s = r.json().get("simulation");
    assertEquals(List.of("640x360"), s.get("qualities").findValuesAsText("name"), "the other playlist isn't in the recording");
    assertEquals(10, s.get("qualities").get(0).get("averageKbps").asInt());
  }

  @Test
  void nothingToPlay() throws Exception {
    server.playlist("/none.m3u8", lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=3000000,CODECS=\"avc1.4d401f\"", "missing.m3u8"));
    Run r = run("-f", "json", "--simulate", "4g", server.uri("/none.m3u8").toString());
    assertFalse(r.json().has("simulation"));
    assertTrue(r.json().get("notes").toString().contains("Nothing to play"), r.out());
  }

  @Test
  void htmlAndMarkdown() {
    for (String format : List.of("html", "markdown")) {
      assertTrue(run("-f", format, "--simulate", "3g,train", server.uri("/m.m3u8").toString()).out().contains("Playback, simulated"), format);
    }
  }

  // ---------------------------------------------------------------- MCP

  private JsonNode tool(String arguments) throws Exception {
    Files.writeString(dir.resolve("a.m3u8"), media("a"));
    return McpClient.result(new AnalyzerTools(dir, dir.resolve("no-ffprobe").toString(), dir.resolve("no-ffmpeg").toString(), Duration.ofSeconds(5)), "analyze_stream",
        "{\"url\":\"a.m3u8\",\"segments\":0," + arguments + "}");
  }

  @Test
  void overMcp() throws Exception {
    JsonNode r = tool("\"simulate\":\"3g,5mbps*30s+0*10s\"");
    assertFalse(r.get("isError").asBoolean(), r.toString());
    String text = McpClient.text(r);
    assertTrue(text.contains("## Playback, simulated") && text.contains("| 3g (1.6 Mbps) | ") && text.contains("| 5mbps"), text);
    assertFalse(McpClient.text(tool("\"simulate\":null")).contains("Playback, simulated"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"5\"", "\"3g,,4g\"", "\"3g,3g,3g,3g,3g,3g,3g,3g,3g,3g,3g\"", "5", "[\"3g\"]"})
  void aMistakeOverMcp(String value) throws Exception {
    JsonNode r = tool("\"simulate\":" + value);
    assertTrue(r.get("isError").asBoolean(), r.toString());
    assertTrue(McpClient.text(r).contains("\"simulate\""), McpClient.text(r));
  }
}
