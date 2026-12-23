package ai.hlsanalyzer.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ReviewGuardTest {

  private static final AnalysisReport REPORT = Reports.report(finding(Severity.ERROR, "E1"), finding(Severity.ERROR, "E2"),
      finding(Severity.WARNING, "W1"), finding(Severity.INFO, "I1"), finding(Severity.INFO, "MIXED"), finding(Severity.WARNING, "MIXED"));

  private static Finding finding(Severity s, String code) {
    return Reports.finding(s, code, "m", Reports.URL, 1);
  }

  private static AiSummary.Issue issue(String severity, String title, String... codes) {
    return new AiSummary.Issue(severity, title, "e", "r", List.of(codes));
  }

  private static ReviewGuard.Held hold(AnalysisReport report, AiSummary.Issue... issues) {
    return ReviewGuard.hold(new AiSummary("m", "OK", "s", List.of(issues), 7), report);
  }

  private static List<String> shown(ReviewGuard.Held held) {
    return held.review().issues().stream().map(i -> i.severity() + " " + i.title() + " " + i.codes()).toList();
  }

  /** What a model wrote, as the clients read it. */
  private static ReviewGuard.Held answer(String issues) throws Exception {
    return ReviewGuard.hold(ReviewPrompt.parse(new ObjectMapper().readTree("{\"status\":\"OK\",\"summary\":\"s\",\"issues\":" + issues
        + "}").toString(), "m", 7), REPORT);
  }

  @Test
  void theSeverityIsThatOfTheFindings() {
    assertEquals(List.of("error a [E1]", "warning b [W1]", "info c [I1]"),
        shown(hold(REPORT, issue("info", "a", "E1"), issue("error", "b", "W1"), issue("error", "c", "I1"))));
  }

  @Test
  void theWorstFindingCounts() {
    assertEquals(List.of("error a [I1, W1, E1]", "warning b [MIXED]"),
        shown(hold(REPORT, issue("info", "b", "MIXED"), issue("info", "a", "I1", "W1", "E1"))));
  }

  @Test
  void withoutAKnownCodeItIsAnObservation() {
    assertEquals(List.of("info a []", "info b []"), shown(hold(REPORT, issue("error", "a"), issue("error", "b", "MADE_UP"))));
  }

  @Test
  void onlyTheUnknownCodesAreDropped() {
    assertEquals(List.of("warning a [W1]"), shown(hold(REPORT, issue("error", "a", "MADE_UP", "W1"))));
  }

  @Test
  void worstFirstAndOtherwiseInTheOrderOfTheModel() {
    assertEquals(List.of("error 3 [E2]", "error 5 [E1]", "warning 2 [W1]", "info 1 []", "info 4 [I1]"), shown(hold(REPORT,
        issue("x", "1"), issue("x", "2", "W1"), issue("x", "3", "E2"), issue("x", "4", "I1"), issue("x", "5", "E1"))));
  }

  @Test
  void theStatusIsThatOfTheReportAndTheWordsAreTheModels() {
    AiSummary r = hold(REPORT, issue("info", "a", "E1")).review();
    assertEquals(new AiSummary("m", "FAIL", "s", List.of(issue("error", "a", "E1")), 7), r);
    assertEquals("OK", hold(Reports.report(finding(Severity.INFO, "I1"))).review().status());
    assertEquals("WARN", hold(Reports.report(finding(Severity.WARNING, "W1"))).review().status());
  }

  @Test
  void onlyErrorsThatNobodyMentionsAreSilent() {
    assertEquals(List.of("E1", "E2"), hold(REPORT).silent());
    assertEquals(List.of("E2"), hold(REPORT, issue("info", "a", "E1")).silent());
    assertEquals(List.of(), hold(REPORT, issue("info", "a", "E2"), issue("info", "b", "E1")).silent());
    assertEquals(List.of(), hold(Reports.report()).silent());
  }

  @Test
  void oddCodesInTheAnswer() throws Exception {
    assertEquals(List.of("error a [E1]"), shown(answer("[{\"title\":\"a\",\"codes\":[null,5,true,\" e1 \",\"E1\",\"\",\"E1,E2\",{\"x\":1},[\"E2\"]]}]")));
    assertEquals(List.of("E2"), answer("[{\"title\":\"a\",\"codes\":[\"e1\"]}]").silent());
  }

  @Test
  void codesThatAreNoList() throws Exception {
    for (String codes : List.of("null", "\"E1\"", "7", "{}", "[]")) {
      assertEquals(List.of("info a []"), shown(answer("[{\"severity\":\"error\",\"title\":\"a\",\"codes\":" + codes + "}]")), codes);
    }
    assertEquals(List.of("info a []"), shown(answer("[{\"severity\":\"error\",\"title\":\"a\"}]")), "none at all");
  }

  @Test
  void hostileCodesNeverGetThrough() throws Exception {
    String text = answer("[{\"title\":\"a\",\"codes\":[\"<script>\",\"E1\\u001b[2J\",\"](http://evil)\"]}]").review().issues().toString();
    assertTrue(Stream.of("script", "\u001b", "evil", "E1").noneMatch(text::contains), text);
  }

  @Test
  void theLanguageOfTheComputerDoesNotMatter() {
    Locale before = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr"));
      assertEquals(List.of("info a [I1]"), shown(hold(REPORT, issue("x", "a", "i1"))));
    } finally {
      Locale.setDefault(before);
    }
  }

  @Test
  void hidingCredentialsKeepsTheCodes() {
    AiSummary r = hold(REPORT, issue("x", "a", "E1")).review();
    assertEquals(List.of("E1"), r.redacted().issues().get(0).codes());
    assertSame(r.issues().get(0).codes(), r.redacted().issues().get(0).codes());
  }
}
