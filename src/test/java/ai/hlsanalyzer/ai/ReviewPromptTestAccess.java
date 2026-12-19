package ai.hlsanalyzer.ai;

import ai.hlsanalyzer.analysis.AnalysisReport;

/** Exposes package-private {@link ReviewPrompt} helpers to tests in other packages. */
public final class ReviewPromptTestAccess {

  private ReviewPromptTestAccess() {}

  /** The exact user message that would be sent to the model for {@code report}. */
  public static String userContent(AnalysisReport report) {
    return ReviewPrompt.userContent(report);
  }
}
