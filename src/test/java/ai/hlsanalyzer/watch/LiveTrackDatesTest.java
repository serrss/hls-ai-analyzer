package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fixtures.withCode;
import static ai.hlsanalyzer.watch.LiveWatcherTest.parse;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Dates that must stay the same from load to load: those of the segments and those of the date ranges. */
class LiveTrackDatesTest {

  private static final String URL = "http://example.com/live/index.m3u8";
  private static final OffsetDateTime START = OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
  private static final String NOON = "2026-01-01T12:00:00Z";

  private final LiveTrack track = new LiveTrack(URL, 0);
  private int loads;

  /** Six seconds after the last one. */
  private void load(String playlist) {
    track.load(parse(playlist), 6000L * loads++);
  }

  private void clean(String... playlists) {
    for (String p : playlists) {
      load(p);
    }
    assertEquals(List.of(), codes(track.findings()), () -> String.join("\n", playlists) + describe(track.findings()));
  }

  private List<Finding> found(String code) {
    return withCode(track.findings(), code);
  }

  private static String live(int version, int target, long first, String... body) {
    return "#EXTM3U\n#EXT-X-VERSION:" + version + "\n#EXT-X-TARGETDURATION:" + target + "\n#EXT-X-MEDIA-SEQUENCE:" + first + "\n"
        + String.join("\n", body) + "\n";
  }

  private static String date(String value) {
    return "#EXT-X-PROGRAM-DATE-TIME:" + value;
  }

  /** {@code count} segments of six seconds. */
  private static String segments(long first, int count) {
    StringBuilder s = new StringBuilder();
    for (long n = first; n < first + count; n++) {
      s.append("#EXTINF:6.0,\nseg").append(n).append(".ts\n");
    }
    return s.toString().stripTrailing();
  }

  /** One date at the top. The segments really have {@code seconds}, and EXTINF is written with {@code format}. */
  private static String topDate(int version, long first, int count, double seconds, String format) {
    StringBuilder s = new StringBuilder(date(START.plusNanos(Math.round(first * seconds * 1e9)).toString()));
    for (long n = first; n < first + count; n++) {
      s.append("\n#EXTINF:").append(String.format(Locale.ROOT, format, seconds)).append(",\nseg").append(n).append(".ts");
    }
    return live(version, (int) Math.max(1, Math.round(seconds)), first, s.toString());
  }

  // ---------------------------------------------------------------- segments

  @Nested
  class Segments {

    @Test
    void aDateThatMoves() {
      load(live(6, 6, 10, date("2026-01-01T12:00:00Z"), segments(10, 4)));
      load(live(6, 6, 11, date("2026-01-01T12:00:08Z"), segments(11, 4)));
      Finding f = single(track.findings(), "PROGRAM_DATE_TIME_CHANGED");
      assertEquals(Severity.WARNING, f.severity());
      assertEquals(URL, f.source());
      assertEquals("RFC 8216bis §6.2.1", f.reference());
      assertTrue(f.message().contains("media sequence 11 moved by 2.0s"), f.message());
      assertEquals(1, track.findings().size(), describe(track.findings()));
    }

    @Test
    void onlyOnce() {
      for (int n = 0; n < 5; n++) {
        load(live(6, 6, n, date(START.plusSeconds(n * 8L).toString()), segments(n, 4)));
      }
      assertEquals(List.of("PROGRAM_DATE_TIME_CHANGED"), codes(track.findings()), describe(track.findings()));
    }

    @ParameterizedTest
    @CsvSource({"12:00:00.499, false", "12:00:00.500, true", "11:59:59.501, false", "11:59:59.500, true"})
    void halfASecond(String time, boolean reported) {
      load(live(6, 6, 10, date(NOON), segments(10, 4)));
      load(live(6, 6, 10, date("2026-01-01T" + time + "Z"), segments(10, 4)));
      assertEquals(reported ? 1 : 0, found("PROGRAM_DATE_TIME_CHANGED").size(), describe(track.findings()));
    }

