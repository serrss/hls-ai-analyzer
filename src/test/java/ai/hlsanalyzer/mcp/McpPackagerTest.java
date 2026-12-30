package ai.hlsanalyzer.mcp;

import static ai.hlsanalyzer.testutil.McpClient.result;
import static ai.hlsanalyzer.testutil.McpClient.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.packager.Packagers;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The argument {@code packager} of analyze_stream, and what explain_check says about the settings. */
@Timeout(60)
class McpPackagerTest {

  private static final String MADE = "Made with Bento4 mp4-hls.py 1.2.0r639, says a comment in the playlist.";

  /** With a tag that no player reads anymore. */
  private static final String PLAYLIST = "#EXTM3U\n# Created with Bento4 mp4-hls.py version 1.2.0r639\n#EXT-X-TARGETDURATION:6\n"
      + "#EXT-X-ALLOW-CACHE:NO\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n";

  @TempDir
  Path dir;

  private AnalyzerTools tools;

  @BeforeEach
  void makeStream() throws Exception {
    Files.writeString(dir.resolve("a.m3u8"), PLAYLIST);
    tools = new AnalyzerTools(dir, "/nonexistent", Duration.ofSeconds(5));
  }

  private String analyze(String packager, boolean error) throws Exception {
    JsonNode r = result(tools, "analyze_stream", "{\"url\":\"a.m3u8\",\"segments\":0" + (packager == null ? "" : ",\"packager\":" + packager) + "}");
    assertEquals(error, r.get("isError").asBoolean(), r.toString());
    return text(r);
  }

  private static List<String> tables(String report) {
    return report.lines().filter(l -> l.startsWith("## What to change in ")).map(l -> l.substring(21)).toList();
  }

  @ParameterizedTest
  @ValueSource(strings = {"null", "\"auto\""})
  void theOneThatTheStreamNames(String packager) throws Exception {
    String report = analyze(packager, false);
    assertEquals(analyze(null, false).replaceAll("(?m)^.* in \\d.*s\\..*$", ""), report.replaceAll("(?m)^.* in \\d.*s\\..*$", ""));
    assertTrue(report.contains(MADE), report);
    assertEquals(List.of("Bento4"), tables(report));
    assertTrue(report.contains("| `DEPRECATED_TAG` | No `--allow-cache` for `mp42hls`. |"), report);
  }

  @Test
  void otherPrograms() throws Exception {
    String report = analyze("\"mediaconvert,ffmpeg\"", false);
    assertEquals(List.of("AWS Elemental MediaConvert", "FFmpeg"), tables(report));
    assertFalse(report.contains("Made with"), report);
    assertTrue(analyze("\"shaka\"", false).contains("No setting of Shaka Packager is known for what was found"), report);
  }

  @Test
  void none() throws Exception {
    String report = analyze("\"none\"", false);
    assertTrue(report.contains("DEPRECATED_TAG"), report);
    assertFalse(report.contains("Made with") || report.contains("What to change"), report);
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
      "nginx"        | "packager": 'nginx' isn't one of auto, none, ffmpeg, shaka-packager, bento4, mediaconvert.
      "ffmpeg,nginx" | "packager": 'nginx' isn't one of auto, none, ffmpeg, shaka-packager, bento4, mediaconvert.
      ""             | "packager": '' isn't one of auto, none, ffmpeg, shaka-packager, bento4, mediaconvert.
      ["ffmpeg"]     | "packager" must be a text.
      1              | "packager" must be a text.
      """)
  void wrongValues(String packager, String message) throws Exception {
    assertEquals(message, analyze(packager, true));
  }

  /** The report only has the first findings, but what to change is about all of them. */
  @Test
  void aLongReport() throws Exception {
    String many = String.join("", IntStream.range(0, 80).mapToObj(i -> "#EXT-X-OF-MY-OWN-" + i + "\n").toList());
    Files.writeString(dir.resolve("a.m3u8"), PLAYLIST.replace("#EXT-X-TARGET", many + "#EXT-X-TARGET"));
    String report = analyze(null, false);
    assertTrue(report.contains("Only the first ") && !report.contains("| INFO | `DEPRECATED_TAG`"), report);
    assertTrue(report.contains("| `DEPRECATED_TAG` | No `--allow-cache`"), report);
  }

  @Test
  void explainCheck() throws Exception {
    String text = text(result(tools, "explain_check", "{\"code\":\"codecs_missing\"}"));
    assertTrue(text.endsWith("\n\nWhat to change:\n- FFmpeg: " + Packagers.settings("CODECS_MISSING").get("FFmpeg")
        + "\n\nhttps://hls-ai-analyzer.com/checks/CODECS_MISSING"), text);
    String all = text(result(tools, "explain_check", "{\"code\":\"APPLE_IFRAMES_MISSING\"}"));
    assertEquals(List.of("- FFmpeg", "- Shaka Packager", "- Bento4", "- AWS Elemental MediaConvert"),
        all.lines().filter(l -> l.startsWith("- ") && l.contains(": ")).map(l -> l.substring(0, l.indexOf(':'))).toList());
  }
}
