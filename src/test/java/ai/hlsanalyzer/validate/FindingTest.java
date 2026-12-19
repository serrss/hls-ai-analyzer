package ai.hlsanalyzer.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The limit on the length of a message, and how it goes together with merging. */
class FindingTest {

  private static final List<String> PLACES = List.of("http://example.com/a", "http://example.com/b", "http://example.com/c");

  private static Finding f(String message) {
    return new Finding(Severity.ERROR, "X", message, PLACES.get(0), 1, null);
  }

  @Test
  void ordinaryMessagesStayAsTheyAre() {
    assertEquals("m".repeat(2000), f("m".repeat(2000)).message());
    assertEquals("", f("").message());
    assertNull(f(null).message());
  }

  @Test
  void aLongMessageIsCutAndSaysHowMuchIsMissing() {
    assertEquals("m".repeat(2000) + "… (3000 more characters)", f("m".repeat(5000)).message());
    assertEquals("m".repeat(2000) + "… (2998000 more characters)", f("m".repeat(3_000_000)).message());
  }

  @Test
  void aSurrogatePairIsNotCutInHalf() {
    String pair = "\uD83D\uDE00";
    for (String before : new String[] {"", "m"}) {
      String message = f(before + pair.repeat(5000)).message();
      assertEquals(message, new String(message.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
      int kept = message.indexOf('…');
      assertTrue(kept == 1999 || kept == 2000, kept + " characters kept");
      assertTrue(message.endsWith("… (" + (before.length() + 10_000 - kept) + " more characters)"), message);
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {10, 2000, 2100, 2201, 3_000_000})
  void aMergedFindingKeepsItsMessageAndTheCount(int length) {
    Finding one = f("m".repeat(length));
    Finding merged = one.mergedFor(PLACES);
    assertEquals(one.message() + " Also seen in 2 other place(s).", merged.message());
    assertEquals(one.message(), merged.ownMessage());
    assertEquals(merged, merged.mergedFor(PLACES), "merging again counts again, not twice");
    assertEquals(one.message(), merged.mergedFor(PLACES.subList(2, 3)).message());
    assertEquals(merged.message(), merged.withSource("http://example.com/d").message());
  }

  /** The message fits the limit until the count is added; then it must not be cut. */
  @ParameterizedTest
  @ValueSource(ints = {2170, 2200})
  void theCountDoesNotPushAMessageOverTheLimit(int length) {
    Finding one = f("m".repeat(length));
    Finding merged = one.mergedFor(PLACES);
    assertEquals(" Also seen in 2 other place(s).", merged.message().substring(merged.message().length() - 31));
    assertTrue(one.message().equals(merged.ownMessage()), "the message without the count is another one");
  }
}
