package ai.hlsanalyzer.playlist;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TextTest {

  @Test
  void sameAsInTheClassLibrary() {
    for (int c = 0; c <= Character.MAX_VALUE; c++) {
      for (String s : new String[] {"" + (char) c, (char) c + " a" + (char) c + "b " + (char) c}) {
        assertEquals(s.strip(), Text.strip(s), "strip U+" + Integer.toHexString(c));
        assertEquals(s.trim(), Text.trim(s), "trim U+" + Integer.toHexString(c));
      }
    }
    assertEquals("", Text.strip(""));
    assertEquals("", Text.trim(""));
  }

  @Test
  void nonBreakingSpacesStay() {
    assertEquals("\u00A0a\u202F", Text.strip(" \u00A0a\u202F\t"));
    assertEquals("\u00A0a\u202F", Text.trim(" \u00A0a\u202F\t"));
  }
}
