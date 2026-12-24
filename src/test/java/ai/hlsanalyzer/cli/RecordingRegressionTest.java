package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Har;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What recordings of real players can look like. Each test stands for a mistake that the analyzer once made. */
class RecordingRegressionTest {

  private static final String BASE = "https://cdn.example.com/live/";
  private static final String[] MASTER = {"#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=3000000,CODECS=\"avc1.4d401f\",RESOLUTION=1280x720",
      "high.m3u8", "#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS=\"avc1.4d401f\",RESOLUTION=640x360", "low.m3u8"};

  @TempDir
  Path dir;

  private record Run(int code, JsonNode report, String err) {
    List<String> codes() {
      List<String> out = new ArrayList<>();
      if (report != null) {
        report.get("findings").forEach(f -> out.add(f.get("code").asText()));
      }
      return out;
    }

    String text(String code) {
      for (JsonNode f : report.get("findings")) {
        if (f.get("code").asText().equals(code)) {
          return f.get("message").asText();
        }
      }
      return "";
    }

    @Override
    public String toString() {
      return "exit " + code + " " + codes() + (report == null ? "" : " " + report.get("url") + " " + report.get("notes")) + " " + err.strip();
    }
  }

  private Run run(Har har, String... args) throws Exception {
    return run(har.write(dir.resolve("session.har")).toString(), Map.of(), args);
  }

