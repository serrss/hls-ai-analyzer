package ai.hlsanalyzer.mcp;

import static ai.hlsanalyzer.testutil.McpClient.call;
import static ai.hlsanalyzer.testutil.McpClient.result;
import static ai.hlsanalyzer.testutil.McpClient.talk;
import static ai.hlsanalyzer.testutil.McpClient.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Detour;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.McpClient;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code compare_with} of analyze_stream. It comes from the same place as the URL, so the same addresses are refused. */
@Timeout(60)
class McpCompareTest {

  private static final String MEDIA = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXTINF:6,\nb.ts\n#EXT-X-ENDLIST\n";
  private static final String SHORTER = MEDIA.replace("#EXTINF:6,\nb.ts\n", "");

  @TempDir
  Path dir;
  private TestServer server;
  private AnalyzerTools tools;

  @BeforeEach
  void start() throws Exception {
    server = TestServer.start();
    server.playlist("/new.m3u8", SHORTER).playlist("/old.m3u8", MEDIA);
    tools = new AnalyzerTools(dir, "/nonexistent", Duration.ofSeconds(5));
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private static String arguments(String url, Object compareWith) throws Exception {
    return McpClient.JSON.writeValueAsString(Map.of("segments", 0, "url", url, "compare_with", compareWith));
  }

  private JsonNode compare(String url, Object compareWith) throws Exception {
    return result(tools, "analyze_stream", arguments(url, compareWith));
  }

  private String report(String url, String compareWith) throws Exception {
    JsonNode r = compare(url, compareWith);
    assertFalse(r.path("isError").asBoolean(), r.toString());
    return text(r);
  }

  private String failure(Object compareWith) throws Exception {
    JsonNode r = compare(server.base() + "/new.m3u8", compareWith);
    assertTrue(r.path("isError").asBoolean(), r.toString());
    return text(r);
  }

  // ---------------------------------------------------------------- what it says

  @Test
  void theReportListsTheDifferences() throws Exception {
    String report = report(server.base() + "/new.m3u8", server.base() + "/old.m3u8");
    assertTrue(report.contains("## Compared with `" + server.base() + "/old.m3u8`\n\n1 difference.\n"), report);
    assertTrue(report.contains("| stream | Length: 12 s → 6 s |  |"), report);
  }

  @Test
  void aLocalFileAndARecording() throws Exception {
    Files.writeString(dir.resolve("old.m3u8"), MEDIA);
    assertTrue(report(server.base() + "/new.m3u8", "old.m3u8").contains("Length: 12 s → 6 s"));
    new Har().playlist("https://example.com/a.m3u8", SHORTER.strip().split("\n")).write(dir.resolve("s.har"));
    assertTrue(report("s.har", "old.m3u8").contains("Length: 12 s → 6 s"));
  }

  @Test
  void withoutItNothingIsCompared() throws Exception {
    JsonNode r = result(tools, "analyze_stream", "{\"segments\":0,\"url\":\"" + server.base() + "/new.m3u8\",\"compare_with\":null}");
    assertFalse(text(r).contains("Compared with"), text(r));
    assertEquals(1, server.requests().size());
  }

  @Test
  void theToolDescribesIt() {
    for (JsonNode tool : tools.list()) {
      if (tool.path("name").asText().equals("analyze_stream")) {
        assertEquals("string", tool.at("/inputSchema/properties/compare_with/type").asText());
        assertEquals("[\"url\"]", tool.at("/inputSchema/required").toString(), "it is optional");
      }
    }
  }

  // ---------------------------------------------------------------- what is refused

  @ParameterizedTest
  @ValueSource(strings = {"http://169.254.169.254/latest/meta-data/", "HTTP://169.254.0.1:80/", "http://user:canary@169.254.169.254/",
      "http://[::ffff:169.254.169.254]/", "http://[fe80::1%25lo0]/x", "http://2852039166/", "http://0xa9fea9fe/", "http://169.254.169.254./",
      "file://169.254.169.254/share/a.m3u8"})
  void linkLocalAddressesAreNotAsked(String url) throws Exception {
    String from = server.base() + "/new.m3u8";
    try (Detour all = new Detour(server)) {
      JsonNode r = compare(from, url);
      assertTrue(r.path("isError").asBoolean(), r.toString());
      assertFalse(r.toString().contains("canary"), r.toString());
      assertEquals(List.of(), server.requests().stream().filter(q -> !q.path().equals("/new.m3u8")).toList(), "only the stream may be asked");
    }
  }

  /** Only the address of the call is known before. The master playlist or a redirect can still name another one. */
  @Test
  void linkLocalAddressesInsideOfTheOtherStream() throws Exception {
    String metadata = "http://169.254.169.254/latest/meta-data/iam";
    server.route("/moved.m3u8", TestServer.redirect(302, metadata));
    server.playlist("/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n" + metadata + "\n");
    String from = server.base() + "/new.m3u8";
    try (Detour all = new Detour(server)) {
      assertTrue(compare(from, server.base() + "/moved.m3u8").path("isError").asBoolean());
      compare(from, server.base() + "/master.m3u8");
    }
    assertEquals(List.of(), server.requests("/latest/meta-data/iam"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"ftp://example.com/a.m3u8", "gopher://example.com/a", "jar:file:///a.jar!/b", "data://x"})
  void otherSchemes(String url) throws Exception {
    String why = failure(url);
    assertFalse(why.isBlank());
    if (!url.startsWith("jar:")) { // that one is taken for a path
      assertEquals("\"compare_with\" must be an http(s) URL or a local path.", why);
    }
    assertEquals(0, server.requests().stream().filter(r -> !r.path().equals("/new.m3u8")).count());
  }

  @ParameterizedTest
  @ValueSource(strings = {"s.har", "S.HAR"})
  void aRecording(String file) throws Exception {
    Files.writeString(dir.resolve(file), "{\"canary\":1}");
    assertEquals("\"compare_with\" must be a playlist, not a recording.", failure(file));
  }

  @Test
  void argumentsThatAreNoText() throws Exception {
    assertEquals("\"compare_with\" must be a text.", failure(5));
    assertEquals("\"compare_with\" must be a text.", failure(List.of("a.m3u8", "b.m3u8")));
    assertFalse(failure("").isBlank());
    assertFalse(failure("a\u0000b").isBlank());
  }

  // ---------------------------------------------------------------- what stays out of the answer

  @ParameterizedTest
  @ValueSource(strings = {"canary", "", " #EXTM3U8-canary\ncanary", "\uFEFFcanary", "#EXT-X-canary\n#EXTINF:1,canary\ncanary.ts", "#EXTM3U-canary"})
  void filesThatAreNoPlaylists(String content) throws Exception {
    Files.writeString(dir.resolve("secret"), content);
    List<JsonNode> all = talk(tools, call("1", "analyze_stream", arguments(server.base() + "/new.m3u8", "secret")));
    assertFalse(all.toString().contains("canary"), all.toString());
    JsonNode last = all.get(all.size() - 1).path("result");
    assertTrue(last.path("isError").asBoolean(), last.toString());
    assertTrue(text(last).contains("its first line is not #EXTM3U"), last.toString());
  }

  @Test
  void filesThatTheOtherPlaylistRefersTo() throws Exception {
    Files.writeString(dir.resolve("secret"), "canary-1\ncanary-2\n");
    String top = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n";
    Files.writeString(dir.resolve("old.m3u8"), top + "secret\n");
    server.playlist("/m.m3u8", top + "new.m3u8\n").playlist("/reads-files.m3u8", top + dir.resolve("secret").toUri() + "\n");
    List<JsonNode> all = talk(tools, call("1", "analyze_stream", arguments(server.base() + "/m.m3u8", "old.m3u8")),
        call("2", "analyze_stream", arguments(server.base() + "/m.m3u8", server.base() + "/reads-files.m3u8")));
    assertFalse(all.toString().contains("canary"), all.toString());
    assertTrue(all.toString().contains("1 of 1 media playlists were not loaded from both"), all.toString());
  }

  @Test
  void credentials() throws Exception {
    server.playlist("/m.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\nold.m3u8?token=canary1\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\n"
        + "gone.m3u8?X-Amz-Signature=canary2\n");
    String from = server.base() + "/new.m3u8";
    List<JsonNode> all = talk(tools, call("1", "analyze_stream", arguments(from, server.base() + "/m.m3u8?token=canary3")),
        call("2", "analyze_stream", arguments(from, server.base() + "/gone.m3u8?token=canary4")));
    assertFalse(all.toString().contains("canary"), all.toString());
    assertTrue(all.toString().contains("/m.m3u8?token=REDACTED"), all.toString());
  }
}
