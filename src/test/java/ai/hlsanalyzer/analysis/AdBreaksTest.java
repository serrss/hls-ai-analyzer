package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Which parts of a media playlist are ads. A part of the program that is taken for an ad is worse than an ad that nobody finds: the
 * program would be compared with itself, and the report would blame an ad that isn't there.
 */
class AdBreaksTest {

  private static final String END = "#EXT-X-ENDLIST";
  private static final String NEXT = "#EXT-X-DISCONTINUITY";
  private static final String TEN = "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T10:00:00Z";

  /** A playlist of segments of 10 s. What begins with # is a line of its own, and everything else is the address of a segment. */
  private static Playlist playlist(String... lines) {
    StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:10\n");
    for (String l : lines) {
      b.append(l.startsWith("#") ? "" : "#EXTINF:10,\n").append(l).append('\n');
    }
    return PlaylistParser.parse(b.toString(), URI.create("https://example.com/show/a.m3u8"));
  }

  /** Such as "20-50 70-80". */
  private static String breaks(Playlist p) {
    return AdBreaks.of(p).stream().map(r -> number(r.start()) + "-" + number(r.end())).collect(Collectors.joining(" "));
  }

  private static String breaks(String... lines) {
    return breaks(playlist(lines));
  }

  private static String number(double seconds) {
    double rounded = Math.round(seconds * 1000) / 1000.0;
    return rounded == Math.rint(rounded) ? String.valueOf((long) rounded) : String.valueOf(rounded);
  }

  /** One sign for all breaks. */
  private static String sign(String... lines) {
    List<String> signs = AdBreaks.of(playlist(lines)).stream().map(AdBreaks.Range::foundBy).distinct().toList();
    return signs.size() == 1 ? signs.get(0) : signs.toString();
  }

  // ---------------------------------------------------------------- EXT-X-CUE-OUT

  @Nested
  class CueTags {

    @Test
    void theAdsAreBetweenOutAndIn() {
      String[] lines = {"1.ts", "2.ts", "#EXT-X-CUE-OUT:30", "ad1.ts", "ad2.ts", "ad3.ts", "#EXT-X-CUE-IN", "3.ts", "4.ts", END};
      assertEquals("20-50", breaks(lines));
      assertEquals("EXT-X-CUE-OUT", sign(lines));
    }

    /** Packagers write the length in many ways, and some never say that the break is over. */
    @ParameterizedTest
    @ValueSource(strings = {":30", ":30.000", ": 30", ":DURATION=30", ":Duration=30.0", ":DURATION=\"30\"", ":ID=1,DURATION=30", ":30,ID=2", ":BREAKDURATION=30",
        ":TYPE=SpliceOut,ID=7,CAID=0x01,DURATION=30.0"})
    void theLengthSaysWhereItEnds(String value) {
      assertEquals("20-50", breaks("1.ts", "2.ts", "#EXT-X-CUE-OUT" + value, "ad1.ts", "ad2.ts", "ad3.ts", "3.ts", "4.ts", "5.ts", END));
    }

    /** Programs often print all the decimals that a number has. */
    @ParameterizedTest
    @ValueSource(strings = {"30.0300", "30.030030", "30.0300300", "30.030030030030", "DURATION=30.03003003003"})
    void aLengthWithManyDecimals(String value) {
      assertEquals("20-50.03", breaks("1.ts", "2.ts", "#EXT-X-CUE-OUT:" + value, "ad1.ts", "ad2.ts", "ad3.ts", "3.ts", "4.ts", "5.ts", END));
    }

    /** What isn't a length doesn't end the break before its CUE-IN. */
    @ParameterizedTest
    @ValueSource(strings = {"", ":", ":0", ":0.0", ":-30", ":abc", ":10s", ":1e1", ":00:00:10", ":ID=10", ":DURATION=", ":DURATION=\"\"", ":99999999999999999999"})
    void withoutALengthItEndsWithCueIn(String value) {
      assertEquals("20-50", breaks("1.ts", "2.ts", "#EXT-X-CUE-OUT" + value, "ad1.ts", "ad2.ts", "ad3.ts", "#EXT-X-CUE-IN", "3.ts", "4.ts", END));
    }

