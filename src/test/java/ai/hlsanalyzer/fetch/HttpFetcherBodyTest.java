package ai.hlsanalyzer.fetch;

import static ai.hlsanalyzer.testutil.RawServer.head;
import static ai.hlsanalyzer.testutil.RawServer.part;
import static ai.hlsanalyzer.testutil.RawServer.write;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.RawServer;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The time limit of a response body, which starts where the one of the request ends: after the headers. */
@Timeout(30)
class HttpFetcherBodyTest {

  private static final long MAX = 16L * 1024 * 1024;

  private static HttpFetcher fetcher(int timeoutMs) {
    return new HttpFetcher(Duration.ofMillis(timeoutMs), "hls-analyzer-test/1.0", false);
  }

  private static long msSince(long start) {
    return (System.nanoTime() - start) / 1_000_000;
  }

  @ParameterizedTest
  @CsvSource({"true, ''", "true, #EXTM3U", "false, ''", "false, #EXTM3U"})
  void aBodyThatStopsArrivingTimesOut(boolean chunked, String sent) throws Exception {
    try (RawServer server = RawServer.start(out -> {
      write(out, head(chunked ? -1 : 1000));
      if (!sent.isEmpty()) {
        write(out, part(chunked, sent));
      }
    })) {
      long start = System.nanoTime();
      FetchException e = assertThrows(FetchException.class, () -> fetcher(300).get(server.uri("/a.m3u8")));
      long ms = msSince(start);
      assertTrue(e.getMessage().startsWith("timed out: the server stopped sending"), e.getMessage());
      assertEquals(server.uri("/a.m3u8"), e.uri());
      assertTrue(ms >= 300 && ms < TimeLimit.millis(2000), ms + " ms");
      assertTrue(server.closedByClient(1), "the connection is still open");
    }
  }

  @Test
  void theMessageHasTheTimeout() throws Exception {
    try (RawServer server = RawServer.start(out -> write(out, head(10)))) {
      FetchException e = assertThrows(FetchException.class, () -> fetcher(1000).get(server.uri("/a.m3u8")));
      assertEquals("timed out: the server stopped sending for 1s", e.getMessage());
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aSlowBodyMayTakeLongerThanTheTimeout(boolean chunked) throws Exception {
    try (RawServer server = RawServer.start(out -> {
      write(out, head(chunked ? -1 : 100));
      for (int i = 0; i < 10; i++) {
        Thread.sleep(80);
        write(out, part(chunked, "0123456789"));
      }
      write(out, chunked ? "0\r\n\r\n" : "");
    })) {
      Response r = fetcher(400).get(server.uri("/slow.ts"));
      assertEquals("0123456789".repeat(10), r.text());
      assertFalse(r.truncated());
      assertTrue(r.elapsedMs() >= 800, r.elapsedMs() + " ms");
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aBodyThatDripsForeverEndsAfterTenTimeouts(boolean chunked) throws Exception {
    try (RawServer server = RawServer.start(out -> {
      write(out, head(chunked ? -1 : 1_000_000));
      while (true) {
        write(out, part(chunked, "x"));
        Thread.sleep(20);
      }
    })) {
      long start = System.nanoTime();
      FetchException e = assertThrows(FetchException.class, () -> fetcher(500).get(server.uri("/drip.ts")));
      long ms = msSince(start);
      assertEquals("timed out: the response took longer than 5s", e.getMessage());
      assertTrue(ms >= 5000 && ms < TimeLimit.millis(8000), ms + " ms");
      assertTrue(server.closedByClient(1), "the connection is still open");
    }
  }

  @Test
  void theLimitOnTheSizeEndsAnEndlessBodyAtOnce() throws Exception {
    try (RawServer server = RawServer.start(out -> {
      write(out, head(-1));
      write(out, part(true, "x".repeat(500)));
    })) {
      long start = System.nanoTime();
      Response r = fetcher(5000).get(server.uri("/live.aac"), null, 100);
      assertEquals(100, r.body().length);
      assertTrue(r.truncated());
      assertTrue(msSince(start) < TimeLimit.millis(3000), "it waited for the rest");
      assertTrue(server.closedByClient(1), "the connection is still open");
    }
  }

  /** Only the Location counts, so a rest that never comes must not hold anything up. */
  @Test
  void theBodyOfARedirectIsNotWaitedFor() throws Exception {
    try (TestServer target = TestServer.start().playlist("/a.m3u8", "#EXTM3U\n");
        RawServer server = RawServer.start(out -> write(out, "HTTP/1.1 302 Found\r\nLocation: "
            + target.uri("/a.m3u8") + "\r\nContent-Length: 1000\r\n\r\nmoved"))) {
      assertEquals("#EXTM3U\n", fetcher(2000).get(server.uri("/r")).text());
      assertTrue(server.closedByClient(1), "the connection is still open");
    }
  }

  @Test
  void aBodyThatEndsEarlyIsAnErrorButNoTimeout() throws Exception {
    try (RawServer server = RawServer.start(out -> {
      write(out, head(1000) + "#EXTM3U");
      out.close();
    })) {
      FetchException e = assertThrows(FetchException.class, () -> fetcher(2000).get(server.uri("/a.m3u8")));
      assertFalse(e.getMessage().contains("timed out"), e.getMessage());
    }
  }

  @Test
  void manyStalledBodiesLeaveNoConnectionsOrTimersBehind() throws Exception {
    int n = 20;
    try (RawServer server = RawServer.start(out -> write(out, head(-1)));
        TestServer good = TestServer.start().playlist("/a.m3u8", "#EXTM3U\n")) {
      HttpFetcher fetcher = fetcher(300);
      long start = System.nanoTime();
      List<Thread> threads = IntStream.range(0, n).mapToObj(i -> new Thread(
          () -> assertThrows(FetchException.class, () -> fetcher.get(server.uri("/" + i))))).toList();
      threads.forEach(Thread::start);
      assertEquals("#EXTM3U\n", fetcher.get(good.uri("/a.m3u8")).text(), "others are not held up");
      for (Thread t : threads) {
        t.join();
      }
      assertTrue(msSince(start) < TimeLimit.millis(3000), msSince(start) + " ms: they waited for each other");
      assertTrue(server.closedByClient(n), "connections are still open");
      assertEquals(n, server.heads().size(), "a stalled request isn't sent again");
      assertEquals(1, Thread.getAllStackTraces().keySet().stream()
          .filter(t -> t.getName().equals("hls-analyzer-body-timeout")).count());
      assertEquals("#EXTM3U\n", fetcher.get(good.uri("/a.m3u8")).text(), "the fetcher still works");
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aLargeBodyArrivesWhole(boolean chunked) throws Exception {
    byte[] body = new byte[5_000_000];
    new java.util.Random(1).nextBytes(body);
    try (TestServer server = TestServer.start().route("/s.ts", ex -> {
      ex.sendResponseHeaders(200, chunked ? 0 : body.length);
      ex.getResponseBody().write(body);
    })) {
      Response r = fetcher(1000).get(server.uri("/s.ts"), null, MAX);
      assertArrayEquals(body, r.body());
      assertFalse(r.truncated());
    }
  }
}
