package ai.hlsanalyzer.fetch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Detour;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a browser asks a server for a page on another site, and which answers it accepts (Fetch standard). */
class CrossOriginTest {

  private static final String PAGE = "https://www.example.com";

  // ---------------------------------------------------------------- origins

  @Nested
  class Origins {

    @ParameterizedTest
    @CsvSource({"https://www.example.com/a/b?c=d#e,https://www.example.com", "HTTPS://WWW.Example.COM/,https://www.example.com",
        "https://www.example.com:443/,https://www.example.com", "http://www.example.com:80,http://www.example.com",
        "http://www.example.com:443,http://www.example.com:443", "https://www.example.com:80,https://www.example.com:80",
        "http://localhost:3000/player,http://localhost:3000", "http://[::1]:8080/a,http://[::1]:8080",
        "https://user:secret@www.example.com/,https://www.example.com"})
    void theOriginIsSchemeHostAndPort(String address, String origin) {
      assertEquals(origin, CrossOrigin.originOf(URI.create(address)));
      assertEquals(origin, CrossOrigin.ofPage(address));
      assertEquals(origin, CrossOrigin.ofPage("  " + address + " "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "*", "null", "www.example.com", "//www.example.com", "localhost:3000", "ftp://www.example.com", "file:///tmp/page.html",
        "https://", "https:///page", "https:www.example.com", "https://www example.com", "https://[", "javascript:alert(1)"})
    void whatIsNotAPage(String address) {
      assertThrows(IllegalArgumentException.class, () -> CrossOrigin.ofPage(address));
    }

    /** Pages may use plain http on the same computer, because nobody can listen there. */
    @ParameterizedTest
    @CsvSource({"https://www.example.com,http://cdn.example.com/a.m3u8,true", "https://www.example.com,HTTP://cdn.example.com/a.m3u8,true",
        "https://www.example.com,http://10.0.0.1/a,true", "https://www.example.com,http://localhost.example.com/a,true",
        "https://www.example.com,http://127.0.0.1.example.com/a,true", "https://www.example.com,http://notlocalhost/a,true",
        "https://www.example.com,https://cdn.example.com/a.m3u8,false", "http://www.example.com,http://cdn.example.com/a.m3u8,false",
        "http://www.example.com,https://cdn.example.com/a,false", "https://www.example.com,http://localhost:8080/a,false",
        "https://www.example.com,http://LOCALHOST/a,false", "https://www.example.com,http://video.localhost/a,false",
        "https://www.example.com,http://127.0.0.1:8080/a,false", "https://www.example.com,http://127.8.9.10/a,false",
        "https://www.example.com,http://[::1]:8080/a,false"})
    void mixedContent(String page, String address, boolean mixed) {
      assertEquals(mixed, CrossOrigin.isMixed(page, URI.create(address)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"Origin|true", "origin|true", "Accept-Encoding, Origin|true", "Accept-Encoding,ORIGIN , Accept|true", "*|true",
        "Accept-Encoding|false", "X-Origin|false", "Origin-Trial, Accept|false", "''|false"})
    void whatTheAnswerDependsOn(String vary, boolean origin) {
      assertEquals(origin, CrossOrigin.varies(List.of(vary)));
      assertEquals(origin, CrossOrigin.varies(List.of("Accept-Encoding", vary)));
      assertFalse(CrossOrigin.varies(List.of()));
    }
  }

  // ---------------------------------------------------------------- answers

  @Nested
  class Answers {

    private static CrossOrigin answer(String sent, String... allowed) {
      return new CrossOrigin(URI.create("https://cdn.example.net/a.m3u8"), 200, sent, List.of(allowed), false, false);
    }

    /** A browser compares the texts, and not the addresses. */
    @ParameterizedTest
    @CsvSource({"*,true", "https://www.example.com,true", "https://www.example.com/,false", "https://WWW.example.com,false", "http://www.example.com,false",
        "https://www.example.com:443,false", "https://example.com,false", "https://*.example.com,false", "www.example.com,false", "null,false", "'',false",
        "true,false",
        "'https://a.example.com, https://www.example.com',false", "'*, *',false", "https://www.example.com https://a.example.com,false"})
    void theHeaderMustBeThePageOrEverybody(String header, boolean allowed) {
      assertEquals(allowed, answer(PAGE, header).allows());
    }

    @Test
    void theHeaderMustBeThereOnce() {
      assertFalse(answer(PAGE).allows());
      assertFalse(answer(PAGE, "*", "*").allows());
      assertFalse(answer(PAGE, PAGE, PAGE).allows());
      assertFalse(answer(PAGE, PAGE, "https://www.example.net").allows());
    }

    /** After a redirect to a third site, the browser sends "null". */
    @Test
    void aPageWithoutAName() {
      assertTrue(answer("null", "*").allows());
      assertTrue(answer("null", "null").allows());
      assertFalse(answer("null", PAGE).allows());
      assertFalse(answer("null").allows());
    }

    @Test
    void thePagesOwnSiteNeedsNoPermission() {
      assertTrue(answer("https://cdn.example.net").allows());
      assertTrue(answer("https://cdn.example.net", "https://www.example.org").allows());
    }

    /** Permission and success are two things. */
    @ParameterizedTest
    @CsvSource({"200,true", "206,true", "204,true", "0,false", "199,false", "302,false", "304,false", "403,false", "404,false", "500,false"})
    void whatIsAnAnswer(int status, boolean ok) {
      CrossOrigin answer = new CrossOrigin(URI.create("https://cdn.example.net/a"), status, PAGE, List.of("*"), false, false);
      assertTrue(answer.allows());
      assertEquals(ok, answer.ok());
    }

    @Test
    void mixedContentIsNeverAllowed() {
      assertFalse(new CrossOrigin(URI.create("http://cdn.example.net/a"), 0, PAGE, List.of("*"), true, true).allows());
      assertFalse(new CrossOrigin(URI.create("http://cdn.example.net/a"), 0, PAGE, List.of("*"), true, true).ok());
    }
  }

  // ---------------------------------------------------------------- requests

  /** Two servers of the same computer are two sites for a browser, because their ports differ. */
  @Nested
  class Requests {

    private TestServer cdn;
    private TestServer other;
    private final HttpFetcher fetcher = new HttpFetcher(Duration.ofSeconds(5), "hls-analyzer-test/1.0", false);

    @BeforeEach
    void start() throws IOException {
      cdn = TestServer.start();
      other = TestServer.start();
    }

    @AfterEach
    void stop() {
      cdn.close();
      other.close();
    }

    /** An answer with these headers, each written as {@code Name: value}. */
    private static TestServer.Handler answer(int status, String... headers) {
      return ex -> {
        for (String h : headers) {
          ex.getResponseHeaders().add(h.substring(0, h.indexOf(':')), h.substring(h.indexOf(':') + 2));
        }
        TestServer.send(ex, status, "video/mp2t", status / 100 == 2 ? new byte[] {1} : new byte[0]);
      };
    }

    private static List<String> origins(TestServer server, String path) {
      return server.requests(path).stream().map(r -> String.valueOf(r.header("Origin"))).toList();
    }

    @Test
    void whatABrowserSends() throws Exception {
      cdn.route("/a.ts", answer(206, "Access-Control-Allow-Origin: " + PAGE, "Vary: Accept-Encoding, Origin"));
      CrossOrigin a = fetcher.crossOrigin(cdn.uri("/a.ts"), "bytes=0-0", PAGE);
      assertEquals(new CrossOrigin(cdn.uri("/a.ts"), 206, PAGE, List.of(PAGE), true, false), a);
      assertTrue(a.allows() && a.ok());
      TestServer.Request r = cdn.requests().get(0);
      assertEquals(List.of("GET", PAGE, "bytes=0-0", "hls-analyzer-test/1.0"), List.of(r.method(), r.header("Origin"), r.header("Range"), r.header("User-Agent")));
      assertEquals(1, cdn.requests().size());
    }

    /** Browsers send no Origin with the usual requests to their own site. */
    @Test
    void thePageIsOnTheSameSite() throws Exception {
      cdn.route("/a.ts", answer(200));
      CrossOrigin a = fetcher.crossOrigin(cdn.uri("/a.ts"), null, cdn.base());
      assertTrue(a.allows() && a.ok());
      assertEquals(List.of("null"), origins(cdn, "/a.ts"));
      assertNull(cdn.requests().get(0).header("Range"));
    }

    @Test
    void withoutAPage() throws Exception {
      cdn.route("/a.ts", answer(200, "Access-Control-Allow-Origin: *"));
      CrossOrigin a = fetcher.crossOrigin(cdn.uri("/a.ts"), null, null);
      assertNull(a.sent());
      assertEquals(List.of("*"), a.allowed());
      assertNull(cdn.requests().get(0).header("Origin"));
    }

    @Test
    void headersAreKeptApart() throws Exception {
      cdn.route("/twice", answer(200, "Access-Control-Allow-Origin: *", "Access-Control-Allow-Origin: " + PAGE));
      cdn.route("/list", answer(200, "Access-Control-Allow-Origin: *, " + PAGE));
      cdn.route("/spaces", answer(200, "Access-Control-Allow-Origin:   " + PAGE + "  "));
      assertEquals(List.of("*", PAGE), fetcher.crossOrigin(cdn.uri("/twice"), null, PAGE).allowed().stream().sorted().toList());
      assertEquals(List.of("*, " + PAGE), fetcher.crossOrigin(cdn.uri("/list"), null, PAGE).allowed());
      assertTrue(fetcher.crossOrigin(cdn.uri("/spaces"), null, PAGE).allows());
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void aRedirectNeedsThePermissionToo(int status) throws Exception {
      cdn.route("/no", answer(status, "Location: /b.ts")).route("/yes", answer(status, "Location: /b.ts", "Access-Control-Allow-Origin: *"));
      cdn.route("/b.ts", answer(200, "Access-Control-Allow-Origin: " + PAGE));
      CrossOrigin no = fetcher.crossOrigin(cdn.uri("/no"), null, PAGE);
      assertEquals(new CrossOrigin(cdn.uri("/no"), status, PAGE, List.of(), false, false), no);
      assertEquals(0, cdn.requests("/b.ts").size(), "a browser gives up at the first answer that doesn't allow it");
      CrossOrigin yes = fetcher.crossOrigin(cdn.uri("/yes"), null, PAGE);
      assertEquals(new CrossOrigin(cdn.uri("/b.ts"), 200, PAGE, List.of(PAGE), false, false), yes);
      assertTrue(yes.allows());
      assertEquals(List.of(PAGE), origins(cdn, "/b.ts"), "on the same server, the page keeps its name");
    }

    @ParameterizedTest
    @CsvSource({"*,true", "null,true", PAGE + ",false", "'',false"})
    void aRedirectToAThirdSite(String header, boolean allowed) throws Exception {
      cdn.route("/a.ts", answer(302, "Location: " + other.base() + "/b.ts", "Access-Control-Allow-Origin: " + PAGE));
      other.route("/b.ts", answer(200, "Access-Control-Allow-Origin: " + header));
      CrossOrigin a = fetcher.crossOrigin(cdn.uri("/a.ts"), null, PAGE);
      assertEquals(allowed, a.allows());
      assertEquals(new CrossOrigin(other.uri("/b.ts"), 200, "null", List.of(header), false, false), a);
      assertEquals("null", other.requests("/b.ts").get(0).header("Origin"));
    }

    /** The name is lost for the rest of the way. */
    @Test
    void aRedirectThereAndBack() throws Exception {
      cdn.route("/a.ts", answer(302, "Location: " + other.base() + "/b.ts", "Access-Control-Allow-Origin: *")).route("/c.ts",
          answer(200, "Access-Control-Allow-Origin: " + PAGE));
      other.route("/b.ts", answer(302, "Location: " + cdn.base() + "/c.ts", "Access-Control-Allow-Origin: *"));
      CrossOrigin a = fetcher.crossOrigin(cdn.uri("/a.ts"), null, PAGE);
      assertFalse(a.allows());
      assertEquals("null", cdn.requests("/c.ts").get(0).header("Origin"));
    }

    /** From the page's own site, the browser still says which page asks. */
    @Test
    void aRedirectFromThePagesSite() throws Exception {
      cdn.route("/a.ts", answer(302, "Location: " + other.base() + "/b.ts"));
      other.route("/b.ts", answer(200, "Access-Control-Allow-Origin: " + cdn.base()));
      CrossOrigin a = fetcher.crossOrigin(cdn.uri("/a.ts"), null, cdn.base());
      assertTrue(a.allows());
      assertEquals(cdn.base(), other.requests("/b.ts").get(0).header("Origin"));
      assertNull(cdn.requests("/a.ts").get(0).header("Origin"));
    }

    /** After it was elsewhere, even the page's own site must allow it. */
    @Test
    void aRedirectBackToThePagesSite() throws Exception {
      cdn.route("/a.ts", answer(302, "Location: " + other.base() + "/b.ts", "Access-Control-Allow-Origin: *"));
      other.route("/b.ts", answer(200));
      CrossOrigin a = fetcher.crossOrigin(cdn.uri("/a.ts"), null, other.base());
      assertFalse(a.allows());
      assertEquals("null", other.requests("/b.ts").get(0).header("Origin"));
    }

    @Test
    void redirectsWithoutEnd() {
      cdn.route("/a.ts", answer(302, "Location: /a.ts", "Access-Control-Allow-Origin: *"));
      FetchException e = assertThrows(FetchException.class, () -> fetcher.crossOrigin(cdn.uri("/a.ts"), null, PAGE));
      assertTrue(e.getMessage().contains("too many redirects"), e.getMessage());
      assertEquals(6, cdn.requests("/a.ts").size());
    }

    /** The browser blocks it before it asks, so no request goes out. */
    @Test
    void plainHttpForAnEncryptedPage() throws Exception {
      try (Detour detour = new Detour(cdn)) {
        HttpFetcher watched = new HttpFetcher(Duration.ofSeconds(5), "hls-analyzer-test/1.0", false);
        CrossOrigin a = watched.crossOrigin(URI.create("http://cdn.example.net/a.ts"), null, PAGE);
        assertEquals(new CrossOrigin(URI.create("http://cdn.example.net/a.ts"), 0, PAGE, List.of(), false, true), a);
        assertEquals(List.of(), cdn.requests());
        cdn.route("/a.ts", answer(200, "Access-Control-Allow-Origin: *"));
        assertTrue(watched.crossOrigin(URI.create("http://cdn.example.net/a.ts"), null, "http://www.example.com").allows(),
            "a page that isn't encrypted may load it");
      }
    }

    @Test
    void aRedirectToPlainHttp() throws Exception {
      cdn.route("/a.ts", answer(302, "Location: http://cdn.example.net/b.ts", "Access-Control-Allow-Origin: *"));
      CrossOrigin a = fetcher.crossOrigin(cdn.uri("/a.ts"), null, PAGE);
      assertTrue(a.mixed());
      assertEquals(URI.create("http://cdn.example.net/b.ts"), a.uri());
    }

    @Test
    void onlyWebServersAreAsked() throws Exception {
      assertNull(fetcher.crossOrigin(URI.create("file:///tmp/a.m3u8"), null, PAGE));
      assertNull(fetcher.crossOrigin(URI.create("data:text/plain,a"), null, PAGE));
      assertNull(fetcher.crossOrigin(URI.create("skd://key"), null, PAGE));
    }

    /** The login goes along, and an Origin of the user's own doesn't replace the page. */
    @Test
    void ownHeaders() throws Exception {
      cdn.route("/a.ts", answer(200, "Access-Control-Allow-Origin: *"));
      RequestHeaders headers = RequestHeaders.parse(List.of("X-Test: 1", "Origin: https://elsewhere.example.com"), cdn.uri("/a.ts"));
      new HttpFetcher(Duration.ofSeconds(5), "test", false, NetworkPolicy.permissive(), headers).crossOrigin(cdn.uri("/a.ts"), null, PAGE);
      TestServer.Request r = cdn.requests().get(0);
      assertEquals("1", r.header("X-Test"));
      assertEquals(List.of(PAGE), r.headers().entrySet().stream().filter(h -> h.getKey().equalsIgnoreCase("Origin")).flatMap(h -> h.getValue().stream()).toList());
    }

    /** A playlist on the internet must not make this program ask servers in the network where it runs. */
    @Test
    void privateAddresses() {
      HttpFetcher careful = new HttpFetcher(Duration.ofSeconds(5), "test", false, NetworkPolicy.publicOnly());
      assertThrows(FetchException.class, () -> careful.crossOrigin(cdn.uri("/a.ts"), null, PAGE));
      assertEquals(List.of(), cdn.requests());
    }

    /** Only the headers count, however long the file is. */
    @Test
    void theContentIsNotLoaded() throws Exception {
      cdn.route("/endless", ex -> {
        ex.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        ex.sendResponseHeaders(200, 0);
        byte[] part = new byte[64 * 1024];
        Arrays.fill(part, (byte) 'a');
        try (var out = ex.getResponseBody()) {
          while (true) {
            out.write(part);
          }
        }
      });
      assertTrue(assertTimeoutPreemptively(TimeLimit.seconds(4), () -> fetcher.crossOrigin(cdn.uri("/endless"), null, PAGE)).allows());
    }

    @Test
    void aServerThatIsNotThere() {
      URI gone = cdn.uri("/a.ts");
      cdn.close();
      assertThrows(FetchException.class, () -> fetcher.crossOrigin(gone, null, PAGE));
    }
  }
}
