package ai.hlsanalyzer.fetch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.TestServer;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --header} on the wire: the origin of the input gets it on every hop, nobody else ever does. */
class HttpFetcherHeadersTest {

  private static final String UA = "hls-analyzer-test/1.0";
  private static final String SECRET = "fake" + "-wire-" + "51ce";

  private TestServer origin;
  private TestServer other;
  private HttpFetcher fetcher;

  @BeforeEach
  void start() throws IOException {
    origin = TestServer.start().playlist("/a.m3u8", "#EXTM3U\n");
    other = TestServer.start().playlist("/a.m3u8", "#EXTM3U\n");
    fetcher = fetcher(Duration.ofSeconds(5), "Authorization: Bearer " + SECRET);
  }

  @AfterEach
  void stop() {
    origin.close();
    other.close();
  }

  private HttpFetcher fetcher(Duration timeout, String... headers) {
    return new HttpFetcher(timeout, UA, false, NetworkPolicy.permissive(),
        RequestHeaders.parse(List.of(headers), origin.uri("/input.m3u8")));
  }

  /** The origin server under another host name: same port, different host. */
  private URI byName(String path) {
    return URI.create("http://localhost:" + origin.port() + path);
  }

  private static void assertSent(List<TestServer.Request> requests, int count) {
    assertEquals(count, requests.size(), requests.toString());
    requests.forEach(r -> assertEquals("Bearer " + SECRET, r.header("Authorization"), r.toString()));
  }

  /** Looks at the whole request, so the value can't hide in another header or in the URL either. */
  private static void assertNotSent(List<TestServer.Request> requests, int count) {
    assertEquals(count, requests.size(), requests.toString());
    requests.forEach(r -> assertFalse(r.toString().contains(SECRET), r.toString()));
  }

  @Test
  void everyRequestToTheOriginHasIt() throws Exception {
    origin.route("/s.ts", TestServer.bytes("video/mp2t", new byte[100], true));
    fetcher.get(origin.uri("/a.m3u8"));
    assertEquals(206, fetcher.get(origin.uri("/s.ts"), "bytes=0-9", 1000).status());
    assertSent(origin.requests(), 2);
    TestServer.Request ranged = origin.requests("/s.ts").get(0);
    assertEquals("bytes=0-9", ranged.header("Range"));
    assertEquals(UA, ranged.header("User-Agent"));
  }

  @Test
  void anotherPortOrHostNameDoesNotGetIt() throws Exception {
    fetcher.get(other.uri("/a.m3u8"));
    assertNotSent(other.requests(), 1);
    fetcher.get(byName("/a.m3u8"));
    assertNotSent(origin.requests(), 1);
  }

  @Test
  void theOriginAsUserInfoOfAnotherHostDoesNotGetIt() throws Exception {
    URI trick = URI.create("http://127.0.0.1:" + origin.port() + "@127.0.0.1:" + other.port() + "/a.m3u8");
    assertEquals(200, fetcher.get(trick).status());
    assertNotSent(other.requests(), 1);
    assertTrue(origin.requests().isEmpty());
  }

  @ParameterizedTest
  @ValueSource(ints = {301, 302, 303, 307, 308})
  void aRedirectToAnotherPortLosesIt(int status) throws Exception {
    origin.route("/r", TestServer.redirect(status, other.uri("/a.m3u8").toString()));
    assertEquals(other.uri("/a.m3u8"), fetcher.get(origin.uri("/r")).finalUri());
    assertSent(origin.requests(), 1);
    assertNotSent(other.requests(), 1);
  }

  @Test
  void aRedirectToAnotherHostNameOrSchemeRelativeUrlLosesIt() throws Exception {
    origin.route("/name", TestServer.redirect(302, byName("/a.m3u8").toString()))
        .route("/slashes", TestServer.redirect(302, "//127.0.0.1:" + other.port() + "/a.m3u8"));
    fetcher.get(origin.uri("/name"));
    assertSent(origin.requests("/name"), 1);
    assertNotSent(origin.requests("/a.m3u8"), 1);
    fetcher.get(origin.uri("/slashes"));
    assertNotSent(other.requests(), 1);
  }

  @Test
  void aRedirectWithinTheOriginKeepsIt() throws Exception {
    origin.route("/x/r1", TestServer.redirect(302, "r2"))
        .route("/x/r2", TestServer.redirect(307, "//127.0.0.1:" + origin.port() + "/a.m3u8"));
    fetcher.get(origin.uri("/x/r1"));
    assertSent(origin.requests(), 3);
  }

