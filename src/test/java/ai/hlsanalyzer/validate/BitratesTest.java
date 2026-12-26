package ai.hlsanalyzer.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.AppleStream;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.net.URI;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** RFC 8216 §4.1: the peak is the highest bitrate of neighboring segments that last 0.5 to 1.5 target durations together. */
class BitratesTest {

  private static Bitrates of(String playlist) {
    return Bitrates.of(PlaylistParser.parse(playlist, URI.create("https://example.com/v/a.m3u8")));
  }

  /** With a target duration of 6 s. @param segments seconds x bytes */
  private static Bitrates of(Iterable<String> segments) {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:4\n#EXT-X-TARGETDURATION:6\n");
    for (String x : segments) {
      s.append("#EXTINF:").append(x.split("x")[0]).append(",\n#EXT-X-BYTERANGE:").append(x.split("x")[1]).append("@0\na.ts\n");
    }
    return of(s.append("#EXT-X-ENDLIST\n").toString());
  }

  @Test
  void aConstantBitrate() {
    assertEquals(new Bitrates(1_000_000, 1_000_000), of(AppleStream.vod(1_000_000)));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "one large segment             | 6x750 6x2250 6x750 6x750  | 1500    | 3000",
      "2 s count with their neighbor | 6x750 2x1250              | 2000    | 2000",
      "3 s count alone               | 6x750 3x1000              | 1555.56 | 2666.67",
      "2.9 s don't                   | 6x750 2.9x1450 6x750      | 1583.89 | 1977.53",
      "9 s together count            | 2x1000 7x875 7x875        | 1375    | 1666.67",
      "9.1 s don't                   | 2x1000 7.1x888 7.1x888    | 1370.86 | 1370.86",
      "only one, and a short one     | 1x125                     | 1000    | 1000"})
  void averageAndPeak(String what, String segments, double average, double peak) {
    Bitrates b = of(java.util.List.of(segments.split(" ")));
    assertEquals(average, b.average(), 0.01);
    assertEquals(peak, b.peak(), 0.01);
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"#EXT-X-BYTERANGE:750000@0~ | ''", "#EXTINF:6.0,~ | ''", "#EXT-X-TARGETDURATION:6~ | ''",
      "TARGETDURATION:6 | TARGETDURATION:0", "TARGETDURATION:6 | TARGETDURATION:x", "EXTINF:6.0 | EXTINF:0", "EXTINF:6.0 | EXTINF:x",
      "#EXTINF | #EXT-X-GAP~#EXTINF", "BYTERANGE:750000@0 | BYTERANGE:many"})
  void nothingIsSaidWhenSomethingIsMissing(String from, String to) {
    String vod = AppleStream.vod(1_000_000);
    String changed = vod.replace(from.replace('~', '\n'), to.replace('~', '\n'));
    assertNotEquals(vod, changed);
    assertNull(of(changed));
  }

  @Test
  void aPlaylistWithoutSegments() {
    assertNull(of("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-ENDLIST\n"));
  }

  @Test
  void hugeSizesDoNotOverflow() {
    double rate = Long.MAX_VALUE * 8.0 / 6;
    Bitrates b = of(Collections.nCopies(3, "6x" + Long.MAX_VALUE));
    assertEquals(rate, b.average(), rate * 1e-9);
    assertEquals(rate, b.peak(), rate * 1e-9);
  }

  @Test
  void audioAndVideoAreAdded() {
    assertEquals(new Bitrates(11, 22), new Bitrates(1, 2).plus(new Bitrates(10, 20)));
  }

  @Test
  void manyShortSegments() {
    assertTimeout(TimeLimit.seconds(10), () -> assertEquals(1_000_000, of(Collections.nCopies(100_000, "0.001x125")).average(), 1));
  }
}
