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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The URL may come from something that the assistant has read. So addresses that hand out credentials are refused, files
 * that are no playlists aren't quoted, and credentials never get into an answer.
 */
@Timeout(60)
class McpSafetyTest {

  private static final String MEDIA = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n";

  @TempDir
  Path dir;
  private TestServer server;
  private AnalyzerTools tools;

  @BeforeEach
  void start() throws Exception {
    server = TestServer.start();
    tools = new AnalyzerTools(dir, "/nonexistent", Duration.ofSeconds(5));
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private JsonNode analyze(String url) throws Exception {
    return result(tools, "analyze_stream", "{\"segments\":0,\"url\":" + McpClient.JSON.writeValueAsString(url) + "}");
  }

  private String failure(String url) throws Exception {
    JsonNode r = analyze(url);
    assertTrue(r.get("isError").asBoolean(), r.toString());
    return text(r);
  }

  // ---------------------------------------------------------------- addresses

  @ParameterizedTest
  @ValueSource(strings = {"http://169.254.169.254/latest/meta-data/", "HTTP://169.254.0.1:80/", "http://user:canary@169.254.169.254/",
      "http://[::ffff:169.254.169.254]/", "http://[::ffff:a9fe:a9fe]/", "http://[fe80::1%25lo0]/x", "http://[FE80:0:0:0::9]:80/x",
      "http://2852039166/", "http://0xa9fea9fe/", "http://169.254.43518/", "http://0251.0376.0251.0376/", "http://169.254.169.254./",
      "http://169.254.169.254\\@example.com/", "http://169.254.169.254#@example.com/", "file://169.254.169.254/share/a.m3u8"})
  void linkLocalAddressesAreNotAsked(String url) throws Exception {
    try (Detour all = new Detour(server)) {
      assertFalse(failure(url).contains("canary"));
      assertEquals(List.of(), server.requests());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"gopher://example.com/a", "jar:file:///a.jar!/b", "javascript:alert(1)", "file:", "http:", "http://", "//", "http:///a",
      "file:///dev/null", ".", "/", "\u0000", "a\u0000b.m3u8"})
  void addressesThatAreNone(String url) throws Exception {
    assertFalse(failure(url).isBlank());
  }

  @Test
  void playlistsFromTheNetworkCannotReadFiles() throws Exception {
    Path secret = Files.writeString(dir.resolve("local.m3u8"), MEDIA);
    server.playlist("/m.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n" + secret.toUri() + "\n");
    String report = text(analyze(server.base() + "/m.m3u8"));
    assertTrue(report.contains("refusing to read a local file"), report);
  }

  // ---------------------------------------------------------------- files

  @ParameterizedTest
  @ValueSource(strings = {"", "\n", "canary", " #EXTM3U8-canary\ncanary", "\uFEFFcanary", "#EXT-X-canary\n#EXTINF:1,canary\ncanary.ts",
      "#EXTM3U-canary\ncanary"})
  void filesThatAreNoPlaylists(String content) throws Exception {
    Files.writeString(dir.resolve("f"), content);
    assertEquals("This is not an HLS playlist: its first line is not #EXTM3U.", failure("f"));
  }

  @Test
  void filesThatAPlaylistRefersTo() throws Exception {
    Files.writeString(dir.resolve("secret"), "canary-1\ncanary-2\n");
    Files.writeString(dir.resolve("m.m3u8"), "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\nsecret\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\n"
        + "v.m3u8\n");
    Files.writeString(dir.resolve("v.m3u8"), "#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:6\n#EXT-X-KEY:METHOD=AES-128,URI=\"secret\"\n"
        + "#EXTINF:6,\nsecret\n#EXT-X-KEY:METHOD=NONE\n#EXT-X-MAP:URI=\"secret\"\n#EXTINF:6,\nsecret\n#EXT-X-ENDLIST\n");
    List<JsonNode> all = talk(tools, call("1", "analyze_stream", "{\"url\":\"m.m3u8\",\"segments\":5}"));
    assertFalse(all.toString().contains("canary"), all.toString());
    assertTrue(all.toString().contains("NOT_A_PLAYLIST_RESPONSE"), all.toString());
  }

  // ---------------------------------------------------------------- credentials

  @Test
  void credentialsStayOutOfReportsAndProgress() throws Exception {
    String manifest = "%7B%22VERSION%22:1,%22PATHWAY-PRIORITY%22:%5B%22C%22,%22A%22%5D,%22PATHWAY-CLONES%22:%5B%7B%22ID%22:%22C%22,"
        + "%22BASE-ID%22:%22A%22,%22URI-REPLACEMENT%22:%7B%22PARAMS%22:%7B%22token%22:%22canary1%22%7D%7D%7D%5D%7D";
    server.playlist("/m.m3u8", "#EXTM3U\n#EXT-X-CONTENT-STEERING:SERVER-URI=\"data:application/json," + manifest + "\"\n"
        + "#EXT-X-STREAM-INF:BANDWIDTH=1000000,PATHWAY-ID=\"A\"\nv.m3u8?hdnts=exp=1~acl=/*~hmac=canary2\n"
        + "#EXT-X-STREAM-INF:BANDWIDTH=2000000,PATHWAY-ID=\"B\"\nhttp://me:canary3@127.0.0.1:" + server.port() + "/x.m3u8\n"
        + "#EXT-X-STREAM-INF:BANDWIDTH=3000000,PATHWAY-ID=\"B\"\ngone.m3u8?X-Amz-Signature=canary4&Policy=canary5\n");
    server.playlist("/v.m3u8", MEDIA.replace("#EXTINF:6,", "#EXTINF:60,").replace("a.ts", "a.ts?sig=canary6")
        + "#EXT-X-UNKNOWN:URI=\"https://example.com/?access_token=canary7\"\n");
    List<JsonNode> all = talk(tools, call("1", "analyze_stream", "{\"segments\":1,\"url\":\"" + server.base() + "/m.m3u8?token=canary0\"}"));
    assertTrue(all.size() > 4, "it reports its progress");
    assertFalse(all.toString().contains("canary"), all.toString());
    String report = text(all.get(all.size() - 1).get("result"));
    assertTrue(report.contains("token=REDACTED") && report.contains("hdnts=REDACTED"), report);
    assertTrue(server.requests("/m.m3u8").get(0).query().contains("canary0"), "the request itself has it");
  }

  @ParameterizedTest
  @ValueSource(strings = {"http://[bad?token=canary", "ftp://example.com/?token=canary", "/loop?token=canary"})
  void credentialsStayOutOfErrors(String location) throws Exception {
    server.route("/loop", TestServer.redirect(302, location));
    assertFalse(failure(server.base() + "/loop?token=canary").contains("canary"));
  }

  @Test
  void credentialsInARecording() throws Exception {
    Har har = new Har().playlist("https://example.com/a.m3u8?token=canary1", MEDIA.strip().split("\n"))
        .playlist("https://example.com/b.m3u8?token=canary2", MEDIA.strip().split("\n")).failed("https://example.com/a.ts?sig=canary3", 403);
    har.write(dir.resolve("s.har"));
    String report = text(analyze("s.har"));
    assertTrue(report.contains("other stream(s)"), report);
    assertFalse(report.contains("canary"), report);
    new Har().failed("https://example.com/a.m3u8?token=canary", 403).write(dir.resolve("failed.har"));
    assertFalse(failure("failed.har").contains("canary"));
  }

  // ---------------------------------------------------------------- time

  @Test
  void aCanceledAnalysisStops() throws Exception {
    server.route("/hang.m3u8", server.hang());
    AnalyzerTools patient = new AnalyzerTools(dir, "/nonexistent", Duration.ofSeconds(50));
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (PipedOutputStream client = new PipedOutputStream(); PipedInputStream in = new PipedInputStream(client)) {
      Thread mcp = new Thread(() -> {
        try {
          new McpServer(patient, "", out).run(in, 50);
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      });
      mcp.start();
      client.write((call("1", "analyze_stream", "{\"url\":\"" + server.base() + "/hang.m3u8\"}") + "\n").getBytes(StandardCharsets.UTF_8));
      client.flush();
      long limit = System.nanoTime() + Duration.ofSeconds(20).toNanos();
      while (server.requests().isEmpty() && System.nanoTime() < limit) {
        Thread.sleep(10);
      }
      assertEquals(1, server.requests().size());
      client.write("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":1}}\n".getBytes(StandardCharsets.UTF_8));
      client.close();
      mcp.join(10_000);
      assertFalse(mcp.isAlive(), "the server doesn't wait for the stream");
    }
    assertTrue(McpClient.parse(out).stream().noneMatch(m -> m.has("id")), out.toString(StandardCharsets.UTF_8));
  }
}
