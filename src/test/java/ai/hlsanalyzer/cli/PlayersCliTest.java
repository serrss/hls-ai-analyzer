package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.FfmpegSupport;
import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --players} through the command line. What each player knows is in {@code KnownPlayersTest}. */
class PlayersCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String FILM = Path.of("site/samples/film/master.m3u8").toAbsolutePath().toString();
  private static final String PAGE = "https://www.example.com";
  private static final String DOLBY = "1 of 2 qualities doesn't play: E-AC-3 in MPEG-TS isn't supported.";

  @TempDir
  static Path programs;
  private static String ffprobe;

  @TempDir
  Path work;
  private TestServer server;
  private String stream;

  private record Run(int code, String out, String err) {
    JsonNode json() throws IOException {
      assertFalse(out.isEmpty(), err);
      return JSON.readTree(out);
    }
  }

  /** Each segment has in it what ffprobe says about it. */
  @BeforeAll
  static void ffprobe() throws IOException {
    ffprobe = FakeProgram.write(programs, "ffprobe", "[ \"$1\" = -version ] && exit 0", "for last; do :; done", "cat \"$last\"").toString();
  }

  /** MPEG-TS in two qualities, of which the better one has Dolby Digital Plus. */
  @BeforeEach
  void stream() throws IOException {
    server = TestServer.start();
    file("/1.m3u8", playlist("1.ts"));
    file("/2.m3u8", playlist("2.ts"));
    file("/1.ts", "x");
    file("/2.ts", "x");
    file("/master.m3u8", master("avc1.64001f,mp4a.40.2", "avc1.64001f,ec-3"));
    stream = server.uri("/master.m3u8").toString();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private static String master(String... codecs) {
    StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n");
    for (int i = 0; i < codecs.length; i++) {
      b.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(i + 1).append("000000,RESOLUTION=1280x72").append(i)
          .append(codecs[i] == null ? "" : ",CODECS=\"" + codecs[i] + "\"")
          .append('\n').append(i + 1).append(".m3u8\n");
    }
    return b.toString();
  }

  private static String playlist(String... lines) {
    StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n");
    for (String l : lines) {
      b.append(l.startsWith("#") ? "" : "#EXTINF:6,\n").append(l).append('\n');
    }
    return b + "#EXT-X-ENDLIST\n";
  }

  /** Pages may load it. */
  private void file(String path, String body) {
    file(path, body.getBytes(StandardCharsets.UTF_8), "*");
  }

  private void file(String path, byte[] body, String allowed) {
    server.route(path, ex -> {
      if (allowed != null) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", allowed);
      }
      TestServer.send(ex, 200, path.endsWith(".m3u8") ? "application/vnd.apple.mpegurl" : path.endsWith(".ts") ? "video/mp2t" : "video/mp4", body);
    });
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
    List<String> all = new ArrayList<>(List.of("--no-ai", "-q"));
    if (!List.of(args).contains("--segments")) {
      all.addAll(List.of("--segments", "0"));
    }
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  /** The findings of the check as "CODE message". */
  private static List<String> findings(JsonNode report) {
    return StreamSupport.stream(report.get("findings").spliterator(), false).filter(f -> f.get("code").asText().startsWith("PLAYER_"))
        .map(f -> f.get("code").asText() + " " + f.get("message").asText()).toList();
  }

  private static List<String> notes(JsonNode report) {
    return StreamSupport.stream(report.path("notes").spliterator(), false).map(JsonNode::asText).filter(n -> n.startsWith("--players")).toList();
  }

  /** The verdict of a player, and its points. */
  private static String about(JsonNode report, String id) {
    for (JsonNode p : report.get("players")) {
      if (p.get("id").asText().equals(id)) {
        return p.get("plays").asText() + StreamSupport.stream(p.get("points").spliterator(), false).map(t -> " " + t.get("text").asText())
            .reduce("", String::concat);
      }
    }
    throw new AssertionError(report.get("players").toString());
  }

  // ---------------------------------------------------------------- the guide

  /** The blocks of text in docs/players.md that show a report. */
  private static List<String> guide(String first) throws IOException {
    String guide = Files.readString(Path.of("docs/players.md"));
    int at = guide.indexOf("\n" + first + "\n");
    assertTrue(at > 0, first);
    return guide.substring(at + 1, guide.indexOf("\n```", at)).lines().map(String::stripTrailing).toList();
  }

  @Test
  void theTableInTheGuide() throws Exception {
    Run r = run("--players", "all", FILM);
    assertEquals(Main.EXIT_OK, r.code(), r.err());
    List<String> table = guide("Where it plays");
    List<String> all = r.out().lines().toList();
    int at = all.indexOf("Where it plays");
    assertTrue(at > 0, r.out());
    assertEquals(String.join("\n", table), String.join("\n", all.subList(at, at + table.size())));
    assertTrue(r.out().contains("No problems found."), r.out());
  }

  @Test
  void theFindingInTheGuide() throws Exception {
    Run r = run("--players", "hls.js,apple,tizen:2019,webos:2020", FILM);
    assertEquals(Main.EXIT_FINDINGS, r.code());
    List<String> all = r.out().lines().map(String::stripTrailing).toList();
    List<String> expected = guide("Findings").subList(1, 3);
    int at = all.indexOf(expected.get(0));
    assertTrue(at > 0, r.out());
    assertEquals(expected, all.subList(at, at + 2));
    assertEquals(1, all.stream().filter(l -> l.contains("PLAYER_")).count(), "one of the four can't play it");
  }

  // ---------------------------------------------------------------- the exit code

  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      apple                     | 0 | 0 |
      hls.js                    | 0 | 1 | PLAYER_LEAVES_OUT
      video.js,apple            | 0 | 1 | PLAYER_LEAVES_OUT
      all                       | 0 | 0 |
      all,hls.js                | 0 | 1 | PLAYER_LEAVES_OUT
      android,cast,webos,tizen  | 0 | 0 |
      """)
  void whatIsMissingIsAWarning(String players, int code, int withWarnings, String finding) throws Exception {
    Run r = run("--players", players, "-f", "json", stream);
    assertEquals(code, r.code(), r.out());
    assertEquals(withWarnings, run("--players", players, "--fail-on", "warning", stream).code());
    assertEquals(finding == null ? 0 : 1, findings(r.json()).stream().filter(f -> f.startsWith(finding + " ")).count(), findings(r.json()).toString());
  }

  @Test
  void whatDoesNotPlayIsAnError() throws Exception {
    file("/master.m3u8", master("hvc1.2.4.L123.B0,mp4a.40.2", "hvc1.2.4.L123.B0,ec-3"));
    Run r = run("--players", "apple,cast,hls.js", "-f", "json", stream);
    assertEquals(Main.EXIT_FINDINGS, r.code());
    assertEquals(List.of("PLAYER_CANNOT_PLAY Apple devices and Safari can't play the stream. HEVC in MPEG-TS isn't supported.",
        "PLAYER_CANNOT_PLAY Google Cast can't play the stream. HEVC in MPEG-TS isn't supported."),
        findings(r.json()).stream().filter(f -> f.startsWith("PLAYER_CANNOT")).toList());
    assertEquals(Main.EXIT_OK, run("--players", "all", stream).code(), "nobody named one of them");
    assertEquals(Main.EXIT_OK, run(stream).code());
  }

  /** The table stays, because it is what somebody has asked for. */
  @ParameterizedTest
  @ValueSource(strings = {"PLAYER_CANNOT_PLAY", "player_cannot_play", "PLAYER_*"})
  void leftOutOnPurpose(String rule) throws Exception {
    file("/master.m3u8", master("hvc1.2.4.L123.B0"));
    Run r = run("--players", "apple", "--ignore", rule, "-f", "json", stream);
    assertEquals(Main.EXIT_OK, r.code());
    assertEquals(List.of(), findings(r.json()));
    assertEquals("NO HEVC in MPEG-TS isn't supported.", about(r.json(), "apple"));
  }

  // ---------------------------------------------------------------- the reports

  @Test
  void theJsonReport() throws Exception {
    JsonNode r = run("--players", "hls.js,tizen,webos:2020", "-f", "json", stream).json();
    JsonNode finding = StreamSupport.stream(r.get("findings").spliterator(), false).filter(f -> f.get("code").asText().equals("PLAYER_LEAVES_OUT")).findFirst()
        .orElseThrow();
    assertEquals(List.of("WARNING", stream, "Documentation of hls.js"),
        List.of(finding.get("severity").asText(), finding.get("source").asText(), finding.get("reference").asText()));
    assertFalse(finding.hasNonNull("line"), finding.toString());

    JsonNode players = r.get("players");
    assertEquals(3, players.size());
    assertEquals(JSON.readTree("{\"id\":\"hls.js\",\"name\":\"hls.js\",\"version\":\"1.7\",\"plays\":\"PARTLY\","
        + "\"points\":[{\"kind\":\"NOT_PLAYED\",\"text\":\"" + DOLBY + "\"}],"
        + "\"sources\":[\"https://github.com/video-dev/hls.js/blob/v1.7.5/README.md\"]}"), players.get(0));
    assertEquals(List.of("YES", "Tizen 2.3", "2015"), Stream.of("plays", "since", "year").map(field -> players.get(1).get(field).asText()).toList());
    assertEquals(2, players.get(1).get("sources").size());
    assertEquals(2020, players.get(2).get("modelYear").asInt());
    assertFalse(players.get(2).has("since") || players.get(2).has("year"), players.get(2).toString());
  }

  @Test
  void onlyWhenAskedFor() throws Exception {
    JsonNode r = run("-f", "json", stream).json();
    assertFalse(r.has("players"));
    assertEquals(List.of(), findings(r));
    assertFalse(run(stream).out().contains("Where it plays"));
  }

  @Test
  void theReportsForTools() throws Exception {
    Path junit = work.resolve("a.xml");
    Path sarif = work.resolve("a.sarif");
    run("--players", "hls.js,video.js", "--fail-on", "warning", "--junit", junit.toString(), "--sarif", sarif.toString(), stream);
    assertTrue(Files.readString(junit).contains("PLAYER_LEAVES_OUT"));
    assertEquals(2, JSON.readTree(sarif.toFile()).get("runs").get(0).get("results").findValuesAsText("ruleId").stream().filter("PLAYER_LEAVES_OUT"::equals).count());
  }

  /** A playlist is somebody else's text. Nothing in it may become a part of the report's own markup, or a command for the terminal. */
  @Test
  void namesWithMarkup() {
    file("/1.m3u8", playlist("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"<b>|`x`\u001b[31m<br>&\"", "1.ts"));
    file("/2.m3u8", playlist("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"<script>alert(1)</script>\"", "2.ts"));
    file("/master.m3u8", master("<i>|\u001b[1m", "<u>\u009b2J"));
    for (String format : List.of("text", "markdown", "html", "junit", "sarif", "json")) {
      String out = run("--players", "all", "-f", format, stream).out();
      assertTrue(out.contains("alert(1)") || format.equals("junit") || format.equals("sarif"), format + "\n" + out);
      assertFalse(out.contains("\u001b") || !format.equals("json") && out.contains("\u009b"), "a command for the terminal in " + format);
      if (format.equals("html")) {
        assertFalse(out.contains("<script>alert") || out.contains("<b>|") || out.contains("<i>|") || out.contains("<u>"), out);
      }
      if (format.equals("markdown")) {
        List<String> rows = out.lines().filter(l -> l.startsWith("| Apple") || l.startsWith("| hls.js")).toList();
        assertEquals(2, rows.size(), out);
        rows.forEach(row -> assertEquals(4, row.replace("\\|", "").chars().filter(c -> c == '|').count(), row));
        assertFalse(out.contains("<script>") || out.contains("<b>"), out);
      }
    }
  }

  @Test
  void tokensAreHiddenWithRedact() {
    String token = "abcdef0123456789abcdef";
    file("/1.m3u8", playlist("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"https://a.example/?token=" + token + "\"", "1.ts"));
    file("/2.m3u8", playlist("2.ts"));
    for (String format : List.of("json", "text", "markdown", "html")) {
      assertTrue(run("--players", "all", "-f", format, stream).out().contains("token=" + token.substring(0, 5)), format);
      Run r = run("--players", "all", "--redact", "-f", format, stream + "?token=" + token);
      assertTrue(r.out().contains("the key format"), r.out());
      assertFalse(r.out().contains(token.substring(0, 5)), format + "\n" + r.out());
    }
  }

  // ---------------------------------------------------------------- what the segments say

  /** What ffprobe prints about a segment with these streams. */
  private static String probed(String format, String... codecs) {
    StringBuilder b = new StringBuilder("{\"format\":{\"format_name\":\"" + format + "\",\"start_time\":\"0\",\"duration\":\"6\"},\"streams\":[");
    for (int i = 0; i < codecs.length; i++) {
      b.append(i == 0 ? "" : ",").append("{\"index\":").append(i).append(",\"codec_type\":\"").append(codecs[i].matches("h264|hevc") ? "video" : "audio")
          .append("\",\"codec_name\":\"").append(codecs[i]).append("\"}");
    }
    return b + "],\"packets\":[]}";
  }

  @Nested
  class WhatTheSegmentsSay {

    @Test
    void withoutCodecsInThePlaylist() throws Exception {
      file("/master.m3u8", master((String) null));
      file("/1.ts", probed("mpegts", "hevc", "eac3"));
      JsonNode r = run("--players", "apple,hls.js", "--segments", "1", "--ffprobe", ffprobe, "-f", "json", stream).json();
      assertEquals("NO HEVC in MPEG-TS isn't supported.", about(r, "apple"));
      assertEquals("NO E-AC-3 in MPEG-TS isn't supported.", about(r, "hls.js"));
      assertEquals("NO HEVC in MPEG-TS isn't supported.", about(run("--players", "apple", "--segments", "1", "--ffprobe", ffprobe, "-f", "json",
          server.uri("/1.m3u8").toString()).json(), "apple"), "a media playlist alone");
    }

    /** What was read belongs to the address after the redirect, and the master playlist has the one before. */
    @Test
    void behindARedirect() throws Exception {
      file("/master.m3u8", master((String) null));
      server.route("/1.m3u8", TestServer.redirect(302, "/cdn/1.m3u8"));
      file("/cdn/1.m3u8", playlist("1.ts"));
      file("/cdn/1.ts", probed("mpegts", "hevc", "aac"));
      JsonNode r = run("--players", "apple", "--segments", "1", "--ffprobe", ffprobe, "-f", "json", stream).json();
      assertEquals("NO HEVC in MPEG-TS isn't supported.", about(r, "apple"));
    }

    /** CODECS is wrong here, which is a finding of its own. The players get what is in the segments. */
    @Test
    void whenThePlaylistIsWrong() throws Exception {
      file("/master.m3u8", master("avc1.64001f,mp4a.40.2"));
      file("/1.ts", probed("mpegts", "hevc", "aac"));
      JsonNode r = run("--players", "apple", "--segments", "1", "--ffprobe", ffprobe, "-f", "json", stream).json();
      assertEquals("NO HEVC in MPEG-TS isn't supported.", about(r, "apple"));
      assertEquals("YES", about(run("--players", "apple", "-f", "json", stream).json(), "apple"), "with --segments 0, only the playlist can say it");
    }

    /** From the sample table of the initialization section. The flag itself is nobody's business. */
    @Test
    void theBoxWithoutEntries() throws Exception {
      byte[] init = Fmp4.init(Fmp4.video(1));
      byte[] empty = box("sdtp", u32(0));
      byte[] with = init;
      for (String path : List.of("moov", "moov/trak", "moov/trak/mdia", "moov/trak/mdia/minf", "moov/trak/mdia/minf/stbl")) {
        int at = Fmp4.at(init, path);
        with = Fmp4.put(with, at, u32(ByteBuffer.wrap(init).getInt(at) + empty.length));
      }
      int stts = Fmp4.at(init, "moov/trak/mdia/minf/stbl/stts");
      with = Fmp4.replace(with, stts, stts, empty);
      byte[] media = Fmp4.fragment(Fmp4.traf(1, 0L, Fmp4.pictures()));
      file("/master.m3u8", master("avc1.42C00D"));
      file("/1.m3u8", playlist("#EXT-X-MAP:URI=\"init.mp4\"", "1.m4s").replace("VERSION:3", "VERSION:7"));
      file("/1.m4s", media, "*");
      file("/init.mp4", with, "*");
      Run r = run("--players", "apple,hls.js,android,cast,webos:2020,tizen:2017", "--segments", "1", "--ffprobe", programs.resolve("none").toString(), "-f", "json",
          stream);
      assertEquals("NO An 'sdtp' box without entries keeps the stream from opening (FMP4_SDTP_EMPTY).", about(r.json(), "apple"));
      assertEquals("MAYBE An 'sdtp' box without entries keeps Safari from opening the stream (FMP4_SDTP_EMPTY).", about(r.json(), "hls.js"));
      assertEquals("YES", about(r.json(), "android"));
      assertEquals(List.of("PLAYER_CANNOT_PLAY Apple devices and Safari can't play the stream. "
          + "An 'sdtp' box without entries keeps the stream from opening (FMP4_SDTP_EMPTY)."),
          findings(r.json()));
      assertTrue(r.json().get("findings").findValuesAsText("code").contains("FMP4_SDTP_EMPTY"));
      assertFalse(r.out().toLowerCase().contains("emptysdtp"), r.out());
      file("/init.mp4", init, "*");
      assertEquals("YES", about(run("--players", "apple", "--segments", "1", "--ffprobe", programs.resolve("none").toString(), "-f", "json", stream).json(),
          "apple"));
    }

    @Test
    void realMedia() throws Exception {
      FfmpegSupport.assumeFfmpeg();
      Path clip = FfmpegSupport.clip(work.resolve("1.ts"), 2, "testsrc2=size=320x180:rate=25", "sine=frequency=440", "-c:v", "libx264", "-preset", "ultrafast",
          "-c:a", "eac3", "-f", "mpegts");
      file("/1.ts", Files.readAllBytes(clip), "*");
      JsonNode r = run("--players", "hls.js,apple,video.js", "--segments", "1", "-f", "json", server.uri("/1.m3u8").toString()).json();
      assertEquals("NO E-AC-3 in MPEG-TS isn't supported.", about(r, "hls.js"));
      assertEquals("YES", about(r, "apple"));
    }
  }

  // ---------------------------------------------------------------- on a web page

  @Nested
  class OnAWebPage {

    @Test
    void theSegmentsMayNotBeLoaded() throws Exception {
      file("/master.m3u8", master("avc1.64001f,mp4a.40.2"));
      file("/1.ts", new byte[1], null);
      Run r = run("--origin", PAGE, "--players", "hls.js,apple", "-f", "json", stream);
      assertEquals(Main.EXIT_FINDINGS, r.code());
      assertEquals(List.of("PLAYER_CANNOT_PLAY hls.js 1.7 can't play the stream. The page can't load the segments (CORS_BLOCKED or MIXED_CONTENT_BLOCKED)."),
          findings(r.json()));
      assertEquals("YES", about(r.json(), "apple"), "Safari and apps don't ask");
      assertEquals("YES", about(run("--players", "hls.js", "-f", "json", stream).json(), "hls.js"), "without a page nobody has asked");
    }

    @Test
    void everythingMayBeLoaded() throws Exception {
      file("/master.m3u8", master("avc1.64001f,mp4a.40.2"));
      Run r = run("--origin", PAGE, "--players", "hls.js", "-f", "json", stream);
      assertEquals(Main.EXIT_OK, r.code());
      assertEquals("YES", about(r.json(), "hls.js"));
    }

    /** By the guide, "partly" is when some subtitles don't play, and "no" when nothing does. */
    @Test
    void onlyTheSubtitlesMayNotBeLoaded() throws Exception {
      try (TestServer texts = TestServer.start()) {
        texts.playlist("/en.m3u8", playlist("en.vtt"));
        texts.route("/en.vtt", TestServer.text(200, "text/vtt", "WEBVTT\n"));
        String rendition = "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"English\",LANGUAGE=\"en\",URI=\"" + texts.uri("/en.m3u8") + "\"\n";
        file("/master.m3u8", master("avc1.64001f,mp4a.40.2").replace("#EXT-X-STREAM-INF:", rendition + "#EXT-X-STREAM-INF:SUBTITLES=\"s\","));
        Run r = run("--origin", PAGE, "--players", "hls.js", "-f", "json", stream);
        assertTrue(r.json().get("findings").findValuesAsText("code").contains("CORS_BLOCKED"), r.out());
        assertTrue(about(r.json(), "hls.js").startsWith("PARTLY "), about(r.json(), "hls.js"));
      }
    }

    /** The better quality is on a server that a page can't use, and the other one plays. */
    @Test
    void onlyOneQualityMayNotBeLoaded() throws Exception {
      try (TestServer other = TestServer.start()) {
        other.playlist("/2.m3u8", playlist("2.ts"));
        other.route("/2.ts", TestServer.text(200, "video/mp2t", "x"));
        file("/master.m3u8", master("avc1.64001f,mp4a.40.2", "avc1.64001f,mp4a.40.2").replace("\n2.m3u8", "\n" + other.uri("/2.m3u8")));
        Run r = run("--origin", PAGE, "--players", "hls.js", "-f", "json", stream);
        assertTrue(about(r.json(), "hls.js").startsWith("PARTLY "), about(r.json(), "hls.js"));
      }
    }
  }

  // ---------------------------------------------------------------- nothing to play

  @Test
  void whatIsNoStream() throws Exception {
    for (String text : List.of("<!DOCTYPE html><html><body>Not found</body></html>", "#EXTM3U\n", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-ENDLIST\n", "")) {
      file("/a.m3u8", text);
      JsonNode r = run("--players", "hls.js", "-f", "json", server.uri("/a.m3u8").toString()).json();
      assertEquals(List.of("--players: there is nothing to play here."), notes(r), text);
      assertFalse(r.has("players"), text);
      assertEquals(List.of(), findings(r), text);
    }
  }

  /** The other quality is there, and CODECS says what the missing one needs. */
  @Test
  void aQualityThatIsNotThere() throws Exception {
    server.route("/2.m3u8", TestServer.text(404, "text/plain", ""));
    JsonNode r = run("--players", "hls.js,apple", "-f", "json", stream).json();
    assertEquals("YES", about(r, "apple"));
    assertTrue(about(r, "hls.js").startsWith("YES E-AC-3 depends on the browser"), "its container isn't known: " + about(r, "hls.js"));
  }

  // ---------------------------------------------------------------- a recording

  /** Everything that this needs is in the recording, so nothing is requested. */
  @Test
  void aRecording() throws Exception {
    new Har().playlist(stream, master("avc1.64001f,mp4a.40.2", "avc1.64001f,ec-3").split("\n"))
        .playlist(server.uri("/2.m3u8").toString(), playlist("2.ts").split("\n"))
        .media(server.uri("/2.ts").toString(), new byte[] {0x47}, 0.1).write(work.resolve("player.har"));
    int before = server.requests().size();
    Run r = run("--players", "hls.js,apple", "-f", "json", "player.har");
    assertEquals("YES", about(r.json(), "apple"));
    assertEquals(List.of("PLAYER_LEAVES_OUT hls.js 1.7 plays only a part of the stream. " + DOLBY), findings(r.json()));
    assertEquals(before, server.requests().size());
  }
}
