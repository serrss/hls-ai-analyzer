package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.HttpFetcher;
import ai.hlsanalyzer.fetch.NetworkPolicy;
import ai.hlsanalyzer.play.Network;
import ai.hlsanalyzer.testutil.Detour;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.testutil.TimeLimit;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Asks a server for the size of segments, without loading them. */
@Timeout(60)
class SimulatorTest {

  private static final List<Network> NETWORKS = List.of(Network.parse("4g"));

  private TestServer server;
  private final List<String> progress = new ArrayList<>();

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private static HttpFetcher http(NetworkPolicy policy, Duration timeout) {
    return new HttpFetcher(timeout, "test/1.0", false, policy);
  }

  private AnalysisReport simulate(Fetcher fetcher, int jobs, String base, int segments) {
    StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:2\n");
    for (int i = 0; i < segments; i++) {
      b.append("#EXTINF:2,\n").append(base).append("/s").append(i).append(".ts\n");
    }
    List<Document> all = List.of(new Document(URI.create("http://example.com/m.m3u8"), lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=2000000", "a.m3u8")),
        new Document(URI.create("http://example.com/a.m3u8"), b + "#EXT-X-ENDLIST\n"));
    return new Simulator(fetcher, jobs, progress::add).simulate(Reports.report(), all, NETWORKS);
  }

  private AnalysisReport simulate(int segments) {
    return simulate(http(NetworkPolicy.permissive(), Duration.ofSeconds(5)), 8, server.base(), segments);
  }

  /** @param length what the answer says about its length */
  private static void answer(HttpExchange ex, int status, String length) throws IOException {
    if (length != null) {
      ex.getResponseHeaders().set("Content-Length", length);
    }
    ex.sendResponseHeaders(status, -1);
  }

  private void segments(int count, TestServer.Handler handler) {
    for (int i = 0; i < count; i++) {
      server.route("/s" + i + ".ts", handler);
    }
  }

  private static String unknown(AnalysisReport r) {
    return r.notes().stream().filter(n -> n.contains("not known")).findFirst().orElse("");
  }

  @Test
  void asksOncePerSegmentAndLoadsNothing() {
    segments(60, ex -> answer(ex, 200, "250000"));
    AnalysisReport r = simulate(60);
    assertEquals(1000, r.simulation().qualities().get(0).averageKbps());
    assertEquals(60, server.requests().size());
    assertTrue(server.requests().stream().allMatch(q -> q.method().equals("HEAD")));
    assertEquals("", unknown(r));
    assertEquals(List.of("Asking for the size of 60 segments"), progress);
    assertEquals(120, r.simulation().connections().get(0).seconds());
  }

  @Test
  void aSegmentThatComesTwiceIsAskedForOnce() {
    server.route("/same.ts", ex -> answer(ex, 200, "250000"));
    String text = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n" + ("#EXTINF:2,\n" + server.uri("/same.ts") + "\n").repeat(20);
    AnalysisReport r = new Simulator(http(NetworkPolicy.permissive(), Duration.ofSeconds(5)), 8, null).simulate(Reports.report(),
        List.of(new Document(server.uri("/m.m3u8"), text)), NETWORKS);
    assertEquals(1, server.requests().size());
    assertEquals(1000, r.simulation().qualities().get(0).averageKbps());
  }

  @Test
  void aServerWithoutHead() {
    segments(10, ex -> {
      if (ex.getRequestMethod().equals("HEAD")) {
        answer(ex, 405, null);
      } else {
        TestServer.bytes("video/mp2t", new byte[50_000], true).handle(ex);
      }
    });
    AnalysisReport r = simulate(10);
    assertEquals(200, r.simulation().qualities().get(0).averageKbps());
    assertEquals(20, server.requests().size());
    assertTrue(server.requests().stream().filter(q -> q.method().equals("GET")).allMatch(q -> "bytes=0-0".equals(q.header("Range"))));
  }

  @Test
  void aServerThatDoesntTellIsLeftAlone() {
    segments(90, ex -> {
      if (ex.getRequestMethod().equals("HEAD")) {
        answer(ex, 200, null);
      } else {
        ex.sendResponseHeaders(200, 0); // chunked
        ex.getResponseBody().write(new byte[1000]);
      }
    });
    AnalysisReport r = simulate(90);
    assertEquals("The size of 90 segments is not known, so the simulation takes it from the declared bandwidth.", unknown(r));
    assertEquals(2000, r.simulation().qualities().get(0).averageKbps());
    givesUp(8);
  }

  @Test
  void aServerWithoutTheSegments() {
    assertNotNull(simulate(90).simulation());
    givesUp(8);
  }

  @Test
  void oneAtATime() {
    simulate(http(NetworkPolicy.permissive(), Duration.ofSeconds(5)), 1, server.base(), 90);
    givesUp(1);
  }

  private void givesUp(int jobs) {
    long asked = server.requests().stream().map(TestServer.Request::path).distinct().count();
    assertTrue(asked >= 8 && asked <= 8 + jobs - 1, asked + " segments");
    // the HTTP client repeats a request itself when the server has closed its connection
    assertTrue(server.requests().size() <= 4 * asked, server.requests().size() + " requests for " + asked + " segments");
  }

  @Test
  void someSegmentsAreMissing() {
    for (int i = 0; i < 40; i += 2) {
      server.route("/s" + i + ".ts", ex -> answer(ex, 200, "250000"));
    }
    assertEquals("The size of 20 segments is not known, so the simulation takes it from the declared bandwidth.", unknown(simulate(40)));
    assertEquals(40, server.requests().stream().map(TestServer.Request::path).distinct().count());
  }

  /** A server that hangs costs one round of timeouts, not one for each of 90 segments. */
  @Test
  void aServerThatHangs() {
    segments(90, server.hang());
    long start = System.nanoTime();
    AnalysisReport r = simulate(http(NetworkPolicy.permissive(), Duration.ofMillis(400)), 8, server.base(), 90);
    long millis = (System.nanoTime() - start) / 1_000_000;
    assertTrue(millis < TimeLimit.millis(5000), millis + " ms");
    assertNotNull(r.simulation());
    givesUp(8);
  }

  @Test
  void asksForSeveralAtATime() {
    AtomicInteger now = new AtomicInteger();
    AtomicInteger most = new AtomicInteger();
    segments(40, ex -> {
      most.accumulateAndGet(now.incrementAndGet(), Math::max);
      try {
        Thread.sleep(30);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      now.decrementAndGet();
      answer(ex, 200, "250000");
    });
    assertEquals("", unknown(simulate(40)));
    assertTrue(most.get() > 1 && most.get() <= 8, most + " at a time");
  }

  @Test
  void redirects() {
    segments(5, ex -> TestServer.redirect(302, "/there" + ex.getRequestURI().getPath()).handle(ex));
    for (int i = 0; i < 5; i++) {
      server.route("/there/s" + i + ".ts", ex -> answer(ex, 200, "250000"));
    }
    assertEquals("", unknown(simulate(5)));
    assertEquals(10, server.requests().size());
    assertTrue(server.requests().stream().allMatch(q -> q.method().equals("HEAD")));
  }

  /** With the proxy, a request to any address would arrive at the test server. */
  @Test
  void privateAddressesAreNotAsked() {
    server.route("/s0.ts", ex -> answer(ex, 200, "250000"));
    try (Detour detour = new Detour(server)) {
      for (String host : List.of("127.0.0.1:" + server.port(), "10.0.0.1", "192.168.1.1", "169.254.169.254", "[::1]")) {
        AnalysisReport r = simulate(http(NetworkPolicy.publicOnly(), Duration.ofSeconds(2)), 8, "http://" + host, 20);
        assertEquals("The size of 20 segments is not known, so the simulation takes it from the declared bandwidth.", unknown(r));
      }
    }
    assertEquals(List.of(), server.requests());
  }

  @Test
  void localFilesOfARemotePlaylistAreNotAsked() {
    AnalysisReport r = simulate(http(NetworkPolicy.permissive(), Duration.ofSeconds(2)), 8, "file:///etc", 20);
    assertTrue(unknown(r).contains("20 segments"));
  }

  @Test
  void nothingToPlay() {
    MapFetcher net = new MapFetcher();
    AnalysisReport r = new Simulator(net, 8, null).simulate(Reports.report(), List.of(new Document(URI.create("http://example.com/m.m3u8"),
        lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=2000000", "a.m3u8"))), NETWORKS);
    assertNull(r.simulation());
    assertTrue(r.notes().contains("Nothing to play: no playlist with segments and a BANDWIDTH could be loaded."), r.notes().toString());
    assertEquals(List.of(), net.calls());
  }
}
