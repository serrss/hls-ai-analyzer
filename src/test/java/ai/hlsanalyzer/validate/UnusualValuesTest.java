package ai.hlsanalyzer.validate;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Misspelled, empty, repeated and implausible values: each mistake, and what is close to it but allowed. */
class UnusualValuesTest {

  private static final String AUDIO_ONLY = "#EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS=\"mp4a.40.2\"";

  /** What a low-latency playlist needs apart from its parts. */
  private static final String LL = "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3\n#EXT-X-PART-INF:PART-TARGET=1\n"
      + "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z";

  private static List<Finding> check(String playlist) {
    return PlaylistValidator.validate(Fixtures.parse(playlist.split("\n")));
  }

  private static void only(String playlist, String... codes) {
    List<Finding> f = check(playlist);
    assertEquals(Stream.of(codes).sorted().toList(), codes(f).stream().sorted().toList(), () -> playlist + "\n" + describe(f));
  }

  private static void clean(String playlist) {
    only(playlist);
  }

  private static Finding one(String playlist, String code, Severity severity, int line) {
    only(playlist, code);
    Finding f = check(playlist).get(0);
    assertEquals(severity, f.severity(), f.message());
    assertEquals(line, f.line(), f.message());
    return f;
  }

  /** Tags from line 4 on. */
  private static String vod(int version, int target, String... body) {
    return live(version, target, body) + "\n#EXT-X-ENDLIST";
  }

  private static String live(int version, int target, String... body) {
    return "#EXTM3U\n#EXT-X-VERSION:" + version + "\n#EXT-X-TARGETDURATION:" + target + "\n" + String.join("\n", body);
  }

  private static String master(String... body) {
    return "#EXTM3U\n" + String.join("\n", body);
  }

  private static String segments(int count, Object seconds) {
    return IntStream.range(0, count).mapToObj(i -> "#EXTINF:" + seconds + ",\n" + i + ".ts").collect(Collectors.joining("\n"));
  }

  private static String range(String range, String uri) {
    return "#EXTINF:6,\n" + (range == null ? "" : "#EXT-X-BYTERANGE:" + range + "\n") + uri;
  }

  @Nested
  class Attributes {

    @Test
    void misspelled() {
      Finding f = one(master("#EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS=\"mp4a.40.2\",AVERAGE-BANDWITH=1", "a.m3u8"),
          "ATTRIBUTE_MISSPELLED", Severity.WARNING, 2);
      assertTrue(f.message().contains("AVERAGE-BANDWITH. Is it AVERAGE-BANDWIDTH?"), f.message());
    }

    @Test
    void theSameInEveryVariantIsOneFinding() {
      String variant = "#EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS=\"mp4a.40.2\",AVERAGE-BANDWITH=1\n";
      Finding f = one(master(variant + "a.m3u8", variant + "b.m3u8"), "ATTRIBUTE_MISSPELLED", Severity.WARNING, 2);
      assertTrue(f.message().contains("(2x)"), f.message());
    }

    @ParameterizedTest
    @ValueSource(strings = {"NAME=\"a\"", "LANGUAGE=\"en\"", "BITRATE=128", "FOO=1"})
    void unknown(String attribute) {
      one(master(AUDIO_ONLY + "," + attribute, "a.m3u8"), "ATTRIBUTE_UNKNOWN", Severity.INFO, 2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"X-BANDWITH=1", "X-COM-EXAMPLE-ID=\"1\"", "PROGRAM-ID=1", "SCORE=1.5", "HDCP-LEVEL=NONE",
        "ALLOWED-CPC=\"com.example:A\"", "STABLE-VARIANT-ID=\"a\"", "PATHWAY-ID=\"CDN-A\"", "SUPPLEMENTAL-CODECS=\"a/b\""})
    void allowedAtAVariant(String attribute) {
      clean(master(AUDIO_ONLY + "," + attribute, "a.m3u8"));
    }

    /** The original is there too, so the other one is no slip of the pen. */
    @Test
    void aSimilarNameBesidesTheRightOne() {
      only(vod(5, 6, "#EXT-X-KEY:METHOD=AES-128,URI=\"k\",URL=\"k\"", segments(1, 6)), "ATTRIBUTE_UNKNOWN");
      only(vod(5, 6, "#EXT-X-KEY:METHOD=AES-128,URL=\"k\"", segments(1, 6)), "ATTRIBUTE_MISSPELLED", "KEY_MISSING_URI");
    }

    @ParameterizedTest
    @CsvSource({"URL, URI, true", "UIR, URI, true", "UL, URI, false", "CODEC, CODECS, true", "BANDWITDH, BANDWIDTH, true",
        "BNDWITH, BANDWIDTH, true", "BNDWIT, BANDWIDTH, false", "'', URI, false", "URI, URI, true", "ID, IV, true"})
    void howSimilar(String a, String b, boolean similar) {
      assertEquals(similar, AttributeRules.similar(a, b));
      assertEquals(similar, AttributeRules.similar(b, a));
    }

