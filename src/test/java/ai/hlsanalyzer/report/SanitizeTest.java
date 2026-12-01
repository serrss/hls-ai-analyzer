package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SanitizeTest {

  @Test
  void nullBecomesEmpty() {
    assertEquals("", Sanitize.text(null));
  }

  @Test
  void cleanTextIsReturnedAsIs() {
    String s = "plain text, café   — 中文";
    assertSame(s, Sanitize.text(s));
  }

  @Test
  void newlineIsKeptAndTabBecomesASpace() {
    assertEquals("a\nb c", Sanitize.text("a\nb\tc"));
  }

  @ParameterizedTest(name = "U+{0}")
  @CsvSource({"0000, \\x00", "0007, \\x07", "0008, \\x08", "000D, \\x0d", "001B, \\x1b", "001F, \\x1f",
      "007F, \\x7f", "0085, \\x85", "009B, \\x9b", "009F, \\x9f"})
  void controlCharactersAreEscaped(String hex, String expected) {
    char c = (char) Integer.parseInt(hex, 16);
    assertEquals("a" + expected + "b", Sanitize.text("a" + c + "b"));
  }

  @Test
  void terminalEscapeSequencesAreNeutralized() {
    assertEquals("\\x1b[31mred\\x1b[0m \\x1b]0;title\\x07", Sanitize.text("\u001b[31mred\u001b[0m \u001b]0;title\u0007"));
  }

  @Test
  void escapingStartsMidString() {
    assertEquals("prefix\\x1bsuffix", Sanitize.text("prefix\u001bsuffix"));
  }
}
