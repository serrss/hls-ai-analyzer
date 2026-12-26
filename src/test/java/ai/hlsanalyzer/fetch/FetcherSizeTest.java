package ai.hlsanalyzer.fetch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.testutil.TimeLimit;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link Fetcher#size} of the fetchers: with HEAD, with one byte of the file, from the file system, and from a recording. */
@Timeout(60)
class FetcherSizeTest {

  private static final String SECRET = "fake" + "-size-" + "77b1";

  private TestServer origin;
  private TestServer other;

  @TempDir
  Path dir;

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

  private HttpFetcher fetcher(NetworkPolicy policy) {
    return new HttpFetcher(Duration.ofSeconds(2), "test/1.0", false, policy, RequestHeaders.parse(List.of("Authorization: Bearer " + SECRET), origin.uri("/m.m3u8")));
  }

  private Long size(String path) throws FetchException {
    return fetcher(NetworkPolicy.permissive()).size(origin.uri(path));
  }

  private static TestServer.Handler head(int status, String... headers) {
    return ex -> {
      for (int i = 0; i < headers.length; i += 2) {
        ex.getResponseHeaders().set(headers[i], headers[i + 1]);
      }
      ex.sendResponseHeaders(status, -1);
    };
  }

  private static TestServer.Handler byMethod(TestServer.Handler head, TestServer.Handler get) {
    return ex -> (((HttpExchange) ex).getRequestMethod().equals("HEAD") ? head : get).handle(ex);
  }

  @Test
  void headHasTheHeadersOfGet() throws Exception {
    origin.route("/s.ts", byMethod(head(403), TestServer.bytes("video/mp2t", new byte[1234], true)));
    assertEquals(1234L, size("/s.ts"));
    assertEquals(List.of("HEAD", "GET"), origin.requests().stream().map(TestServer.Request::method).toList());
    for (TestServer.Request r : origin.requests()) {
      assertEquals("Bearer " + SECRET, r.header("Authorization"));
      assertEquals("test/1.0", r.header("User-Agent"));
    }
    assertNull(origin.requests().get(0).header("Range"));
    assertEquals("bytes=0-0", origin.requests().get(1).header("Range"));
  }

  @Test
  void anotherHostDoesNotGetTheHeaders() throws Exception {
    other.route("/s.ts", head(200, "Content-Length", "77"));
    origin.route("/s.ts", TestServer.redirect(307, other.uri("/s.ts").toString()));
    assertEquals(77L, size("/s.ts"));
    assertEquals(1, other.requests().size());
    assertEquals("HEAD", other.requests().get(0).method());
    assertTrue(!other.requests().toString().contains(SECRET));
  }

  @Test
  void withoutRangesTheWholeLengthCounts() throws Exception {
    origin.route("/s.ts", byMethod(head(501), TestServer.bytes("video/mp2t", new byte[3_000_000], false)));
    assertEquals(3_000_000L, size("/s.ts"));
  }

  @Test
  void answersThatDontTell() throws Exception {
    origin.route("/gzip", head(200, "Content-Length", "77", "Content-Encoding", "gzip")).route("/204", head(204)).route("/500", head(500, "Content-Length", "77"))
        .route("/star", byMethod(head(405), head(206, "Content-Range", "bytes 0-0/*"))).route("/odd", byMethod(head(405), head(206, "Content-Range", "bytes 0-0/99999999999999999999")))
        .route("/chunked", byMethod(head(200), ex -> {
          ex.sendResponseHeaders(200, 0);
          ex.getResponseBody().write(new byte[10]);
        }));
    for (String path : List.of("/gzip", "/204", "/500", "/star", "/odd", "/chunked", "/404")) {
      assertNull(size(path), path);
    }
  }

  @Test
  void aBodyThatNeverEndsIsNotRead() throws Exception {
    origin.route("/s.ts", byMethod(head(405), ex -> {
      ex.sendResponseHeaders(200, 0); // chunked
      for (int i = 0; i < 1000; i++) {
        ex.getResponseBody().write(new byte[1000]);
        ex.getResponseBody().flush();
        try {
          Thread.sleep(20);
        } catch (InterruptedException e) {
          return;
        }
      }
    }));
    long start = System.nanoTime();
    assertNull(size("/s.ts"));
    assertTrue(System.nanoTime() - start < TimeLimit.seconds(4).toNanos());
  }

