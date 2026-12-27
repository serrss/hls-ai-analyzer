package ai.hlsanalyzer.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.Splices;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class DateRangeRulesTest {

  private static final String START = "START-DATE=\"2026-01-01T00:00:04.000Z\"";
  private static final String AD = "ID=\"ad1\",CLASS=\"com.apple.hls.interstitial\"," + START;
  private static final String GOOD = AD + ",DURATION=15.0,X-ASSET-URI=\"https://ads.example.com/ad1.m3u8\",X-RESUME-OFFSET=0";

  /** A 20 second recording that starts on 1 January 2026. The first tag is on line 5. */
  private static Playlist vod(String... ranges) {
    return playlist(true, ranges);
  }

  private static Playlist playlist(boolean ended, String... ranges) {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:10\n"
        + "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00.000Z\n");
    for (String r : ranges) {
      s.append("#EXT-X-DATERANGE:").append(r).append('\n');
    }
    return Fixtures.parse((s + "#EXTINF:10,\na.ts\n#EXTINF:10,\nb.ts\n#EXTINF:10,\nc.ts\n#EXTINF:10,\nd.ts"
        + (ended ? "\n#EXT-X-ENDLIST" : "")).split("\n"));
  }

  private static List<Finding> check(Playlist p) {
    return PlaylistValidator.validate(p);
  }

  private static void assertOnly(String code, Severity severity, String part, Playlist p) {
    List<Finding> f = check(p);
    assertEquals(List.of(code), Fixtures.codes(f), Fixtures.describe(f));
    assertEquals(severity, f.get(0).severity());
    assertTrue(f.get(0).message().contains(part), f.get(0).message());
    assertTrue(CheckCatalog.get().find(code).isPresent(), code);
  }

  @Nested
  class Ranges {

    @Test
    void laterTagsMayLeaveOutWhatTheFirstOneSays() {
      assertEquals(List.of(), check(vod("ID=\"a\"," + START + ",PLANNED-DURATION=10", "ID=\"a\",DURATION=10.5")));
    }

    @Test
    void tagsWithTheSameIdMustAgree() {
      Playlist p = vod("ID=\"a\"," + START + ",X-COM-EXAMPLE-N=1", "ID=\"a\",X-COM-EXAMPLE-N=2");
      assertOnly("DATERANGE_CONFLICTING_ATTRIBUTE", Severity.ERROR, "X-COM-EXAMPLE-N differs from an earlier tag with the same ID, \"a\"", p);
      assertEquals(6, check(p).get(0).line());
    }

    @Test
    void endDateMustFitTheDurationEvenAcrossTags() {
      assertOnly("DATERANGE_END_MISMATCH", Severity.ERROR, "END-DATE is 10.000s after START-DATE, but DURATION is 12.000s",
          vod("ID=\"a\"," + START + ",DURATION=12", "ID=\"a\",END-DATE=\"2026-01-01T00:00:14Z\""));
      assertEquals(List.of(), check(vod("ID=\"a\"," + START + ",DURATION=10.0004,END-DATE=\"2026-01-01T00:00:14.000Z\"")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DURATION=10", "END-DATE=\"2026-01-01T00:00:14Z\""})
    void endOnNextHasNoOtherEnd(String end) {
      assertOnly("DATERANGE_END_ON_NEXT_WITH_END", Severity.ERROR, "END-ON-NEXT",
          vod("ID=\"a\",CLASS=\"c\",END-ON-NEXT=YES," + START + "," + end));
    }

    @Test
    void plannedDurationIsANumberToo() {
      assertOnly("DATERANGE_INVALID_DURATION", Severity.ERROR, "PLANNED-DURATION",
          vod("ID=\"a\"," + START + ",PLANNED-DURATION=-1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-01-01", "2026-01-01T00:00:04", "yesterday", ""})
    void datesNeedATimeZone(String date) {
      assertOnly("DATERANGE_INVALID_DATE", Severity.WARNING, "START-DATE '" + date + "'",
          vod("ID=\"a\",START-DATE=\"" + date + "\""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-01-01T00:00:04Z", "2026-01-01T01:00:04.123456+01:00", "2026-01-01T01:00:04.1234+0100",
        "2026-01-01T01:00:04+0100"})
    void usualDateFormats(String date) {
      assertEquals(List.of(), check(vod("ID=\"a\",START-DATE=\"" + date + "\"")));
    }

    @Test
    void cue() {
      assertEquals(List.of(), check(vod("ID=\"a\"," + START + ",CUE=\"PRE,ONCE\"")));
      assertOnly("DATERANGE_INVALID_CUE", Severity.ERROR, "both PRE and POST", vod("ID=\"a\"," + START + ",CUE=\"PRE,POST\""));
      assertOnly("DATERANGE_INVALID_CUE", Severity.ERROR, "quoted-string", vod("ID=\"a\"," + START + ",CUE=PRE"));
      assertOnly("DATERANGE_INVALID_CUE", Severity.WARNING, "'MID'", vod("ID=\"a\"," + START + ",CUE=\"MID\""));
    }

    /** RFC 8216bis §4.4.5.1.1 and Appendix F: other uses of date ranges, with attributes of their own. */
    @Test
    void spliceMarkersAndPreloadHints() {
      assertEquals(List.of(), check(vod("ID=\"splice-6FFFFFF0\"," + START + ",PLANNED-DURATION=59.993,SCTE35-OUT="
          + Splices.insert(0x6FFFFFF0, true, 59.993), "ID=\"splice-6FFFFFF0\",DURATION=59.994,SCTE35-IN="
          + Splices.insert(0x6FFFFFF0, false, null), "ID=\"cmd\"," + START + ",SCTE35-CMD="
          + Splices.signal(Splices.segmentation(1, 0x10, null)))));
      assertEquals(List.of(), check(vod("ID=\"early\",CLASS=\"com.apple.hls.preload\"," + START + ",DURATION=3,"
          + "X-URI=\"https://ads.example.com/ad1.m3u8\",X-TARGET-ID=\"ad1\",X-TARGET-CLASS=\"com.apple.hls.interstitial\"", GOOD)));
    }

    @Test
    void conflictsAreReportedOncePerRange() {
      Playlist p = vod("ID=\"a\"," + START + ",X-N=1", "ID=\"b\"," + START + ",X-N=2", "ID=\"a\",X-N=1", "ID=\"a\",X-N=2",
          "ID=\"a\",X-N=3,X-M=1", "ID=\"a\",X-M=2");
      assertOnly("DATERANGE_CONFLICTING_ATTRIBUTE", Severity.ERROR, "X-N and 1 more attribute(s) differ from", p);
      assertEquals(8, check(p).get(0).line());
    }

    @Test
    void whatTheFirstTagSaysCountsForTheRangeOfALaterOne() {
      assertEquals(List.of(), check(vod("ID=\"a\",CLASS=\"c\"," + START, "ID=\"a\",END-ON-NEXT=YES")));
      assertOnly("DATERANGE_END_ON_NEXT_WITH_END", Severity.ERROR, "END-ON-NEXT",
          vod("ID=\"a\",CLASS=\"c\",DURATION=1," + START, "ID=\"a\",END-ON-NEXT=YES"));
      assertOnly("DATERANGE_END_BEFORE_START", Severity.ERROR, "END-DATE is before START-DATE",
          vod("ID=\"a\"," + START, "ID=\"a\",END-DATE=\"2026-01-01T00:00:03.999Z\""));
    }

    @Test
    void rangesWithoutAnIdAreNotOneRange() {
      List<Finding> f = check(vod(START + ",X-N=1", START + ",X-N=2"));
      assertEquals(List.of("DATERANGE_MISSING_ID", "DATERANGE_MISSING_ID"), Fixtures.codes(f), Fixtures.describe(f));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-01-01T00:00:04Z", "2026-01-01T02:00:04.000+02:00", "2025-12-31T14:30:04-0930"})
    void aMomentEndsWhenItBegins(String end) {
      assertEquals(List.of(), check(vod("ID=\"a\"," + START + ",DURATION=0,END-DATE=\"" + end + "\"")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"+999999999-12-31T23:59:59.999999999-18:00", "-999999999-01-01T00:00:00+18:00", "0000-01-01T00:00:00Z",
        "+9999999999-01-01T00:00:00Z", "2026-02-30T00:00:00Z", "2026-01-01T00:00:60Z", "2026-01-01T00:00:04+99:00",
        "2026-01-01T00:00:04.0000000000000Z"})
    void datesAtTheLimits(String date) {
      for (String range : new String[] {GOOD.replace("2026-01-01T00:00:04.000Z", date), "ID=\"a\"," + START + ",DURATION=1,END-DATE=\""
          + date + "\""}) {
        List<Finding> f = check(vod(range));
        assertEquals(1, f.size(), Fixtures.describe(f));
      }
    }
  }

  @Nested
  class SpliceMessages {
    private static final String A = "ID=\"a\"," + START;

    private static String out(int event, Double seconds) {
      return ",SCTE35-OUT=" + Splices.insert(event, true, seconds);
    }

    private static String in(int event) {
      return ",SCTE35-IN=" + Splices.insert(event, false, null);
    }

    @Test
    void theExampleOfTheDraft() { // RFC 8216bis §9.10. Its checksums are zero
      List<Finding> f = check(vod("ID=\"splice-6FFFFFF0\"," + START + ",PLANNED-DURATION=59.993,SCTE35-OUT=0xFC002F00000000000"
          + "0FF000014056FFFFFF000E081622DCAFF000052636200000000000A0008029896F50000008700000000", "ID=\"splice-6FFFFFF0\",DURATION"
          + "=59.993,SCTE35-IN=0xFC002A000000000000FF00000F056FFFFFF000408162802E6100000000000A0008029896F50000008700000000"));
      assertEquals(List.of("SCTE35_CHECKSUM_WRONG", "SCTE35_CHECKSUM_WRONG"), Fixtures.codes(f), Fixtures.describe(f));
      assertEquals(List.of(5, 6), f.stream().map(Finding::line).toList());
    }

    /** The message with a checksum of zero, as encoders write it that don't know how to make one. */
    private static String unchecked(String message) {
      return message.substring(0, message.length() - 8) + "00000000";
    }

    private static String range(int id, String attribute, String message) {
      return "ID=\"" + id + "\"," + START + ",DURATION=1," + attribute + "=" + message;
    }

    @Test
    void oneWrongChecksum() {
      Playlist p = vod(range(1, "SCTE35-OUT", Splices.insert(1, true, null)), range(2, "SCTE35-OUT", unchecked(Splices.insert(2, true, null))));
      assertOnly("SCTE35_CHECKSUM_WRONG", Severity.WARNING, "of the SCTE-35 message in SCTE35-OUT is wrong", p);
      assertEquals(6, check(p).get(0).line());
    }

    @Test
    void wrongChecksumsAreCountedPerAttribute() {
      String[] ranges = new String[9];
      for (int i = 0; i < 9; i++) {
        String name = List.of("SCTE35-OUT", "SCTE35-IN", "SCTE35-CMD").get(i % 3);
        String message = Splices.insert(i, !name.equals("SCTE35-IN"), null);
        ranges[i] = range(i, name, i == 8 ? message : unchecked(message));
      }
      List<Finding> f = check(vod(ranges));
      assertEquals(List.of("SCTE35_CHECKSUM_WRONG", "SCTE35_CHECKSUM_WRONG", "SCTE35_CHECKSUM_WRONG"), Fixtures.codes(f), Fixtures.describe(f));
      assertEquals(List.of(5, 6, 7), f.stream().map(Finding::line).toList(), "the first of each");
      assertTrue(f.get(0).message().contains(" of 3 SCTE-35 messages in SCTE35-OUT is wrong"), f.get(0).message());
      assertTrue(f.get(1).message().contains(" of 3 SCTE-35 messages in SCTE35-IN is wrong"), f.get(1).message());
      assertTrue(f.get(2).message().contains(" of 2 SCTE-35 messages in SCTE35-CMD is wrong"), f.get(2).message());
    }

    /** The break that starts first ends last, so its SCTE35-IN is in a later line than that of the other one. */
    @Test
    void theFirstLineWithAWrongChecksum() {
      Playlist p = vod("ID=\"a\"," + START, "ID=\"b\"," + START, "ID=\"b\",DURATION=1,SCTE35-IN=" + unchecked(Splices.insert(2, false, null)),
          "ID=\"a\",DURATION=2,SCTE35-IN=" + unchecked(Splices.insert(1, false, null)));
      assertOnly("SCTE35_CHECKSUM_WRONG", Severity.WARNING, "2 SCTE-35 messages in SCTE35-IN is wrong, first in this line", p);
      assertEquals(7, check(p).get(0).line());
    }

    @Test
    void valuesThatAreNotAMessage() {
      assertOnly("SCTE35_INVALID", Severity.ERROR, "without quotes", vod(A + ",SCTE35-CMD=\"" + Splices.message(0, "", "")
          + "\""));
      assertOnly("SCTE35_INVALID", Severity.ERROR, "without quotes", vod(A + ",SCTE35-OUT=\"/DAvAAAA\""));
      assertOnly("SCTE35_INVALID", Severity.ERROR, "it is Base64", vod(A + ",SCTE35-OUT=/DAvAAAA"));
      assertOnly("SCTE35_INVALID", Severity.ERROR, "has 4 bytes, but its header says 50", vod(A + ",SCTE35-OUT=0xFC302F00"));
      assertOnly("SCTE35_INVALID", Severity.ERROR, "SCTE35-IN is not", vod(A, "ID=\"a\",DURATION=1,SCTE35-IN=0x00"));
    }

    @Test
    void startAndEndInTheWrongAttribute() {
      assertOnly("SCTE35_WRONG_DIRECTION", Severity.ERROR, "SCTE35-OUT must contain the message that starts",
          vod(A + ",SCTE35-OUT=" + Splices.insert(1, false, null)));
      assertOnly("SCTE35_WRONG_DIRECTION", Severity.ERROR, "SCTE35-IN must contain the message that ends",
          vod(A + ",DURATION=1,SCTE35-IN=" + Splices.insert(1, true, 5.0)));
      assertOnly("SCTE35_WRONG_DIRECTION", Severity.ERROR, "this one ends it",
          vod(A + ",SCTE35-OUT=" + Splices.signal(Splices.segmentation(1, 0x35, null))));
    }

    @Test
    void messagesThatFitBothDirections() {
      String both = Splices.signal(Splices.segmentation(1, 0x31, null), Splices.segmentation(2, 0x30, 15.0));
      assertEquals(List.of(), check(vod(A + ",SCTE35-OUT=" + both, "ID=\"b\"," + START + ",DURATION=3,SCTE35-IN=" + both)));
      String program = Splices.signal(Splices.segmentation(1, 0x10, null));
      assertEquals(List.of(), check(vod(A + ",SCTE35-OUT=" + program, "ID=\"a\",DURATION=3,SCTE35-IN=" + program)));
    }

    @Test
    void thePlannedDurationIsTheAnnouncedOne() {
      assertEquals(List.of(), check(vod(A + ",PLANNED-DURATION=30" + out(1, 30.03))));
      assertEquals(List.of(), check(vod(A + out(1, 30.0)))); // not given
      assertEquals(List.of(), check(vod(A + ",PLANNED-DURATION=30" + out(1, null))));
      assertEquals(List.of(), check(vod(A + ",DURATION=12" + out(1, 30.0)))); // the break really ended earlier
      assertOnly("SCTE35_DURATION_MISMATCH", Severity.WARNING, "PLANNED-DURATION is 60.000s, but the message in SCTE35-OUT "
          + "announces 30.000s", vod(A + ",PLANNED-DURATION=60" + out(1, 30.0)));
    }

    @Test
    void aMessageForSeveralRangesMayHaveSeveralDurations() {
      String m = ",SCTE35-OUT=" + Splices.signal(Splices.segmentation(1, 0x34, 120.0), Splices.segmentation(2, 0x30, 30.0));
      assertEquals(List.of(), check(vod(A + ",PLANNED-DURATION=120" + m, "ID=\"b\"," + START + ",PLANNED-DURATION=30" + m)));
      assertOnly("SCTE35_DURATION_MISMATCH", Severity.WARNING, "is 60.000s", vod(A + ",PLANNED-DURATION=60" + m));
    }

    @Test
    void theEndSaysHowLongTheBreakWas() {
      assertEquals(List.of(), check(vod(A + out(1, 5.0), "ID=\"a\",END-DATE=\"2026-01-01T00:00:09.000Z\"" + in(1))));
      Playlist p = vod(A + out(1, 5.0), "ID=\"a\"" + in(1));
      assertOnly("SCTE35_END_WITHOUT_DURATION", Severity.ERROR, "DURATION or END-DATE", p);
      assertEquals(6, check(p).get(0).line());
    }

    @Test
    void theEndHasTheIdOfTheStart() {
      Playlist p = vod(A + out(7, 5.0), "ID=\"b\"," + START + ",DURATION=5" + in(7));
      assertOnly("SCTE35_PAIR_SPLIT", Severity.WARNING, "starts in \"a\" (line 5), but has another ID, \"b\"", p);
      assertEquals(6, check(p).get(0).line());
      assertEquals(List.of(), check(vod(A + out(7, 5.0), "ID=\"b\"," + START + ",DURATION=5" + in(8))));
      // the event ID is used again for the next break
      assertEquals(List.of(), check(vod(A + ",DURATION=5" + out(7, 5.0) + in(7), "ID=\"b\"," + START + ",DURATION=5" + out(7, 5.0)
          + in(7))));
    }

    @Test
    void canceledBreaks() {
      assertOnly("SCTE35_CANCELED", Severity.WARNING, "SCTE35-OUT cancels", vod(A + ",SCTE35-OUT=" + Splices.cancel(1)));
    }

    @Test
    void theSameTagAgainIsReportedOnce() {
      assertEquals(1, check(vod(A + ",SCTE35-CMD=0x00", A + ",SCTE35-CMD=0x00")).size());
    }
  }

  @Nested
  class Interstitials {

    /** The examples of RFC 8216bis, Appendix D.6 and D.7. */
    @ParameterizedTest
    @ValueSource(strings = {
        "DURATION=15.0,X-ASSET-URI=\"http://example.com/ad1.m3u8\",X-RESUME-OFFSET=0,X-RESTRICT=\"SKIP,JUMP\","
            + "X-COM-EXAMPLE-BEACON=123",
        "DURATION=30.0,X-ASSET-LIST=\"http://example.com/adv.json\",X-RESUME-OFFSET=0,X-SKIP-CONTROL-OFFSET=2,"
            + "X-SKIP-CONTROL-DURATION=5,X-SKIP-CONTROL-LABEL-ID=\"Exit-Label\"",
        "X-ASSET-LIST=\"adv.json?a=1\",X-RESUME-OFFSET=-1.5,X-PLAYOUT-LIMIT=10.5,X-SNAP=\"IN,OUT\","
            + "X-CONTENT-MAY-VARY=\"NO\",X-TIMELINE-OCCUPIES=\"RANGE\",X-TIMELINE-STYLE=\"PRIMARY\""})
    void validOnes(String attributes) {
      assertEquals(List.of(), check(vod(AD + "," + attributes)));
    }

    @Test
    void exactlyOneAsset() {
      assertOnly("INTERSTITIAL_ASSET_MISSING", Severity.ERROR, "nothing to play", vod(AD + ",X-RESUME-OFFSET=0"));
      assertOnly("INTERSTITIAL_ASSET_MISSING", Severity.ERROR, "must not have both",
          vod(GOOD + ",X-ASSET-LIST=\"https://ads.example.com/list.json\""));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "X-ASSET-URI=https://ads.example.com/a.m3u8,X-RESUME-OFFSET=0 | ERROR | X-ASSET-URI must be a quoted-string",
        "X-ASSET-URI=\"ads/a.m3u8\",X-RESUME-OFFSET=0 | ERROR | must be an absolute URI",
        "X-ASSET-LIST=\"not a uri\",X-RESUME-OFFSET=0 | ERROR | not a valid URI",
        "X-ASSET-LIST=\"l.json\",X-RESUME-OFFSET=\"0\" | ERROR | a number of seconds, without quotes",
        "X-ASSET-LIST=\"l.json\",X-RESUME-OFFSET=0,X-PLAYOUT-LIMIT=-1 | ERROR | X-PLAYOUT-LIMIT",
        "X-ASSET-LIST=\"l.json\",X-RESUME-OFFSET=0,X-SKIP-CONTROL-OFFSET=1.5 | ERROR | whole number",
        "X-ASSET-LIST=\"l.json\",X-RESUME-OFFSET=0,X-SKIP-CONTROL-LABEL-ID=\"Skip ad\" | ERROR | X-SKIP-CONTROL-LABEL-ID",
        "X-ASSET-LIST=\"l.json\",X-RESUME-OFFSET=0,X-RESTRICT=SKIP | ERROR | X-RESTRICT must be a quoted-string",
        "X-ASSET-LIST=\"l.json\",X-RESUME-OFFSET=0,X-RESTRICT=\"SEEK\" | WARNING | Known are JUMP, SKIP",
        "X-ASSET-LIST=\"l.json\",X-RESUME-OFFSET=0,X-TIMELINE-STYLE=\"primary\" | WARNING | 'primary'"})
    void invalidAttributes(String attributes, Severity severity, String part) {
      assertOnly("INTERSTITIAL_INVALID_ATTRIBUTE", severity, part, vod(AD + "," + attributes));
    }

    @Test
    void attributesMayBeSpreadOverSeveralTags() {
      assertEquals(List.of(), check(vod("ID=\"ad1\"," + START, "ID=\"ad1\",CLASS=\"com.apple.hls.interstitial\",X-RESUME-OFFSET=0",
          "ID=\"ad1\",X-ASSET-LIST=\"l.json\",X-RESUME-OFFSET=0")));
      assertOnly("INTERSTITIAL_ASSET_MISSING", Severity.ERROR, "must not have both", vod(GOOD, "ID=\"ad1\",X-ASSET-LIST=\"l.json\""));
    }

    @Test
    void aPlaylistWithoutAUri() {
      Playlist p = ai.hlsanalyzer.playlist.PlaylistParser.parse(String.join("\n", vod(GOOD.replace("X-ASSET-URI=\"https://ads.example.com/"
          + "ad1.m3u8\"", "X-ASSET-LIST=\"l.json\"")).lines()), null);
      assertEquals(List.of(), check(p));
    }

    @Test
    void theContentMayBeginBeforeItsFirstDateAndJump() {
      String ad = "#EXT-X-DATERANGE:" + GOOD;
      String[] late = {"#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "a.ts",
          "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:10Z", "#EXTINF:10,", "b.ts", ad, "#EXT-X-ENDLIST"};
      assertEquals(List.of(), check(Fixtures.parse(late)), "4 s into the first segment");
      String[] jump = {"#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:10", "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T09:00:00Z",
          "#EXTINF:10,", "a.ts", "#EXT-X-DISCONTINUITY", "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z", "#EXTINF:10,", "b.ts", ad,
          "#EXT-X-ENDLIST"};
      assertEquals(List.of(), check(Fixtures.parse(jump)), "in the second part, which is earlier on the clock");
    }

    @Test
    void onlyInterstitialsOnTheTimelineReplaceContent() {
      String tag = GOOD.replace(",X-RESUME-OFFSET=0", "");
      assertOnly("INTERSTITIAL_REPLACES_CONTENT", Severity.INFO, "2 interstitial(s)", vod(tag, tag.replace("ad1", "ad2"),
          tag.replace("ad1", "ad3") + ",CUE=\"PRE\"", tag.replace("ad1", "ad4") + ",CUE=\"POST,ONCE\"",
          GOOD.replace("ad1", "ad5"), "ID=\"other\",CLASS=\"com.example.chapter\"," + START));
    }

    @Test
    void attributesOfOtherClassesMeanSomethingElse() {
      assertEquals(List.of(), check(vod("ID=\"a\",CLASS=\"com.example.ad\"," + START + ",X-RESTRICT=0,X-ASSET-URI=\"a\"")));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"2025-12-31T23:59:50Z | 10.0s before the start | CUE=\"PRE\"",
        "2026-01-01T00:01:00Z | 20.0s after the end | CUE=\"POST\""})
    void outsideTheRecording(String date, String where, String hint) {
      String tag = GOOD.replace("2026-01-01T00:00:04.000Z", date);
      assertOnly("INTERSTITIAL_OUTSIDE_PLAYLIST", Severity.WARNING, where, vod(tag));
      assertTrue(check(vod(tag)).get(0).message().contains(hint));
      assertEquals(List.of(), check(vod(tag + "," + hint)));
      assertEquals(List.of(), check(playlist(false, tag)), "a live playlist is only a part of the stream");
    }

    @Test
    void exactlyAtTheEndIsAPostRoll() {
      assertEquals(List.of(), check(vod(GOOD.replace("00:00:04.000Z", "00:00:40.000Z"))));
    }

    @Test
    void withoutResumeOffsetContentIsSkipped() {
      String tag = GOOD.replace(",X-RESUME-OFFSET=0", "");
      assertOnly("INTERSTITIAL_REPLACES_CONTENT", Severity.INFO, "1 interstitial(s)", vod(tag));
      assertNull(check(vod(tag)).get(0).line());
      assertEquals(List.of(), check(playlist(false, tag)), "normal in a live stream");
    }
  }

  @Nested
  class Variants {

    private List<Finding> compare(Playlist... playlists) {
      return DateRangeRules.variants(List.of(playlists), "https://example.com/master.m3u8");
    }

    @Test
    void sameRangesInAnyAttributeOrder() {
      assertEquals(List.of(), compare(vod(GOOD), vod("X-RESUME-OFFSET=0," + GOOD.replace(",X-RESUME-OFFSET=0", "")), vod()));
    }

    @Test
    void aMissingOrChangedRange() {
      assertEquals(List.of("VARIANT_DATERANGES_DIFFER"), Fixtures.codes(compare(vod(GOOD), vod(GOOD),
          vod(GOOD, GOOD.replace("ad1", "ad2")))));
      Finding f = compare(vod(GOOD), vod(GOOD.replace("DURATION=15.0", "DURATION=30.0"))).get(0);
      assertTrue(f.message().contains("DURATION of \"ad1\""), f.message());
      assertTrue(compare(vod(GOOD), vod(GOOD + ",CUE=\"PRE\"")).get(0).message().contains("more attributes"));
      assertTrue(compare(vod(GOOD + ",CUE=\"PRE\""), vod(GOOD)).get(0).message().contains("CUE of \"ad1\""));
    }

    @Test
    void oneTagOrSeveralMakeTheSameRange() {
      Playlist split = vod(GOOD.replace(",X-RESUME-OFFSET=0", ""), "ID=\"ad1\",X-RESUME-OFFSET=0");
      assertEquals(List.of(), compare(vod(GOOD), split));
      assertEquals(List.of(), compare(split, vod(GOOD)));
    }

    @Test
    void thereIsNothingToCompareWithoutIds() {
      assertEquals(List.of(), compare(vod(START), vod(START + ",X-N=1")));
      assertEquals(List.of(), compare(vod(), vod()));
      assertEquals(List.of(), compare());
    }

    @Test
    void oneFindingHoweverManyDiffer() {
      String[] ranges = new String[20_000];
      java.util.Arrays.setAll(ranges, i -> GOOD.replace("ad1", "ad" + i));
      Playlist a = vod(ranges);
      java.util.Arrays.setAll(ranges, i -> GOOD.replace("ad1", "ad-" + i));
      Playlist b = vod(ranges);
      List<Finding> f = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(TimeLimit.seconds(10),
          () -> compare(a, a, b, b));
      assertEquals(1, f.size());
      assertTrue(f.get(0).message().contains("\"ad0\" is not in every one"), f.get(0).message());
    }

    @Test
    void oneLivePlaylistMayBeNewer() {
      Playlist older = playlist(false, GOOD);
      assertEquals(List.of(), compare(older, playlist(false, GOOD + ",CUE=\"ONCE\"", GOOD.replace("ad1", "ad2"))));
      assertEquals(List.of(), compare(playlist(false, GOOD + ",CUE=\"ONCE\""), older));
      assertEquals(1, compare(older, playlist(false, GOOD.replace("ad1.m3u8", "ad2.m3u8"))).size());
    }
  }

  @Nested
  class SchedulesAndPreloading {

    private static final String SCHEDULE = "ID=\"evening\",CLASS=\"com.apple.hls.daterange-schedule\"," + START;
    private static final String PRELOAD = "ID=\"early\",CLASS=\"com.apple.hls.preload\"," + START;
    private static final String TARGET = ",X-TARGET-ID=\"ad1\",X-TARGET-CLASS=\"com.apple.hls.interstitial\"";
    private static final String URI = ",X-URI=\"https://ads.example.com/ad1.m3u8\"";

    @Test
    void goodSchedules() {
      assertEquals(List.of(), check(vod(SCHEDULE + ",DURATION=15,X-URI=\"schedule.json?user=1\"")));
      assertEquals(List.of(), check(vod(SCHEDULE + ",X-URI=\"https://ads.example.com/s.json\"")));
    }

    @Test
    void schedulesWithoutAnAddress() {
      assertOnly("SCHEDULE_URI_INVALID", Severity.ERROR, "needs X-URI with an address", vod(SCHEDULE));
      assertOnly("SCHEDULE_URI_INVALID", Severity.ERROR, "isn't a valid URI", vod(SCHEDULE + ",X-URI=\"http://[x/s.json\""));
      assertEquals(5, check(vod(SCHEDULE)).get(0).line());
      assertTrue(Fixtures.codes(check(vod(SCHEDULE + ",X-URI=s.json"))).contains("SCHEDULE_URI_INVALID"));
    }

    @Test
    void goodPreloading() {
      assertEquals(List.of(), check(vod(PRELOAD + ",DURATION=3" + URI + TARGET)), "the target comes later");
      assertEquals(List.of(), check(vod(PRELOAD + ",END-DATE=\"2026-01-01T00:00:14Z\",X-DURATION-AT-JOIN=2.5" + URI + TARGET, GOOD)));
      assertEquals(List.of(), check(vod(PRELOAD + ",DURATION=3,X-URI=\"list.json\"" + TARGET, AD + ",DURATION=15,X-RESUME-OFFSET=0,"
          + "X-ASSET-LIST=\"http://example.com/live/list.json\"")), "the same address, once relative");
      assertEquals(List.of(), check(vod(PRELOAD + ",DURATION=3,X-URI=\"s.json\",X-TARGET-ID=\"evening\",X-TARGET-CLASS=\"com.apple.hls.daterange-schedule\"",
          SCHEDULE + ",X-URI=\"s.json\"")));
      assertEquals(List.of(), check(vod(PRELOAD + ",DURATION=3" + URI + TARGET.replace("com.apple.hls.interstitial", "com.example.x"), "ID=\"ad1\",CLASS=\"com.example.x\"," + START)),
          "nobody knows what this class loads");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        ",DURATION=3,X-TARGET-ID=\"ad1\",X-TARGET-CLASS=\"c\" | It needs X-URI with an address.",
        ",DURATION=3,X-URI=\"a\" | It needs X-TARGET-ID and X-TARGET-CLASS as a text in quotes, which say what",
        ",DURATION=3,X-URI=\"a\",X-TARGET-ID=\"ad1\" | It needs X-TARGET-CLASS as a text in quotes, which says what",
        ",DURATION=3,X-URI=\"a\",X-TARGET-ID=\"\",X-TARGET-CLASS=\"c\" | It needs X-TARGET-ID as a text in quotes, which says what",
        ",DURATION=3,X-URI=\"a\",X-TARGET-ID=\"ad1\",X-TARGET-CLASS=\"\" | It needs X-TARGET-CLASS as a text in quotes, which says what",
        ",DURATION=3,X-URI=\"a\",X-TARGET-ID=7,X-TARGET-CLASS=\"c\" | It needs X-TARGET-ID as a text in quotes, which says what",
        ",DURATION=3,X-URI=\"a\",X-TARGET-ID=0xAD,X-TARGET-CLASS=9 | It needs X-TARGET-ID and X-TARGET-CLASS as a text in quotes, which say what",
        ",X-URI=\"a\",X-TARGET-ID=\"ad1\",X-TARGET-CLASS=\"c\" | It needs DURATION or END-DATE",
        ",DURATION=3,CUE=\"PRE\",X-URI=\"a\",X-TARGET-ID=\"ad1\",X-TARGET-CLASS=\"c\" | must not have CUE.",
        ",DURATION=3,X-DURATION-AT-JOIN=0,X-URI=\"a\",X-TARGET-ID=\"ad1\",X-TARGET-CLASS=\"c\" | X-DURATION-AT-JOIN must be a number of seconds above 0",
        ",DURATION=3,X-DURATION-AT-JOIN=\"2\",X-URI=\"a\",X-TARGET-ID=\"ad1\",X-TARGET-CLASS=\"c\" | X-DURATION-AT-JOIN must be"})
    void unusablePreloading(String attributes, String part) {
      assertOnly("PRELOAD_RANGE_INVALID", Severity.ERROR, part, vod(PRELOAD + attributes));
    }

    @Test
    void preloadingForNothing() {
      assertOnly("PRELOAD_RANGE_USELESS", Severity.WARNING, "X-TARGET-CLASS is \"com.example.x\", but \"ad1\" has the CLASS \"com.apple.hls.interstitial\"",
          vod(PRELOAD + ",DURATION=3" + URI + TARGET.replace("com.apple.hls.interstitial", "com.example.x"), GOOD));
      assertOnly("PRELOAD_RANGE_USELESS", Severity.WARNING, "X-URI is not the address that \"ad1\" loads", vod(PRELOAD + ",DURATION=3"
          + URI.replace("ad1.m3u8", "ad2.m3u8") + TARGET, GOOD));
      assertOnly("PRELOAD_RANGE_USELESS", Severity.WARNING, "\"x\" has no CLASS", vod(PRELOAD + ",DURATION=3" + URI + TARGET.replace("ad1", "x"), "ID=\"x\"," + START));
    }
  }
}
