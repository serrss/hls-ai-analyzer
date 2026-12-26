package ai.hlsanalyzer.drm;

import static ai.hlsanalyzer.testutil.DrmMedia.KEY_A;
import static ai.hlsanalyzer.testutil.DrmMedia.KEY_B;
import static ai.hlsanalyzer.testutil.DrmMedia.PLAYREADY;
import static ai.hlsanalyzer.testutil.DrmMedia.WIDEVINE;
import static ai.hlsanalyzer.testutil.DrmMedia.ascii;
import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.clearAudio;
import static ai.hlsanalyzer.testutil.DrmMedia.clearVideo;
import static ai.hlsanalyzer.testutil.DrmMedia.cut;
import static ai.hlsanalyzer.testutil.DrmMedia.encryptedAudio;
import static ai.hlsanalyzer.testutil.DrmMedia.encryptedVideo;
import static ai.hlsanalyzer.testutil.DrmMedia.entry;
import static ai.hlsanalyzer.testutil.DrmMedia.field;
import static ai.hlsanalyzer.testutil.DrmMedia.header;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.init;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.keyGroups;
import static ai.hlsanalyzer.testutil.DrmMedia.kid;
import static ai.hlsanalyzer.testutil.DrmMedia.packet;
import static ai.hlsanalyzer.testutil.DrmMedia.pat;
import static ai.hlsanalyzer.testutil.DrmMedia.playReadyObject;
import static ai.hlsanalyzer.testutil.DrmMedia.pmt;
import static ai.hlsanalyzer.testutil.DrmMedia.pssh;
import static ai.hlsanalyzer.testutil.DrmMedia.segment;
import static ai.hlsanalyzer.testutil.DrmMedia.sinf;
import static ai.hlsanalyzer.testutil.DrmMedia.stream;
import static ai.hlsanalyzer.testutil.DrmMedia.tenc;
import static ai.hlsanalyzer.testutil.DrmMedia.track;
import static ai.hlsanalyzer.testutil.DrmMedia.traf;
import static ai.hlsanalyzer.testutil.DrmMedia.trex;
import static ai.hlsanalyzer.testutil.DrmMedia.ts;
import static ai.hlsanalyzer.testutil.DrmMedia.u16;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;
import static ai.hlsanalyzer.testutil.DrmMedia.widevine;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.drm.Protection.Track;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.TimeLimit;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ProtectionTest {

  private static final Track VIDEO = new Track("video", "avc1", "cbcs", KEY_A, "1:9", true);
  private static final Track AUDIO = new Track("audio", "mp4a", "cbcs", KEY_B, null, true);
  private static final Track CLEAR_VIDEO = new Track("video", "avc1", null, null, null, false);
  private static final Track CLEAR_AUDIO = new Track("audio", "mp4a", null, null, null, false);

  private static Track only(Protection p) {
    assertEquals(1, p.tracks().size(), p.toString());
    return p.tracks().get(0);
  }

  /** One video track with these sample entries, and what the segment says about it. */
  private static Protection video(byte[] segment, byte[]... entries) {
    return Protection.ofMp4(init(track(1, "vide", entries)), segment);
  }

  @Nested
  class InitializationSection {

    @Test
    void encryptedTracks() {
      Protection p = Protection.ofMp4(init(track(1, "vide", encryptedVideo("cbcs", KEY_A)),
          track(2, "soun", encryptedAudio("cbcs", KEY_B))), null);
      assertEquals(List.of(VIDEO, AUDIO), p.tracks());
      assertTrue(p.encrypted());
      assertFalse(p.clear());
    }

    @Test
    void clearTracks() {
      Protection p = Protection.ofMp4(init(track(1, "vide", clearVideo()), track(2, "soun", clearAudio())), null);
      assertEquals(List.of(CLEAR_VIDEO, CLEAR_AUDIO), p.tracks());
      assertTrue(p.clear());
      assertFalse(p.encrypted());
    }

    @Test
    void onlyOneOfTwoTracksIsEncrypted() {
      Protection p = Protection.ofMp4(init(track(1, "vide", encryptedVideo("cbcs", KEY_A)), track(2, "soun", clearAudio())), null);
      assertEquals(List.of(VIDEO, CLEAR_AUDIO), p.tracks());
      assertTrue(p.encrypted());
      assertFalse(p.clear());
    }

    @Test
    void cencHasNoPattern() {
      assertEquals(new Track("video", "avc1", "cenc", KEY_A, null, true),
          only(Protection.ofMp4(init(track(1, "vide", encryptedVideo("cenc", KEY_A))), null)));
    }

    /** The byte is reserved in version 0. */
    @Test
    void patternNeedsVersionOne() {
      byte[] tenc = box("tenc", u32(0), hex("0019 01 08"), hex(KEY_A));
      assertNull(only(video(null, entry("vide", "encv", sinf("hvc1", "cenc", tenc)))).pattern());
      assertEquals("5:5", only(video(null, entry("vide", "encv", sinf("hvc1", "cens", tenc(KEY_A, 0x55))))).pattern());
    }

    @Test
    void codecBoxesBeforeTheProtectionAreSkipped() {
      assertEquals(VIDEO, only(video(null, entry("vide", "encv", box("avcC", new byte[30]), box("pasp", new byte[8]),
          sinf("avc1", "cbcs", tenc(KEY_A, 0x19))))));
    }

    /** {@code isProtected} is 0: there is a scheme, but it isn't used. */
    @Test
    void announcedButNotProtected() {
      byte[] tenc = box("tenc", u32(0), hex("0000 00 00"), new byte[16]);
      Protection p = video(null, entry("vide", "encv", sinf("avc1", "cenc", tenc)));
      assertEquals(new Track("video", "avc1", "cenc", null, null, false), only(p));
      assertTrue(p.clear());
    }

    /** The name of the sample entry already says that the samples are encrypted, so this is never "not encrypted". */
    @Test
    void encryptedWithoutDetails() {
      for (byte[] entry : List.of(entry("vide", "encv"), entry("vide", "encv", box("sinf", box("frma", ascii("avc1")),
          box("schi", tenc(KEY_A)))))) {
        Protection p = video(null, entry);
        assertNotEquals(Boolean.FALSE, only(p).encrypted(), p.toString());
        assertFalse(p.clear(), p.toString());
      }
    }

    /** With a clear lead there is an entry for each part. Only the segments tell which one they use. */
    @Test
    void clearAndEncryptedEntriesAreNotCalledClear() {
      Protection p = video(null, clearVideo(), encryptedVideo("cbcs", KEY_A));
      assertNotEquals(Boolean.FALSE, only(p).encrypted(), p.toString());
      assertFalse(p.clear(), p.toString());
    }

    @Test
    void subtitlesAreNeitherEncryptedNorClear() {
      Protection p = Protection.ofMp4(init(track(1, "text", entry("text", "wvtt")), track(2, "subt", entry("subt", "stpp"))), null);
      assertEquals(List.of(), p.tracks());
      assertFalse(p.encrypted());
      assertFalse(p.clear());
    }

    @Test
    void trackHeaderOfVersionOne() {
      byte[] trak = track(1, "vide", clearVideo(), encryptedVideo("cbcs", KEY_A));
      byte[] tkhd = box("tkhd", u32(0x01000000), new byte[16], u32(9), new byte[68]);
      byte[] long64 = box("trak", tkhd, java.util.Arrays.copyOfRange(trak, 8 + 92, trak.length));
      assertEquals(List.of(VIDEO), Protection.ofMp4(box("moov", long64), segment(traf(9, 2))).tracks());
    }

    @ParameterizedTest
    @CsvSource({"0, 0", "1, 16", "2, 36"})
    void audioEntriesOfQuickTimeHaveMoreFields(int version, int more) {
      byte[] fixed = join(hex("000000000000 0001"), u16(version), new byte[18 + more]);
      byte[] entry = box("enca", fixed, sinf("mp4a", "cbcs", tenc(KEY_B, 0)));
      assertEquals(AUDIO, only(Protection.ofMp4(init(track(1, "soun", entry)), null)));
    }

    /** ISO/IEC 14496-12 §12.2.3: version 1 in an stsd of version 1 is for high sampling rates and has no more fields. */
    @Test
    void audioEntryWithAHighSamplingRate() {
      byte[] entry = box("enca", hex("000000000000 0001 0001"), new byte[18], box("srat", u32(0), u32(96000)),
          sinf("fLaC", "cbcs", tenc(KEY_B, 0)));
      byte[] trak = box("trak", box("tkhd", u32(0), u32(0), u32(0), u32(1), new byte[68]), box("mdia",
          box("hdlr", u32(0), u32(0), ascii("soun"), new byte[13]),
          box("minf", box("stbl", box("stsd", u32(0x01000000), u32(1), entry)))));
      assertEquals(new Track("audio", "fLaC", "cbcs", KEY_B, null, true), only(Protection.ofMp4(box("moov", trak), null)));
    }

    @Test
    void dataOfDrmSystems() {
      byte[] trak = track(1, "vide", encryptedVideo("cbcs", KEY_A));
      Protection p = Protection.ofMp4(box("moov", trak, widevine("cbcs", KEY_A), box("pssh", u32(0), hex(WIDEVINE), u32(99)),
          pssh("00112233-4455-6677-8899-aabbccddeeff", new byte[0], KEY_B)), segment(widevine("cbcs", KEY_B), traf(1, 0)));
      assertEquals(List.of(List.of(KEY_A), List.of(KEY_B), List.of(KEY_B)), p.drm().stream().map(DrmData::keyIds).toList(),
          "the broken box is left out");
      assertEquals(List.of(VIDEO), p.tracks());
    }

    @Test
    void realFileWithoutEncryption() {
      Protection p = Protection.ofMp4(Fixtures.bytes("fmp4/init.mp4"), null);
      assertEquals(List.of("video", "audio"), p.tracks().stream().map(Track::type).toList());
      assertTrue(p.clear());
      assertEquals(List.of(), p.drm());
    }
  }

  @Nested
  class Segments {

    private final byte[] clearLead = init(track(1, "vide", encryptedVideo("cbcs", KEY_A), clearVideo()));

    @Test
    void clearLeadIsToldBySegment() {
      assertEquals(CLEAR_VIDEO, only(Protection.ofMp4(clearLead, segment(traf(1, 2)))));
      assertTrue(Protection.ofMp4(clearLead, segment(traf(1, 2))).clear());
      assertEquals(VIDEO, only(Protection.ofMp4(clearLead, segment(traf(1, 1)))));
      assertEquals(VIDEO, only(Protection.ofMp4(clearLead, segment(traf(1, 0)))), "without a number it is the usual entry");
    }

    @Test
    void theUsualEntryComesFromTheInitializationSection() {
      byte[] trak = track(1, "vide", clearVideo(), encryptedVideo("cbcs", KEY_A));
      assertEquals(VIDEO, only(Protection.ofMp4(box("moov", trak, box("mvex", trex(1, 2))), segment(traf(1, 0)))));
      assertEquals(CLEAR_VIDEO, only(Protection.ofMp4(box("moov", trak, box("mvex", trex(1, 2))), segment(traf(1, 1)))));
    }

    /** ISO/IEC 14496-12 doesn't prescribe the order of the boxes in moov, and some packagers write mvex first. */
    @Test
    void theUsualEntryMayComeBeforeItsTrack() {
      byte[] trak = track(1, "vide", clearVideo(), encryptedVideo("cbcs", KEY_A));
      assertEquals(VIDEO, only(Protection.ofMp4(box("moov", box("mvex", trex(1, 2)), trak), segment(traf(1, 0)))));
    }

    @Test
    void offsetBeforeTheNumberOfTheEntry() {
      byte[] tfhd = box("tfhd", u32(3), u32(1), new byte[8], u32(2));
      assertEquals(CLEAR_VIDEO, only(Protection.ofMp4(clearLead, segment(box("traf", tfhd)))));
    }

    /** One fragment in the clear and the next one encrypted. */
    @Test
    void severalEntriesInOneSegmentCannotBeTold() {
      Protection p = Protection.ofMp4(clearLead, join(segment(traf(1, 2)), segment(traf(1, 1))));
      assertNull(only(p).encrypted());
      assertFalse(p.clear());
      assertFalse(p.encrypted());
    }

    /** Samples in a {@code seig} group have their own key, or none. */
    @Test
    void keyGroupsCannotBeTold() {
      byte[] encrypted = encryptedVideo("cbcs", KEY_A);
      for (Protection p : List.of(video(segment(traf(1, 0, keyGroups(KEY_B))), encrypted),
          video(segment(traf(1, 0, box("sbgp", u32(0), ascii("seig"), u32(1), u32(5), u32(0x10001)))), encrypted),
          Protection.ofMp4(init(track(1, "vide", keyGroups(KEY_B), new byte[][] {encrypted})), segment(traf(1, 0))))) {
        assertEquals(new Track("video", "avc1", "cbcs", null, "1:9", null), only(p));
        assertFalse(p.clear() || p.encrypted());
      }
    }

    @Test
    void otherGroupsDoNotMatter() {
      assertEquals(VIDEO, only(video(segment(traf(1, 0, box("sgpd", u32(0x01000000), ascii("roll"), u32(2), u32(1), u16(1)))),
          encryptedVideo("cbcs", KEY_A))));
    }

    @Test
    void groupsOfOneTrackDoNotCountForAnother() {
      byte[] init = init(track(1, "vide", encryptedVideo("cbcs", KEY_A)), track(2, "soun", encryptedAudio("cbcs", KEY_B)));
      Protection p = Protection.ofMp4(init, segment(traf(1, 0), traf(2, 0, keyGroups(KEY_A))));
      assertEquals(VIDEO, p.tracks().get(0));
      assertNull(p.tracks().get(1).encrypted());
    }

    @Test
    void onlyTracksInTheSegmentCount() {
      byte[] init = init(track(1, "vide", encryptedVideo("cbcs", KEY_A)), track(2, "soun", clearAudio()));
      assertEquals(List.of(CLEAR_AUDIO), Protection.ofMp4(init, segment(traf(2, 0))).tracks());
      assertEquals(List.of(), Protection.ofMp4(init, segment(traf(7, 0))).tracks());
      assertEquals(List.of(), Protection.ofMp4(init, new byte[0]).tracks());
    }

    @Test
    void numberOfAnEntryThatDoesNotExist() {
      for (int n : new int[] {3, Integer.MAX_VALUE, -1}) {
        assertEquals("avc1", only(Protection.ofMp4(clearLead, segment(traf(1, n)))).format());
      }
    }
  }

  @Nested
  class TransportStream {

    @ParameterizedTest
    @CsvSource({"0xDB, video, H.264", "0xCF, audio, AAC", "0xC1, audio, AC-3", "0xC2, audio, E-AC-3"})
    void sampleAesHasItsOwnStreamTypes(String type, String kind, String format) {
      Protection p = Protection.ofTs(ts(Integer.decode(type)));
      assertEquals(new Track(kind, format, "SAMPLE-AES", null, null, true), only(p));
      assertTrue(p.encrypted());
    }

    @ParameterizedTest
    @CsvSource({"0x1B, video, H.264", "0x24, video, HEVC", "0x0F, audio, AAC", "0x11, audio, AAC", "0x81, audio, AC-3",
        "0x87, audio, E-AC-3", "0x03, audio, MP3", "0x04, audio, MP3"})
    void clearStreamTypes(String type, String kind, String format) {
      Protection p = Protection.ofTs(ts(Integer.decode(type)));
      assertEquals(new Track(kind, format, null, null, null, false), only(p));
      assertTrue(p.clear());
    }

    /** 0x15 is timed metadata, 0x86 is SCTE 35. */
    @Test
    void otherStreamsDoNotCount() {
      assertEquals(List.of("H.264", "AAC"), Protection.ofTs(ts(0x15, 0xDB, 0x86, 0xCF, 0x06)).tracks().stream()
          .map(Track::format).toList());
      assertEquals(List.of(), Protection.ofTs(ts(0x15)).tracks());
      assertFalse(Protection.ofTs(ts(0x15)).clear());
    }

    @Test
    void descriptorsAreSkipped() {
      byte[] map = pmt(hex("05 04 7a617664"), join(stream(0xDB, 0x101, hex("0f 04 7a617664")), stream(0x0F, 0x102, new byte[0])));
      Protection p = Protection.ofTs(join(pat(0x100), packet(0x100, map)));
      assertEquals(List.of(true, false), p.tracks().stream().map(Track::encrypted).toList());
    }

    @Test
    void tablesAfterOtherPacketsAndAnAdaptationField() {
      byte[] sdt = packet(0x11, new byte[20]);
      byte[] map = pmt(new byte[0], stream(0xDB, 0x101, new byte[0]));
      byte[] padded = new byte[188];
      byte[] start = join(hex("47 4100 30 07 00 ffffffffffff 00"), map);
      System.arraycopy(start, 0, padded, 0, start.length);
      assertTrue(Protection.ofTs(join(sdt, packet(0x100, map), pat(0x100), sdt, padded)).encrypted());
    }

    @Test
    void networkInformationIsNotAProgram() {
      byte[] pat = packet(0, join(hex("00 b011 0001 c1 00 00 0000 e010 0001 e100"), u32(0)));
      assertTrue(Protection.ofTs(join(pat, packet(0x10, new byte[20]), packet(0x100, pmt(new byte[0],
          stream(0xDB, 0x101, new byte[0]))))).encrypted());
    }

    @Test
    void withoutTablesNothingIsKnown() {
      for (byte[] b : List.of(new byte[0], new byte[188], pat(0x100), packet(0x100, pmt(new byte[0], stream(0xDB, 1, new byte[0]))),
          ascii("not MPEG-TS"))) {
        Protection p = Protection.ofTs(b);
        assertEquals(List.of(), p.tracks());
        assertFalse(p.clear() || p.encrypted());
      }
    }

    @Test
    void realSegmentWithoutEncryption() {
      Protection p = Protection.ofTs(Fixtures.bytes("media/seg0.ts"));
      assertEquals(List.of("H.264", "AAC"), p.tracks().stream().map(Track::format).toList());
      assertTrue(p.clear());
    }
  }

  @Test
  void reportHidesCredentialsAndLeavesOutWhatIsUnknown() throws Exception {
    byte[] object = playReadyObject(header("4.0.0.0", "<KID>" + kid(KEY_A)
        + "</KID><LA_URL>https://license.example.com/rights?token=abcdefghijklmnop1234567890</LA_URL>"));
    Protection p = Protection.ofMp4(box("moov", track(1, "vide", encryptedVideo("cenc", KEY_A)), pssh(PLAYREADY, object)), null)
        .redacted();
    assertFalse(p.toString().contains("abcdefghijklmnop"), p.toString());
    assertEquals("{\"tracks\":[{\"type\":\"video\",\"format\":\"avc1\",\"scheme\":\"cenc\",\"keyId\":\"" + KEY_A
        + "\",\"encrypted\":true}]}", new ObjectMapper().writeValueAsString(new Protection(p.tracks(), List.of())));
  }

  // ---------------------------------------------------------------- robustness

  @Nested
  class Robustness {

    private final byte[] init = init(track(1, "vide", encryptedVideo("cbcs", KEY_A), clearVideo()),
        track(2, "soun", encryptedAudio("cenc", KEY_B)), widevine("cbcs", KEY_A));
    private final byte[] segment = segment(traf(1, 1, keyGroups(KEY_B)), traf(2, 0), widevine("cbcs", KEY_B));
    private final byte[] plain = segment(traf(1, 1), traf(2, 0));
    private final byte[] ts = join(pat(0x100), packet(0x100, pmt(hex("05 04 7a617664"),
        join(stream(0xDB, 0x101, hex("0f 04 7a617664")), stream(0xCF, 0x102, new byte[0])))));

    private Protection soon(Supplier<Protection> s) {
      long start = System.nanoTime();
      Protection p = s.get();
      long millis = (System.nanoTime() - start) / 1_000_000;
      assertTrue(millis < TimeLimit.millis(2000), millis + " ms");
      assertFalse(p.clear() && p.encrypted());
      return p;
    }

    /** What is missing is unknown. It never makes encrypted media look clear. */
    @Test
    void everyCut() {
      for (int n = 0; n < init.length; n++) {
        byte[] b = cut(init, n);
        assertFalse(soon(() -> Protection.ofMp4(b, null)).clear(), "initialization section of " + n + " bytes");
        soon(() -> Protection.ofMp4(b, plain));
      }
      for (byte[] s : List.of(plain, segment)) {
        for (int n = 0; n < s.length; n++) {
          byte[] b = cut(s, n);
          assertFalse(soon(() -> Protection.ofMp4(init, b)).clear(), "segment of " + n + " bytes");
        }
      }
      for (int n = 0; n < ts.length; n++) {
        byte[] b = cut(ts, n);
        assertFalse(soon(() -> Protection.ofTs(b)).clear(), "MPEG-TS of " + n + " bytes");
      }
    }

    @Test
    void changedBytes() {
      Random random = new Random(20261220);
      for (int i = 0; i < 20_000; i++) {
        byte[] a = change(init, random);
        byte[] b = change(segment, random);
        byte[] c = change(ts, random);
        soon(() -> Protection.ofMp4(a, i(random) ? segment : null));
        soon(() -> Protection.ofMp4(init, b));
        soon(() -> Protection.ofMp4(a, b));
        soon(() -> Protection.ofTs(c));
      }
    }

    private boolean i(Random random) {
      return random.nextBoolean();
    }

    private byte[] change(byte[] from, Random random) {
      byte[] b = from.clone();
      for (int k = random.nextInt(4); k >= 0; k--) {
        b[random.nextInt(b.length)] = (byte) random.nextInt(256);
      }
      return b;
    }

    /** Each box gets each of these sizes, one at a time. */
    @ParameterizedTest
    @ValueSource(longs = {0, 1, 7, 8, 9, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFFL})
    void absurdSizes(long size) {
      for (byte[] source : List.of(init, segment)) {
        for (int at = 4; at + 4 <= source.length; at++) {
          if (Bytes.fourCc(source, at).matches("[a-zA-Z0-9]{4}")) {
            byte[] b = source.clone();
            System.arraycopy(u32(size), 0, b, at - 4, 4);
            soon(() -> Protection.ofMp4(b, null));
            soon(() -> Protection.ofMp4(b, b));
            soon(() -> Protection.ofMp4(init, b));
          }
        }
      }
    }

    @Test
    void sizesOf64Bits() {
      byte[] moov = cutFront(init, Bytes.u32(init, 0));
      byte[] body = cutFront(moov, 8);
      byte[] good = join(u32(1), ascii("moov"), u32(0), u32(body.length + 16), body);
      assertEquals(Protection.ofMp4(init, plain), Protection.ofMp4(good, plain));
      for (String size : List.of("0000000000000000", "0000000000000001", "000000000000000f", "00000000ffffffff", "0000000100000000",
          "7fffffffffffffff", "8000000000000000", "ffffffffffffffff", "ffffffff00000010")) {
        byte[] b = join(u32(1), ascii("moov"), hex(size), body);
        soon(() -> Protection.ofMp4(b, plain));
      }
      for (int n = 0; n < 24; n++) {
        byte[] b = cut(good, n);
        assertEquals(List.of(), soon(() -> Protection.ofMp4(b, plain)).tracks());
      }
    }

    private byte[] cutFront(byte[] b, long from) {
      return java.util.Arrays.copyOfRange(b, (int) from, b.length);
    }

    @ParameterizedTest
    @ValueSource(strings = {"moov", "trak", "mdia", "minf", "stbl", "moof", "traf", "sinf", "schi"})
    void deepNesting(String type) {
      byte[] b = new byte[0];
      for (int i = 0; i < 3000; i++) {
        b = join(u32(b.length + 8), ascii(type), b);
      }
      byte[] deep = b;
      soon(() -> Protection.ofMp4(deep, deep));
      soon(() -> video(null, join(u32(deep.length + 86), ascii("encv"), new byte[78], deep)));
    }

    /** Millions of boxes in a megabyte or more. */
    @Test
    void manySmallBoxes() {
      byte[] free = box("free");
      byte[] many = new byte[8 * 1024 * 1024];
      for (int at = 0; at < many.length; at += 8) {
        System.arraycopy(free, 0, many, at, 8);
      }
      soon(() -> Protection.ofMp4(many, null));
      soon(() -> video(null, many));
    }

    @Test
    void manyTablesOfTransportStream() {
      byte[] pat = pat(0x100);
      byte[] many = new byte[188 * 50_000];
      for (int at = 0; at < many.length; at += 188) {
        System.arraycopy(pat, 0, many, at, 188);
      }
      assertEquals(List.of(), soon(() -> Protection.ofTs(many)).tracks());
    }

    /** "Larger ones aren't read", also not when they are in a file. */
    @Test
    void largeDataOfADrmSystemIsNotRead() {
      byte[] large = pssh(WIDEVINE, join(field(2, hex(KEY_A)), field(4, new byte[70_000])));
      assertEquals(List.of(), Protection.ofMp4(box("moov", large), null).drm().stream().map(d -> d.contentId().length()).toList());
    }
  }

  /** A small box takes 32 bytes, so a file of a few megabytes could announce hundreds of thousands of them. */
  @Test
  void theNumberOfDrmBoxesIsLimited() {
    byte[][] many = new byte[5000][];
    java.util.Arrays.fill(many, pssh("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", new byte[0]));
    assertEquals(256, Protection.ofMp4(box("moov", join(many)), null).drm().size());
  }
}
