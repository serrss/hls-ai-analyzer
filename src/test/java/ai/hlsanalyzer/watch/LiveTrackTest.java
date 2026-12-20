package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.watch.LiveWatcherTest.parse;
import static ai.hlsanalyzer.watch.LiveWatcherTest.window;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Splices;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** One playlist from load to load. What is compared between two loads is in LiveWatcherTest. */
class LiveTrackTest {

  private static final String URL = "http://example.com/live/index.m3u8";
  private static final String END = "#EXT-X-ENDLIST\n";

  private final LiveTrack track = new LiveTrack(URL, 0);

  /** Loads {@code playlist} at {@code seconds}. */
  private boolean load(double seconds, String playlist) {
    return track.load(parse(playlist), Math.round(seconds * 1000));
  }

  @Test
  void theFirstLoad() {
    assertNull(track.last());
    assertNull(track.firstSequence());
    assertTrue(load(0, window(10, 3, 6, 6.0)));
    assertTrue(track.changed());
    assertEquals(0, track.newSegments(), "what was there before isn't new");
    assertEquals(0, track.newSeconds());
    assertNull(track.averageUpdate());
    assertEquals(10L, track.firstSequence());
    assertEquals(10L, track.lastSequence());
    assertEquals(12, track.last().segments().get(2).sequence());
    assertFalse(track.ended() || track.notLive());
  }

  @Test
  void newMediaIsCounted() {
    load(0, window(10, 3, 6, 6.0));
    load(6, window(11, 3, 6, 5.5));
    assertEquals(1, track.newSegments());
    assertEquals(5.5, track.newSeconds(), 1e-9);
    load(9, window(11, 3, 6, 5.5));
    assertFalse(track.changed());
    assertEquals(1, track.newSegments());
    load(12, window(13, 3, 6, 5.5));
    assertTrue(track.changed());
    assertEquals(3, track.newSegments());
    assertEquals(16.5, track.newSeconds(), 1e-9);
    assertEquals(6.0, track.averageUpdate(), 1e-9);
    assertEquals(10L, track.firstSequence());
    assertEquals(13L, track.lastSequence());
  }

  @Test
  void mediaThatCameAndWentBetweenTwoLoads() {
    load(0, window(10, 3, 6, 4.0));
    load(60, window(25, 3, 6, 4.0));
    assertEquals(15, track.newSegments());
    assertEquals(60, track.newSeconds(), 1e-9, "12 segments were never seen");
    assertEquals(List.of(), track.findings());
  }

  @Test
  void segmentsWithoutADuration() {
    String broken = window(11, 3, 6, 6.0).replace("#EXTINF:6.0,\nseg13.ts", "#EXTINF:,\nseg13.ts");
    load(0, window(10, 3, 6, 6.0));
    load(6, broken);
    assertEquals(1, track.newSegments());
    assertEquals(0, track.newSeconds());
  }

  @Test
  void aRecordingIsNotLive() {
    assertFalse(load(0, window(0, 3, 6, 6.0) + END));
    assertTrue(track.notLive());
    assertFalse(track.ended(), "it was over before");
    assertEquals(List.of(), track.findings());
  }

  @Test
  void theEnd() {
    load(0, window(0, 3, 6, 6.0));
    assertFalse(load(6, window(0, 4, 6, 6.0) + END));
    assertTrue(track.ended());
    assertFalse(track.notLive());
    assertEquals(List.of("STREAM_ENDED"), codes(track.findings()));
    assertEquals(6, track.newSeconds(), 1e-9, "the last segment counts");
    assertTrue(track.progress("a").ended());
  }

