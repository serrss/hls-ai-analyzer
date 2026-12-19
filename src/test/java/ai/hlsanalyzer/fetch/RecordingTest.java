package ai.hlsanalyzer.fetch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Har;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RecordingTest {

  private static final String BASE = "https://cdn.example.com/live/";

  private static Recording read(String json) throws IOException {
    return Recording.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
  }

  private static Recording read(Har har) throws IOException {
    return read(har.toString());
  }

  private static URI uri(String name) {
    return URI.create(BASE + name);
  }

  private static byte[] bytes(int length, int value) {
    byte[] b = new byte[length];
    java.util.Arrays.fill(b, (byte) value);
    return b;
  }

  // ---------------------------------------------------------------- addresses

  @ParameterizedTest
  @CsvSource({
      "https://CDN.Example.com:443/a.m3u8, https://cdn.example.com/a.m3u8",
      "http://cdn.example.com:80/a, http://cdn.example.com/a",
      "https://cdn.example.com:8443/a, https://cdn.example.com:8443/a",
      "https://cdn.example.com, https://cdn.example.com/",
      "https://cdn.example.com/a?, https://cdn.example.com/a",
      "https://cdn.example.com/a#t=10, https://cdn.example.com/a",
      "https://cdn.example.com/a?_HLS_msn=3&_HLS_part=1, https://cdn.example.com/a",
      "https://cdn.example.com/a?x=1&_HLS_msn=3&y=2, https://cdn.example.com/a?x=1&y=2",
      "https://cdn.example.com/A?X=_HLS_msn, https://cdn.example.com/A?X=_HLS_msn"})
  void theSameResourceHasTheSameKey(String uri, String key) {
    assertEquals(key, Recording.key(URI.create(uri)));
  }

  @Test
  void whatCannotBelongToAStreamIsLeftOut() throws Exception {
    Har har = new Har().playlist("blob:https://www.example.com/1", "#EXTM3U").playlist("data:,x", "#EXTM3U").playlist("/a.m3u8", "#EXTM3U")
        .playlist("ftp://cdn.example.com/a.m3u8", "#EXTM3U").playlist("", "#EXTM3U").failed(BASE + "cancelled.ts", 0)
        .failed(BASE + "cancelled.ts", 0).error("net::ERR_ABORTED");
    for (String method : List.of("OPTIONS", "HEAD", "POST")) {
      ((ObjectNode) har.playlist(BASE + "a.m3u8", "#EXTM3U").last().get("request")).put("method", method);
    }
    assertEquals(List.of(), read(har).exchanges());
    assertThrows(NotRecordedException.class, () -> read(har).get(uri("a.m3u8")));
    assertFalse(read(har).has(uri("a.m3u8"), null));
  }

  // ---------------------------------------------------------------- content

  @Test
  void bodies() throws Exception {
    String playlist = "#EXTM3U\n#EXTINF:6,é\ns.ts\n";
    Har har = new Har().playlist(BASE + "text", "#EXTM3U", "#EXTINF:6,é", "s.ts").playlist(BASE + "base64", "")
        .playlist(BASE + "bom", "\uFEFF#EXTM3U").media(BASE + "binary", bytes(5, 0x80), 1).loaded(BASE + "left-out", 1);
    Recording r = read(har);
    assertEquals(playlist, r.get(uri("text")).text());
    assertEquals(List.of(true, false, true, false, false), r.exchanges().stream().map(Recording.Exchange::isPlaylist).toList());
    assertArrayEquals(bytes(5, 0x80), r.get(uri("binary")).body());
    assertThrows(NotRecordedException.class, () -> r.get(uri("left-out")));
    assertTrue(r.exchanges(uri("left-out")).get(0).response().ok(), "the player did get it");

    Har encoded = new Har().playlist(BASE + "base64", "");
    encoded.content().put("encoding", "base64").put("text", Base64.getEncoder().encodeToString(playlist.getBytes(StandardCharsets.UTF_8)));
    assertEquals(playlist, read(encoded).get(uri("base64")).text());
    assertTrue(read(encoded).exchanges().get(0).isPlaylist());
  }

  @Test
  void mediaThatWasDamagedIsNotUsed() throws Exception {
    Har har = new Har().playlist(BASE + "as-text.ts", "G@\uFFFD\u0010").type("video/mp2t").media(BASE + "not-base64.ts", new byte[3], 1);
    har.content().put("text", "A");
    Recording r = read(har);
    assertFalse(r.has(uri("as-text.ts"), null));
    assertFalse(r.has(uri("not-base64.ts"), null));
    assertEquals(2, r.exchanges().size());
  }

  @Test
  void aLimitCutsTheAnswer() throws Exception {
    Response r = read(new Har().media(BASE + "s.ts", bytes(100, 1), 1)).get(uri("s.ts"), null, 10);
    assertEquals(10, r.body().length);
    assertTrue(r.truncated());
  }

  @Test
  void headersAndTimes() throws Exception {
    Har har = new Har().playlist(BASE + "a.m3u8", "#EXTM3U").requestHeader("range", "bytes=0-");
    ((ObjectNode) har.response().get("headers").get(0)).put("name", "content-TYPE");
    Recording.Exchange e = read(har).exchanges().get(0);
    assertEquals("application/vnd.apple.mpegurl", e.response().contentType());
    assertEquals("application/vnd.apple.mpegurl", e.response().header("Content-Type"));
    assertEquals("bytes=0-", e.range());
    assertEquals(50, e.response().elapsedMs(), "without the 500 ms in the queue of the browser");
    har.last().remove("timings");
    assertEquals(550, read(har).exchanges().get(0).response().elapsedMs());
    har.last().remove("time");
    assertEquals(0, read(har).exchanges().get(0).response().elapsedMs());
    har.response().remove("headers");
    assertEquals("application/vnd.apple.mpegurl", read(har).exchanges().get(0).response().contentType(), "from content.mimeType");
  }

  // ---------------------------------------------------------------- answers

  @Test
  void theFirstUsableAnswerCounts() throws Exception {
    Recording r = read(new Har().failed(BASE + "a.m3u8", 503).loaded(BASE + "a.m3u8", 1).playlist(BASE + "a.m3u8", "#EXTM3U", "#1")
        .playlist(BASE + "a.m3u8", "#EXTM3U", "#2"));
    assertEquals("#EXTM3U\n#1\n", r.get(uri("a.m3u8")).text());
    assertEquals(4, r.exchanges(uri("a.m3u8")).size());
  }

  @Test
  void failures() throws Exception {
    Recording r = read(new Har().failed(BASE + "a.ts", 404).failed(BASE + "b.ts", 0).error("net::ERR_TIMED_OUT"));
    assertEquals(404, r.get(uri("a.ts")).status());
    assertFalse(r.has(uri("a.ts"), null));
    FetchException e = assertThrows(FetchException.class, () -> r.get(uri("b.ts")));
    assertFalse(e instanceof NotRecordedException);
    assertEquals("no answer, net::ERR_TIMED_OUT", e.getMessage());
    assertTrue(r.exchanges().stream().allMatch(Recording.Exchange::failed));
  }

  @Test
  void ranges() throws Exception {
    Recording r = read(new Har().media(BASE + "v.mp4", bytes(100, 1), 1).status(206).requestHeader("Range", "bytes=0-99")
        .media(BASE + "v.mp4", bytes(50, 2), 1).status(206).requestHeader("Range", "bytes=100-149")
        .media(BASE + "whole.ts", bytes(10, 3), 1).status(206).requestHeader("Range", "bytes=0-"));
    assertArrayEquals(bytes(50, 2), r.get(uri("v.mp4"), "bytes=100-149", 1000).body());
    assertTrue(r.has(uri("v.mp4"), "bytes=0-99"));
    assertFalse(r.has(uri("v.mp4"), "bytes=0-149"));
    assertFalse(r.has(uri("v.mp4"), null), "only parts of it were recorded");
    assertArrayEquals(bytes(10, 3), r.get(uri("whole.ts")).body());
  }

  @Test
  void redirects() throws Exception {
    Har har = new Har().redirect(BASE + "a.m3u8", "b.m3u8").redirect(BASE + "b.m3u8", "https://edge.example.com/c.m3u8")
        .playlist("https://edge.example.com/c.m3u8", "#EXTM3U", "#1").at(10).redirect(BASE + "a.m3u8", "https://edge.example.com/c.m3u8")
        .playlist("https://edge.example.com/c.m3u8", "#EXTM3U", "#2");
    har.response().remove("redirectURL");
    List<Recording.Exchange> loads = read(har).exchanges(uri("a.m3u8"));
    assertEquals(List.of("#EXTM3U\n#1\n", "#EXTM3U\n#2\n"), loads.stream().map(e -> e.response().text()).toList());
    assertEquals(uri("a.m3u8"), loads.get(0).response().requested());
    assertEquals("https://edge.example.com/c.m3u8", loads.get(0).response().finalUri().toString());
    assertEquals(Har.START, loads.get(0).at(), "the time of the first request");
  }

  @Test
  void aRedirectWithoutWhatFollowed() throws Exception {
    Recording r = read(new Har().redirect(BASE + "a.ts", BASE + "b.ts").redirect(BASE + "x", BASE + "y").redirect(BASE + "y", BASE + "x"));
    assertThrows(NotRecordedException.class, () -> r.get(uri("a.ts")));
    assertThrows(NotRecordedException.class, () -> r.get(uri("x")));
  }

  // ---------------------------------------------------------------- time

  @Test
  void entriesAreSortedByTime() throws Exception {
    Recording r = read(new Har().at(20).loaded(BASE + "c", 1).at(5).loaded(BASE + "a", 1).at(10).loaded(BASE + "b", 1));
    assertEquals(List.of("a", "b", "c"), r.exchanges().stream().map(e -> e.uri().getPath().substring(6)).toList());
    assertEquals(Har.START.plusSeconds(5), r.now());
  }

  @Test
  void datesWithAnOffset() throws Exception {
    Har har = new Har().loaded(BASE + "a", 1);
    har.last().put("startedDateTime", "2026-01-01T14:00:00.123+02:00");
    assertEquals(Har.START.plusMillis(123), read(har).exchanges().get(0).at());
  }

  // ---------------------------------------------------------------- the file

  @Test
  void entriesAfterOtherThings() throws Exception {
    String entries = new Har().loaded(BASE + "a", 1).toString().replaceFirst("^\\{\"log\":\\{", "");
    assertEquals(1, read("{\"x\":[{\"log\":1}],\"log\":{\"pages\":{\"entries\":[1]}," + entries).exchanges().size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "null", "{\"log\":null}", "{\"log\":{\"entries\":null}}", "{\"entries\":[]}"})
  void otherJson(String json) {
    assertEquals("it has no log.entries, so it is not a HAR file", assertThrows(IOException.class, () -> read(json)).getMessage());
  }

  @Test
  void hostileNestingIsAnOrdinaryError() {
    String deep = "{\"log\":{\"entries\":[{\"request\":" + "[".repeat(100_000) + "]".repeat(100_000) + "}]}}";
    assertThrows(IOException.class, () -> read(deep));
  }

  @Test
  void anEmptyRecording() throws Exception {
    Recording r = read(new Har());
    assertEquals(List.of(), r.exchanges());
    assertEquals(List.of(), r.exchanges(URI.create("urn:x")));
    assertTrue(r.now().isAfter(Har.START.minusSeconds(1)));
    assertNull(read(new Har().loaded(BASE + "a", 1)).exchanges().get(0).error());
  }
}