  private Run run(String input, Map<String, String> env, String... args) throws Exception {
    Main main = new Main();
    main.env = env;
    main.workingDir = dir;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("--no-ai", "-q", "-f", "json", "--ffprobe", "/nonexistent", input));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString().isBlank() ? null : new ObjectMapper().readTree(out.toString()), err.toString());
  }

  private static void assertHealthy(Run r) {
    assertEquals(List.of(), r.codes(), r::toString);
    assertEquals(0, r.code(), r::toString);
  }

  private static String[] live(int sequence, String prefix, int... numbers) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6", "#EXT-X-MEDIA-SEQUENCE:" + sequence));
    for (int n : numbers) {
      l.addAll(List.of("#EXTINF:6,", prefix + n + ".ts"));
    }
    return l.toArray(String[]::new);
  }

  private static String[] window(int first, String prefix) {
    return live(first, prefix, first, first + 1, first + 2, first + 3);
  }

  private static String[] ended(String... playlist) {
    List<String> l = new ArrayList<>(List.of(playlist));
    l.add("#EXT-X-ENDLIST");
    return l.toArray(String[]::new);
  }

  private static String[] vod(String prefix) {
    return ended(live(0, prefix, 0, 1, 2, 3));
  }

  private static String[] lowLatency(int last, boolean skip) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:9", "#EXT-X-TARGETDURATION:6",
        "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,HOLD-BACK=18,CAN-SKIP-UNTIL=36", "#EXT-X-MEDIA-SEQUENCE:" + (last - 14)));
    if (skip) {
      l.add("#EXT-X-SKIP:SKIPPED-SEGMENTS=9");
    }
    for (int s = last - (skip ? 5 : 14); s <= last; s++) {
      l.addAll(List.of("#EXTINF:6,", "s" + s + ".ts"));
    }
    return l.toArray(String[]::new);
  }

  // ---------------------------------------------------------------- a master playlist that was fetched twice

  @Test
  void masterFetchedTwiceWithNewSessionIds() throws Exception {
    Har har = new Har();
    for (String session : List.of("a", "b")) {
      har.playlist(BASE + "master.m3u8", Arrays.stream(MASTER).map(l -> l.endsWith(".m3u8") ? session + "/" + l : l).toArray(String[]::new));
    }
    har.playlist(BASE + "b/high.m3u8", vod("h")).loaded(BASE + "b/h0.ts", 1).playlist(BASE + "b/low.m3u8", vod("l")).loaded(BASE + "b/l1.ts", 1)
        .loaded(BASE + "b/l2.ts", 1);
    Run r = run(har);
    assertEquals(BASE + "master.m3u8", r.report().get("url").asText(), r::toString);
    assertFalse(r.toString().contains("other stream"), r::toString);
  }

  // ---------------------------------------------------------------- exit code 4

  @Test
  void relativeFileUri() throws Exception {
    new Har().playlist(BASE + "i.m3u8", vod("s")).write(dir.resolve("session.har"));
    Run r = run("file:session.har", Map.of());
    assertNotEquals(4, r.code(), r::toString);
  }

  @Test
  void relativeFileUriOfAPlaylist() throws Exception {
    Run r = run("file:index.m3u8", Map.of()); // not a recording at all; HttpFetcher has a message for it
    assertEquals(3, r.code(), r::toString);
  }

  @Test
  void fileUriWithAHostOrAQuery() throws Exception {
    Path file = new Har().playlist(BASE + "i.m3u8", vod("s")).write(dir.resolve("session.har"));
    for (String input : List.of("file://localhost" + file, "file://" + file + "?x=1")) {
      Run r = run(input, Map.of());
      assertNotEquals(4, r.code(), r::toString);
    }
  }

  // ---------------------------------------------------------------- requests that broke off after the headers

  @Test
  void cancelledSegmentWithStatus200() throws Exception {
    Har har = new Har().playlist(BASE + "i.m3u8", vod("s")).loaded(BASE + "s0.ts", 1).error("net::ERR_ABORTED");
    har.content().put("size", 0);
    assertHealthy(run(har));
  }

  @Test
  void cancelledReloadWithHalfAPlaylist() throws Exception {
    assertHealthy(run(new Har().playlist(BASE + "i.m3u8", window(10, "s")).at(6).playlist(BASE + "i.m3u8", live(11, "s", 11)).error("net::ERR_ABORTED")
        .at(7).playlist(BASE + "i.m3u8", window(11, "s"))));
  }

  @Test
  void brokenOffAnswersAndRedirectLoops() throws Exception {
    for (String error : List.of("net::ERR_CONNECTION_RESET", "net::ERR_CONTENT_LENGTH_MISMATCH", "net::ERR_INCOMPLETE_CHUNKED_ENCODING")) {
      Run r = run(new Har().playlist(BASE + "i.m3u8", vod("s")).loaded(BASE + "s0.ts", 1).error(error).loaded(BASE + "s0.ts", 1).error(error));
      assertTrue(r.codes().contains("RECORDED_REQUEST_FAILED"), () -> error + ": " + r);
    }
    Run loop = run(new Har().playlist(BASE + "i.m3u8", vod("s")).redirect(BASE + "s0.ts", BASE + "s0.ts").error("net::ERR_TOO_MANY_REDIRECTS"));
    assertTrue(loop.codes().contains("RECORDED_REQUEST_FAILED"), loop::toString);
  }

  // ---------------------------------------------------------------- 304 Not Modified

  @Test
  void theServerSaysNotModifiedForAMinute() throws Exception {
    Har har = new Har().playlist(BASE + "i.m3u8", window(10, "s"));
    for (int t = 6; t <= 60; t += 6) {
      har.at(t).playlist(BASE + "i.m3u8").status(304);
      har.content().put("size", 0).remove("text");
    }
    Run r = run(har);
    assertEquals(List.of("STREAM_STALLED"), r.codes(), r::toString);
  }

  @Test
  void aReloadedPageGetsEverythingFromTheCache() throws Exception {
    Run r = run(new Har().playlist(BASE + "master.m3u8", MASTER).status(304).playlist(BASE + "high.m3u8", vod("h")).status(304));
    assertEquals(0, r.code(), r::toString);
  }

  // ---------------------------------------------------------------- web pages where HLS belongs

  @Test
  void aVariantThatIsAWebPage() throws Exception {
    Run r = run(new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", vod("h")).playlist(BASE + "low.m3u8", "<html>Sign in</html>")
        .type("text/html"));
    assertEquals(List.of("NOT_A_PLAYLIST_RESPONSE"), r.codes(), r::toString);
  }

  @Test
  void aPlaylistWithTheTypeOfAWebPage() throws Exception {
    Run r = run(new Har().playlist(BASE + "playlist.php?id=1", vod("s")).type("text/html; charset=UTF-8"));
    assertEquals(List.of("PLAYLIST_CONTENT_TYPE"), r.codes(), r::toString);
  }

  @Test
  void aSegmentThatIsAWebPage() throws Exception {
    Run r = run(new Har().playlist(BASE + "i.m3u8", vod("s")).playlist(BASE + "s0.ts", "<html>Not found</html>").type("text/html"));
    assertEquals(List.of("SEGMENT_NOT_MEDIA"), r.codes(), r::toString);
  }

  // ---------------------------------------------------------------- content that the browser cut or converted

  @Test
  void aSegmentOfWhichTheBrowserKeptOnlyTheStart() throws Exception {
    byte[] key = new byte[16];
    byte[] clear = new byte[188 * 1000];
    for (int i = 0; i < clear.length; i += 188) {
      clear[i] = 0x47;
    }
    Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
    cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
    byte[] segment = cipher.doFinal(clear);
    Har har = new Har().playlist(BASE + "i.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"", "#EXTINF:6,", "s0.ts",
        "#EXT-X-ENDLIST").media(BASE + "k", key, 0.1).media(BASE + "s0.ts", Arrays.copyOf(segment, 16 * 5000), 1);
    har.content().put("size", segment.length);
    Run r = run(har);
    assertFalse(r.codes().contains("DECRYPTION_FAILED"), r::toString);
  }

  @Test
  void aKeyThatWasWrittenAsText() throws Exception {
    byte[] key = new byte[16];
    Arrays.fill(key, (byte) 0xC5);
    Har har = new Har().playlist(BASE + "i.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-KEY:METHOD=AES-128,URI=\"k.txt\"", "#EXTINF:6,", "s0.ts",
        "#EXT-X-ENDLIST").playlist(BASE + "k.txt").type("text/plain");
    har.content().put("size", 16).put("text", new String(key, StandardCharsets.ISO_8859_1));
    Run r = run(har.media(BASE + "s0.ts", new byte[1600], 1));
    assertFalse(r.codes().contains("KEY_WRONG_LENGTH"), r::toString);
  }

  // ---------------------------------------------------------------- variants that were loaded at different times

  @Test
  void theStreamEndsBeforeTheSwitch() throws Exception {
    assertHealthy(run(new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", window(10, "h")).at(7)
        .playlist(BASE + "high.m3u8", window(11, "h")).at(13).playlist(BASE + "low.m3u8", ended(window(12, "l")))));
  }

  @Test
  void aClearAdFirstAndEncryptedContentLater() throws Exception {
    List<String> encrypted = new ArrayList<>(List.of(window(60, "l")));
    encrypted.add(4, "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"");
    assertHealthy(run(new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", window(10, "h")).at(300)
        .playlist(BASE + "low.m3u8", encrypted.toArray(String[]::new))));
  }

  // ---------------------------------------------------------------- a segment that is used more than once (also with --watch)

  @Test
  void theSameFillerSegmentTwice() throws Exception {
    assertHealthy(run(new Har().playlist(BASE + "i.m3u8", live(10, "s", 0, 1, 2, 0, 3)).at(12).playlist(BASE + "i.m3u8", live(12, "s", 2, 0, 3, 4))));
  }

  @Test
  void theSameFillerSegmentAfterAPause() throws Exception {
    assertHealthy(run(new Har().playlist(BASE + "i.m3u8", live(10, "s", 0, 1, 2, 0)).at(600).playlist(BASE + "i.m3u8", live(110, "s", 50, 0, 51, 52))));
  }

  // ---------------------------------------------------------------- redirects, order, doubled requests

  @Test
  void everyReloadIsRedirectedToAnotherToken() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER);
    for (int i = 0; i < 5; i++) {
      String edge = "https://edge.example.com/high.m3u8?token=" + i;
      har.at(6 * i + 1).redirect(BASE + "high.m3u8", edge).at(6 * i + 1.1).playlist(edge, window(10 + i, "h"));
    }
    Run r = run(har);
    assertFalse(r.toString().contains("other stream"), r::toString);
  }

  @Test
  void aBlockedReloadIsAnsweredAfterALaterRequest() throws Exception {
    Har har = new Har().playlist(BASE + "i.m3u8", window(10, "s")).at(1).playlist(BASE + "i.m3u8?_HLS_msn=14", window(11, "s"));
    ((ObjectNode) har.last().put("time", 5010).get("timings")).put("wait", 5000);
    assertHealthy(run(har.at(3).playlist(BASE + "i.m3u8", window(10, "s"))));
  }

  @Test
  void aServiceWorkerDoublesTheOneSlowRequest() throws Exception {
    assertHealthy(run(new Har().playlist(BASE + "i.m3u8", vod("s")).loaded(BASE + "s0.ts", 9).loaded(BASE + "s0.ts", 8.9).loaded(BASE + "s1.ts", 1)));
  }

  // ---------------------------------------------------------------- playlists that fail at first

  @Test
  void aMasterPlaylistThatFailsBeforeItWorks() throws Exception {
    Run r = run(new Har().failed(BASE + "master.m3u8", 500).failed(BASE + "master.m3u8", 500).playlist(BASE + "master.m3u8", MASTER));
    assertNotEquals(List.of(), r.codes(), r::toString);
  }

  @Test
  void aVodPlaylistThatFailsBeforeItWorks() throws Exception {
    Run r = run(new Har().failed(BASE + "i.m3u8", 503).failed(BASE + "i.m3u8", 503).playlist(BASE + "i.m3u8", vod("s")));
    assertNotEquals(List.of(), r.codes(), r::toString);
  }

  // ---------------------------------------------------------------- dates

  @Test
  void oneEntryWithoutADateMakesTokensExpire() throws Exception {
    Har har = new Har().loaded("https://www.example.com/pixel", 1);
    har.last().remove("startedDateTime");
    assertHealthy(run(har.playlist(BASE + "i.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "s0.ts?Signature=x&Key-Pair-Id=K&Expires="
        + Har.START.plusSeconds(3600).getEpochSecond(), "#EXT-X-ENDLIST")));
  }

  @Test
  void aLoadWithoutADate() throws Exception {
    Har har = new Har().playlist(BASE + "i.m3u8", window(10, "s"));
    har.last().remove("startedDateTime");
    assertHealthy(run(har.at(3).playlist(BASE + "i.m3u8", window(10, "s")).at(6).playlist(BASE + "i.m3u8", window(11, "s"))));
  }

  @Test
  void withoutDatesOnlyTheFirstLoadIsChecked() throws Exception {
    Har har = new Har().playlist(BASE + "i.m3u8", window(11, "s"));
    har.last().remove("startedDateTime");
    har.playlist(BASE + "i.m3u8", window(9, "s")).last().remove("startedDateTime");
    Run r = run(har);
    assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED"), r.codes(), r::toString);
  }

  // ---------------------------------------------------------------- delta updates

  @Test
  void deltaUpdatesAreMissingInTheNumberOfReloads() throws Exception {
    Har har = new Har().playlist(BASE + "i.m3u8", lowLatency(25, false));
    for (int s = 26; s < 40; s++) {
      har.at((s - 25) * 6).playlist(BASE + "i.m3u8?_HLS_msn=" + s + "&_HLS_skip=YES", lowLatency(s, true));
    }
    assertEquals("1 of 16 reloads failed.", run(har.failed(BASE + "i.m3u8", 500)).text("PLAYLIST_RELOAD_FAILED"));
  }

  @Test
  void aDeltaUpdateIsTakenForTheWholePlaylist() throws Exception {
    Run r = run(new Har().playlist(BASE + "i.m3u8?_HLS_msn=26&_HLS_skip=YES", lowLatency(26, true)).at(6).playlist(BASE + "i.m3u8", lowLatency(27, false)));
    assertEquals(15, r.report().get("playlists").get(0).get("segmentCount").asInt(), r::toString);
  }

  // ---------------------------------------------------------------- interstitials

  private static String[] withAds(String[] playlist, String... lists) {
    List<String> l = new ArrayList<>(List.of(playlist));
    l.add(4, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z");
    for (String list : lists) {
      l.add(4, "#EXT-X-DATERANGE:ID=\"" + list + "\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T12:00:20Z\",X-ASSET-LIST=\""
          + "https://ads.example.com/" + list + "\"");
    }
    return l.toArray(String[]::new);
  }

  /** The playlist starts one segment later, and so does its date. */
  private static String[] later(String[] playlist) {
    return Stream.of(playlist).map(l -> l.replace("DATE-TIME:2026-01-01T12:00:00Z", "DATE-TIME:2026-01-01T12:00:06Z")).toArray(String[]::new);
  }

  @Test
  void anAdThatIsScheduledDuringTheSession() throws Exception {
    Run r = run(new Har().playlist(BASE + "i.m3u8", withAds(window(10, "s"))).at(6).playlist(BASE + "i.m3u8", later(withAds(window(11, "s"), "a")))
        .failed("https://ads.example.com/a?_HLS_primary_id=1", 500));
    assertEquals(List.of("INTERSTITIAL_UNREACHABLE"), r.codes(), r::toString);
  }

  @Test
  void onlyTheLastThreeAreLookedFor() throws Exception {
    Run r = run(new Har().playlist(BASE + "i.m3u8", withAds(window(10, "s"), "d", "c", "b", "a")).failed("https://ads.example.com/a", 500));
    assertEquals(List.of("INTERSTITIAL_UNREACHABLE"), r.codes(), r::toString);
  }

  // ---------------------------------------------------------------- redirects, order, doubled requests

  @Test
  void aMasterPlaylistThatIsForbidden() throws Exception {
    Run r = run(new Har().failed(BASE + "master.m3u8", 403).failed(BASE + "master.m3u8", 403));
    assertTrue(r.err().contains("403"), r::toString);
  }

  @Test
  void headersFromTheEnvironmentWereNotSent() throws Exception {
    new Har().playlist(BASE + "i.m3u8", vod("s")).write(dir.resolve("s.har"));
    Run r = run("s.har", Map.of("HLS_HEADERS", "Authorization: Bearer x"));
    assertFalse(r.toString().contains("Sent with every request"), r::toString);
  }

  @Test
  void namesThatTheBrowserEncodes() throws Exception {
    Run r = run(new Har().playlist(BASE + "i.m3u8", vod("\u00fc")).failed(BASE + "%C3%BC1.ts", 404));
    assertEquals(List.of("RECORDED_REQUEST_FAILED"), r.codes(), r::toString);
  }

  @Test
  void charactersThatJavaDoesNotAllow() throws Exception {
    for (String url : List.of(BASE + "i.m3u8?ids=1|2", "https://my_cdn.example.com/i.m3u8")) {
      Run r = run(new Har().playlist(url, vod("s")));
      assertFalse(r.err().contains("there is no HLS playlist in the recording"), () -> url + ": " + r);
    }
  }

  @Test
  void variablesOfTheMasterPlaylist() throws Exception {
    Run r = run(new Har().playlist(BASE + "master.m3u8", "#EXTM3U", "#EXT-X-VERSION:8", "#EXT-X-DEFINE:NAME=\"t\",VALUE=\"abc\"",
        "#EXT-X-STREAM-INF:BANDWIDTH=900000", "high.m3u8").playlist(BASE + "high.m3u8", "#EXTM3U", "#EXT-X-VERSION:8", "#EXT-X-DEFINE:IMPORT=\"t\"",
        "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "s0.ts?x={$t}", "#EXT-X-ENDLIST").failed(BASE + "s0.ts?x=abc", 404));
    assertTrue(r.codes().contains("RECORDED_REQUEST_FAILED"), r::toString);
  }

  @Test
  void aCacheBusterInEveryReload() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER);
    for (int i = 0; i < 5; i++) {
      har.at(6 * i + 1).playlist(BASE + "high.m3u8?_=" + i, window(10 + i, "h")).loaded(BASE + "h" + (13 + i) + ".ts", 1);
    }
    Run r = run(har);
    assertEquals(BASE + "master.m3u8", r.report().get("url").asText(), r::toString);
  }

  @Test
  void slowByteRanges() throws Exception {
    Har har = new Har().playlist(BASE + "i.m3u8", "#EXTM3U", "#EXT-X-VERSION:4", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "#EXT-X-BYTERANGE:1000@0", "a.ts",
        "#EXTINF:6,", "#EXT-X-BYTERANGE:1000@1000", "a.ts", "#EXT-X-ENDLIST");
    for (String range : List.of("bytes=0-999", "bytes=1000-1999")) {
      har.loaded(BASE + "a.ts", 20).status(206).requestHeader("Range", range);
    }
    Run r = run(har);
    assertEquals(List.of("RECORDED_SEGMENTS_SLOW"), r.codes(), r::toString);
  }

  @Test
  void redactHidesTheTextOfStream() throws Exception {
    Run r = run(new Har().playlist(BASE + "i.m3u8", vod("s")), "--redact", "--stream", "token=canary");
    assertFalse(r.err().contains("canary"), r::toString);
  }

  @Test
  void redactHidesTheContentOfABrokenFile() throws Exception {
    Files.writeString(dir.resolve("b.har"), "{\"log\":{\"entries\":[{\"request\":{\"headers\":[{\"name\":\"Authorization\",\"value\":canary }]}}]}}");
    Run r = run("b.har", Map.of(), "--redact");
    assertFalse(r.err().contains("canary"), r::toString);
  }

  @Test
  void aPlaylistThatWasRequestedWithARange() throws Exception {
    Run r = run(new Har().playlist(BASE + "i.m3u8", vod("s")).status(206).requestHeader("Range", "bytes=0-99999"));
    assertEquals(0, r.code(), r::toString);
  }

  @Test
  void nullAmongTheEntriesEndsTheRecording() throws Exception {
    Files.writeString(dir.resolve("n.har"), new Har().playlist(BASE + "i.m3u8", vod("s")).toString().replace("\"entries\":[", "\"entries\":[null,"));
    Run r = run("n.har", Map.of());
    assertEquals(0, r.code(), r::toString);
  }

  @Test
  void aDamagedCharacterInATitle() throws Exception {
    Run r = run(new Har().playlist(BASE + "i.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,Caf\uFFFD", "s0.ts", "#EXT-X-ENDLIST"));
    assertEquals(0, r.code(), r::toString);
  }
}
