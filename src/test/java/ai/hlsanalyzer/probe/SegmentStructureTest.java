package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.parse;
import static ai.hlsanalyzer.testutil.Fmp4.fragment;
import static ai.hlsanalyzer.testutil.Fmp4.pictures;
import static ai.hlsanalyzer.testutil.Fmp4.sound;
import static ai.hlsanalyzer.testutil.Fmp4.traf;
import static ai.hlsanalyzer.testutil.Fmp4.video;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.probe.Container.Times;
import ai.hlsanalyzer.testutil.AudioFrames;
import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.Transport;
import ai.hlsanalyzer.validate.Severity;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Which rules apply to a downloaded segment, and when its structure says nothing. */
class SegmentStructureTest {

  private static final String DIR = "http://example.com/live/";
  private static final String MAP = "#EXT-X-MAP:URI=\"init.mp4\"";
  private static final byte[] INIT = Fmp4.init(video(1));
  private static final byte[] CMAF = Fmp4.cmaf("cmfc", video(1));
  private static final byte[] FIRST = fragment(traf(1, 0L, pictures()));
  private static final byte[] SECOND = fragment(traf(1, 9000L, pictures()));

  private final MapFetcher net = new MapFetcher();

  private SegmentStructureTest put(String name, byte[] data) {
    net.ok(DIR + name, data, null);
    return this;
  }

  private SegmentChecker.Result check(String... lines) {
    return check(false, lines);
  }

  private SegmentChecker.Result check(boolean cmaf, String... lines) {
    Playlist p = parse(("#EXTM3U\n#EXT-X-TARGETDURATION:6\n" + String.join("\n", lines)).split("\n"));
    return new SegmentChecker(net, null).requireCmaf(cmaf).check(p, null, 10);
  }

  private static void found(SegmentChecker.Result r, String... codes) {
    assertEquals(List.of(codes), codes(r.findings()), describe(r.findings()));
  }

  // ---------------------------------------------------------------- fMP4

  @Test
  void whatTheReportSays() {
    SegmentChecker.Result r = put("init.mp4", Fmp4.init(video(1), Fmp4.audio(2)))
        .put("a.m4s", DrmMedia.join(fragment(traf(1, 9000L, pictures()), traf(2, 4800L, sound())), fragment(traf(1, 18_000L, pictures()))))
        .check(MAP, "#EXTINF:6,", "a.m4s");
    found(r);
    assertEquals(new Container("fmp4", List.of("iso6"), null, 2, Map.of(1L, new Times("video", "h264", 9000, 27_000L, 90_000),
        2L, new Times("audio", "mp4a", 4800, 9600L, 48_000))), r.segments().get(0).container());
  }

  @Test
  void theInitializationSectionIsCheckedOnce() {
    byte[] old = DrmMedia.join(Fmp4.ftyp("isom"), Fmp4.moov(video(1)));
    SegmentChecker.Result r = put("init.mp4", old).put("a.m4s", FIRST).put("b.m4s", SECOND).check(MAP, "#EXTINF:6,", "a.m4s", "#EXTINF:6,", "b.m4s");
    found(r, "FMP4_BRAND_MISSING");
    assertEquals(DIR + "init.mp4", r.findings().get(0).source());
  }

  @ParameterizedTest
  @ValueSource(strings = {"a.m4s", "a.mp4", "a"})
  void withoutAMap(String name) {
    SegmentChecker.Result r = put(name, FIRST).put("b.m4s", SECOND).check("#EXTINF:6,", name, "#EXTINF:6,", "b.m4s");
    found(r, "FMP4_WITHOUT_MAP");
    assertEquals(Severity.ERROR, r.findings().get(0).severity());
    assertNull(r.segments().get(0).container());
  }

  @Test
  void withoutAMapButCalledTs() {
    SegmentChecker.Result r = put("a.ts", FIRST).check("#EXTINF:6,", "a.ts");
    assertTrue(codes(r.findings()).contains("FMP4_WITHOUT_MAP"), describe(r.findings()));
  }

  /** Then the segments may be all right. */
  @Test
  void aMapThatCannotBeLoaded() {
    found(put("a.m4s", FIRST).check(MAP, "#EXTINF:6,", "a.m4s"), "INIT_SEGMENT_UNREACHABLE");
  }

