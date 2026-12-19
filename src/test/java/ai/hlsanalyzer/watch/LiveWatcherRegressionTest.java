package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.watch.LiveWatcherEdgeCasesTest.compare;
import static ai.hlsanalyzer.watch.LiveWatcherEdgeCasesTest.numbered;
import static ai.hlsanalyzer.watch.LiveWatcherEdgeCasesTest.playlist;
import static ai.hlsanalyzer.watch.LiveWatcherEdgeCasesTest.replay;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.validate.Finding;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Bugs in how live playlists are followed. */
class LiveWatcherRegressionTest {

  /** hls.js asks for delta updates, so a recording of it may have nothing else after the first load. This one stands still. */
  @Test
  void aStreamThatStallsWhileThePlayerGetsDeltaUpdates() {
    String delta = numbered(0, 14, 9);
    LiveWatcher.Result full = replay(6, numbered(0, 14, 0), numbered(0, 14, 0), numbered(0, 14, 0), numbered(0, 14, 0), numbered(0, 14, 0));
    assertEquals(List.of("STREAM_STALLED"), codes(full.findings()), "with full playlists");
    LiveWatcher.Result r = replay(6, numbered(0, 14, 0), delta, delta, delta, delta);
    assertEquals(List.of("STREAM_STALLED"), codes(r.findings()), describe(r.findings()));
  }

  /** A cache sends an older copy in between. Only segments 16 and 17 are new after the first load, with 15. */
  @Test
  void segmentsAreCountedTwiceAfterAnOldDeltaUpdate() {
    LiveWatcher.Result r = replay(6, numbered(0, 14, 0), numbered(3, 17, 9), numbered(1, 15, 9), numbered(3, 17, 9));
    assertEquals(3, r.summary().newSegments(), r.note());
  }

  /** The tag is in every delta update, and RFC 8216 §6.2.2 doesn't allow its value to decrease. */
  @Test
  void aDeltaUpdateWhoseMediaSequenceGoesBack() {
    LiveWatcher.Result r = replay(6, numbered(50, 64, 0), numbered(51, 65, 9), numbered(0, 14, 9), numbered(1, 15, 9));
    assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED"), codes(r.findings()), describe(r.findings()));
  }

  /** The removed segment is a filler that is also used elsewhere. Every later segment moves by one, so it is really gone. */
  @Test
  void aFillerSegmentThatIsReallyRemoved() {
    List<Finding> f = compare(playlist(0, List.of("a", "filler", "b", "filler", "c")), playlist(0, List.of("a", "b", "filler", "c", "d")));
    assertTrue(codes(f).contains("SEGMENT_REMOVED_OUT_OF_ORDER"), describe(f));
  }

  /** Nothing is gone here: every segment still has its number, and one has a new address. That is SEGMENT_CHANGED alone. */
  @Test
  void aSegmentWithANewAddressIsNotRemoved() {
    List<Finding> f = compare(playlist(0, List.of("a", "b", "c", "d")), playlist(0, List.of("a", "x", "c", "d")));
    assertEquals(List.of("SEGMENT_CHANGED"), codes(f), describe(f));
  }

  /** The same file, but other bytes of it (RFC 8216 §6.2.1). */
  @Test
  void aSegmentWithAnotherByteRange() {
    String before = "#EXTM3U\n#EXT-X-VERSION:4\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n#EXT-X-BYTERANGE:1000@0\nall.ts\n#EXTINF:6,\n"
        + "#EXT-X-BYTERANGE:1000@1000\nall.ts\n";
    List<Finding> f = compare(before, before.replace("1000@1000", "1000@5000"));
    assertEquals(List.of("SEGMENT_CHANGED"), codes(f), describe(f));
  }
}