    /** The planned length is only a plan: a presenter may come back earlier or later. */
    @ParameterizedTest
    @CsvSource({"60", "30", "10"})
    void cueInCountsMoreThanTheLength(String planned) {
      assertEquals("20-50", breaks("1.ts", "2.ts", "#EXT-X-CUE-OUT:" + planned, "ad1.ts", "ad2.ts", "ad3.ts", "#EXT-X-CUE-IN", "3.ts", "4.ts", END));
    }

    @Test
    void severalBreaks() {
      assertEquals("10-20 40-60 70-80", breaks("1.ts", "#EXT-X-CUE-OUT:10", "ad1.ts", "#EXT-X-CUE-IN", "2.ts", "3.ts", "#EXT-X-CUE-OUT", "ad2.ts", "ad3.ts",
          "#EXT-X-CUE-IN", "4.ts", "#EXT-X-CUE-OUT:10", "ad4.ts", "5.ts", "6.ts", END));
    }

    /** Some packagers write one for each ad of a break. */
    @Test
    void anotherOutEndsTheBreakBeforeIt() {
      assertEquals("10-20 20-40", breaks("1.ts", "#EXT-X-CUE-OUT:10", "ad1.ts", "#EXT-X-CUE-OUT:20", "ad2.ts", "ad3.ts", "#EXT-X-CUE-IN", "2.ts", "3.ts", END));
      assertEquals("10-20 40-50", breaks("1.ts", "#EXT-X-CUE-OUT:10", "ad1.ts", "2.ts", "3.ts", "#EXT-X-CUE-OUT:10", "ad2.ts", "4.ts", "5.ts", END));
    }

    @Test
    void theTagMayAlsoComeAfterExtinf() {
      String text = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\n1.ts\n#EXTINF:10,\n#EXT-X-CUE-OUT:10\nad1.ts\n#EXTINF:10,\n#EXT-X-CUE-IN\n2.ts\n"
          + "#EXTINF:10,\n3.ts\n" + END + "\n";
      assertEquals("10-20", breaks(PlaylistParser.parse(text, URI.create("https://example.com/a.m3u8"))));
    }

    @Test
    void aBreakBeforeTheProgramAndOneAfterIt() {
      assertEquals("0-20 50-70", breaks("#EXT-X-CUE-OUT:20", "ad1.ts", "ad2.ts", "#EXT-X-CUE-IN", "1.ts", "2.ts", "3.ts", "#EXT-X-CUE-OUT", "ad3.ts", "ad4.ts",
          END));
    }

    /** The markers of a break that was taken out of the program, or that no ad was found for. */
    @Test
    void aBreakWithoutAds() {
      assertEquals("", breaks("1.ts", "#EXT-X-CUE-OUT:0", "#EXT-X-CUE-IN", "2.ts", "3.ts", END));
      assertEquals("", breaks("1.ts", "2.ts", "#EXT-X-CUE-OUT:30", END));
    }

    @Test
    void cueInAlone() {
      assertEquals("", breaks("#EXT-X-CUE-IN", "1.ts", "2.ts", "3.ts", END));
    }

    /**
     * Nobody knows how long this one is. In a film it can't be the whole rest, although the ads after a film may end with it. The
     * folders of the segments have the same limit.
     */
    @Test
    void aBreakWithoutLengthAndEndIsNotTheRestOfTheFilm() {
      String[] film = new String[600];
      Arrays.fill(film, "film.ts");
      film[2] = "#EXT-X-CUE-OUT";
      film[599] = END;
      Playlist p = playlist(film);
      assertTrue(AdBreaks.of(p).stream().allMatch(r -> r.end() - r.start() <= 600), "ads in a film of " + number(p.totalDuration()) + " s: " + breaks(p));
    }
  }

  @Nested
  class LiveWindows {

