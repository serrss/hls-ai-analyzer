package ai.hlsanalyzer.mcp;

import static ai.hlsanalyzer.testutil.Fmp4.fragment;
import static ai.hlsanalyzer.testutil.Fmp4.pictures;
import static ai.hlsanalyzer.testutil.Fmp4.traf;
import static ai.hlsanalyzer.testutil.Fmp4.video;
import static ai.hlsanalyzer.testutil.McpClient.META;
import static ai.hlsanalyzer.testutil.McpClient.result;
import static ai.hlsanalyzer.testutil.McpClient.talk;
import static ai.hlsanalyzer.testutil.McpClient.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Fmp4;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The argument {@code profile} of analyze_stream. */
@Timeout(60)
class McpProfileTest {

  @TempDir
  Path dir;

  private AnalyzerTools tools;

  @BeforeEach
  void makeStream() throws Exception {
    Files.write(dir.resolve("init.mp4"), Fmp4.init(video(1)));
    Files.write(dir.resolve("a.m4s"), fragment(traf(1, 0L, pictures())));
    Files.writeString(dir.resolve("a.m3u8"), "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:1\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:0.1,\na.m4s\n"
        + "#EXT-X-ENDLIST\n");
    tools = new AnalyzerTools(dir, "/nonexistent", Duration.ofSeconds(5));
  }

  private String analyze(String profile, boolean error) throws Exception {
    JsonNode r = result(tools, "analyze_stream", "{\"url\":\"a.m3u8\"" + (profile == null ? "" : ",\"profile\":" + profile) + "}");
    assertEquals(error, r.get("isError").asBoolean(), r.toString());
    return text(r);
  }

  @Test
  void cmaf() throws Exception {
    String report = analyze("\"cmaf\"", false);
    assertTrue(report.contains("CMAF_BRAND_MISSING") && report.contains("--profile cmaf"), report);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"none\"", "\"apple\"", "null"})
  void others(String profile) throws Exception {
    assertFalse(analyze(profile, false).contains("CMAF_"));
    assertFalse(analyze(null, false).contains("CMAF_"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"dash\"", "\"CMAF\"", "\"\"", "\"cmaf \""})
  void unknown(String profile) throws Exception {
    assertTrue(analyze(profile, true).contains("\"profile\" must be none, apple or cmaf."));
  }

  @Test
  void theDescriptionListsThem() throws Exception {
    JsonNode answer = talk(tools, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{" + META + "}}").get(0);
    JsonNode tool = StreamSupport.stream(answer.get("result").get("tools").spliterator(), false).filter(t -> t.get("name").asText().equals("analyze_stream"))
        .findFirst().orElseThrow();
    assertEquals("[\"none\",\"apple\",\"cmaf\"]", tool.at("/inputSchema/properties/profile/enum").toString());
  }
}
