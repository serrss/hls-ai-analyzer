package ai.hlsanalyzer.fetch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.TestServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class HttpFetcherTest {

  private static final String UA = "hls-analyzer-test/1.0";
  private static final long MAX = 16L * 1024 * 1024;

  private TestServer server;
  private final HttpFetcher fetcher = new HttpFetcher(Duration.ofSeconds(5), UA, false);

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private static byte[] bytes(int n) {
    byte[] b = new byte[n];
    for (int i = 0; i < n; i++) {
      b[i] = (byte) i;
    }
    return b;
  }

  @Nested
  class Http {

    @Test
    void returnsBodyStatusContentTypeAndSendsUserAgent() throws Exception {
      server.playlist("/a.m3u8", "#EXTM3U\n");
      Response r = fetcher.get(server.uri("/a.m3u8"));
      assertEquals(200, r.status());
      assertTrue(r.ok());
      assertEquals("#EXTM3U\n", r.text());
      assertEquals("application/vnd.apple.mpegurl", r.contentType());
      assertEquals(server.uri("/a.m3u8"), r.requested());
      assertEquals(server.uri("/a.m3u8"), r.finalUri());
      assertFalse(r.truncated());
      assertTrue(r.elapsedMs() >= 0);
      TestServer.Request req = server.requests("/a.m3u8").get(0);
      assertEquals("GET", req.method());
      assertEquals(UA, req.header("User-Agent"));
      assertNull(req.header("Range"));
    }

    @Test
    void keepsEveryResponseHeaderByLowerCaseName() throws Exception {
      server.route("/a.m3u8", ex -> {
        ex.getResponseHeaders().add("Set-Cookie", "a=1");
        ex.getResponseHeaders().add("Set-Cookie", "b=2; Secure");
        ex.getResponseHeaders().add("Cache-Control", "no-store");
        TestServer.send(ex, 200, "application/vnd.apple.mpegurl", bytes(1));
      });
      Response r = fetcher.get(server.uri("/a.m3u8"));
      assertEquals(Set.of("a=1", "b=2; Secure"), Set.copyOf(r.headers("Set-Cookie")));
      assertEquals(2, r.headers("set-cookie").size());
      assertEquals("no-store", r.header("CACHE-CONTROL"));
      assertNull(r.header("x-missing"));
      assertTrue(r.headers("x-missing").isEmpty());
      assertTrue(r.headers().keySet().stream().allMatch(n -> n.equals(n.toLowerCase(Locale.ROOT))));
      assertNull(r.certificateExpires(), "no TLS, no certificate");
    }

    @Test
    void sendsRangeHeader() throws Exception {
      server.route("/seg.ts", TestServer.bytes("video/mp2t", bytes(100), true));
      Response r = fetcher.get(server.uri("/seg.ts"), "bytes=10-19", MAX);
      assertEquals("bytes=10-19", server.requests("/seg.ts").get(0).header("Range"));
      assertEquals(206, r.status());
      assertArrayEquals(Arrays.copyOfRange(bytes(100), 10, 20), r.body());
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 410, 500, 503})
    void non2xxIsReturnedNotThrown(int status) throws Exception {
      server.route("/x", TestServer.text(status, "text/plain", "nope"));
      Response r = fetcher.get(server.uri("/x"));
      assertEquals(status, r.status());
      assertFalse(r.ok());
    }

    @Test
    void maxBytesTruncates() throws Exception {
      server.route("/big", TestServer.bytes("application/octet-stream", bytes(10_000), false));
      Response cut = fetcher.get(server.uri("/big"), null, 100);
      assertEquals(100, cut.body().length);
      assertTrue(cut.truncated());
      assertArrayEquals(Arrays.copyOf(bytes(10_000), 100), cut.body());

      Response exact = fetcher.get(server.uri("/big"), null, 10_000);
      assertEquals(10_000, exact.body().length);
      assertFalse(exact.truncated(), "a body of exactly maxBytes is complete");
    }

    @Test
    void connectionRefusedThrows() throws Exception {
      int port;
      try (ServerSocket s = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
        port = s.getLocalPort();
      }
      FetchException e = assertThrows(FetchException.class,
          () -> fetcher.get(URI.create("http://127.0.0.1:" + port + "/x.m3u8")));
      assertNull(e.status());
      assertEquals(URI.create("http://127.0.0.1:" + port + "/x.m3u8"), e.uri());
    }

    @Test
    void timeoutThrows() {
      server.route("/slow", server.hang());
      HttpFetcher quick = new HttpFetcher(Duration.ofMillis(300), UA, false);
      FetchException e = assertThrows(FetchException.class, () -> quick.get(server.uri("/slow")));
      assertTrue(e.getMessage().startsWith("timed out"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftp://127.0.0.1/x.m3u8", "data:text/plain,hello", "relative/path.m3u8"})
    void unsupportedSchemesThrow(String uri) {
      FetchException e = assertThrows(FetchException.class, () -> fetcher.get(URI.create(uri)));
      assertTrue(e.getMessage().startsWith("unsupported URI scheme"), e.getMessage());
    }

    @Test
    void defaultGetAsksFor16MiB() throws Exception {
      AtomicReference<Long> max = new AtomicReference<>();
      AtomicReference<String> range = new AtomicReference<>("unset");
      Fetcher f = (uri, r, m) -> {
        max.set(m);
        range.set(r);
        return new Response(uri, uri, 200, new byte[0], null, 0, false);
      };
      f.get(URI.create("http://example.com/x"));
      assertEquals(16L * 1024 * 1024, max.get());
      assertNull(range.get());
    }
  }

  @Nested
  class Redirects {

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void followsEachRedirectStatus(int status) throws Exception {
      server.route("/from", TestServer.redirect(status, "/to.m3u8")).playlist("/to.m3u8", "#EXTM3U\n");
      Response r = fetcher.get(server.uri("/from"));
      assertEquals(200, r.status());
      assertEquals(server.uri("/from"), r.requested());
      assertEquals(server.uri("/to.m3u8"), r.finalUri());
    }

    @Test
    void chainEndsAtTheLastHopAndResolvesRelativeLocations() throws Exception {
      server.route("/a/r1", TestServer.redirect(302, "r2"))
          .route("/a/r2", TestServer.redirect(301, "../b/r3"))
          .route("/b/r3", TestServer.redirect(307, server.base() + "/c/final.m3u8"))
          .playlist("/c/final.m3u8", "#EXTM3U\n");
      Response r = fetcher.get(server.uri("/a/r1"));
      assertEquals(server.uri("/c/final.m3u8"), r.finalUri());
      assertEquals("#EXTM3U\n", r.text());
    }

    /** RFC 3986 §5.2; java.net.URI resolves the first two to /r/?session=1 and /../a.m3u8. */
    @ParameterizedTest
    @CsvSource({"?session=1, /r/live.m3u8?session=1", "../../a.m3u8, /a.m3u8", "a.m3u8?x=1, /r/a.m3u8?x=1",
        "./a.m3u8, /r/a.m3u8", "../a.m3u8, /a.m3u8", "/a.m3u8?x=%2F, /a.m3u8?x=%2F", "BASE/a.m3u8?x=1, /a.m3u8?x=1",
        "//HOST/a.m3u8, /a.m3u8", "a.m3u8#t=1, /r/a.m3u8#t=1"})
    void everyFormOfLocationIsResolvedAgainstTheRedirectingUrl(String location, String expected) throws Exception {
      String sent = location.replace("BASE", server.base()).replace("HOST", "127.0.0.1:" + server.port());
      server.playlist("/a.m3u8", "#EXTM3U\n").playlist("/r/a.m3u8", "#EXTM3U\n").route("/r/live.m3u8",
          ex -> ("session=1".equals(ex.getRequestURI().getQuery()) ? TestServer.text(200, "text/plain", "#EXTM3U\n")
              : TestServer.redirect(302, sent)).handle(ex));
      Response r = fetcher.get(server.uri("/r/live.m3u8?old=1"));
      assertEquals(200, r.status());
      assertEquals("#EXTM3U\n", r.text());
      assertEquals(server.uri(expected), r.finalUri());
      assertEquals(server.uri("/r/live.m3u8?old=1"), r.requested());
      assertEquals(2, server.requests().size());
    }

    @Test
    void rangeHeaderIsSentOnEveryHop() throws Exception {
      server.route("/r", TestServer.redirect(302, "/seg.ts"))
          .route("/seg.ts", TestServer.bytes("video/mp2t", bytes(50), true));
      Response r = fetcher.get(server.uri("/r"), "bytes=0-9", MAX);
      assertEquals(10, r.body().length);
      assertEquals("bytes=0-9", server.requests("/seg.ts").get(0).header("Range"));
    }

    @Test
    void fiveRedirectsAreAllowed() throws Exception {
      for (int i = 0; i < 5; i++) {
        server.route("/r" + i, TestServer.redirect(302, "/r" + (i + 1)));
      }
      server.playlist("/r5", "#EXTM3U\n");
      assertEquals(server.uri("/r5"), fetcher.get(server.uri("/r0")).finalUri());
    }

    @Test
    void moreThanFiveRedirectsThrow() {
      for (int i = 0; i < 6; i++) {
        server.route("/r" + i, TestServer.redirect(302, "/r" + (i + 1)));
      }
      server.playlist("/r6", "#EXTM3U\n");
      FetchException e = assertThrows(FetchException.class, () -> fetcher.get(server.uri("/r0")));
      assertEquals("too many redirects", e.getMessage());
      assertEquals(302, e.status());
      assertEquals(server.uri("/r0"), e.uri());
      assertEquals(6, server.requests().size(), "the initial request plus five followed redirects");
    }

    @Test
    void redirectLoopThrows() {
      server.route("/loop", TestServer.redirect(302, "/loop"));
      assertThrows(FetchException.class, () -> fetcher.get(server.uri("/loop")));
    }

    @Test
    void redirectToFileSchemeIsRefusedEvenWhenFilesAreAllowed(@TempDir Path dir) throws Exception {
      Path secret = Files.writeString(dir.resolve("secret.m3u8"), "#EXTM3U\n# local-secret\n");
      server.route("/evil", TestServer.redirect(302, secret.toUri().toString()));
      HttpFetcher withFiles = new HttpFetcher(Duration.ofSeconds(5), UA, true);
      FetchException e = assertThrows(FetchException.class, () -> withFiles.get(server.uri("/evil")));
      assertEquals("redirect to unsupported scheme 'file'", e.getMessage());
      assertEquals(302, e.status());
    }

    @Test
    void redirectWithoutLocationIsReturnedAsIs() throws Exception {
      server.route("/odd", TestServer.text(302, "text/plain", "moved somewhere"));
      Response r = fetcher.get(server.uri("/odd"));
      assertEquals(302, r.status());
      assertEquals(server.uri("/odd"), r.finalUri());
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://exa mple.com/x", "//", "http://[::1/x", "/a b.m3u8", "/100%.m3u8", "?a=|"})
    void malformedLocationThrowsFetchException(String location) {
      server.route("/bad", TestServer.redirect(302, location));
      FetchException e = assertThrows(FetchException.class, () -> fetcher.get(server.uri("/bad")));
      assertEquals("invalid redirect to '" + location + "'", e.getMessage());
      assertEquals(302, e.status());
    }

    /** These are valid URIs that can't be fetched, so the request itself has to refuse them. */
    @ParameterizedTest
    @ValueSource(strings = {"http:a.m3u8", "http:///a.m3u8", "mailto:me@example.com", "data:,x", "http://127.0.0.1:99999/x"})
    void locationWithoutAUsableHostThrowsFetchException(String location) {
      server.route("/odd", TestServer.redirect(302, location));
      FetchException e = assertThrows(FetchException.class, () -> fetcher.get(server.uri("/odd")));
      assertEquals(server.uri("/odd"), e.uri());
      assertEquals(1, server.requests().size());
    }
  }

  @Nested
  class Policy {

    @Test
    void publicOnlyRefusesLoopbackBeforeConnecting() {
      server.playlist("/a.m3u8", "#EXTM3U\n");
      HttpFetcher strict = new HttpFetcher(Duration.ofSeconds(5), UA, false, NetworkPolicy.publicOnly());
      FetchException e = assertThrows(FetchException.class, () -> strict.get(server.uri("/a.m3u8")));
      assertTrue(e.getMessage().startsWith("refusing to fetch 127.0.0.1"), e.getMessage());
      assertTrue(server.requests().isEmpty(), "no request may reach the server");
    }

    @Test
    void permissivePolicyAllowsLoopback() throws Exception {
      server.playlist("/a.m3u8", "#EXTM3U\n");
      HttpFetcher open = new HttpFetcher(Duration.ofSeconds(5), UA, false, NetworkPolicy.permissive());
      assertEquals(200, open.get(server.uri("/a.m3u8")).status());
    }

    /** The public address is never contacted: the local server plays the proxy that requests to it go through. */
    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1:PORT/secret", "//127.0.0.1:PORT/secret", "http://10.0.0.5/secret",
        "http://[::ffff:169.254.169.254]/secret", "//localhost:PORT/secret", "/second"})
    void publicOnlyRefusesAPrivateAddressOnAnyHop(String location) {
      server.playlist("/secret", "#EXTM3U\n")
          .route("/first", TestServer.redirect(302, location.replace("PORT", "" + server.port())))
          .route("/second", TestServer.redirect(302, server.base() + "/secret"));
      ProxySelector before = ProxySelector.getDefault();
      HttpFetcher strict;
      try {
        ProxySelector.setDefault(ProxySelector.of(new InetSocketAddress("127.0.0.1", server.port())));
        strict = new HttpFetcher(Duration.ofSeconds(5), UA, false, NetworkPolicy.publicOnly());
      } finally {
        ProxySelector.setDefault(before);
      }
      FetchException e = assertThrows(FetchException.class, () -> strict.get(URI.create("http://8.8.8.8/first")));
      assertTrue(e.getMessage().startsWith("refusing to fetch "), e.getMessage());
      assertEquals(1, server.requests("/first").size(), "the public hop was allowed");
      assertTrue(server.requests("/secret").isEmpty(), "no request may reach the private address");
    }
  }

  @Nested
  class Files_ {

    @TempDir
    Path dir;

    private final HttpFetcher withFiles = new HttpFetcher(Duration.ofSeconds(5), UA, true);

    @Test
    void filesAreRefusedUnlessAllowed() throws Exception {
      Path p = Files.writeString(dir.resolve("a.m3u8"), "#EXTM3U\n");
      FetchException e = assertThrows(FetchException.class, () -> fetcher.get(p.toUri()));
      assertEquals("refusing to read a local file referenced by a remote playlist", e.getMessage());
    }

    @Test
    void readsWholeFileWithPlaylistContentType() throws Exception {
      Path p = Files.writeString(dir.resolve("a.m3u8"), "#EXTM3U\n");
      Response r = withFiles.get(p.toUri());
      assertEquals(200, r.status());
      assertEquals("#EXTM3U\n", r.text());
      assertEquals("application/vnd.apple.mpegurl", r.contentType());
      assertEquals(p.toUri(), r.finalUri());
      assertFalse(r.truncated());
      Path ts = Files.write(dir.resolve("a.ts"), bytes(10));
      assertNull(withFiles.get(ts.toUri()).contentType());
      assertTrue(r.headers().isEmpty());
      assertNull(r.certificateExpires());
    }

    @Test
    void closedAndOpenEndedRanges() throws Exception {
      Path p = Files.write(dir.resolve("seg.ts"), bytes(100));
      Response closed = withFiles.get(p.toUri(), "bytes=10-19", MAX);
      assertEquals(206, closed.status());
      assertArrayEquals(Arrays.copyOfRange(bytes(100), 10, 20), closed.body());

      Response open = withFiles.get(p.toUri(), "bytes=90-", MAX);
      assertEquals(206, open.status());
      assertArrayEquals(Arrays.copyOfRange(bytes(100), 90, 100), open.body());

      Response past = withFiles.get(p.toUri(), "bytes=200-299", MAX);
      assertEquals(0, past.body().length);

      Response clamped = withFiles.get(p.toUri(), "bytes=95-1000", MAX);
      assertEquals(5, clamped.body().length);
    }

    @Test
    void maxBytesCapsFileReads() throws Exception {
      Path p = Files.write(dir.resolve("big.ts"), bytes(1000));
      Response r = withFiles.get(p.toUri(), null, 100);
      assertEquals(100, r.body().length);
      assertTrue(r.truncated());
      assertFalse(withFiles.get(p.toUri(), null, 1000).truncated());
    }

    @Test
    void missingFileIs404() throws Exception {
      Response r = withFiles.get(dir.resolve("missing.m3u8").toUri());
      assertEquals(404, r.status());
      assertEquals(0, r.body().length);
    }

    @Test
    void directoryIsNotARegularFile() {
      FetchException e = assertThrows(FetchException.class, () -> withFiles.get(dir.toUri()));
      assertEquals("not a regular file", e.getMessage());
    }

    @Test
    void fileUriWithQueryCannotBeRead() throws Exception {
      Path p = Files.writeString(dir.resolve("a.m3u8"), "#EXTM3U\n");
      URI withQuery = URI.create(p.toUri() + "?x=1");
      FetchException e = assertThrows(FetchException.class, () -> withFiles.get(withQuery));
      assertTrue(e.getMessage().startsWith("cannot read file"), e.getMessage());
    }

    @Test
    void textIsDecodedAsUtf8() throws Exception {
      Path p = Files.write(dir.resolve("u.m3u8"), "#EXTM3U\n# café\n".getBytes(StandardCharsets.UTF_8));
      assertTrue(withFiles.get(p.toUri()).text().contains("café"));
    }
  }
}
