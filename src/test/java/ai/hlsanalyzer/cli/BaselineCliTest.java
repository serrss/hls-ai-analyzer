package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.TestServer;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --baseline} through the command line: what a second run reports and how it exits. */
class BaselineCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  @TempDir
  Path work;

  private TestServer server;
  private Path baseline;

  private record Run(int code, String out, String err) {}

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
    baseline = work.resolve("baseline.json");
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private Run run(Map<String, String> env, String... args) {
    Main main = new Main();
    main.env = env;
    main.workingDir = work;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("-q", "--ffprobe", work.resolve("no-ffprobe").toString()));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private Run check(String... args) {
    List<String> all = new ArrayList<>(List.of("--no-ai"));
    all.addAll(List.of(args));
    return run(Map.of(), all.toArray(String[]::new));
  }

  /** Writes the baseline for {@code input}. */
  private void remember(String input, String... options) {
    List<String> all = new ArrayList<>(List.of("--json", baseline.toString()));
    all.addAll(List.of(options));
    all.add(input);
    Run r = check(all.toArray(String[]::new));
    assertTrue(Files.exists(baseline), r.err());
  }

  private JsonNode compare(String input, String... options) throws IOException {
    List<String> all = new ArrayList<>(List.of("-f", "json", "--baseline", baseline.toString()));
    all.addAll(List.of(options));
    all.add(input);
    Run r = check(all.toArray(String[]::new));
    JsonNode j = JSON.readTree(r.out());
    assertEquals(j.path("counts").path("errors").asInt() > 0 ? 1 : 0, r.code(), "exit code: " + r.out());
    return j;
  }

  private static List<String> codes(JsonNode report) {
    return report.path("findings").findValuesAsText("code");
  }

  private static String notes(JsonNode report) {
    return report.path("notes").toString();
  }

  /** One error, one warning and one info. */
  private Path flawed(String... more) throws IOException {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
        "#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-CUSTOM:1"));
    l.addAll(List.of(more));
    l.addAll(List.of("#EXTINF:5.0,", "seg0.ts", "#EXTINF:2.0,", "seg1.ts"));
    return Files.writeString(work.resolve("bad.m3u8"), lines(l.toArray(String[]::new)));
  }

  private static final List<String> FLAWS = List.of("EXTINF_EXCEEDS_TARGET", "VOD_WITHOUT_ENDLIST", "UNKNOWN_TAG");

  // ------------------------------------------------------------------ the second run

  @Nested
  class SecondRun {

    @Test
    void nothingNewMeansSuccess() throws Exception {
      String input = flawed().toString();
      assertEquals(1, check("--segments", "0", input).code());
      remember(input, "--segments", "0");
      JsonNode before = JSON.readTree(Files.readString(baseline));
      assertEquals(FLAWS, codes(before));

      JsonNode j = compare(input, "--segments", "0");
      assertEquals(List.of(), codes(j));
      assertEquals("OK", j.path("status").asText());
      assertEquals("{\"errors\":0,\"warnings\":0,\"info\":0}", j.path("counts").toString());
      assertEquals("[\"Left out by --baseline: 3 known finding(s).\"]", notes(j));
      assertEquals(0, check("--segments", "0", "--fail-on", "info", "--baseline", baseline.toString(), input).code());
    }

    @Test
    void linesThatMovedAreStillKnownAndOnlyTheNewFindingFails() throws Exception {
      String input = flawed().toString();
      remember(input, "--segments", "0");
      flawed("# a comment", "# another one");
      assertEquals(List.of(), codes(compare(input, "--segments", "0")));

      flawed("#EXT-X-MEDIA-SEQUENCE:abc");
      JsonNode j = compare(input, "--segments", "0");
      assertEquals(List.of("MEDIA_SEQUENCE_INVALID"), codes(j), j.toString());
      assertEquals("FAIL", j.path("status").asText());
      assertTrue(notes(j).contains("3 known"), notes(j));
    }

    @Test
    void oneMoreFindingOfAKnownCheckIsNew() throws Exception {
      String input = flawed().toString();
      remember(input, "--segments", "0");
      flawed("#EXT-X-OTHER:1");
      JsonNode j = compare(input, "--segments", "0");
      assertEquals(List.of("UNKNOWN_TAG"), codes(j));
      assertTrue(j.path("findings").get(0).path("message").asText().contains("EXT-X-OTHER"), j.toString());
    }

    @Test
    void anUnrelatedBaselineChangesNothing() throws Exception {
      remember(Fixtures.path("media/valid-media.m3u8").toString(), "--segments", "0");
      JsonNode j = compare(flawed().toString(), "--segments", "0");
      assertEquals(FLAWS, codes(j));
      assertEquals("[]", notes(j), "no note when nothing was left out");
    }

    @Test
    void ignoreComesFirstAndBothAreNoted() throws Exception {
      String input = flawed().toString();
      remember(input, "--segments", "0");
      JsonNode j = compare(input, "--segments", "0", "--ignore", "UNKNOWN_TAG");
      assertEquals(List.of(), codes(j));
      assertEquals("[\"Ignored by --ignore: UNKNOWN_TAG (1).\",\"Left out by --baseline: 2 known finding(s).\"]",
          notes(j));
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "markdown", "html"})
    void theNoteIsInEveryReportForPeople(String format) throws Exception {
      String input = flawed().toString();
      remember(input, "--segments", "0");
      Run r = check("--segments", "0", "-f", format, "--baseline", baseline.toString(), input);
      assertEquals(0, r.code());
      assertTrue(r.out().contains("Left out by --baseline: 3 known finding(s)."), r.out());
      assertFalse(r.out().contains("EXTINF_EXCEEDS_TARGET"), r.out());
    }

    /** The old file is read before the new one replaces it. */
    @Test
    void theBaselineMayBeTheReportThatIsWritten() throws Exception {
      String input = flawed().toString();
      remember(input, "--segments", "0");
      flawed("#EXT-X-OTHER:1");
      Run r = check("--segments", "0", "--baseline", baseline.toString(), "--json", baseline.toString(), input);
      assertEquals(0, r.code(), r.err());
      assertEquals(List.of("UNKNOWN_TAG"), codes(JSON.readTree(Files.readString(baseline))));
    }

    @Test
    void theReviewSeesOnlyWhatIsNew() throws Exception {
      String input = flawed().toString();
      remember(input, "--segments", "0");
      flawed("#EXT-X-MEDIA-SEQUENCE:abc");
      server.route("/v1/chat/completions", TestServer.text(200, "application/json",
          JSON.writeValueAsString(Map.of("choices", List.of(Map.of("message",
              Map.of("content", "{\"status\":\"FAIL\",\"summary\":\"s\",\"issues\":[]}")))))));
      run(Map.of("OPENAI_API_KEY", "test-key-not-real", "OPENAI_BASE_URL", server.base()), "--segments", "0",
          "--baseline", baseline.toString(), input);
      String prompt = server.requests("/v1/chat/completions").get(0).body();
      assertTrue(prompt.contains("MEDIA_SEQUENCE_INVALID"), prompt);
      FLAWS.forEach(c -> assertFalse(prompt.contains(c), c + " in " + prompt));
    }
  }

  // ------------------------------------------------------------------ streams on a server

  @Nested
  class Streams {

    private String media(String body) {
      return lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2", "#EXT-X-PLAYLIST-TYPE:VOD", body,
          "#EXT-X-ENDLIST");
    }

    private void master(String... variants) {
      List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:3"));
      for (String v : variants) {
        l.add("#EXT-X-STREAM-INF:BANDWIDTH=9000000,CODECS=\"mp4a.40.2\"");
        l.add(v);
      }
      server.playlist("/live/master.m3u8", lines(l.toArray(String[]::new)));
    }

    private String url(String token) {
      return server.uri("/live/master.m3u8") + "?token=" + token;
    }

    /** New tokens in every URL, with and without --redact on either side. */
    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "false, true", "true, true"})
    void newTokensAreNotNewFindings(boolean redactBaseline, boolean redactNow) throws Exception {
      String[] before = redactBaseline ? new String[] {"--redact"} : new String[0];
      String[] now = redactNow ? new String[] {"--redact"} : new String[0];
      for (String token : List.of("fake1", "fake2")) {
        master("v1.m3u8?sig=" + token, "gone.m3u8?sig=" + token);
        server.playlist("/live/v1.m3u8", media("#EXT-X-CUSTOM:1\n#EXTINF:5.0,\nmissing.ts?token=" + token));
        if (token.equals("fake1")) {
          remember(url(token), before);
          List<String> found = codes(JSON.readTree(Files.readString(baseline)));
          assertTrue(found.containsAll(List.of("PLAYLIST_UNREACHABLE", "SEGMENT_UNREACHABLE", "UNKNOWN_TAG")),
              found.toString());
        }
      }
      JsonNode j = compare(url("fake2"), now);
      assertEquals(List.of(), codes(j), j.path("findings").toString());
    }

    @Test
    void aVariantThatBreaksLaterIsNew() throws Exception {
      server.playlist("/live/v1.m3u8", media("#EXTINF:2.0,\nok.ts"))
          .playlist("/live/v2.m3u8", media("#EXTINF:2.0,\nmissing2.ts"))
          .route("/live/ok.ts", TestServer.bytes("video/mp2t", Fixtures.bytes("media/seg0.ts"), true));
      master("v2.m3u8");
      remember(url("fake1"));
      master("v1.m3u8", "v2.m3u8", "gone.m3u8");
      assertEquals(List.of("PLAYLIST_UNREACHABLE"), codes(compare(url("fake1"))));
    }

    /** Two variants whose segments are there or not; the same message about both is merged into one finding. */
    private void segments(boolean first, boolean second) {
      server.playlist("/live/v1.m3u8", media("#EXTINF:2.0,\ns1.ts"))
          .playlist("/live/v2.m3u8", media("#EXTINF:2.0,\ns2.ts"));
      master("v1.m3u8", "v2.m3u8");
      TestServer.Handler ok = TestServer.bytes("video/mp2t", Fixtures.bytes("media/seg0.ts"), true);
      TestServer.Handler gone = TestServer.text(404, "text/plain", "gone");
      server.route("/live/s1.ts", first ? ok : gone).route("/live/s2.ts", second ? ok : gone);
    }

    @Test
    void aKnownProblemThatSpreadsToAnotherVariantIsNew() throws Exception {
      segments(false, true);
      remember(url("fake1"));
      assertEquals(List.of(), codes(compare(url("fake1"))));
      segments(false, false);
      JsonNode j = compare(url("fake1"));
      assertEquals(List.of("SEGMENT_UNREACHABLE"), codes(j), "the segment of v2 is missing now: " + notes(j));
    }

    @Test
    void repairingOneVariantDoesNotMakeTheOtherOnesProblemNew() throws Exception {
      segments(false, false);
      remember(url("fake1"));
      assertEquals(List.of(), codes(compare(url("fake1"))));
      segments(true, false);
      JsonNode j = compare(url("fake1"));
      assertEquals(List.of(), codes(j), "v2 was broken before: " + j.path("findings"));
    }
  }

  // ------------------------------------------------------------------ files that can't be used

  @Nested
  class Unusable {

    private void assertRefused(Path file) {
      Run r = check("--baseline", file.toString(), server.uri("/a.m3u8").toString());
      assertEquals(2, r.code(), r.err());
      assertEquals(1, r.err().lines().count(), "one line: " + r.err());
      assertTrue(r.err().startsWith("hls-analyzer: --baseline: cannot use " + file + ": "), r.err());
      assertFalse(r.err().strip().endsWith(": null"), r.err());
      assertTrue(r.out().isEmpty(), r.out());
      assertTrue(server.requests().isEmpty(), "refused before any request");
    }

    @Test
    void missingFileOrDirectory() {
      assertRefused(work.resolve("missing.json"));
      assertRefused(work);
      assertTrue(check("--baseline", work.resolve("missing.json").toString(), "x.m3u8").err().contains("no such file"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\n", "{}", "[]", "null", "{\"findings\":1}", "{\"findings\":[", "#EXTM3U\n",
        "\u001b[31mred", "\0\0", "{\n\n\n  oops\n}"})
    void otherContent(String content) throws Exception {
      Path file = Files.writeString(work.resolve("other.json"), content);
      assertRefused(file);
      Run r = check("--baseline", file.toString(), "x.m3u8");
      assertFalse(r.err().contains("\u001b") || r.err().contains("\0"), r.err());
    }

    @Test
    void otherReportsOfThisTool() throws Exception {
      Path html = work.resolve("r.html");
      Path sarif = work.resolve("r.sarif");
      Path text = work.resolve("r.txt");
      check("--segments", "0", "--html", html.toString(), "--sarif", sarif.toString(), "-o", text.toString(),
          flawed().toString());
      for (Path report : List.of(html, sarif, text)) {
        assertTrue(Files.size(report) > 0);
        assertRefused(report);
      }
    }

    @Test
    void hugeGarbage() throws Exception {
      assertRefused(Files.writeString(work.resolve("deep.json"), "[".repeat(2_000_000)));
      assertRefused(Files.writeString(work.resolve("long.json"), "x".repeat(2_000_000)));
      assertRefused(Files.write(work.resolve("zeros.json"), new byte[2_000_000]));
    }
  }
}
