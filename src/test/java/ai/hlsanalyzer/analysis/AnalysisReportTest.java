package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnalysisReportTest {

  private static Finding f(Severity s, String source, Integer line) {
    return new Finding(s, "C_" + s, "m", source, line, null);
  }

  @Test
  void countsAndStatus() {
    AnalysisReport.Counts c = AnalysisReport.Counts.of(List.of(f(Severity.ERROR, "a", 1), f(Severity.WARNING, "a", 1),
        f(Severity.WARNING, "b", 1), f(Severity.INFO, "a", null)));
    assertEquals(new AnalysisReport.Counts(1, 2, 1), c);
    assertEquals(AnalysisReport.Status.FAIL, AnalysisReport.statusOf(c));
    assertEquals(AnalysisReport.Status.WARN, AnalysisReport.statusOf(new AnalysisReport.Counts(0, 1, 5)));
    assertEquals(AnalysisReport.Status.OK, AnalysisReport.statusOf(new AnalysisReport.Counts(0, 0, 5)));
  }

  @Test
  void hasAtLeastFollowsSeverityOrder() {
    AnalysisReport warn = Reports.report(f(Severity.WARNING, "a", 1));
    assertFalse(warn.hasAtLeast(Severity.ERROR));
    assertTrue(warn.hasAtLeast(Severity.WARNING));
    assertTrue(warn.hasAtLeast(Severity.INFO));
    AnalysisReport info = Reports.report(f(Severity.INFO, "a", 1));
    assertFalse(info.hasAtLeast(Severity.WARNING));
    assertTrue(info.hasAtLeast(Severity.INFO));
    assertFalse(Reports.report().hasAtLeast(Severity.INFO));
  }

  @Test
  void orderIsSeverityThenSourceThenLineWithLinelessFirst() {
    List<Finding> in = new ArrayList<>(List.of(f(Severity.INFO, "a", null), f(Severity.ERROR, "b", 2),
        f(Severity.ERROR, "b", null), f(Severity.ERROR, "a", 9), f(Severity.WARNING, null, 1)));
    in.sort(AnalysisReport.ORDER);
    assertEquals(List.of(f(Severity.ERROR, "a", 9), f(Severity.ERROR, "b", null), f(Severity.ERROR, "b", 2),
        f(Severity.WARNING, null, 1), f(Severity.INFO, "a", null)), in);
  }

  @Test
  void withExtraMergesDedupesSortsAndRecounts() {
    Finding warning = f(Severity.WARNING, "a", 1);
    AnalysisReport base = Reports.report(List.of(warning), List.of(Reports.master()), null, List.of("first note"));
    AnalysisReport.WatchSummary watch = new AnalysisReport.WatchSummary("u", 30, 5, 0, 3, 1L, 4L, 6.0, false);

    AnalysisReport r = base.withExtra(List.of(f(Severity.ERROR, "z", 1), warning), List.of("second note"), watch);
    assertEquals(List.of(f(Severity.ERROR, "z", 1), warning), r.findings(), "duplicate dropped, errors first");
    assertEquals(new AnalysisReport.Counts(1, 1, 0), r.counts());
    assertEquals(AnalysisReport.Status.FAIL, r.status());
    assertEquals(List.of("first note", "second note"), r.notes());
    assertSame(watch, r.watch());
    assertEquals(base.url(), r.url());
    assertEquals(base.excerpts(), r.excerpts());

    AnalysisReport again = r.withExtra(List.of(), List.of(), null);
    assertSame(watch, again.watch(), "a null watch summary keeps the existing one");
  }

  @Test
  void withAiReplacesSummaryAndNotesOnly() {
    AnalysisReport base = Reports.report(f(Severity.ERROR, "a", 1));
    AiSummary ai = Reports.ai("summary");
    AnalysisReport r = base.withAi(ai, List.of("n"));
    assertSame(ai, r.ai());
    assertEquals(List.of("n"), r.notes());
    assertEquals(base.findings(), r.findings());
    assertEquals(base.counts(), r.counts());
    assertEquals(base.status(), r.status());
    assertNull(base.withAi(null, List.of()).ai());
  }
}
