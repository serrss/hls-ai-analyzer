package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AppleChecker.Loaded;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.ProbeResult.StreamInfo;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a master playlist says about picture and sound, compared with segments of which only ffprobe's answer exists. */
class DeclaredRulesTest {

  private static final String BASE = "https://example.com/";
  private static final String VOD = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n0.ts\n#EXTINF:6,\n1.ts\n#EXTINF:6,\n2.ts\n#EXT-X-ENDLIST\n";
  private static final String LIVE = VOD.replace("#EXT-X-ENDLIST\n", "");
  /** The last segment can be an ad, and the reason for what is declared. */
  private static final String WITH_AD = VOD.replace("#EXTINF:6,\n2.ts", "#EXT-X-DISCONTINUITY\n#EXTINF:6,\n2.ts");

  // ---------------------------------------------------------------- what ffprobe says

  private static StreamInfo video(String codec, String transfer, String fieldOrder, String average, Double measured) {
    return new StreamInfo("video", codec, null, 1920, 1080, average, null, null, measured, transfer, fieldOrder);
  }

  private static StreamInfo sound(String codec, String profile, Integer channels) {
    return new StreamInfo("audio", codec, profile, null, null, "0/0", channels, 48000);
  }

  private static SegmentReport segment(int n, boolean encrypted, StreamInfo... streams) {
    return new SegmentReport(n, BASE + n + ".ts", 200, 1L, 6.0, null, encrypted, new ProbeResult("mpegts", 6.0, n * 6.0, List.of(streams)), null);
  }

  /** One segment for each stream. */
  private static List<SegmentReport> segments(StreamInfo... each) {
    return IntStream.range(0, each.length).mapToObj(i -> segment(i, false, each[i])).toList();
  }

  // ---------------------------------------------------------------- the check

  private static Loaded loaded(String role, String name, String playlist, List<SegmentReport> segments) {
    URI uri = URI.create(BASE + name);
    return new Loaded(role, PlaylistParser.parse(playlist, uri), new Response(uri, uri, 200, new byte[0], null, 1, false), segments, null, null);
  }

  /** Each finding must be as docs/CHECKS.md describes it. */
  private static List<Finding> check(String master, Loaded... loaded) {
    List<Finding> found = DeclaredRules.check(PlaylistParser.parse("#EXTM3U\n" + master, URI.create(BASE + "master.m3u8")), List.of(loaded));
    for (Finding f : found) {
      CheckCatalog.Check c = CheckCatalog.get().find(f.code()).orElseThrow(() -> new AssertionError(f.code() + " isn't documented"));
      assertTrue(c.severity().contains(f.severity().name()), f.code() + " is " + f.severity() + ", documented: " + c.severity());
      assertEquals(c.reference(), f.reference(), f.code());
    }
    return found;
  }

  private static String variant(String attributes) {
    return "#EXT-X-STREAM-INF:BANDWIDTH=9000000" + attributes + "\nv.m3u8\n";
  }

  private static List<Finding> variant(String attributes, String playlist, StreamInfo... each) {
    return check(variant(attributes), loaded("variant", "v.m3u8", playlist, segments(each)));
  }

  private static void clean(List<Finding> found) {
    assertEquals(List.of(), codes(found), describe(found));
  }

  private static Finding one(Severity severity, String code, List<Finding> found) {
    assertEquals(List.of(code), codes(found), describe(found));
    assertEquals(severity, found.get(0).severity(), describe(found));
    return found.get(0);
  }

  @Nested
  class Range {

    private static final String CODE = "VIDEO_RANGE_MISMATCH";

    /** @param declared null without VIDEO-RANGE */
    private List<Finding> of(String declared, String playlist, String... transfers) {
      return variant(declared == null ? "" : ",VIDEO-RANGE=" + declared, playlist, Arrays.stream(transfers)
          .map(t -> video("hevc", t, null, "25/1", 25.0)).toArray(StreamInfo[]::new));
    }