  /** RFC 8216 §4.3.2.5: the tables of MPEG-TS can be in a file of their own. */
  @Test
  void aMapWithMpegTs() {
    byte[] media = Transport.valid().bytes();
    found(put("init.mp4", Transport.program().bytes()).put("a.ts", Arrays.copyOfRange(media, 2 * 188, media.length)).check(MAP, "#EXTINF:6,", "a.ts"));
  }

  // ---------------------------------------------------------------- CMAF

  @Test
  void cmafOnlyWhenItSaysSo() {
    byte[] late = fragment(traf(1, 0L, Fmp4.delta(Fmp4.predicted())));
    put("init.mp4", INIT).put("a.m4s", late);
    found(check(MAP, "#EXTINF:6,", "a.m4s"));
    SegmentChecker.Result asked = check(true, MAP, "#EXTINF:6,", "a.m4s");
    found(asked, "CMAF_BRAND_MISSING", "CMAF_SEGMENT_NO_KEY_FRAME");
    assertNull(asked.segments().get(0).container().cmaf());
    put("init.mp4", CMAF);
    SegmentChecker.Result says = check(MAP, "#EXTINF:6,", "a.m4s");
    found(says, "CMAF_SEGMENT_NO_KEY_FRAME");
    assertEquals("cmfc", says.segments().get(0).container().cmaf());
  }

  @Test
  void cmafIsNotAboutOtherFormats() {
    found(put("a.ts", Transport.valid().bytes()).check(true, "#EXTINF:6,", "a.ts"));
    found(put("a.aac", DrmMedia.join(AudioFrames.time(0), AudioFrames.adts(3))).check(true, "#EXTINF:6,", "a.aac"));
  }

  // ---------------------------------------------------------------- other formats

  @Test
  void transportStreamsAndAudio() {
    SegmentChecker.Result r = put("a.ts", Transport.valid().bytes()).check("#EXTINF:6,", "a.ts");
    found(r);
    assertEquals(new Container("mpegts", null, null, null, Map.of()), r.segments().get(0).container());
    r = put("a.aac", AudioFrames.adts(3)).check("#EXTINF:6,", "a.aac");
    found(r, "AUDIO_TIMESTAMP_MISSING");
    assertEquals("packed-audio", r.segments().get(0).container().format());
    r = put("a.xyz", new byte[500]).check("#EXTINF:6,", "a.xyz");
    found(r);
    assertNull(r.segments().get(0).container());
  }

  // ---------------------------------------------------------------- byte ranges and large files

  private void answer(String name, int status, byte[] body, boolean truncated) {
    net.respond(DIR + name, c -> new Response(c.uri(), c.uri(), status, body, null, 1, truncated));
  }

  /** The whole file isn't a segment, and only the server is wrong. */
  @Test
  void theServerIgnoresTheRange() {
    byte[] file = DrmMedia.join(INIT, FIRST, SECOND);
    answer("all.mp4", 200, file, false);
    String map = "#EXT-X-MAP:URI=\"all.mp4\",BYTERANGE=\"" + INIT.length + "@0\"";
    SegmentChecker.Result r = check(map, "#EXTINF:6,", "#EXT-X-BYTERANGE:" + FIRST.length + "@" + INIT.length, "all.mp4");
    found(r, "BYTERANGE_IGNORED");
    assertNull(r.segments().get(0).container());
    put("a.m4s", FIRST);
    found(check(map, "#EXTINF:6,", "a.m4s"));
  }

  /** The numbers of the packets start again in each segment, which is fine as long as they are separate. */
  @Test
  void theServerIgnoresTheRangeOfMpegTs() {
    byte[] one = Transport.valid().bytes();
    answer("all.ts", 200, DrmMedia.join(one, Transport.valid().bytes()), false);
    found(check("#EXTINF:6,", "#EXT-X-BYTERANGE:" + one.length + "@0", "all.ts"), "BYTERANGE_IGNORED");
  }

  @Test
  void aRangeThatIsRespected() {
    answer("all.mp4", 206, FIRST, false);
    put("init.mp4", INIT);
    found(check(MAP, "#EXTINF:6,", "#EXT-X-BYTERANGE:" + FIRST.length + "@700", "all.mp4"));
    answer("all.mp4", 206, Arrays.copyOf(FIRST, FIRST.length - 9), false);
    found(check(MAP, "#EXTINF:6,", "#EXT-X-BYTERANGE:" + FIRST.length + "@700", "all.mp4"), "FMP4_BOX_BROKEN");
  }

