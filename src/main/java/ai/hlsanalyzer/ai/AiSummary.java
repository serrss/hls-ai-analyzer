package ai.hlsanalyzer.ai;

import com.fasterxml.jackson.annotation.JsonInclude;
import ai.hlsanalyzer.security.Secrets;
import java.util.List;

/** The model's plain-language review of an analysis. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AiSummary(String model, String status, String summary, List<Issue> issues, Integer totalTokens) {

  /** The same review with the credentials in its text hidden. */
  public AiSummary redacted() {
    return new AiSummary(model, status, Secrets.redact(summary), issues.stream().map(i -> new Issue(i.severity(),
        Secrets.redact(i.title()), Secrets.redact(i.explanation()), Secrets.redact(i.recommendation()))).toList(),
        totalTokens);
  }

  public record Issue(String severity, String title, String explanation, String recommendation) {}
}