    /** Also in a live stream or beside an ad, because the highest range of all must be declared. */
    @ParameterizedTest
    @CsvSource({", smpte2084, PQ, 'has no VIDEO-RANGE, which means SDR. Players also choose it for screens without HDR'",
        ", arib-std-b67, HLG, 'has no VIDEO-RANGE, which means SDR. Players also choose it for screens without HDR'",
        "SDR, smpte2084, PQ, declares VIDEO-RANGE=SDR. Players also choose it for screens without HDR",
        "SDR, arib-std-b67, HLG, declares VIDEO-RANGE=SDR. Players also choose it for screens without HDR",
        "HLG, smpte2084, PQ, declares VIDEO-RANGE=HLG. Players that can only show HLG choose it"})
    void moreThanDeclared(String declared, String transfer, String real, String says) {
      for (String playlist : List.of(VOD, LIVE, WITH_AD)) {
        String message = one(Severity.ERROR, CODE, of(declared, playlist, transfer)).message();
        assertTrue(message.startsWith("The video is HDR (" + real + "), but the variant " + says), message);
        assertTrue(message.endsWith(" It must be VIDEO-RANGE=" + real + "."), message);
      }
    }

    @ParameterizedTest
    @CsvSource({"PQ, bt709, SDR (bt709)", "PQ, smpte170m, SDR (smpte170m)", "PQ, iec61966-2-1, SDR (iec61966-2-1)", "PQ, iec61966-2.1, SDR (iec61966-2.1)",
        "PQ, bt2020-10, SDR (bt2020-10)", "PQ, bt2020-12, SDR (bt2020-12)", "HLG, bt709, SDR (bt709)", "PQ, arib-std-b67, HLG"})
    void lessThanDeclared(String declared, String transfer, String real) {
      String message = one(Severity.WARNING, CODE, of(declared, VOD, transfer, transfer)).message();
      assertTrue(message.startsWith("The variant declares VIDEO-RANGE=" + declared + ", but the video is " + real + ". "), message);
      clean(of(declared, LIVE, transfer, transfer));
      clean(of(declared, WITH_AD, transfer, transfer));
    }

    /** Nothing comes before it that could be different. */
    @Test
    void aDiscontinuityAtTheBeginning() {
      one(Severity.WARNING, CODE, of("PQ", VOD.replace("#EXTINF:6,\n0.ts", "#EXT-X-DISCONTINUITY\n#EXTINF:6,\n0.ts"), "bt709"));
    }

    @ParameterizedTest
    @CsvSource({", bt709", ", smpte170m", ", bt2020-10", "SDR, bt709", "SDR, iec61966-2-1", "SDR, bt2020-12", "HLG, arib-std-b67", "PQ, smpte2084"})
    void asDeclared(String declared, String transfer) {
      clean(of(declared, VOD, transfer));
    }

    /** HLG can have the name of SDR for old TVs, and its own in a message that ffprobe doesn't always read. */
    @ParameterizedTest
    @ValueSource(strings = {"bt2020-10", "bt2020-12"})
    void hlgWithTheNameOfSdr(String transfer) {
      clean(of("HLG", VOD, transfer));
    }

    /** ffprobe doesn't know it, or it is neither SDR nor HDR. */
    @ParameterizedTest
    @CsvSource({",", "SDR,", "HLG,", "PQ,", ", bt470bg", "PQ, bt470bg", "HLG, linear"})
    void unknownTransfer(String declared, String transfer) {
      clean(of(declared, VOD, transfer));
    }

    /** VIDEO_RANGE_INVALID is about these. */
    @ParameterizedTest
    @ValueSource(strings = {"HDR", "pq", "hlg", ""})
    void valuesThatDoNotExist(String declared) {
      clean(of(declared, VOD, "smpte2084"));
      clean(of(declared, VOD, "bt709"));
    }

    /** Its pictures can be SDR, with what makes them HDR in another layer. */
    @ParameterizedTest
    @ValueSource(strings = {"dvh1.05.06", "dvhe.04.06", "dva1.09.05", "dvav.09.05", "dav1.10.09", "DVH1.05.06"})
    void dolbyVisionOverSdr(String codec) {
      for (String transfer : List.of("bt709", "bt2020-10")) {
        StreamInfo sdr = video("hevc", transfer, null, "25/1", 25.0);
        clean(variant(",VIDEO-RANGE=PQ,CODECS=\"" + codec + ",ec-3\"", VOD, sdr));
        one(Severity.WARNING, CODE, variant(",VIDEO-RANGE=PQ,CODECS=\"hvc1.2.4.L123.B0,ec-3\"", VOD, sdr));
      }
    }