    @Test
    void theBreakGoesOn() {
      assertEquals("20-40", breaks("1.ts", "2.ts", "#EXT-X-CUE-OUT", "ad1.ts", "ad2.ts"));
      assertEquals("20-40", breaks("1.ts", "2.ts", "#EXT-X-CUE-OUT:120", "ad1.ts", "ad2.ts"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ":10/30", ":ElapsedTime=10.0,Duration=30.0,SCTE35=/DAlAAAAAAAAAP", ":CAID=0x01"})
    void itBeginsInsideOfABreak(String value) {
      assertEquals("0-20", breaks("#EXT-X-CUE-OUT-CONT" + value, "ad2.ts", "#EXT-X-CUE-OUT-CONT", "ad3.ts", "#EXT-X-CUE-IN", "1.ts", "2.ts", "3.ts"));
      assertEquals("0-20 40-50", breaks("#EXT-X-CUE-OUT-CONT" + value, "ad2.ts", "#EXT-X-CUE-OUT-CONT", "ad3.ts", "#EXT-X-CUE-IN", "1.ts", "2.ts",
          "#EXT-X-CUE-OUT:30", "ad4.ts"));
    }

    @Test
    void onlyAdsAreLeft() {
      assertEquals("0-20", breaks("#EXT-X-CUE-OUT-CONT:10/60", "ad2.ts", "#EXT-X-CUE-OUT-CONT:20/60", "ad3.ts"));
    }

    @Test
    void contDoesNotBeginAnotherBreak() {
      assertEquals("10-40", breaks("1.ts", "#EXT-X-CUE-OUT:30", "ad1.ts", "#EXT-X-CUE-OUT-CONT:10/30", "ad2.ts", "#EXT-X-CUE-OUT-CONT:20/30", "ad3.ts",
          "#EXT-X-CUE-IN", "2.ts", "3.ts"));
    }

    /** The tag also says how long the break is, so its end is known without EXT-X-CUE-IN. */
    @ParameterizedTest
    @ValueSource(strings = {":10/30", ":10.0/30.0", ":ElapsedTime=10.0,Duration=30.0,SCTE35=/DAlAAAAAAAAAP", ":CAID=0x01,ElapsedTime=10,Duration=30"})
    void itEndsAsPlanned(String value) {
      assertEquals("0-20", breaks("#EXT-X-CUE-OUT-CONT" + value, "ad2.ts", "#EXT-X-CUE-OUT-CONT", "ad3.ts", "1.ts", "2.ts", "3.ts"));
    }

    /** Then only EXT-X-CUE-IN can say where it ends. */
    @ParameterizedTest
    @ValueSource(strings = {"", ":10", ":10/0", ":ElapsedTime=10.0", ":ElapsedTime=10.0,Duration=0"})
    void nobodyKnowsHowLongItIs(String value) {
      assertEquals("0-50", breaks("#EXT-X-CUE-OUT-CONT" + value, "ad2.ts", "ad3.ts", "ad4.ts", "ad5.ts", "ad6.ts"));
    }

    /** Nothing of the break is over yet, so what comes before it is the program. */
    @Test
    void theFirstTagSaysThatItBeginsHere() {
      assertEquals("10-30", breaks("1.ts", "#EXT-X-CUE-OUT-CONT:0/20", "ad1.ts", "#EXT-X-CUE-OUT-CONT:10/20", "ad2.ts", "#EXT-X-CUE-IN", "2.ts", "3.ts"));
      assertEquals("10-30", breaks("1.ts", "#EXT-X-CUE-OUT-CONT:0/20", "ad1.ts", "ad2.ts", "2.ts", "3.ts"));
    }

    /** Many packagers write no EXT-X-CUE-OUT-CONT. The first tag says that everything before it was an ad, which must not count as the program. */
    @Test
    void theFirstTagIsCueIn() {
      assertEquals("0-20", breaks("ad2.ts", "ad3.ts", "#EXT-X-CUE-IN", "1.ts", "2.ts", "3.ts"));
      assertEquals("0-20 50-60", breaks("ad2.ts", "ad3.ts", "#EXT-X-CUE-IN", "1.ts", "2.ts", "3.ts", "#EXT-X-CUE-OUT:30", "ad4.ts"));
    }

    /** Not every segment has the tag. It says that the break of before goes on, so what is before it in the window is an ad, too. */
    @Test
    void theFirstTagIsCueOutContLater() {
      assertEquals("0-30", breaks("ad2.ts", "#EXT-X-CUE-OUT-CONT:20/60", "ad3.ts", "ad4.ts", "#EXT-X-CUE-IN", "1.ts", "2.ts", "3.ts"));
    }
  }

  // ---------------------------------------------------------------- EXT-X-DATERANGE

  @Nested
  class DateRanges {

    private static String range(String id, String start, String more) {
      return "#EXT-X-DATERANGE:ID=\"" + id + "\",START-DATE=\"2026-01-01T" + start + "Z\"," + more;
    }

    private static final String OUT = "SCTE35-OUT=0xFC002F0000";