  @Test
  void aRedirectThatOnlyChangesTheQueryKeepsIt() throws Exception {
    origin.route("/r/live.m3u8", ex -> ("session=1".equals(ex.getRequestURI().getQuery())
        ? TestServer.text(200, "text/plain", "#EXTM3U\n") : TestServer.redirect(302, "?session=1")).handle(ex));
    assertEquals(origin.uri("/r/live.m3u8?session=1"), fetcher.get(origin.uri("/r/live.m3u8")).finalUri());
    assertSent(origin.requests("/r/live.m3u8"), 2);
  }

  @Test
  void aChainThatLeavesAndComesBackIsCheckedOnEveryHop() throws Exception {
    origin.route("/1", TestServer.redirect(302, other.uri("/2").toString()))
        .route("/3", TestServer.redirect(302, byName("/4").toString()))
        .route("/4", TestServer.redirect(302, other.uri("/5").toString()));
    other.route("/2", TestServer.redirect(302, origin.uri("/3").toString()))
        .route("/5", TestServer.redirect(302, origin.uri("/a.m3u8").toString()));
    assertEquals(origin.uri("/a.m3u8"), fetcher.get(origin.uri("/1")).finalUri());
    assertSent(origin.requests("/1"), 1);
    assertSent(origin.requests("/3"), 1);
    assertSent(origin.requests("/a.m3u8"), 1);
    assertNotSent(origin.requests("/4"), 1);
    assertNotSent(other.requests(), 2);
  }

  @Test
  void aChainThatStartsElsewhereGetsItOnlyAtTheOrigin() throws Exception {
    other.route("/r", TestServer.redirect(302, origin.uri("/a.m3u8").toString()));
    fetcher.get(other.uri("/r"));
    assertNotSent(other.requests(), 1);
    assertSent(origin.requests(), 1);
  }

  @Test
  void repeatedAndEmptyHeadersArriveAsGiven() throws Exception {
    fetcher(Duration.ofSeconds(5), "X-Part: one", "x-part: two", "X-Empty:").get(origin.uri("/a.m3u8"));
    TestServer.Request r = origin.requests().get(0);
    assertEquals(List.of("one", "two"), r.headers().get("X-part"), r.toString());
    assertEquals("", r.header("X-Empty"));
  }

  @Test
  void theUserAgentIsReplacedAtTheOriginOnly() throws Exception {
    HttpFetcher f = fetcher(Duration.ofSeconds(5), "User-Agent: player/" + SECRET);
    f.get(origin.uri("/a.m3u8"));
    f.get(other.uri("/a.m3u8"));
    assertEquals(List.of("player/" + SECRET), origin.requests().get(0).headers().get("User-agent"));
    assertEquals(List.of(UA), other.requests().get(0).headers().get("User-agent"));
  }

  @Test
  void errorsDoNotContainTheValue() {
    origin.route("/loop", TestServer.redirect(302, "/loop"))
        .route("/bad", TestServer.redirect(302, "http://exa mple.com/x"))
        .route("/scheme", TestServer.redirect(302, "ftp://example.com/x"))
        .route("/reset", ex -> ex.close())
        .route("/slow", origin.hang());
    HttpFetcher quick = fetcher(Duration.ofMillis(300), "Authorization: Bearer " + SECRET);
    for (String path : List.of("/loop", "/bad", "/scheme", "/reset", "/slow")) {
      FetchException e = assertThrows(FetchException.class, () -> quick.get(origin.uri(path)), path);
      for (Throwable t = e; t != null; t = t.getCause()) {
        assertFalse(String.valueOf(t).contains(SECRET), t.toString());
      }
    }
    assertTrue(origin.requests().stream().allMatch(r -> r.toString().contains(SECRET)), "the requests had it");
  }

  @Test
  void sendsOwnHeadersToSaysWhereTheyGo() throws Exception {
    assertTrue(fetcher.sendsOwnHeadersTo(origin.uri("/any")));
    assertFalse(fetcher.sendsOwnHeadersTo(other.uri("/any")));
    assertFalse(fetcher.sendsOwnHeadersTo(byName("/any")));
    HttpFetcher plain = new HttpFetcher(Duration.ofSeconds(5), UA, false, NetworkPolicy.permissive());
    assertFalse(plain.sendsOwnHeadersTo(origin.uri("/any")));
    plain.get(origin.uri("/a.m3u8"));
    assertNull(origin.requests().get(0).header("Authorization"));
    Fetcher simple = (uri, range, max) -> null;
    assertFalse(simple.sendsOwnHeadersTo(origin.uri("/any")), "the default of the interface");
  }
}
