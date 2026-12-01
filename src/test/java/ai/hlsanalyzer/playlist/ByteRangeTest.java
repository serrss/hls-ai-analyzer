package ai.hlsanalyzer.playlist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** RFC 8216 §4.3.2.2 {@code <n>[@<o>]}. */
class ByteRangeTest {

  @Test
  void parsesLengthAndOffset() {
    ByteRange r = ByteRange.parse("1000@200").orElseThrow();
    assertEquals(1000, r.length());
    assertEquals(200L, r.offset());
    assertEquals(200L, r.resolvedOffset());
    assertEquals("1000@200", r.raw());
    assertEquals("bytes=200-1199", r.httpRange());
  }

  @Test
  void lengthOnlyHasNoOffsetUntilResolved() {
    ByteRange r = ByteRange.parse("1000").orElseThrow();
    assertNull(r.offset());
    assertNull(r.resolvedOffset());
    assertNull(r.httpRange(), "no Range header can be built without an offset");

    ByteRange resolved = r.withResolvedOffset(500L);
    assertNull(resolved.offset(), "the explicit offset stays absent");
    assertEquals(500L, resolved.resolvedOffset());
    assertEquals("bytes=500-1499", resolved.httpRange());
  }

  @Test
  void trimsWhitespaceButKeepsRawText() {
    ByteRange r = ByteRange.parse(" 10@0 ").orElseThrow();
    assertEquals(10, r.length());
    assertEquals(" 10@0 ", r.raw());
  }

  @Test
  void singleByteRange() {
    assertEquals("bytes=0-0", ByteRange.parse("1@0").orElseThrow().httpRange());
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"abc", "-1", "10@", "@10", "1.5", "10@-1", "10@5@6", "99999999999999999999",
      "9999999999999999999"})
  void rejectsMalformedOrOverflowingValues(String raw) {
    assertTrue(ByteRange.parse(raw).isEmpty(), "should reject '" + raw + "'");
  }
}
