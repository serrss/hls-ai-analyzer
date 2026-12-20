package ai.hlsanalyzer.mcp;

import static ai.hlsanalyzer.testutil.McpClient.META;
import static ai.hlsanalyzer.testutil.McpClient.result;
import static ai.hlsanalyzer.testutil.McpClient.talk;
import static ai.hlsanalyzer.testutil.McpClient.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.DecodedMedia;
import ai.hlsanalyzer.testutil.Pictures;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The argument {@code content} of analyze_stream. */
@Timeout(60)
@DisabledOnOs(OS.WINDOWS)
class McpContentTest {

  private static final String NOTE = "Picture and sound of the checked segments were decoded";

  @TempDir
  Path dir;

  private DecodedMedia media;
  private AnalyzerTools tools;

  @BeforeEach
  void makeStreams() throws Exception {
    media = new DecodedMedia(dir).quality("film", Pictures.moving(1), -20, 5).quality("late", Pictures.moving(1).later(1), -20, 5)
        .master("master.m3u8", "film", "late");
    tools = new AnalyzerTools(dir, media.ffprobe(), media.ffmpeg(), Duration.ofSeconds(5));
  }

  private String analyze(String arguments, boolean error) throws Exception {
    JsonNode r = result(tools, "analyze_stream", "{\"url\":\"master.m3u8\"," + arguments + "}");
    assertEquals(error, r.get("isError").asBoolean(), r.toString());
    return text(r);
  }

  /** A few segments next to each other say little, so they are spread. */
  @Test
  void decodes() throws Exception {
    String report = analyze("\"content\":true,\"segments\":3", false);
    assertTrue(report.contains("VARIANT_PICTURE_SHIFTED") && report.contains(NOTE), report);
    assertEquals(List.of("film0", "film2", "film4", "late0", "late2", "late4"), media.decoded());
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"content\":false", "\"content\":null", "\"segments\":1"})
  void doesNot(String arguments) throws Exception {
    String report = analyze(arguments, false);
    assertFalse(report.contains("VARIANT_PICTURE_SHIFTED") || report.contains(NOTE), report);
    assertEquals(List.of(), media.decoded());
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"true\"", "1", "[]", "{}"})
  void notABoolean(String value) throws Exception {
    assertTrue(analyze("\"content\":" + value, true).contains("\"content\" must be true or false."));
    assertEquals(List.of(), media.decoded());
  }

  @Test
  void withoutSegments() throws Exception {
    assertTrue(analyze("\"content\":true,\"segments\":0", true).contains("\"content\" needs at least 1 segment."));
    analyze("\"content\":false,\"segments\":0", false);
  }

  @Test
  void withoutFfmpeg() throws Exception {
    tools = new AnalyzerTools(dir, media.ffprobe(), "/nonexistent", Duration.ofSeconds(5));
    assertTrue(analyze("\"content\":true", true).contains("\"content\" needs ffmpeg, which is not installed here."));
    analyze("\"content\":false", false);
  }

  @Test
  void withoutFfprobe() throws Exception {
    tools = new AnalyzerTools(dir, "/nonexistent", media.ffmpeg(), Duration.ofSeconds(5));
    assertTrue(analyze("\"content\":true", true).contains("\"content\" needs ffprobe, which is not installed here."));
  }

  @Test
  void bothStreamsAreDecoded() throws Exception {
    analyze("\"content\":true,\"compare_with\":\"film.m3u8\"", false);
    assertEquals(List.of("film0", "film0", "late0"), media.decoded());
  }

  @Test
  void theToolSaysThatItExists() throws Exception {
    JsonNode list = talk(tools, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{" + META + "}}").get(0).get("result").get("tools");
    JsonNode content = list.get(0).get("inputSchema").get("properties").get("content");
    assertEquals("boolean", content.get("type").asText());
    assertFalse(content.get("description").asText().isBlank());
  }
}