    @Test
    void noNameOfATagIsSimilarToNothing() {
      AttributeRules.all().forEach((tag, names) -> {
        assertFalse(names.isEmpty(), tag);
        assertTrue(AttributeRules.hasAttributes(tag));
      });
    }

    @Test
    void namesOfInterstitials() {
      String date = "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z\n#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T12:00:00Z\",";
      String apple = "CLASS=\"com.apple.hls.interstitial\",DURATION=6,X-ASSET-URI=\"https://ads.example.com/a.m3u8\",";
      only(vod(3, 6, date + apple + "X-RESUME-OFFSET=0,X-PLAYOUT-LIMT=6", segments(2, 6)), "ATTRIBUTE_MISSPELLED");
      clean(vod(3, 6, date + apple + "X-RESUME-OFFSET=0,X-COM-EXAMPLE-ID=\"7\"", segments(2, 6)));
      clean(vod(3, 6, date + "CLASS=\"com.example.ad\",X-RESUME-OFSET=0", segments(2, 6)));
    }

    /** X-SKIP is two letters from X-SNAP, but every name with X- is free to use (RFC 8216bis 4.4.5.1). */
    @Test
    void anOwnShortNameOfAnInterstitialIsNotMisspelled() {
      clean(vod(3, 6, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z", "#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T12:00:00Z\","
          + "CLASS=\"com.apple.hls.interstitial\",DURATION=6,X-ASSET-URI=\"https://ads.example.com/a.m3u8\",X-RESUME-OFFSET=0,X-SKIP=5", segments(2, 6)));
    }

    @Test
    void emptyWhereTheTagNeedsIt() {
      one(master("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"E\",URI=\"\"", AUDIO_ONLY + ",AUDIO=\"a\"", "a.m3u8"),
          "ATTRIBUTE_EMPTY", Severity.ERROR, 2);
    }

    @Test
    void emptyWhereItCouldBeLeftOut() {
      one(master("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"E\",URI=\"e.m3u8\",LANGUAGE=\"\"", AUDIO_ONLY + ",AUDIO=\"a\"", "a.m3u8"),
          "ATTRIBUTE_EMPTY", Severity.WARNING, 2);
    }

    /** RFC 8216bis allows it for these two. */
    @Test
    void mayBeEmpty() {
      clean(vod(8, 6, "#EXT-X-DEFINE:NAME=\"dir\",VALUE=\"\"", "#EXTINF:6,", "{$dir}a.ts"));
      clean(live(10, 4, "#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=24,CAN-SKIP-DATERANGES=YES", "#EXT-X-MEDIA-SEQUENCE:9",
          "#EXT-X-SKIP:SKIPPED-SEGMENTS=3,RECENTLY-REMOVED-DATERANGES=\"\"", segments(6, 4)));
    }

    /** GROUP_NOT_FOUND or KEY_NONE_WITH_ATTRIBUTES says the same again. */
    @ParameterizedTest
    @ValueSource(strings = {"AUDIO", "SUBTITLES", "VIDEO", "CLOSED-CAPTIONS"})
    void anEmptyGroupIsOneMistake(String name) {
      assertEquals(1, check(master(AUDIO_ONLY + "," + name + "=\"\"", "a.m3u8")).size());
    }
  }

  @Nested
  class ByteRanges {

    @Test
    void missing() {
      one(vod(4, 6, range("500@0", "a.ts"), range(null, "a.ts")), "BYTERANGE_MISSING", Severity.WARNING, 8);
      one(vod(4, 6, range(null, "a.ts"), range("500@0", "a.ts")), "BYTERANGE_MISSING", Severity.WARNING, 5);
    }

    @Test
    void overlap() {
      one(vod(4, 6, range("500@0", "a.ts"), range("500@499", "a.ts")), "BYTERANGE_OVERLAP", Severity.WARNING, 9);
    }

    @Test
    void allowed() {
      clean(vod(4, 6, range("500@0", "a.ts"), range("500@500", "a.ts"), range("500", "a.ts"), range("500@9000", "a.ts")));
      clean(vod(4, 6, range("500@0", "a.ts"), range(null, "b.ts"), range("500@499", "c.ts")));
      clean(vod(3, 6, range(null, "a.ts"), range(null, "a.ts"))); // a slate again and again
      clean(vod(4, 6, range("500@0", "a.ts"), range("500@0", "a.ts")));
      clean(vod(4, 6, range("500@1000", "a.ts"), range("500@0", "a.ts"))); // in another order
    }

