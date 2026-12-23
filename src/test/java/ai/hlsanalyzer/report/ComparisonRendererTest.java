package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.StreamComparison;
import ai.hlsanalyzer.analysis.StreamComparison.Change;
import ai.hlsanalyzer.analysis.StreamComparison.Difference;
import ai.hlsanalyzer.analysis.StreamComparison.Mistake;
import ai.hlsanalyzer.analysis.StreamComparison.Result;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The section about another stream in text, Markdown and HTML. Names in it come from both streams, so they can be anything. */
class ComparisonRendererTest {

  private static final String NL = System.lineSeparator();
  private static final String OTHER = "https://example.com/old.m3u8";
  private static final Pattern TAG = Pattern.compile("<[^>]*>");

  private static final Result SAMPLE = new Result(OTHER, 2, List.of(
      new Difference(Change.REMOVED, "quality", List.of("640x360"), false, null, null, null, "Slow connections have nothing that fits."),
      new Difference(Change.ADDED, "audio", List.of("English", "Deutsch"), false, null, null, null, null),
      new Difference(Change.CHANGED, "quality", List.of("1920x1080", "1280x720"), true, "Codecs", "avc1", "hvc1", null)),
      List.of(new Mistake(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", 0, 2, "Segments are longer."), new Mistake(Severity.INFO, "UNKNOWN_TAG", 3, 1,
          "A tag.")), List.of("A note."));

  private static String render(ReportRenderer renderer, Result comparison) {
    return renderer.render(Reports.report().withComparison(comparison)).replace(System.lineSeparator(), "\n");
  }

  // ---------------------------------------------------------------- content

  @Test
  void text() {
    String out = render(new TextRenderer(false), SAMPLE);
    assertTrue(out.endsWith(String.join(NL, "", "Compared with  " + OTHER,
        "  3 differences, and 2 checks that find something more or less often.",
        "  - 640x360  removed", "    Slow connections have nothing that fits.",
        "  + audio English; Deutsch  added",
        "  ~ all qualities  Codecs: avc1 → hvc1",
        "  + ERROR    EXTINF_EXCEEDS_TARGET  new",
        "  - INFO     UNKNOWN_TAG  found 3 → 1 times",
        "  note: A note.", "")), out);
  }

  @Test
  void textWithColors() {
    String esc = "\u001b[", end = "\u001b[0m";
    String out = render(new TextRenderer(true), SAMPLE);
    for (String sign : List.of("31m-", "32m+", "33m~")) {
      assertTrue(out.contains("  " + esc + sign + end + " " + esc + "1m"), sign + " in " + out);
    }
    String plain = render(new TextRenderer(false), SAMPLE);
    assertTrue(out.replaceAll("\u001b\\[[0-9]+m", "").endsWith(plain.substring(plain.indexOf("Compared with"))), "the same words: " + out);
  }

  @Test
  void markdown() {
    String out = render(new MarkdownRenderer(), SAMPLE);
    assertTrue(out.contains("""

        ## Compared with `https://example.com/old.m3u8`

        3 differences, and 2 checks that find something more or less often.

        | Where | What changed | Effect |
        |---|---|---|
        | 640x360 | removed | Slow connections have nothing that fits. |
        | audio English; Deutsch | added |  |
        | all qualities | Codecs: avc1 → hvc1 |  |

        | Severity | Check | Before | Now | Message |
        |---|---|---|---|---|
        | ERROR | `EXTINF_EXCEEDS_TARGET` | 0 | 2 | Segments are longer. |
        | INFO | `UNKNOWN_TAG` | 3 | 1 | A tag. |

        > A note.
        """), out);
  }

  @Test
  void html() {
    String out = render(new HtmlRenderer(), SAMPLE);
    for (String part : List.of("<p><code>" + OTHER + "</code></p>", "<p class=\"muted\">3 differences, and 2 checks that find something more or less "
            + "often.</p>", "<tr><td>640x360</td><td>removed<br><span class=\"muted\">Slow connections have nothing that fits.</span></td><td></td>"
            + "<td></td></tr>", "<tr><td>audio English; Deutsch</td><td>added</td><td></td><td></td></tr>",
        "<tr><td>all qualities</td><td>Codecs</td><td>avc1</td><td>hvc1</td></tr>",
        "<tr><td class=\"ERROR\">ERROR</td><td><code>EXTINF_EXCEEDS_TARGET</code><br><span class=\"muted\">Segments are longer.</span></td>"
            + "<td>0</td><td>2</td></tr>", "<p class=\"muted\">A note.</p>")) {
      assertTrue(out.contains(part), part + "\nis not in\n" + out);
    }
  }

  @Test
  void noTablesWithoutRows() {
    Result nothing = new Result(OTHER, 1, List.of(), List.of(), List.of());
    assertTrue(render(new TextRenderer(false), nothing).endsWith("  No differences." + NL));
    assertFalse(render(new MarkdownRenderer(), nothing).contains("| Where |"));
    assertFalse(render(new HtmlRenderer(), nothing).contains("<th>Where</th>"));
  }

  // ---------------------------------------------------------------- hostile names

