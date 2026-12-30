package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.packager.PackagerReport;
import ai.hlsanalyzer.report.ReportRenderer;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Baseline;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.IgnoreRules;
import ai.hlsanalyzer.validate.Severity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

  @Test
  void withoutDropsFindingsRecountsAndSaysSo() {
    Finding error = new Finding(Severity.ERROR, "EXTINF_INVALID", "m", "a", 1, null);
    Finding warning = new Finding(Severity.WARNING, "SEC_MIXED_CONTENT", "m", "a", 2, null);
    Finding tag = new Finding(Severity.INFO, "UNKNOWN_TAG", "m", "a", 3, null);
    Finding otherTag = new Finding(Severity.INFO, "UNKNOWN_TAG", "m", "b", 3, null);
    AnalysisReport base = Reports.report(List.of(error, warning, tag, otherTag), List.of(Reports.master()),
        Reports.ai("s"), List.of("first note"));

    AnalysisReport r = base.without(IgnoreRules.parse(List.of("unknown_tag,EXTINF_INVALID")));
    assertEquals(List.of(warning), r.findings());
    assertEquals(new AnalysisReport.Counts(0, 1, 0), r.counts());
    assertEquals(AnalysisReport.Status.WARN, r.status());
    assertFalse(r.hasAtLeast(Severity.ERROR));
    assertEquals(List.of("first note", "Ignored by --ignore: EXTINF_INVALID (1), UNKNOWN_TAG (2)."), r.notes());
    assertEquals(base.playlists(), r.playlists());
    assertEquals(base.excerpts(), r.excerpts());
    assertSame(base.ai(), r.ai());
    assertEquals(4, base.findings().size(), "the original is unchanged");

    AnalysisReport nothing = base.without(IgnoreRules.parse(List.of("*")));
    assertEquals(List.of(), nothing.findings());
    assertEquals(AnalysisReport.Status.OK, nothing.status());
  }

  private static Baseline baseline(Path dir, Finding... known) throws IOException {
    Path file = dir.resolve("baseline.json");
    Files.writeString(file, ReportRenderer.of(ReportRenderer.Format.JSON, false, dir).render(Reports.report(known)));
    return Baseline.read(file);
  }

  @Test
  void withoutABaselineDropsKnownFindingsRecountsAndSaysSo(@TempDir Path dir) throws IOException {
    Finding error = f(Severity.ERROR, "a", 1);
    Finding warning = f(Severity.WARNING, "a", 2);
    Finding info = f(Severity.INFO, "b", null);
    AnalysisReport base = Reports.report(List.of(error, warning, info), List.of(Reports.master()), Reports.ai("s"),
        List.of("first note"));

    AnalysisReport r = base.without(baseline(dir, error, info));
    assertEquals(List.of(warning), r.findings());
    assertEquals(new AnalysisReport.Counts(0, 1, 0), r.counts());
    assertEquals(AnalysisReport.Status.WARN, r.status());
    assertFalse(r.hasAtLeast(Severity.ERROR));
    assertEquals(List.of("first note", "Left out by --baseline: 2 known finding(s)."), r.notes());
    assertEquals(base.playlists(), r.playlists());
    assertEquals(base.excerpts(), r.excerpts());
    assertSame(base.ai(), r.ai());
    assertEquals(3, base.findings().size(), "the original is unchanged");

    AnalysisReport nothing = base.without(baseline(dir, error, warning, info));
    assertEquals(List.of(), nothing.findings());
    assertEquals(AnalysisReport.Status.OK, nothing.status());
    assertSame(base, base.without(baseline(dir, f(Severity.ERROR, "z", 1))), "nothing known, no note");
  }

  /** Each of these makes a copy, and what isn't named there would be lost. */
  @Test
  void everyCopyKeepsWhatWasAddedBefore(@TempDir Path dir) throws IOException {
    StreamComparison.Result comparison = new StreamComparison.Result("https://example.com/a.m3u8", 1, List.of(
        new StreamComparison.Difference(StreamComparison.Change.ADDED, "quality", List.of("640x360"), false, null, null, null, null)),
        List.of(), List.of());
    List<AnalysisReport.Corrected> fixes = List.of(new AnalysisReport.Corrected("https://example.com/b.m3u8", "out/b.m3u8", List.of()));
    Finding error = new Finding(Severity.ERROR, "EXTINF_INVALID", "m", "a", 1, null);
    AnalysisReport plain = Reports.report(error, f(Severity.INFO, "b", 2));
    assertNull(plain.comparison());

    List<PackagerReport> packagers = List.of(new PackagerReport("ffmpeg", "FFmpeg", null, null, "https://example.com", null));
    AnalysisReport r = plain.withComparison(comparison).withPackagers(packagers).withFixes(fixes, "a note");
    assertEquals(plain.findings(), r.findings());
    assertEquals(plain.status(), r.status(), "differences are no mistakes");
    List<AnalysisReport> copies = List.of(r, plain.withPackagers(packagers).withFixes(fixes, "a note").withComparison(comparison), r.withExtra(List.of(
        f(Severity.WARNING, "c", 3)), List.of("n"), null), r.limitedTo(1), r.without(IgnoreRules.parse(List.of("EXTINF_INVALID"))),
        r.without(baseline(dir, error)), r.withAi(Reports.ai("s"), List.of("n")), r.redacted(), r.withAccessibility(null),
        r.withQuality(null), r.withLoudness(null), r.withSubtitles(null), r.withPlayers(null), r.withSimulation(null),
        plain.withFixes(fixes, "a note").withComparison(comparison).withPackagers(packagers));
    for (AnalysisReport copy : copies) {
      assertEquals(comparison, copy.comparison());
      assertEquals(fixes, copy.fixes());
      assertEquals(packagers, copy.packagers());
    }
  }

  @Test
  void withoutIsTheSameReportWhenNothingMatches() {
    AnalysisReport base = Reports.report(new Finding(Severity.INFO, "UNKNOWN_TAG", "m", "a", 3, null));
    assertSame(base, base.without(IgnoreRules.parse(List.of())));
    assertSame(base, base.without(IgnoreRules.parse(List.of("SEC_*"))), "no note about checks that found nothing");
  }
}