    @Test
    void iFramesInOneFile() {
      clean(vod(5, 6, "#EXT-X-I-FRAMES-ONLY", "#EXT-X-MAP:URI=\"a.mp4\",BYTERANGE=\"700@0\"", range("5000@700", "a.mp4"),
          range("4000@90000", "a.mp4"), range("4500@180000", "a.mp4")));
    }

    /** after a discontinuity, the same media may be there again, as in a clip that starts a bit earlier. */
    @Test
    void aDiscontinuityMayGoBackInTheFile() {
      clean(vod(4, 6, range("1000@0", "a.ts"), "#EXT-X-DISCONTINUITY", range("500@500", "a.ts")));
    }

    /** a segment with EXT-X-GAP isn't loaded, so it has no range to forget. */
    @Test
    void aGapNeedsNoRange() {
      clean(vod(8, 6, range("1000@0", "a.ts"), "#EXT-X-GAP", range(null, "a.ts"), range("1000@2000", "a.ts")));
    }

    /** found once with the segment before and once with the one after it. */
    @Test
    void oneMissingRangeIsOneFinding() {
      only(vod(4, 6, range("1000@0", "a.ts"), range(null, "a.ts"), range("1000@2000", "a.ts")), "BYTERANGE_MISSING");
    }

    /** BYTERANGE_MISSING too, although the tag is there. */
    @Test
    void anInvalidRangeIsNotMissing() {
      only(vod(4, 6, range("1000@0", "a.ts"), range("abc", "a.ts")), "BYTERANGE_INVALID");
    }

    /** BYTERANGE_MISSING_OFFSET and BYTERANGE_MISSING for the one tag that isn't there. */
    @Test
    void aRangeWithoutAStartAfterAWholeFileIsOneMistake() {
      assertEquals(1, check(vod(4, 6, range(null, "a.ts"), range("1000", "a.ts"))).size());
    }
  }

  @Nested
  class InitSections {

    @ParameterizedTest
    @ValueSource(strings = {"a.m4s", "a.mp4", "a.CMFV", "a.m4s?x=1", "https://cdn.example.com/a.cmfa#f"})
    void missing(String uri) {
      one(vod(6, 6, "#EXTINF:6,", uri), "MAP_MISSING", Severity.WARNING, 5);
      clean(vod(6, 6, "#EXT-X-MAP:URI=\"i.mp4\"", "#EXTINF:6,", uri));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a.ts", "a.aac", "a.vtt", "a.ts?file=b.mp4", "movie.mp4/a.ts", "movie.mp4.ts", "mp4"})
    void notNeeded(String uri) {
      clean(vod(6, 6, "#EXTINF:6,", uri));
    }

    @Test
    void tooLateForTheFirstSegment() {
      Finding f = one(vod(6, 6, "#EXTINF:6,", "1.m4s", "#EXT-X-MAP:URI=\"i.mp4\"", "#EXTINF:6,", "2.m4s"), "MAP_MISSING",
          Severity.WARNING, 5);
      assertTrue(f.message().startsWith("1 segment(s)"), f.message());
    }

    @Test
    void gapsAndDeltaUpdates() {
      clean(vod(8, 6, "#EXT-X-GAP", "#EXTINF:6,", "1.m4s", segments(1, 6)));
      clean(live(9, 4, "#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=24", "#EXT-X-MEDIA-SEQUENCE:9", "#EXT-X-SKIP:SKIPPED-SEGMENTS=9",
          segments(6, 4).replace(".ts", ".m4s")));
    }

    @Test
    void aMapStaysAfterADiscontinuity() {
      clean(vod(6, 6, "#EXT-X-MAP:URI=\"i.mp4\"", "#EXTINF:6,", "1.m4s", "#EXT-X-DISCONTINUITY", "#EXTINF:6,", "2.m4s"));
    }

    @Test
    void aMapWithoutUriIsOneMistake() {
      only(vod(6, 6, "#EXT-X-MAP:BYTERANGE=\"10@0\"", "#EXTINF:6,", "1.m4s"), "MAP_MISSING_URI");
    }
  }

  @Nested
  class Starts {

    @ParameterizedTest
    @CsvSource({"12, false", "13, false", "13.001, true", "-13, false", "-13.001, true", "0, false", "-0, false"})
    void insideARecording(String offset, boolean outside) {
      only(vod(3, 6, "#EXT-X-START:TIME-OFFSET=" + offset, segments(2, 6)),
          outside ? new String[] {"START_OUTSIDE_PLAYLIST"} : new String[0]);
    }