  /** A stream that has {@code name} in every place that a difference quotes. */
  private static List<Document> stream(String url, String name) {
    String top = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",LANGUAGE=\"en\",NAME=\"" + name + "\",CHANNELS=\"" + name + "\",CHARACTERISTICS=\""
        + name + "\",URI=\"en.m3u8\"\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",LANGUAGE=\"" + name + "\",NAME=\"2 " + name + "\",URI=\"s" + name.length()
        + ".m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,CODECS=\"" + name + "\",VIDEO-RANGE=\"" + name + "\",HDCP-LEVEL=\"" + name
        + "\"\nv.m3u8\n";
    String media = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-KEY:METHOD=\"" + name + "\",URI=\"k\"\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n";
    URI base = URI.create(url);
    return List.of(new Document(base, top), new Document(base.resolve("v.m3u8"), media), new Document(base.resolve("en.m3u8"), media));
  }

  private static Result compared(String before, String after) {
    return StreamComparison.compare(stream("https://a.example.com/m.m3u8", before), List.of(), stream("https://b.example.com/m.m3u8", after),
        List.of());
  }

  /** The same length, so that nothing but the text can be different. */
  private static String harmless(String name) {
    return "x".repeat(name.length());
  }

  private static List<String> tags(String html) {
    return TAG.matcher(html).results().map(MatchResult::group).toList();
  }

  /** Cells of a row as GitHub splits them: a pipe counts unless a backslash is before it, and that one can be escaped, too. */
  private static int cells(String row) {
    return row.replaceAll("\\\\\\p{Punct}", "").replaceAll("[^|]", "").length() - 1;
  }

  @ParameterizedTest
  @ValueSource(strings = {"<script>alert(1)</script>", "</td></tr></table><h1>x", "' onmouseover='alert(1)", "a|b", "a\\|b", "|---|---|", "`a`",
      "``` a", "![x](https://example.com/x.png)", "[x](javascript:alert(1))", "<!-- a", "&lt;b&gt;", "\u001b[2J\u001b]0;owned\u0007", "a\rb", "a\u009bb",
      "a\u0085b", "a\u0000b", "a\u000bb\u000cc", "\\", "a\tb", "  ", "# a", "→", "%s %n", "$1 \\1"})
  void namesFromAStream(String name) {
    for (Result r : List.of(compared("plain", name), compared(name, "plain"))) {
      assertTrue(r.differences().size() >= 8, r.toString());
      Result plain = r.differences().get(r.differences().size() - 1).after().equals("plain") ? compared(harmless(name), "plain")
          : compared("plain", harmless(name));

      String text = render(new TextRenderer(false), r);
      assertTrue(text.chars().noneMatch(c -> c < ' ' && c != '\n' || c >= 0x7F && c <= 0x9F), text);
      assertEquals(render(new TextRenderer(false), plain).lines().count(), text.lines().count(), text);

      String markdown = render(new MarkdownRenderer(), r);
      List<String> rows = markdown.substring(markdown.indexOf("| Where |")).lines().takeWhile(l -> l.startsWith("|")).toList();
      assertEquals(r.differences().size() + 2, rows.size(), markdown);
      rows.forEach(row -> assertEquals(3, cells(row), row));
      assertTrue(markdown.chars().noneMatch(c -> c < ' ' && c != '\n' || c >= 0x7F && c <= 0x9F), markdown);
      assertFalse(markdown.contains("<script") || markdown.contains("](") || markdown.contains("<!--") || markdown.contains("</td"), markdown);

      assertEquals(tags(render(new HtmlRenderer(), plain)), tags(render(new HtmlRenderer(), r)));
    }
  }

  /** Line breaks can't come from a playlist, but a table must not depend on that. */
  @ParameterizedTest
  @ValueSource(strings = {"a\nb", "a\n\n# b", "a\n| x | y | z |\n", "a\r\nb", "<b>\n</b>|`"})
  void anythingInEveryField(String s) {
    Result r = new Result(s, 1, List.of(new Difference(Change.CHANGED, s, List.of(s, s), false, s, s, s, s),
        new Difference(Change.ADDED, s, List.of(s), true, null, null, null, s)), List.of(new Mistake(Severity.INFO, "X", 1, 2, s)), List.of(s));
    String out = render(new MarkdownRenderer(), r);
    String section = out.substring(out.indexOf("## Compared with"));
    assertEquals(1, section.lines().filter(l -> l.startsWith("#")).count(), section);
    List<String> rows = section.lines().filter(l -> l.startsWith("|")).toList();
    assertEquals(4 + 3, rows.size(), section);
    for (int i = 0; i < rows.size(); i++) {
      assertEquals(i < 4 ? 3 : 5, cells(rows.get(i)), rows.get(i));
    }
    Result plain = new Result("x", 1, List.of(new Difference(Change.CHANGED, "x", List.of("x", "x"), false, "x", "x", "x", "x"),
        new Difference(Change.ADDED, "x", List.of("x"), true, null, null, null, "x")), List.of(new Mistake(Severity.INFO, "X", 1, 2, "x")),
        List.of("x"));
    assertEquals(tags(render(new HtmlRenderer(), plain)), tags(render(new HtmlRenderer(), r)));
  }

  @Test
  void theJsonReportKeepsNamesAsTheyAre() throws Exception {
    String name = "a|b`<i>\u001b[2J";
    AnalysisReport r = Reports.report().withComparison(compared("plain", name));
    String json = new JsonRenderer().render(r);
    assertFalse(json.contains("\u001b"), json);
    List<String> after = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json).path("comparison").path("differences")
        .findValuesAsText("after");
    assertTrue(after.contains(name), after.toString());
  }
}
