package ai.hlsanalyzer.ai;

import ai.hlsanalyzer.analysis.AnalysisReport;

/** Exposes package-private {@link OpenAiExplainer} helpers to tests in other packages. */
public final class OpenAiExplainerTestAccess {

  private OpenAiExplainerTestAccess() {}

  /** The exact user message that would be sent to the model for {@code report}. */
  public static String buildUserContent(AnalysisReport report) {
    return OpenAiExplainer.buildUserContent(report);
  }
}
