package ai.hlsanalyzer.play;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.play.Network.Span;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What can be written after {@code --simulate}. */
class NetworkTest {

  private static String problem(String text) {
    String message = assertThrows(IllegalArgumentException.class, () -> Network.parse(text), text).getMessage();
    assertFalse(message == null || message.isBlank());
    return message;
  }

  @Test
  void knownNames() {
    assertEquals(List.of("3g", "4g", "wifi", "train", "elevator"), Network.known().stream().map(Network::name).toList());
    for (Network n : Network.known()) {
      assertSame(n, Network.parse(n.name()));
      assertSame(n, Network.parse(" " + n.name().toUpperCase() + "\t"));
      assertEquals(!List.of("train", "elevator").contains(n.name()), n.steady(), n.name());
    }
  }

  @ParameterizedTest
  @CsvSource({"5mbps, 5000, 0.05", "800kbps, 800, 0.05", "0.5gbps, 500000, 0.05", "1.25mbps, 1250, 0.05", "0, 0, 0.05", "5mbps/100ms, 5000, 0.1",
      "5mbps/100, 5000, 0.1", "5mbps/1.5s, 5000, 1.5", "5 MBPS / 100 MS, 5000, 0.1", "10gbps/0, 10000000, 0", "5mbps/10s, 5000, 10"})
  void oneSpeed(String text, double kbps, double latency) {
    Network n = Network.parse(text);
    assertEquals(List.of(new Span(60, kbps)), n.spans());
    assertEquals(latency, n.latency(), 1e-12);
    assertTrue(n.steady());
  }

  @Test
  void aSpeedThatChanges() {
    Network n = Network.parse("5mbps*30s+0*10s+800kbps*500ms/100ms");
    assertEquals(List.of(new Span(30, 5000), new Span(10, 0), new Span(0.5, 800)), n.spans());
    assertEquals(0.1, n.latency(), 1e-12);
    assertFalse(n.steady());
    assertEquals(List.of(new Span(30, 5000), new Span(10, 0)), Network.parse(" 5mbps * 30 + 0 * 10 ").spans());
    assertTrue(Network.parse("5mbps*30s+5000kbps*10s").steady());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "5", "mbps", "5g", "6g", "-5mbps", "+5mbps", "5mbps+", "5mbps*", "5mbps/", "/100ms", "*", "+", "/", "1e9mbps", "0x10mbps",
      "NaN", "Infinity", "5,5mbps", "5mbps/100ms/100ms", "5mbps*30s*2", "5mbps*-3s", "5mbps/-1", "123456789kbps", "5.mbps", ".5mbps", "5.1234mbps",
      "\u0665mbps", "5mbps\u0000", "5mbps;3g", "<b>3g</b>", "3g 4g"})
  void notAConnection(String text) {
    String message = problem(text);
    assertTrue(message.startsWith("'" + text + "' is not a connection. Examples: 3g, 4g"), message);
  }

  @ParameterizedTest
  @ValueSource(strings = {"10.001gbps", "99999999gbps", "5mbps*0s", "5mbps*0.09s", "5mbps*99ms", "5mbps*3601s", "5mbps*99999s", "5mbps/10001ms", "5mbps/11s",
      "5mbps*30s+5mbps*0s"})
  void outOfRange(String text) {
    String message = problem(text);
    assertTrue(message.contains("at most 10"), message);
  }

  @Test
  void theNumberOfSpansIsLimited() {
    assertEquals(200, Network.parse("5mbps*1s+".repeat(199) + "0*1s").spans().size());
    assertEquals("a connection needs 1 to 200 spans", problem("5mbps*1s+".repeat(200) + "0*1s"));
    assertEquals("a connection needs 1 to 200 spans", problem("0*1s+".repeat(100_000) + "0*1s"));
  }

  @Test
  void aLongMistakeIsCut() {
    assertTrue(problem("x".repeat(1_000_000)).length() < 250);
  }

  @Test
  void notFromParse() {
    for (double wrong : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1}) {
      assertThrows(IllegalArgumentException.class, () -> new Network("x", List.of(new Span(wrong, 1000)), 0.1));
      assertThrows(IllegalArgumentException.class, () -> new Network("x", List.of(new Span(10, wrong)), 0.1));
      assertThrows(IllegalArgumentException.class, () -> new Network("x", List.of(new Span(10, 1000)), wrong));
    }
    assertThrows(IllegalArgumentException.class, () -> new Network("x", List.of(), 0.1));
  }

  /** Whatever is typed gives a connection within the limits or a message, never another exception. */
  @Test
  void anyText() {
    Random r = new Random(5);
    String[] parts = {"5", "0", "99999", "99999999", ".", "mbps", "kbps", "gbps", "s", "ms", "*", "+", "/", " ", "3g", "train", "-", "e", "\u00a0"};
    int good = 0;
    for (int i = 0; i < 100_000; i++) {
      StringBuilder b = new StringBuilder();
      for (int k = 1 + r.nextInt(8); k > 0; k--) {
        b.append(parts[r.nextInt(parts.length)]);
      }
      try {
        Network n = Network.parse(b.toString());
        good++;
        assertTrue(n.latency() >= 0 && n.latency() <= 10, b.toString());
        assertTrue(n.spans().stream().allMatch(s -> s.seconds() >= 0.1 && s.seconds() <= 3600 && s.kbps() >= 0 && s.kbps() <= 1e7), b.toString());
      } catch (IllegalArgumentException e) {
        assertFalse(e instanceof NumberFormatException, b.toString());
      }
    }
    assertTrue(good > 500, good + " connections");
  }
}
