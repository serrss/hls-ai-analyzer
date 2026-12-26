package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fixtures.withCode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.CrossOrigin;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.HttpFetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Whether a page on another site may load a stream. A finding here means that nobody sees anything, so none may be wrong. */
class CorsCheckerTest {

  private static final String PAGE = "https://www.example.com";
  private static final List<String> CODES = List.of("CORS_BLOCKED", "MIXED_CONTENT_BLOCKED", "CORS_VARY_MISSING");

  private static AnalysisReport check(Fetcher f, URI input, String origin) throws Exception {
    Analyzer an = new Analyzer(f, new SegmentChecker(f, null, SegmentChecker.Sample.FIRST), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1), null);
    AnalysisReport r = an.analyze(input);
    return new CorsChecker(f, 4, null).check(r, an.documents(), origin);
  }

  private static List<Finding> findings(AnalysisReport r) {
    return r.findings().stream().filter(f -> CODES.contains(f.code())).toList();
  }

  private static List<String> messages(AnalysisReport r) {
    return findings(r).stream().map(Finding::message).toList();
  }

  private static String note(AnalysisReport r) {
    List<String> notes = r.notes().stream().filter(n -> n.startsWith("--origin")).toList();
    assertEquals(1, notes.size(), notes.toString());
    return notes.get(0);
  }

  // ---------------------------------------------------------------- what servers answer

  /** The playlists are on one server and the segments on another. Both are on this computer, which counts as encrypted for a browser. */
  @Nested
  class Servers {

    private static final String EVERYBODY = "Access-Control-Allow-Origin: *";

    private TestServer origin;
    private TestServer cdn;

    @BeforeEach
    void start() throws IOException {
      origin = TestServer.start();
      cdn = TestServer.start();
      file(origin, "/a.m3u8", vod(cdn.base() + "/1.ts"), EVERYBODY);
      file(cdn, "/1.ts", "x", EVERYBODY);
    }

    @AfterEach
    void stop() {
      origin.close();
      cdn.close();
    }

    private static String vod(String... segments) {
      return "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n" + String.join("\n#EXTINF:6,\n", segments) + "\n#EXT-X-ENDLIST\n";
    }

    private static void headers(com.sun.net.httpserver.HttpExchange ex, String... headers) {
      for (String h : headers) {
        ex.getResponseHeaders().add(h.substring(0, h.indexOf(':')), h.substring(h.indexOf(':') + 2));
      }
    }

    private static void file(TestServer server, String path, String body, String... headers) {
      server.route(path, ex -> {
        headers(ex, headers);
        TestServer.send(ex, 200, "application/octet-stream", body.getBytes(StandardCharsets.UTF_8));
      });
    }

    private AnalysisReport check(String page) throws Exception {
      return CorsCheckerTest.check(new HttpFetcher(Duration.ofSeconds(5), "test", false), origin.uri("/a.m3u8"), page);
    }

    @Test
    void everythingIsAllowed() throws Exception {
      AnalysisReport r = check(PAGE);
      assertEquals(List.of(), messages(r));
      assertEquals("--origin: requested 2 file(s) from " + origin.base() + ", " + cdn.base() + " the way a browser does for a page on " + PAGE + ".", note(r));
    }

    @Test
    void nothingIsAllowed() throws Exception {
      file(cdn, "/1.ts", "x");
      AnalysisReport r = check(PAGE);
      Finding f = single(findings(r), "CORS_BLOCKED");
      assertEquals("Browsers don't let a page on " + PAGE + " load the segments from " + cdn.base() + ": the answer has no Access-Control-Allow-Origin.",
          f.message());
      assertEquals(Severity.ERROR, f.severity());
      assertEquals("Fetch standard, CORS check", f.reference());
      assertEquals(origin.uri("/a.m3u8").toString(), f.source());
      assertEquals(4, f.line());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Access-Control-Allow-Origin: https://www.example.net                           | the answer allows https://www.example.net instead.",
        "Access-Control-Allow-Origin: https://www.example.com/                          | the answer allows https://www.example.com/ instead.",
        "Access-Control-Allow-Origin: https://www.example.com, https://www.example.net  | Access-Control-Allow-Origin of the answer has several values "
            + "(https://www.example.com, https://www.example.net), and browsers accept one.",
        "Access-Control-Allow-Origin: null                                              | the answer allows null instead.",
        "Access-Control-Allow-Methods: GET                                              | the answer has no Access-Control-Allow-Origin."})
    void whyABrowserDoesNotAcceptIt(String header, String why) throws Exception {
      file(cdn, "/1.ts", "x", header.strip());
      assertEquals(List.of("Browsers don't let a page on " + PAGE + " load the segments from " + cdn.base() + ": " + why.strip()), messages(check(PAGE)));
    }

    /** A server and the CDN before it often both add the header. */
    @Test
    void theHeaderIsThereTwice() throws Exception {
      file(cdn, "/1.ts", "x", EVERYBODY, EVERYBODY);
      assertEquals(List.of("Browsers don't let a page on " + PAGE + " load the segments from " + cdn.base()
          + ": the answer has Access-Control-Allow-Origin 2 times, and browsers accept it once."), messages(check(PAGE)));
    }

    /** The answer goes into the report, and a server can write anything there. */
    @Test
    void aVeryLongHeader() throws Exception {
      file(cdn, "/1.ts", "x", "Access-Control-Allow-Origin: https://" + "a".repeat(5000));
      String message = messages(check(PAGE)).get(0);
      assertTrue(message.length() < 400 && message.contains("aaa… instead."), message);
    }

    @Test
    void theServerRefusesPages() throws Exception {
      cdn.route("/1.ts", ex -> TestServer.send(ex, ex.getRequestHeaders().getFirst("Origin") == null ? 200 : 403, "text/plain", new byte[] {1}));
      assertEquals(List.of("Browsers don't let a page on " + PAGE + " load the segments from " + cdn.base()
          + ": the server answers HTTP 403 when a page asks, and HTTP 200 otherwise."), messages(check(PAGE)));
    }

    /** Then the page isn't the problem, and other checks say that the file is missing. */
    @ParameterizedTest
    @ValueSource(ints = {404, 403, 500})
    void nobodyGetsTheFile(int status) throws Exception {
      cdn.route("/1.ts", TestServer.text(status, "text/plain", "no"));
      AnalysisReport r = check(PAGE);
      assertEquals(List.of(), messages(r));
      assertTrue(note(r).endsWith(" 1 of them can't be loaded at all, so nothing is known about their servers."), note(r));
    }

    @Test
    void aRedirectWithoutPermission() throws Exception {
      file(cdn, "/2.ts", "x", EVERYBODY);
      cdn.route("/1.ts", TestServer.redirect(302, "/2.ts"));
      assertEquals(List.of("Browsers don't let a page on " + PAGE + " load the segments from " + cdn.base() + ": the redirect has no Access-Control-Allow-Origin."),
          messages(check(PAGE)));
    }

    /** The page is allowed by name, but after two sites the browser doesn't say the name any more. */
    @Test
    void aRedirectToAThirdSite() throws Exception {
      try (TestServer third = TestServer.start()) {
        cdn.route("/1.ts", ex -> {
          headers(ex, EVERYBODY);
          TestServer.redirect(302, third.base() + "/1.ts").handle(ex);
        });
        file(third, "/1.ts", "x", "Access-Control-Allow-Origin: " + PAGE);
        assertEquals(List.of("Browsers don't let a page on " + PAGE + " load the segments from " + third.base()
            + ": a redirect from another server leads there, so the browser no longer says which page asks, and the answer allows " + PAGE
            + ", but would have to allow *."), messages(check(PAGE)));
        file(third, "/1.ts", "x");
        assertEquals(List.of("Browsers don't let a page on " + PAGE + " load the segments from " + third.base()
            + ": a redirect from another server leads there, so the browser no longer says which page asks, and the answer has no "
            + "Access-Control-Allow-Origin."), messages(check(PAGE)));
        file(third, "/1.ts", "x", EVERYBODY);
        assertEquals(List.of(), messages(check(PAGE)));
      }
    }

    /** No permission is needed there, and a cache can't mix anything up. */
    @Test
    void thePageIsOnTheSiteOfTheStream() throws Exception {
      file(origin, "/a.m3u8", vod("1.ts"));
      file(origin, "/1.ts", "x");
      assertEquals(List.of(), messages(check(origin.base())));
      assertTrue(origin.requests().stream().allMatch(r -> r.header("Origin") == null), "a browser doesn't say it there");
    }

    /** For a browser, localhost and 127.0.0.1 are two sites. */
    @Test
    void theSameComputerWithAnotherName() throws Exception {
      file(origin, "/a.m3u8", vod("http://localhost:" + origin.port() + "/1.ts"));
      file(origin, "/1.ts", "x");
      assertEquals(List.of("Browsers don't let a page on " + origin.base() + " load the segments from http://localhost:" + origin.port()
          + ": the answer has no Access-Control-Allow-Origin."), messages(check(origin.base())));
    }

    // -------------------------------------------------------------- caches

    /** Answers the page that asks. */
    private void echo(String... more) {
      cdn.route("/1.ts", ex -> {
        String page = ex.getRequestHeaders().getFirst("Origin");
        headers(ex, more);
        headers(ex, page == null ? new String[0] : new String[] {"Access-Control-Allow-Origin: " + page});
        TestServer.send(ex, 200, "video/mp2t", new byte[] {1});
      });
    }

    @Test
    void aCacheMayMixUpTheAnswers() throws Exception {
      echo();
      Finding f = single(findings(check(PAGE)), "CORS_VARY_MISSING");
      assertEquals("The answer for the segments from " + cdn.base() + " depends on the page that asks, but it has no Vary: Origin. A cache may give a page "
          + "the answer for another one, and then browsers block the stream for as long as that answer is kept.", f.message());
      assertEquals(Severity.INFO, f.severity());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Vary: Origin", "Vary: Accept-Encoding, origin", "Vary: *"})
    void theAnswerSaysWhatItDependsOn(String vary) throws Exception {
      echo(vary);
      assertEquals(List.of(), messages(check(PAGE)));
    }

    /** A server with one page in its configuration always answers the same. */
    @ParameterizedTest
    @ValueSource(strings = {EVERYBODY, "Access-Control-Allow-Origin: " + PAGE})
    void theAnswerIsAlwaysTheSame(String header) throws Exception {
      file(cdn, "/1.ts", "x", header);
      assertEquals(List.of(), messages(check(PAGE)));
    }
  }

  // ---------------------------------------------------------------- what is asked for

  /** Playlists in memory, and servers that all give the same answer. */
  private static final class Web implements Fetcher {

    private final MapFetcher files = new MapFetcher();
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private BiFunction<URI, String, CrossOrigin> answer = (uri, origin) -> new CrossOrigin(uri, 200, origin, List.of(), false, false);

    @Override
    public Response get(URI uri, String range, long max) throws FetchException {
      return files.get(uri, range, max);
    }

    @Override
    public CrossOrigin crossOrigin(URI uri, String range, String origin) {
      asked.add(uri + (range == null ? "" : " " + range));
      return answer.apply(uri, origin);
    }
  }

  @Nested
  class Selection {

    private static final String TOP = "https://m.example.com/a.m3u8";

    private final Web web = new Web();

    private AnalysisReport check(String... lines) throws Exception {
      web.files.ok(TOP, "#EXTM3U\n" + String.join("\n", lines) + "\n");
      return CorsCheckerTest.check(web, URI.create(TOP), PAGE);
    }

    private void media(String uri, String... lines) {
      web.files.ok(uri, "#EXTM3U\n#EXT-X-TARGETDURATION:6\n" + String.join("\n", lines) + "\n");
    }

    /** Which files are blocked, such as "keys from https://k.example.com, line 3". */
    private static List<String> blocked(AnalysisReport r) {
      return withCode(r.findings(), "CORS_BLOCKED").stream().map(f -> f.message().replaceAll("(?s)^.* load the (.*): the answer .*$", "$1") + (f.line() == null
          ? "" : ", line " + f.line())).sorted().toList();
    }

    @Test
    void everyKindOfFile() throws Exception {
      media("https://v.example.com/v.m3u8", "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T10:00:00Z", "#EXT-X-DATERANGE:ID=\"1\",CLASS=\"com.apple.hls.interstitial\","
          + "START-DATE=\"2026-01-01T10:00:00Z\",X-ASSET-URI=\"https://ads.example.com/ad.m3u8\"", "#EXT-X-DATERANGE:ID=\"2\",CLASS=\"com.apple.hls.interstitial\","
          + "START-DATE=\"2026-01-01T10:00:00Z\",X-ASSET-LIST=\"https://list.example.com/list.json\"",
          "#EXT-X-KEY:METHOD=AES-128,URI=\"https://k.example.com/1.key\"", "#EXT-X-MAP:URI=\"https://init.example.com/i.mp4\"", "#EXTINF:6,",
          "https://seg.example.com/1.m4s", "#EXT-X-ENDLIST");
      media("https://a.example.com/a.m3u8", "#EXTINF:6,", "https://sound.example.com/1.aac", "#EXT-X-ENDLIST");
      media("https://s.example.com/s.m3u8", "#EXTINF:6,", "https://text.example.com/1.vtt", "#EXT-X-ENDLIST");
      AnalysisReport r = check("#EXT-X-CONTENT-STEERING:SERVER-URI=\"https://steer.example.com/s.json\"",
          "#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"https://session.example.com/1.key\"",
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",URI=\"https://a.example.com/a.m3u8\"",
          "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"English\",URI=\"https://s.example.com/s.m3u8\"",
          "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=100000,URI=\"https://i.example.com/i.m3u8\"", "#EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO=\"a\",SUBTITLES=\"s\"",
          "https://v.example.com/v.m3u8");
      assertEquals(List.of("ads from https://ads.example.com, line 4", "initialization sections from https://init.example.com, line 7",
          "keys from https://k.example.com, line 6", "keys from https://session.example.com, line 3", "lists of ads from https://list.example.com, line 5",
          "playlists from https://a.example.com, line 4", "playlists from https://i.example.com, line 6", "playlists from https://m.example.com",
          "playlists from https://s.example.com, line 5", "playlists from https://v.example.com, line 8", "segments from https://seg.example.com, line 9",
          "segments from https://sound.example.com, line 4", "steering manifest from https://steer.example.com, line 2",
          "subtitle segments from https://text.example.com, line 4"), blocked(r));
      assertEquals("https://v.example.com/v.m3u8", withCode(r.findings(), "CORS_BLOCKED").stream().filter(f -> f.message().contains("the keys from https://k."))
          .findFirst().orElseThrow().source());
      assertTrue(note(r).startsWith("--origin: requested 14 file(s) from https://m.example.com, "), note(r));
      assertTrue(note(r).contains(" and 9 more the way a browser does"), note(r));
    }

    /** One server, one reason, one finding: the header is missing in one place. */
    @Test
    void filesOfTheSameServer() throws Exception {
      media("https://m.example.com/v/v.m3u8", "#EXT-X-KEY:METHOD=AES-128,URI=\"1.key\"", "#EXTINF:6,", "1.ts", "#EXTINF:6,", "2.ts", "#EXT-X-ENDLIST");
      AnalysisReport r = check("#EXT-X-STREAM-INF:BANDWIDTH=1000000", "v/v.m3u8");
      assertEquals(List.of("playlists, keys and segments from https://m.example.com"), blocked(r));
      assertEquals(TOP, findings(r).get(0).source());
      assertEquals(List.of(TOP, "https://m.example.com/v/1.key", "https://m.example.com/v/1.ts bytes=0-0"), web.asked.stream().distinct().sorted().toList());
    }

    /** For the same server, a file may be allowed and another one not. */
    @Test
    void reasonsAreApart() throws Exception {
      media("https://m.example.com/v/v.m3u8", "#EXT-X-KEY:METHOD=AES-128,URI=\"1.key\"", "#EXTINF:6,", "1.ts", "#EXT-X-ENDLIST");
      web.answer = (uri, origin) -> new CrossOrigin(uri, 200, origin, uri.getPath().endsWith(".key") ? List.of("https://a.example.com") : uri.getPath()
          .endsWith(".ts") ? List.of() : List.of("*"), false, false);
      assertEquals(List.of("Browsers don't let a page on " + PAGE + " load the keys from https://m.example.com: the answer allows https://a.example.com instead.",
          "Browsers don't let a page on " + PAGE + " load the segments from https://m.example.com: the answer has no Access-Control-Allow-Origin."),
          messages(check("#EXT-X-STREAM-INF:BANDWIDTH=1000000", "v/v.m3u8")).stream().sorted().toList());
    }

    /** A DRM system asks for its keys in another way, and "skd:" isn't an address on the web. */
    @Test
    void keysOfDrmSystems() throws Exception {
      check("#EXT-X-TARGETDURATION:6", "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://key\",KEYFORMAT=\"com.apple.streamingkeydelivery\"",
          "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"https://license.example.com/1\",KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"", "#EXTINF:6,", "1.ts",
          "#EXT-X-KEY:METHOD=NONE", "#EXTINF:6,", "2.ts", "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"https://k.example.com/1.key\",KEYFORMAT=\"identity\"", "#EXTINF:6,",
          "https://b.example.com/3.ts", "#EXT-X-ENDLIST");
      assertEquals(List.of("https://b.example.com/3.ts bytes=0-0", "https://k.example.com/1.key", "https://m.example.com/1.ts bytes=0-0", TOP), web.asked.stream()
          .distinct().sorted().toList());
    }

    /** The first segments of a live stream may be gone soon. */
    @Test
    void theNewestSegmentOfALiveStream() throws Exception {
      String[] window = {"#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "1.ts", "#EXTINF:6,", "2.ts", "#EXTINF:6,", "https://ads.example.com/1.ts", "#EXTINF:6,",
          "https://ads.example.com/2.ts", "#EXT-X-GAP", "#EXTINF:6,", "https://ads.example.com/3.ts"};
      check(window);
      assertEquals(List.of("https://ads.example.com/2.ts bytes=0-0", "https://m.example.com/2.ts bytes=0-0", TOP), web.asked.stream().distinct().sorted().toList());
      web.asked.clear();
      check((String.join("\n", window) + "\n#EXT-X-ENDLIST").split("\n"));
      assertEquals(List.of("https://ads.example.com/1.ts bytes=0-0", "https://m.example.com/1.ts bytes=0-0", TOP), web.asked.stream().distinct().sorted().toList());
    }

    /** Each segment on another server: nobody waits for thousands of answers. */
    @Test
    void manyServers() throws Exception {
      StringBuilder b = new StringBuilder("#EXT-X-TARGETDURATION:6");
      for (int i = 0; i < 5000; i++) {
        b.append("\n#EXTINF:6,\nhttps://s").append(i).append(".example.com/1.ts");
      }
      web.answer = (uri, origin) -> new CrossOrigin(uri, 200, origin, List.of("*"), false, false);
      AnalysisReport r = check(b + "\n#EXT-X-ENDLIST");
      assertEquals(100, web.asked.size());
      assertEquals("--origin: requested 100 file(s) from https://m.example.com, https://s0.example.com, https://s1.example.com, https://s2.example.com, "
          + "https://s3.example.com and 95 more the way a browser does for a page on " + PAGE + ".", note(r));
    }

    /** A playlist that can't be loaded says nothing about the files in it. */
    @Test
    void aPlaylistThatIsMissing() throws Exception {
      web.answer = (uri, origin) -> new CrossOrigin(uri, uri.getHost().equals("v.example.com") ? 404 : 200, origin, List.of("*"), false, false);
      AnalysisReport r = check("#EXT-X-STREAM-INF:BANDWIDTH=1000000", "https://v.example.com/v.m3u8");
      assertEquals(List.of(), messages(r));
      assertTrue(note(r).contains(" 1 of them can't be loaded at all"), note(r));
    }

    @Test
    void addressesThatAreNone() throws Exception {
      check("#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "http://[", "#EXTINF:6,", "data:video/mp2t,abc", "#EXTINF:6,", "https:///1.ts", "#EXT-X-ENDLIST");
      assertEquals(List.of(TOP), web.asked.stream().distinct().toList());
    }

    @Test
    void plainHttpOnAnEncryptedPage() throws Exception {
      media("http://cdn.example.net/v.m3u8", "#EXTINF:6,", "1.ts", "#EXT-X-ENDLIST");
      web.answer = (uri, origin) -> uri.getScheme().equals("http") ? new CrossOrigin(uri, 0, origin, List.of(), false, true) : new CrossOrigin(uri, 200, origin,
          List.of("*"), false, false);
      AnalysisReport r = check("#EXT-X-STREAM-INF:BANDWIDTH=1000000", "http://cdn.example.net/v.m3u8");
      Finding f = single(findings(r), "MIXED_CONTENT_BLOCKED");
      assertEquals("A page on " + PAGE + " can't load the playlists and segments from http://cdn.example.net: it is encrypted, and browsers don't let it "
          + "use plain http.", f.message());
      assertEquals(Severity.ERROR, f.severity());
      assertEquals("W3C Mixed Content", f.reference());
      assertEquals(TOP, f.source());
      assertEquals(3, f.line());
      assertEquals(1, findings(r).size());
    }
  }

  // ---------------------------------------------------------------- files on this computer

  @Nested
  class LocalFiles {

    @TempDir
    Path dir;

    private AnalysisReport check(String segment) throws Exception {
      Path file = Files.writeString(dir.resolve("a.m3u8"), "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n" + segment + "\n#EXT-X-ENDLIST\n");
      return CorsCheckerTest.check(new HttpFetcher(Duration.ofSeconds(5), "test", true), file.toUri(), PAGE);
    }

    @Test
    void thereIsNoServer() throws Exception {
      AnalysisReport r = check("1.ts");
      assertEquals(List.of(), messages(r));
      assertEquals("--origin: nothing here is loaded from a web server, so there is no server to ask.", note(r));
    }

    /** A playlist can be checked before it is on the web. */
    @Test
    void theSegmentsAreOnTheWeb() throws Exception {
      try (TestServer cdn = TestServer.start()) {
        cdn.route("/1.ts", TestServer.text(200, "video/mp2t", "x"));
        AnalysisReport r = check(cdn.base() + "/1.ts");
        assertEquals(1, messages(r).size());
        assertTrue(note(r).startsWith("--origin: requested 1 file(s) from " + cdn.base()), note(r));
        assertNull(r.loudness());
        assertFalse(cdn.requests().isEmpty());
      }
    }
  }
}