    @Test
    void aDateFurtherDown() {
      load(live(6, 6, 10, segments(10, 2), date(NOON), segments(12, 2)));
      load(live(6, 6, 11, segments(11, 1), date("2026-01-01T12:00:03Z"), segments(12, 3)));
      assertTrue(single(track.findings(), "PROGRAM_DATE_TIME_CHANGED").message().contains("media sequence 12 "),
          describe(track.findings()));
    }

    @Test
    void aWindowThatSlides() {
      clean(topDate(6, 0, 5, 6, "%.1f"), topDate(6, 1, 5, 6, "%.1f"), topDate(6, 3, 5, 6, "%.1f"), topDate(6, 4, 5, 6, "%.1f"));
    }

    @ParameterizedTest
    @ValueSource(doubles = {6.006, 5.994, 3.84, 1.92, 9.984})
    void durationsWithThreeDecimals(double seconds) {
      for (int n = 0; n < 60; n += 3) {
        load(topDate(6, n, 40, seconds, "%.3f"));
      }
      assertEquals(List.of(), codes(track.findings()), describe(track.findings()));
    }

    /** Before version 3, EXTINF is a whole number, so what is added up can be off by half a second per segment. */
    @ParameterizedTest
    @CsvSource({"9.6, 1", "9.6, 2", "9.6, 3", "5.7, 2", "10.4, 4"})
    void durationsInWholeSeconds(double seconds, int step) {
      for (int n = 0; n < 5 * step; n += step) {
        load(topDate(2, n, 6, seconds, "%.0f"));
      }
      assertEquals(List.of(), codes(track.findings()), describe(track.findings()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-01-01T14:00:00+02:00", "2026-01-01T07:00:00.000-05:00", "2026-01-01T12:00:00+0000", "2026-01-01T12:00:00.000000Z"})
    void theSameInstant(String other) {
      clean(live(6, 6, 10, date(NOON), segments(10, 4)), live(6, 6, 10, date(other), segments(10, 5)));
    }

    @Test
    void aDateForEachSegmentAndThenOnlyOne() {
      clean(live(6, 6, 10, date(NOON), segments(10, 1), date("2026-01-01T12:00:06Z"), segments(11, 1), date("2026-01-01T12:00:12Z"), segments(12, 2)),
          live(6, 6, 11, date("2026-01-01T12:00:06Z"), segments(11, 4)));
    }

    /** The ad begins at another time than the sum of the durations says, and the date before it is gone in the next load. */
    @Test
    void aDiscontinuityWithADate() {
      String ad = "#EXT-X-DISCONTINUITY\n" + date("2026-01-01T18:00:00Z");
      clean(live(6, 6, 10, date(NOON), segments(10, 2), ad, segments(12, 2)),
          live(6, 6, 11, date("2026-01-01T12:00:06Z"), segments(11, 1), ad, segments(12, 3)),
          live(6, 6, 12, ad, segments(12, 4)));
    }

    /** Nobody knows the date after the discontinuity until the playlist starts there. */
    @Test
    void aDiscontinuityWithoutADate() {
      clean(live(6, 6, 10, date(NOON), segments(10, 2), "#EXT-X-DISCONTINUITY", segments(12, 3)),
          live(6, 6, 12, "#EXT-X-DISCONTINUITY", date("2026-01-01T15:00:00Z"), segments(12, 4)));
    }

    @Test
    void theDiscontinuityLeftWithItsSegment() {
      clean(live(6, 6, 10, date(NOON), segments(10, 1), "#EXT-X-DISCONTINUITY", segments(11, 3)),
          live(6, 6, 12, "#EXT-X-DISCONTINUITY-SEQUENCE:1", date("2026-01-01T15:00:00Z"), segments(12, 4)));
    }

    @Test
    void newNumbers() {
      load(live(6, 6, 500, date(NOON), segments(500, 4)));
      load(live(6, 6, 0, date("2026-01-02T12:00:00Z"), segments(0, 4)));
      load(live(6, 6, 1, date("2026-01-02T12:00:06Z"), segments(1, 4)));
      assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED"), codes(track.findings()), describe(track.findings()));
    }

    @Test
    void nothingInCommon() {
      clean(live(6, 6, 10, date(NOON), segments(10, 3)), live(6, 6, 50, date("2026-01-05T12:00:00Z"), segments(50, 3)));
    }

    @Test
    void aDeltaUpdateInBetween() {
      String control = "#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=36";
      clean(live(9, 6, 0, control, date(NOON), segments(0, 12)),
          live(9, 6, 1, control, "#EXT-X-SKIP:SKIPPED-SEGMENTS=6", segments(7, 6)),
          live(9, 6, 2, control, date("2026-01-01T12:00:12Z"), segments(2, 12)));
    }

    @Test
    void aDateThatComesOrGoes() {
      clean(live(6, 6, 10, segments(10, 3)), live(6, 6, 10, date(NOON), segments(10, 4)), live(6, 6, 10, segments(10, 5)));
    }

    /** A date without a time zone isn't one, and the date before it doesn't say more. */
    @Test
    void aDateThatCannotBeRead() {
      load(live(6, 6, 10, date(NOON), segments(10, 2), date("yesterday"), segments(12, 2)));
      load(live(6, 6, 10, date(NOON), segments(10, 2), date("2026-01-01T15:00:00Z"), segments(12, 2)));
      assertEquals(List.of(), found("PROGRAM_DATE_TIME_CHANGED"));
    }

    /** The other rule names the segments. Their dates are those of other segments. */
    @Test
    void otherSegmentsWithTheSameNumbers() {
      load(live(6, 6, 10, date(NOON), segments(10, 4)));
      load(live(6, 6, 10, date("2026-01-01T12:00:06Z"), segments(11, 4)));
      assertEquals(List.of(), found("PROGRAM_DATE_TIME_CHANGED"), describe(track.findings()));
    }

    @ParameterizedTest
    @CsvSource({"+999999999-12-31T23:59:59Z, +999999999-12-31T23:59:59Z", "-999999999-01-01T00:00:00Z, +999999999-12-31T23:59:59Z",
        "-999999999-01-01T00:00:00Z, 2026-01-01T12:00:00Z", "2026-01-01T12:00:00Z, +999999999-12-31T23:59:59.999999999-18:00"})
    void datesAtTheEndOfTime(String a, String b) {
      assertDoesNotThrow(() -> {
        load(live(6, 6, 10, date(a), segments(10, 1)));
        load(live(6, 6, 10, date(b), segments(10, 1)));
      });
    }

    @ParameterizedTest
    @ValueSource(strings = {"NaN", "-6", "1e300", "Infinity", "999999999999999999999", "", "x"})
    void strangeDurations(String seconds) {
      String p = live(6, 6, 10, date(NOON), segments(10, 3)).replaceFirst("6\\.0", seconds);
      assertDoesNotThrow(() -> {
        load(p);
        load(p.replace("12:00:00", "12:00:01"));
      });
      assertEquals(1, found("PROGRAM_DATE_TIME_CHANGED").size(), "the first segment has a date: " + describe(track.findings()));
    }
  }

  // ---------------------------------------------------------------- date ranges

  @Nested
  class Ranges {

    private static final String AD = "ID=\"ad-1\",START-DATE=\"2026-01-01T12:00:06Z\"";

    private static String with(String... ranges) {
      return live(6, 6, 10, date(NOON), "#EXT-X-DATERANGE:" + String.join("\n#EXT-X-DATERANGE:", ranges), segments(10, 5));
    }

    private void same(String a, String b) {
      load(with(AD + "," + a));
      load(with(AD + "," + b));
      assertEquals(List.of(), found("DATERANGE_CHANGED"), describe(track.findings()));
    }

    private Finding changed(String a, String b) {
      load(with(AD + "," + a));
      load(with(AD + "," + b));
      return single(track.findings(), "DATERANGE_CHANGED");
    }

    @Test
    void anotherLength() {
      Finding f = changed("DURATION=30", "DURATION=60");
      assertEquals(Severity.ERROR, f.severity());
      assertEquals(URL, f.source());
      assertEquals(6, f.line());
      assertEquals("RFC 8216bis §4.4.5.1", f.reference());
      assertTrue(f.message().contains("DURATION of the date range \"ad-1\"") && f.message().contains("(30 -> 60)"), f.message());
    }

    @Test
    void onlyOnce() {
      for (int n = 30; n < 60; n += 6) {
        load(with(AD + ",DURATION=" + n, "ID=\"ad-2\",START-DATE=\"2026-01-01T12:01:00Z\",DURATION=" + n));
      }
      assertEquals(1, found("DATERANGE_CHANGED").size(), describe(track.findings()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "SCTE35-OUT=0xFC30|SCTE35-OUT=0xFC31",
        "CLASS=\"a\"|CLASS=\"A\"",
        "X-ASSET-URI=\"https://example.com/a.m3u8?t=1\"|X-ASSET-URI=\"https://example.com/b.m3u8?t=1\"",
        "X-ASSET-LIST=\"a.json?t=1\"|X-ASSET-LIST=\"b.json?t=1\"",
        "END-DATE=\"2026-01-01T12:00:36Z\"|END-DATE=\"2026-01-01T12:00:36.5Z\"",
        "PLANNED-DURATION=30|PLANNED-DURATION=30.001",
        "X-COM-EXAMPLE-AD=\"12345678901234567890\"|X-COM-EXAMPLE-AD=\"12345678901234567891\""})
    void otherValues(String a, String b) {
      changed(a, b);
    }

    @Test
    void anotherStart() {
      load(with(AD));
      load(with(AD.replace("12:00:06", "12:00:07")));
      assertTrue(single(track.findings(), "DATERANGE_CHANGED").message().startsWith("START-DATE "), describe(track.findings()));
    }

    /** The attribute is in the second tag of the range. */
    @Test
    void theLineOfTheTagThatHasIt() {
      load(with(AD, AD + ",DURATION=30"));
      load(with(AD, AD + ",DURATION=36"));
      assertEquals(7, single(track.findings(), "DATERANGE_CHANGED").line());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "DURATION=30|DURATION=30.000",
        "SCTE35-OUT=0xFC30|SCTE35-OUT=0xfc30",
        "SCTE35-OUT=0xFC30|SCTE35-OUT=0XFC30",
        "END-DATE=\"2026-01-01T12:00:36Z\"|END-DATE=\"2026-01-01T14:00:36.000+02:00\"",
        "X-ASSET-URI=\"https://example.com/a.m3u8?t=1\"|X-ASSET-URI=\"https://example.com/a.m3u8?t=2\"",
        "X-ASSET-URI=\"https://example.com/a.m3u8\"|X-ASSET-URI=\"https://example.com/a.m3u8?t=2\"",
        "X-ASSET-LIST=\"a.json?t=1\"|X-ASSET-LIST=\"a.json?t=2\"",
        "X-COM-EXAMPLE-BEACON=\"https://example.com/b?t=1&u=https://example.com/\"|X-COM-EXAMPLE-BEACON=\"https://example.com/b?t=2&u=https://example.com/\"",
        "X-COM-EXAMPLE-BEACON=\"/b?t=1\"|X-COM-EXAMPLE-BEACON=\"/b?t=2\"",
        "X-COM-EXAMPLE-END=\"2026-01-01T12:00:36Z\"|X-COM-EXAMPLE-END=\"2026-01-01T12:00:36.000+00:00\"",
        "CUE=\"PRE,ONCE\"|CUE=\"ONCE,PRE\"",
        "X-COM-EXAMPLE-PRICE=1.50|X-COM-EXAMPLE-PRICE=1.5"})
    void theSameInOtherWords(String a, String b) {
      same(a, b);
    }

    @Test
    void theStartInAnotherTimeZone() {
      load(with(AD));
      load(with(AD.replace("12:00:06Z", "07:00:06.000-05:00")));
      assertEquals(List.of(), codes(track.findings()), describe(track.findings()));
    }

    /** The break is announced, starts, and ends earlier than planned. */
    @Test
    void attributesThatAreAddedOrGone() {
      load(with(AD + ",PLANNED-DURATION=30"));
      load(with(AD + ",PLANNED-DURATION=30,SCTE35-OUT=0xFC30"));
      load(with(AD + ",PLANNED-DURATION=30,SCTE35-OUT=0xFC30", AD + ",DURATION=24,SCTE35-IN=0xFC31"));
      load(with(AD + ",DURATION=24"));
      load(live(6, 6, 10, date(NOON), segments(10, 5)));
      assertEquals(List.of(), found("DATERANGE_CHANGED"), describe(track.findings()));
    }

    @Test
    void anotherOrder() {
      load(with(AD + ",DURATION=30", "ID=\"ad-2\",START-DATE=\"2026-01-01T12:00:40Z\",DURATION=10"));
      load(with("DURATION=10,START-DATE=\"2026-01-01T12:00:40Z\",ID=\"ad-2\"", "DURATION=30," + AD));
      assertEquals(List.of(), codes(track.findings()), describe(track.findings()));
    }

    @Test
    void newNumbers() {
      load(live(6, 6, 500, date(NOON), "#EXT-X-DATERANGE:" + AD, segments(500, 3)));
      load(live(6, 6, 0, date(NOON), "#EXT-X-DATERANGE:" + AD.replace("12:00:06", "12:00:12"), segments(0, 3)));
      assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED"), codes(track.findings()), describe(track.findings()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ID", "ID=", "=,=", "ID=\"\"", "START-DATE=\"2026-01-01T12:00:06Z\"", "ID=\"a\",DURATION=NaN", "ID=\"a\",DURATION=",
        "ID=\"a\",START-DATE=\"+999999999-12-31T23:59:59Z\"", "ID=\"a\",X-ASSET-URI=\"://\"", "ID=\"$1\\\\\",X-A=\"$2\""})
    void brokenRanges(String range) {
      assertDoesNotThrow(() -> {
        load(with(range));
        load(with(range));
        load(with(range + ",ID=\"b\",DURATION=1"));
      });
      assertEquals(List.of(), found("DATERANGE_CHANGED"), describe(track.findings()));
    }

    @Test
    void longValuesAreCut() {
      String long1 = "a".repeat(100_000);
      load(with("ID=\"" + long1 + "\",START-DATE=\"" + NOON + "\",X-" + long1.toUpperCase(Locale.ROOT) + "=\"" + long1 + "\""));
      load(with("ID=\"" + long1 + "\",START-DATE=\"" + NOON + "\",X-" + long1.toUpperCase(Locale.ROOT) + "=\"b" + long1 + "\""));
      assertTrue(single(track.findings(), "DATERANGE_CHANGED").message().length() < 600);
    }
  }

  // ---------------------------------------------------------------- reserved query parameters

  /** Each ad has names of its own, so the message is another one when an ad leaves the window. */
  @Test
  void reservedParametersFromTheStart() {
    for (int n = 0; n < 6; n++) {
      load(live(6, 6, n, segments(n, 4)).replaceAll("seg(\\d+)\\.ts", "seg$1.ts?_HLS_ad$1=1"));
    }
    assertEquals(List.of(), codes(track.findings()), describe(track.findings()));
  }
}