    @ParameterizedTest
    @CsvSource({"-18, false", "-17.9, true", "-24, false", "6, false", "6.1, true", "0, false", "-0.5, true"})
    void nearTheLiveEdge(String offset, boolean near) {
      only(live(3, 6, "#EXT-X-START:TIME-OFFSET=" + offset, segments(4, 6)),
          near ? new String[] {"START_NEAR_LIVE_EDGE"} : new String[0]);
    }

    @Test
    void whereItCannotBeKnown() {
      clean(master("#EXT-X-START:TIME-OFFSET=9000", AUDIO_ONLY, "a.m3u8"));
      clean(live(9, 4, "#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=24", "#EXT-X-START:TIME-OFFSET=-60", "#EXT-X-SKIP:SKIPPED-SEGMENTS=20",
          segments(6, 4)));
    }

    /** With parts, players are closer to the edge than three segments. */
    @Test
    void lowLatency() {
      clean(live(9, 4, "#EXT-X-START:TIME-OFFSET=-3", LL, segments(4, 4),
          "#EXT-X-PART:DURATION=1,URI=\"4.0.ts\""));
    }

    @Test
    void anInvalidOffsetIsOneMistake() {
      only(vod(3, 6, "#EXT-X-START:TIME-OFFSET=abc", segments(1, 6)), "START_INVALID_TIME_OFFSET");
    }
  }

  @Nested
  class Repeated {

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-INDEPENDENT-SEGMENTS", "#EXT-X-START:TIME-OFFSET=0", "#EXT-X-I-FRAMES-ONLY"})
    void tagsOfThePlaylist(String tag) {
      one(vod(4, 6, tag, tag, segments(1, 6)), "TAG_DUPLICATE", Severity.ERROR, 5);
      clean(vod(4, 6, tag, segments(1, 6)));
    }

    @Test
    void twoPlaylistsInOneFile() {
      one("#EXTM3U\n#EXT-X-TARGETDURATION:6\n" + segments(1, 6) + "\n#EXTM3U\n#EXT-X-ENDLIST", "TAG_DUPLICATE", Severity.WARNING, 5);
    }

    @Test
    void iFrameVariants() {
      String i = "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=90000,CODECS=\"avc1.4d401e\",RESOLUTION=640x360,URI=\"i%s.m3u8\"";
      one(master(AUDIO_ONLY, "a.m3u8", i.formatted(1), i.formatted(1)), "TAG_DUPLICATE", Severity.WARNING, 5);
      clean(master(AUDIO_ONLY, "a.m3u8", i.formatted(1), i.formatted(2)));
    }

    private String parts(String... tail) {
      return live(9, 4, LL, segments(3, 4), String.join("\n", tail));
    }

    @Test
    void partsAndReports() {
      String part = "#EXT-X-PART:DURATION=1,URI=\"4.0.ts\"";
      one(parts(part, part), "TAG_DUPLICATE", Severity.WARNING, 14);
      String report = "#EXT-X-RENDITION-REPORT:URI=\"b.m3u8\",LAST-MSN=3";
      one(parts(report, report), "TAG_DUPLICATE", Severity.WARNING, 14);
      clean(parts(report, report.replace("b.m3u8", "c.m3u8")));
      String next = "#EXT-X-PART:DURATION=1,URI=\"4.ts\",BYTERANGE=\"100%s\"";
      clean(parts(next.formatted("@0"), next.formatted(""), next.formatted("")));
      only(parts(next.formatted("@0"), next.formatted("@0")), "TAG_DUPLICATE");
    }

    /** parts that are missing may share an address, because nobody loads it. */
    @Test
    void missingPartsMayShareAnAddress() {
      String gap = "#EXT-X-PART:DURATION=1,URI=\"gap.ts\",GAP=YES";
      clean(parts(gap, gap));
    }

    @Test
    void tagsOfASegment() {
      String date = "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:0%dZ";
      one(vod(3, 6, date.formatted(0), date.formatted(0), segments(1, 6)), "SEGMENT_TAG_DUPLICATE", Severity.WARNING, 5);
      clean(vod(3, 6, date.formatted(0), "#EXTINF:6,", "1.ts", date.formatted(6), "#EXTINF:6,", "2.ts"));
      only(vod(4, 6, "#EXT-X-BYTERANGE:9@0", range("9@0", "a.ts")), "SEGMENT_TAG_DUPLICATE");
      clean(vod(4, 6, "#EXTINF:6,", date.formatted(0), "#EXT-X-BYTERANGE:9@0", "a.ts"));
    }

    @Test
    void sessionData() {
      String data = "#EXT-X-SESSION-DATA:DATA-ID=\"com.example.t\",VALUE=\"%s\"%s";
      one(master(data.formatted("a", ""), data.formatted("b", ""), AUDIO_ONLY, "a.m3u8"), "SESSION_DATA_DUPLICATE", Severity.ERROR, 3);
      clean(master(data.formatted("a", ""), data.formatted("a", ",LANGUAGE=\"en\""), data.formatted("a", ",LANGUAGE=\"de\""),
          AUDIO_ONLY, "a.m3u8"));
    }

