package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class HtmlRendererTest {

  private static final Pattern TAG = Pattern.compile("<[^>]*>");

  private static String render(AnalysisReport report) {
    return new HtmlRenderer().render(report);
  }

  /** Every tag of the page in order, so two pages can be compared without their text. */
  private static List<String> tags(String html) {
    return TAG.matcher(html).results().map(MatchResult::group).toList();
  }

  private static List<String> attribute(String html, String name) {
    Pattern value = Pattern.compile("\\s" + name + "=\"([^\"]*)\"");
    return tags(html).stream().flatMap(t -> value.matcher(t).results()).map(m -> m.group(1)).toList();
  }

  private static String aiSeverity(String severity) {
    AiSummary ai = new AiSummary("m", "WARN", "s", List.of(new AiSummary.Issue(severity, "Title", "Text", "Fix")), 1);
    return render(Reports.report(List.of(), List.of(Reports.master()), ai, List.of()));
  }

  /** A report that has {@code text} in every place a playlist, a server or the model can reach. */
  private static AnalysisReport filledWith(String text) {
    PlaylistReport playlist = new PlaylistReport("audio", "http://example.com/stream/" + text, text, "media", 3, 6L, 1,
        6.0, false, text, null, null, null, null);
    PlaylistReport failed = new PlaylistReport(text, "http://cdn.example.com/" + text, null, null, null, null, null,
        null, null, null, null, null, null, "server said " + text);
    List<Finding> findings = List.of(
        new Finding(Severity.WARNING, "UNKNOWN_TAG", text, "http://example.com/stream/" + text, 3, text),
        new Finding(Severity.INFO, text, text, text, null, null));
    AiSummary ai = new AiSummary(text, text, text, List.of(new AiSummary.Issue(text, text, text, text, List.of(text))), 1);
    AnalysisReport.Counts counts = AnalysisReport.Counts.of(findings);
    return new AnalysisReport("hls-analyzer", text, "http://example.com/stream/" + text, text, Reports.STARTED, 1500,
        AnalysisReport.statusOf(counts), counts, List.of(playlist, failed), findings, null, ai, List.of(text),
        Map.of(Reports.URL, text));
  }

  // ------------------------------------------------------------------ content

  @Nested
  class Content {

    private final String html = render(Reports.report(
        List.of(new Finding(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", "1 segment(s) are longer.",
                "http://example.com/stream/v1/index.m3u8", 7, "RFC 8216 §4.3.3.1"),
            new Finding(Severity.INFO, "NOT_IN_THE_CATALOG", "Something.", Reports.URL, null, null)),
        List.of(Reports.master(), Reports.variant("v1/index.m3u8")), Reports.ai("A short summary."),
        List.of("ffprobe was not found.")));

    @Test
    void headerAndFooter() {
      assertTrue(html.startsWith("<!DOCTYPE html>\n<html lang=\"en\">"), html);
      assertTrue(html.contains("<title>HLS analysis: FAIL</title>"), html);
      assertTrue(html.contains("<span class=\"status FAIL\">FAIL</span>"), html);
      assertTrue(html.contains("<code>" + Reports.URL + "</code>"), html);
      assertTrue(html.contains("1 error(s), 0 warning(s), 1 info."), html);
      assertTrue(html.contains("HLS AI Analyzer test, 2026-01-02 03:04 UTC."), html);
      assertTrue(html.endsWith("</html>\n"), html);
    }

    @Test
    void findingsLinkToTheirCheck() {
      assertTrue(html.contains("<b><a href=\"https://hls-ai-analyzer.com/checks/EXTINF_EXCEEDS_TARGET\">"
          + "EXTINF_EXCEEDS_TARGET</a></b>"), html);
      assertTrue(html.contains("v1/index.m3u8:7</code>"), html);
      assertTrue(html.contains("<p>1 segment(s) are longer. <span class=\"muted\">RFC 8216 §4.3.3.1</span></p>"), html);
      assertTrue(html.contains("<b>NOT_IN_THE_CATALOG</b>"), "no link to a description that doesn't exist");
    }

    @Test
    void playlistsReviewAndNotes() {
      assertTrue(html.contains("<tr><td>variant</td><td><code>v1/index.m3u8</code></td><td>1280x720 2.50 Mbps"), html);
      assertTrue(html.contains("AI review <span class=\"muted mono\">test-model</span>"), html);
      assertTrue(html.contains("<p>A short summary.</p>"), html);
      assertTrue(html.contains("<strong>Short title</strong>"), html);
      assertTrue(html.contains("<strong>Fix:</strong> A recommendation."), html);
      assertTrue(html.contains("<li>ffprobe was not found.</li>"), html);
    }

    @Test
    void whatAnIssueIsBasedOn() {
      assertTrue(html.contains("<p>An observation of the model that no check confirms.</p>"), html);
      AiSummary ai = new AiSummary("m", "FAIL", "s", List.of(new AiSummary.Issue("error", "T", "E", "R", List.of("E1", "W1"))), 1);
      String page = render(Reports.report(List.of(), List.of(Reports.master()), ai, List.of()));
      assertTrue(page.contains("<p>Based on E1, W1</p>"), page);
      assertFalse(page.contains("no check confirms"), page);
    }

    @Test
    void emptyPartsAreLeftOut() {
      String empty = render(Reports.report());
      assertTrue(empty.contains("<span class=\"status OK\">OK</span>"), empty);
      assertTrue(empty.contains("No problems found."), empty);
      assertFalse(empty.contains("AI review"), empty);
      assertFalse(empty.contains("<h2>Notes</h2>"), empty);

      AiSummary noFix = new AiSummary("m", "OK", "", List.of(new AiSummary.Issue("info", "T", "E", " ")), null);
      assertFalse(render(Reports.report(List.of(), List.of(Reports.master()), noFix, List.of())).contains("Fix:"));
    }

    @Test
    void everyTagIsClosed() {
      List<String> open = new java.util.ArrayList<>();
      for (String tag : tags(html)) {
        String name = tag.replaceAll("^</?|[\\s>].*$", "").toLowerCase(Locale.ROOT);
        if (tag.startsWith("<!") || name.equals("meta")) {
          continue;
        }
        if (tag.startsWith("</")) {
          assertEquals(open.remove(open.size() - 1), name, "closed in the wrong order");
        } else {
          open.add(name);
        }
      }
      assertEquals(List.of(), open);
    }
  }

  // ------------------------------------------------------------------ hostile text

  @Nested
  class HostileText {

    @ParameterizedTest
    @ValueSource(strings = {
        "<script>alert(1)</script>",
        "</style><script>alert(1)</script>",
        "</code></p><img src=x onerror=alert(1)>",
        "\" onmouseover=\"alert(1)",
        "' onmouseover='alert(1)",
        "\"><svg/onload=alert(1)>",
        "--><script>alert(1)</script><!--",
        "</title></head><base href=//example.com>",
        "&lt;script&gt; & &#60;b&#62;",
        "javascript:alert(1)"})
    void neverBecomesMarkup(String text) {
      String html = render(filledWith(text));
      assertEquals(tags(render(filledWith("plain"))), tags(html), "the text changed the structure of the page");
      String escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
          .replace("'", "&#39;");
      assertTrue(html.contains("<p>Based on " + escaped + "</p>"), html);
      assertTrue(html.contains("<li>" + escaped + "</li>"), "the note should show the text as it was: " + html);
    }

    @Test
    void controlCharactersAreShownNotSent() {
      String html = render(filledWith("a\u0000b\u001b[2Jc\u0007d\re\u009bf\tg"));
      assertTrue(html.contains("<li>a\\x00b\\x1b[2Jc\\x07d\\x0de\\x9bf g</li>"), html);
      assertTrue(html.chars().noneMatch(c -> (c < 0x20 && c != '\n') || (c >= 0x7F && c <= 0x9F)), html);
    }

    @Test
    void playlistTextNeverReachesAnAttribute() {
      String html = render(filledWith("sentinel"));
      assertTrue(html.contains("sentinel"));
      assertEquals(List.of(), tags(html).stream().filter(t -> t.contains("sentinel")).toList());
    }
  }

  // ------------------------------------------------------------------ what the page may contain

  @Nested
  class SelfContained {

    private final String html = render(filledWith("<script src=https://example.com/x.js></script>"));

    @Test
    void policyForbidsEverythingButInlineStylesAndPictures() {
      assertTrue(html.contains("<meta http-equiv=\"Content-Security-Policy\" "
          + "content=\"default-src 'none'; style-src 'unsafe-inline'; img-src data:\">"), html);
      assertTrue(html.indexOf("Content-Security-Policy") < html.indexOf("<style>"), "the policy must come first");
    }

    @Test
    void noScriptsHandlersOrResources() {
      for (String tag : tags(html)) {
        String t = tag.toLowerCase(Locale.ROOT);
        assertFalse(t.matches("(?s)</?(script|link|img|iframe|object|embed|base|form|svg|video|audio|source).*"), tag);
        assertFalse(t.matches("(?s).*\\s(on\\w+|src|srcset|style|action|data)\\s*=.*"), tag);
      }
      String css = html.substring(html.indexOf("<style>"), html.indexOf("</style>"));
      assertFalse(css.contains("url(") || css.contains("@import"), css);
    }

    @Test
    void linksOnlyGoToTheSite() {
      List<String> links = attribute(html, "href");
      assertEquals(List.of("https://hls-ai-analyzer.com/checks/UNKNOWN_TAG", "https://hls-ai-analyzer.com"), links);
    }
  }

  // ------------------------------------------------------------------ severity class

  @Nested
  class SeverityClass {

    @ParameterizedTest
    @CsvSource({"error, error", "ERROR, error", "warning, warning", "info, info", "critical, info", "'', info",
        "'error x', info", "FAIL, info"})
    void onlyKnownSeveritiesBecomeAClass(String severity, String expected) {
      assertTrue(aiSeverity(severity).contains("<b class=\"" + expected + "\">" + severity + "</b>"),
          aiSeverity(severity));
    }

    @Test
    void missingSeverity() {
      assertTrue(aiSeverity(null).contains("<b class=\"info\"></b>"));
    }

    @Test
    void classesComeFromAFixedSet() {
      Set<String> known = Set.of("bars", "status WARN", "muted", "muted mono", "card", "head", "scroll", "info",
          "WARNING", "INFO");
      List<String> unknown = attribute(render(filledWith("x\" class=\"y")), "class").stream()
          .filter(c -> !known.contains(c)).toList();
      assertEquals(List.of(), unknown);
    }
  }
}
