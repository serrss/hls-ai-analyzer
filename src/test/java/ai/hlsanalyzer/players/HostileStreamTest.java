package ai.hlsanalyzer.players;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Playlists that are made to keep {@code --players} busy, or to fill its report. One megabyte must not take longer than ten seconds. */
class HostileStreamTest {

  private static final int SIZE = 4_000_000; // so large that work done again for each line shows on a fast machine too
  private static final Duration LIMIT = TimeLimit.seconds(10);
  private static final String ONE_QUALITY = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\nv.m3u8\n";
  private static final String ONE_SEGMENT = "#EXTINF:6,\n1.ts\n#EXT-X-ENDLIST\n";
  private static final String HEAD = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n";

  /** So many bytes of lines that have a number. */
  private static String fill(int size, IntFunction<String> part) {
    StringBuilder b = new StringBuilder();
    for (int i = 0; b.length() < size; i++) {
      b.append(part.apply(i));
    }
    return b.toString();
  }

  private static Playlist parse(String text) {
    return PlaylistParser.parse(text, URI.create("https://example.com/master.m3u8"));
  }

  /** All players about a master playlist whose playlists are all the same. */
  private static List<PlayerReport> ask(String master, String media) {
    Playlist top = parse(master);
    Playlist same = parse(media);
    List<PlayerReport> reports = assertTimeoutPreemptively(LIMIT, () -> Players.check(top, u -> same, u -> null, Players.wanted("all"), Players.Refused.NOTHING));
    assertEquals(8, reports.size());
    for (PlayerReport r : reports) {
      int length = r.points().stream().mapToInt(p -> p.text().length()).sum();
      assertTrue(length < 5000, r.name() + " says " + length + " characters");
    }
    return reports;
  }

  /** Dubbed into thousands of languages, in thousands of qualities. */
  @ParameterizedTest
  @ValueSource(strings = {"one group", "a group for each track", "endless CODECS"})
  void manySoundTracks(String how) {
    boolean groups = how.startsWith("a group");
    String tracks = fill(SIZE / 2, i -> "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"" + (groups ? i : "a") + "\",NAME=\"" + i + "\",URI=\"" + i + "\"\n");
    String qualities = how.startsWith("endless") ? "#EXT-X-STREAM-INF:AUDIO=\"a\",CODECS=\"" + "mp4a,".repeat(SIZE / 10) + "avc1\"\nv\n"
        : fill(SIZE / 2, i -> "#EXT-X-STREAM-INF:AUDIO=\"" + (groups ? i : "a") + "\",CODECS=\"avc1,mp4a\"\n" + i + "\n");
    assertEquals(PlayerReport.Plays.YES, ask("#EXTM3U\n" + tracks + qualities, HEAD + ONE_SEGMENT).get(0).plays());
  }

  @Test
  void manyQualities() {
    ask("#EXTM3U\n" + fill(SIZE, i -> "#EXT-X-STREAM-INF:BANDWIDTH=" + i + ",CODECS=\"c" + i + ",mp4a.40.2\"\n" + i + "\n"), HEAD + ONE_SEGMENT);
  }

  @Test
  void manySubtitles() {
    ask("#EXTM3U\n" + fill(SIZE, i -> "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"" + i + "\",URI=\"" + i + "\"\n")
        + "#EXT-X-STREAM-INF:SUBTITLES=\"s\"\nv\n",
        HEAD + "#EXTINF:6,\n1.vtt\n");
  }

  /** The report names some of them, and says how many more there are. */
  @Test
  void codecsThatDontExist() {
    List<PlayerReport> r = ask("#EXTM3U\n#EXT-X-STREAM-INF:CODECS=\"" + fill(SIZE, i -> "c" + i + ",") + "avc1\"\nv\n", HEAD + ONE_SEGMENT);
    assertTrue(r.get(3).points().get(0).text().endsWith("c5 in MPEG-TS and 14 more."), r.get(3).toString());
    ask("#EXTM3U\n#EXT-X-STREAM-INF:CODECS=\"" + "x".repeat(SIZE) + "\"\nv\n", HEAD + ONE_SEGMENT);
  }

  @ParameterizedTest
  @ValueSource(strings = {"one for each segment", "all for one segment", "all for many segments", "a long one"})
  void keysOfAnyKind(String how) {
    IntFunction<String> key = i -> "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"com.example." + i + "\"\n";
    IntFunction<String> segment = i -> "#EXTINF:6,\n" + i + ".ts\n";
    ask(ONE_QUALITY, HEAD + switch (how) {
      case "one for each segment" -> fill(SIZE, i -> key.apply(i) + segment.apply(i));
      case "all for one segment" -> fill(SIZE, key) + ONE_SEGMENT;
      case "all for many segments" -> fill(SIZE / 2, key) + fill(SIZE / 2, segment);
      default -> "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"" + "x".repeat(SIZE) + "\"\n" + ONE_SEGMENT;
    });
  }

  @Test
  void everythingAtOnce() {
    ask("#EXTM3U\n#EXT-X-VERSION:99999999999999999999\n#EXT-X-DEFINE:NAME=\"a\",VALUE=\"" + "{$a}".repeat(1000) + "\"\n#EXT-X-STREAM-INF:CODECS=\"{$a}\"\n{$a}\n",
        HEAD + "#EXT-X-MAP:URI=\"i\"\n" + fill(SIZE, i -> "#EXT-X-DISCONTINUITY\n#EXT-X-BYTERANGE:1@0\n#EXTINF:" + (i % 3 == 0 ? "1e308" : "0.01") + ",\n" + i
        + (i % 2 == 0 ? ".ts" : ".mp4") + "\n"));
    ask(ONE_QUALITY, HEAD + ONE_SEGMENT + fill(SIZE, i -> "#EXT-X-DATERANGE:ID=\"" + i + "\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"" + i
        + "\",X-ASSET-URI=\"a\"\n"));
  }
}