    @ParameterizedTest
    @ValueSource(strings = {"DURATION=30", "DURATION=30.0", "PLANNED-DURATION=30", "END-DATE=\"2026-01-01T10:00:50Z\"", "PLANNED-DURATION=60,DURATION=30",
        "PLANNED-DURATION=60,END-DATE=\"2026-01-01T10:00:50.000+00:00\""})
    void theAdsAreInTheRange(String length) {
      String[] lines = {TEN, range("1", "10:00:20", length + "," + OUT), "1.ts", "2.ts", "3.ts", "4.ts", "5.ts", "6.ts", END};
      assertEquals("20-50", breaks(lines));
      assertEquals("SCTE35-OUT", sign(lines));
    }

    /** When the break begins, only the plan is known. A second tag with the same ID says how it went. */
    @ParameterizedTest
    @ValueSource(strings = {"DURATION=20", "END-DATE=\"2026-01-01T10:00:40Z\""})
    void aLaterTagEndsIt(String end) {
      assertEquals("20-40", breaks(TEN, range("1", "10:00:20", "PLANNED-DURATION=60," + OUT), "1.ts", "2.ts", "3.ts", "4.ts", "#EXT-X-DATERANGE:ID=\"1\"," + end
          + ",SCTE35-IN=0xFC002F0000", "5.ts", "6.ts", "7.ts", "8.ts"));
    }

    /** Often one range is for the break, and others are for its ads. */
    @Test
    void rangesInsideOfAnotherAreTheSameBreak() {
      assertEquals("10-50", breaks(TEN, range("break", "10:00:10", "DURATION=40," + OUT), range("ad1", "10:00:10", "DURATION=20," + OUT),
          range("ad2", "10:00:30", "DURATION=20," + OUT), "1.ts", "2.ts", "3.ts", "4.ts", "5.ts", "6.ts", END));
      assertEquals("10-50", breaks(TEN, range("ad2", "10:00:30.05", "DURATION=19.95," + OUT), range("ad1", "10:00:10", "DURATION=20," + OUT), "1.ts", "2.ts",
          "3.ts", "4.ts", "5.ts", "6.ts", END), "one ad after the other, in any order");
      assertEquals("10-50", breaks(TEN, range("break", "10:00:10", "DURATION=40," + OUT), range("ad1", "10:00:20", "DURATION=10," + OUT), "1.ts", "2.ts", "3.ts",
          "4.ts", "5.ts", "6.ts", END), "the break goes on after its last ad");
    }

    @Test
    void severalBreaks() {
      assertEquals("10-20 40-50", breaks(TEN, range("2", "10:00:40", "DURATION=10," + OUT), range("1", "10:00:10", "DURATION=10," + OUT), "1.ts", "2.ts", "3.ts",
          "4.ts", "5.ts", "6.ts", END));
    }

    @Test
    void theWindowBeginsOrEndsInsideOfTheBreak() {
      assertEquals("0-10", breaks(TEN, range("1", "09:59:40", "DURATION=30," + OUT), "1.ts", "2.ts", "3.ts"));
      assertEquals("20-30", breaks(TEN, range("1", "10:00:20", "PLANNED-DURATION=120," + OUT), "1.ts", "2.ts", "3.ts"));
      assertEquals("0-30", breaks(TEN, range("1", "09:00:00", "DURATION=86400," + OUT), "1.ts", "2.ts", "3.ts"));
    }

    @Test
    void breaksOutsideOfTheWindow() {
      assertEquals("", breaks(TEN, range("1", "09:58:00", "DURATION=60," + OUT), range("2", "10:05:00", "DURATION=60," + OUT), "1.ts", "2.ts", "3.ts"));
    }

    /** The clock of a live stream jumps when its encoder begins again. */
    @Test
    void theDateOfTheNearestSegmentCounts() {
      assertEquals("30-40", breaks(TEN, range("1", "12:00:10", "DURATION=10," + OUT), "1.ts", "2.ts", NEXT, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z",
          "3.ts", "4.ts", "5.ts", END));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",DURATION=0", ",DURATION=-30", ",DURATION=x", ",PLANNED-DURATION=0", ",END-DATE=\"2026-01-01T10:00:20Z\"",
        ",END-DATE=\"2026-01-01T09:00:00Z\"", ",END-DATE=\"soon\""})
    void withoutALengthNobodyKnowsWhereItEnds(String length) {
      assertEquals("", breaks(TEN, range("1", "10:00:20", OUT + length), "1.ts", "2.ts", "3.ts", "4.ts", "5.ts", END));
    }