    @Test
    void sessionKeys() {
      String key = "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"%s\",KEYFORMAT=\"%s\"";
      one(master(key.formatted("a", "f"), key.formatted("a", "f"), AUDIO_ONLY, "a.m3u8"), "SESSION_KEY_DUPLICATE", Severity.ERROR, 3);
      clean(master(key.formatted("a", "f"), key.formatted("a", "g"), key.formatted("b", "f"), AUDIO_ONLY, "a.m3u8"));
    }

    @Test
    void variables() {
      String define = "#EXT-X-DEFINE:NAME=\"%s\",VALUE=\"x\"";
      one(vod(8, 6, define.formatted("a"), define.formatted("a"), segments(1, 6)), "DEFINE_DUPLICATE", Severity.ERROR, 5);
      clean(vod(8, 6, define.formatted("a"), define.formatted("A"), segments(1, 6)));
    }

    /** DEFINE_DUPLICATE again for the single tag that UNDEFINED_VARIABLE is about. */
    @Test
    void oneTagIsNoDuplicateOfItself() {
      only(vod(8, 6, "#EXT-X-DEFINE:NAME=\"a\",VALUE=\"b\",IMPORT=\"a\"", segments(1, 6)), "UNDEFINED_VARIABLE");
    }
  }

  @Nested
  class Definitions {

    @ParameterizedTest
    @ValueSource(strings = {"VALUE=\"b\"", "NAME=\"a\"", "NAME=\"a\",VALUE=\"b\",IMPORT=\"c\""})
    void incomplete(String attributes) {
      one(vod(8, 6, "#EXT-X-DEFINE:" + attributes, segments(1, 6)), "UNDEFINED_VARIABLE", Severity.ERROR, 4);
    }
  }

  @Nested
  class LiveNumbers {

    @ParameterizedTest
    @CsvSource({"10, 2, 3, true", "10, 2.001, 3, false", "9, 1, 3, false", "10, 2, 2, false", "60, 12, 2, true", "59, 6, 2, false"})
    void targetDurationOfARecording(int target, String seconds, int count, boolean tooLong) {
      String playlist = vod(3, target, segments(count, seconds));
      if (tooLong) {
        one(playlist, "TARGETDURATION_TOO_LONG", Severity.INFO, 3);
      } else {
        clean(playlist);
      }
    }

    @Test
    void targetDurationOfALiveStream() {
      one(live(3, 10, segments(15, 2)), "TARGETDURATION_TOO_LONG", Severity.WARNING, 3);
      clean(live(3, 10, segments(15, 2), "#EXTINF:9,", "long.ts"));
      clean(vod(4, 10, "#EXT-X-I-FRAMES-ONLY", segments(5, 1)));
    }

    /** LIVE_WINDOW_TOO_SHORT too, though only the target duration is wrong. */
    @Test
    void aTargetDurationInMillisecondsIsOneMistake() {
      only(live(3, 6000, segments(4, 6)), "TARGETDURATION_TOO_LONG");
    }

    @ParameterizedTest
    @CsvSource({"HOLD-BACK=30, false", "HOLD-BACK=30.1, true", "HOLD-BACK=18, false", "HOLD-BACK=18000, true"})
    void holdBack(String attribute, boolean tooLong) {
      only(live(3, 6, "#EXT-X-SERVER-CONTROL:" + attribute, "#EXT-X-MEDIA-SEQUENCE:7", segments(4, 6)),
          tooLong ? new String[] {"LL_HOLD_BACK_TOO_LONG"} : new String[0]);
      clean(vod(3, 6, "#EXT-X-SERVER-CONTROL:" + attribute, segments(4, 6)));
    }

    /** an event has all of its media, so it is short at first. HOLD-BACK has no upper limit in RFC 8216bis. */
    @Test
    void holdBackOfAnEventThatHasJustBegun() {
      clean(live(3, 6, "#EXT-X-PLAYLIST-TYPE:EVENT", "#EXT-X-SERVER-CONTROL:HOLD-BACK=30", segments(3, 6)));
    }
  }

  @Nested
  class Variants {

