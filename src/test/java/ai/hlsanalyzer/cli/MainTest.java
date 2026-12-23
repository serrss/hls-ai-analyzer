package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.hlsanalyzer.config.AiProvider;
import ai.hlsanalyzer.config.Settings;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Examples;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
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

class MainTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String KEY = "test-key-not-real";

  @TempDir
  Path work;

  private TestServer server;

  record Run(int code, String out, String err) {}

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  /**
   * A fake environment: never the real one. The base URLs point at a closed loopback port unless a
   * test overrides them, so nothing can ever reach a real API (or an Ollama running on this machine).
   */
  private Map<String, String> env(String... pairs) {
    Map<String, String> env = new HashMap<>();
    for (AiProvider p : AiProvider.values()) {
      env.put(p.env("BASE_URL"), "http://127.0.0.1:9");
    }
    for (int i = 0; i < pairs.length; i += 2) {
      env.put(pairs[i], pairs[i + 1]);
    }
    return env;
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
    int code = cl.execute(args);
    return new Run(code, out.toString(), err.toString());
  }

  /** Deterministic defaults: no AI, no real ffprobe, no progress noise. */
  private Run check(String... args) {
    List<String> all = new ArrayList<>(List.of("--no-ai", "-q", "--ffprobe", work.resolve("no-ffprobe").toString()));
    all.addAll(List.of(args));
    return run(env(), all.toArray(String[]::new));
  }

  private Path write(String name, String... lines) throws IOException {
    return Files.writeString(work.resolve(name), lines(lines));
  }

  /** Without errors or warnings, but with something to explain, so the model is asked. */
  private String withInfo() throws IOException {
    return write("info.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-FOO", "#EXTINF:6,", "a.ts", "#EXT-X-ENDLIST").toString();
  }

  private static String fixture(String resource) {
    return Fixtures.path(resource).toString();
  }

  // ------------------------------------------------------------------ repeated options

  /** A script can append to its defaults: the last value wins, and lists grow. */
  @Nested
  class RepeatedOptions {

    /** Warnings and an info, but no error. */
    private String playlist() throws IOException {
      return write("warn.m3u8", "#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2", "#EXT-X-PLAYLIST-TYPE:VOD",
          "#EXT-X-CUSTOM:1", "#EXTINF:2.0,", "seg0.ts").toString();
    }

    @Test
    void theLastValueWins() throws IOException {
      String url = playlist();
      assertEquals(1, check("--segments", "0", "--fail-on", "error", url, "--fail-on", "warning").code());
      assertEquals(0, check("--segments", "0", "--fail-on", "warning", "--fail-on", "error", url).code());
      Run format = check("--segments=0", "-f", "json", "--format", "markdown", "-q", url, "--no-ai");
      assertTrue(format.out().startsWith("# HLS analysis"), format.out() + format.err());
      assertEquals(2, check("--segments", "0", "--segments", "-1", url).code(), "the last value is the one checked");
      assertEquals(2, check("--segments", "x", "--segments", "0", url).code(), "every value must be readable");
    }

    @ParameterizedTest
    @CsvSource({"1, 3, 3", "3, 1, 1", "3, 0, 0"})
    void segments(String first, String last, int downloaded) {
      server.playlist("/a.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "0.ts",
          "#EXTINF:2,", "1.ts", "#EXTINF:2,", "2.ts", "#EXTINF:2,", "3.ts", "#EXT-X-ENDLIST"));
      check("--segments", first, server.uri("/a.m3u8").toString(), "--segments", last);
      assertEquals(downloaded, server.requests().stream().filter(r -> r.path().endsWith(".ts")).count());
    }

    @Test
    void ignoreAccumulates() throws Exception {
      String url = playlist();
      List<String> all = codes(url);
      assertEquals(3, all.size(), all.toString());
      assertEquals(all.subList(1, 3), codes(url, "--ignore", all.get(0)));
      assertEquals(all.subList(2, 3), codes(url, "--ignore", all.get(0), "--ignore", all.get(1)));
      assertEquals(List.of(), codes(url, "--ignore", all.get(2), "--ignore", "SEC_*," + all.get(1), "--ignore", all.get(0)));
    }

    private List<String> codes(String url, String... options) throws IOException {
      List<String> args = new ArrayList<>(List.of("--segments", "0", "-f", "json", url));
      args.addAll(List.of(options));
      List<String> codes = new ArrayList<>();
      JSON.readTree(check(args.toArray(String[]::new)).out()).path("findings").forEach(f -> codes.add(f.path("code").asText()));
      return codes;
    }

    @Test
    void headersAccumulate() {
      server.playlist("/a.m3u8", "#EXTM3U\n");
      check("-H", "X-One: 1", "--segments", "0", "--header", "X-Two: 2", server.uri("/a.m3u8").toString(), "-H", "X-One: 3");
      TestServer.Request r = server.requests().get(0);
      assertEquals(List.of("1", "3"), r.headers().get("X-one"), r.toString());
      assertEquals("2", r.header("X-Two"));
    }

    @Test
    void aSecondUrlIsStillRefused() throws IOException {
      Run r = check("--segments", "0", playlist(), fixture("media/valid-media.m3u8"));
      assertEquals(2, r.code());
      assertTrue(r.err().contains("give one URL"), r.err());
    }
  }

  // ------------------------------------------------------------------ usage and exit codes

  @Nested
  class Usage {

    @Test
    void version() {
      Run r = run(env(), "--version");
      assertEquals(0, r.code());
      assertTrue(r.out().startsWith("hls-analyzer "), r.out());
    }

    @Test
    void help() {
      Run r = run(env(), "--help");
      assertEquals(0, r.code());
      for (String s : List.of("Usage: hls-analyzer", "--format", "--sample", "--jobs", "--json", "--watch",
          "--fail-on", "Exit codes:", "OPENAI_API_KEY", "ANTHROPIC_API_KEY", "GEMINI_API_KEY", "--ai-provider",
          "HLS_AI_PROVIDER")) {
        assertTrue(r.out().contains(s), s + " missing from help");
      }
    }

    @Test
    void unknownOptionOrMissingUrlIsUsageError() {
      assertEquals(2, run(env(), "--frobnicate", "x.m3u8").code());
      Run missing = run(env());
      assertEquals(2, missing.code());
      assertTrue(missing.err().contains("give a playlist URL or path"), missing.err());
      assertEquals(2, check("--ignore", "SEC_*").code(), "options alone are not an input");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "--segments | -1", "--timeout | 0", "--jobs | 0", "--jobs | 33", "--format | xml", "--sample | random",
        "--fail-on | fatal", "--variants | some"})
    void invalidOptionValues(String option, String value) {
      Run r = check(option, value, fixture("media/valid-media.m3u8"));
      assertEquals(2, r.code(), r.err());
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "0", "0s", "1.5m", "9999999s", "5 minutes"})
    void invalidWatchDuration(String value) {
      Run r = check("--watch", value, fixture("media/valid-media.m3u8"));
      assertEquals(2, r.code());
      assertTrue(r.err().contains("--watch expects a duration"), r.err());
    }

    @Test
    void invalidUrl() {
      Run r = check("http://exa mple.com/x.m3u8");
      assertEquals(2, r.code());
      assertTrue(r.err().contains("not a valid URL or path"), r.err());
    }

    @Test
    void unreadableConfigFile() {
      Run r = run(env(), "--config", work.resolve("missing.properties").toString(), fixture("media/valid-media.m3u8"));
      assertEquals(2, r.code());
      assertTrue(r.err().contains("cannot read config file"), r.err());
    }

    @Test
    void insecureBaseUrlIsRejectedBeforeAnyFetch() {
      Run r = run(env("OPENAI_BASE_URL", "http://api.example.com"), server.uri("/master.m3u8").toString());
      assertEquals(2, r.code());
      assertTrue(r.err().contains("must use https"), r.err());
      assertTrue(server.requests().isEmpty());
    }

    @Test
    void missingLocalFileIsAFetchError() {
      Run r = check(work.resolve("nope.m3u8").toString());
      assertEquals(3, r.code());
      assertTrue(r.err().contains("could not fetch"), r.err());
    }

    @Test
    void httpErrorOnTheInputIsAFetchError() {
      Run r = check(server.uri("/missing.m3u8").toString());
      assertEquals(3, r.code());
      assertTrue(r.err().contains("HTTP 404"), r.err());
    }

    @Test
    void unexpectedErrorsExitWith4() {
      Main main = new Main();
      main.env = null;
      main.workingDir = work;
      picocli.CommandLine cl = Main.commandLine(main);
      StringWriter err = new StringWriter();
      cl.setErr(new PrintWriter(err, true));
      cl.setOut(new PrintWriter(new StringWriter(), true));
      // The environment is only read for the AI review, so this must run without --no-ai.
      assertEquals(4, cl.execute(fixture("media/valid-media.m3u8")));
      assertTrue(err.toString().contains("unexpected error"), err.toString());
    }
  }

  // ------------------------------------------------------------------ results

  @Nested
  class Results {

    @Test
    void cleanStreamExitsZero() {
      Run r = check(fixture("media/valid-master.m3u8"));
      assertEquals(0, r.code(), r.out() + r.err());
      assertTrue(r.out().contains("No problems found."), r.out());
      assertTrue(r.out().contains("note: ffprobe was not found"), r.out());
      assertTrue(r.err().isEmpty(), "-q: " + r.err());
    }

    @Test
    void fileUriAndRelativePathInputs() throws IOException {
      assertEquals(0, check(Fixtures.uri("media/valid-media.m3u8").toString()).code());
      Files.copy(Fixtures.path("media/valid-media.m3u8"), work.resolve("valid-media.m3u8"));
      Files.copy(Fixtures.path("media/seg0.ts"), work.resolve("seg0.ts"));
      Run r = check("valid-media.m3u8");
      assertEquals(0, r.code(), r.out() + r.err());
      assertTrue(r.out().contains(work.resolve("valid-media.m3u8").toUri().toString()), r.out());
    }

    @Test
    void errorsExitOne() {
      Run r = check("--segments", "0", fixture("playlists/media-broken.m3u8"));
      assertEquals(1, r.code());
      assertTrue(r.out().contains("EXTINF_EXCEEDS_TARGET"), r.out());
      assertTrue(r.out().contains("Result: FAIL"), r.out());
    }

    @Test
    void failOnThreshold() throws IOException {
      Path warnings = write("warn.m3u8", "#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-PLAYLIST-TYPE:VOD", "#EXTINF:2.0,", "seg0.ts");
      assertEquals(0, check("--segments", "0", warnings.toString()).code());
      assertEquals(1, check("--segments", "0", "--fail-on", "warning", warnings.toString()).code());
      assertEquals(1, check("--segments", "0", "--fail-on", "WARNING", warnings.toString()).code(),
          "enum values are case-insensitive");

      Path info = write("info.m3u8", "#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2", "#EXT-X-CUSTOM:1",
          "#EXTINF:2.0,", "seg0.ts", "#EXT-X-ENDLIST");
      assertEquals(0, check("--segments", "0", "--fail-on", "warning", info.toString()).code());
      assertEquals(1, check("--segments", "0", "--fail-on", "info", info.toString()).code());
    }

    @Test
    void jsonAndMarkdownFormats() throws Exception {
      Run json = check("-f", "JSON", "--segments", "0", fixture("playlists/media-broken.m3u8"));
      JsonNode j = JSON.readTree(json.out());
      assertEquals("FAIL", j.path("status").asText());
      assertTrue(j.path("findings").size() > 0);
      assertEquals(1, json.code());

      Run md = check("--format", "markdown", "--segments", "0", fixture("media/valid-media.m3u8"));
      assertTrue(md.out().startsWith("# HLS analysis: OK"), md.out());
    }

    @Test
    void outputFileAndJsonSideFile() throws Exception {
      Path report = work.resolve("report.md");
      Path json = work.resolve("report.json");
      Run r = run(env(), "--no-ai", "--ffprobe", work.resolve("x").toString(), "--segments", "0", "-f", "markdown",
          "-o", report.toString(), "--json", json.toString(), fixture("media/valid-media.m3u8"));
      assertEquals(0, r.code(), r.err());
      assertTrue(r.out().isEmpty(), "the report goes to the file: " + r.out());
      assertTrue(Files.readString(report).startsWith("# HLS analysis: OK"));
      assertEquals("OK", JSON.readTree(Files.readString(json)).path("status").asText());
      assertTrue(r.err().contains("Report written to " + report), r.err());
      assertTrue(r.err().contains("· Fetching "), "progress without -q: " + r.err());
    }

    @Test
    void jsonSideFileWithTextOnStdout() throws Exception {
      Path json = work.resolve("side.json");
      Run r = check("--segments", "0", "--json", json.toString(), fixture("media/valid-media.m3u8"));
      assertTrue(r.out().contains("No problems found."), r.out());
      assertEquals("media", JSON.readTree(Files.readString(json)).path("playlistType").asText());
    }

    @Test
    void unwritableOutputsExitWith4() {
      Run out = check("--segments", "0", "-o", work.toString(), fixture("media/valid-media.m3u8"));
      assertEquals(4, out.code());
      assertTrue(out.err().contains("cannot write"), out.err());
      Run json = check("--segments", "0", "--json", work.toString(), fixture("media/valid-media.m3u8"));
      assertEquals(4, json.code());
    }

    @Test
    void samplingJobsAndVariantModesAreAccepted() {
      assertEquals(0, check("--sample", "spread", "--segments", "2", "-j", "32", fixture("media/valid-master.m3u8"))
          .code());
      Run none = check("--variants", "none", "-f", "json", fixture("media/valid-master.m3u8"));
      assertEquals(0, none.code());
      assertTrue(none.out().contains("\"role\" : \"master\""), none.out());
      assertFalse(none.out().contains("\"role\" : \"variant\""), none.out());
    }

    @Test
    void remoteServedStreamWithSegmentsOverHttp() {
      server.playlist("/live/master.m3u8", Fixtures.text("media/valid-master.m3u8"))
          .playlist("/live/valid-media.m3u8", Fixtures.text("media/valid-media.m3u8"))
          .route("/live/seg0.ts", TestServer.bytes("video/mp2t", Fixtures.bytes("media/seg0.ts"), true));
      Run r = check(server.uri("/live/master.m3u8").toString());
      assertEquals(0, r.code(), r.out());
      assertEquals(1, server.requests("/live/seg0.ts").size());
      assertTrue(server.requests("/live/seg0.ts").get(0).header("User-Agent").startsWith("hls-analyzer/"));
    }
  }

  // ------------------------------------------------------------------ SARIF and HTML reports

  /** One error, one warning and one info, none of them about the network. */
  private Path flawed(String name) throws IOException {
    Path file = work.resolve(name);
    Files.createDirectories(file.getParent());
    return Files.writeString(file, lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
        "#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-CUSTOM:1", "#EXTINF:5.0,", "seg0.ts", "#EXTINF:2.0,", "seg1.ts"));
  }

  private static List<String> codes(JsonNode findings, String field) {
    List<String> codes = new ArrayList<>();
    findings.forEach(f -> codes.add(f.path(field).asText()));
    return codes;
  }

  private static final List<String> FLAWS = List.of("EXTINF_EXCEEDS_TARGET", "VOD_WITHOUT_ENDLIST", "UNKNOWN_TAG");

  @Nested
  class ReportFiles {

    @Test
    void severalReportsInOneRun() throws Exception {
      Path input = flawed("my streams/bad.m3u8");
      Path json = work.resolve("r.json");
      Path sarif = work.resolve("r.sarif");
      Path html = work.resolve("r.html");
      Path md = work.resolve("r.md");
      Run r = check("--segments", "0", "-f", "markdown", "-o", md.toString(), "--json", json.toString(), "--sarif",
          sarif.toString(), "--html", html.toString(), input.toString());
      assertEquals(1, r.code(), r.err());
      assertEquals("", r.out());

      assertEquals(FLAWS, codes(JSON.readTree(Files.readString(json)).path("findings"), "code"));
      JsonNode results = JSON.readTree(Files.readString(sarif)).path("runs").get(0).path("results");
      assertEquals(FLAWS, codes(results, "ruleId"));
      JsonNode location = results.get(0).path("locations").get(0).path("physicalLocation");
      assertEquals("my%20streams/bad.m3u8", location.path("artifactLocation").path("uri").asText());
      assertEquals("%SRCROOT%", location.path("artifactLocation").path("uriBaseId").asText());
      assertEquals(6, location.path("region").path("startLine").asInt());
      String page = Files.readString(html);
      assertTrue(page.startsWith("<!DOCTYPE html>"), page);
      assertTrue(Files.readString(md).startsWith("# HLS analysis: FAIL"));
      for (String code : FLAWS) {
        assertTrue(page.contains("checks/" + code + "\""), code + " missing from the page");
        assertTrue(Files.readString(md).contains("`" + code + "`"), code + " missing from the Markdown");
      }
    }

    @Test
    void sideFilesLeaveStdoutAlone() throws Exception {
      Path sarif = work.resolve("r.sarif");
      Path html = work.resolve("r.html");
      Run r = check("--segments", "0", "--sarif", sarif.toString(), "--html", html.toString(),
          fixture("media/valid-media.m3u8"));
      assertEquals(0, r.code(), r.err());
      assertTrue(r.out().contains("No problems found."), r.out());
      assertEquals(0, JSON.readTree(Files.readString(sarif)).path("runs").get(0).path("results").size());
      assertTrue(Files.readString(html).contains("No problems found."));
    }

    @Test
    void asTheMainFormat() throws Exception {
      String input = flawed("bad.m3u8").toString();
      Run sarif = check("--segments", "0", "-f", "sarif", input);
      assertEquals(1, sarif.code());
      JsonNode log = JSON.readTree(sarif.out());
      assertEquals("2.1.0", log.path("version").asText());
      assertEquals("bad.m3u8", log.at("/runs/0/results/0/locations/0/physicalLocation/artifactLocation/uri").asText());

      Run html = check("--segments", "0", "-f", "HTML", input);
      assertEquals(1, html.code());
      assertTrue(html.out().startsWith("<!DOCTYPE html>"), html.out());
      assertTrue(html.out().endsWith("</html>\n"), html.out());
    }

    @ParameterizedTest
    @ValueSource(strings = {"--sarif", "--html"})
    void unwritableFilesExitWith4(String option) {
      for (Path file : List.of(work, work.resolve("no/such/dir/report"))) {
        Run r = check("--segments", "0", option, file.toString(), fixture("media/valid-media.m3u8"));
        assertEquals(4, r.code());
        assertTrue(r.err().contains("cannot write " + file), r.err());
        assertEquals("", r.out(), "no half-finished result");
      }
    }

    @Test
    void webAddressesStayAbsoluteAndTokensAreRedacted() throws Exception {
      server.playlist("/live/bad.m3u8", Files.readString(flawed("bad.m3u8")));
      Path sarif = work.resolve("r.sarif");
      Path html = work.resolve("r.html");
      Run r = check("--segments", "0", "--redact", "--sarif", sarif.toString(), "--html", html.toString(),
          server.uri("/live/bad.m3u8?token=sentinel-5b1d").toString());
      assertEquals(1, r.code(), r.err());
      JsonNode artifact = JSON.readTree(Files.readString(sarif))
          .at("/runs/0/results/0/locations/0/physicalLocation/artifactLocation");
      assertEquals(server.uri("/live/bad.m3u8?token=REDACTED").toString(), artifact.path("uri").asText());
      assertFalse(artifact.has("uriBaseId"), artifact.toString());
      for (String text : List.of(Files.readString(sarif), Files.readString(html), r.out(), r.err())) {
        assertFalse(text.contains("sentinel-5b1d"), text);
      }
      assertTrue(Files.readString(html).contains("token=REDACTED"));
    }

    @Test
    void hostilePlaylistAndReviewCannotAddMarkup() throws Exception {
      String attack = "</style><script>alert(1)</script>";
      Path evil = write("evil.m3u8", "#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-" + attack + ":1", "#EXTINF:2.0,", "seg0.ts", "#EXT-X-ENDLIST");
      server.route("/v1/chat/completions", TestServer.text(200, "application/json", completion(attack)));
      Path html = work.resolve("r.html");
      Run r = run(env("OPENAI_API_KEY", KEY, "OPENAI_BASE_URL", server.base()), "-q", "--segments", "0", "--ffprobe",
          work.resolve("x").toString(), "--html", html.toString(), evil.toString());
      assertEquals(0, r.code(), r.err());
      String page = Files.readString(html);
      assertFalse(page.toLowerCase().contains("<script"), page);
      assertEquals(page.indexOf("</style>"), page.lastIndexOf("</style>"), "one style element");
      assertTrue(page.contains("Unrecognized tag EXT-X-&lt;/style&gt;&lt;script&gt;"), page);
      assertTrue(page.contains("<p>&lt;/style&gt;&lt;script&gt;alert(1)&lt;/script&gt;</p>"), "summary: " + page);
    }

    /** JSON may carry half of a surrogate pair, which has no UTF-8 form. */
    @Test
    void brokenUnicodeInTheReviewDoesNotLoseTheReport() throws Exception {
      server.route("/v1/chat/completions", TestServer.text(200, "application/json",
          "{\"choices\":[{\"message\":{\"content\":\"{\\\"status\\\":\\\"OK\\\",\\\"summary\\\":"
              + "\\\"cut \\\\ud83d\\\",\\\"issues\\\":[]}\"}}]}"));
      Path html = work.resolve("r.html");
      Run r = run(env("OPENAI_API_KEY", KEY, "OPENAI_BASE_URL", server.base()), "-q", "--segments", "0", "--ffprobe",
          work.resolve("x").toString(), "--html", html.toString(), withInfo());
      assertEquals(0, r.code(), r.err());
      assertTrue(Files.readString(html).contains("<p>cut "));
    }
  }

  /** A chat completion whose every text field is {@code text}. */
  private static String completion(String text) throws IOException {
    String review = JSON.writeValueAsString(Map.of("status", "WARN", "summary", text, "issues",
        List.of(Map.of("severity", text, "title", text, "explanation", text, "recommendation", text))));
    return JSON.writeValueAsString(Map.of("choices", List.of(Map.of("message", Map.of("content", review)))));
  }

  // ------------------------------------------------------------------ --ignore

  @Nested
  class Ignore {

    private JsonNode json(int expectedCode, String... args) throws IOException {
      List<String> all = new ArrayList<>(List.of("--segments", "0", "-f", "json"));
      all.addAll(List.of(args));
      Run r = check(all.toArray(String[]::new));
      assertEquals(expectedCode, r.code(), r.out() + r.err());
      return JSON.readTree(r.out());
    }

    @Test
    void withoutItEverythingIsReported() throws Exception {
      JsonNode j = json(1, flawed("bad.m3u8").toString());
      assertEquals(FLAWS, codes(j.path("findings"), "code"));
      assertFalse(j.path("notes").toString().contains("--ignore"), j.path("notes").toString());
    }

    @Test
    void changesFindingsCountsStatusAndExitCode() throws Exception {
      JsonNode j = json(0, "--ignore", "extinf_exceeds_target", flawed("bad.m3u8").toString());
      assertEquals(List.of("VOD_WITHOUT_ENDLIST", "UNKNOWN_TAG"), codes(j.path("findings"), "code"));
      assertEquals(0, j.path("counts").path("errors").asInt(-1));
      assertEquals(1, j.path("counts").path("warnings").asInt());
      assertEquals("WARN", j.path("status").asText());
      assertTrue(j.path("notes").toString().contains("Ignored by --ignore: EXTINF_EXCEEDS_TARGET (1)."),
          j.path("notes").toString());
    }

    @Test
    void listsPrefixesAndRepeatedOptions() throws Exception {
      JsonNode j = json(0, "--fail-on", "info", "--ignore", "EXTINF_*, unknown_tag", "--ignore", "VOD_WITHOUT_ENDLIST",
          flawed("bad.m3u8").toString());
      assertEquals(0, j.path("findings").size(), j.toString());
      assertEquals("OK", j.path("status").asText());
      assertTrue(j.path("notes").toString().contains(
          "Ignored by --ignore: EXTINF_EXCEEDS_TARGET (1), UNKNOWN_TAG (1), VOD_WITHOUT_ENDLIST (1)."),
          j.path("notes").toString());
    }

    @Test
    void aStarIgnoresEverything() throws Exception {
      assertEquals("OK", json(0, "--fail-on", "info", "--ignore", "*", flawed("bad.m3u8").toString()).path("status")
          .asText());
    }

    @Test
    void failOnLooksAtWhatIsLeft() throws Exception {
      json(1, "--fail-on", "warning", "--ignore", "EXTINF_EXCEEDS_TARGET", flawed("bad.m3u8").toString());
    }

    @Test
    void theNoteIsInEveryFormat() throws Exception {
      String input = flawed("bad.m3u8").toString();
      for (String format : List.of("text", "markdown", "html")) {
        Run r = check("--segments", "0", "-f", format, "--ignore", "UNKNOWN_TAG", input);
        assertTrue(r.out().contains("Ignored by --ignore: UNKNOWN_TAG (1)."), format + ": " + r.out());
      }
      Run sarif = check("--segments", "0", "-f", "sarif", "--ignore", "UNKNOWN_TAG", input);
      assertFalse(sarif.out().contains("UNKNOWN_TAG"), sarif.out());
    }

    @ParameterizedTest
    @ValueSource(strings = {"TAB_CHARACTERS", "SEC_*,tab_charakter", "NO_SUCH_*"})
    void aTypoIsAUsageErrorBeforeAnyFetch(String value) {
      server.playlist("/media.m3u8", Fixtures.text("media/valid-media.m3u8"));
      Path json = work.resolve("r.json");
      Run r = check("--ignore", value, "--json", json.toString(), server.uri("/media.m3u8").toString());
      assertEquals(2, r.code());
      String typo = value.substring(value.indexOf(',') + 1);
      assertTrue(r.err().contains("--ignore: no check matches '" + typo + "'"), r.err());
      assertTrue(r.err().contains("--list-checks"), r.err());
      assertEquals("", r.out());
      assertEquals(List.of(), server.requests());
      assertFalse(Files.exists(json));
    }

    /** Whatever code a report shows must be accepted by --ignore. */
    @Test
    void aDeprecatedTagCanBeIgnored() throws Exception {
      Path input = write("cache.m3u8", "#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-ALLOW-CACHE:YES", "#EXTINF:2.0,", "seg0.ts", "#EXT-X-ENDLIST");
      assertEquals(List.of("DEPRECATED_TAG"), codes(json(0, input.toString()).path("findings"), "code"));
      assertEquals(0, json(0, "--ignore", "DEPRECATED_TAG", input.toString()).path("findings").size());
    }

    @Test
    void theReviewDoesNotGetIgnoredFindings() throws Exception {
      server.route("/v1/chat/completions", TestServer.text(200, "application/json", completion("fine")));
      Run r = run(env("OPENAI_API_KEY", KEY, "OPENAI_BASE_URL", server.base()), "-q", "--segments", "0", "--ffprobe",
          work.resolve("x").toString(), "--ignore", "EXTINF_EXCEEDS_TARGET,UNKNOWN_*", flawed("bad.m3u8").toString());
      assertEquals(0, r.code(), r.err());
      assertEquals(1, server.requests("/v1/chat/completions").size());
      String body = server.requests("/v1/chat/completions").get(0).body();
      JsonNode sent = JSON.readTree(JSON.readTree(body).at("/messages/1/content").asText());
      assertEquals(List.of("VOD_WITHOUT_ENDLIST"), codes(sent.path("findings"), "code"));
      assertEquals(0, sent.path("counts").path("errors").asInt(-1));
      assertEquals(0, sent.path("counts").path("info").asInt(-1));
      assertFalse(body.contains("EXTINF_EXCEEDS_TARGET"), body);
      assertFalse(body.contains("UNKNOWN_TAG"), body);
      assertTrue(r.out().contains("Ignored by --ignore: EXTINF_EXCEEDS_TARGET (1), UNKNOWN_TAG (1)."), r.out());
    }
  }

  // ------------------------------------------------------------------ --list-checks and --explain

  @Nested
  class Checks {

    @Test
    void listHasEveryCheckUnderItsHeading() {
      Run r = run(env(), "--list-checks");
      assertEquals(0, r.code());
      assertEquals("", r.err());
      List<String> lines = r.out().lines().toList();
      List<CheckCatalog.Check> all = CheckCatalog.get().all();
      for (CheckCatalog.Check c : all) {
        assertEquals(1, lines.stream().filter(l -> l.matches("  " + c.code() + " +" + c.severity())).count(), c.code());
      }
      for (String heading : List.of("Playlist rules", "Segments", "Security")) {
        assertEquals(1, lines.stream().filter(heading::equals).count(), heading);
      }
      assertEquals(all.size() + " checks. --explain CODE describes one.", lines.get(lines.size() - 1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"TAB_CHARACTER", "tab_character", " Tab_Character "})
    void explain(String code) {
      Run r = run(env(), "--explain", code);
      assertEquals(0, r.code(), r.err());
      List<String> lines = r.out().lines().toList();
      assertEquals("TAB_CHARACTER  INFO  RFC 8216 §4.1", lines.get(0));
      assertTrue(lines.get(1).startsWith("A line contains a tab character"), r.out());
      assertEquals("https://hls-ai-analyzer.com/checks/TAB_CHARACTER", lines.get(2));
      assertEquals("", r.err());
    }

    @ParameterizedTest
    @ValueSource(strings = {"EXTINF_EXCEEDS_TARGET", "extinf_exceeds_target"})
    void explainShowsTheExample(String code) {
      Run r = run(env(), "--explain", code);
      assertEquals(0, r.code(), r.err());
      assertEquals(List.of("EXTINF_EXCEEDS_TARGET  ERROR  RFC 8216 §4.3.3.1",
          "A segment is longer than EXT-X-TARGETDURATION. Each EXTINF, rounded to the nearest integer, must be at most the target"
              + " duration.",
          "--fix DIR can correct this where only one correction makes sense.",
          "",
          "    #EXTM3U",
          "    #EXT-X-VERSION:3",
          "  - #EXT-X-TARGETDURATION:6",
          "  + #EXT-X-TARGETDURATION:8",
          "    #EXTINF:6.006,",
          "    1.ts",
          "    #EXTINF:8.342,",
          "    2.ts",
          "    #EXT-X-ENDLIST",
          "",
          "https://hls-ai-analyzer.com/checks/EXTINF_EXCEEDS_TARGET"), r.out().lines().toList());
      assertEquals("", r.err());
    }

    @Test
    void explainWithoutAnExample() {
      assertEquals(List.of("SEGMENT_EMPTY  ERROR", "Segment is empty (0 bytes).",
          "https://hls-ai-analyzer.com/checks/SEGMENT_EMPTY"), run(env(), "--explain", "SEGMENT_EMPTY").out().lines().toList());
    }

    @Test
    void explainHasNoColorsOutsideATerminal() {
      Examples.all().forEach((code, e) -> {
        String out = run(env(), "--explain", code).out().replace("\r\n", "\n");
        assertFalse(out.contains("\u001b"), out);
        assertTrue(out.contains(e.toString().indent(2)), out);
      });
    }

    /** Windows and small containers have another encoding, but a report is read on other systems, too. */
    @Test
    void writesUtf8WhateverTheSystemHas() throws Exception {
      Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Dfile.encoding=ISO-8859-1",
          "-Dsun.stdout.encoding=ISO-8859-1", "-Dstdout.encoding=ISO-8859-1", "-cp", System.getProperty("java.class.path"), Main.class.getName(),
          "--explain", "EXTINF_INVALID").redirectErrorStream(true).start();
      String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
      assertEquals(0, p.waitFor(), out);
      assertTrue(out.lines().findFirst().orElseThrow().contains(" \u00a7"), out);
      assertFalse(out.contains("\u001b"), out);
    }

    @Test
    void explainWithoutAReference() {
      assertEquals("SEGMENT_EMPTY  ERROR", run(env(), "--explain", "SEGMENT_EMPTY").out().lines().toList().get(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NO_SUCH_CHECK", "", "SEC_*"})
    void explainUnknownCode(String code) {
      Run r = run(env(), "--explain", code);
      assertEquals(2, r.code());
      assertEquals("", r.out());
      assertTrue(r.err().contains("no check is called '" + code + "' (--list-checks shows them all)"), r.err());
    }

    @Test
    void explainDoesNotEchoTerminalEscapes() {
      Run r = run(env(), "--explain", "\u001b[2J");
      assertFalse(r.err().contains("\u001b"), r.err());
      assertTrue(r.err().contains("\\x1b[2J"), r.err());
    }

    @Test
    void neitherFetchesAnything() {
      String url = server.uri("/media.m3u8").toString();
      assertEquals(0, run(env(), "--list-checks", url).code());
      assertEquals(0, run(env(), "--explain", "BOM", url).code());
      assertEquals(List.of(), server.requests());
    }
  }

  // ------------------------------------------------------------------ security behaviour

  @Nested
  class Security {

    @Test
    void remoteMasterCannotPointVariantsOrSegmentsAtLocalFiles() throws Exception {
      String secret = "local-sentinel-3c9e";
      Path local = write("secret.m3u8", "#EXTM3U", "# " + secret, "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "s.ts",
          "#EXT-X-ENDLIST");
      Path localSeg = Files.writeString(work.resolve("secret.ts"), secret);
      server.playlist("/master.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:3",
          "#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS=\"mp4a.40.2\"", local.toUri().toString(),
          "#EXT-X-STREAM-INF:BANDWIDTH=2,CODECS=\"mp4a.40.2\"", "media.m3u8"))
          .playlist("/media.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
              "#EXTINF:2.0,", localSeg.toUri().toString(), "#EXT-X-ENDLIST"))
          .route("/v1/chat/completions", TestServer.text(200, "application/json", "{\"choices\":[{\"message\":"
              + "{\"content\":\"{\\\"status\\\":\\\"FAIL\\\",\\\"summary\\\":\\\"s\\\",\\\"issues\\\":[]}\"}}]}"));

      Run r = run(env("OPENAI_API_KEY", KEY, "OPENAI_BASE_URL", server.base()), "-q", "-f", "json", "--ffprobe",
          work.resolve("x").toString(), server.uri("/master.m3u8").toString());

      JsonNode j = JSON.readTree(r.out());
      List<String> codes = new ArrayList<>();
      j.path("findings").forEach(f -> codes.add(f.path("code").asText()));
      assertTrue(codes.contains("PLAYLIST_UNREACHABLE"), codes.toString());
      assertTrue(codes.contains("SEGMENT_UNREACHABLE"), codes.toString());
      assertTrue(r.out().contains("refusing to read a local file"), r.out());
      assertFalse(r.out().contains(secret), "local file content leaked into the report");
      String prompt = server.requests("/v1/chat/completions").get(0).body();
      assertFalse(prompt.contains(secret), "local file content leaked into the AI prompt");
      assertTrue(prompt.contains("PLAYLIST_UNREACHABLE"));
    }

    @Test
    void escapeSequencesInPlaylistsAndAiTextAreNeutralizedOnStdout() throws Exception {
      Path evil = write("evil.m3u8", "#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-\u001b]0;owned\u0007EVIL:1", "#EXTINF:2.0,\u001b[2J", "seg0.ts", "#EXT-X-ENDLIST");
      Files.copy(Fixtures.path("media/seg0.ts"), work.resolve("seg0.ts"));
      server.route("/v1/chat/completions", TestServer.text(200, "application/json",
          "{\"choices\":[{\"message\":{\"content\":\"{\\\"status\\\":\\\"WARN\\\",\\\"summary\\\":"
              + "\\\"bad \\\\u001b[31mred\\\",\\\"issues\\\":[{\\\"severity\\\":\\\"info\\\",\\\"title\\\":"
              + "\\\"t \\\\u0007bell\\\",\\\"explanation\\\":\\\"e\\\",\\\"recommendation\\\":\\\"r\\\"}]}\"}}]}"));

      for (String format : List.of("text", "markdown")) {
        Run r = run(env("OPENAI_API_KEY", KEY, "OPENAI_BASE_URL", server.base()), "-q", "-f", format, "--ffprobe",
            work.resolve("x").toString(), evil.toString());
        assertFalse(r.out().contains("\u001b"), format + ": raw ESC reached stdout:\n" + r.out());
        assertFalse(r.out().contains("\u0007"), format + ": raw BEL reached stdout");
        assertTrue(r.out().contains("\\x1b]0;owned\\x07EVIL"), format + ": " + r.out());
        assertTrue(r.out().contains("bad \\x1b[31mred"), format + ": AI summary " + r.out());
        assertTrue(r.out().contains("\\x07bell"), format + ": AI issue title " + r.out());
      }
    }

    @Test
    void workingDirectoryConfigIsNotLoaded() throws Exception {
      assumeTrue(Settings.class.getClassLoader().getResource("config.properties") == null,
          "a config.properties on the test classpath would make this test meaningless");
      Files.writeString(work.resolve("config.properties"), "openai.api.key=checkout-key\n"
          + "openai.base.url=" + server.base() + "\n");
      Run r = run(env("OPENAI_BASE_URL", server.base()), "-q", "--segments", "0", "--ffprobe",
          work.resolve("x").toString(), fixture("media/valid-media.m3u8"));
      assertEquals(0, r.code(), r.err());
      assertTrue(r.out().contains("AI review skipped"), r.out());
      assertTrue(server.requests().isEmpty(), "no request may be made with a key from ./config.properties");
    }
  }

  // ------------------------------------------------------------------ AI review

  @Nested
  class AiReview {

    private static final String OK_COMPLETION = "{\"choices\":[{\"message\":{\"content\":\"{\\\"status\\\":"
        + "\\\"FAIL\\\",\\\"summary\\\":\\\"Fix the target duration.\\\",\\\"issues\\\":[{\\\"severity\\\":"
        + "\\\"error\\\",\\\"title\\\":\\\"EXTINF too long\\\",\\\"explanation\\\":\\\"Two segments exceed it.\\\","
        + "\\\"recommendation\\\":\\\"Raise it to 8.\\\",\\\"codes\\\":[\\\"EXTINF_EXCEEDS_TARGET\\\"]}]}\"}}],\"usage\":{\"total_tokens\":99}}";

    @Test
    void reviewIsAddedWithKeyFromEnvironment() throws Exception {
      server.route("/v1/chat/completions", TestServer.text(200, "application/json", OK_COMPLETION));
      Run r = run(env("OPENAI_API_KEY", KEY, "OPENAI_BASE_URL", server.base(), "OPENAI_MODEL", "env-model"),
          "--segments", "0", "--model", "cli-model", "--ffprobe", work.resolve("x").toString(),
          fixture("playlists/media-broken.m3u8"));
      assertEquals(1, r.code(), "the exit code follows the deterministic findings");
      assertTrue(r.out().contains("AI review (cli-model): FAIL"), r.out());
      assertTrue(r.out().contains("1. [error] EXTINF too long"), r.out());
      assertTrue(r.err().contains("· Asking cli-model to review the findings"), r.err());
      TestServer.Request req = server.requests("/v1/chat/completions").get(0);
      assertEquals("Bearer " + KEY, req.header("Authorization"));
      JsonNode body = JSON.readTree(req.body());
      assertEquals("cli-model", body.path("model").asText());
      assertTrue(body.path("messages").get(1).path("content").asText().contains("EXTINF_EXCEEDS_TARGET"));
    }

    @Test
    void keyFromExplicitConfigFile() throws Exception {
      server.route("/v1/chat/completions", TestServer.text(200, "application/json", OK_COMPLETION));
      Path cfg = Files.writeString(work.resolve("ai.properties"), "openai.api.key=" + KEY + "\nopenai.base.url="
          + server.base() + "\nopenai.model=file-model\nopenai.project.id=proj_file\n");
      Run r = run(Map.of(), "-q", "--segments", "0", "--config", cfg.toString(), "--ffprobe",
          work.resolve("x").toString(), withInfo());
      assertEquals(0, r.code(), r.err());
      assertTrue(r.out().contains("AI review (file-model)"), r.out());
      assertEquals("proj_file", server.requests("/v1/chat/completions").get(0).header("OpenAI-Project"));
    }

    @Test
    void noKeyMeansSkippedWithANote() throws Exception {
      Path empty = Files.writeString(work.resolve("empty.properties"), "");
      Run r = run(env(), "-q", "--segments", "0", "--config", empty.toString(), "--ffprobe",
          work.resolve("x").toString(), fixture("media/valid-media.m3u8"));
      assertEquals(0, r.code());
      assertTrue(r.out().contains("note: AI review skipped"), r.out());
    }

    /** Asked about a clean stream, models make problems up. */
    @Test
    void aCleanStreamIsNotReviewed() {
      server.route("/v1/chat/completions", TestServer.text(200, "application/json", OK_COMPLETION));
      Run r = run(env("OPENAI_API_KEY", KEY, "OPENAI_BASE_URL", server.base()), "--segments", "0", "--ffprobe",
          work.resolve("x").toString(), fixture("media/valid-media.m3u8"));
      assertEquals(0, r.code(), r.err());
      assertTrue(r.out().contains("note: AI review skipped: the checks found nothing to explain."), r.out());
      assertFalse(r.out().contains("AI review ("), r.out());
      assertFalse(r.err().contains("Asking"), r.err());
      assertTrue(server.requests().isEmpty());
    }

    @Test
    void errorsThatTheReviewIsSilentAboutAreListed() {
      server.route("/v1/chat/completions", TestServer.text(200, "application/json", OK_COMPLETION));
      Run r = run(env("OPENAI_API_KEY", KEY, "OPENAI_BASE_URL", server.base()), "-q", "--segments", "0", "--ffprobe",
          work.resolve("x").toString(), fixture("playlists/media-broken.m3u8"));
      assertTrue(r.out().contains("Based on EXTINF_EXCEEDS_TARGET"), r.out());
      String note = r.out().lines().filter(l -> l.contains("The AI review doesn't mention these errors: ")).findFirst().orElseThrow();
      assertTrue(note.contains("KEY_MISSING_URI") && !note.contains("EXTINF_EXCEEDS_TARGET"), note);
    }

    @Test
    void failedReviewIsANoteAndDoesNotChangeTheExitCode() throws Exception {
      server.route("/v1/chat/completions", TestServer.text(500, "application/json",
          "{\"error\":{\"message\":\"server overloaded\"}}"));
      Run r = run(env("OPENAI_API_KEY", KEY, "OPENAI_BASE_URL", server.base()), "-q", "--segments", "0",
          "--ffprobe", work.resolve("x").toString(), withInfo());
      assertEquals(0, r.code());
      assertTrue(r.out().contains("note: AI review failed: OpenAI returned HTTP 500: server overloaded"), r.out());
      assertFalse(r.out().contains("AI review ("), r.out());
    }

    @Test
    void noAiNeverCallsTheApi() {
      server.route("/v1/chat/completions", TestServer.text(200, "application/json", OK_COMPLETION));
      Run r = run(env("OPENAI_API_KEY", KEY, "OPENAI_BASE_URL", server.base()), "--no-ai", "-q", "--segments", "0",
          fixture("media/valid-media.m3u8"));
      assertEquals(0, r.code());
      assertTrue(server.requests().isEmpty());
      assertFalse(r.out().contains("AI review"), r.out());
    }
  }

  // ------------------------------------------------------------------ AI providers

  @Nested
  class AiProviders {

    private static final String ANSWER = "{\\\"status\\\":\\\"OK\\\",\\\"summary\\\":\\\"Fine.\\\",\\\"issues\\\":[]}";
    private static final String CLAUDE = "/v1/messages";
    private static final String OLLAMA = "/api/chat";

    @BeforeEach
    void routes() {
      server.route(CLAUDE, TestServer.text(200, "application/json",
          "{\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"" + ANSWER + "\"}]}"));
      server.route(OLLAMA, TestServer.text(200, "application/json", "{\"message\":{\"content\":\"" + ANSWER + "\"}}"));
    }

    private Run review(Map<String, String> env, String... args) throws IOException {
      List<String> all = new ArrayList<>(List.of("--segments", "0", "--ffprobe", work.resolve("x").toString()));
      all.addAll(List.of(args));
      all.add(withInfo());
      return run(env, all.toArray(String[]::new));
    }

    @Test
    void theKeyPicksTheProvider() throws Exception {
      Run r = review(env("ANTHROPIC_API_KEY", KEY, "ANTHROPIC_BASE_URL", server.base()));
      assertEquals(0, r.code(), r.err());
      assertTrue(r.out().contains("AI review (" + AiProvider.ANTHROPIC.defaultModel() + "): OK"), r.out());
      assertEquals(KEY, server.requests(CLAUDE).get(0).header("x-api-key"));
    }

    @Test
    void theOptionBeatsTheEnvironment() throws Exception {
      Run r = review(env("HLS_AI_PROVIDER", "openai", "OPENAI_API_KEY", "other-key", "ANTHROPIC_API_KEY", KEY,
          "ANTHROPIC_BASE_URL", server.base()), "--ai-provider", "Claude", "--model", "m");
      assertTrue(r.out().contains("AI review (m): OK"), r.out());
      assertEquals(1, server.requests().size());
    }

    @Test
    void ollamaRunsWithoutAKey() throws Exception {
      Run r = review(env("HLS_AI_PROVIDER", "ollama", "OLLAMA_MODEL", "qwen-test", "OLLAMA_BASE_URL", server.base()));
      assertEquals(0, r.code(), r.err());
      assertTrue(r.out().contains("AI review (qwen-test): OK"), r.out());
      assertTrue(r.err().contains("· Asking qwen-test to review the findings"), r.err());
    }

    @Test
    void skipNoteNamesTheKeysThatWouldHelp() throws Exception {
      assertTrue(review(env()).out().contains("AI review skipped: set OPENAI_API_KEY, ANTHROPIC_API_KEY or "
          + "GEMINI_API_KEY (or use a --config file), or pass --no-ai."));
      Run gemini = review(env("OPENAI_API_KEY", KEY), "--ai-provider", "gemini");
      assertTrue(gemini.out().contains("AI review skipped: set GEMINI_API_KEY (or use"), gemini.out());
      assertEquals(0, gemini.code());
    }

    @Test
    void invalidProviderSettingsAreUsageErrors() throws Exception {
      Run unknown = review(env(), "--ai-provider", "gpt");
      assertEquals(2, unknown.code());
      assertTrue(unknown.err().contains("unknown AI provider 'gpt' (use openai, anthropic, gemini, ollama)"),
          unknown.err());
      Run noModel = review(env(), "--ai-provider", "ollama");
      assertEquals(2, noModel.code());
      assertTrue(noModel.err().contains("Ollama needs a model"), noModel.err());
    }

    /** the AI settings are checked even though --no-ai means they won't be used. */
    @Test
    void noAiDoesNotNeedValidAiSettings() throws Exception {
      Run r = review(env("HLS_AI_PROVIDER", "ollama"), "--no-ai");
      assertEquals(0, r.code(), r.err());
    }

    /** the key is printed, and the whole report is lost with exit code 4. */
    @Test
    void malformedKeyIsANoteAndIsNotPrinted() throws Exception {
      Run r = review(env("ANTHROPIC_API_KEY", "\u201c" + KEY + "\u201d", "ANTHROPIC_BASE_URL", server.base()));
      assertFalse((r.out() + r.err()).contains(KEY), r.out() + r.err());
      assertTrue(r.out().contains("note: AI review failed"), r.out());
      assertEquals(0, r.code());
    }

    @Test
    void tokenInTheInputUrlIsUsedButNotSentToTheAi() {
      server.playlist("/live/media.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
          "#EXTINF:9.0,", "seg0.ts?sig=canary-2", "#EXT-X-ENDLIST"));
      Run r = run(env("ANTHROPIC_API_KEY", KEY, "ANTHROPIC_BASE_URL", server.base()), "-q", "--segments", "0",
          server.uri("/live/media.m3u8").toString() + "?token=canary-1");
      assertTrue(r.out().contains("AI review ("), r.out() + r.err());
      assertEquals("token=canary-1", server.requests("/live/media.m3u8").get(0).query());
      String prompt = server.requests(CLAUDE).get(0).body();
      assertFalse(prompt.contains("canary"), prompt);
      assertTrue(prompt.contains("EXTINF_EXCEEDS_TARGET") && prompt.contains("seg0.ts?sig=REDACTED"), prompt);
    }
  }

  // ------------------------------------------------------------------ --watch wiring

  @Nested
  class Watch {

    @Test
    void vodInputHasNothingToWatch() {
      Run r = check("--segments", "0", "--watch", "1ms", fixture("media/valid-media.m3u8"));
      assertEquals(0, r.code());
      assertTrue(r.out().contains("--watch: no live media playlist"), r.out());
    }

    @Test
    void liveInputIsWatched() throws Exception {
      Path live = write("live.m3u8", "#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2", "#EXTINF:2.0,",
          "a.ts", "#EXTINF:2.0,", "b.ts", "#EXTINF:2.0,", "c.ts");
      Run r = check("--segments", "0", "--watch", "1ms", "-f", "json", live.toString());
      JsonNode watch = JSON.readTree(r.out()).path("watch");
      assertTrue(watch.path("reloads").asInt() >= 1, r.out());
      assertEquals(live.toUri().toString().replace("file:///", "file:/"),
          watch.path("uri").asText().replace("file:///", "file:/"));
    }
  }

  // ------------------------------------------------------------------ helpers

  @Nested
  class Helpers {

    @Test
    void toUriKeepsUrlsAndResolvesPaths(@TempDir Path base) {
      assertEquals(URI.create("https://example.com/a.m3u8"), Uris.ofInput("https://example.com/a.m3u8", base));
      assertEquals(URI.create("file:/tmp/a.m3u8"), Uris.ofInput("file:/tmp/a.m3u8", base));
      assertEquals(base.resolve("dir/a.m3u8").toUri(), Uris.ofInput("dir/a.m3u8", base));
      assertEquals(base.resolve("a.m3u8").toUri(), Uris.ofInput("./x/../a.m3u8", base), "normalized");
      assertEquals(base.resolve("/tmp/abs.m3u8").toUri(), Uris.ofInput("/tmp/abs.m3u8", base));
      URI spaced = Uris.ofInput("my dir/a b.m3u8", base);
      assertTrue(spaced.toString().endsWith("my%20dir/a%20b.m3u8"), spaced.toString());
      assertEquals(base.resolve("my dir/a b.m3u8"), Path.of(spaced));
    }

    @Test
    void toUriRejectsMalformedUrls(@TempDir Path base) {
      assertThrows(IllegalArgumentException.class, () -> Uris.ofInput("http://exa mple.com/x", base));
      assertThrows(IllegalArgumentException.class, () -> Uris.ofInput("file:%zz", base));
    }

    @ParameterizedTest
    @CsvSource({"90s, PT1M30S", "5m, PT5M", "120, PT2M", "1h, PT1H", "500ms, PT0.5S", "' 5 M ', PT5M", "999999, "
        + "PT277H46M39S"})
    void parseDuration(String text, String expected) {
      assertEquals(Duration.parse(expected), Main.parseDuration(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "abc", "0", "0ms", "5x", "1.5s", "1000000s", "-1"})
    void parseDurationRejects(String text) {
      assertNull(Main.parseDuration(text));
    }
  }
}
