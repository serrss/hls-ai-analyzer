package ai.hlsanalyzer.play;

import static ai.hlsanalyzer.testutil.Ladders.BASE;
import static ai.hlsanalyzer.testutil.Ladders.document;
import static ai.hlsanalyzer.testutil.Ladders.variant;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.TextAnalysis;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.testutil.TimeLimit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Playlists that someone made to break the simulation. They may be nonsense, but the result has to be finite and come soon. */
class SimulationTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final List<Network> NETWORKS = List.of(Network.parse("3g"), Network.parse("10gbps/0"), Network.parse("0"), Network.parse("train"),
      Network.parse("1kbps*1s+".repeat(199) + "0*3600s"));

  /** @param size what EXT-X-BYTERANGE says, or null */
  private static Document media(String name, int count, String extinf, String size) {
    List<String> lines = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-TARGETDURATION:6"));
    for (int i = 0; i < count; i++) {
      lines.add("#EXTINF:" + extinf + ",");
      if (size != null) {
        lines.add("#EXT-X-BYTERANGE:" + size + "@0");
      }
      lines.add(i + ".ts");
    }
    return document(name, lines.toArray(String[]::new));
  }

  private static Simulation play(List<Document> all, String what) throws Exception {
    long start = System.nanoTime();
    Simulation s = Simulation.of(TextAnalysis.ladder(all, u -> null), NETWORKS, BASE);
    long millis = (System.nanoTime() - start) / 1_000_000;
    assertTrue(millis < TimeLimit.millis(3000), what + " took " + millis + " ms");
    String text = JSON.writeValueAsString(s) + s.findings() + s.notes();
    assertFalse(text.contains("NaN") || text.contains("Infinity"), what + ": " + text);
    noNegatives(JSON.readTree(JSON.writeValueAsString(s)), what);
    return s;
  }

  private static void noNegatives(JsonNode n, String what) {
    assertTrue(!n.isNumber() || n.asDouble() >= 0, what + ": " + n);
    n.forEach(x -> noNegatives(x, what));
  }

  @ParameterizedTest
  @ValueSource(strings = {"1", "999", "1000000000000000000", "9223372036854775807", "9223372036854775808", "99999999999999999999999", "-5", "1.5", "0x10", ""})
  void anyBandwidth(String bandwidth) throws Exception {
    for (String size : new String[] {null, "0", "1", "600000", "9223372036854775807", "9999999999999999999"}) {
      play(List.of(document("m.m3u8", "#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=" + bandwidth + ",AVERAGE-BANDWIDTH=" + bandwidth, "a.m3u8", variant(900000, "", "b.m3u8")),
          media("a.m3u8", 40, "6", size), media("b.m3u8", 40, "6", size)), bandwidth + " with segments of " + size);
    }
  }

  /** A tiny duration makes a huge bitrate. */
  @ParameterizedTest
  @ValueSource(strings = {"0.000000001", "0.0001", "0.001", "0.04", "0.1", "6", "180", "3600"})
  void anyDuration(String extinf) throws Exception {
    for (String size : new String[] {null, "0", "1", "600000", "9223372036854775807"}) {
      play(List.of(media("a.m3u8", 120, extinf, size)), extinf + " s alone with " + size);
      play(List.of(document("m.m3u8", "#EXTM3U", variant(900000, "", "a.m3u8"), variant(2000000, "", "b.m3u8")), media("a.m3u8", 120, extinf, size),
          media("b.m3u8", 40, "6", size)), extinf + " s with " + size);
    }
  }

  @Test
  void aDurationThatIsAlmostNothing() throws Exception {
    String tiny = "0." + "0".repeat(300) + "1";
    play(List.of(media("a.m3u8", 3, tiny, "9223372036854775807")), "1e-301 s");
    play(List.of(media("a.m3u8", 3, "0." + "0".repeat(400) + "1", "600000")), "1e-401 s");
  }

  /** One line of a playlist must not keep the analyzer busy for hours. */
  @Test
  void aSegmentThatLastsForYears() throws Exception {
    for (String extinf : List.of("50000", "1000000", "1000000000", "9".repeat(300))) {
      play(List.of(document("m.m3u8", "#EXTM3U", variant(900000, "", "a.m3u8")), media("a.m3u8", 2, extinf, null)), "EXTINF:" + extinf);
      play(List.of(media("a.m3u8", 2, extinf, "600000")), "EXTINF:" + extinf + " of 600 kB");
    }
  }

  @Test
  void aMasterPlaylistWithThousandsOfVariants() throws Exception {
    List<String> lines = new ArrayList<>(List.of("#EXTM3U"));
    List<Document> all = new ArrayList<>();
    for (int i = 0; i < 500; i++) {
      lines.add(variant(300_000 + i, "RESOLUTION=640x360", i + ".m3u8"));
      all.add(media(i + ".m3u8", 100, "2", "70000"));
    }
    all.add(0, document("m.m3u8", lines.toArray(String[]::new)));
    play(all, "500 variants"); // Analyzer.MAX_PLAYLISTS
  }

  @Test
  void randomNonsense() throws Exception {
    Random r = new Random(9);
    String[] numbers = {"0", "1", "6", "0.001", "60", "-1", "1e5", "", "9223372036854775807", "99999999999999999999", "abc", "600000", "2500000"};
    for (int i = 0; i < 300; i++) {
      List<Document> all = new ArrayList<>();
      List<String> top = new ArrayList<>(List.of("#EXTM3U"));
      top.add("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"g\",NAME=\"n\"" + (r.nextBoolean() ? ",URI=\"0.m3u8\"" : ""));
      for (int v = 0; v < 1 + r.nextInt(4); v++) {
        top.add("#EXT-X-STREAM-INF:BANDWIDTH=" + numbers[r.nextInt(numbers.length)] + (r.nextBoolean() ? ",RESOLUTION=" + r.nextInt(3) + "x" + r.nextInt(3) : "")
            + (r.nextBoolean() ? ",AUDIO=\"g\"" : ""));
        top.add(r.nextInt(4) + ".m3u8");
      }
      for (int m = 0; m < 4; m++) {
        List<String> lines = new ArrayList<>(List.of("#EXTM3U"));
        for (int k = r.nextInt(12); k > 0; k--) {
          String extinf = numbers[r.nextInt(numbers.length)];
          lines.add("#EXTINF:" + (extinf.length() > 5 ? "7" : extinf) + ","); // see aSegmentThatLastsForYears
          lines.add(r.nextInt(3) == 0 ? "#EXT-X-GAP" : "#EXT-X-BYTERANGE:" + numbers[r.nextInt(numbers.length)]);
          lines.add(r.nextInt(5) == 0 ? "http://[bad" : k + ".ts");
        }
        all.add(document(m + ".m3u8", lines.toArray(String[]::new)));
      }
      all.add(0, document("m.m3u8", top.toArray(String[]::new)));
      play(all, String.join("\n", top));
    }
  }

  @Test
  void theNotesSayWhatIsGuessed() {
    Simulation s = Simulation.of(TextAnalysis.ladder(List.of(media("a.m3u8", 40, "6", null)), u -> null), List.of(Network.parse("4g")), BASE);
    assertEquals(List.of("The simulation plays the first 180 seconds.", "The size of 30 segments is not known, so the simulation takes it from the declared bandwidth.",
        "A live stream is simulated as if all of its segments were there already."), s.notes());
  }
}