    @ParameterizedTest
    @CsvSource({"BANDWIDTH=999, true", "BANDWIDTH=1000, false", "BANDWIDTH=0, true", "BANDWIDTH=1000000000, false",
        "BANDWIDTH=1000000001, true", "'BANDWIDTH=128000,AVERAGE-BANDWIDTH=999', true", "'BANDWIDTH=128000,AVERAGE-BANDWIDTH=1000', false",
        "'BANDWIDTH=128000,FRAME-RATE=0.999', true", "'BANDWIDTH=128000,FRAME-RATE=1', false", "'BANDWIDTH=128000,FRAME-RATE=300', false",
        "'BANDWIDTH=128000,FRAME-RATE=300.1', true"})
    void implausible(String attributes, boolean odd) {
      String playlist = master("#EXT-X-STREAM-INF:" + attributes + ",CODECS=\"mp4a.40.2\"", "a.m3u8");
      if (odd) {
        one(playlist, "VALUE_IMPLAUSIBLE", Severity.WARNING, 2);
      } else {
        clean(playlist);
      }
    }

    /** 160x90 with 30 pictures has 5,184,000 bits a second, and 10,000,000 are for sound. */
    @ParameterizedTest
    @CsvSource({"15184000, false", "15184001, true"})
    void moreThanWithoutCompression(long bandwidth, boolean odd) {
      only(master("#EXT-X-STREAM-INF:BANDWIDTH=" + bandwidth + ",RESOLUTION=160x90,FRAME-RATE=30,CODECS=\"avc1.42c00d\"", "a.m3u8"),
          odd ? new String[] {"VALUE_IMPLAUSIBLE"} : new String[0]);
    }

    @Test
    void severalOddNumbersOfAVariantAreOneFinding() {
      only(master("#EXT-X-STREAM-INF:BANDWIDTH=800,AVERAGE-BANDWIDTH=700,FRAME-RATE=30000,CODECS=\"mp4a.40.2\"", "a.m3u8"),
          "VALUE_IMPLAUSIBLE");
    }

    @Test
    void iFrameVariants() {
      only(master(AUDIO_ONLY, "a.m3u8", "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=90,URI=\"i.m3u8\""), "VALUE_IMPLAUSIBLE");
    }

    @ParameterizedTest
    @CsvSource({"0, true", "0.0, true", "-1, true", "abc, true", "0.01, false", "3, false"})
    void score(String score, boolean invalid) {
      String playlist = master(AUDIO_ONLY + ",SCORE=" + score, "a.m3u8");
      if (invalid) {
        one(playlist, "SCORE_INVALID", Severity.ERROR, 2);
      } else {
        clean(playlist);
      }
    }

    private static final String HEVC = "#EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=1920x1080,CODECS=\"hvc1.2.4.L123.B0\"";
    private static final String I_FRAMES = "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=200000,RESOLUTION=1920x1080,CODECS=\"hvc1.2.4.L123.B0\",URI=\"i.m3u8\"";

    @ParameterizedTest
    @ValueSource(strings = {"SDR", "HLG", "PQ"})
    void videoRange(String range) {
      clean(master(HEVC + ",VIDEO-RANGE=" + range, "v.m3u8", I_FRAMES + ",VIDEO-RANGE=" + range));
    }

    @ParameterizedTest
    @ValueSource(strings = {"HDR", "HDR10", "pq", "Sdr", ""})
    void videoRangeThatDoesNotExist(String range) {
      Finding f = one(master(HEVC + ",VIDEO-RANGE=" + range, "v.m3u8"), "VIDEO_RANGE_INVALID", Severity.ERROR, 2);
      assertTrue(f.message().contains("must be SDR, HLG or PQ, got '" + range + "'."), f.message());
      assertEquals("RFC 8216bis, EXT-X-STREAM-INF", f.reference());
      f = one(master(HEVC, "v.m3u8", I_FRAMES + ",VIDEO-RANGE=" + range), "VIDEO_RANGE_INVALID", Severity.ERROR, 4);
      assertTrue(f.message().contains("must be SDR, HLG or PQ, got '" + range + "'."), f.message());
      assertEquals("RFC 8216bis, EXT-X-I-FRAME-STREAM-INF", f.reference());
    }

    /** The value is right, so only the quotes are wrong. */
    @Test
    void videoRangeInQuotes() {
      only(master(HEVC + ",VIDEO-RANGE=\"PQ\"", "v.m3u8"), "ATTRIBUTE_QUOTED");
    }
  }

  @Nested
  class Channels {

    private String sound(String channels) {
      return master("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"E\",URI=\"e.m3u8\",CHANNELS=\"" + channels + "\"", AUDIO_ONLY + ",AUDIO=\"a\"", "a.m3u8");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "2", "6", "8", "16/JOC", "12/JOC", "16/3OA", "6/-", "6/-/BINAURAL", "2/-/DOWNMIX,BED-2"})
    void allowed(String channels) {
      clean(sound(channels));
    }