    @Test
    void withoutDatesNobodyKnowsWhereItIs() {
      assertEquals("", breaks(range("1", "10:00:20", "DURATION=30," + OUT), "1.ts", "2.ts", "3.ts", "4.ts", "5.ts", END));
      assertEquals("", breaks(TEN, "#EXT-X-DATERANGE:ID=\"1\",DURATION=30," + OUT, "1.ts", "2.ts", "3.ts", END));
      assertEquals("", breaks(TEN, "#EXT-X-DATERANGE:ID=\"1\",START-DATE=\"today\",DURATION=30," + OUT, "1.ts", "2.ts", "3.ts", END));
    }

    /** Chapters, sponsors, the title of a song: a playlist can say much about a part of the program. */
    @ParameterizedTest
    @ValueSource(strings = {"CLASS=\"chapter\"", "SCTE35-CMD=0xFC002F0000", "SCTE35-IN=0xFC002F0000", "X-TITLE=\"Part 2\"",
        "CLASS=\"com.apple.hls.interstitial\",X-ASSET-URI=\"https://ads.example.com/a.m3u8\"",
        "CLASS=\"com.apple.hls.interstitial\",X-ASSET-URI=\"https://ads.example.com/a.m3u8\",SCTE35-OUT=0xFC002F0000"})
    void otherRangesAreNotAdsInThePlaylist(String what) {
      assertEquals("", breaks(TEN, range("1", "10:00:10", "DURATION=30," + what), "1.ts", "2.ts", "3.ts", "4.ts", "5.ts", END));
    }
  }

  // ---------------------------------------------------------------- folders

  @Nested
  class Folders {

    @ParameterizedTest
    @ValueSource(strings = {"https://ads.example.net/x/", "ads/", "../ads/", "/", "http://example.com/show/", "https://example.com:8443/show/"})
    void aPartFromAnotherPlace(String folder) {
      String[] lines = {"1.ts", "2.ts", NEXT, folder + "a1.ts", folder + "a2.ts", NEXT, "3.ts", "4.ts", "5.ts", END};
      assertEquals("20-40", breaks(lines));
      assertEquals("files from another folder", sign(lines));
    }

    @Test
    void adsAfterEachOtherAreOneBreak() {
      assertEquals("20-50", breaks("1.ts", "2.ts", NEXT, "https://a.example.net/x/1.ts", NEXT, "https://b.example.net/y/1.ts", "https://b.example.net/y/2.ts",
          NEXT, "3.ts", "4.ts", "5.ts", END));
    }

    @Test
    void severalBreaks() {
      assertEquals("0-10 30-40 60-70", breaks("ads/1.ts", NEXT, "1.ts", "2.ts", NEXT, "ads/2.ts", NEXT, "3.ts", "4.ts", NEXT, "ads/3.ts", END));
    }

    /** Live streams begin a new folder every hour or day, and every server of a CDN has a number. */
    @ParameterizedTest
    @CsvSource({"2026/01/01/10/,2026/01/01/11/", "https://cdn1.example.net/a/,https://cdn27.example.net/a/", "part-1/,part-22/", "v1/1080p/,v2/1080p/"})
    void numbersDoNotMakeAnotherPlace(String before, String after) {
      assertEquals("", breaks(before + "1.ts", before + "2.ts", before + "3.ts", NEXT, after + "1.ts", END));
    }

    /** Neither the name of a file nor what follows the question mark is a place. */
    @Test
    void namesAndTokensDoNotCount() {
      assertEquals("", breaks("1.ts", "2.ts", "3.ts", NEXT, "break.ts?path=/ads/x", "break.ts#/ads/x", NEXT, "4.ts", END));
    }

    /** Then nothing says that the part is another recording. */
    @Test
    void aFolderWithoutDiscontinuity() {
      assertEquals("", breaks("1.ts", "2.ts", "ads/1.ts", "ads/2.ts", "3.ts", "4.ts", "5.ts", END));
    }

    @Test
    void discontinuitiesInTheProgram() {
      assertEquals("", breaks("1.ts", NEXT, "2.ts", NEXT, "3.ts", NEXT, "4.ts", END));
    }

    /** Two programs, or a program and a film: neither of them is an ad. */
    @Test
    void noClearProgram() {
      assertEquals("", breaks("a/1.ts", "a/2.ts", NEXT, "b/1.ts", "b/2.ts", NEXT, "c/1.ts", "c/2.ts", END));
    }

