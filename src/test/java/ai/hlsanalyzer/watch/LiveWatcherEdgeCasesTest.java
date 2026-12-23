package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.Recording.Exchange;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Live playlists with filler that repeats, byte ranges and delta updates. Correct ones must give no finding. */
class LiveWatcherEdgeCasesTest {

  private static final URI URL = URI.create("https://example.com/live/index.m3u8");
  /** A channel that shows the same filler again and again, and the same ad twice in a row. */
  private static final List<String> CHANNEL = List.of("a", "filler", "b", "filler", "filler", "c", "ad", "ad", "d", "filler", "e", "f",
      "filler", "g", "h", "ad", "i", "j");

  static String playlist(long first, List<String> uris) {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:9\n#EXT-X-TARGETDURATION:6\n#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=36\n"
        + "#EXT-X-MEDIA-SEQUENCE:" + first + "\n");
    uris.forEach(u -> s.append("#EXTINF:6,\n").append(u).append(".ts\n"));
    return s.toString();
  }

  /** Segments {@code first} to {@code last}, of which the first {@code skipped} are left out. */
  static String numbered(int first, int last, int skipped) {
    List<String> uris = new ArrayList<>();
    for (int i = first + skipped; i <= last; i++) {
      uris.add("s" + i);
    }
    String p = playlist(first, uris);
    return skipped == 0 ? p : p.replaceFirst("#EXTINF", "#EXT-X-SKIP:SKIPPED-SEGMENTS=" + skipped + "\n#EXTINF");
  }

  static List<Finding> compare(String before, String after) {
    List<Finding> out = new ArrayList<>();
    LiveTrack.compare(PlaylistParser.parse(before, URL), PlaylistParser.parse(after, URL), URL.toString(), out, new HashSet<>());
    return out;
  }

  /** The loads of a player, one every {@code seconds}. */
  static LiveWatcher.Result replay(int seconds, String... playlists) {
    List<Exchange> loads = new ArrayList<>();
    for (int i = 0; i < playlists.length; i++) {
      loads.add(new Exchange(URL, Instant.parse("2026-01-01T00:00:00Z").plusSeconds((long) i * seconds), null, new Response(URL, URL, 200,
          playlists[i].getBytes(StandardCharsets.UTF_8), "application/vnd.apple.mpegurl", 0, false), true, null));
    }
    return LiveWatcher.replay(URL, loads);
  }

  // ---------------------------------------------------------------- filler

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 5, 8})
  void aWindowThatMovesOverFiller(int size) {
    for (int from = 0; from + size <= CHANNEL.size(); from++) {
      for (int to = from; to + size <= CHANNEL.size(); to++) {
        List<Finding> f = compare(playlist(from, CHANNEL.subList(from, from + size)), playlist(to, CHANNEL.subList(to, to + size)));
        assertEquals(List.of(), f, "from " + from + " to " + to);
      }
    }
  }

  @Test
  void windowsThatGrowAndShrink() {
    assertEquals(List.of(), compare(playlist(0, CHANNEL.subList(0, 3)), playlist(1, CHANNEL.subList(1, 18))));
    assertEquals(List.of(), compare(playlist(1, CHANNEL.subList(1, 16)), playlist(14, CHANNEL.subList(14, 18))));
    assertEquals(List.of(), compare(playlist(5, List.of()), playlist(5, CHANNEL.subList(5, 8))));
  }

  /** Nothing of the old window is left, although the same filler is in both. */
  @Test
  void windowsThatDoNotOverlap() {
    assertEquals(List.of(), compare(playlist(0, List.of("filler", "a", "filler", "b")), playlist(4, List.of("filler", "c", "filler"))));
    assertEquals(List.of(), compare(playlist(0, List.of("filler", "a", "filler", "b")), playlist(900, List.of("filler", "c", "filler"))));
  }

  @ParameterizedTest
  @ValueSource(ints = {2, 5, 8, 10, 11})
  void aRealRemovalBetweenFiller(int removed) {
    List<String> after = new ArrayList<>(CHANNEL);
    String gone = after.remove(removed);
    List<Finding> f = compare(playlist(0, CHANNEL), playlist(0, after));
    Finding r = single(f, "SEGMENT_REMOVED_OUT_OF_ORDER");
    assertTrue(r.message().contains("Segment " + gone + ".ts (media sequence " + removed + ")"), describe(f));
  }

  /**
   * the message has the name of a segment or a place in the file, so the same mistake looks new as soon as the window moves.
   * The report then has it twice, the second time with "Appeared while watching".
   */
  @ParameterizedTest
  @ValueSource(strings = {"#EXTINF:6,\n%d.m4s\n", "#EXTINF:6,\n#EXT-X-BYTERANGE:1500@%d000\nall.ts\n"})
  void aMistakeFromTheStartDoesNotAppearLater(String segment) {
    String[] loads = new String[3];
    for (int first = 0; first < loads.length; first++) {
      StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:" + (first + 1) + "\n");
      for (int i = first + 1; i < first + 6; i++) {
        s.append(segment.formatted(i));
      }
      loads[first] = s.toString();
    }
    List<Finding> f = replay(6, loads).findings();
    assertTrue(f.stream().noneMatch(x -> x.message().startsWith("Appeared while watching")), describe(f));
  }

  // ---------------------------------------------------------------- byte ranges

  /** Segments of 1000 bytes in one file. Only the first range has an offset, the others go on from there. */
  private static String ranges(int first, int count) {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:4\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:" + first + "\n");
    for (int i = first; i < first + count; i++) {
      s.append("#EXTINF:6,\n#EXT-X-BYTERANGE:").append(1000 + i % 3).append(i == first ? "@" + (i * 1001 - (i % 3 == 0 ? 0 : 1)) : "").append("\nall.ts\n");
    }
    return s.toString();
  }

  @Test
  void rangesWithoutAnOffsetGetOneWhenTheyAreFirst() {
    for (int step = 0; step < 9; step++) {
      assertEquals(List.of(), compare(ranges(10, 7), ranges(10 + step, 7)), "step " + step);
    }
  }

  // ---------------------------------------------------------------- delta updates

  @Test
  void deltaUpdatesBetweenFullPlaylists() {
    LiveWatcher.Result r = replay(6, numbered(0, 14, 0), numbered(1, 15, 9), numbered(2, 16, 9), numbered(3, 17, 0), numbered(4, 18, 9));
    assertEquals(List.of(), r.findings(), describe(r.findings()));
    assertEquals(4, r.summary().newSegments());
    assertEquals(0L, r.summary().firstMediaSequence());
    assertEquals(4L, r.summary().lastMediaSequence());
    assertEquals(6.0, r.summary().averageUpdateSeconds(), 1e-9);
  }

  @Test
  void aDeltaUpdateComesFirst() {
    LiveWatcher.Result r = replay(6, numbered(0, 14, 9), numbered(1, 15, 0), numbered(2, 16, 0));
    assertEquals(List.of(), r.findings(), describe(r.findings()));
    assertTrue(r.summary().newSegments() >= 1 && r.summary().newSegments() <= 2, r.summary().toString());
  }

  @Test
  void aSegmentThatChangedBehindDeltaUpdates() {
    LiveWatcher.Result r = replay(6, numbered(0, 14, 0), numbered(1, 15, 9), numbered(2, 16, 0).replace("s12.ts", "other.ts"));
    assertTrue(codes(r.findings()).contains("SEGMENT_CHANGED"), describe(r.findings()));
  }

  @Test
  void playlistsThatStartAgainBehindDeltaUpdates() {
    LiveWatcher.Result r = replay(6, numbered(50, 64, 0), numbered(51, 65, 9), numbered(0, 14, 0), numbered(1, 15, 0));
    assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED"), codes(r.findings()), describe(r.findings()));
  }

  @Test
  void theSameAnswerSeveralTimes() {
    String same = numbered(0, 14, 0);
    LiveWatcher.Result r = replay(2, same, same, same, numbered(1, 15, 0), numbered(1, 15, 9), numbered(1, 15, 9));
    assertEquals(List.of(), r.findings(), describe(r.findings()));
    assertEquals(1, r.summary().newSegments());
  }
}
