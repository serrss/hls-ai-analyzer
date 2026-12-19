package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Where the lines of a report end: after 96 columns in a terminal, nowhere else. */
class TextWrappingTest {

  private static final String NL = System.lineSeparator();
  private static final String INDENT = "           ";
  private static final String REFERENCE = "RFC 8216bis, Appendix B.1";

  private static AnalysisReport report(String message, String reference) {
    return Reports.report(List.of(new Finding(Severity.WARNING, "X", message, Reports.URL, 3, reference)), List.of(Reports.master()),
        null, List.of());
  }

  private static String plain(String coloured) {
    return coloured.replaceAll("\u001b\\[[0-9;]*m", "");
  }

  /** The lines of the message of the only finding. */
  private static List<String> message(boolean color, String message, String reference) {
    List<String> all = plain(new TextRenderer(color).render(report(message, reference))).lines().toList();
    int from = all.indexOf(all.stream().filter(l -> l.startsWith("  WARNING")).findFirst().orElseThrow()) + 1;
    return all.subList(from, from + all.subList(from, all.size()).indexOf(""));
  }

  @ParameterizedTest
  @CsvSource({"95,1", "96,1", "97,2"})
  void theLastColumn(int columns, int lines) {
    String words = "ab ".repeat((columns - INDENT.length()) / 3 - 1);
    words += "x".repeat(columns - INDENT.length() - words.length());
    assertEquals(lines, message(true, words, null).size());
    assertEquals(1, message(false, words, null).size());
  }

  @ParameterizedTest
  @ValueSource(ints = {30, 55, 57, 58, 59, 60, 61, 70, 84, 85, 86, 170})
  void theReferenceStaysInOnePiece(int length) {
    String words = "abcd ".repeat(length / 5).strip();
    List<String> lines = message(true, words, REFERENCE);
    assertTrue(lines.get(lines.size() - 1).endsWith("(" + REFERENCE + ")"), lines.toString());
    lines.forEach(l -> assertTrue(l.length() <= 96 && l.startsWith(INDENT) && l.charAt(INDENT.length()) != ' ', l));
    assertEquals(words + " (" + REFERENCE + ")", String.join(" ", lines.stream().map(String::strip).toList()));
  }

  @Test
  void addressesAreNeverSplit() {
    String url = "https://example.com/" + "a/".repeat(80) + "v.m3u8";
    assertEquals(List.of(INDENT + "Could not fetch", INDENT + url, INDENT + "in time. (" + REFERENCE + ")"),
        message(true, "Could not fetch " + url + " in time.", REFERENCE));
  }

  @Test
  void everyColorEndsOnItsLine() {
    PlaylistReport p = new PlaylistReport("variant", "http://example.com/stream/v.m3u8", "label ".repeat(30).strip(), "media", 3, 6L, 10,
        60.0, false, "VOD", null, null, null, null);
    AnalysisReport r = Reports.report(List.of(new Finding(Severity.ERROR, "X", "word ".repeat(50).strip(), Reports.URL, 1, REFERENCE)),
        List.of(Reports.master(), p), Reports.ai("s"), List.of("note ".repeat(40).strip()));
    for (String line : new TextRenderer(true).render(r).split(NL)) {
      int open = line.split("\u001b\\[[1-9]", -1).length - 1;
      assertTrue(open == 0 || line.lastIndexOf("\u001b[0m") > line.replaceAll("\u001b\\[0m", "    ").lastIndexOf("\u001b["), line);
    }
  }

  @Test
  void withoutColorNothingIsWrapped() {
    String words = "word ".repeat(60).strip();
    PlaylistReport p = new PlaylistReport("variant", "http://example.com/stream/v.m3u8", words, "media", 3, 6L, 10, 60.0, false, "VOD",
        null, null, null, null);
    String text = new TextRenderer(false).render(Reports.report(List.of(new Finding(Severity.ERROR, "X", words, Reports.URL, 1, REFERENCE)),
        List.of(Reports.master(), p), null, List.of(words)));
    assertTrue(text.contains(NL + "            " + words + " · v3 · VOD · 10 segments · "), text);
    assertTrue(text.contains(NL + INDENT + words + " (" + REFERENCE + ")" + NL), text);
    assertTrue(text.contains(NL + "note: " + words + NL), text);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "a", "  leading", "trailing  ", "two  spaces"})
  void shortMessages(String message) {
    List<String> lines = message(true, message, REFERENCE);
    assertEquals(1, lines.size());
    assertTrue(lines.get(0).endsWith("(" + REFERENCE + ")"), lines.toString());
  }
}