    @ParameterizedTest
    @ValueSource(strings = {"stereo", "0", "-2", "2.0", " 6", "6 channels", "6/joc", "6/-/Binaural", "JOC/16", "5.1.4"})
    void notACount(String channels) {
      Finding f = one(sound(channels), "CHANNELS_INVALID", Severity.ERROR, 2);
      assertTrue(f.message().startsWith("CHANNELS must begin with the number of channels, such as \"2\" or \"6\", "), f.message());
      assertTrue(f.message().endsWith(" Got \"" + channels + "\"."), f.message());
      assertEquals("RFC 8216bis, EXT-X-MEDIA", f.reference());
    }

    /** The name of a layout has the subwoofers behind the dot. */
    @ParameterizedTest
    @CsvSource({"5.1, 5.1, 6", "7.1, 7.1, 8", "2.1, 2.1, 3", "7.2, 7.2, 9", "5.1/JOC, 5.1, 6"})
    void theNameOfALayout(String channels, String layout, int count) {
      Finding f = one(sound(channels), "CHANNELS_INVALID", Severity.ERROR, 2);
      assertTrue(f.message().contains(" " + layout + " sound has " + count + " of them. Got \"" + channels + "\"."), f.message());
    }

    @ParameterizedTest
    @ValueSource(strings = {"6//BINAURAL", "2//DOWNMIX,IMMERSIVE"})
    void aThirdPartNeedsASecond(String channels) {
      Finding f = one(sound(channels), "CHANNELS_INVALID", Severity.ERROR, 2);
      assertTrue(f.message().startsWith("The second part of CHANNELS must not be empty "), f.message());
    }

    @Test
    void empty() {
      one(sound(""), "ATTRIBUTE_EMPTY", Severity.WARNING, 2);
    }

    @ParameterizedTest
    @CsvSource({"SUBTITLES, 2", "SUBTITLES, stereo", "VIDEO, 6"})
    void onlySoundHasThem(String type, String channels) {
      String media = "#EXT-X-MEDIA:TYPE=" + type + ",GROUP-ID=\"a\",NAME=\"E\",URI=\"e.m3u8\"";
      clean(master(media, AUDIO_ONLY + "," + type + "=\"a\"", "a.m3u8"));
      Finding f = one(master(media + ",CHANNELS=\"" + channels + "\"", AUDIO_ONLY + "," + type + "=\"a\"", "a.m3u8"), "CHANNELS_INVALID", Severity.ERROR, 2);
      assertEquals("CHANNELS is only allowed when TYPE is AUDIO.", f.message());
    }
  }

  @Nested
  class Versions {

    @ParameterizedTest
    @CsvSource({"13, false", "14, true", "30, true"})
    void unknown(int version, boolean unknown) {
      only(vod(version, 6, segments(1, 6)), unknown ? new String[] {"VERSION_UNKNOWN"} : new String[0]);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"8 | #EXT-X-DEFINE:NAME=\"a\",VALUE=\"b\"", "9 | #EXT-X-SKIP:SKIPPED-SEGMENTS=3",
        "10 | #EXT-X-SKIP:SKIPPED-SEGMENTS=3,RECENTLY-REMOVED-DATERANGES=\"a\""})
    void needed(int version, String tag) {
      String[] body = {"#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=24,CAN-SKIP-DATERANGES=YES", tag, segments(6, 4)};
      clean(live(version, 4, body));
      Finding f = one(live(version - 1, 4, body), "VERSION_TOO_LOW", Severity.ERROR, 2);
      assertEquals("RFC 8216bis §8", f.reference());
      assertTrue(f.message().contains("need EXT-X-VERSION " + version + " "), f.message());
    }