    @Test
    void dolbyVisionOverHdr() {
      one(Severity.ERROR, CODE, variant(",CODECS=\"dvh1.08.06,ec-3\"", VOD, video("hevc", "smpte2084", null, "25/1", 25.0)));
      one(Severity.WARNING, CODE, variant(",VIDEO-RANGE=PQ,CODECS=\"dvh1.08.06,ec-3\"", VOD, video("hevc", "arib-std-b67", null, "25/1", 25.0)));
    }

    @Test
    void theFirstSegmentWithItIsNamed() {
      Finding f = one(Severity.ERROR, CODE, of(null, WITH_AD, "bt709", null, "smpte2084", "smpte2084"));
      assertEquals(BASE + "2.ts", f.source());
      assertNull(f.line());
    }

    /** RFC 8216bis: PQ is also for PQ mixed with SDR or HLG, and HLG for HLG mixed with SDR. */
    @ParameterizedTest
    @CsvSource({"PQ, smpte2084, bt709", "PQ, bt709, smpte2084", "PQ, arib-std-b67, smpte2084", "HLG, bt709, arib-std-b67"})
    void theHighestRangeOfAllSegmentsCounts(String declared, String first, String second) {
      clean(of(declared, VOD, first, second));
    }

    /** The order of the segments must not decide what is reported. */
    @ParameterizedTest
    @CsvSource({"smpte2084, bt709, 0.ts", "bt709, smpte2084, 1.ts"})
    void moreThanDeclaredInOneSegment(String first, String second, String source) {
      assertEquals(BASE + source, one(Severity.ERROR, CODE, of("HLG", VOD, first, second)).source());
    }
  }

  @Nested
  class Rate {

    private static final String MISMATCH = "FRAME_RATE_MISMATCH";
    private static final String MISSING = "FRAME_RATE_MISSING";

    /**
     * @param average  the rate according to ffprobe
     * @param measured the rate according to the times of the packets
     */
    private StreamInfo pictures(double average, Double measured) {
      return video("h264", null, "progressive", Math.round(average * 1000) + "/1000", measured);
    }

    private StreamInfo pictures(double perSecond) {
      return pictures(perSecond, perSecond);
    }

    /** @param declared null without FRAME-RATE */
    private List<Finding> of(String declared, String playlist, StreamInfo... each) {
      return variant(declared == null ? "" : ",FRAME-RATE=" + declared, playlist, each);
    }

    @ParameterizedTest
    @CsvSource({"50, 50", "59.94, 59.94", "60, 60", "30.6, 30.60"})
    void missingAboveThirty(double real, String says) {
      for (String playlist : List.of(VOD, LIVE, WITH_AD)) {
        String message = one(Severity.WARNING, MISSING, of(null, playlist, pictures(real))).message();
        assertTrue(message.startsWith("The video has " + says + " pictures per second, but the variant has no FRAME-RATE. "), message);
      }
    }

    @ParameterizedTest
    @ValueSource(doubles = {15, 25, 29.97, 30, 30.4})
    void missingWhereItCanBeLeftOut(double real) {
      clean(of(null, VOD, pictures(real)));
    }

    /** Also in a live stream or beside an ad, because the highest rate of all must be declared. */
    @ParameterizedTest
    @CsvSource({"25, 30, 30", "25, 50, 50", "29.970, 59.94, 59.94", "30, 60, 60"})
    void moreThanDeclared(String declared, double real, String says) {
      for (String playlist : List.of(VOD, LIVE, WITH_AD)) {
        String message = one(Severity.WARNING, MISMATCH, of(declared, playlist, pictures(real))).message();
        assertTrue(message.startsWith("The video has " + says + " pictures per second, but the variant declares FRAME-RATE=" + declared + ". "), message);
      }
    }