  @ParameterizedTest
  @CsvSource({"true", "false"})
  void onlyTheBeginningWasLoaded(boolean truncated) {
    put("init.mp4", INIT);
    answer("a.m4s", 200, Arrays.copyOf(FIRST, FIRST.length - 9), truncated);
    found(check(MAP, "#EXTINF:6,", "a.m4s"), truncated ? new String[0] : new String[] {"FMP4_BOX_BROKEN"});
    byte[] ts = Transport.valid().bytes();
    answer("a.ts", 200, Arrays.copyOf(ts, ts.length - 9), truncated);
    found(check("#EXTINF:6,", "a.ts"), truncated ? new String[0] : new String[] {"TS_CUT_OFF"});
    answer("a.aac", 200, DrmMedia.join(AudioFrames.time(0), AudioFrames.adts(1), new byte[] {-1}), truncated);
    found(check("#EXTINF:6,", "a.aac"), truncated ? new String[0] : new String[] {"AUDIO_FRAMES_BROKEN"});
  }

  // ---------------------------------------------------------------- pages instead of media

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "<!DOCTYPE html><html>Sign in</html> | text/html | a web page", "<HTML lang=en> | - | a web page", "#EXTM3U | - | a playlist",
      "{\"error\":\"expired\"} | application/json; charset=utf-8 | JSON",
      "<?xml version='1.0'?><Error><Code>AccessDenied</Code></Error> | application/xml | an error message of a storage service"})
  void pages(String body, String type, String says) {
    for (String name : List.of("a.ts", "a.m4s", "a.aac", "a.vtt", "a")) {
      for (String before : List.of("", "\n  ", "\uFEFF")) {
        net.ok(DIR + name, (before + body).getBytes(StandardCharsets.UTF_8), type.equals("-") ? null : type);
        SegmentChecker.Result r = check("#EXTINF:6,", name);
        found(r, "SEGMENT_NOT_MEDIA");
        assertTrue(r.findings().get(0).message().contains("answered with " + says + " instead"), r.findings().get(0).message());
        assertEquals("not a media segment", r.segments().get(0).error());
      }
    }
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"WEBVTT <html> | text/html", "{\"id\":1} | application/octet-stream",
      "<?xml version='1.0'?><tt xmlns='http://www.w3.org/ns/ttml'/> | application/xml"})
  void noPages(String body, String type) {
    net.ok(DIR + "a.bin", body.getBytes(StandardCharsets.UTF_8), type);
    assertTrue(codes(check("#EXTINF:6,", "a.bin").findings()).stream().noneMatch("SEGMENT_NOT_MEDIA"::equals));
  }

  /** The findings about a segment that the playlist calls encrypted. */
  private List<String> encrypted(byte[] segment, boolean encrypt) throws Exception {
    byte[] key = new byte[16];
    byte[] iv = new byte[16];
    SecureRandom random = new SecureRandom();
    random.nextBytes(key);
    random.nextBytes(iv);
    put("a.ts", encrypt ? SegmentCheckerTest.aes(key, iv, segment) : segment).put("k.bin", key);
    return codes(check("#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\",IV=0x" + HexFormat.of().formatHex(iv), "#EXTINF:6,", "a.ts").findings())
        .stream().filter(c -> !c.startsWith("SEC_")).toList();
  }

  @Test
  void insideOfAes128() throws Exception {
    assertEquals(List.of(), encrypted(Transport.valid().bytes(), true));
    assertEquals(List.of("TS_CUT_OFF"), encrypted(Arrays.copyOf(Transport.valid().bytes(), 8 * 188 - 1), true));
  }

  /** A page isn't encrypted, so its key isn't wrong. */
  @Test
  void aPageInsteadOfAnEncryptedSegment() throws Exception {
    byte[] page = "<!DOCTYPE html><html><body>Not found</body></html>".getBytes(StandardCharsets.UTF_8);
    assertEquals(List.of("SEGMENT_NOT_MEDIA"), encrypted(page, false));
  }
}
