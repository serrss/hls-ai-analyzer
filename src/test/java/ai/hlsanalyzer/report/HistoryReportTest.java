package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import ai.hlsanalyzer.analysis.AnalysisReport.WatchSummary;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.IgnoreRules;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The history of a watch in the reports. */
class HistoryReportTest {

  private static final String SECRET = "fake" + "-value-" + "7d1e";
  private static final String URL = "https://example.com/a.m3u8";

  private static WatchEvent event(String time, String code, String playlist, String message, boolean over) {
    return new WatchEvent(Instant.parse(time), Severity.WARNING, code, playlist, URL, message, over, over ? 36.5 : null);
  }

  private static AnalysisReport report(WatchEvent... events) {
    return Reports.report(Reports.finding(Severity.WARNING, "STREAM_STALLED", "m", URL, null)).withExtra(List.of(), List.of(),
        new WatchSummary(URL, 60, 10, 0, 5, 1L, 6L, 6.0, false).with(List.of(), List.of(events)));
  }

  private static String render(ReportRenderer.Format format, AnalysisReport r) {
    return ReportRenderer.of(format, false, Path.of(".")).render(r);
  }

  private static final WatchEvent START = event("2026-01-01T23:59:01Z", "STREAM_STALLED", "720p", "No new segment.", false);

  @Test
  void beginningAndEndInUtc() {
    AnalysisReport r = report(START, event("2026-01-01T23:59:37.900Z", "STREAM_STALLED", "720p", "New segments again.", true));
    String text = render(ReportRenderer.Format.TEXT, r);
    assertTrue(text.contains("History (UTC)"), text);
    assertTrue(text.contains("  23:59:01  WARNING  STREAM_STALLED  720p"), text);
    assertTrue(text.contains("  23:59:37  OVER     STREAM_STALLED  720p"), text);
    String md = render(ReportRenderer.Format.MARKDOWN, r);
    assertTrue(md.contains("| 23:59:01 | WARNING | `STREAM_STALLED` | 720p | No new segment. |\n| 23:59:37 | over | "), md);
    String html = render(ReportRenderer.Format.HTML, r);
    assertTrue(html.contains("<h2>History (UTC)</h2>") && html.contains("<td>23:59:37</td><td>over</td>"), html);
  }

  @ParameterizedTest
  @EnumSource(names = {"TEXT", "MARKDOWN", "HTML"})
  void severalDaysHaveTheirDates(ReportRenderer.Format format) {
    String out = render(format, report(START, event("2026-01-02T00:00:01Z", "STREAM_STALLED", "720p", "x", true)));
    assertTrue(out.contains("2026-01-01 23:59:01") && out.contains("2026-01-02 00:00:01"), out);
  }

  @ParameterizedTest
  @EnumSource(names = {"TEXT", "MARKDOWN", "HTML"})
  void withoutEventsThereIsNoSection(ReportRenderer.Format format) {
    assertFalse(render(format, report()).contains("History"));
    assertFalse(render(format, Reports.report()).contains("History"));
  }

  @Test
  void whatAPlaylistSaysIsEscaped() {
    AnalysisReport r = report(event("2026-01-01T00:00:00Z", "SEGMENT_CHANGED", "<b>x|y</b>\n| z", "a|b\n<script>alert(1)</script> ![i](http://example.com) \u001b[2J", false));
    String html = render(ReportRenderer.Format.HTML, r);
    assertFalse(html.contains("<script>alert") || html.contains("<b>x"), html);
    assertTrue(html.contains("&lt;script&gt;alert(1)"), html);
    String row = render(ReportRenderer.Format.MARKDOWN, r).lines().filter(l -> l.startsWith("| 00:00:00")).findFirst().orElseThrow();
    assertEquals(6, row.replace("\\|", "").chars().filter(c -> c == '|').count(), row);
    assertFalse(row.contains("<script") || row.contains("<b>") || row.contains("](http"), row);
    for (ReportRenderer.Format f : List.of(ReportRenderer.Format.TEXT, ReportRenderer.Format.MARKDOWN, ReportRenderer.Format.HTML)) {
      assertFalse(render(f, r).contains("\u001b"), f.toString());
    }
  }

  @ParameterizedTest
  @EnumSource
  void tokensAreHidden(ReportRenderer.Format format) {
    String url = URL + "?token=" + SECRET;
    AnalysisReport r = report(new WatchEvent(Instant.EPOCH, Severity.ERROR, "PART_CHANGED", "name " + url, url, "x " + url + " -> y", true, 1.0));
    assertFalse(render(format, r.redacted()).contains(SECRET));
    WatchEvent e = r.redacted().watch().events().get(0);
    assertEquals(new WatchEvent(Instant.EPOCH, Severity.ERROR, "PART_CHANGED", "name " + URL + "?token=REDACTED", URL + "?token=REDACTED",
        "x " + URL + "?token=REDACTED -> y", true, 1.0), e);
  }

  @Test
  void ignoredChecksAreNotInTheHistory() {
    AnalysisReport r = report(START, event("2026-01-02T00:00:01Z", "PLAYLIST_RELOAD_FAILED", "720p", "x", false));
    AnalysisReport kept = r.without(IgnoreRules.parse(List.of("STREAM_*")));
    assertEquals(List.of("PLAYLIST_RELOAD_FAILED"), kept.watch().events().stream().map(WatchEvent::code).toList());
    assertEquals(10, kept.watch().reloads());
    assertNull(report(START).without(IgnoreRules.parse(List.of("STREAM_STALLED"))).watch().events());
  }

  @Test
  void oneLineOfJson() throws Exception {
    String line = JsonRenderer.line("News \"1\"\n", event("2026-01-01T00:00:00.250Z", "STREAM_STALLED", "720p", "a\nb\u2028", true));
    assertEquals(1, line.lines().count(), line);
    JsonNode e = new ObjectMapper().readTree(line);
    assertEquals("News \"1\"\n", e.path("stream").asText());
    assertEquals("2026-01-01T00:00:00.250Z", e.path("time").asText());
    assertEquals("WARNING", e.path("severity").asText());
    assertEquals(36.5, e.path("seconds").asDouble());
    JsonNode first = new ObjectMapper().readTree(JsonRenderer.line(null, START));
    assertFalse(first.has("stream") || first.has("seconds"), first.toString());
    assertFalse(first.path("over").asBoolean(true));
  }
}