    @ParameterizedTest
    @CsvSource({"30, 25, 25", "50, 25, 25", "59.940, 29.97, 29.97"})
    void lessThanDeclared(String declared, double real, String says) {
      String message = one(Severity.INFO, MISMATCH, of(declared, VOD, pictures(real))).message();
      assertTrue(message.startsWith("The variant declares FRAME-RATE=" + declared + ", but the video has " + says + " pictures per second. "), message);
      clean(of(declared, LIVE, pictures(real)));
      clean(of(declared, WITH_AD, pictures(real)));
    }

    /** No device can play one and not the other. */
    @ParameterizedTest
    @CsvSource({"24, 25", "25, 24", "30, 29.97", "29.970, 30", "23.976, 25", "60, 59.94", "50.000, 50"})
    void almostTheSame(String declared, double real) {
      clean(of(declared, VOD, pictures(real)));
    }

    /** FRAME_RATE_INVALID and VALUE_IMPLAUSIBLE are about these. */
    @ParameterizedTest
    @ValueSource(strings = {"0", "0.000", "fast", "-25", ""})
    void valuesThatAreNoRate(String declared) {
      clean(of(declared, VOD, pictures(60)));
      clean(of(declared, VOD, pictures(10)));
    }

    /** Each packet can be one of the two fields of a picture. Without an order, ffprobe didn't find out what H.264 is. */
    @ParameterizedTest
    @CsvSource({"h264, tt", "h264, bb", "h264, tb", "h264, bt", "h264,", "hevc, tt"})
    void interlaced(String codec, String fieldOrder) {
      StreamInfo fields = video(codec, null, fieldOrder, "50/1", 50.0);
      clean(of("25", VOD, fields));
      clean(of("60", VOD, fields));
      clean(of(null, VOD, fields));
    }

    /** ffprobe has no order for HEVC and AV1. */
    @ParameterizedTest
    @CsvSource({"h264, progressive", "hevc, progressive", "hevc,", "av1,"})
    void progressive(String codec, String fieldOrder) {
      one(Severity.WARNING, MISMATCH, of("25", VOD, video(codec, null, fieldOrder, "50/1", 50.0)));
    }

    /** One of the two numbers is wrong, and nothing says which one. */
    @ParameterizedTest
    @CsvSource({"30, 30, 60", "30, 60, 30", ", 30, 60", ", 60, 30", "25, 25, 50", "25, 50, 25"})
    void ffprobeAndThePacketsDisagree(String declared, double average, double measured) {
      clean(of(declared, VOD, pictures(average, measured)));
    }

