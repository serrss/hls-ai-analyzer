package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Pictures.BLACK;
import static ai.hlsanalyzer.testutil.Pictures.moving;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.DecodedMedia;
import ai.hlsanalyzer.testutil.Pictures.Scene;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** {@code --content} through the command line. */
@Timeout(60)
@DisabledOnOs(OS.WINDOWS)
class ContentCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String NOTE = "Picture and sound of the checked segments were decoded, too (--content).";
  private static final Scene FILM = moving(1);

  @TempDir
  Path work;

  private DecodedMedia media;

  private record Run(int code, String out, String err) {}

  @BeforeEach
  void makeStreams() throws IOException {
    media = new DecodedMedia(work).quality("low", FILM, -20, 2).quality("high", FILM, -20, 2).quality("late", FILM.later(1), -26, 2)
        .master("good.m3u8", "low", "high").master("bad.m3u8", "low", "high", "late");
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
    List<String> all = new ArrayList<>(List.of("--no-ai", "-q", "--ffprobe", media.ffprobe(), "--ffmpeg", media.ffmpeg()));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private static List<String> codes(JsonNode findings) {
    return StreamSupport.stream(findings.spliterator(), false).map(f -> f.get("code").asText()).filter(c -> c.startsWith("VARIANT_PICTURE_")
        || c.startsWith("PICTURE_") || c.startsWith("LOUDNESS_") || c.startsWith("SOUND_")).sorted().toList();
  }

  // ---------------------------------------------------------------- what it needs

  @Test
  void withoutSegments() throws IOException {
    Run r = run("--content", "--segments", "0", "good.m3u8");
    assertEquals(Main.EXIT_USAGE, r.code());
    assertEquals("hls-analyzer: --content needs segments to decode, so it doesn't go with --segments 0", r.err().strip());
    assertEquals("", r.out());
  }

  @Test
  void withoutFfmpeg() throws IOException {
    Run r = run("--content", "--ffmpeg", "/nonexistent", "good.m3u8");
    assertEquals(Main.EXIT_USAGE, r.code());
    assertEquals("hls-analyzer: --content needs ffmpeg, which was not found (--ffmpeg PATH says where it is)", r.err().strip());
    assertEquals("", r.out());
  }

  @Test
  void ffmpegIsOnlyNeededForIt() throws IOException {
    Run r = run("--ffmpeg", "/nonexistent", "good.m3u8");
    assertFalse(r.code() == Main.EXIT_USAGE, r.err());
    assertFalse(r.out().contains(NOTE), r.out());
    run("good.m3u8");
    assertEquals(List.of(), media.decoded(), "nothing asked for it");
  }

  /** Without it, nothing would be decoded, and the report would look as if all were well. */
  @Test
  void withoutFfprobe() throws IOException {
    Run r = run("--content", "--ffprobe", "/nonexistent", "good.m3u8");
    assertEquals(Main.EXIT_USAGE, r.code());
    assertEquals("hls-analyzer: --content needs ffprobe, which was not found (--ffprobe PATH says where it is)", r.err().strip());
    assertEquals("", r.out());
    assertEquals(List.of(), media.decoded());
  }

  // ---------------------------------------------------------------- reports

  @Test
  void theTextReport() throws IOException {
    Run r = run("--content", "good.m3u8");
    assertTrue(r.out().contains(NOTE), r.out());
    assertTrue(r.out().contains("-20.0 LUFS"), r.out());
    assertEquals(List.of("high0", "low0"), media.decoded());
  }

  @Test
  void theJsonReport() throws IOException {
    Run r = run("--content", "--segments", "2", "-f", "json", "bad.m3u8");
    JsonNode report = JSON.readTree(r.out());
    assertEquals(List.of("LOUDNESS_DIFFERS", "VARIANT_PICTURE_SHIFTED"), codes(report.get("findings")), r.out());
    int segments = 0;
    for (JsonNode c : report.findValues("content")) {
      assertEquals(4.0, c.get("seconds").asDouble());
      assertEquals(0.0, c.get("black").asDouble());
      assertEquals(0.0, c.get("frozen").asDouble());
      assertTrue(c.get("loudness").isNumber() && c.get("peak").isNumber(), c.toString());
      assertFalse(c.get("silent").asBoolean());
      assertEquals(0, c.get("damage").asInt());
      assertFalse(c.has("frames") || c.has("picture"), c.toString());
      segments++;
    }
    assertEquals(6, segments);
    assertEquals(Main.EXIT_FINDINGS, r.code());
  }

  @Test
  void theHtmlReport() throws IOException {
    Run r = run("--content", "--segments", "2", "-f", "html", "good.m3u8");
    assertTrue(r.out().contains("content=\"default-src 'none'; style-src 'unsafe-inline'; img-src data:\""), r.out());
    for (String name : List.of("low0", "low1", "high0", "high1")) {
      String picture = Base64.getEncoder().encodeToString(("picture of " + name).getBytes(StandardCharsets.UTF_8));
      assertTrue(r.out().contains("<img alt=\"\" src=\"data:image/jpeg;base64," + picture + "\">"), name);
    }
    assertFalse(run("-f", "html", "good.m3u8").out().contains("<img"));
  }

  @Test
  void findingsCanBeIgnored() throws IOException {
    JsonNode report = JSON.readTree(run("--content", "--segments", "2", "-f", "json", "--ignore", "VARIANT_PICTURE_SHIFTED", "bad.m3u8")
        .out());
    assertEquals(List.of("LOUDNESS_DIFFERS"), codes(report.get("findings")));
  }

  // ---------------------------------------------------------------- two streams

  @Test
  void comparedStreamsAreBothDecoded() throws IOException {
    media.quality("dark", BLACK, -20, 2).master("before.m3u8", "dark");
    Run r = run("--content", "-f", "json", "--compare", "before.m3u8", "good.m3u8");
    assertEquals(List.of("dark0", "high0", "low0"), media.decoded(), r.err());
    JsonNode report = JSON.readTree(r.out());
    assertEquals(List.of(), codes(report.get("findings")), "those of the other stream are not this one's");
    assertTrue(report.get("comparison").toString().contains("PICTURE_BLACK"), report.get("comparison").toString());
  }
}
