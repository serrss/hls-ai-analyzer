package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport.Status;
import ai.hlsanalyzer.analysis.Overview.Stream;
import ai.hlsanalyzer.analysis.Overview.Totals;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;

class OverviewTest {

  private static Finding finding(Severity severity, String code, String message) {
    return new Finding(severity, code, message, Reports.URL, 3, null);
  }

  private static final Finding ERROR = finding(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", "Too long.");
  private static final Finding WARNING = finding(Severity.WARNING, "VOD_WITHOUT_ENDLIST", "No end.");
  private static final Finding INFO = finding(Severity.INFO, "UNKNOWN_TAG", "Unknown.");

  private static Stream stream(String name, Finding... findings) {
    return new Stream(name, "https://example.com/" + name, null, Reports.report(findings));
  }

  private static Stream missing(String name) {
    return new Stream(name, "https://example.com/" + name, "HTTP 404", null);
  }

  private static Overview of(Stream... streams) {
    return Overview.of(List.of(streams), Reports.STARTED, 1500, List.of("A note."));
  }

  private static List<String> names(List<Stream> streams) {
    return streams.stream().map(Stream::name).toList();
  }

  @Test
  void everyStreamIsCountedOnce() {
    Overview o = of(stream("fine"), stream("bad", ERROR, ERROR, WARNING), missing("gone"), stream("warned", WARNING, INFO), stream("hint", INFO));
    assertEquals(new Totals(5, 2, 1, 1, 1), o.totals());
    assertEquals(new AnalysisReport.Counts(2, 2, 2), o.counts());
    assertEquals(Status.FAIL, o.status());
    assertEquals(List.of("fine", "bad", "gone", "warned", "hint"), names(o.streams()), "in the order of the list");
    assertEquals("5 streams: 1 could not be loaded, 1 has errors, 1 has warnings, 2 are fine", o.headline());
    assertEquals(List.of("A note."), o.notes());
  }

  @Test
  void theStatusIsThatOfTheWorstStream() {
    assertEquals(Status.OK, of(stream("a"), stream("b", INFO)).status());
    assertEquals(Status.WARN, of(stream("a"), stream("b", WARNING)).status());
    assertEquals(Status.FAIL, of(stream("a", WARNING), stream("b", ERROR)).status());
    assertEquals(Status.FAIL, of(stream("a"), missing("b")).status());
  }

  @Test
  void theHeadlineOfSmallAndLargeNumbers() {
    assertEquals("1 stream: 1 is fine", of(stream("a")).headline());
    assertEquals("2 streams: 2 could not be loaded", of(missing("a"), missing("b")).headline());
    assertEquals("4 streams: 2 have errors, 2 have warnings",
        of(stream("a", ERROR), stream("b", ERROR), stream("c", WARNING), stream("d", WARNING)).headline());
  }

  @Test
  void theMostUrgentStreamsComeFirstAndTheOthersKeepTheirOrder() {
    Overview o = of(stream("ok 1"), stream("warn 1", WARNING), stream("fail 1", ERROR), missing("gone 1"), stream("ok 2", INFO),
        stream("fail 2", WARNING, ERROR), missing("gone 2"), stream("warn 2", WARNING));
    assertEquals(List.of("gone 1", "gone 2", "fail 1", "fail 2", "warn 1", "warn 2", "ok 1", "ok 2"), names(o.byUrgency()));
  }

  @Test
  void aStreamThatWasntLoadedHasNoStatus() {
    assertNull(missing("gone").status());
    assertEquals(Status.FAIL, stream("bad", ERROR).status());
  }

  // ------------------------------------------------------------------ checks over all streams

  @Test
  void aCheckHasTheStreamsItFoundSomethingIn() {
    Finding merged = new Finding(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", "Longer. Also seen in 2 other place(s).", "a", 1, null, List.of("b", "c"));
    Overview o = of(stream("one", ERROR, ERROR), stream("two"), missing("three"), stream("four", merged), stream("five", WARNING));
    assertEquals(List.of(
        new Overview.Check(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", 5, List.of("one", "four"), "Too long."),
        new Overview.Check(Severity.WARNING, "VOD_WITHOUT_ENDLIST", 1, List.of("five"), "No end.")), o.checks());
  }

  @Test
  void theWorstChecksComeFirstThenThoseOfTheMostStreams() {
    Finding b = finding(Severity.WARNING, "B", "b");
    Finding c = finding(Severity.WARNING, "C", "c");
    Finding d = finding(Severity.WARNING, "D", "d");
    Overview o = of(stream("1", INFO, d, b, b, b), stream("2", INFO, c), stream("3", INFO, c, ERROR));
    assertEquals(List.of("EXTINF_EXCEEDS_TARGET", "C", "B", "D", "UNKNOWN_TAG"), o.checks().stream().map(Overview.Check::code).toList());
  }

  @Test
  void oneCodeWithTwoSeveritiesIsTwoChecks() {
    Overview o = of(stream("1", finding(Severity.WARNING, "X", "w")), stream("2", finding(Severity.ERROR, "X", "e")));
    assertEquals(List.of(new Overview.Check(Severity.ERROR, "X", 1, List.of("2"), "e"),
        new Overview.Check(Severity.WARNING, "X", 1, List.of("1"), "w")), o.checks());
  }

  // ------------------------------------------------------------------ exit code and redaction

  @Test
  void hasAtLeastLooksAtEveryStream() {
    Overview o = of(stream("a"), missing("b"), stream("c", INFO), stream("d", WARNING));
    assertTrue(o.hasAtLeast(Severity.INFO));
    assertTrue(o.hasAtLeast(Severity.WARNING));
    assertFalse(o.hasAtLeast(Severity.ERROR), "a stream that wasn't loaded isn't a finding");
    assertFalse(of(missing("b")).hasAtLeast(Severity.INFO));
  }

  @Test
  void redactedHidesCredentialsEverywhere() {
    String url = "https://user:s3cret@example.com/live/master.m3u8?token=s3cret";
    Finding f = new Finding(Severity.ERROR, "X", "See " + url, url, 1, null, List.of(url + "&x=1"));
    Overview o = of(new Stream(url, url, null, Reports.report(f)), new Stream("/token=s3cret/a.m3u8", url, "no answer from " + url, null));
    assertTrue(o.toString().contains("s3cret"));

    Overview clean = o.redacted();
    assertFalse(clean.toString().contains("s3cret"), clean.toString());
    assertEquals(o.totals(), clean.totals());
    assertEquals(o.counts(), clean.counts());
    assertEquals(o.status(), clean.status());
    assertEquals(clean.streams().get(0).name(), clean.checks().get(0).streams().get(0), "a check still leads to its stream");
    assertNull(clean.streams().get(0).error());
    assertNull(clean.streams().get(1).report());
  }
}
