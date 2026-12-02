package ai.hlsanalyzer.playlist;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** RFC 8216 §4.2 attribute-list parsing. */
class AttributeListTest {

  @Test
  void parsesQuotedAndUnquotedValuesInOrder() {
    AttributeList a = AttributeList.parse(
        "BANDWIDTH=1280000,CODECS=\"avc1.4d401f,mp4a.40.2\",RESOLUTION=1280x720,NAME=\"A=B\"");

    assertEquals(Optional.of("1280000"), a.get("BANDWIDTH"));
    assertFalse(a.isQuoted("BANDWIDTH"));
    assertEquals("avc1.4d401f,mp4a.40.2", a.getOrNull("CODECS"), "commas inside quotes belong to the value");
    assertTrue(a.isQuoted("CODECS"));
    assertEquals("A=B", a.getOrNull("NAME"), "'=' inside quotes belongs to the value");
    assertEquals(List.of("BANDWIDTH", "CODECS", "RESOLUTION", "NAME"), List.copyOf(a.asMap().keySet()));
    assertTrue(a.problems().isEmpty(), a.problems().toString());
  }

  @Test
  void emptyQuotedStringIsStillQuoted() {
    AttributeList a = AttributeList.parse("URI=\"\"");
    assertEquals("", a.getOrNull("URI"));
    assertTrue(a.isQuoted("URI"));
    assertEquals(Optional.of(new AttributeList.Value("", true)), a.value("URI"));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"   "})
  void blankInputIsEmptyWithoutProblems(String text) {
    AttributeList a = AttributeList.parse(text);
    assertTrue(a.asMap().isEmpty());
    assertTrue(a.problems().isEmpty());
  }

  @Test
  void duplicateNameKeepsFirstValueAndReportsIt() {
    AttributeList a = AttributeList.parse("A=1,A=2");
    assertEquals("1", a.getOrNull("A"));
    assertEquals(List.of("attribute A appears more than once"), a.problems());
  }

  @Test
  void unterminatedQuoteKeepsRestAsUnquotedValue() {
    AttributeList a = AttributeList.parse("A=1,C=\"unterminated");
    assertEquals("unterminated", a.getOrNull("C"));
    assertFalse(a.isQuoted("C"));
    assertEquals(List.of("unterminated quoted-string for attribute C"), a.problems());
  }

  @Test
  void attributeWithoutValueIsReported() {
    AttributeList a = AttributeList.parse("JUNK,A=1");
    assertEquals("1", a.getOrNull("A"));
    assertEquals(List.of("attribute without a value: 'JUNK'"), a.problems());
  }

  @Test
  void invalidNameIsReportedButKept() {
    AttributeList a = AttributeList.parse("lower=1");
    assertEquals("1", a.getOrNull("lower"));
    assertEquals(1, a.problems().size());
    assertTrue(a.problems().get(0).startsWith("invalid attribute name 'lower'"), a.problems().toString());
  }

  @Test
  void charactersAfterClosingQuoteAreReportedAndSkipped() {
    AttributeList a = AttributeList.parse("B=\"q\"x,C=3");
    assertEquals("q", a.getOrNull("B"));
    assertEquals("3", a.getOrNull("C"));
    assertEquals(List.of("unexpected characters after quoted value of B"), a.problems());
  }

  @Test
  void toleratesSpacesAndEmptyPairs() {
    AttributeList a = AttributeList.parse("A=1,,B=2, C=3,");
    assertEquals(List.of("A", "B", "C"), List.copyOf(a.asMap().keySet()));
    assertTrue(a.problems().isEmpty(), a.problems().toString());
  }

  @Test
  void integerAcceptsOnlyDecimalIntegersThatFitInALong() {
    AttributeList a = AttributeList.parse(
        "OK=1000,NEG=-5,FLOAT=1.5,WORD=abc,HUGE=99999999999999999999,MAX=9223372036854775807");
    assertEquals(Optional.of(1000L), a.integer("OK"));
    assertEquals(Optional.of(Long.MAX_VALUE), a.integer("MAX"));
    assertEquals(Optional.empty(), a.integer("NEG"));
    assertEquals(Optional.empty(), a.integer("FLOAT"));
    assertEquals(Optional.empty(), a.integer("WORD"));
    assertEquals(Optional.empty(), a.integer("HUGE"), "overflow must not throw");
    assertEquals(Optional.empty(), a.integer("ABSENT"));
  }

  @Test
  void decimalParsesNumbersAndRejectsWords() {
    AttributeList a = AttributeList.parse("FRAME-RATE=29.970,X=abc");
    assertEquals(Optional.of(29.97), a.decimal("FRAME-RATE"));
    assertEquals(Optional.empty(), a.decimal("X"));
    assertEquals(Optional.empty(), a.decimal("ABSENT"));
  }

  @Test
  void resolutionRequiresLowercaseX() {
    AttributeList a = AttributeList.parse("A=1280x720,B=1280X720,C=1280x,D=axb");
    assertArrayEquals(new int[] {1280, 720}, a.resolution("A").orElseThrow());
    assertTrue(a.resolution("B").isEmpty());
    assertTrue(a.resolution("C").isEmpty());
    assertTrue(a.resolution("D").isEmpty());
  }

  @Test
  void staticHelpers() {
    assertTrue(AttributeList.isDecimalInteger("0"));
    assertFalse(AttributeList.isDecimalInteger("-1"));
    assertFalse(AttributeList.isDecimalInteger(null));
    assertTrue(AttributeList.isHexSequence("0x1F"));
    assertTrue(AttributeList.isHexSequence("0X1f"));
    assertFalse(AttributeList.isHexSequence("1F"));
    assertFalse(AttributeList.isHexSequence("0x"));
    assertFalse(AttributeList.isHexSequence(null));
    assertTrue(AttributeList.isResolution("1920x1080"));
    assertFalse(AttributeList.isResolution("1920*1080"));
    assertFalse(AttributeList.isResolution(null));
  }

  @Test
  void accessorsOnAbsentAttributes() {
    AttributeList a = AttributeList.empty();
    assertFalse(a.has("X"));
    assertNull(a.getOrNull("X"));
    assertFalse(a.isQuoted("X"));
    assertTrue(a.value("X").isEmpty());
  }

  @Test
  void mapAndProblemsAreReadOnly() {
    AttributeList a = AttributeList.parse("A=1,A=2");
    assertThrows(UnsupportedOperationException.class, () -> a.asMap().put("B", new AttributeList.Value("2", false)));
    assertThrows(UnsupportedOperationException.class, () -> a.problems().add("x"));
  }

  @Test
  void toStringShowsValues() {
    assertTrue(AttributeList.parse("A=1").toString().contains("A="));
  }
}