    @ParameterizedTest
    @CsvSource({"600,20-620", "601,''"})
    void aPartOfMoreThanTenMinutesIsAnotherProgram(int seconds, String expected) {
      StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:3600\n#EXTINF:20,\n1.ts\n" + NEXT + "\n#EXTINF:" + seconds
          + ",\nother/1.ts\n" + NEXT + "\n#EXTINF:3600,\n2.ts\n" + END + "\n");
      assertEquals(expected, breaks(PlaylistParser.parse(b.toString(), URI.create("https://example.com/show/a.m3u8"))));
    }

    /** One long part that isn't an ad says nothing about the others. */
    @Test
    void anAdNextToALongPart() {
      String text = "#EXTM3U\n#EXT-X-TARGETDURATION:3600\n#EXTINF:3600,\n1.ts\n" + NEXT + "\n#EXTINF:30,\nads/1.ts\n" + NEXT + "\n#EXTINF:3600,\n2.ts\n" + NEXT
          + "\n#EXTINF:1800,\nmatch/1.ts\n" + NEXT + "\n#EXTINF:3600,\n3.ts\n" + END + "\n";
      assertEquals("3600-3630", breaks(PlaylistParser.parse(text, URI.create("https://example.com/show/a.m3u8"))));
    }
  }

  // ---------------------------------------------------------------- which sign counts

  @Test
  void theClearestSignIsUsed() {
    String range = "#EXT-X-DATERANGE:ID=\"1\",START-DATE=\"2026-01-01T10:00:00Z\",DURATION=10,SCTE35-OUT=0xFC002F0000";
    assertEquals("20-30", breaks(TEN, range, "1.ts", "2.ts", "#EXT-X-CUE-OUT:10", "3.ts", "#EXT-X-CUE-IN", NEXT, "ads/1.ts", NEXT, "4.ts", "5.ts", END));
    assertEquals("0-10", breaks(TEN, range, "1.ts", "2.ts", "3.ts", NEXT, "ads/1.ts", NEXT, "4.ts", "5.ts", END));
    assertEquals("30-40", breaks(TEN, "1.ts", "2.ts", "3.ts", NEXT, "ads/1.ts", NEXT, "4.ts", "5.ts", END));
  }

  @Test
  void aProgramWithoutAnySign() {
    assertEquals("", breaks("1.ts", "2.ts", "3.ts", END));
    assertEquals("", breaks("1.ts", "2.ts", "3.ts"));
    assertEquals("", breaks(END));
    assertEquals("", breaks());
  }

  /** What isn't a length doesn't move the parts behind it. */
  @ParameterizedTest
  @ValueSource(strings = {"#EXTINF:-10,", "#EXTINF:,", "#EXTINF:x,", "#EXTINF:0,"})
  void segmentsWithoutALength(String extinf) {
    String text = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\n1.ts\n" + extinf + "\n2.ts\n#EXT-X-CUE-OUT:10\n#EXTINF:10,\nad.ts\n#EXT-X-CUE-IN\n"
        + "#EXTINF:10,\n3.ts\n" + END + "\n";
    assertEquals("10-20", breaks(PlaylistParser.parse(text, URI.create("https://example.com/a.m3u8"))));
  }

  // ---------------------------------------------------------------- places

  @Nested
  class Places {

    private static List<String> names(Playlist p, double from, double to) {
      return AdBreaks.segments(p, from, to).stream().map(s -> s.uri()).toList();
    }

    /** The cuts of sound and video are never at the same time exactly. */
    @Test
    void aSegmentBelongsToThePartWithMostOfIt() {
      Playlist p = playlist("1.ts", "2.ts", "3.ts", "4.ts", END);
      assertEquals(List.of("2.ts", "3.ts"), names(p, 10, 30));
      assertEquals(List.of("2.ts", "3.ts"), names(p, 9.5, 29.5));
      assertEquals(List.of("2.ts", "3.ts"), names(p, 14.9, 34.9));
      assertEquals(List.of("3.ts"), names(p, 15.1, 34.9));
      assertEquals(List.of(), names(p, 16, 24));
      assertEquals(List.of("1.ts", "2.ts", "3.ts", "4.ts"), names(p, -100, 1000));
    }

    @Test
    void whereAMomentIs() {
      Playlist p = playlist(TEN, "1.ts", "2.ts", "3.ts", END);
      assertEquals(0, AdBreaks.position(p, "2026-01-01T10:00:00Z"), 0.001);
      assertEquals(12.5, AdBreaks.position(p, "2026-01-01T11:00:12.500+01:00"), 0.001);
      assertEquals(-60, AdBreaks.position(p, "2026-01-01T09:59:00Z"), 0.001);
      assertEquals(3600, AdBreaks.position(p, "2026-01-01T11:00:00Z"), 0.001);
      assertNull(AdBreaks.position(p, "yesterday"));
      assertNull(AdBreaks.position(p, null));
      assertNull(AdBreaks.position(playlist("1.ts", END), "2026-01-01T10:00:00Z"));
    }

    /** The first date may come later than the first segment. */
    @Test
    void whenAPlaceWasOnAir() {
      Playlist p = playlist("1.ts", "2.ts", "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T10:00:20Z", "3.ts", NEXT, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z",
          "4.ts", "5.ts");
      assertEquals("2026-01-01T10:00:00Z", String.valueOf(AdBreaks.date(p, 0)));
      assertEquals("2026-01-01T10:00:29Z", String.valueOf(AdBreaks.date(p, 29)));
      assertEquals("2026-01-01T12:00:00Z", String.valueOf(AdBreaks.date(p, 30)));
      assertEquals("2026-01-01T12:00:15Z", String.valueOf(AdBreaks.date(p, 45)));
      assertNull(AdBreaks.date(playlist("1.ts"), 0));
    }

    /** Ads often keep the dates of the day when somebody made them. */
    @Test
    void adsWithOldDates() {
      Playlist p = playlist(TEN, "1.ts", "2.ts", NEXT, "#EXT-X-PROGRAM-DATE-TIME:2025-03-01T00:00:00Z", "ad1.ts", "ad2.ts", NEXT,
          "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T10:00:40Z", "3.ts", "4.ts");
      assertEquals(12, AdBreaks.position(p, "2026-01-01T10:00:12Z"), 0.001);
      assertEquals(20, AdBreaks.position(p, "2026-01-01T10:00:20Z"), 0.001);
      assertEquals(25, AdBreaks.position(p, "2025-03-01T00:00:05Z"), 0.001);
      assertEquals(41, AdBreaks.position(p, "2026-01-01T10:00:41Z"), 0.001);
      assertEquals(100, AdBreaks.position(p, "2026-01-01T10:01:40Z"), 0.001, "after the end");
      assertEquals("20-40", breaks(playlist(TEN, "1.ts", "#EXT-X-DATERANGE:ID=\"1\",START-DATE=\"2026-01-01T10:00:20Z\",DURATION=20,SCTE35-OUT=0xFC", "2.ts", NEXT,
          "#EXT-X-PROGRAM-DATE-TIME:2025-03-01T00:00:00Z", "ad1.ts", "ad2.ts", NEXT, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T10:00:40Z", "3.ts", "4.ts")));
    }

    /** Somebody has corrected the clock of the encoder by an hour. */
    @Test
    void theClockWasPutBack() {
      Playlist p = playlist(TEN, "1.ts", "2.ts", NEXT, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T09:00:20Z", "3.ts", "4.ts");
      assertEquals(5, AdBreaks.position(p, "2026-01-01T10:00:05Z"), 0.001);
      assertEquals(25, AdBreaks.position(p, "2026-01-01T09:00:25Z"), 0.001);
      assertEquals(60, AdBreaks.position(p, "2026-01-01T09:01:00Z"), 0.001, "after the end");
      assertEquals(3630, AdBreaks.position(p, "2026-01-01T10:00:30Z"), 0.001, "in an hour, by the new time");
      assertTrue(AdBreaks.position(p, "2026-01-01T09:00:10Z") < 0, "before the first segment");
      assertEquals("2026-01-01T10:00:19Z", String.valueOf(AdBreaks.date(p, 19)));
      assertEquals("2026-01-01T09:00:21Z", String.valueOf(AdBreaks.date(p, 21)));
    }

    /** Both ways lead to the same place, also after the clock has jumped. */
    @ParameterizedTest
    @ValueSource(doubles = {0, 5.25, 19.999, 20, 31.5, 39.9})
    void thereAndBack(double place) {
      Playlist p = playlist(TEN, "1.ts", "2.ts", NEXT, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z", "3.ts", "4.ts");
      assertEquals(place, AdBreaks.position(p, AdBreaks.date(p, place).toString()), 0.002);
    }
  }
}
