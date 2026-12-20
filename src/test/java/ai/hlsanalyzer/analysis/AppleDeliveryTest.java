package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.AppleStream.options;
import static ai.hlsanalyzer.testutil.AppleStream.problems;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.HttpFetcher;
import ai.hlsanalyzer.fetch.NetworkPolicy;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.AppleStream;
import ai.hlsanalyzer.testutil.Detour;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.testutil.TestServer.Handler;
import ai.hlsanalyzer.validate.Finding;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** How the server delivers a stream: compression, redirects and content types. */
@Timeout(60)
class AppleDeliveryTest {

  private static final String M3U8 = MapFetcher.M3U8;

  private final AppleStream stream = new AppleStream();
  private TestServer server;

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
    stream.file("master.m3u8", stream.text("master.m3u8") + "#" + "x".repeat(1500) + "\n"); // large enough to be worth compressing
    stream.files().forEach((name, text) -> server.route("/v/" + name, compressed(text)));
    server.route("/v/main.ts", TestServer.bytes("video/mp2t", new byte[10_000_000], true)).route("/v/subs.vtt", TestServer.text(200, "text/vtt",
        "WEBVTT\n\n"));
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private static byte[] gzip(String text) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
      gz.write(text.getBytes(StandardCharsets.UTF_8));
    }
    return out.toByteArray();
  }

  /** Like most servers: gzip for those who ask for it. */
  private static Handler compressed(String text) {
    return ex -> {
      String accepted = ex.getRequestHeaders().getFirst("Accept-Encoding");
      if (accepted == null || !accepted.contains("gzip")) {
        TestServer.send(ex, 200, M3U8, text.getBytes(StandardCharsets.UTF_8));
        return;
      }
      ex.getResponseHeaders().set("Content-Encoding", "gzip");
      TestServer.send(ex, 200, M3U8, gzip(text));
    };
  }

  private static HttpFetcher fetcher(NetworkPolicy policy) {
    return new HttpFetcher(Duration.ofSeconds(5), "test", false, policy);
  }

  private List<Finding> analyze(String name, AnalysisOptions options) throws Exception {
    HttpFetcher net = fetcher(NetworkPolicy.permissive());
    return new Analyzer(net, new SegmentChecker(net, null), options, null).analyze(server.uri("/v/" + name)).findings();
  }

  private List<Finding> apple(String name, int segments) throws Exception {
    return AppleStream.apple(analyze(name, options(segments)));
  }

  private List<String> askedForGzip() {
    return server.requests().stream().filter(r -> "gzip".equals(r.header("Accept-Encoding"))).map(TestServer.Request::path).toList();
  }

  // ---------------------------------------------------------------- compression

  @Test
  void aCorrectStreamOnACorrectServer() throws Exception {
    assertEquals(List.of(), problems(apple("master.m3u8", 2)));
    assertEquals(List.of("/v/master.m3u8"), askedForGzip(), "one more request, for the largest playlist");
    assertEquals(2, server.requests("/v/master.m3u8").size());
  }

  @Test
  void withoutTheProfileEveryPlaylistIsRequestedOnce() throws Exception {
    assertEquals(List.of(), problems(analyze("master.m3u8", new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0))));
    assertEquals(List.of(), askedForGzip());
    assertEquals(stream.files().size(), server.requests().size());
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"'' | ERROR", "identity | ERROR", "br | ERROR", "gzip | ''", "GZIP | ''", "x-gzip | ''"})
  void whatTheServerAnswers(String encoding, String expected) throws Exception {
    byte[] body = stream.text("master.m3u8").getBytes(StandardCharsets.UTF_8);
    server.route("/v/master.m3u8", TestServer.sequence(TestServer.text(200, M3U8, stream.text("master.m3u8")), ex -> {
      if (encoding != null && !encoding.isEmpty()) {
        ex.getResponseHeaders().set("Content-Encoding", encoding);
      }
      TestServer.send(ex, 200, M3U8, body);
    }));
    List<Finding> f = apple("master.m3u8", 0);
    assertEquals(expected == null || expected.isEmpty() ? List.of() : List.of("ERROR APPLE_PLAYLIST_NOT_COMPRESSED"), problems(f));
    f.forEach(x -> assertEquals(server.uri("/v/master.m3u8").toString(), x.source()));
  }

  /** An error says nothing about compression. */
  @ParameterizedTest
  @ValueSource(ints = {304, 403, 404, 500, 503})
  void aSecondAnswerWithAnError(int status) throws Exception {
    server.route("/v/master.m3u8", TestServer.sequence(TestServer.text(200, M3U8, stream.text("master.m3u8")), ex -> TestServer.send(ex, status,
        null, new byte[0])));
    assertEquals(List.of(), problems(apple("master.m3u8", 0)));
    assertEquals(2, server.requests("/v/master.m3u8").size());
  }

  @Test
  void aSecondRequestWithoutAnAnswer() throws Exception {
    server.route("/v/master.m3u8", TestServer.sequence(TestServer.text(200, M3U8, stream.text("master.m3u8")), server.hang()));
    HttpFetcher net = new HttpFetcher(Duration.ofMillis(700), "test", false, NetworkPolicy.permissive());
    assertEquals(List.of(), problems(new Analyzer(net, new SegmentChecker(net, null), options(0), null).analyze(server.uri("/v/master.m3u8"))
        .findings()));
  }

  @ParameterizedTest
  @CsvSource({"1399, 0", "1400, 1"})
  void smallPlaylistsAreNotRequestedAgain(int size, int again) throws Exception {
    String vod = stream.text("540.m3u8");
    String padded = vod + "#" + "x".repeat(size - vod.length() - 2) + "\n";
    assertEquals(size, padded.length());
    server.route("/v/540.m3u8", TestServer.text(200, M3U8, padded));
    assertEquals(again == 0 ? List.of() : List.of("ERROR APPLE_PLAYLIST_NOT_COMPRESSED"), problems(apple("540.m3u8", 0)));
    assertEquals(1 + again, server.requests().size());
  }

  /** The input is public and answers the second request with a redirect to a private address. */
  @ParameterizedTest
  @ValueSource(strings = {"http://127.0.0.1:PORT/secret", "http://10.0.0.5/secret", "http://169.254.169.254/secret", "file:///etc/hosts"})
  void theExtraRequestStaysOutOfThePrivateNetwork(String target) throws Exception {
    String playlist = stream.text("540.m3u8") + "#" + "x".repeat(2000) + "\n";
    server.route("/v/540.m3u8", TestServer.sequence(TestServer.text(200, M3U8, playlist), TestServer.redirect(302, target.replace("PORT", ""
        + server.port())))).route("/secret", TestServer.text(200, "text/plain", "secret"));
    URI input = URI.create("http://8.8.8.8/v/540.m3u8"); // never contacted: the test server plays the proxy
    try (Detour all = new Detour(server)) {
      HttpFetcher net = fetcher(NetworkPolicy.forInput(input));
      assertEquals(List.of(), problems(new Analyzer(net, new SegmentChecker(net, null), options(0), null).analyze(input).findings()));
    }
    assertEquals(2, server.requests("/v/540.m3u8").size(), "the second request was sent");
    assertEquals(List.of(), server.requests("/secret"));
  }

  // ---------------------------------------------------------------- redirects

  @Test
  void aRedirectedPlaylist() throws Exception {
    server.route("/v/540.m3u8", TestServer.redirect(302, "/edge/540.m3u8")).playlist("/edge/540.m3u8", stream.text("540.m3u8"));
    List<Finding> f = apple("master.m3u8", 0);
    assertEquals(List.of("ERROR APPLE_REDIRECT"), problems(f));
    assertTrue(f.get(0).message().startsWith("The server redirected 1 of 9 playlist requests."), f.get(0).message());
    assertEquals(server.uri("/edge/540.m3u8").toString(), f.get(0).source());
  }

  @Test
  void redirectedSegments() throws Exception {
    server.route("/v/main.ts", TestServer.redirect(307, "/edge/main.ts")).route("/edge/main.ts", TestServer.bytes("video/mp2t", new byte[10_000_000],
        true));
    List<Finding> f = apple("master.m3u8", 2);
    assertEquals(List.of("ERROR APPLE_REDIRECT"), problems(f));
    assertTrue(f.get(0).message().startsWith("The server redirected 10 of 11 segment requests."), f.get(0).message());
    assertEquals(server.uri("/v/main.ts").toString(), f.get(0).source());
  }

  @Test
  void theReportSaysWhereASegmentCameFrom() throws Exception {
    server.route("/v/main.ts", TestServer.redirect(302, "/edge/main.ts")).route("/edge/main.ts", TestServer.bytes("video/mp2t", new byte[10_000_000],
        true));
    HttpFetcher net = fetcher(NetworkPolicy.permissive());
    AnalysisReport r = new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1), null)
        .analyze(server.uri("/v/540.m3u8"));
    assertEquals(server.uri("/edge/main.ts").toString(), r.playlists().get(0).segments().get(0).redirectedTo());
    assertEquals("video/mp2t", r.playlists().get(0).segments().get(0).contentType());
    server.route("/v/main.ts", TestServer.bytes("video/mp2t", new byte[10_000_000], true));
    r = new Analyzer(net, new SegmentChecker(net, null), AnalysisOptions.defaults(), null).analyze(server.uri("/v/540.m3u8"));
    assertNull(r.playlists().get(0).segments().get(0).redirectedTo());
  }

  // ---------------------------------------------------------------- content types

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"application/vnd.apple.mpegurl | ''", "Application/VND.apple.mpegURL; charset=utf-8 | ''", "audio/mpegurl | ''",
      "application/x-mpegURL | application/x-mpegurl", "audio/x-mpegurl | audio/x-mpegurl", "text/plain | text/plain", "'' | none"})
  void typesOfPlaylists(String type, String wrong) throws Exception {
    server.route("/v/540.m3u8", TestServer.text(200, type == null || type.isEmpty() ? null : type, stream.text("540.m3u8")));
    List<Finding> f = apple("master.m3u8", 0);
    assertEquals(wrong == null || wrong.isEmpty() ? List.of() : List.of("WARNING APPLE_CONTENT_TYPE"), problems(f));
    f.forEach(x -> assertTrue(x.message().startsWith("1 of 9 playlists came with") && x.message().endsWith(": " + wrong + "."), x.message()));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"video/mp2t | ''", "VIDEO/MP2T | ''", "video/iso.segment | ''", "video/mp4 | ''", "audio/aac | ''",
      "application/mp4 | ''", "application/octet-stream | application/octet-stream", "binary/octet-stream | binary/octet-stream",
      "text/html;charset=utf-8 | text/html", "'' | none"})
  void typesOfSegments(String type, String wrong) throws Exception {
    server.route("/v/main.ts", TestServer.bytes(type == null || type.isEmpty() ? null : type, new byte[10_000_000], true));
    List<Finding> f = apple("540.m3u8", 2);
    assertEquals(wrong == null || wrong.isEmpty() ? List.of() : List.of("WARNING APPLE_CONTENT_TYPE"), problems(f));
    f.forEach(x -> assertTrue(x.message().startsWith("2 of 2 segments came with") && x.message().endsWith(": " + wrong + "."), x.message()));
  }

  @Test
  void theTypeOfAnErrorPageDoesNotCount() throws Exception {
    server.route("/v/main.ts", TestServer.text(404, "text/html", "<html></html>"));
    List<Finding> all = analyze("540.m3u8", options(1));
    assertEquals(List.of(), problems(all));
    assertEquals(1, Fixtures.withCode(all, "SEGMENT_UNREACHABLE").size());
  }
}
