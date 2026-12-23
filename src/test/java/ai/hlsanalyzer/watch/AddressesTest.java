package ai.hlsanalyzer.watch;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.hlsanalyzer.playlist.PlaylistParser;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AddressesTest {

  @ParameterizedTest
  @CsvSource({
      "a.ts, a.ts, true",
      "a.ts, b.ts, false",
      "a.ts?n=1, a.ts?n=2, false",
      "a.ts?expires=1, a.ts?expires=2, false", // nothing is signed here, so nobody knows what it means
      "a.ts?token=x, a.ts?token=y, true",
      "a.ts?token=x, a.ts, true",
      "a.ts?token=x, b.ts?token=x, false",
      "a.ts?n=1&token=x, a.ts?n=2&token=y, false",
      "a.ts?n=1&signature=x&expires=10, a.ts?n=1&signature=y&expires=20, true",
      "a.ts?signature=x&expires=10&n=1, a.ts?expires=20&signature=y&n=2, false",
      "a.ts?X-Amz-Date=1&X-Amz-Expires=9&X-Amz-Signature=q, a.ts?X-Amz-Date=2&X-Amz-Expires=9&X-Amz-Signature=r, true",
      "/token=x/a.ts, /token=y/a.ts, true",
      "/token=x/a.ts, /token=y/b.ts, false"})
  void sameFile(String a, String b, boolean same) {
    assertEquals(same, Addresses.same(a, b));
    assertEquals(same, Addresses.same(b, a));
  }

  /** @param middle whether the segment in the middle is there */
  private static String playlist(int first, String query, boolean middle) {
    StringBuilder p = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:" + first + "\n");
    for (int i = first; i < first + 8; i++) {
      if (middle || i != first + 4) {
        p.append("#EXTINF:6.0,\ns").append(i).append(".ts").append(query).append('\n');
      }
    }
    return p.toString();
  }

  private static List<String> codes(String a, String b) {
    LiveTrack track = new LiveTrack("https://example.com/live.m3u8", 0);
    URI uri = URI.create("https://example.com/live.m3u8");
    track.load(PlaylistParser.parse(a, uri), 0);
    track.load(PlaylistParser.parse(b, uri), 6000);
    return track.findings().stream().map(f -> f.code()).toList();
  }

  @Test
  void aNewSignatureForEverySegmentIsNoChange() {
    assertEquals(List.of(), codes(playlist(10, "?signature=a&expires=3600", true), playlist(11, "?signature=b&expires=7200", true)));
  }

  @Test
  void aSegmentThatIsGoneIsFoundWithNewSignatures() {
    assertEquals(List.of("SEGMENT_CHANGED", "SEGMENT_REMOVED_OUT_OF_ORDER"),
        codes(playlist(10, "?signature=a", true), playlist(10, "?signature=b", false)).stream()
            .filter(c -> c.startsWith("SEGMENT_")).toList());
  }
}