    /** MPEG-TS with 30 pictures per second, 3 of 6 seconds missing: ffprobe says 30/1, and the packets are 14.749 per second. */
    @Test
    void aGapInASegment() {
      clean(of("30", VOD, pictures(30, 14.749)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0/0", "N/A", ""})
    void ffprobeHasNoAverage(String average) {
      StreamInfo unsure = video("h264", null, "progressive", average, 60.0);
      clean(of("30", VOD, unsure));
      clean(of(null, VOD, unsure));
    }

    @Test
    void theFastestSegmentCounts() {
      clean(of("50", VOD, pictures(25), pictures(50), pictures(25)));
      Finding f = one(Severity.WARNING, MISMATCH, of("25", VOD, pictures(25), pictures(60), pictures(60), pictures(50)));
      assertEquals(BASE + "1.ts", f.source());
      assertTrue(f.message().startsWith("The video has 60 "), f.message());
      assertNull(f.line());
    }

    /** It could be the one with the most pictures, so nobody knows whether there are fewer than declared. */
    @Test
    void aSegmentThatIsTooShortToTell() {
      StreamInfo few = pictures(50, null);
      clean(of("25", VOD, few));
      clean(of(null, VOD, few));
      clean(of("50", VOD, pictures(25), few));
      assertEquals(BASE + "1.ts", one(Severity.WARNING, MISMATCH, of("25", VOD, few, pictures(50))).source());
    }
  }

  @Nested
  class Channels {

    private static final String CODE = "CHANNELS_MISMATCH";
    private static final StreamInfo STEREO = sound("aac", "LC", 2);
    private static final StreamInfo SURROUND = sound("aac", "LC", 6);

    /** @param declared null without CHANNELS */
    private static String rendition(String group, String uri, String declared) {
      return "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"" + group + "\",NAME=\"English\"" + (uri == null ? "" : ",URI=\"" + uri + "\"")
          + (declared == null ? "" : ",CHANNELS=\"" + declared + "\"") + "\n";
    }

    /** A rendition with a playlist of its own. */
    private List<Finding> of(String declared, String playlist, List<SegmentReport> segments) {
      return check(rendition("a", "a.m3u8", declared) + variant(",AUDIO=\"a\""), loaded("audio", "a.m3u8", playlist, segments));
    }

    private List<Finding> of(String declared, String playlist, StreamInfo... each) {
      return of(declared, playlist, segments(each));
    }

    /** Also in a live stream or beside an ad, because the highest number of all must be declared. */
    @ParameterizedTest
    @CsvSource({"2, 6, 6 channels, 2 channels", "1, 6, 6 channels, 1 channel", "6, 8, 8 channels, 6 channels"})
    void moreThanDeclared(String declared, int real, String has, String needs) {
      for (String playlist : List.of(VOD, LIVE, WITH_AD)) {
        String message = one(Severity.WARNING, CODE, of(declared, playlist, sound("aac", "LC", real))).message();
        assertTrue(message.startsWith("The sound has " + has + ", but the rendition declares CHANNELS=\"" + declared + "\". "), message);
        assertTrue(message.endsWith(" where they need " + needs + "."), message);
      }
    }

    @ParameterizedTest
    @CsvSource({"6, 2, 2 channels", "2, 1, 1 channel", "8, 6, 6 channels"})
    void fewerThanDeclared(String declared, int real, String has) {
      StreamInfo sound = sound("aac", "LC", real);
      String message = one(Severity.WARNING, CODE, of(declared, VOD, sound, sound)).message();
      assertTrue(message.startsWith("The rendition declares CHANNELS=\"" + declared + "\", but the sound has " + has + ". "), message);
      clean(of(declared, LIVE, sound, sound));
      clean(of(declared, WITH_AD, sound, sound));
    }

    @ParameterizedTest
    @CsvSource({"2, 2", "6, 6", "6/-, 6", "2/-/BINAURAL, 2", ", 6"})
    void asDeclaredOrNotDeclared(String declared, int real) {
      clean(of(declared, VOD, sound("aac", "LC", real)));
    }

    /** The number is for objects, and a decoder that doesn't know them finds the plain channels. */
    @ParameterizedTest
    @ValueSource(strings = {"16/JOC", "12/JOC", "2/JOC"})
    void spatialSound(String declared) {
      clean(of(declared, VOD, sound("eac3", null, 6)));
    }

    /** A dash, or nothing, says that it isn't spatial. */
    @ParameterizedTest
    @ValueSource(strings = {"6/-", "6/-/BINAURAL", "6/", "6//BINAURAL"})
    void soundThatIsNotSpatial(String declared) {
      one(Severity.WARNING, CODE, of(declared, VOD, STEREO));
    }

    @Test
    void ac4() {
      clean(of("6", VOD, sound("ac4", null, 2)));
      clean(of("2", VOD, sound("ac4", null, 6)));
    }

    /** One channel and what makes two of it: decoders count it in both ways. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"HE-AACv2", "HE-AAC"})
    void heAac(String profile) {
      clean(of("1", VOD, sound("aac", profile, 2)));
      clean(of("1", VOD, sound("aac", "LC", 2))); // what ffprobe says about HE-AAC v2 in MPEG-TS
      clean(of("2", VOD, sound("aac", profile, 1)));
      one(Severity.WARNING, CODE, of("6", VOD, sound("aac", profile, 2)));
      one(Severity.WARNING, CODE, of("1", VOD, sound("aac", profile, 6)));
      one(Severity.WARNING, CODE, of("1", VOD, sound("mp3", profile, 2)));
    }

    /** Not every decoder reads the part with the seventh and the eighth channel. */
    @Test
    void dolbyDigitalPlus() {
      clean(of("8", VOD, sound("eac3", null, 6)));
      one(Severity.WARNING, CODE, of("8", VOD, sound("ac3", null, 6)));
      one(Severity.WARNING, CODE, of("6", VOD, sound("eac3", null, 2)));
      one(Severity.WARNING, CODE, of("8", VOD, sound("eac3", null, 2)));
      one(Severity.WARNING, CODE, of("2", VOD, sound("eac3", null, 6)));
    }

    @Test
    void encryptedSegments() {
      StreamInfo stereo = sound("mp3", null, 2);
      List<SegmentReport> segments = List.of(segment(0, false, stereo), segment(1, true, stereo));
      clean(of("6", VOD, segments));
      one(Severity.WARNING, CODE, of("1", VOD, segments));
    }

    @Test
    void theHighestNumberOfAllSegmentsCounts() {
      clean(of("6", VOD, STEREO, SURROUND, STEREO));
      Finding f = one(Severity.WARNING, CODE, of("2", VOD, STEREO, sound("aac", "LC", 6), sound("aac", "LC", 6)));
      assertEquals(BASE + "1.ts", f.source());
      assertNull(f.line());
    }

    @Test
    void ffprobeDoesNotKnow() {
      for (Integer unknown : new Integer[] {null, 0}) {
        clean(of("6", VOD, sound("aac", "LC", unknown)));
        one(Severity.WARNING, CODE, of("6", VOD, sound("aac", "LC", unknown), STEREO));
      }
    }

    /** CHANNELS_INVALID is about these. */
    @ParameterizedTest
    @ValueSource(strings = {"stereo", "0", ""})
    void valuesThatAreNoNumber(String declared) {
      clean(of(declared, VOD, SURROUND));
    }

    /** CHANNELS_INVALID says that 5.1 sound has 6 channels, and so does the sound. */
    @ParameterizedTest
    @CsvSource({"5.1, 6", "7.1, 8"})
    void theNameOfALayoutIsNoNumber(String declared, int real) {
      clean(of(declared, VOD, sound("aac", "LC", real)));
    }
  }

  /** A rendition without a playlist of its own. */
  @Nested
  class SoundInTheVariant {

    private final Loaded stereo = loaded("variant", "v.m3u8", VOD, List.of(segment(0, false, video("h264", null, "progressive", "25/1", 25.0), Channels.STEREO)));

    @Test
    void isThatOfTheRendition() {
      clean(check(Channels.rendition("a", null, "2") + variant(",AUDIO=\"a\""), stereo));
      Finding f = one(Severity.WARNING, Channels.CODE, check(Channels.rendition("a", null, "6") + variant(",AUDIO=\"a\""), stereo));
      assertEquals(BASE + "0.ts", f.source());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",AUDIO=\"b\""})
    void ofAnotherGroup(String audio) {
      clean(check(Channels.rendition("a", null, "6") + Channels.rendition("b", null, "2") + variant(audio), stereo));
    }

    /** They have sound of their own, which isn't loaded here. */
    @Test
    void otherRenditionsOfTheGroup() {
      clean(check(Channels.rendition("a", null, "2") + Channels.rendition("a", "surround.m3u8", "6") + variant(",AUDIO=\"a\""), stereo));
    }

    /** CHANNELS_INVALID is about this one. */
    @Test
    void aRenditionThatIsNoSound() {
      clean(check(Channels.rendition("a", null, "6").replace("TYPE=AUDIO", "TYPE=VIDEO") + variant(",AUDIO=\"a\",VIDEO=\"a\""), stereo));
    }

    /** INVALID_URI is about this one. Its sound is somewhere else, too. */
    @Test
    void aRenditionWithAnInvalidAddress() {
      clean(check(Channels.rendition("a", "5.1 sound.m3u8", "6") + variant(",AUDIO=\"a\""), stereo));
    }

    @Test
    void aVariantWithoutSound() {
      clean(check(Channels.rendition("a", null, "6") + variant(",AUDIO=\"a\""), loaded("variant", "v.m3u8", VOD, segments(video("h264", null, "progressive", "25/1", 25.0)))));
    }
  }

  /** Which lines of the master playlist are compared with which media. */
  @Nested
  class Lines {

    private final Loaded hdr = loaded("variant", "v.m3u8", VOD, segments(video("hevc", "smpte2084", null, "50/1", 50.0)));
    private final String right = variant(",VIDEO-RANGE=PQ,FRAME-RATE=50,AUDIO=\"a\"");
    private final String wrong = variant(",VIDEO-RANGE=SDR,FRAME-RATE=25,AUDIO=\"b\"");

    /** One picture with different sound is a line for each. */
    @Test
    void onlyTheSecondLineIsWrong() {
      clean(check(right + right.replace("\"a\"", "\"b\""), hdr));
      List<Finding> found = check(right + wrong, hdr);
      assertEquals(List.of("VIDEO_RANGE_MISMATCH", "FRAME_RATE_MISMATCH"), codes(found), describe(found));
      assertTrue(found.get(0).message().contains("declares VIDEO-RANGE=SDR"), describe(found));
      assertTrue(found.get(1).message().contains("declares FRAME-RATE=25"), describe(found));
    }

    @Test
    void onlyTheSecondRenditionIsWrong() {
      Loaded surround = loaded("audio", "a.m3u8", VOD, segments(Channels.SURROUND));
      clean(check(Channels.rendition("a", "a.m3u8", "6") + Channels.rendition("b", "a.m3u8", "6"), surround));
      Finding f = one(Severity.WARNING, Channels.CODE, check(Channels.rendition("a", "a.m3u8", "6") + Channels.rendition("b", "a.m3u8", "2"), surround));
      assertTrue(f.message().contains("declares CHANNELS=\"2\""), f.message());
    }

    /** A variant with only sound often has the playlist of the rendition, which is loaded once, as that of the variant. */
    @Test
    void aRenditionWithThePlaylistOfAVariant() {
      one(Severity.WARNING, Channels.CODE, check(Channels.rendition("a", "v.m3u8", "6") + variant(",CODECS=\"mp4a.40.2\",AUDIO=\"a\""),
          loaded("variant", "v.m3u8", VOD, segments(Channels.STEREO))));
    }

    @Test
    void otherLines() {
      clean(check(right + wrong.replace("v.m3u8", "other.m3u8"), hdr));
      clean(check(right + Channels.rendition("a", "a.m3u8", "2") + Channels.rendition("b", "b.m3u8", "6"), hdr, loaded("audio", "a.m3u8", VOD, segments(Channels.STEREO))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"iframe", "video", "audio", "subtitles", "captions", "rendition", "media"})
    void playlistsOfAnotherKind(String role) {
      clean(check(wrong, loaded(role, "v.m3u8", VOD, segments(video("hevc", "smpte2084", null, "50/1", 50.0)))));
    }

    /** The master playlist has the address that was asked for, not the one that answered. */
    @Test
    void afterARedirect() {
      Response redirected = new Response(URI.create(BASE + "v.m3u8"), URI.create("https://cdn.example.com/1/v.m3u8"), 200, new byte[0], null, 1, false);
      Loaded l = new Loaded("variant", PlaylistParser.parse(VOD, redirected.finalUri()), redirected, hdr.segments(), null, null);
      assertEquals(2, check(wrong, l).size());
      clean(check(wrong.replace("v.m3u8", "https://cdn.example.com/1/v.m3u8"), l));
    }

    /** Nothing could be named as the place. */
    @Test
    void aPlaylistWithoutAnAddress() {
      clean(check(wrong, new Loaded("variant", PlaylistParser.parse(VOD, null), hdr.response(), hdr.segments(), null, null)));
    }

    @Test
    void segmentsThatWereNotRead() {
      SegmentReport missing = new SegmentReport(0, BASE + "0.ts", 404, null, 6.0, null, false, null, "HTTP 404");
      clean(check(wrong, loaded("variant", "v.m3u8", VOD, null)));
      clean(check(wrong, loaded("variant", "v.m3u8", VOD, List.of())));
      clean(check(wrong, loaded("variant", "v.m3u8", VOD, List.of(missing))));
      clean(check(wrong, loaded("variant", "v.m3u8", VOD, List.of(segment(0, false)))));
      clean(check(wrong));
      assertEquals(BASE + "1.ts", check(wrong, loaded("variant", "v.m3u8", VOD, List.of(missing, segment(1, false, video("hevc", "smpte2084", null, "50/1", 50.0)))))
          .get(0).source());
    }
  }
}
