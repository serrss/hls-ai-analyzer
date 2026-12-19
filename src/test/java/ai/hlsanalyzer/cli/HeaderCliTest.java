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
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code --header} and {@code HLS_HEADERS} through the command line: which requests carry the
 * credential, and that its value is in none of the outputs. Two local servers stand for the origin
 * and for a host that a playlist sends the analyzer to.
 */
class HeaderCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String SECRET = "fake" + "-login-" + "83af";
  private static final String HEADER = "Authorization: Bearer " + SECRET;
  private static final byte[] TS = Fixtures.bytes("media/seg0.ts");

  @TempDir
  Path work;

  private TestServer origin;
  private TestServer other;

  private record Run(int code, String out, String err) {}

  @BeforeEach
  void start() throws IOException {
    origin = TestServer.start();
    other = TestServer.start();
  }

  @AfterEach
  void stop() {
    origin.close();
    other.close();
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
    List<String> all = new ArrayList<>(List.of("--ffprobe", work.resolve("no-ffprobe").toString()));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private Run check(String... args) {
    List<String> all = new ArrayList<>(List.of("--no-ai"));
    all.addAll(List.of(args));
    return run(Map.of(), all.toArray(String[]::new));
  }

  private static void assertNoSecret(String where, String text) {
    assertFalse(text.contains(SECRET), where + " has the header's value:\n" + text);
  }

  private static void assertNoSecret(Run r) {
    assertNoSecret("stdout", r.out());
    assertNoSecret("stderr", r.err());
  }

  /** The origin saw the header on every request made to it by address, and on none made by another name. */
  private void assertOnlyTheOriginGotIt() {
    for (TestServer.Request r : origin.requests()) {
      boolean byAddress = ("127.0.0.1:" + origin.port()).equals(r.header("Host"));
      assertEquals(byAddress ? "Bearer " + SECRET : null, r.header("Authorization"), r.toString());
      assertTrue(byAddress || !r.toString().contains(SECRET), r.toString());
    }
    for (TestServer.Request r : other.requests()) {
      assertNoSecret("request to another host", r.toString());
    }
  }

  private static Set<String> paths(TestServer server) {
    Set<String> paths = new TreeSet<>();
    server.requests().forEach(r -> paths.add(r.path()));
    return paths;
  }

  private static String vod(String... body) {
    return lines("#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-TARGETDURATION:2", "#EXT-X-PLAYLIST-TYPE:VOD",
        String.join("\n", body), "#EXT-X-ENDLIST");
  }

  private static String live(String... segments) {
    StringBuilder s = new StringBuilder(lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2"));
    for (String segment : segments) {
      s.append("#EXTINF:2.0,\n").append(segment).append('\n');
    }
    return s.toString();
  }

  /**
   * A stream behind a login that points at the other host in every way a playlist can: variants,
   * renditions, I-frames, segments, init sections and keys, directly and through redirects.
   */
  private String streamThatLeaks() {
    String elsewhere = other.base();
    String byName = "http://localhost:" + origin.port();
    String aac = "BANDWIDTH=9000000,CODECS=\"mp4a.40.2\"";
    origin.playlist("/live/master.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:7",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en\",URI=\"" + elsewhere + "/audio.m3u8\"",
            "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,URI=\"" + elsewhere + "/iframes.m3u8\"",
            "#EXT-X-STREAM-INF:" + aac + ",AUDIO=\"a\"", "own.m3u8",
            "#EXT-X-STREAM-INF:" + aac, "mapped.m3u8",
            "#EXT-X-STREAM-INF:" + aac, "moved.m3u8",
            "#EXT-X-STREAM-INF:" + aac, elsewhere + "/absolute.m3u8",
            "#EXT-X-STREAM-INF:" + aac, "//127.0.0.1:" + other.port() + "/slashes.m3u8",
            "#EXT-X-STREAM-INF:" + aac, "http://127.0.0.1:" + origin.port() + "@127.0.0.1:" + other.port() + "/at.m3u8",
            "#EXT-X-STREAM-INF:" + aac, byName + "/live/by-name.m3u8"))
        .playlist("/live/own.m3u8", vod("#EXTINF:2.0,", "s.ts", "#EXTINF:2.0,", elsewhere + "/s.ts", "#EXTINF:2.0,",
            "moved.ts", "#EXTINF:2.0,", byName + "/live/s.ts", "#EXT-X-KEY:METHOD=AES-128,URI=\"" + elsewhere + "/k.bin\"",
            "#EXTINF:2.0,", "encrypted.ts", "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"", "#EXTINF:2.0,", "encrypted.ts"))
        .playlist("/live/mapped.m3u8", vod("#EXT-X-MAP:URI=\"" + elsewhere + "/init.mp4\"", "#EXTINF:2.0,", "s.m4s"))
        .playlist("/live/by-name.m3u8", vod("#EXTINF:2.0,", "s.ts"))
        .route("/live/moved.m3u8", TestServer.redirect(302, elsewhere + "/moved.m3u8"))
        .route("/live/moved.ts", TestServer.redirect(307, elsewhere + "/moved.ts"))
        .route("/live/k.bin", TestServer.redirect(302, elsewhere + "/moved-k.bin"))
        .route("/live/back.m3u8", TestServer.redirect(302, elsewhere + "/again.m3u8"))
        .route("/live/s.ts", TestServer.bytes("video/mp2t", TS, true))
        .route("/live/s.m4s", TestServer.bytes("video/mp4", new byte[64], true))
        .route("/live/encrypted.ts", TestServer.bytes("video/mp2t", new byte[64], true));
    other.route("/absolute.m3u8", TestServer.redirect(302, origin.uri("/live/back.m3u8").toString()))
        .route("/k.bin", TestServer.bytes("application/octet-stream", new byte[16], false))
        .route("/moved-k.bin", TestServer.bytes("application/octet-stream", new byte[16], false));
    for (String p : List.of("/audio.m3u8", "/iframes.m3u8", "/moved.m3u8", "/slashes.m3u8", "/at.m3u8", "/again.m3u8")) {
      other.playlist(p, vod("#EXTINF:2.0,", "relative.ts"));
    }
    return origin.uri("/live/master.m3u8").toString();
  }

  private static final Set<String> TRAPS = Set.of("/audio.m3u8", "/iframes.m3u8", "/moved.m3u8", "/absolute.m3u8",
      "/again.m3u8", "/slashes.m3u8", "/at.m3u8", "/s.ts", "/moved.ts", "/k.bin", "/moved-k.bin", "/init.mp4",
      "/relative.ts");

  // ------------------------------------------------------------------ where it goes

  @Nested
  class Destinations {

    @ParameterizedTest
    @ValueSource(strings = {"text", "json", "markdown", "html", "sarif"})
    void onlyTheOriginGetsTheHeaderAndNoReportHasItsValue(String format) throws Exception {
      String url = streamThatLeaks();
      Path json = work.resolve("r.json");
      Path sarif = work.resolve("r.sarif");
      Path html = work.resolve("r.html");
      Run r = check("-H", HEADER, "--segments", "9", "-f", format, "--json", json.toString(), "--sarif",
          sarif.toString(), "--html", html.toString(), url);

      assertOnlyTheOriginGotIt();
      assertTrue(paths(other).containsAll(TRAPS), "the test must reach every trap: " + paths(other));
      assertTrue(paths(origin).containsAll(Set.of("/live/back.m3u8", "/live/k.bin", "/live/by-name.m3u8")),
          paths(origin).toString());
      assertTrue(origin.requests("/live/s.ts").stream().anyMatch(q -> q.header("Authorization") == null),
          "also asked for by name");

      assertNoSecret(r);
      for (Path file : List.of(json, sarif, html)) {
        assertNoSecret(file.toString(), Files.readString(file));
      }
      assertTrue(r.err().contains("· Fetching " + url), "the run was not quiet: " + r.err());
    }

    @Test
    void anInputThatRedirectsAwayTakesNothingAlong() {
      origin.route("/in.m3u8", TestServer.redirect(302, other.base() + "/x/master.m3u8"));
      other.playlist("/x/master.m3u8", lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1", "v.m3u8"))
          .playlist("/x/v.m3u8", vod("#EXTINF:2.0,", "s.ts"));
      assertNoSecret(check("-H", HEADER, origin.uri("/in.m3u8").toString()));
      assertOnlyTheOriginGotIt();
      assertEquals(Set.of("/x/master.m3u8", "/x/s.ts", "/x/v.m3u8"), paths(other));
    }

    @Test
    void hostNamesAreComparedWithoutCaseAndUserInfo() {
      String name = "LocalHost:" + origin.port();
      origin.playlist("/m.m3u8", lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1",
              "http://localhost:" + origin.port() + "/v.m3u8", "#EXT-X-STREAM-INF:BANDWIDTH=1", "/w.m3u8",
              "#EXT-X-STREAM-INF:BANDWIDTH=1", origin.base() + "/by-address.m3u8"))
          .playlist("/v.m3u8", vod("#EXTINF:2.0,", "s.ts")).playlist("/w.m3u8", vod("#EXTINF:2.0,", "s.ts"))
          .playlist("/by-address.m3u8", vod("#EXTINF:2.0,", "/t.ts"));
      assertNoSecret(check("-H", HEADER, "http://me:pw@" + name + "/m.m3u8"));
      for (String path : List.of("/m.m3u8", "/v.m3u8", "/w.m3u8", "/s.ts")) {
        assertFalse(origin.requests(path).isEmpty(), path);
        origin.requests(path).forEach(q -> assertEquals("Bearer " + SECRET, q.header("Authorization"), q.toString()));
      }
      for (String path : List.of("/by-address.m3u8", "/t.ts")) {
        assertEquals(1, origin.requests(path).size(), path);
        assertNoSecret(path, origin.requests(path).toString());
      }
    }

    @Test
    void watchReloadsFollowTheSameRule() throws Exception {
      // The first load is answered by the origin, every later one sends the watcher away.
      origin.route("/live.m3u8", TestServer.sequence(
          TestServer.text(200, "application/vnd.apple.mpegurl", live("a.ts", "b.ts", "c.ts")),
          TestServer.redirect(302, other.base() + "/live.m3u8")));
      other.playlist("/live.m3u8", live("a.ts", "b.ts", "c.ts", "d.ts"));
      Run r = check("-H", HEADER, "--segments", "0", "--watch", "1ms", "-f", "json",
          origin.uri("/live.m3u8").toString());
      assertOnlyTheOriginGotIt();
      assertTrue(origin.requests("/live.m3u8").size() >= 2, "the reload had the header too");
      assertFalse(other.requests("/live.m3u8").isEmpty());
      assertNoSecret(r);
      assertTrue(JSON.readTree(r.out()).path("watch").path("reloads").asInt() >= 1, r.out());
    }

    @Test
    void watchingAVariantOnAnotherHostSendsNothing() throws Exception {
      origin.playlist("/m.m3u8", lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1", other.base() + "/live.m3u8"));
      other.playlist("/live.m3u8", live("a.ts", "b.ts", "c.ts"));
      Run r = check("-H", HEADER, "--segments", "0", "--watch", "1ms", "-f", "json", origin.uri("/m.m3u8").toString());
      assertOnlyTheOriginGotIt();
      assertEquals(other.base() + "/live.m3u8", JSON.readTree(r.out()).path("watch").path("uri").asText());
      assertTrue(other.requests("/live.m3u8").size() >= 2);
    }

    /** The provider gets neither the value in the prompt nor the header, even on the origin itself. */
    @Test
    void theReviewDoesNotGetIt() throws Exception {
      origin.playlist("/a.m3u8", vod("#EXTINF:5.0,", "s.ts")).route("/v1/chat/completions",
          TestServer.text(200, "application/json", JSON.writeValueAsString(Map.of("choices", List.of(Map.of("message",
              Map.of("content", "{\"status\":\"OK\",\"summary\":\"fine\",\"issues\":[]}")))))));
      Run r = run(Map.of("OPENAI_API_KEY", "test-key-not-real", "OPENAI_BASE_URL", origin.base(), "HLS_HEADERS",
          HEADER), "--segments", "0", origin.uri("/a.m3u8").toString());
      assertTrue(r.out().contains("fine"), r.out());
      TestServer.Request review = origin.requests("/v1/chat/completions").get(0);
      assertEquals("Bearer test-key-not-real", review.header("Authorization"));
      assertNoSecret("the review request", review.toString());
      assertNoSecret(r);
    }
  }

  // ------------------------------------------------------------------ what the user sees

  @Nested
  class Output {

    private static final String PLAYLIST = "/a.m3u8";

    private String url() {
      origin.playlist(PLAYLIST, vod("#EXTINF:2.0,", "s.ts"));
      return origin.uri(PLAYLIST).toString();
    }

    private List<String> notes(Run r) throws IOException {
      List<String> notes = new ArrayList<>();
      JSON.readTree(r.out()).path("notes").forEach(n -> notes.add(n.asText()));
      return notes;
    }

    @Test
    void theNoteNamesTheHeadersAndTheHost() throws Exception {
      String note = "Sent with every request to 127.0.0.1 and no other host: Authorization, X-Part (--header).";
      Run r = check("-q", "--segments", "0", "-f", "json", "-H", HEADER, "--header", "X-Part: " + SECRET,
          "--header=X-Part: 2", url());
      assertEquals(List.of(note), notes(r));
      assertEquals(0, r.code());
      for (String format : List.of("text", "markdown", "html", "sarif")) {
        Run other = check("-q", "--redact", "--segments", "0", "-f", format, "-H", HEADER, url());
        assertNoSecret(other);
        if (!format.equals("sarif")) {
          assertTrue(other.out().replaceAll("\\s+", " ").contains("127.0.0.1 and no other host: Authorization"),
              format + ":\n" + other.out());
        }
      }
    }

    @Test
    void noHeadersNoNote() throws Exception {
      assertEquals(List.of(), notes(check("-q", "--segments", "0", "-f", "json", url())));
      assertEquals(List.of(), notes(check("-q", "--segments", "0", "-f", "json", "-H", "", url())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n", "\r"})
    void environmentLinesAndOptionsAddUp(String lineBreak) throws Exception {
      String lines = String.join(lineBreak, "", "Authorization: Bearer " + SECRET, "  ", "X-Part: env", "");
      Run r = run(Map.of("HLS_HEADERS", lines), "--no-ai", "--segments", "0", "-f", "json", "-H", "X-Part: option",
          url());
      assertEquals(List.of("env", "option"), origin.requests(PLAYLIST).get(0).headers().get("X-part"));
      assertOnlyTheOriginGotIt();
      assertNoSecret(r);
      assertTrue(notes(r).get(0).contains(": Authorization, X-Part (--header)."), r.out());
    }

    @Test
    void blankHeadersAreNoReasonToRefuseALocalFile() {
      String file = Fixtures.path("media/valid-media.m3u8").toString();
      for (String blank : List.of("", "\n", " \r\n\t\r\n")) {
        Run r = run(Map.of("HLS_HEADERS", blank), "--no-ai", "-q", file);
        assertEquals(0, r.code(), r.err());
        assertFalse(r.out().contains("--header"), r.out());
      }
    }

    @Test
    void helpExplainsBothWays() {
      String help = run(Map.of(), "--help").out();
      for (String s : List.of("-H, --header", "HLS_HEADERS", "--baseline")) {
        assertTrue(help.contains(s), s + " missing from help");
      }
    }
  }

  // ------------------------------------------------------------------ errors

  @Nested
  class Errors {

    private void assertRefused(Run r, String message) {
      assertEquals(2, r.code(), r.err());
      assertEquals(1, r.err().lines().count(), r.err());
      assertTrue(r.err().startsWith("hls-analyzer: --header: ") && r.err().contains(message), r.err());
      assertNoSecret(r);
      assertTrue(origin.requests().isEmpty(), "refused before any request");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Host: V", "connection: V", "Content-Length: V", "Upgrade: V", "Expect: V"})
    void reservedHeaders(String header) {
      String line = header.replace("V", SECRET);
      String name = header.substring(0, header.indexOf(':'));
      String url = origin.uri("/a.m3u8").toString();
      assertRefused(check("-H", line, url), name);
      assertRefused(run(Map.of("HLS_HEADERS", HEADER + "\n" + line), "--no-ai", url), name);
    }

    @Test
    void rangeIsRefused() {
      assertRefused(check("-H", "Range: bytes=0-" + SECRET, origin.uri("/a.m3u8").toString()), "Range");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer V", "V", ": V", "X Y: V", "Authorization Bearer V: x"})
    void malformedLines(String header) {
      String line = header.replace("V", SECRET);
      String url = origin.uri("/a.m3u8").toString();
      assertRefused(check("-H", line, url), "write headers as 'Name: value'");
      assertRefused(run(Map.of("HLS_HEADERS", "X-Fine: 1\n" + line), "--no-ai", url), "write headers as");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\r\nX-Evil: 1", "\nX-Evil: 1", "\rX-Evil: 1", "\0", "\u001b[2J", "\u4f60"})
    void injectionAttempts(String rest) {
      Run r = check("-H", HEADER + rest, origin.uri("/a.m3u8").toString());
      assertRefused(r, "the header Authorization can't be set");
      assertFalse(r.err().contains("Evil"), r.err());
    }

    @Test
    void localFilesHaveNoHostToSendHeadersTo() {
      String file = Fixtures.path("media/valid-media.m3u8").toString();
      assertRefused(check("-H", HEADER, file), "http or https");
      assertRefused(check("-H", HEADER, Path.of(file).toUri().toString()), "http or https");
      assertRefused(run(Map.of("HLS_HEADERS", HEADER), "--no-ai", file), "http or https");
    }

    @Test
    void failedRunsDoNotShowTheValue() throws Exception {
      origin.playlist("/a.m3u8", vod("#EXTINF:2.0,", "s.ts"))
          .route("/401.m3u8", TestServer.text(401, "text/plain", "no"))
          .route("/loop.m3u8", TestServer.redirect(302, "/loop.m3u8"))
          .route("/bad.m3u8", TestServer.redirect(302, "http://exa mple.com/"))
          .route("/reset.m3u8", ex -> ex.close());
      for (String path : List.of("/401.m3u8", "/404.m3u8", "/loop.m3u8", "/bad.m3u8", "/reset.m3u8")) {
        Run r = check("-H", HEADER, origin.uri(path).toString());
        assertEquals(3, r.code(), path);
        assertNoSecret(r);
      }
      String url = origin.uri("/a.m3u8").toString();
      Run unwritable = check("-H", HEADER, "-o", work.toString(), url);
      assertEquals(4, unwritable.code());
      assertNoSecret(unwritable);
      for (String[] wrong : new String[][] {{"--format", "xml"}, {"--frobnicate"}, {"--watch", "soon"},
          {"--ignore", "NO_SUCH"}, {"--baseline", work.resolve("missing").toString()}, {"--segments", "-1"}}) {
        List<String> args = new ArrayList<>(List.of("-H", HEADER));
        args.addAll(List.of(wrong));
        args.add(url);
        Run r = check(args.toArray(String[]::new));
        assertEquals(2, r.code(), wrong[0]);
        assertNoSecret(r);
      }
    }

    /** Without quotes the shell makes three arguments of the header; the last one is the credential. */
    @Test
    void unknownOptionsAreNamedButNotTheirValues() {
      Run r = check("--no-such=" + SECRET, origin.uri("/a.m3u8").toString());
      assertEquals(2, r.code(), r.err());
      assertTrue(r.err().contains("unknown option --no-such "), r.err());
      assertNoSecret(r);
      Run dash = check("-H", "X-Token:", "a", "-" + SECRET, origin.uri("/a.m3u8").toString());
      assertEquals(2, dash.code(), dash.err());
      assertNoSecret(dash);
    }

    @Test
    void aHeaderWithoutQuotesIsAUsageErrorThatDoesNotShowTheValue() {
      Run r = check("-H", "Authorization:", "Bearer", SECRET, origin.uri("/a.m3u8").toString());
      assertEquals(2, r.code(), r.err());
      assertNoSecret(r);
      assertTrue(origin.requests().isEmpty());
    }
  }

  // ------------------------------------------------------------------ security checks

  @Nested
  class SecurityChecks {

    private static final String EXPIRED = "?token=x&exp=1700000000";

    private List<String> notEnforced(String url, String... args) throws Exception {
      List<String> all = new ArrayList<>(List.of("-q", "--segments", "0", "-f", "json"));
      all.addAll(List.of(args));
      all.add(url);
      List<String> sources = new ArrayList<>();
      for (JsonNode f : JSON.readTree(check(all.toArray(String[]::new)).out()).path("findings")) {
        if (f.path("code").asText().equals("SEC_TOKEN_NOT_ENFORCED")) {
          sources.add(f.path("source").asText());
        }
      }
      return sources;
    }

    @Test
    void anExpiredTokenThatStillWorksIsReportedOnlyWithoutOwnHeaders() throws Exception {
      origin.playlist("/a.m3u8", vod("#EXTINF:2.0,", "s.ts"));
      String url = origin.uri("/a.m3u8") + EXPIRED;
      assertEquals(List.of(url), notEnforced(url));
      assertEquals(List.of(), notEnforced(url, "-H", HEADER));
    }

    @Test
    void onAnotherHostItIsStillReported() throws Exception {
      String variant = other.base() + "/v.m3u8" + EXPIRED;
      origin.playlist("/m.m3u8", lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1", variant));
      other.playlist("/v.m3u8", vod("#EXTINF:2.0,", "s.ts"));
      assertEquals(List.of(variant), notEnforced(origin.uri("/m.m3u8").toString(), "-H", HEADER));
    }
  }
}
