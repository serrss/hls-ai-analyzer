package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.FfprobeSupport.assumeFfprobe;
import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.parse;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fixtures.withCode;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.HttpFetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.FfprobeSupport;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SegmentCheckerTest {

  private static final String DIR = "http://example.com/live/";
  private static final byte[] SEG0 = Fixtures.bytes("media/seg0.ts");
  private static final byte[] SDT_FIRST = Fixtures.bytes("media/sdt-first.ts");
  private static final byte[] KEY = Fixtures.bytes("media/key.bin");

  /** An ffprobe that cannot run: any attempt to probe yields PROBE_FAILED. */
  private static final Ffprobe BROKEN_FFPROBE = new Ffprobe("/nonexistent/dir/ffprobe-missing", Duration.ofSeconds(5));

  private static Variant variant(String attributes) {
    return new Variant(AttributeList.parse(attributes), 2, "index.m3u8", URI.create(DIR + "index.m3u8"), 3, false);
  }

  private static byte[] fill(int n) {
    byte[] b = new byte[n];
    Arrays.fill(b, (byte) 0x11);
    return b;
  }

  /** {@code n} TS packets with the given PIDs. */
  static byte[] ts(int... pids) {
    byte[] b = new byte[188 * pids.length];
    for (int i = 0; i < pids.length; i++) {
      b[i * 188] = 0x47;
      b[i * 188 + 1] = (byte) ((pids[i] >> 8) & 0x1F);
      b[i * 188 + 2] = (byte) (pids[i] & 0xFF);
    }
    return b;
  }

  static byte[] aes(byte[] key, byte[] iv, byte[] clear) throws Exception {
    Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
    c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
    return c.doFinal(clear);
  }

  private static SegmentChecker.Result check(MapFetcher f, Playlist p, Variant v, int count) {
    return new SegmentChecker(f, null).check(p, v, count);
  }

  /**
   * An ffprobe that finds one packet and can't decode any frame.
   *
   * @param codec   null when it doesn't name one
   * @param seconds how long the packet and the file last
   */
  private static Ffprobe onePacket(Path dir, String type, String codec, int seconds, String flags) throws Exception {
    return onePacket(dir, type, codec, seconds, flags, "");
  }

  /** The same for video with a size, such as 640x360. */
  private static Ffprobe onePicture(Path dir, String codec, String size) throws Exception {
    String[] s = size.split("x");
    return onePacket(dir, "video", codec, 6, "K__", ",\"width\":" + s[0] + ",\"height\":" + s[1]);
  }

  private static Ffprobe onePacket(Path dir, String type, String codec, int seconds, String flags, String more) throws Exception {
    Path json = Files.writeString(dir.resolve("out.json"), "{\"format\":{\"duration\":\"" + seconds + "\"},\"streams\":[{\"index\":0,"
        + (codec == null ? "" : "\"codec_name\":\"" + codec + "\",") + "\"codec_type\":\"" + type + "\"" + more + "}],\"packets\":[{\"stream_index\":0,"
        + "\"dts_time\":\"0\",\"duration_time\":\"" + seconds + "\",\"flags\":\"" + flags + "\"}]}");
    Path exe = FakeProgram.write(dir, "ffprobe", "case \"$*\" in *key_frame*) echo '{\"frames\":[]}';; *) cat " + FakeProgram.quoted(json) + ";; esac");
    return new Ffprobe(exe.toString(), Duration.ofSeconds(10));
  }

  /** Answers with this body, as if there was more of it when {@code truncated}. */
  private static MapFetcher answer(MapFetcher f, String name, byte[] body, boolean truncated) {
    return f.respond(DIR + name, c -> new Response(c.uri(), c.uri(), 200, body, null, 1, truncated));
  }

  // ------------------------------------------------------------------ sampling

  @Nested
  class Sampling {

    private List<MediaSegment> segments(int n) {
      List<String> lines = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-TARGETDURATION:2"));
      for (int i = 0; i < n; i++) {
        lines.add("#EXTINF:2,");
        lines.add("s" + i + ".ts");
      }
      return parse(lines.toArray(String[]::new)).segments();
    }

    private List<Long> seqs(List<MediaSegment> s) {
      return s.stream().map(MediaSegment::sequence).toList();
    }

    @Test
    void firstTakesTheFirstN() {
      assertEquals(List.of(0L, 1L, 2L), seqs(SegmentChecker.pick(segments(10), 3, SegmentChecker.Sample.FIRST)));
    }

    @Test
    void spreadPicksEvenlySpacedFromFirstToLast() {
      assertEquals(List.of(0L, 5L, 9L), seqs(SegmentChecker.pick(segments(10), 3, SegmentChecker.Sample.SPREAD)));
      assertEquals(List.of(0L, 3L, 6L, 9L), seqs(SegmentChecker.pick(segments(10), 4, SegmentChecker.Sample.SPREAD)));
      assertEquals(List.of(0L, 9L), seqs(SegmentChecker.pick(segments(10), 2, SegmentChecker.Sample.SPREAD)));
      assertEquals(List.of(0L), seqs(SegmentChecker.pick(segments(10), 1, SegmentChecker.Sample.SPREAD)));
    }

    @Test
    void countAboveAvailableReturnsAll() {
      assertEquals(4, SegmentChecker.pick(segments(4), 10, SegmentChecker.Sample.SPREAD).size());
      assertEquals(4, SegmentChecker.pick(segments(4), 4, SegmentChecker.Sample.FIRST).size());
    }

    @Test
    void skipsGapsAndUnresolvableUris() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXT-X-GAP", "#EXTINF:2,", "gap.ts",
          "#EXTINF:2,", "bad uri.ts", "#EXTINF:2,", "ok1.ts", "#EXTINF:2,", "ok2.ts");
      List<MediaSegment> picked = SegmentChecker.pick(p.segments(), 1, SegmentChecker.Sample.FIRST);
      assertEquals("ok1.ts", picked.get(0).uri());
      assertEquals(List.of("ok1.ts", "ok2.ts"),
          SegmentChecker.pick(p.segments(), 5, SegmentChecker.Sample.FIRST).stream().map(MediaSegment::uri).toList());
    }

    @Test
    void checkDownloadsOnlyThePickedSegments() {
      MapFetcher f = new MapFetcher();
      IntStream.range(0, 10).forEach(i -> f.ok(DIR + "s" + i + ".ts", SEG0, "video/mp2t"));
      List<String> lines = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-TARGETDURATION:2"));
      IntStream.range(0, 10).forEach(i -> {
        lines.add("#EXTINF:2,");
        lines.add("s" + i + ".ts");
      });
      Playlist p = parse(lines.toArray(String[]::new));
      new SegmentChecker(f, null, SegmentChecker.Sample.SPREAD).check(p, null, 3);
      assertEquals(List.of(DIR + "s0.ts", DIR + "s5.ts", DIR + "s9.ts"), f.calledUris());

      MapFetcher g = new MapFetcher();
      IntStream.range(0, 10).forEach(i -> g.ok(DIR + "s" + i + ".ts", SEG0, "video/mp2t"));
      new SegmentChecker(g, null).check(p, null, 2);
      assertEquals(List.of(DIR + "s0.ts", DIR + "s1.ts"), g.calledUris(), "the 2-arg constructor samples FIRST");
    }

    @Test
    void zeroCountOrNoSegmentsDoesNothing() {
      MapFetcher f = new MapFetcher();
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "a.ts");
      SegmentChecker.Result r = check(f, p, null, 0);
      assertTrue(r.segments().isEmpty() && r.findings().isEmpty());
      assertTrue(check(f, parse("#EXTM3U", "#EXT-X-TARGETDURATION:2"), null, 3).segments().isEmpty());
      assertTrue(f.calls().isEmpty());
    }
  }

  // ------------------------------------------------------------------ reachability and byte ranges

  @Nested
  class Download {

    private final Playlist one = parse("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "a.bin");

    @Test
    void fetchErrorIsSegmentUnreachable() {
      MapFetcher f = new MapFetcher().fail(DIR + "a.bin", "connection reset");
      SegmentChecker.Result r = check(f, one, null, 1);
      Finding u = single(r.findings(), "SEGMENT_UNREACHABLE");
      assertEquals(Severity.ERROR, u.severity());
      assertEquals(DIR + "a.bin", u.source());
      assertTrue(u.message().contains("connection reset"), u.message());
      assertEquals("connection reset", r.segments().get(0).error());
      assertNull(r.segments().get(0).httpStatus());
    }

    @Test
    void httpErrorIsSegmentUnreachable() {
      SegmentChecker.Result r = check(new MapFetcher().status(DIR + "a.bin", 403), one, null, 1);
      assertTrue(single(r.findings(), "SEGMENT_UNREACHABLE").message().contains("HTTP 403"));
      assertEquals(403, r.segments().get(0).httpStatus());
      assertEquals("HTTP 403", r.segments().get(0).error());
    }

    @Test
    void emptyBody() {
      SegmentChecker.Result r = check(new MapFetcher().ok(DIR + "a.bin", new byte[0], null), one, null, 1);
      assertEquals(Severity.ERROR, single(r.findings(), "SEGMENT_EMPTY").severity());
      assertEquals(0L, r.segments().get(0).bytes());
    }

    @Test
    void reportCarriesSizeDurationAndBitrate() {
      SegmentChecker.Result r = check(new MapFetcher().ok(DIR + "a.bin", fill(125_000), null), one, null, 1);
      SegmentReport s = r.segments().get(0);
      assertEquals(0L, s.sequence());
      assertEquals(DIR + "a.bin", s.uri());
      assertEquals(200, s.httpStatus());
      assertEquals(125_000L, s.bytes());
      assertEquals(10.0, s.extinf());
      assertEquals(100.0, s.bitrateKbps(), 1e-9);
      assertFalse(s.encrypted());
      assertNull(s.probe());
      assertNull(s.error());
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
    }

    @Test
    void byteRangesAreRequestedWithContinuedOffsets() {
      Playlist p = parse("#EXTM3U", "#EXT-X-VERSION:4", "#EXT-X-TARGETDURATION:10",
          "#EXT-X-BYTERANGE:1000@0", "#EXTINF:10,", "all.bin", "#EXT-X-BYTERANGE:1000", "#EXTINF:10,", "all.bin");
      MapFetcher f = new MapFetcher().respond(DIR + "all.bin",
          c -> new Response(c.uri(), c.uri(), 206, fill(1000), null, 1, false));
      SegmentChecker.Result r = check(f, p, null, 2);
      assertEquals(List.of("bytes=0-999", "bytes=1000-1999"), f.calls().stream().map(MapFetcher.Call::range).toList());
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
    }

    @Test
    void serverIgnoringRangeIsReported() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXT-X-BYTERANGE:1000@0", "#EXTINF:10,", "all.bin");
      SegmentChecker.Result r = check(new MapFetcher().ok(DIR + "all.bin", fill(5000), null), p, null, 1);
      Finding f = single(r.findings(), "BYTERANGE_IGNORED");
      assertEquals(Severity.WARNING, f.severity());
      assertEquals("RFC 8216 §4.3.2.2", f.reference());
    }
  }

  // ------------------------------------------------------------------ peak bandwidth

  @Nested
  class Bandwidth {

    private final Playlist one = parse("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "a.bin");

    @Test
    void moreThanTenPercentOverPeakIsWarned() {
      // 150 000 bytes over 10 s = 120 kbit/s, declared 100 kbit/s
      SegmentChecker.Result r = check(new MapFetcher().ok(DIR + "a.bin", fill(150_000), null), one,
          variant("BANDWIDTH=100000"), 1);
      Finding f = single(r.findings(), "BANDWIDTH_EXCEEDED");
      assertEquals(Severity.WARNING, f.severity());
      assertEquals("RFC 8216 §4.3.4.2", f.reference());
      assertTrue(f.message().contains("120 kbit/s") && f.message().contains("100 kbit/s"), f.message());
    }

    @Test
    void exactlyTenPercentOverIsTolerated() {
      // 137 500 bytes over 10 s = 110 kbit/s = 1.10 x 100 kbit/s
      assertTrue(check(new MapFetcher().ok(DIR + "a.bin", fill(137_500), null), one, variant("BANDWIDTH=100000"), 1)
          .findings().isEmpty());
    }

    @Test
    void notCheckedWithoutVariantBandwidthOrForByteRanges() {
      MapFetcher f = new MapFetcher().ok(DIR + "a.bin", fill(150_000), null);
      assertTrue(check(f, one, null, 1).findings().isEmpty());
      assertTrue(check(f, one, variant("CODECS=\"mp4a.40.2\""), 1).findings().isEmpty());
      Playlist ranged = parse("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXT-X-BYTERANGE:150000@0", "#EXTINF:10,",
          "a.bin");
      MapFetcher g = new MapFetcher().respond(DIR + "a.bin",
          c -> new Response(c.uri(), c.uri(), 206, fill(150_000), null, 1, false));
      assertTrue(check(g, ranged, variant("BANDWIDTH=100000"), 1).findings().isEmpty());
    }
  }

  // ------------------------------------------------------------------ very large segments

  /** Only the beginning of a segment of more than 64 MB is loaded. What isn't there must not look like a mistake. */
  @Nested
  class OnlyTheBeginning {

    private final Playlist six = parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "a.ts");

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void itsLengthIsNotKnown(boolean truncated, @TempDir Path dir) throws Exception {
      SegmentChecker checker = new SegmentChecker(answer(new MapFetcher(), "a.ts", SEG0, truncated), onePacket(dir, "video", "h264", 2, "K__"));
      SegmentChecker.Result r = checker.check(six, null, 1);
      assertEquals(truncated ? List.of() : List.of("SEGMENT_DURATION_MISMATCH"), codes(r.findings()), describe(r.findings()));
      SegmentReport s = r.segments().get(0);
      assertEquals(truncated ? null : (Double) 2.0, s.probe().mediaDuration());
      assertEquals(truncated ? null : (Double) 2.0, s.probe().duration());
      assertEquals(truncated ? null : (Double) (SEG0.length * 8 / 6.0 / 1000), s.bitrateKbps());
      assertEquals(SEG0.length, s.bytes());
      assertEquals("h264", s.probe().streams().get(0).codec(), "the rest of what ffprobe says stays");
    }

    /** It can only be more than that, so the finding is right. */
    @Test
    void theBeginningIsAlreadyTooMuch() {
      Playlist ten = parse("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "a.bin");
      SegmentChecker.Result r = check(answer(new MapFetcher(), "a.bin", fill(150_000), true), ten, variant("BANDWIDTH=100000"), 1);
      assertTrue(single(r.findings(), "BANDWIDTH_EXCEEDED").message().contains("120 kbit/s"), describe(r.findings()));
      assertNull(r.segments().get(0).bitrateKbps());
    }

    /** The padding that shows whether an AES-128 key fits is at the end. */
    @Test
    void aes128WithoutItsEnd() throws Exception {
      byte[] sealed = aes(KEY, new byte[16], SDT_FIRST);
      for (int length : new int[] {sealed.length / 32 * 16, sealed.length / 32 * 16 + 7}) {
        SegmentChecker.Result r = aes128(Arrays.copyOf(sealed, length), KEY, true);
        assertEquals(List.of("TS_PAT_NOT_FIRST"), codes(r.findings()), "its beginning is checked: " + describe(r.findings()));
        assertNull(r.segments().get(0).error());
        assertEquals(length, r.segments().get(0).bytes());
      }
    }

    @Test
    void aes128WithTheWrongKey() throws Exception {
      byte[] sealed = aes(KEY, new byte[16], SEG0);
      byte[] wrong = Fixtures.bytes("media/key-wrong.bin");
      assertEquals(List.of("DECRYPTION_FAILED"), codes(aes128(sealed, wrong, false).findings()));
      assertEquals(List.of("DECRYPTION_FAILED"), codes(aes128(Arrays.copyOf(sealed, sealed.length - 16), KEY, false).findings()),
          "a complete answer without its last block");
      assertEquals(List.of("TS_SYNC_LOST"), codes(aes128(Arrays.copyOf(sealed, sealed.length - 16), wrong, true).findings()),
          "noise is still found");
    }

    private SegmentChecker.Result aes128(byte[] body, byte[] key, boolean truncated) {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin?t=1\"", "#EXTINF:6,", "a.ts");
      MapFetcher f = new MapFetcher().respond(DIR + "k.bin?t=1", c -> new Response(c.uri(), c.uri(), 200, key, null, 1, false,
          Map.of("cache-control", List.of("no-store")), null));
      return check(answer(f, "a.ts", body, truncated), p, null, 1);
    }
  }

  // ------------------------------------------------------------------ MPEG-TS structure (§3.2)

  @Nested
  class TsStructure {

    private List<Finding> structure(byte[] data) {
      List<Finding> out = new ArrayList<>();
      SegmentChecker.checkTsStructure(data, "u", out);
      return out;
    }

    @Test
    void patFirstIsClean() {
      assertTrue(structure(ts(0x0000, 0x1000, 0x0100)).isEmpty());
      assertTrue(structure(SEG0).isEmpty());
    }

    @Test
    void patNotFirstNamesTheFirstPid() {
      Finding sdt = single(structure(SDT_FIRST), "TS_PAT_NOT_FIRST");
      assertEquals(Severity.WARNING, sdt.severity());
      assertTrue(sdt.message().contains("PID 0x0011 (SDT)"), sdt.message());
      assertTrue(single(structure(ts(0x1FFF, 0x0000)), "TS_PAT_NOT_FIRST").message().contains("(null packet)"));
      assertTrue(single(structure(ts(0x0001, 0x0000)), "TS_PAT_NOT_FIRST").message().contains("(CAT)"));
      assertTrue(single(structure(ts(0x0012, 0x0000)), "TS_PAT_NOT_FIRST").message().contains("(EIT)"));
      assertTrue(single(structure(ts(0x0100, 0x0000)), "TS_PAT_NOT_FIRST").message().contains("PID 0x0100,"));
    }

    @Test
    void noPat() {
      Finding f = single(structure(ts(0x0100, 0x0101)), "TS_NO_PAT");
      assertEquals(Severity.ERROR, f.severity());
      assertEquals("RFC 8216 §3.2", f.reference());
    }

    @Test
    void syncLost() {
      assertEquals(List.of("TS_SYNC_LOST"), codes(structure(new byte[100])));
      byte[] bad = ts(0x0000, 0x0100);
      bad[0] = 0x00;
      assertEquals(List.of("TS_SYNC_LOST"), codes(structure(bad)));
      byte[] secondBad = ts(0x0000, 0x0100);
      secondBad[188] = 0x00;
      assertEquals(List.of("TS_SYNC_LOST"), codes(structure(secondBad)));
    }

    @Test
    void trailingPartialPacketIsCutOff() {
      byte[] b = Arrays.copyOf(ts(0x0000), 300);
      Finding f = single(structure(b), "TS_CUT_OFF");
      assertEquals(Severity.WARNING, f.severity());
      assertTrue(f.message().contains("300 bytes"), f.message());
    }

    @ParameterizedTest
    @ValueSource(strings = {"a.ts", "A.TS", "noext", "dir/segment"})
    void checkedForTsExtensionOrTsLookingBodies(String name) {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", name);
      SegmentChecker.Result r = check(new MapFetcher().ok(DIR + name, SDT_FIRST, null), p, null, 1);
      assertEquals(List.of("TS_PAT_NOT_FIRST"), codes(r.findings()), name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a.m4s", "a.mp4", "a.aac", "a.cmfv"})
    void notCheckedForOtherKnownExtensions(String name) {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", name);
      assertTrue(check(new MapFetcher().ok(DIR + name, SDT_FIRST, null), p, null, 1).findings().isEmpty(), name);
    }

    @Test
    void extensionlessNonTsBodyIsNotChecked() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "segment");
      assertTrue(check(new MapFetcher().ok(DIR + "segment", fill(1000), null), p, null, 1).findings().isEmpty());
    }

    @Test
    void garbageWithTsExtensionLosesSync() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "a.ts");
      assertEquals(List.of("TS_SYNC_LOST"),
          codes(check(new MapFetcher().ok(DIR + "a.ts", fill(1000), null), p, null, 1).findings()));
    }
  }

  // ------------------------------------------------------------------ EXT-X-MAP init sections

  @Nested
  class InitSections {

    private final Playlist mapped = parse("#EXTM3U", "#EXT-X-VERSION:6", "#EXT-X-TARGETDURATION:2",
        "#EXT-X-MAP:URI=\"init.mp4\",BYTERANGE=\"720@0\"", "#EXTINF:2,", "a.ts", "#EXTINF:2,", "b.ts");

    @Test
    void initIsFetchedOnceAndTsChecksAreSkipped() {
      MapFetcher f = new MapFetcher().ok(DIR + "init.mp4", fill(720), null)
          .ok(DIR + "a.ts", fill(1000), null).ok(DIR + "b.ts", fill(1000), null);
      SegmentChecker.Result r = check(f, mapped, null, 2);
      assertTrue(r.findings().isEmpty(), "no TS_SYNC_LOST for fMP4 segments: " + describe(r.findings()));
      assertEquals(1, f.callsTo(DIR + "init.mp4"));
      assertEquals("bytes=0-719", f.calls().stream().filter(c -> c.uri().toString().endsWith("init.mp4"))
          .findFirst().orElseThrow().range());
    }

    @Test
    void unreachableInit() {
      MapFetcher f = new MapFetcher().status(DIR + "init.mp4", 404).ok(DIR + "a.ts", fill(10), null)
          .ok(DIR + "b.ts", fill(10), null);
      Finding i = withCode(check(f, mapped, null, 1).findings(), "INIT_SEGMENT_UNREACHABLE").get(0);
      assertEquals(Severity.ERROR, i.severity());
      assertEquals(DIR + "init.mp4", i.source());
      assertTrue(i.message().contains("HTTP 404"), i.message());

      MapFetcher g = new MapFetcher().fail(DIR + "init.mp4", "refused").ok(DIR + "a.ts", fill(10), null);
      assertTrue(withCode(check(g, mapped, null, 1).findings(), "INIT_SEGMENT_UNREACHABLE").get(0).message()
          .contains("refused"));
    }

    @Test
    void mediaDurationSubtractsStartTimeOnlyForMappedSegments() {
      MediaSegment withMap = mapped.segments().get(0);
      MediaSegment plain = parse("#EXTM3U", "#EXTINF:2,", "a.ts").segments().get(0);
      ProbeResult fragment = new ProbeResult("mov,mp4", 4.03, 2.02, List.of());
      assertEquals(2.01, SegmentChecker.mediaDuration(withMap, fragment), 1e-9);
      assertEquals(4.03, SegmentChecker.mediaDuration(plain, fragment), 1e-9, "TS: ffprobe already reports the span");
      assertEquals(2.0, SegmentChecker.mediaDuration(withMap, new ProbeResult("x", 2.0, 0.0, List.of())));
      assertEquals(2.0, SegmentChecker.mediaDuration(withMap, new ProbeResult("x", 2.0, null, List.of())));
      assertEquals(1.0, SegmentChecker.mediaDuration(withMap, new ProbeResult("x", 1.0, 3.0, List.of())),
          "start beyond duration: keep the raw duration");
      assertNull(SegmentChecker.mediaDuration(withMap, new ProbeResult("x", null, 1.0, List.of())));
    }

    @Test
    void mediaDurationPrefersPacketTiming() {
      MediaSegment withMap = mapped.segments().get(0);
      MediaSegment plain = parse("#EXTM3U", "#EXTINF:2,", "a.ts").segments().get(0);
      ProbeResult timedId3 = new ProbeResult("mpegts", 4910.0, 10.0, List.of(), 2.0, 0.0);
      assertEquals(2.0, SegmentChecker.mediaDuration(plain, timedId3), "not the 4910 s container duration");
      assertEquals(2.0, SegmentChecker.mediaDuration(withMap, timedId3), "start time is not subtracted");
      ProbeResult fragment = new ProbeResult("mov,mp4", 4.03, 2.02, List.of(), 2.005, null);
      assertEquals(2.005, SegmentChecker.mediaDuration(withMap, fragment), 1e-9);
      assertEquals(0.0, SegmentChecker.mediaDuration(plain, new ProbeResult("x", 2.0, null, List.of(), 0.0, null)));
      assertEquals(6.08, SegmentChecker.mediaDuration(plain, new ProbeResult("aac", null, null, List.of(), 6.08, null)),
          "used even when the container reports no duration");
    }

    @Test
    void withoutPacketTimingTheContainerDurationIsUsed() {
      MediaSegment withMap = mapped.segments().get(0);
      MediaSegment plain = parse("#EXTM3U", "#EXTINF:2,", "a.ts").segments().get(0);
      ProbeResult fragment = new ProbeResult("mov,mp4", 4.03, 2.02, List.of(), null, 0.5);
      assertEquals(2.01, SegmentChecker.mediaDuration(withMap, fragment), 1e-9);
      assertEquals(4.03, SegmentChecker.mediaDuration(plain, fragment), 1e-9);
      assertNull(SegmentChecker.mediaDuration(plain, new ProbeResult("x", null, null, List.of(), null, null)));
    }
  }

  // ------------------------------------------------------------------ encryption (§5.2)

  @Nested
  class Encryption {

    /** A key behind a token that no cache may store, so the security checks have nothing to report. */
    private static final String PROTECTED_KEY = "k.bin?t=1";

    private MapFetcher protectedKey() {
      return new MapFetcher().respond(DIR + PROTECTED_KEY, c -> new Response(c.uri(), c.uri(), 200, KEY, null, 1,
          false, Map.of("cache-control", List.of("no-store")), null));
    }

    private Playlist aesPlaylist(String keyAttrs, long mediaSequence, int segments) {
      List<String> lines = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-MEDIA-SEQUENCE:" + mediaSequence, "#EXT-X-KEY:METHOD=AES-128," + keyAttrs));
      for (int i = 0; i < segments; i++) {
        lines.add("#EXTINF:2.0,");
        lines.add("e" + i + ".ts");
      }
      return parse(lines.toArray(String[]::new));
    }

    @Test
    void sequenceNumberIvDecryptsToCleanTs() throws Exception {
      MapFetcher f = protectedKey()
          .ok(DIR + "e0.ts", aes(KEY, SegmentChecker.iv(key(""), 7), SEG0), "video/mp2t")
          .ok(DIR + "e1.ts", aes(KEY, SegmentChecker.iv(key(""), 8), SEG0), "video/mp2t");
      SegmentChecker.Result r = check(f, aesPlaylist("URI=\"" + PROTECTED_KEY + "\"", 7, 2), null, 2);
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      assertEquals(1, f.callsTo(DIR + PROTECTED_KEY), "key is cached per playlist");
      assertEquals(4096, f.calls().stream().filter(c -> c.uri().toString().endsWith(PROTECTED_KEY)).findFirst()
          .orElseThrow().maxBytes());
      SegmentReport s = r.segments().get(0);
      assertTrue(s.encrypted());
      assertNull(s.error());
      assertEquals(aes(KEY, SegmentChecker.iv(key(""), 7), SEG0).length, s.bytes(), "bytes on the wire");
    }

    @Test
    void explicitIvIsUsed() throws Exception {
      String ivHex = "0x0123456789ABCDEF0123456789ABCDEF";
      byte[] iv = SegmentChecker.iv(key("IV=" + ivHex), 0);
      MapFetcher f = protectedKey().ok(DIR + "e0.ts", aes(KEY, iv, SEG0), null);
      assertTrue(check(f, aesPlaylist("URI=\"" + PROTECTED_KEY + "\",IV=" + ivHex, 0, 1), null, 1).findings()
          .isEmpty());
    }

    @Test
    void wrongIvGarblesTheFirstBlock() throws Exception {
      // Encrypted with an IV whose first byte differs from the sequence-number IV (all zero for
      // sequence 0), so CBC decryption flips the TS sync byte of the first packet.
      byte[] otherIv = SegmentChecker.iv(key("IV=0xFF000000000000000000000000000000"), 0);
      MapFetcher f = protectedKey().ok(DIR + "e0.ts", aes(KEY, otherIv, SEG0), null);
      assertEquals(List.of("TS_SYNC_LOST"),
          codes(check(f, aesPlaylist("URI=\"" + PROTECTED_KEY + "\"", 0, 1), null, 1).findings()));
    }

    @Test
    void ivFromAttributeOrSequenceNumber() {
      byte[] one = new byte[16];
      one[15] = 1;
      assertArrayEquals(one, SegmentChecker.iv(key("IV=0x00000000000000000000000000000001"), 99));
      byte[] ff = new byte[16];
      Arrays.fill(ff, (byte) 0xFF);
      assertArrayEquals(ff, SegmentChecker.iv(key("IV=0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF"), 0));
      byte[] seq = new byte[16];
      seq[14] = 0x01;
      seq[15] = 0x02;
      assertArrayEquals(seq, SegmentChecker.iv(key(""), 258));
      byte[] max = new byte[16];
      max[8] = 0x7F;
      Arrays.fill(max, 9, 16, (byte) 0xFF);
      assertArrayEquals(max, SegmentChecker.iv(key(""), Long.MAX_VALUE));
      assertArrayEquals(seq, SegmentChecker.iv(key("IV=0x1234"), 258), "malformed IV falls back to the sequence");
    }

    @Test
    void keyOfWrongLength() {
      MapFetcher f = new MapFetcher().ok(DIR + "k.bin", Fixtures.bytes("media/key-short.bin"), null)
          .ok(DIR + "e0.ts", fill(32), null).ok(DIR + "e1.ts", fill(32), null);
      SegmentChecker.Result r = check(f, aesPlaylist("URI=\"k.bin\"", 0, 2), null, 2);
      Finding k = single(r.findings(), "KEY_WRONG_LENGTH");
      assertEquals(Severity.ERROR, k.severity());
      assertEquals(DIR + "k.bin", k.source());
      assertTrue(k.message().contains("15"), k.message());
      assertEquals("encrypted (AES-128); could not decrypt", r.segments().get(0).error());
    }

    @Test
    void wrongKeyFailsDecryption() throws Exception {
      MapFetcher f = new MapFetcher().ok(DIR + "k.bin", Fixtures.bytes("media/key-wrong.bin"), null)
          .ok(DIR + "e0.ts", aes(KEY, new byte[16], SEG0), null);
      Finding d = single(check(f, aesPlaylist("URI=\"k.bin\"", 0, 1), null, 1).findings(), "DECRYPTION_FAILED");
      assertEquals(Severity.ERROR, d.severity());
      assertEquals("RFC 8216 §5.2", d.reference());
    }

    @Test
    void ciphertextNotAMultipleOfTheBlockSizeFailsDecryption() {
      MapFetcher f = protectedKey().ok(DIR + "e0.ts", fill(33), null);
      assertEquals(List.of("DECRYPTION_FAILED"),
          codes(check(f, aesPlaylist("URI=\"" + PROTECTED_KEY + "\"", 0, 1), null, 1).findings()));
    }

    @Test
    void unprotectedKeyIsReportedOncePerKey() throws Exception {
      MapFetcher f = new MapFetcher().ok(DIR + "k.bin", KEY, null)
          .ok(DIR + "e0.ts", aes(KEY, SegmentChecker.iv(key(""), 0), SEG0), null)
          .ok(DIR + "e1.ts", aes(KEY, SegmentChecker.iv(key(""), 1), SEG0), null);
      List<Finding> found = check(f, aesPlaylist("URI=\"k.bin\"", 0, 2), null, 2).findings();
      assertEquals(List.of("SEC_KEY_PUBLIC", "SEC_KEY_CACHEABLE"), codes(found), describe(found));
      assertTrue(found.stream().allMatch(x -> x.source().equals(DIR + "k.bin")), describe(found));
    }

    /** A fetcher whose {@code --header} goes to example.com, like {@link HttpFetcher} for an input there. */
    private Fetcher withOwnHeaders(MapFetcher f) {
      return new Fetcher() {
        @Override
        public Response get(URI uri, String range, long maxBytes) throws FetchException {
          return f.get(uri, range, maxBytes);
        }

        @Override
        public boolean sendsOwnHeadersTo(URI uri) {
          return "example.com".equals(uri.getHost());
        }
      };
    }

    private List<String> keyCodes(MapFetcher f, String keyUri) throws Exception {
      f.ok(DIR + "e0.ts", aes(KEY, SegmentChecker.iv(key(""), 0), SEG0), null);
      return codes(new SegmentChecker(withOwnHeaders(f), null)
          .check(aesPlaylist("URI=\"" + keyUri + "\"", 0, 1), null, 1).findings());
    }

    @Test
    void aKeyFetchedWithOwnHeadersIsNotCalledPublic() throws Exception {
      assertEquals(List.of("SEC_KEY_CACHEABLE"), keyCodes(new MapFetcher().ok(DIR + "k.bin", KEY, null), "k.bin"));
      assertEquals(List.of("SEC_KEY_PUBLIC", "SEC_KEY_CACHEABLE"),
          keyCodes(new MapFetcher().ok("http://example.net/k.bin", KEY, null), "http://example.net/k.bin"),
          "another host doesn't get the headers, so there the key is public");
    }

    /** The key server redirects to the host that gets the headers: the key needed them after all. */
    @Test
    void aKeyThatIsRedirectedToTheHostOfTheHeadersIsNotCalledPublic() throws Exception {
      MapFetcher f = new MapFetcher().respond("http://example.net/k.bin", c -> new Response(c.uri(),
          URI.create(DIR + "k.bin"), 200, KEY, null, 1, false, Map.of("cache-control", List.of("no-store")), null));
      assertEquals(List.of(), keyCodes(f, "http://example.net/k.bin"));
    }

    @Test
    void transportOfTheKeyResponseIsChecked() throws Exception {
      MapFetcher f = new MapFetcher().respond(DIR + PROTECTED_KEY, c -> new Response(c.uri(), c.uri(), 200, KEY, null,
          1, false, Map.of("cache-control", List.of("no-store"), "set-cookie", List.of("token=x; Secure")), null))
          .ok(DIR + "e0.ts", aes(KEY, SegmentChecker.iv(key(""), 0), SEG0), null);
      assertEquals(List.of("SEC_COOKIE_NOT_PROTECTED"),
          codes(check(f, aesPlaylist("URI=\"" + PROTECTED_KEY + "\"", 0, 1), null, 1).findings()));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void keyServerNeedsCredentials(int status) {
      MapFetcher f = new MapFetcher().status(DIR + "k.bin", status).ok(DIR + "e0.ts", fill(32), null)
          .ok(DIR + "e1.ts", fill(32), null);
      Finding k = single(check(f, aesPlaylist("URI=\"k.bin\"", 0, 2), null, 2).findings(), "KEY_NOT_AUTHORIZED");
      assertEquals(Severity.WARNING, k.severity());
      assertTrue(k.message().contains("HTTP " + status), k.message());
      assertEquals(1, f.callsTo(DIR + "k.bin"));
    }

    @Test
    void keyUnreachableIsReportedOncePerKey() {
      MapFetcher f = new MapFetcher().status(DIR + "k.bin", 404).ok(DIR + "e0.ts", fill(32), null)
          .ok(DIR + "e1.ts", fill(32), null);
      Finding k = single(check(f, aesPlaylist("URI=\"k.bin\"", 0, 2), null, 2).findings(), "KEY_UNREACHABLE");
      assertEquals(Severity.ERROR, k.severity());
      assertTrue(k.message().contains("HTTP 404"), k.message());

      MapFetcher g = new MapFetcher().fail(DIR + "k.bin", "connection refused").ok(DIR + "e0.ts", fill(32), null);
      assertTrue(single(check(g, aesPlaylist("URI=\"k.bin\"", 0, 1), null, 1).findings(), "KEY_UNREACHABLE")
          .message().contains("connection refused"));
    }

    @Test
    void nonHttpKeySchemesAreNotFetched() {
      MapFetcher f = new MapFetcher().ok(DIR + "e0.ts", fill(32), null).ok(DIR + "e1.ts", fill(32), null);
      SegmentChecker.Result r = check(f, aesPlaylist("URI=\"skd://key-id-1\"", 0, 2), null, 2);
      Finding k = single(r.findings(), "KEY_NOT_FETCHED");
      assertEquals(Severity.INFO, k.severity());
      assertEquals(5, k.line(), "points at the EXT-X-KEY line");
      assertTrue(k.message().contains("'skd'"), k.message());
      assertEquals(0, f.calls().stream().filter(c -> c.uri().getScheme().equals("skd")).count());
    }

    @Test
    void sampleAesIsDownloadedButNotDecrypted() {
      Playlist p = parse("#EXTM3U", "#EXT-X-VERSION:5", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",KEYFORMAT=\"com.example.keydelivery\"",
          "#EXTINF:2,", "a.ts", "#EXTINF:2,", "b.ts");
      byte[] media = DrmMedia.ts(0xDB, 0xCF);
      MapFetcher f = new MapFetcher().ok(DIR + "a.ts", media, null).ok(DIR + "b.ts", media, null);
      SegmentChecker.Result r = check(f, p, null, 2);
      assertEquals(List.of("SEGMENT_ENCRYPTED"), codes(r.findings()), describe(r.findings()));
      Finding e = single(r.findings(), "SEGMENT_ENCRYPTED");
      assertEquals(Severity.INFO, e.severity());
      assertEquals(List.of(DIR + "a.ts", DIR + "b.ts"), f.calledUris());
      assertEquals(2, r.segments().size());
      assertTrue(r.segments().stream().allMatch(SegmentReport::encrypted));
      assertTrue(r.segments().stream().allMatch(s -> s.bytes() == media.length && s.protection().encrypted()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SAMPLE-AES-CTR", "AES-256-GCM"})
    void rfc8216bisMethodsAreDownloadedButNotDecrypted(String method) {
      Playlist p = parse("#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-KEY:METHOD=" + method + ",URI=\"k.bin\"", "#EXTINF:2,", "a.ts");
      MapFetcher f = new MapFetcher().ok(DIR + "k.bin", KEY, null).ok(DIR + "a.ts", DrmMedia.ts(0xDB), null);
      SegmentChecker.Result r = check(f, p, null, 1);
      assertEquals(List.of("SEGMENT_ENCRYPTED"), codes(r.findings()), describe(r.findings()));
      Finding e = single(r.findings(), "SEGMENT_ENCRYPTED");
      assertEquals(Severity.INFO, e.severity());
      assertTrue(e.message().contains(method), e.message());
      assertEquals(List.of(DIR + "a.ts"), f.calledUris(), "no AES-128-CBC attempt on " + method);
      assertTrue(r.segments().get(0).encrypted());
    }

    /** The whole file is encrypted, so ffprobe would only see noise. */
    @Test
    void aes256GcmIsNeverProbed() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXT-X-KEY:METHOD=AES-256-GCM,URI=\"k.bin\"", "#EXTINF:2,", "a.ts",
          "#EXTINF:2,", "b.ts");
      MapFetcher f = new MapFetcher().ok(DIR + "a.ts", fill(1000), null).ok(DIR + "b.ts", fill(1000), null);
      SegmentChecker.Result r = new SegmentChecker(f, BROKEN_FFPROBE).check(p, null, 2);
      assertEquals(List.of("SEGMENT_ENCRYPTED"), codes(r.findings()), describe(r.findings()));
      for (SegmentReport s : r.segments()) {
        assertTrue(s.encrypted());
        assertEquals(1000L, s.bytes());
        assertNull(s.probe());
        assertNull(s.protection());
        assertEquals("encrypted (AES-256-GCM); not decrypted", s.error());
      }
    }

    @Test
    void methodNoneIsDownloadedNormally() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXT-X-KEY:METHOD=NONE", "#EXTINF:2,", "a.ts");
      MapFetcher f = new MapFetcher().ok(DIR + "a.ts", SEG0, null);
      assertTrue(check(f, p, null, 1).findings().isEmpty());
      assertEquals(1, f.calls().size());
    }

    @Test
    void fixturesFromDisk() throws Exception {
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      SegmentChecker checker = new SegmentChecker(files, null);
      assertTrue(checker.check(disk("media/aes-media.m3u8"), null, 1).findings().isEmpty());
      assertEquals(List.of("KEY_WRONG_LENGTH"), codes(checker.check(disk("media/aes-short-key.m3u8"), null, 1)
          .findings()));
      assertEquals(List.of("DECRYPTION_FAILED"), codes(checker.check(disk("media/aes-wrong-key.m3u8"), null, 1)
          .findings()));
    }

    private Key key(String extra) {
      return new Key(AttributeList.parse("METHOD=AES-128,URI=\"k.bin\"" + (extra.isEmpty() ? "" : "," + extra)), 5);
    }
  }

  // ------------------------------------------------------------------ sample encryption and DRM

  @Nested
  class SampleEncryption {

    private static final String AES = "SAMPLE-AES";
    private static final String WIDEVINE = DrmMedia.widevineKey(AES, DrmMedia.widevine("cbcs", DrmMedia.KEY_A));
    private static final String NONE = "#EXT-X-KEY:METHOD=NONE";
    private static final String MAP = "#EXT-X-MAP:URI=\"init.mp4\"";

    private final byte[] sealed = DrmMedia.encryptedVideo("cbcs", DrmMedia.KEY_A);
    private final byte[] init = DrmMedia.init(DrmMedia.track(1, "vide", sealed, DrmMedia.clearVideo()),
        DrmMedia.track(2, "soun", DrmMedia.encryptedAudio("cbcs", DrmMedia.KEY_A), DrmMedia.clearAudio()));
    private final byte[] clearInit = DrmMedia.init(DrmMedia.track(1, "vide", DrmMedia.clearVideo()));
    private final byte[] media = DrmMedia.segment(DrmMedia.traf(1, 1), DrmMedia.traf(2, 1));
    private final byte[] clearLead = DrmMedia.segment(DrmMedia.traf(1, 2), DrmMedia.traf(2, 2));

    private MapFetcher net(byte[] init, byte[] a, byte[] b) {
      return new MapFetcher().ok(DIR + "init.mp4", init, null).ok(DIR + "a.m4s", a, null).ok(DIR + "b.m4s", b, null);
    }

    /** Two segments, with these lines before each. */
    private Playlist two(String beforeA, String beforeB) {
      return parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", beforeA, "#EXTINF:6,", "a.m4s", beforeB, "#EXTINF:6,", "b.m4s");
    }

    private void assertFound(SegmentChecker.Result r, String... codes) {
      assertEquals(List.of(codes), codes(r.findings()), describe(r.findings()));
    }

    @Test
    void keysThatFitGiveOnlyTheNote() {
      MapFetcher f = net(init, media, media);
      SegmentChecker.Result r = check(f, two(WIDEVINE + "\n" + MAP, ""), null, 2);
      assertFound(r, "SEGMENT_ENCRYPTED");
      assertTrue(r.findings().get(0).message().contains("encrypted with SAMPLE-AES."), r.findings().get(0).message());
      assertEquals(List.of(DIR + "a.m4s", DIR + "init.mp4", DIR + "b.m4s"), f.calledUris());
      for (SegmentReport s : r.segments()) {
        assertTrue(s.encrypted());
        assertNull(s.error());
        assertEquals(List.of(DrmMedia.KEY_A, DrmMedia.KEY_A), s.protection().tracks().stream().map(t -> t.keyId()).toList());
      }
    }

    @Test
    void anEncryptedSegmentWithoutAKey() {
      SegmentChecker.Result r = check(net(init, media, media), two(MAP, ""), null, 2);
      assertFound(r, "DRM_KEY_MISSING", "DRM_KEY_MISSING");
      assertEquals(List.of(DIR + "a.m4s", DIR + "b.m4s"), r.findings().stream().map(Finding::source).toList());
      assertFalse(r.segments().get(0).encrypted(), "the playlist doesn't say so");
      assertTrue(r.segments().get(0).protection().encrypted());
    }

    @Test
    void aClearLeadAndAClearEnd() {
      assertFound(check(net(init, clearLead, media), two(MAP, WIDEVINE), null, 2), "SEGMENT_ENCRYPTED");
      assertFound(check(net(init, media, clearLead), two(WIDEVINE + "\n" + MAP, NONE), null, 2), "SEGMENT_ENCRYPTED");
      assertNull(check(net(init, clearLead, media), two(MAP, WIDEVINE), null, 2).segments().get(0).protection());
    }

    @Test
    void anotherKeyOrScheme() {
      assertFound(check(net(init, media, media), two(DrmMedia.widevineKey(AES, DrmMedia.widevine("cbcs", DrmMedia.KEY_B)) + "\n" + MAP, ""),
          null, 1), "DRM_KEY_ID_MISMATCH", "DRM_KEY_ID_MISMATCH", "SEGMENT_ENCRYPTED");
      assertFound(check(net(init, media, media), two(DrmMedia.widevineKey("SAMPLE-AES-CTR", DrmMedia.widevine("cenc", DrmMedia.KEY_A))
          + "\n" + MAP, ""), null, 1), "DRM_SCHEME_MISMATCH", "SEGMENT_ENCRYPTED");
    }

    @Test
    void announcedButNotEncrypted() {
      SegmentChecker.Result r = check(net(clearInit, DrmMedia.segment(DrmMedia.traf(1, 0)), media), two(WIDEVINE + "\n" + MAP, ""), null, 1);
      assertFound(r, "DRM_MEDIA_NOT_ENCRYPTED");
      assertEquals(Severity.WARNING, r.findings().get(0).severity());
      assertNull(r.segments().get(0).protection());
    }

    @Test
    void transportStreams() {
      Playlist clear = parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "a.ts");
      Playlist key = parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", WIDEVINE, "#EXTINF:6,", "a.ts");
      MapFetcher sealed = new MapFetcher().ok(DIR + "a.ts", DrmMedia.ts(0xDB, 0xCF), null);
      assertFound(check(sealed, clear, null, 1), "DRM_KEY_MISSING");
      assertFound(check(sealed, key, null, 1), "SEGMENT_ENCRYPTED");
      MapFetcher open = new MapFetcher().ok(DIR + "a.ts", SEG0, null);
      assertFound(check(open, clear, null, 1));
      assertFound(check(open, key, null, 1), "DRM_MEDIA_NOT_ENCRYPTED");
    }

    /** What isn't in a container that can be read is only noted. */
    @Test
    void packedAudioAndSubtitles() {
      Playlist aac = parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", WIDEVINE, "#EXTINF:6,", "a.aac");
      SegmentChecker.Result r = check(new MapFetcher().ok(DIR + "a.aac", fill(500), null), aac, null, 1);
      assertFound(r, "SEGMENT_ENCRYPTED");
      assertNull(r.segments().get(0).protection());
      byte[] subtitles = DrmMedia.init(DrmMedia.track(1, "text", DrmMedia.entry("text", "wvtt")));
      assertFound(check(net(subtitles, DrmMedia.segment(DrmMedia.traf(1, 0)), media), two(WIDEVINE + "\n" + MAP, ""), null, 1),
          "SEGMENT_ENCRYPTED");
    }

    @Test
    void downloadProblemsAreReported() {
      MapFetcher f = net(init, media, media).status(DIR + "a.m4s", 404).status(DIR + "init.mp4", 404);
      SegmentChecker.Result r = check(f, two(WIDEVINE + "\n" + MAP, ""), null, 2);
      assertFound(r, "SEGMENT_UNREACHABLE", "INIT_SEGMENT_UNREACHABLE", "SEGMENT_ENCRYPTED");
      assertTrue(r.segments().stream().allMatch(SegmentReport::encrypted));
    }

    /** RFC 8216 §4.3.2.5: an AES-128 key before EXT-X-MAP encrypts the init section as a whole. */
    @Test
    void anInitSectionThatIsEncryptedAsAWhole() {
      Playlist p = two("#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\",IV=0x1\n" + MAP + "\n" + NONE + "\n" + WIDEVINE, "");
      SegmentChecker.Result r = check(net(fill(64), media, media), p, null, 2);
      assertFound(r, "SEGMENT_ENCRYPTED");
      assertEquals("encrypted init section; not probed", r.segments().get(0).error());
    }

    @Test
    void ffprobeMayFailOnEncryptedSamples() {
      SegmentChecker.Result r = new SegmentChecker(net(init, media, media), BROKEN_FFPROBE).check(two(WIDEVINE + "\n" + MAP, ""), null, 1);
      assertFound(r, "SEGMENT_ENCRYPTED");
      assertEquals("encrypted (SAMPLE-AES); ffprobe could not read it", r.segments().get(0).error());
    }

    /** Says what the packets are, and that no frame can be decoded. */
    private Ffprobe cannotDecode(Path dir, String flags) throws Exception {
      return onePacket(dir, "video", "h264", 6, flags);
    }

    /** Encrypted frames can't be decoded, so the container has to say which are key frames. */
    @ParameterizedTest
    @CsvSource({"K__, true, SEGMENT_ENCRYPTED", "___, true, SEGMENT_ENCRYPTED INDEPENDENT_SEGMENT_NO_KEYFRAME",
        "K__, false, DRM_MEDIA_NOT_ENCRYPTED INDEPENDENT_SEGMENT_NO_KEYFRAME"})
    void keyFramesOfEncryptedVideo(String flags, boolean encrypted, String codes, @TempDir Path dir) throws Exception {
      MapFetcher f = net(encrypted ? init : clearInit, DrmMedia.segment(DrmMedia.traf(1, 1)), media);
      SegmentChecker.Result r = new SegmentChecker(f, cannotDecode(dir, flags)).check(two(WIDEVINE + "\n" + MAP, ""), null, 1, true);
      assertFound(r, codes.split(" "));
      assertNotNull(r.segments().get(0).probe());
    }

    /** Three sounds of two seconds each, of which ffprobe finds only the first when they are encrypted. */
    private SegmentChecker.Result sound(Path dir, byte[] entry, String extinf, long lastDuration) throws Exception {
      byte[] header = Fmp4.init(Fmp4.track(1, "soun", Fmp4.AUDIO, 0, entry));
      Fmp4.Sample two = new Fmp4.Sample(2 * Fmp4.AUDIO, Fmp4.KEY, 0, new byte[40]);
      byte[] segment = Fmp4.fragment(Fmp4.traf(1, 0L, two, two, new Fmp4.Sample(lastDuration, Fmp4.KEY, 0, new byte[40])));
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:10", WIDEVINE, MAP, "#EXTINF:" + extinf + ",", "a.m4s");
      return new SegmentChecker(net(header, segment, segment), onePacket(dir, "audio", "ac3", 2, "K__")).check(p, null, 1);
    }

    /** ffprobe looks for frames in the encrypted sound and loses some, but the container has the length of all samples. */
    @ParameterizedTest
    @CsvSource({"6, SEGMENT_ENCRYPTED", "10, SEGMENT_ENCRYPTED SEGMENT_DURATION_MISMATCH", "2, SEGMENT_ENCRYPTED SEGMENT_DURATION_MISMATCH"})
    void theLengthOfEncryptedSound(String extinf, String codes, @TempDir Path dir) throws Exception {
      SegmentChecker.Result r = sound(dir, DrmMedia.encryptedAudio("cbcs", DrmMedia.KEY_A), extinf, 2 * Fmp4.AUDIO);
      assertFound(r, codes.split(" "));
      assertEquals(6.0, r.segments().get(0).probe().mediaDuration());
    }

    /** Without encryption, or when the container doesn't say it, the length is what ffprobe finds. */
    @Test
    void theLengthByFfprobe(@TempDir Path dir) throws Exception {
      SegmentChecker.Result clear = sound(dir, DrmMedia.clearAudio(), "6", 2 * Fmp4.AUDIO);
      assertFound(clear, "DRM_MEDIA_NOT_ENCRYPTED", "SEGMENT_DURATION_MISMATCH");
      assertEquals(2.0, clear.segments().get(0).probe().mediaDuration());
      SegmentChecker.Result unknown = sound(dir, DrmMedia.encryptedAudio("cbcs", DrmMedia.KEY_A), "2", 0);
      assertEquals(2.0, unknown.segments().get(0).probe().mediaDuration());
      assertEquals(List.of(), withCode(unknown.findings(), "SEGMENT_DURATION_MISMATCH"), describe(unknown.findings()));
    }

    /** Real media whose sample entries say that it is encrypted: size, time and codecs are checked as usual. */
    @Test
    void realMediaIsProbedWithoutItsKey() throws Exception {
      assumeFfprobe();
      byte[] real = DrmMedia.encrypt(Fixtures.bytes("fmp4/init.mp4"), "cenc", DrmMedia.KEY_A);
      MapFetcher f = net(real, DrmMedia.seal(Fixtures.bytes("fmp4/seg0.m4s")), DrmMedia.seal(Fixtures.bytes("fmp4/seg1.m4s")));
      String key = DrmMedia.widevineKey("SAMPLE-AES-CTR", DrmMedia.widevine("cenc", DrmMedia.KEY_A));
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", key, MAP, "#EXTINF:2,", "a.m4s", "#EXTINF:4,", "b.m4s");
      SegmentChecker.Result r = new SegmentChecker(f, FfprobeSupport.ffprobe())
          .check(p, variant("BANDWIDTH=400000,CODECS=\"avc1.42c00d,mp4a.40.2\",RESOLUTION=160x90"), 2, true);
      assertFound(r, "SEGMENT_ENCRYPTED", "SEGMENT_DURATION_MISMATCH");
      assertEquals(List.of("h264", "aac"), r.segments().get(0).probe().streams().stream().map(ProbeResult.StreamInfo::codec).toList());
      assertEquals(2.0, r.segments().get(0).probe().mediaDuration(), 0.05);
      assertTrue(r.segments().get(0).protection().encrypted());
    }

    /** Encrypted video whose container has this format and size. */
    private byte[] sealed(String format, int width, int height) {
      byte[] entry = DrmMedia.entry("vide", "encv", DrmMedia.sinf(format, "cbcs", DrmMedia.tenc(DrmMedia.KEY_A, 0x19)));
      return Fmp4.init(Fmp4.video(1, Fmp4.sized(entry, width, height)));
    }

    private SegmentChecker.Result dolbyVision(byte[] header, Ffprobe ffprobe, String resolution) {
      byte[] segment = Fmp4.fragment(Fmp4.traf(1, 0L, new Fmp4.Sample(6 * Fmp4.VIDEO, Fmp4.KEY, 0, Fmp4.nal("26 01", 60))));
      return new SegmentChecker(net(header, segment, segment), ffprobe).check(two(WIDEVINE + "\n" + MAP, ""),
          variant("BANDWIDTH=9000000,CODECS=\"dvh1.05.06\",RESOLUTION=" + resolution), 1);
    }

    /** ffprobe takes it for DV and guesses a size. The container has the real one, or none, which is no mismatch. */
    @ParameterizedTest
    @CsvSource({"dvh1, 1920, 1080, SEGMENT_ENCRYPTED", "dvhe, 1920, 1080, SEGMENT_ENCRYPTED", "dvh1, 0, 0, SEGMENT_ENCRYPTED",
        "dvh1, 1280, 720, SEGMENT_ENCRYPTED RESOLUTION_MISMATCH", "hvc1, 1920, 1080, SEGMENT_ENCRYPTED RESOLUTION_MISMATCH"})
    void encryptedDolbyVision(String format, int width, int height, String codes, @TempDir Path dir) throws Exception {
      SegmentChecker.Result r = dolbyVision(sealed(format, width, height), onePicture(dir, "dvvideo", "720x576"), "1920x1080");
      assertFound(r, codes.split(" "));
      ProbeResult.StreamInfo video = r.segments().get(0).probe().streams().get(0);
      boolean other = format.equals("hvc1");
      assertEquals(other ? "dvvideo" : "hevc", video.codec());
      assertEquals(other ? (Integer) 720 : width == 0 ? null : (Integer) width, video.width());
      assertEquals(other ? (Integer) 576 : height == 0 ? null : (Integer) height, video.height());
    }

    /** The size that ffprobe finds counts when it knows the codec. */
    @Test
    void clearDolbyVision(@TempDir Path dir) throws Exception {
      byte[] header = Fmp4.init(Fmp4.video(1, Fmp4.sized(Fmp4.hevc("dvh1", true), 1280, 720)));
      SegmentChecker.Result r = dolbyVision(header, onePicture(dir, "hevc", "1920x1080"), "1920x1080");
      assertFound(r, "DRM_MEDIA_NOT_ENCRYPTED");
      assertEquals(1920, r.segments().get(0).probe().streams().get(0).width());
    }

    @Test
    void whatTheRealFfprobeSaysAboutDolbyVision() throws Exception {
      assumeFfprobe();
      SegmentChecker.Result r = dolbyVision(sealed("dvh1", 1920, 1080), FfprobeSupport.ffprobe(), "1920x1080");
      assertFound(r, "SEGMENT_ENCRYPTED");
      assertEquals("hevc", r.segments().get(0).probe().streams().get(0).codec());
    }

    @Test
    void onlyTheStreamThatIsNotDvChanges() {
      ProbeResult.StreamInfo sound = new ProbeResult.StreamInfo("audio", "eac3", null, null, null, null, 6, 48_000);
      ProbeResult.StreamInfo hevc = new ProbeResult.StreamInfo("video", "hevc", "Main 10", 640, 360, "25/1", null, null, 25.0, "smpte2084", "progressive");
      ProbeResult.StreamInfo dv = new ProbeResult.StreamInfo("video", "dvvideo", "DV", 720, 576, "25/1", null, null, 25.0, "bt709", "tt");
      ProbeResult.StreamInfo fixed = new ProbeResult.StreamInfo("video", "hevc", null, 1920, 1080, "25/1", null, null, 25.0, null, null);
      ProbeResult.KeyFrames keys = new ProbeResult.KeyFrames(true, 2.0);
      assertEquals(new ProbeResult("mov", 6.0, 1.0, List.of(sound, hevc, fixed), 5.0, 0.5, keys),
          new ProbeResult("mov", 6.0, 1.0, List.of(sound, hevc, dv), 5.0, 0.5, keys).dolbyVision(1920, 1080));
    }

    /** The container is only readable after AES-128 is decrypted. METHOD says nothing about samples then. */
    @Test
    void theContainerInsideOfAes128IsRead() throws Exception {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin?t=1\",IV=0x" + "0".repeat(32),
          "#EXTINF:6,", "a.ts");
      MapFetcher f = new MapFetcher().ok(DIR + "a.ts", aes(KEY, new byte[16], DrmMedia.ts(0xDB, 0xCF)), null)
          .respond(DIR + "k.bin?t=1", c -> new Response(c.uri(), c.uri(), 200, KEY, null, 1, false,
              Map.of("cache-control", List.of("no-store")), null));
      SegmentChecker.Result r = check(f, p, null, 1);
      assertFound(r);
      assertTrue(r.segments().get(0).protection().encrypted());
    }
  }

  // ------------------------------------------------------------------ WebVTT (§3.5)

  @Nested
  class WebVtt {

    private MediaSegment seg(String name) {
      return parse("#EXTM3U", "#EXTINF:2,", name).segments().get(0);
    }

    @Test
    void detection() {
      byte[] plain = "hello".getBytes(StandardCharsets.UTF_8);
      assertTrue(SegmentChecker.isWebVtt(seg("a.vtt"), plain));
      assertTrue(SegmentChecker.isWebVtt(seg("a.WebVTT"), plain));
      assertTrue(SegmentChecker.isWebVtt(seg("a.txt"), "WEBVTT\n".getBytes(StandardCharsets.UTF_8)));
      assertTrue(SegmentChecker.isWebVtt(seg("a"), "﻿WEBVTT\n".getBytes(StandardCharsets.UTF_8)));
      assertFalse(SegmentChecker.isWebVtt(seg("a.ts"), SEG0));
      assertFalse(SegmentChecker.isWebVtt(seg("a.ts"), new byte[0]));
    }

    private List<Finding> vtt(String text) {
      List<Finding> out = new ArrayList<>();
      SegmentChecker.checkWebVtt(text.getBytes(StandardCharsets.UTF_8), null, "u", out);
      return out;
    }

    @Test
    void headerChecks() {
      assertTrue(vtt("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n\n00:00.000 --> 00:01.000\nhi\n")
          .isEmpty());
      assertTrue(vtt("﻿WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n\n").isEmpty());
      Finding none = single(vtt("WEBVTT\n\n00:00.000 --> 00:01.000\nX-TIMESTAMP-MAP in a cue\n"),
          "WEBVTT_NO_TIMESTAMP_MAP");
      assertEquals(Severity.WARNING, none.severity());
      Finding bad = single(vtt("not webvtt"), "WEBVTT_INVALID");
      assertEquals(Severity.ERROR, bad.severity());
      assertEquals("RFC 8216 §3.5", bad.reference());
    }

    @Test
    void subtitleFixturesAreNotProbed() throws Exception {
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      SegmentChecker.Result r = new SegmentChecker(files, BROKEN_FFPROBE).check(disk("media/subs.m3u8"), null, 3);
      assertEquals(3, r.segments().size());
      Finding noMap = single(r.findings(), "WEBVTT_NO_TIMESTAMP_MAP");
      assertTrue(noMap.source().endsWith("sub1.vtt"), noMap.source());
      Finding invalid = single(r.findings(), "WEBVTT_INVALID");
      assertTrue(invalid.source().endsWith("sub2.vtt"), invalid.source());
      assertEquals(2, r.findings().size(), "no PROBE_FAILED: ffprobe must not run on WebVTT " + describe(r.findings()));
      assertTrue(r.segments().stream().allMatch(s -> s.probe() == null && s.error() == null));
    }
  }

  // ------------------------------------------------------------------ probing

  @Nested
  class Probing {

    @Test
    void probeIsAttemptedForMediaAndFailureIsAWarning() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "a.ts");
      SegmentChecker checker = new SegmentChecker(new MapFetcher().ok(DIR + "a.ts", SEG0, null), BROKEN_FFPROBE);
      assertTrue(checker.canProbe());
      SegmentChecker.Result r = checker.check(p, null, 1);
      Finding f = single(r.findings(), "PROBE_FAILED");
      assertEquals(Severity.WARNING, f.severity());
      assertNotNull(r.segments().get(0).error());
      assertFalse(new SegmentChecker(new MapFetcher(), null).canProbe());
    }

    /** Two segments that ffprobe can't read. What it says has another address each time, the number of its process. */
    private List<Finding> unreadable(Path dir, String says) throws Exception {
      Path exe = FakeProgram.write(dir, "ffprobe", "echo \"" + says + "\" >&2", "exit 1");
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "a.ts", "#EXTINF:2,", "b.ts");
      MapFetcher f = new MapFetcher().ok(DIR + "a.ts", SEG0, null).ok(DIR + "b.ts", SEG0, null);
      List<Finding> found = new SegmentChecker(f, new Ffprobe(exe.toString(), Duration.ofSeconds(10))).check(p, null, 2).findings();
      assertEquals(List.of("PROBE_FAILED", "PROBE_FAILED"), codes(found), describe(found));
      return found;
    }

    @Test
    void theSameProblemReadsTheSame(@TempDir Path dir) throws Exception {
      List<Finding> found = unreadable(dir, "[mov,mp4 @ 0x7f$$] moov atom not found");
      assertEquals("ffprobe could not read the segment: ffprobe exited with 1: [mov,mp4] moov atom not found.", found.get(0).message());
      assertEquals(found.get(0).message(), found.get(1).message());
    }

    /** The name of the format is found in what ffprobe really says, and not only in a text that a test makes up. */
    @Test
    void aFormatThatHlsDoesNotHave(@TempDir Path dir) throws Exception {
      for (Finding f : unreadable(dir, "[flv @ 0x7f$$] Format not on whitelist 'mpegts,mov,aac'")) {
        assertTrue(f.message().startsWith("The segment looks like FLV to FFmpeg."), f.message());
      }
    }

    private SegmentChecker.Result realCheck(String playlist, Variant v) throws Exception {
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      return new SegmentChecker(files, FfprobeSupport.ffprobe()).check(disk(playlist), v, 1);
    }

    @Test
    void matchingVariantIsClean() throws Exception {
      assumeFfprobe();
      SegmentChecker.Result r = realCheck("media/valid-media.m3u8",
          variant("BANDWIDTH=200000,CODECS=\"avc1.42c00d,mp4a.40.2\",RESOLUTION=160x90"));
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      ProbeResult probe = r.segments().get(0).probe();
      assertEquals("h264", probe.ofType("video").get(0).codec());
    }

    @Test
    void mismatchedCodecsAndResolution() throws Exception {
      assumeFfprobe();
      SegmentChecker.Result r = realCheck("media/valid-media.m3u8",
          variant("BANDWIDTH=200000,CODECS=\"hvc1.1.6.L93.B0,mp4a.40.2\",RESOLUTION=1280x720"));
      Finding codecs = single(r.findings(), "CODECS_MISMATCH");
      assertTrue(codecs.message().contains("h264 video"), codecs.message());
      Finding res = single(r.findings(), "RESOLUTION_MISMATCH");
      assertTrue(res.message().contains("1280x720") && res.message().contains("160x90"), res.message());
      assertEquals(2, r.findings().size(), "aac is declared, so no audio mismatch: " + describe(r.findings()));
    }

    @Test
    void durationMismatch(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
      assumeFfprobe();
      java.nio.file.Files.copy(Fixtures.path("media/seg0.ts"), dir.resolve("seg0.ts"));
      java.nio.file.Path list = java.nio.file.Files.writeString(dir.resolve("long.m3u8"), Fixtures.lines("#EXTM3U",
          "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6", "#EXTINF:6.0,", "seg0.ts", "#EXT-X-ENDLIST"));
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      Playlist p = PlaylistParser.parse(java.nio.file.Files.readString(list), list.toUri());
      Finding f = single(new SegmentChecker(files, FfprobeSupport.ffprobe()).check(p, null, 1).findings(),
          "SEGMENT_DURATION_MISMATCH");
      assertEquals(Severity.WARNING, f.severity());
    }

    @Test
    void fragmentedMp4UsesDurationMinusStartTime() throws Exception {
      assumeFfprobe();
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      Playlist p = disk("fmp4/index.m3u8");
      SegmentChecker.Result r = new SegmentChecker(files, FfprobeSupport.ffprobe(), SegmentChecker.Sample.FIRST)
          .check(p, variant("BANDWIDTH=400000,CODECS=\"avc1.42c00d,mp4a.40.2\",RESOLUTION=160x90"), 2);
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      ProbeResult second = r.segments().get(1).probe();
      assertTrue(second.startTime() > 1.5, "fragment 2 starts around 2s: " + second.startTime());
      assertTrue(second.duration() > 3.5, "ffprobe reports the fragment end time: " + second.duration());
      assertEquals(2.0, SegmentChecker.mediaDuration(p.segments().get(1), second), 0.1);
    }

    /** ffprobe can't decode a format that it doesn't know, such as Dolby Vision without a base layer. The container says which are key frames. */
    @ParameterizedTest
    @CsvSource({"unknown, K__, false", "unknown, ___, true", "none, K__, false", ", K__, false", ", ___, true", "h264, K__, true"})
    void keyFramesOfAnUnknownFormat(String codec, String flags, boolean found, @TempDir Path dir) throws Exception {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "a.ts");
      SegmentChecker.Result r = new SegmentChecker(new MapFetcher().ok(DIR + "a.ts", SEG0, null), onePacket(dir, "video", codec, 6, flags))
          .check(p, null, 1, true);
      assertEquals(found ? List.of("INDEPENDENT_SEGMENT_NO_KEYFRAME") : List.of(), codes(r.findings()), describe(r.findings()));
      assertEquals(codec, r.segments().get(0).probe().streams().get(0).codec());
    }

    /** With LCEVC, ffprobe only sees the smaller pictures. It takes both, the data and a size that fits. */
    @ParameterizedTest
    @CsvSource({"960x400, 1920x800, true, false", "428x356, 856x356, true, false", "960x400, 1920x800, false, true", "640x360, 1920x1080, true, true",
        "416x240, 340x192, true, true", "1920x540, 1920x1080, true, true", "1920x800, 1920x800, true, false"})
    void picturesThatLcevcMakesLarger(String size, String declared, boolean lcevc, boolean found, @TempDir Path dir) throws Exception {
      String message = lcevc ? LcevcTest.MESSAGE : "06 05 02 5A5A";
      MapFetcher f = new MapFetcher().ok(DIR + "a.ts", LcevcTest.inTs(message), null).ok(DIR + "init.mp4", Fmp4.init(Fmp4.video(1)), null)
          .ok(DIR + "a.m4s", LcevcTest.inMp4(message), null);
      SegmentChecker checker = new SegmentChecker(f, onePicture(dir, "h264", size));
      Variant v = variant("BANDWIDTH=9000000,CODECS=\"avc1.42c00d\",RESOLUTION=" + declared);
      for (String segment : List.of("#EXTINF:6,\na.ts", "#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:6,\na.m4s")) {
        List<Finding> all = checker.check(parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", segment), v, 1).findings();
        assertEquals(found ? List.of("RESOLUTION_MISMATCH") : List.of(), codes(all), segment + describe(all));
      }
    }

    @Test
    void independentSegmentWithoutKeyFrame() throws Exception {
      assumeFfprobe();
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      SegmentChecker checker = new SegmentChecker(files, FfprobeSupport.ffprobe());
      Playlist nokey = disk("media/nokey-media.m3u8");
      Variant v = variant("BANDWIDTH=200000,CODECS=\"avc1.42c00d,mp4a.40.2\",RESOLUTION=160x90");

      List<Finding> declaredByMaster = checker.check(nokey, v, 1, true).findings();
      Finding f = single(declaredByMaster, "INDEPENDENT_SEGMENT_NO_KEYFRAME");
      assertEquals(Severity.ERROR, f.severity());
      assertEquals("RFC 8216 §4.3.5.1", f.reference());
      assertTrue(withCode(declaredByMaster, "RESOLUTION_MISMATCH").isEmpty(),
          "ffprobe reports 0x0 for this segment, which must not count as a mismatch: " + describe(declaredByMaster));

      assertTrue(withCode(checker.check(nokey, v, 1).findings(), "INDEPENDENT_SEGMENT_NO_KEYFRAME").isEmpty(),
          "not declared anywhere: not checked");

      Playlist selfDeclared = PlaylistParser.parse(Fixtures.text("media/nokey-media.m3u8")
          .replace("#EXT-X-VERSION:3", "#EXT-X-VERSION:3\n#EXT-X-INDEPENDENT-SEGMENTS"),
          Fixtures.uri("media/nokey-media.m3u8"));
      assertEquals(1, withCode(checker.check(selfDeclared, v, 1, false).findings(), "INDEPENDENT_SEGMENT_NO_KEYFRAME")
          .size(), "declared by the media playlist itself");

      assertTrue(checker.check(disk("media/valid-media.m3u8"), v, 1, true).findings().isEmpty(),
          "a segment that starts with a key frame stays clean");
    }

    @Test
    void tsFixtureReportsPacketDurationCloseToExtinf() throws Exception {
      assumeFfprobe();
      SegmentChecker.Result r = realCheck("media/valid-media.m3u8", null);
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      ProbeResult probe = r.segments().get(0).probe();
      assertEquals(2.0, probe.mediaDuration(), 0.05);
      assertTrue(Math.abs(probe.avOffset()) < 0.1, "audio and video start together: " + probe.avOffset());
    }

    @Test
    void fragmentedMp4ReportsPacketDurationCloseToExtinf() throws Exception {
      assumeFfprobe();
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      Playlist p = disk("fmp4/index.m3u8");
      SegmentChecker.Result r = new SegmentChecker(files, FfprobeSupport.ffprobe()).check(p, null, 2);
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      for (int i = 0; i < 2; i++) {
        ProbeResult probe = r.segments().get(i).probe();
        assertEquals(2.0, probe.mediaDuration(), 0.05, "segment " + i);
        assertEquals(probe.mediaDuration(), SegmentChecker.mediaDuration(p.segments().get(i), probe), "segment " + i);
        assertTrue(Math.abs(probe.avOffset()) < 0.1, "segment " + i + ": " + probe.avOffset());
      }
    }

    /** media/packed-audio.aac lasts 6.084 s; ffprobe's container duration for it is a bitrate estimate. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void packedAudioMatchingItsExtinfLacksOnlyItsTimestamp(boolean byteRange) throws Exception {
      assumeFfprobe();
      long size = Files.size(Fixtures.path("media/packed-audio.aac"));
      Playlist p = byteRange
          ? PlaylistParser.parse(Fixtures.lines("#EXTM3U", "#EXT-X-VERSION:4", "#EXT-X-TARGETDURATION:6",
              "#EXT-X-BYTERANGE:" + size + "@0", "#EXTINF:6.084,", "packed-audio.aac", "#EXT-X-ENDLIST"),
              Fixtures.uri("media/packed-audio.m3u8"))
          : disk("media/packed-audio.m3u8");
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      SegmentChecker.Result r = new SegmentChecker(files, FfprobeSupport.ffprobe())
          .check(p, variant("BANDWIDTH=64000,CODECS=\"mp4a.40.2\""), 1);
      assertEquals(List.of("AUDIO_TIMESTAMP_MISSING"), codes(r.findings()), describe(r.findings()));
      ProbeResult probe = r.segments().get(0).probe();
      assertEquals(6.084, probe.mediaDuration(), 0.01);
      assertEquals(probe.mediaDuration(), SegmentChecker.mediaDuration(p.segments().get(0), probe));
      assertNull(probe.avOffset());
    }

    @Test
    void packedAudioWithAWrongExtinfIsMeasuredFromPackets(@TempDir Path dir)
        throws Exception {
      assumeFfprobe();
      Files.copy(Fixtures.path("media/packed-audio.aac"), dir.resolve("packed-audio.aac"));
      Path list = Files.writeString(dir.resolve("short.m3u8"), Fixtures.lines("#EXTM3U",
          "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:3", "#EXTINF:3.0,", "packed-audio.aac", "#EXT-X-ENDLIST"));
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      Playlist p = PlaylistParser.parse(Files.readString(list), list.toUri());
      Finding f = single(new SegmentChecker(files, FfprobeSupport.ffprobe()).check(p, null, 1).findings(),
          "SEGMENT_DURATION_MISMATCH");
      assertEquals("EXTINF says 3.000s but the media lasts 6.084s.", f.message());
    }

  }

  // ------------------------------------------------------------------ packet timing (fake ffprobe)

  /** check() with an ffprobe stand-in that prints canned JSON, for packet-timing findings. */
  @Nested
  class PacketTiming {

    @TempDir
    Path dir;

    private final Playlist two = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "a.ts");

    private String t(double seconds) {
      return String.format(Locale.ROOT, "%.6f", seconds);
    }

    private String pkt(int stream, double time, double duration) {
      return "{\"stream_index\":" + stream + ",\"pts_time\":\"" + t(time) + "\",\"dts_time\":\"" + t(time)
          + "\",\"duration_time\":\"" + t(duration) + "\"}";
    }

    /** Video (stream 0) and audio (stream 1), each two packets spanning {@code span} seconds. */
    private String av(double videoStart, double audioStart, double span, String formatDuration) {
      return "{\"format\":{\"format_name\":\"mpegts\",\"duration\":\"" + formatDuration + "\"},"
          + "\"streams\":[{\"index\":0,\"codec_type\":\"video\",\"codec_name\":\"h264\",\"width\":160,\"height\":90},"
          + "{\"index\":1,\"codec_type\":\"audio\",\"codec_name\":\"aac\"},"
          + "{\"index\":2,\"codec_type\":\"data\",\"codec_name\":\"timed_id3\"}],"
          + "\"packets\":[" + pkt(0, videoStart, span / 2) + "," + pkt(1, audioStart, span / 2) + ","
          + pkt(2, videoStart, 0) + "," + pkt(0, videoStart + span / 2, span / 2) + ","
          + pkt(1, audioStart + span / 2, span / 2) + "," + pkt(2, videoStart + 4900, 0) + "]}";
    }

    private Ffprobe fake(String json) throws Exception {
      String name = "probe-" + Integer.toHexString(json.hashCode());
      Path out = Files.writeString(dir.resolve(name + ".json"), json);
      Path exe = FakeProgram.write(dir, name, "cat " + FakeProgram.quoted(out));
      return new Ffprobe(exe.toString(), Duration.ofSeconds(10));
    }

    /** The end of the path becomes part of a file name, where a slash or a NUL is an exception. */
    @ParameterizedTest
    @CsvSource({"/a.ts, .ts", "/a.M4S, .M4S", "/v1.0/12, .seg", "/a.t%00s, .seg", "/a.b%2Fc, .seg", "/a.%2F..%2Fx, .seg",
        "/a.ts%0A, .seg", "/a.%C3%A9, .seg", "/a., .seg", "/a.toolong, .seg", "/, .seg", "'', .seg"})
    void anyPathGivesAUsableFileName(String path, String suffix) throws Exception {
      Path seen = dir.resolve("seen");
      Path exe = FakeProgram.write(dir, "echo-name", "for last; do :; done", "printf '%s\\n' \"$last\" > " + FakeProgram.quoted(seen), "echo '{}'");
      String uri = "http://example.com" + path;
      SegmentChecker.Result r = new SegmentChecker(new MapFetcher().ok(uri, SEG0, "video/mp2t"),
          new Ffprobe(exe.toString(), Duration.ofSeconds(10)))
          .check(parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", uri), null, 1);
      assertEquals(1, r.segments().size());
      String name = Path.of(Files.readString(seen).strip()).getFileName().toString();
      assertTrue(name.matches("hls-analyzer-segment\\d+" + suffix.replace(".", "\\.")), name);
    }

    private SegmentChecker.Result run(String json, Variant v) throws Exception {
      return new SegmentChecker(new MapFetcher().ok(DIR + "a.ts", SEG0, "video/mp2t"), fake(json)).check(two, v, 1);
    }

    @ParameterizedTest
    @CsvSource({"1.5, 1.500s after", "-1.25, 1.250s before", "1.001, 1.001s after", "-3.0, 3.000s before"})
    void audioStartingMoreThanASecondFromTheVideoIsWarned(double offset, String text) throws Exception {
      SegmentChecker.Result r = run(av(10.0, 10.0 + offset, 2.0, "2.0"), null);
      assertEquals(List.of("AV_START_OFFSET"), codes(r.findings()), describe(r.findings()));
      Finding f = r.findings().get(0);
      assertEquals(Severity.WARNING, f.severity());
      assertEquals("Audio starts " + text + " video in this segment; players may stall at the gap or play out of "
          + "sync.", f.message());
      assertEquals(DIR + "a.ts", f.source());
      assertNull(f.reference());
      assertNull(f.line());
      assertEquals(offset, r.segments().get(0).probe().avOffset(), 1e-6);
    }

    @ParameterizedTest
    @ValueSource(doubles = {1.0, -1.0, 0.999, -0.999, 0.0, -0.021333})
    void offsetsUpToOneSecondAreNotWarned(double offset) throws Exception {
      SegmentChecker.Result r = run(av(10.0, 10.0 + offset, 2.0, "2.0"), null);
      assertTrue(r.findings().isEmpty(), offset + " " + describe(r.findings()));
    }

    @Test
    void offsetIsWarnedAlongsideVariantChecks() throws Exception {
      SegmentChecker.Result r = run(av(10.0, 12.0, 2.0, "2.0"),
          variant("BANDWIDTH=2000000,CODECS=\"avc1.42c00d,mp4a.40.2\",RESOLUTION=1280x720"));
      assertEquals(List.of("AV_START_OFFSET", "RESOLUTION_MISMATCH"), codes(r.findings()), describe(r.findings()));
    }

    @Test
    void noOffsetWithoutBothAudioAndVideo() throws Exception {
      String audioOnly = "{\"format\":{\"format_name\":\"aac\",\"duration\":\"2.0\"},"
          + "\"streams\":[{\"index\":0,\"codec_type\":\"audio\",\"codec_name\":\"aac\"}],"
          + "\"packets\":[" + pkt(0, 50.0, 1.0) + "," + pkt(0, 51.0, 1.0) + "]}";
      SegmentChecker.Result r = run(audioOnly, null);
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      assertNull(r.segments().get(0).probe().avOffset());
    }

    @Test
    void timedId3ContainerDurationDoesNotCauseADurationMismatch() throws Exception {
      SegmentChecker.Result r = run(av(10.0, 10.0, 2.0, "4910.000000"), null);
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      ProbeResult probe = r.segments().get(0).probe();
      assertEquals(4910.0, probe.duration());
      assertEquals(2.0, probe.mediaDuration(), 1e-6);
    }

    @Test
    void durationMismatchIsMeasuredFromPackets() throws Exception {
      SegmentChecker.Result r = run(av(10.0, 10.0, 6.0, "2.000000"), null);
      Finding f = single(r.findings(), "SEGMENT_DURATION_MISMATCH");
      assertEquals("EXTINF says 2.000s but the media lasts 6.000s.", f.message());
    }

    @Test
    void withoutPacketsTheContainerDurationIsStillChecked() throws Exception {
      String noPackets = "{\"format\":{\"format_name\":\"mpegts\",\"duration\":\"6.0\"},"
          + "\"streams\":[{\"index\":0,\"codec_type\":\"video\",\"codec_name\":\"h264\"}]}";
      SegmentChecker.Result r = run(noPackets, null);
      assertEquals("EXTINF says 2.000s but the media lasts 6.000s.",
          single(r.findings(), "SEGMENT_DURATION_MISMATCH").message());
    }
  }

  static Playlist disk(String resource) {
    return PlaylistParser.parse(Fixtures.text(resource), Fixtures.uri(resource));
  }
}