  @Test
  void timesOut() {
    origin.route("/s.ts", origin.hang());
    FetchException e = assertThrows(FetchException.class, () -> size("/s.ts"));
    assertTrue(e.getMessage().contains("timed out"), e.getMessage());
  }

  @Test
  void redirectsHaveTheSameLimits() {
    origin.route("/loop", TestServer.redirect(302, "/loop")).route("/file", TestServer.redirect(302, "file:///etc/hosts"));
    assertThrows(FetchException.class, () -> size("/loop"));
    assertEquals(6, origin.requests().size());
    assertThrows(FetchException.class, () -> size("/file"));
  }

  @Test
  void thePolicyCounts() {
    HttpFetcher f = fetcher(NetworkPolicy.publicOnly());
    for (String url : List.of(origin.base() + "/s.ts", "http://10.1.2.3/s.ts", "http://169.254.169.254/latest/meta-data/", "http://[::1]/s.ts")) {
      assertThrows(FetchException.class, () -> f.size(URI.create(url)), url);
    }
    assertEquals(List.of(), origin.requests());
  }

  @ParameterizedTest
  @ValueSource(strings = {"data:video/mp2t,x", "ftp://example.com/s.ts", "mailto:a@example.com", "http:///s.ts", "http://a_b.example.com/s.ts", "s.ts", "//x", "skd://key",
      "blob:http://example.com/1", "http://example.com:99999/s.ts"})
  void addressesThatCantBeAsked(String url) {
    try {
      assertNull(fetcher(NetworkPolicy.permissive()).size(URI.create(url)));
    } catch (FetchException e) {
      // a reason that the analyzer expects
    }
    assertEquals(List.of(), origin.requests());
  }

  @Test
  void files() throws Exception {
    Path file = Files.write(dir.resolve("s.ts"), new byte[4321]);
    HttpFetcher local = new HttpFetcher(Duration.ofSeconds(2), "test/1.0", true);
    assertEquals(4321L, local.size(file.toUri()));
    assertNull(local.size(dir.resolve("missing.ts").toUri()));
    assertNull(local.size(dir.toUri()));
    assertNull(local.size(URI.create(file.toUri() + "?token=1")));
    assertNull(local.size(URI.create("file://host.example.com/s.ts")));
    assertNull(fetcher(NetworkPolicy.permissive()).size(file.toUri()), "named by a remote playlist");
  }

  @Test
  void recordings() throws Exception {
    String base = "https://cdn.example.com/";
    Har har = new Har().playlist(base + "m.m3u8", "#EXTM3U", "#EXTINF:6,", "a.ts").media(base + "a.ts", new byte[555], 1).loaded(base + "b.ts", 1).failed(base + "c.ts", 503)
        .loaded(base + "d.ts", 1);
    har.response().withArray("headers").addObject().put("name", "Content-Length").put("value", "777");
    har.loaded(base + "e.ts", 1);
    har.response().withArray("headers").addObject().put("name", "content-length").put("value", "777");
    har.response().withArray("headers").addObject().put("name", "content-encoding").put("value", "gzip");
    har.failed(base + "f.ts", 503).media(base + "f.ts", new byte[66], 1);
    Recording r = recording(har);
    assertEquals(555L, r.size(URI.create(base + "a.ts")));
    assertEquals(777L, r.size(URI.create(base + "d.ts")), "no content, but its length");
    assertEquals(66L, r.size(URI.create(base + "f.ts")), "the second try");
    for (String none : List.of("b.ts", "c.ts", "e.ts", "unknown.ts")) {
      assertNull(r.size(URI.create(base + none)), none);
    }
  }

  private Recording recording(Har har) throws Exception {
    return Recording.read(har.write(dir.resolve("s.har")));
  }
}
