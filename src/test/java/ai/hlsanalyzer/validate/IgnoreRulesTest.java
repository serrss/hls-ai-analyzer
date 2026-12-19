package ai.hlsanalyzer.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class IgnoreRulesTest {

  private static Finding finding(String code) {
    return new Finding(Severity.WARNING, code, "m", "http://example.com/a.m3u8", 1, null);
  }

  private static boolean ignores(String code, String... values) {
    return IgnoreRules.parse(List.of(values)).ignores(finding(code));
  }

  @ParameterizedTest(name = "--ignore {0}: {1} -> {2}")
  @CsvSource(delimiter = '|', value = {
      "TAB_CHARACTER         | TAB_CHARACTER                        | true",
      "TAB_CHARACTER         | UNKNOWN_TAG                          | false",
      "MEDIA_SEQUENCE_*      | MEDIA_SEQUENCE_INVALID               | true",
      "MEDIA_SEQUENCE_*      | DISCONTINUITY_SEQUENCE_INVALID       | false",
      "MEDIA_SEQUENCE_*      | MEDIA_MISSING_NAME                   | false",
      "SEC_*                 | SEC_KEY_PUBLIC                       | true",
      "SEC_*                 | SEGMENT_EMPTY                        | false",
      "SEC*                  | SEC_KEY_PUBLIC                       | true",
      "TAB_CHARACTER*        | TAB_CHARACTER                        | true",
      "*                     | TAB_CHARACTER                        | true",
      "*                     | SEC_KEY_PUBLIC                       | true",
      "tab_character         | TAB_CHARACTER                        | true",
      "Sec_*                 | SEC_KEY_PUBLIC                       | true"})
  void exactAndPrefix(String rule, String code, boolean ignored) {
    assertEquals(ignored, ignores(code, rule));
  }

  @Test
  void anExactCodeIsNotAPrefix() {
    assertFalse(ignores("NOT_A_PLAYLIST_RESPONSE", "NOT_A_PLAYLIST"));
    assertTrue(ignores("NOT_A_PLAYLIST_RESPONSE", "NOT_A_PLAYLIST*"));
  }

  @Test
  void listsSpacesAndRepeatedOptionsAddUp() {
    IgnoreRules rules = IgnoreRules.parse(List.of(" TAB_CHARACTER , unknown_tag,, ", "SEC_*"));
    assertTrue(rules.ignores(finding("TAB_CHARACTER")));
    assertTrue(rules.ignores(finding("UNKNOWN_TAG")));
    assertTrue(rules.ignores(finding("SEC_MIXED_CONTENT")));
    assertFalse(rules.ignores(finding("WHITESPACE")));
    assertFalse(rules.isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", ",", " , ,, "})
  void nothingButSeparatorsMeansNoRules(String value) {
    IgnoreRules rules = IgnoreRules.parse(List.of(value));
    assertTrue(rules.isEmpty());
    assertFalse(rules.ignores(finding("TAB_CHARACTER")));
  }

  @Test
  void noValuesMeansNoRules() {
    assertTrue(IgnoreRules.parse(List.of()).isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {"TAB_CHARACTERS", "NO_SUCH_*", "SEC", "SEC_", "SEC_*_HTTP", "*_HTTP", "**", "TAB CHARACTER",
      "TAB_CHARACTER;UNKNOWN_TAG"})
  void rulesThatMatchNoCheckAreRejected(String value) {
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> IgnoreRules.parse(List.of(value)));
    assertEquals("no check matches '" + value + "'", e.getMessage());
  }

  @Test
  void oneTypoRejectsTheWholeListAndIsQuotedAsTyped() {
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> IgnoreRules.parse(List.of("SEC_*", "TAB_CHARACTER, tab_charakter ,UNKNOWN_TAG")));
    assertEquals("no check matches 'tab_charakter'", e.getMessage());
  }

  /** Upper-casing "i" gives a dotted capital in Turkish. */
  @Test
  void caseFoldingDoesNotDependOnTheLocale() {
    Locale before = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR"));
      assertTrue(ignores("SEC_MIXED_CONTENT", "sec_mixed_content"));
    } finally {
      Locale.setDefault(before);
    }
  }
}
