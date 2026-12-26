package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Dialogs;
import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

/**
 * {@code --players}, {@code --origin}, {@code --loudness} and {@code --subtitles} at once, and with the options for lists, baselines, comparisons, watching and
 * recordings. The stream has one mistake for each of them: a codec that Video.js doesn't know, no permission for pages, a loud ad, and a French text that is
 * called German.
 */
class OptionCombinationsTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PAGE = "https://www.example.com";
  private static final Set<String> CODES = Set.of("PLAYER_CANNOT_PLAY", "PLAYER_LEAVES_OUT", "CORS_BLOCKED", "CORS_VARY_MISSING", "MIXED_CONTENT_BLOCKED",
      "AD_LOUDER", "SUBTITLES_LANGUAGE_DIFFERS", "SUBTITLES_INCOMPLETE", "SUBTITLES_TEXT_BROKEN", "SUBTITLES_DOUBLED", "SUBTITLES_TOO_FAST");
  private static final List<String> ALL_FOUR = List.of("AD_LOUDER", "CORS_BLOCKED", "PLAYER_CANNOT_PLAY", "SUBTITLES_LANGUAGE_DIFFERS");
  private static final String[] OPTIONS = {"--players", "video.js,apple", "--origin", PAGE, "--loudness", "--subtitles"};
  private static final String LEFT_OUT = "--origin and --loudness: left out, because this is a recording and nothing is requested from the network.";

  @TempDir
  static Path programs;
  private static String ffmpeg;
  private static String without;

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

  /** Each segment says how loud it is, 6 s long. */
  @BeforeAll
  static void ffmpeg() throws IOException {
    ffmpeg = FakeProgram.write(programs, "ffmpeg", "if [ \"$2\" = -filters ]; then echo ' ... ebur128           A->N       EBU R128 scanner.'; exit 0; fi",
        "while [ \"$1\" != -i ]; do shift; done",
        "exec awk '{ for (i = 0; i < 60; i++) printf \"[Parsed_ebur128_0 @ 0x1] t: %d  TARGET:-23 LUFS    M: %s S: -23.0\\n\", i, $1 }' \"$2\" >&2").toString();
    without = FakeProgram.write(programs, "without", "echo ' ... volumedetect      A->A       Detect audio volume.'").toString();
  }

  // ---------------------------------------------------------------- the stream

  private static String master(String codecs) {
    return "#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"Deutsch\",LANGUAGE=\"de\",URI=\"de.m3u8\"\n"
        + "#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,CODECS=\"" + codecs + "\",SUBTITLES=\"s\"\nv.m3u8\n";
  }

  /** Two segments of the program, an ad, and two more of the program. */
  private static String video(boolean live) {
    return "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n0.ts\n#EXTINF:6,\n1.ts\n"
        + "#EXT-X-CUE-OUT:6\n#EXTINF:6,\n2.ts\n#EXT-X-CUE-IN\n#EXTINF:6,\n3.ts\n#EXTINF:6,\n4.ts\n" + (live ? "" : "#EXT-X-ENDLIST\n");
  }

  private static String texts(boolean live) {
    return "#EXTM3U\n#EXT-X-TARGETDURATION:120\n#EXTINF:120,\nde.vtt\n" + (live ? "" : "#EXT-X-ENDLIST\n");
  }

  /** A sentence every 4 s. */
  private static String webVtt(String language) {
    StringBuilder b = new StringBuilder("WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:0\n\n");
    int t = 0;
    for (String sentence : Dialogs.in(language).split("(?<=[.?!]) ")) {
      b.append(String.format("00:%02d:%02d.000 --> 00:%02d:%02d.000\n%s\n\n", t / 60, t % 60, (t + 3) / 60, (t + 3) % 60, sentence));
      t += 4;
    }
    return b.toString();
  }

  /** @param folder of the server, @param good without any of the four mistakes */
  private void serve(String folder, boolean good, boolean live) {
    file(folder + "/master.m3u8", master("avc1.64001f," + (good ? "mp4a.40.2" : "ec-3")), good);
    file(folder + "/v.m3u8", video(live), good);
    file(folder + "/de.m3u8", texts(live), good);
    file(folder + "/de.vtt", webVtt(good ? "de" : "fr"), good);
    for (int i = 0; i < 5; i++) {
      file(folder + "/" + i + ".ts", (i == 2 && !good ? "-15" : "-23") + "\n", good);
    }
  }

  private void file(String path, String body, boolean allowed) {
    server.route(path, ex -> {
      if (allowed) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
      }
      TestServer.send(ex, 200, path.endsWith(".m3u8") ? "application/vnd.apple.mpegurl" : path.endsWith(".vtt") ? "text/vtt" : "video/mp2t",
          body.getBytes(StandardCharsets.UTF_8));
    });
  }

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
    serve("", false, false);
    stream = server.uri("/master.m3u8").toString();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private Run run(Map<String, String> env, String stdin, String... args) {
    Main main = new Main();
    main.env = env;
    main.workingDir = work;
    main.stdin = new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8));
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("-q", "--segments", "0"));
    if (!List.of(args).contains("--ffmpeg")) {
      all.addAll(List.of("--ffmpeg", ffmpeg));
    }
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private Run run(String... args) {
    return run(Map.of(), "", Stream.concat(Stream.of("--no-ai"), Arrays.stream(args)).toArray(String[]::new));
  }

  /** With all four options. */
  private Run four(String... args) {
    return run(Stream.concat(Arrays.stream(OPTIONS), Arrays.stream(args)).toArray(String[]::new));
  }

  /** The findings of the four options. */
  private static List<String> codes(JsonNode report) {
    return StreamSupport.stream(report.get("findings").spliterator(), false).map(f -> f.get("code").asText()).filter(CODES::contains).sorted().toList();
  }

  private static List<String> notes(JsonNode report) {
    return StreamSupport.stream(report.path("notes").spliterator(), false).map(JsonNode::asText).toList();
  }

  private static void assertTables(JsonNode report) {
    for (String field : List.of("players", "loudness", "subtitles")) {
      assertTrue(report.hasNonNull(field), field + " is missing in " + report);
    }
  }

  // ---------------------------------------------------------------- one stream

  @Nested
  class OneStream {

    @Test
    void allFourAtOnce() throws Exception {
      Run r = four("-f", "json", stream);
      assertEquals(Main.EXIT_FINDINGS, r.code(), r.err());
      assertEquals(ALL_FOUR, codes(r.json()));
      assertTables(r.json());
      assertEquals(List.of(), CompatibilityTest.problems(r.out()), "as in docs/report.schema.json");
      String text = four(stream).out();
      int[] tables = {text.indexOf("\nWhere it plays"), text.indexOf("Break at 0:12, EXT-X-CUE-OUT"), text.indexOf("Deutsch   de")};
      assertTrue(Arrays.stream(tables).allMatch(at -> at > 0), text);
    }

    /** A stream without these mistakes has the tables and nothing else. */
    @Test
    void nothingIsWrong() throws Exception {
      serve("/good", true, false);
      Run r = four("--fail-on", "warning", "-f", "json", server.uri("/good/master.m3u8").toString());
      assertEquals(List.of(), codes(r.json()));
      assertTables(r.json());
      assertEquals("YES", r.json().get("players").get(0).get("plays").asText());
    }

    /** What the page may not load is a reason for a player on it, next to the codec. */
    @Test
    void thePageAndThePlayer() throws Exception {
      JsonNode r = four("-f", "json", stream).json();
      List<String> points = r.get("players").get(0).get("points").findValuesAsText("text");
      assertEquals(2, points.size(), points.toString());
      assertTrue(points.get(0).matches("The page can't load the playlists and segments \\(CORS_BLOCKED or MIXED_CONTENT_BLOCKED\\)\\."), points.get(0));
      assertEquals("E-AC-3 in MPEG-TS isn't supported.", points.get(1));
      assertEquals("YES", r.get("players").get(1).get("plays").asText());
    }

    @Test
    void someAreIgnored() throws Exception {
      Run r = four("--ignore", "PLAYER_*,CORS_BLOCKED", "-f", "json", stream);
      assertEquals(Main.EXIT_OK, r.code(), "warnings are left");
      assertEquals(List.of("AD_LOUDER", "SUBTITLES_LANGUAGE_DIFFERS"), codes(r.json()));
      assertTables(r.json());
      assertEquals(Main.EXIT_FINDINGS, four("--ignore", "PLAYER_*,CORS_BLOCKED", "--fail-on", "warning", stream).code());
    }
  }

  // ---------------------------------------------------------------- a list

  @Nested
  class AList {

    @Test
    void eachStreamHasItsOwnAnswers() throws Exception {
      serve("/good", true, false);
      Files.writeString(work.resolve("list.txt"), stream + " bad\n" + server.uri("/good/master.m3u8") + " good\n");
      Run r = four("-f", "json", "--streams", "list.txt");
      assertEquals(Main.EXIT_FINDINGS, r.code(), r.err());
      JsonNode streams = r.json().get("streams");
      assertEquals(ALL_FOUR, codes(streams.get(0).get("report")));
      assertEquals(List.of(), codes(streams.get(1).get("report")));
      assertTables(streams.get(0).get("report"));
      assertTables(streams.get(1).get("report"));
      assertEquals(List.of("NO", "YES"), List.of(streams.get(0).get("report").get("players").get(0).get("plays").asText(),
          streams.get(1).get("report").get("players").get(0).get("plays").asText()));
      assertEquals(List.of(), CompatibilityTest.problems(r.out()));
    }

    /** They say which stream has the mistake, in each format for people. */
    @ParameterizedTest
    @ValueSource(strings = {"text", "markdown", "html"})
    void theOverview(String format) {
      serve("/good", true, false);
      String list = stream + " bad\n" + server.uri("/good/master.m3u8") + " good\n";
      List<String> args = new ArrayList<>(List.of("--no-ai", "-f", format, "--streams", "-"));
      args.addAll(List.of(OPTIONS));
      String out = run(Map.of(), list, args.toArray(String[]::new)).out();
      for (String code : ALL_FOUR) {
        assertTrue(out.contains(code), code + " is missing in " + out);
      }
    }

    /** A recording is checked like the others, as far as that needs no network. */
    @Test
    void withARecording() throws Exception {
      recording();
      Files.writeString(work.resolve("list.txt"), "player.har recorded\n" + stream + " live\n");
      JsonNode streams = four("-f", "json", "--streams", "list.txt").json().get("streams");
      JsonNode recorded = streams.get(0).get("report");
      assertEquals(List.of("PLAYER_CANNOT_PLAY", "SUBTITLES_LANGUAGE_DIFFERS"), codes(recorded));
      assertEquals(1, notes(recorded).stream().filter(LEFT_OUT::equals).count(), notes(recorded).toString());
      assertFalse(recorded.has("loudness"), recorded.toString());
      assertEquals(ALL_FOUR, codes(streams.get(1).get("report")));
      assertFalse(notes(streams.get(1).get("report")).contains(LEFT_OUT));
    }

    @Test
    void whatIsKnownFromTheListBefore() throws Exception {
      serve("/good", true, false);
      Files.writeString(work.resolve("list.txt"), stream + " bad\n" + server.uri("/good/master.m3u8") + " good\n");
      Path before = work.resolve("before.json");
      four("--json", before.toString(), "--streams", "list.txt");
      Run r = four("--baseline", before.toString(), "--fail-on", "warning", "-f", "json", "--streams", "list.txt");
      assertEquals(Main.EXIT_OK, r.code(), r.out());
      assertEquals(List.of(), codes(r.json().get("streams").get(0).get("report")));
    }
  }

  // ---------------------------------------------------------------- a baseline

  @Nested
  class ABaseline {

    private Path before() {
      Path file = work.resolve("before.json");
      four("--json", file.toString(), stream);
      return file;
    }

    @Test
    void nothingNew() throws Exception {
      Run r = four("--baseline", before().toString(), "--fail-on", "warning", "-f", "json", stream);
      assertEquals(Main.EXIT_OK, r.code(), r.out());
      assertEquals(List.of(), codes(r.json()));
      assertTables(r.json());
    }

    /** The same check, but about another player. */
    @Test
    void oneMorePlayer() throws Exception {
      Path before = before();
      Run r = run("--players", "video.js,apple,hls.js", "--baseline", before.toString(), "-f", "json", stream);
      assertEquals(Main.EXIT_FINDINGS, r.code());
      assertEquals(List.of("PLAYER_CANNOT_PLAY"), codes(r.json()));
      assertTrue(r.json().get("findings").findValuesAsText("message").stream().anyMatch(m -> m.startsWith("hls.js 1.7 can't play the stream.")), r.out());
    }

    /** A report from before somebody used the options knows nothing about them. */
    @Test
    void aReportWithoutTheOptions() throws Exception {
      Path file = work.resolve("before.json");
      run("--json", file.toString(), stream);
      Run r = four("--baseline", file.toString(), "-f", "json", stream);
      assertEquals(Main.EXIT_FINDINGS, r.code());
      assertEquals(ALL_FOUR, codes(r.json()));
    }
  }

  // ---------------------------------------------------------------- a comparison

  /** They are about the stream, and not about the one that it is compared with. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void comparedWithAnotherStream(boolean good) throws Exception {
    try (TestServer reference = TestServer.start()) {
      TestServer mine = server;
      server = reference;
      serve("", !good, false);
      server = mine;
      serve("", good, false);
      Run r = four("--compare", reference.uri("/master.m3u8").toString(), "-f", "json", stream);
      assertEquals(good ? List.of() : ALL_FOUR, codes(r.json()));
      assertTables(r.json());
      String differences = r.json().path("comparison").toString();
      assertFalse(differences.isEmpty(), r.out());
      ALL_FOUR.forEach(c -> assertFalse(differences.contains(c), c + " isn't a difference"));
      assertEquals(List.of(), reference.requests().stream().filter(q -> q.header("Origin") != null || q.path().endsWith(".ts") || q.path().endsWith(".vtt"))
          .toList());
    }
  }

  // ---------------------------------------------------------------- watching

  /** They look at the stream once, before it is watched, and the report at the end still has them. */
  @Test
  void aLiveStreamThatIsWatched() throws Exception {
    serve("", false, true);
    Path metrics = work.resolve("hls.prom");
    Run r = four("--watch", "1s", "--metrics", metrics.toString(), "-f", "json", stream);
    assertEquals(Main.EXIT_FINDINGS, r.code(), r.err());
    assertEquals(ALL_FOUR, codes(r.json()));
    assertTables(r.json());
    assertTrue(r.json().hasNonNull("watch"), r.out());
    assertEquals(List.of(), CompatibilityTest.problems(r.out()));
    String numbers = Files.readString(metrics);
    String errors = numbers.lines().filter(l -> l.startsWith("hls_findings{") && l.contains("error")).findFirst().orElse(numbers);
    long expected = StreamSupport.stream(r.json().get("findings").spliterator(), false).filter(f -> f.get("severity").asText().equals("ERROR")).count();
    assertTrue(errors.endsWith(" " + expected), errors + ", and the report has " + expected);
  }

  // ---------------------------------------------------------------- recordings

  private void recording() {
    String base = "https://video.example.com/";
    new Har().playlist(base + "master.m3u8", master("avc1.64001f,ec-3").split("\n")).playlist(base + "v.m3u8", video(false).split("\n"))
        .media(base + "0.ts", new byte[] {0x47}, 0.1).playlist(base + "de.m3u8", texts(false).split("\n"))
        .media(base + "de.vtt", webVtt("fr").getBytes(StandardCharsets.UTF_8), 0.1)
        .write(work.resolve("player.har"));
  }

  @Test
  void aRecordingAlone() throws Exception {
    recording();
    Run r = run("--players", "video.js,apple", "--subtitles", "-f", "json", "player.har");
    assertEquals(Main.EXIT_FINDINGS, r.code(), r.err());
    assertEquals(List.of("PLAYER_CANNOT_PLAY", "SUBTITLES_LANGUAGE_DIFFERS"), codes(r.json()));
    assertFalse(notes(r.json()).stream().anyMatch(n -> n.contains("left out, because")), notes(r.json()).toString());
    assertEquals(List.of(), server.requests());
  }

  /** Before anything is loaded, with the first option that doesn't go with it. */
  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      --origin https://www.example.com                | --origin
      --loudness                                      | --loudness
      --loudness --origin https://www.example.com     | --origin
      --players all --subtitles --loudness            | --loudness
      """)
  void whatARecordingDoesNotHave(String options, String named) {
    recording();
    List<String> args = new ArrayList<>(List.of(options.split(" ")));
    args.add("player.har");
    unusable(run(args.toArray(String[]::new)), named + " doesn't go with a recording: nothing is requested from the network");
  }

  // ---------------------------------------------------------------- the settings file

  /** The review has to know what the other checks have found, or it says that all is well. */
  @Test
  void theReviewGetsTheirFindings() throws Exception {
    server.route("/v1/chat/completions", TestServer.text(200, "application/json", JSON.writeValueAsString(Map.of("choices",
        List.of(Map.of("message", Map.of("content", "{\"status\":\"FAIL\",\"summary\":\"One sentence.\",\"issues\":[]}")))))));
    Path config = Files.writeString(work.resolve("settings.properties"), "ai.provider=openai\nopenai.api.key=test-key-not-real\nopenai.base.url=" + server.base()
        + "\n");
    List<String> args = new ArrayList<>(List.of("--config", config.toString(), "-f", "json", stream));
    args.addAll(List.of(OPTIONS));
    Run r = run(Map.of(), "", args.toArray(String[]::new));
    assertEquals(Main.EXIT_FINDINGS, r.code(), r.err());
    assertEquals(ALL_FOUR, codes(r.json()));
    assertTables(r.json());
    String prompt = server.requests("/v1/chat/completions").get(0).body();
    ALL_FOUR.forEach(c -> assertTrue(prompt.contains(c), c + " is missing in " + prompt));
    assertFalse(r.out().contains("test-key-not-real") || r.err().contains("test-key-not-real"));
  }

  // ---------------------------------------------------------------- wrong use

  private void unusable(Run r, String message) {
    assertEquals(Main.EXIT_USAGE, r.code(), r.out());
    assertEquals("hls-analyzer: " + message, r.err().strip());
    assertEquals("", r.out());
    assertEquals(List.of(), server.requests(), "nothing is loaded");
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
      vlc                | there is no player "vlc". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all
      ~~                 | there is no player "". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all
      hls.js,,apple      | there is no player "". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all
      apple:2020         | apple has no model years. Only webos and tizen have them
      all,webos:2013     | the model year of webos has to be from 2014 to 2026
      tizen:next         | the model year of tizen has to be from 2015 to 2026
      """)
  void playersThatDontExist(String players, String message) throws Exception {
    recording();
    Files.writeString(work.resolve("list.txt"), stream + "\n");
    unusable(run("--players", players, stream), "--players: " + message);
    unusable(run("--players=" + players, "--streams", "list.txt"), "--players: " + message);
    unusable(run("--players=" + players, "player.har"), "--players: " + message);
    unusable(run("--players=" + players, "--compare", stream, "--watch", "1s", stream), "--players: " + message);
  }

  /** What somebody writes must not become a command for the terminal, not even in a message about it. */
  @Test
  void aNameWithControlCharacters() {
    Run r = run("--players", "x\u001b[2J", stream);
    assertEquals(Main.EXIT_USAGE, r.code());
    assertFalse(r.err().contains("\u001b"), r.err());
  }

  @Test
  void aListNeedsThemToBeRight() throws Exception {
    Files.writeString(work.resolve("list.txt"), stream + "\n");
    unusable(run("--origin", "example", "--streams", "list.txt"), "--origin expects the address of a web page, such as https://www.example.com");
    unusable(run("--loudness", "--ffmpeg", without, "--streams", "list.txt"),
        "--loudness needs ffmpeg with the filter ebur128, which was not found (--ffmpeg PATH says where it is)");
  }

  @Test
  void valuesAreNeeded() {
    for (String option : List.of("--players", "--origin")) {
      Run r = run(stream, option);
      assertEquals(Main.EXIT_USAGE, r.code(), option);
      assertTrue(r.err().contains("Missing required parameter for option '" + option + "'"), r.err());
    }
    assertEquals(List.of(), server.requests());
  }
}
