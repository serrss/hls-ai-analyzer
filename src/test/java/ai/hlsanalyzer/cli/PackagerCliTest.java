package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.DrmMedia.ascii;
import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;
import static ai.hlsanalyzer.testutil.Fmp4.fragment;
import static ai.hlsanalyzer.testutil.Fmp4.pictures;
import static ai.hlsanalyzer.testutil.Fmp4.traf;
import static ai.hlsanalyzer.testutil.Fmp4.video;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.packager.Packagers;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.Fmp4;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --packager}, and the program that a stream names. */
@Timeout(60)
class PackagerCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String MADE = "Made with FFmpeg 7.1 (libavformat 61.7.100), says the initialization section.";
  private static final String TITLE = "What to change in FFmpeg";
  private static final String SHAKA = "## Generated with https://github.com/shaka-project/shaka-packager version v3.9.3-0a8ba4f-release\n";

  @TempDir
  Path work;

  private record Run(int code, String out, String err) {
    JsonNode json() throws IOException {
      assertFalse(out.isEmpty(), err);
      return JSON.readTree(out);
    }
  }

  /** What FFmpeg writes without an option for CMAF, and the same with a comment of Shaka Packager and an old tag. */
  @BeforeEach
  void makeStreams() throws IOException {
    byte[] data = box("data", u32(1), u32(0), ascii("Lavf61.7.100"));
    byte[] name = box("udta", box("meta", u32(0), box("ilst", join(u32(data.length + 8), new byte[] {(byte) 0xA9}, ascii("too"), data))));
    Files.write(work.resolve("init.mp4"), Fmp4.init(video(1, Fmp4.avc("avc1", true), name)));
    Files.write(work.resolve("0.m4s"), fragment(traf(1, 0L, pictures())));
    stream("ffmpeg.m3u8", "");
    stream("shaka.m3u8", SHAKA + "#EXT-X-ALLOW-CACHE:YES\n");
  }

  private void stream(String name, String lines) throws IOException {
    Files.writeString(work.resolve(name), "#EXTM3U\n" + lines + "#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n"
        + "#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:0.1,\n0.m4s\n#EXT-X-ENDLIST\n");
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
    List<String> all = new ArrayList<>(List.of("--no-ai", "-q", "--ffprobe", "/nonexistent"));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  /** The report with the rules of CMAF, which that stream doesn't follow. */
  private JsonNode cmaf(String stream, String... args) throws IOException {
    List<String> all = new ArrayList<>(List.of("-f", "json", "--profile", "cmaf", stream));
    all.addAll(List.of(args));
    JsonNode report = run(all.toArray(String[]::new)).json();
    assertEquals(List.of(), CompatibilityTest.problems(report.toString()));
    return report;
  }

  /** Each program with the codes that it has a setting for. */
  private static List<String> packagers(JsonNode report) {
    List<String> out = new ArrayList<>();
    for (JsonNode p : report.path("packagers")) {
      List<String> codes = new ArrayList<>();
      p.path("settings").forEach(s -> codes.add(s.get("codes").get(0).asText()));
      out.add(p.get("id").asText() + (p.has("settings") ? " " + String.join(",", codes) : ""));
    }
    return out;
  }

  private static List<String> notes(JsonNode report) {
    return StreamSupport.stream(report.path("notes").spliterator(), false).map(JsonNode::asText).filter(n -> n.contains("--packager")).toList();
  }

  // ---------------------------------------------------------------- the program that the stream names

  @Test
  void theTextReport() {
    Run r = run("--profile", "cmaf", "ffmpeg.m3u8");
    assertEquals(Main.EXIT_OK, r.code(), r.out() + r.err());
    List<String> lines = r.out().lines().toList();
    assertEquals(MADE, lines.get(2), r.out());
    assertEquals("  CMAF_BRAND_MISSING   " + Packagers.settings("CMAF_BRAND_MISSING").get("FFmpeg").replace("`", ""),
        lines.get(lines.indexOf(TITLE) + 1), r.out());
    assertTrue(r.out().contains("If another program wrote the playlists, name it with --packager."), r.out());
  }

  @Test
  void theJsonReport() throws IOException {
    JsonNode r = cmaf("ffmpeg.m3u8");
    assertEquals(JSON.readTree("[{\"id\":\"ffmpeg\",\"name\":\"FFmpeg\",\"version\":\"7.1 (libavformat 61.7.100)\","
        + "\"namedIn\":\"the initialization section\",\"documentation\":\"https://ffmpeg.org/ffmpeg-formats.html#hls-2\","
        + "\"settings\":[{\"codes\":[\"CMAF_BRAND_MISSING\"],\"text\":\""
        + Packagers.settings("CMAF_BRAND_MISSING").get("FFmpeg") + "\"}]}]"), r.get("packagers"));
    assertFalse(r.toString().contains("\"maker\""), "the segments don't have it again");
    assertEquals(cmaf("ffmpeg.m3u8", "--packager", "auto").get("packagers"), r.get("packagers"));
  }

  @Test
  void withoutFindings() throws IOException {
    Run r = run("ffmpeg.m3u8");
    assertEquals(MADE, r.out().lines().toList().get(2));
    assertTrue(r.out().contains("No problems found.") && !r.out().contains("What to change"), r.out());
    assertEquals(List.of("ffmpeg"), packagers(run("-f", "json", "ffmpeg.m3u8").json()));
  }

  /** The name is in the media, but a comment is already in the playlist. */
  @Test
  void withoutSegments() throws IOException {
    assertEquals(List.of(), packagers(run("-f", "json", "--segments", "0", "ffmpeg.m3u8").json()));
    assertEquals(List.of("shaka-packager"), packagers(run("-f", "json", "--segments", "0", "shaka.m3u8").json()));
  }

  /** FFmpeg writes its name before the first table of MPEG-TS, and that is what is wrong with this file. */
  @Test
  void mpegTs() {
    Run r = run(Fixtures.path("media/sdt-first.m3u8").toString());
    assertTrue(r.out().contains("Made with FFmpeg, says the service information in the segments."), r.out());
    assertTrue(r.out().contains(TITLE) && r.out().contains("  TS_PAT_NOT_FIRST   -hls_segment_type fmp4. In MPEG-TS, "), r.out());
  }

  /** What is left out before gets no advice. */
  @Test
  void ignoredAndKnownFindings() throws IOException {
    assertEquals(List.of("shaka-packager"), packagers(cmaf("shaka.m3u8")));
    assertEquals(List.of("ffmpeg CMAF_BRAND_MISSING"), packagers(cmaf("ffmpeg.m3u8")));
    assertEquals(List.of("ffmpeg"), packagers(cmaf("ffmpeg.m3u8", "--ignore", "CMAF_BRAND_MISSING")));
    Path known = Files.writeString(work.resolve("known.json"), cmaf("ffmpeg.m3u8").toString());
    assertEquals(List.of("ffmpeg"), packagers(cmaf("ffmpeg.m3u8", "--baseline", known.toString())));
    assertEquals(List.of(), notes(cmaf("ffmpeg.m3u8", "--packager", "bento4", "--ignore", "*")));
  }

  // ---------------------------------------------------------------- the option

  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      nginx             | nginx
      ffmpeg,nginx      | nginx
      elemental         | elemental
      ''                | ''
      """)
  void unknownNames(String names, String wrong) {
    Run r = run("--packager", names, "ffmpeg.m3u8");
    assertEquals(Main.EXIT_USAGE, r.code());
    assertEquals("", r.out());
    assertEquals("hls-analyzer: --packager: '" + wrong + "' isn't one of auto, none, ffmpeg, shaka-packager, bento4, mediaconvert", r.err().strip());
  }

  @Test
  void anUnknownNameWithTerminalEscapes() {
    Run r = run("--packager", "\u001b[2J", "ffmpeg.m3u8");
    assertEquals(Main.EXIT_USAGE, r.code());
    assertTrue(r.err().contains("'\\x1b[2") && !r.err().contains("\u001b"), r.err());
  }

  @Test
  void none() throws IOException {
    Run r = run("--packager", "none", "--profile", "cmaf", "ffmpeg.m3u8");
    assertEquals(Main.EXIT_OK, r.code(), r.out() + r.err());
    assertTrue(r.out().contains("CMAF_BRAND_MISSING"), r.out());
    assertFalse(r.out().contains("Made with") || r.out().contains("What to change"), r.out());
    assertFalse(cmaf("ffmpeg.m3u8", "--packager", "none").has("packagers"));
  }

  @Test
  void severalPrograms() throws IOException {
    JsonNode r = cmaf("shaka.m3u8", "--packager", "shaka,ffmpeg");
    assertEquals(List.of("shaka-packager", "ffmpeg DEPRECATED_TAG,CMAF_BRAND_MISSING"), packagers(r).stream()
        .map(p -> p.replace("CMAF_BRAND_MISSING,DEPRECATED_TAG", "DEPRECATED_TAG,CMAF_BRAND_MISSING")).toList());
    assertEquals("v3.9.3-0a8ba4f-release", r.get("packagers").get(0).get("version").asText());
    assertFalse(r.get("packagers").get(1).has("version") || r.get("packagers").get(1).has("namedIn"), "the playlist names another one");
    assertEquals(List.of("No setting of Shaka Packager is known for what was found (--packager)."), notes(r));
    assertEquals(List.of("ffmpeg DEPRECATED_TAG", "bento4 DEPRECATED_TAG"),
        packagers(run("-f", "json", "--packager", "ffmpeg,bento4", "shaka.m3u8").json()));
  }

  /** What to change is a help, and no finding. */
  @ParameterizedTest
  @ValueSource(strings = {"auto", "none", "bento4", "ffmpeg,shaka"})
  void theExitCodeStaysTheSame(String names) {
    assertEquals(Main.EXIT_OK, run("--packager", names, "--profile", "cmaf", "ffmpeg.m3u8").code());
    assertEquals(Main.EXIT_FINDINGS, run("--packager", names, "--profile", "cmaf", "--fail-on", "warning", "ffmpeg.m3u8").code());
  }

  @Test
  void aListOfStreams() throws IOException {
    Files.writeString(work.resolve("list.txt"), "ffmpeg.m3u8 One\nshaka.m3u8 Two\n");
    String json = run("--streams", "list.txt", "-f", "json", "--profile", "cmaf").out();
    assertEquals(List.of(), CompatibilityTest.problems(json));
    JsonNode streams = JSON.readTree(json).get("streams");
    assertEquals(List.of("ffmpeg CMAF_BRAND_MISSING"), packagers(streams.get(0).get("report")));
    assertEquals(List.of("shaka-packager"), packagers(streams.get(1).get("report")));
    String html = run("--streams", "list.txt", "-f", "html", "--profile", "cmaf").out();
    assertTrue(html.contains(MADE) && html.contains("<h2>" + TITLE + "</h2>"), html);
    for (JsonNode s : run("--streams", "list.txt", "-f", "json", "--packager", "ffmpeg", "--profile", "cmaf").json().get("streams")) {
      assertTrue(packagers(s.get("report")).toString().startsWith("[ffmpeg "), s.toString());
    }
  }

  // ---------------------------------------------------------------- --explain

  @Test
  void explain() {
    List<String> lines = run("--explain", "CODECS_MISSING").out().lines().toList();
    int at = lines.indexOf("What to change");
    assertEquals(List.of("What to change", "  FFmpeg: " + Packagers.settings("CODECS_MISSING").get("FFmpeg").replace("`", ""), "",
        "https://hls-ai-analyzer.com/checks/CODECS_MISSING"), lines.subList(at, lines.size()));
    assertFalse(lines.toString().contains("`"), lines.toString());
    assertEquals("", lines.get(at - 1));
  }

  @Test
  void explainNamesAllPrograms() {
    List<String> names = run("--explain", "APPLE_IFRAMES_MISSING").out().lines().dropWhile(l -> !l.equals("What to change")).skip(1).limit(4)
        .map(l -> l.substring(0, l.indexOf(':'))).toList();
    assertEquals(List.of("  FFmpeg", "  Shaka Packager", "  Bento4", "  AWS Elemental MediaConvert"), names);
    assertFalse(run("--explain", "SEGMENT_EMPTY").out().contains("What to change"));
  }
}