    /** VARIABLE_NOT_AVAILABLE or UNDEFINED_VARIABLE is about the address of this playlist, not the version. */
    @Test
    void queryParameters() {
      String tag = "#EXT-X-DEFINE:QUERYPARAM=\"a\"";
      assertTrue(codes(check(vod(10, 6, tag, segments(1, 6)))).contains("VERSION_TOO_LOW"));
      assertFalse(codes(check(vod(11, 6, tag, segments(1, 6)))).contains("VERSION_TOO_LOW"));
    }
  }

  @Nested
  class DateRanges {

    private String range(String attribute) {
      return vod(3, 6, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z",
          "#EXT-X-DATERANGE:ID=\"a\",CLASS=\"c\",START-DATE=\"2026-01-01T12:00:00Z\"" + attribute, segments(1, 6));
    }

    @Test
    void endOnNext() {
      one(range(",END-ON-NEXT=NO"), "DATERANGE_INVALID_END_ON_NEXT", Severity.ERROR, 5);
      one(range(",END-ON-NEXT=yes"), "DATERANGE_INVALID_END_ON_NEXT", Severity.ERROR, 5);
      clean(range(",END-ON-NEXT=YES"));
      clean(range(""));
      only(range(",END-ON-NEXT=\"YES\""), "ATTRIBUTE_QUOTED");
    }
  }

  @Nested
  class Together {

    /** All that RFC 8216bis allows in one low-latency playlist. */
    @Test
    void lowLatencyWithFragmentsOfOneFile() {
      clean(live(10, 4, "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3,HOLD-BACK=12,CAN-SKIP-UNTIL=24",
          "#EXT-X-PART-INF:PART-TARGET=1", "#EXT-X-DEFINE:NAME=\"t\",VALUE=\"x\"", "#EXT-X-MEDIA-SEQUENCE:5",
          "#EXT-X-MAP:URI=\"i.mp4?{$t}\"", "#EXTINF:4,", "5.m4s", "#EXTINF:4,", "6.m4s",
          "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z", "#EXT-X-PART:DURATION=1,URI=\"7.m4s\",BYTERANGE=\"10@0\",INDEPENDENT=YES",
          "#EXT-X-PART:DURATION=1,URI=\"7.m4s\",BYTERANGE=\"10\"", "#EXT-X-PART:DURATION=1,URI=\"7.m4s\",BYTERANGE=\"10\"",
          "#EXT-X-PART:DURATION=1,URI=\"7.m4s\",BYTERANGE=\"10\"", "#EXTINF:4,", "7.m4s",
          "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"8.m4s\",BYTERANGE-START=0", "#EXT-X-RENDITION-REPORT:URI=\"b.m3u8\",LAST-MSN=7,LAST-PART=3"));
    }

    @Test
    void severalRenditionsAndPathways() {
      clean(master("#EXT-X-VERSION:12", "#EXT-X-INDEPENDENT-SEGMENTS", "#EXT-X-START:TIME-OFFSET=-30,PRECISE=YES",
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"E\",LANGUAGE=\"en\",URI=\"e.m3u8\",CHANNELS=\"2\",BIT-DEPTH=24,SAMPLE-RATE=48000",
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"D\",LANGUAGE=\"de\",URI=\"d.m3u8\",STABLE-RENDITION-ID=\"d\"",
          "#EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=1920x1080,CODECS=\"hvc1.2.4.L123.B0\",AUDIO=\"a\",VIDEO-RANGE=PQ,"
              + "REQ-VIDEO-LAYOUT=\"CH-STEREO\",FRAME-RATE=59.94,CLOSED-CAPTIONS=NONE", "v.m3u8",
          "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=200000,RESOLUTION=1920x1080,CODECS=\"hvc1.2.4.L123.B0\",URI=\"i.m3u8\""));
    }

    @Test
    void newestVersions() {
      String media = "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"a\",INSTREAM-ID=\"%s\"";
      String variant = "#EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS=\"mp4a.40.2\",AUDIO=\"a\"";
      clean(master("#EXT-X-VERSION:13", media.formatted("track.1"), variant, "a.m3u8"));
      only(master("#EXT-X-VERSION:12", media.formatted("CC1"), variant, "a.m3u8"), "MEDIA_INSTREAM_ID_NOT_CC");
      String layout = "#EXT-X-STREAM-INF:BANDWIDTH=8000000,CODECS=\"hvc1.2.4.L123.B0\",RESOLUTION=1920x1080,FRAME-RATE=30,"
          + "REQ-VIDEO-LAYOUT=\"CH-STEREO\"";
      clean(master("#EXT-X-VERSION:12", layout, "v.m3u8"));
      only(master("#EXT-X-VERSION:11", layout, "v.m3u8", layout, "w.m3u8"), "VERSION_TOO_LOW");
    }

    @Test
    void anEventMayStartAtItsBeginning() {
      String start = "#EXT-X-START:TIME-OFFSET=%s";
      clean(live(3, 6, "#EXT-X-PLAYLIST-TYPE:EVENT", start.formatted("0"), segments(1, 6)));
      only(live(3, 6, "#EXT-X-PLAYLIST-TYPE:EVENT", start.formatted("-6"), segments(4, 6)), "START_NEAR_LIVE_EDGE");
      only(live(3, 6, start.formatted("12"), segments(4, 6)), "START_NEAR_LIVE_EDGE");
    }

    @Test
    void manyUnknownAttributesAreCountedInOneFinding() {
      String variants = IntStream.range(0, 30_000).mapToObj(i -> "#EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS=\"mp4a.40.2\",Q" + i
          + "=1\n" + i + ".m3u8").collect(Collectors.joining("\n"));
      List<Finding> found = assertTimeout(TimeLimit.seconds(5), () -> check(master(variants)))
          .stream().filter(f -> f.code().equals("ATTRIBUTE_UNKNOWN")).toList();
      assertEquals(21, found.size());
      assertTrue(found.get(20).message().startsWith("29980 more"), found.get(20).message());
    }
  }
}
