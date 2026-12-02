package ai.hlsanalyzer.ai;

import ai.hlsanalyzer.analysis.AnalysisReport;

/** Turns an analysis into a prioritized, plain-language review. */
public interface AiExplainer {

  AiSummary explain(AnalysisReport report) throws AiException;

  String model();
}
