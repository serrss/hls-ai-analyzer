package ai.hlsanalyzer.ai;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** The model's plain-language review of an analysis. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AiSummary(String model, String status, String summary, List<Issue> issues, Integer totalTokens) {

  public record Issue(String severity, String title, String explanation, String recommendation) {}
}