  @Test
  void aMasterPlaylistInBetween() {
    load(0, window(0, 3, 6, 6.0));
    assertTrue(load(6, lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1", "v.m3u8")));
    assertFalse(track.changed());
    assertEquals(3, track.last().segments().size());
    load(12, window(2, 3, 6, 6.0));
    assertEquals(2, track.newSegments());
    assertEquals(List.of(), track.findings());
  }

  @Test
  void aReplacedStart() {
    load(0, window(500, 3, 6, 6.0));
    load(6, window(0, 3, 6, 6.0));
    assertEquals(0L, track.lastSequence());
    load(12, window(1, 3, 6, 6.0));
    assertEquals(1, track.newSegments(), "counted from the new start");
    assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED"), codes(track.findings()));
  }

  // ---------------------------------------------------------------- how long to wait

  /** RFC 8216 §6.3.4: the target duration after a change, half of it when nothing changed. */
  @ParameterizedTest
  @CsvSource({"6, 6000, 3000", "2, 2000, 1000", "1, 1000, 1000", "0, 1000, 1000", "7, 7000, 3500", "3600, 3600000, 1800000",
      "999999999999, 3600000, 1800000"})
  void pauses(String target, long changed, long same) {
    String p = window(0, 3, 6, 6.0).replace("DURATION:6", "DURATION:" + target);
    load(0, p);
    assertEquals(changed, track.pause(false));
    assertEquals(same, track.pause(true), "the next load fails");
    load(1, p);
    assertEquals(same, track.pause(false));
  }

  @Test
  void pausesWithoutATargetDuration() {
    assertEquals(3000, track.pause(true), "nothing was loaded yet");
    load(0, window(0, 3, 6, 6.0).replace("#EXT-X-TARGETDURATION:6\n", ""));
    assertEquals(6000, track.pause(false));
    assertNull(track.progress("a").target());
  }

  @Test
  void progress() {
    assertEquals(new Pace.Progress(URL, "a", null, 0, 0, false), track.progress("a"));
    load(1, window(0, 3, 6, 6.0));
    load(7, window(1, 3, 6, 6.0));
    assertEquals(new Pace.Progress(URL, "a", 6L, 6, 7000, false), track.progress("a"));
  }

  // ---------------------------------------------------------------- nothing new

  @Test
  void aStreamThatStandsStill() {
    for (int t = 0; t <= 18; t += 3) {
      load(t, window(0, 3, 6, 6.0));
    }
    assertEquals(List.of(), track.findings(), "three target durations are allowed");
    load(18.1, window(0, 3, 6, 6.0));
    load(40, window(0, 3, 6, 6.0));
    assertEquals(List.of("STREAM_STALLED"), codes(track.findings()), "once");
  }

  /** The server answers with errors for the first 24 seconds. Nobody knows when the last segment before that was published. */
  @Test
  void theFirstPlaylistComesLate() {
    load(24, window(0, 3, 6, 6.0));
    assertEquals(List.of(), track.findings(), describe(track.findings()));
  }

  @Test
  void theAverageStartsWithTheFirstPlaylist() {
    load(12, window(0, 3, 6, 6.0));
    load(18, window(1, 3, 6, 6.0));
    load(24, window(2, 3, 6, 6.0));
    assertEquals(6.0, track.averageUpdate(), 1e-9);
  }

  // ---------------------------------------------------------------- delta updates

  @Test
  void aDeltaUpdateWithANewSegmentIsAChange() {
    load(0, LiveWatcherEdgeCasesTest.numbered(0, 14, 0));
    load(6, LiveWatcherEdgeCasesTest.numbered(1, 15, 9));
    assertEquals(1, track.newSegments());
    assertEquals(6, track.newSeconds(), 1e-9);
    assertTrue(track.changed());
    assertEquals(6000, track.pause(false));
  }

  @Test
  void aDeltaUpdateWithoutNewSegmentsIsNone() {
    load(0, LiveWatcherEdgeCasesTest.numbered(0, 14, 0));
    load(6, LiveWatcherEdgeCasesTest.numbered(0, 14, 9));
    assertFalse(track.changed());
    assertEquals(3000, track.pause(false));
  }

  // ---------------------------------------------------------------- numbers that jump

  @Nested
  class Counting {

    /** Servers of a CDN don't have the same copy. One of them is older than everything in a short playlist. */
    @Test
    void anOldCopyWithOtherSegments() {
      load(0, window(1000, 3, 6, 6.0));
      load(6, window(990, 3, 6, 6.0));
      load(9, window(1001, 3, 6, 6.0));
      assertEquals(1, track.newSegments(), "only 1003 is new");
      assertEquals(6, track.newSeconds(), 1e-9);
    }

    /** The packager starts, and for a moment there is nothing in the playlist. */
    @Test
    void anEmptyPlaylistInBetween() {
      load(0, window(1000, 3, 6, 6.0));
      load(6, window(0, 0, 6, 6.0));
      load(9, window(1001, 3, 6, 6.0));
      assertEquals(1, track.newSegments(), "only 1003 is new");
    }

    /** A new encoder counts from the time of day in milliseconds. */
    @Test
    void moreThanAnIntCanHold() {
      load(0, window(0, 3, 6, 6.0));
      load(6, window(1_797_780_000_000L, 3, 6, 6.0));
      load(12, window(1_797_780_000_001L, 3, 6, 6.0));
      assertTrue(track.newSegments() > 0, "new segments: " + track.newSegments());
    }
  }

  // ---------------------------------------------------------------- what is checked in each playlist

  /** An ad every two segments from 2 on, each with a message without a checksum. */
  private static String ads(int first) {
    String p = window(first, 6, 6, 6.0, String.format("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:%02d:%02dZ", first * 6 / 60, first * 6 % 60));
    for (int n = Math.max(2, first); n < first + 6; n++) {
      if (n % 2 == 0 && n != 8) { // one ad is missing, so it isn't always the same number
        String message = Splices.insert(n, true, null);
        p = p.replace("#EXTINF:6.0,\nseg" + n + ".ts", String.format("#EXT-X-DATERANGE:ID=\"%d\",START-DATE=\"2026-01-01T00:%02d:%02dZ\","
            + "DURATION=6,SCTE35-OUT=%s00000000\n#EXTINF:6.0,\nseg%d.ts", n, n * 6 / 60, n * 6 % 60, message.substring(0, message.length() - 8), n));
      }
    }
    return p;
  }

  /** An encoder that doesn't set the checksums never does. That was there from the start, however many messages there are now. */
  @Test
  void wrongChecksumsFromTheStart() {
    for (int first = 1; first < 12; first++) {
      load(first * 6, ads(first));
    }
    assertEquals(List.of(), codes(track.findings()), describe(track.findings()));
  }

  @Test
  void aWrongChecksumThatAppears() {
    load(0, window(1, 1, 6, 6.0, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:06Z"));
    load(6, ads(1).replaceFirst("(?s)(seg2\\.ts\n).*", "$1"));
    assertTrue(single(track.findings(), "SCTE35_CHECKSUM_WRONG").message().startsWith("Appeared while watching: "), describe(track.findings()));
  }
}
