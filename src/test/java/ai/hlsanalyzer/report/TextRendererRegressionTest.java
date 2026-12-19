package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.testutil.Reports;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Bugs that were fixed in the text report. */
class TextRendererRegressionTest {

  /** Only terminals get wrapped lines, so that other programs can search the text. The review of a model is always wrapped. */
  @ParameterizedTest
  @ValueSource(strings = {"summary", "explanation", "recommendation"})
  void aReviewWithoutColorStaysWhole(String part) {
    String words = (part + " ").repeat(30).strip();
    AiSummary ai = new AiSummary("m", "WARN", words, List.of(new AiSummary.Issue("warning", "Title", words, words)), 1);
    String text = new TextRenderer(false).render(Reports.report(List.of(), List.of(Reports.master()), ai, List.of()));
    assertTrue(text.lines().anyMatch(l -> l.contains(words)), text);
  }
}
