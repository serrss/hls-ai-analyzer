package ai.hlsanalyzer.mcp;

import static ai.hlsanalyzer.testutil.McpClient.initialize;
import static ai.hlsanalyzer.testutil.McpClient.result;
import static ai.hlsanalyzer.testutil.McpClient.talk;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ai.hlsanalyzer.testutil.Detour;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Bugs that were fixed in the MCP server. */
@Timeout(60)
class McpRegressionTest {

  private static final String METADATA = "http://169.254.169.254/latest/meta-data/iam";
  private static final String SECRET_PATH = "/latest/meta-data/iam";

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

  /** Requests to other hosts end at the test server too, so it sees what would have been asked. */
  private void metadataIsNotAsked(String url) throws Exception {
    try (Detour all = new Detour(server)) {
      result(tools, "analyze_stream", "{\"segments\":1,\"url\":\"" + url + "\"}");
    }
    assertEquals(List.of(), server.requests(SECRET_PATH), "requests to " + METADATA);
  }

  /** Only the URL of the call is checked. From there on, everything is allowed when it is local or on a private network. */
  @Test
  void aRedirectToTheMetadataService() throws Exception {
    server.route("/live.m3u8", TestServer.redirect(302, METADATA));
    metadataIsNotAsked(server.base() + "/live.m3u8");
  }

  /** A file that came with a repository or a download, which the assistant is asked to look at. */
  @ParameterizedTest
  @ValueSource(strings = {"#EXT-X-STREAM-INF:BANDWIDTH=1000000~" + METADATA,
      "#EXT-X-TARGETDURATION:6~#EXTINF:6,~" + METADATA + "~#EXT-X-ENDLIST",
      "#EXT-X-CONTENT-STEERING:SERVER-URI=\"" + METADATA + "\"~#EXT-X-STREAM-INF:BANDWIDTH=1000000~none.m3u8"})
  void aLocalPlaylistThatLeadsToTheMetadataService(String lines) throws Exception {
    Files.writeString(dir.resolve("a.m3u8"), "#EXTM3U\n" + lines.replace('~', '\n') + "\n");
    metadataIsNotAsked("a.m3u8");
  }

  /** The services of AWS over IPv6 and of Alibaba Cloud, and 169.254.169.254 inside of IPv6 addresses (NAT64, 6to4). */
  @ParameterizedTest
  @ValueSource(strings = {"[fd00:ec2::254]", "100.100.100.200", "[64:ff9b::a9fe:a9fe]", "[2002:a9fe:a9fe::]", "[::169.254.169.254]"})
  void otherAddressesOfMetadataServices(String host) throws Exception {
    metadataIsNotAsked("http://" + host + SECRET_PATH);
  }

  /** MCP 2025-03-26, which the server agrees to speak: "MUST support receiving JSON-RPC batches". */
  @Test
  void batchesOfTheVersionThatHasThem() throws Exception {
    List<JsonNode> a = talk(tools, initialize("2025-03-26"),
        "[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"},{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}]");
    assertEquals("2025-03-26", a.get(0).get("result").get("protocolVersion").asText());
    List<String> answered = a.stream().skip(1).flatMap(m -> m.isArray() ? StreamSupport.stream(m.spliterator(), false)
        : Stream.of(m)).filter(m -> m.has("result")).map(m -> m.get("id").asText()).sorted().toList();
    assertEquals(List.of("1", "2"), answered, a.toString());
  }

  /** JSON-RPC 2.0 §5: this is a response to a message without a usable ID. Two sides that answer it never stop. */
  @Test
  void anErrorOfTheClientGetsNoAnswer() throws Exception {
    assertEquals(List.of(), talk(tools, "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32700,\"message\":\"Parse error\"}}"));
  }

  /** The schema says "integer", and for JSON Schema 0.0 is one (2020-12, §4.2.3). Some clients send all numbers like that. */
  @Test
  void wholeNumbersWithAPoint() throws Exception {
    Files.writeString(dir.resolve("a.m3u8"), "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n");
    JsonNode r = result(tools, "analyze_stream", "{\"url\":\"a.m3u8\",\"segments\":0.0}");
    assertFalse(r.get("isError").asBoolean(), r.toString());
  }
}
