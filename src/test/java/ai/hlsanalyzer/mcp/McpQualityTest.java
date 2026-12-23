package ai.hlsanalyzer.mcp;

import static ai.hlsanalyzer.testutil.McpClient.META;
import static ai.hlsanalyzer.testutil.McpClient.result;
import static ai.hlsanalyzer.testutil.McpClient.talk;
import static ai.hlsanalyzer.testutil.McpClient.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.MeasuredMedia;
import ai.hlsanalyzer.testutil.MeasuredMedia.Quality;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The argument {@code quality} of analyze_stream. */
@Timeout(60)
class McpQualityTest {

  @TempDir
  Path dir;

  private MeasuredMedia media;
  private AnalyzerTools tools;

  @BeforeEach
  void makeStream() throws Exception {
    media = new MeasuredMedia(dir).stream("master.m3u8", 5, new Quality("low", 180, 100, 40), new Quality("waste", 360, 200, 40), new Quality("high", 720, 400, 99));
    tools = tools(media.ffprobe(), media.ffmpeg());
  }

  private AnalyzerTools tools(String ffprobe, String ffmpeg) {
    return new AnalyzerTools(dir, ffprobe, ffmpeg, Duration.ofSeconds(5));
  }

  private String analyze(String arguments, boolean error) throws Exception {
    JsonNode r = result(tools, "analyze_stream", "{\"url\":\"master.m3u8\"," + arguments + "}");
    assertEquals(error, r.get("isError").asBoolean(), r.toString());
    for (Path p : media.asked()) {
      assertFalse(Files.exists(p) || Files.exists(p.getParent()), p + " is left");
    }
    return text(r);
  }

  @Test
  void compares() throws Exception {
    String report = analyze("\"quality\":true,\"segments\":3", false);
    assertTrue(report.contains("QUALITY_NOT_BETTER") && report.contains("Picture quality") && report.contains("VMAF"), report);
    assertEquals(18, media.asked().size());
  }

  @Test
  void bothStreams() throws Exception {
    analyze("\"quality\":true,\"segments\":1,\"compare_with\":\"master.m3u8\"", false);
    assertEquals(12, media.asked().size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"quality\":false", "\"quality\":null", "\"segments\":1"})
  void doesNot(String arguments) throws Exception {
    assertFalse(analyze(arguments, false).contains("Picture quality"));
    assertEquals(List.of(), media.asked());
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"true\"", "1", "[]", "{}"})
  void notABoolean(String value) throws Exception {
    assertTrue(analyze("\"quality\":" + value, true).contains("\"quality\" must be true or false."));
  }

  @Test
  void whatItNeeds() throws Exception {
    assertTrue(analyze("\"quality\":true,\"segments\":0", true).contains("\"quality\" needs at least 1 segment."));
    tools = tools(media.ffprobe(), "/nonexistent");
    assertTrue(analyze("\"quality\":true", true).contains("\"quality\" needs ffmpeg with the filter libvmaf or ssim, which is not installed here."));
    analyze("\"quality\":false", false);
    tools = tools("/nonexistent", media.ffmpeg());
    assertTrue(analyze("\"quality\":true", true).contains("\"quality\" needs ffprobe, which is not installed here."));
    assertEquals(List.of(), media.asked());
  }

  @Test
  void theToolSaysThatItExists() throws Exception {
    JsonNode list = talk(tools, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{" + META + "}}").get(0).get("result").get("tools");
    JsonNode quality = list.get(0).get("inputSchema").get("properties").get("quality");
    assertEquals("boolean", quality.get("type").asText());
    assertFalse(quality.get("description").asText().isBlank());
  }
}
