package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Table;
import ai.hlsanalyzer.packager.PackagerReport;
import ai.hlsanalyzer.packager.Setting;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What the reports say about the program that made a stream. Only here is code marked: names in a stream can have backticks, too. */
class PackagerReportTest {

  private static final String MADE = "Made with FFmpeg 7.1 (libavformat 61.7.100), says the initialization section.";
  private static final String TITLE = "What to change in FFmpeg";
  private static final Setting KEYS = new Setting(List.of("APPLE_TARGET_DURATION", "APPLE_KEY_FRAMES_RARE"),
      "`-hls_time 6 -force_key_frames \"expr:gte(t,n_forced*2)\"` writes a key frame every two seconds, so that a segment can end after six.");
  private static final Setting STRANGE = new Setting(List.of("DEPRECATED_TAG"), "No `-x <b>|'a'` & no <i>.");

  private static final AnalysisReport REPORT = report(new PackagerReport("ffmpeg", "FFmpeg", "7.1 (libavformat 61.7.100)",
      "the initialization section", "https://ffmpeg.org/ffmpeg-formats.html#hls-2", List.of(KEYS, STRANGE)));

  private static AnalysisReport report(PackagerReport... packagers) {
    Finding finding = new Finding(Severity.WARNING, "APPLE_TARGET_DURATION", "See `this`.", Reports.URL, null, null);
    return Reports.report(finding).withPackagers(List.of(packagers));
  }

  private static List<String> text(boolean color, AnalysisReport r) {
    return new TextRenderer(color).render(r).replaceAll("\u001b\\[[0-9;]*m", "").lines().toList();
  }

  /** The table behind its title. */
  private static List<String> table(List<String> lines, String title) {
    return lines.stream().dropWhile(l -> !l.equals(title)).skip(1).takeWhile(l -> !l.isEmpty()).toList();
  }

  @Test
  void theText() {
    List<String> lines = text(false, REPORT);
    assertEquals(List.of(MADE, ""), lines.subList(2, 4), lines.toString());
    assertEquals(List.of("  APPLE_TARGET_DURATION   " + KEYS.text().replace("`", ""), "  APPLE_KEY_FRAMES_RARE",
        "  DEPRECATED_TAG          No -x <b>|'a' & no <i>."), table(lines, TITLE).subList(0, 3));
    assertTrue(lines.contains("           See `this`."), "a message stays as it is: " + lines);
  }

  @Test
  void inATerminal() {
    List<String> table = table(text(true, REPORT), TITLE);
    assertTrue(table.get(1).startsWith("  APPLE_KEY_FRAMES_RARE     "), "a long text goes on in the next line: " + table);
    for (String line : table) {
      assertTrue(line.length() <= 96 && !line.contains("`"), line);
    }
    assertTrue(text(true, REPORT).contains(MADE));
  }

  @Test
  void markdown() {
    List<String> lines = new MarkdownRenderer().render(REPORT).lines().toList();
    assertTrue(lines.stream().anyMatch(l -> l.endsWith(" info. " + MADE)), lines.toString());
    List<String> table = lines.stream().dropWhile(l -> !l.equals("## " + TITLE)).filter(l -> l.startsWith("|")).toList();
    assertEquals(List.of("| Finding | What to change |", "|---|---|", "| `APPLE_TARGET_DURATION`<br>`APPLE_KEY_FRAMES_RARE` | " + KEYS.text() + " |",
        "| `DEPRECATED_TAG` | No `-x &lt;b>\\|'a'` & no &lt;i>. |"), table.subList(0, 4));
  }

  @Test
  void html() {
    String html = new HtmlRenderer().render(REPORT);
    assertTrue(html.contains(" info. " + MADE + "</p>"), html);
    assertTrue(html.contains("<h2>" + TITLE + "</h2>"), html);
    assertTrue(html.contains("<tr><td><code>APPLE_TARGET_DURATION</code><br><code>APPLE_KEY_FRAMES_RARE</code></td>"
        + "<td><code>-hls_time 6 -force_key_frames &quot;expr:gte(t,n_forced*2)&quot;</code> writes a key frame"), html);
    assertTrue(html.contains("<td>No <code>-x &lt;b&gt;|&#39;a&#39;</code> &amp; no &lt;i&gt;.</td>"), html);
    assertTrue(html.contains("See `this`."), "a message stays as it is");
  }

  @Test
  void json() throws Exception {
    JsonNode r = new ObjectMapper().readTree(new JsonRenderer().render(REPORT));
    assertEquals(new ObjectMapper().readTree("""
        [{"id": "ffmpeg", "name": "FFmpeg", "version": "7.1 (libavformat 61.7.100)", "namedIn": "the initialization section",
          "documentation": "https://ffmpeg.org/ffmpeg-formats.html#hls-2", "settings": [
            {"codes": ["APPLE_TARGET_DURATION", "APPLE_KEY_FRAMES_RARE"], "text": "KEYS"}, {"codes": ["DEPRECATED_TAG"], "text": "STRANGE"}]}]
        """.replace("KEYS", KEYS.text().replace("\"", "\\\"")).replace("STRANGE", STRANGE.text())), r.get("packagers"));
    AnalysisReport little = report(new PackagerReport("elemental", "an encoder of AWS Elemental", null, "x", null, null));
    assertEquals(new ObjectMapper().readTree("[{\"id\": \"elemental\", \"name\": \"an encoder of AWS Elemental\", \"namedIn\": \"x\"}]"),
        new ObjectMapper().readTree(new JsonRenderer().render(little)).get("packagers"));
    assertFalse(new ObjectMapper().readTree(new JsonRenderer().render(Reports.report())).has("packagers"));
  }

  /** It is about the findings, so it comes before what somebody asked for. */
  @Test
  void theFirstTable() {
    PackagerReport second = new PackagerReport("bento4", "Bento4", null, null, "d", List.of(STRANGE));
    AnalysisReport r = REPORT.withPackagers(List.of(REPORT.packagers().get(0), second));
    assertEquals(List.of(TITLE, "What to change in Bento4"), ReportRenderer.tables(r).stream().map(Table::title).toList());
    assertTrue(ReportRenderer.tables(r).stream().allMatch(Table::marked));
    List<String> lines = text(false, r);
    assertTrue(lines.indexOf("Findings") < lines.indexOf(TITLE), lines.toString());
    assertTrue(lines.indexOf(TITLE) < lines.indexOf("What to change in Bento4"), lines.toString());
  }

  @Test
  void withoutSettings() {
    AnalysisReport r = report(new PackagerReport("bento4", "Bento4", null, "the initialization section", "d", null));
    for (ReportRenderer renderer : List.of(new TextRenderer(false), new MarkdownRenderer(), new HtmlRenderer())) {
      String out = renderer.render(r);
      assertTrue(out.contains("Made with Bento4, says the initialization section."), out);
      assertFalse(out.contains("What to change"), out);
      String without = renderer.render(Reports.report());
      assertFalse(without.contains("Made with") || without.contains("What to change"), without);
    }
  }
}
