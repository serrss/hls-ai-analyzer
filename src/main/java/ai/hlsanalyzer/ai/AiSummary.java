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
        Secrets.redact(i.title()), Secrets.redact(i.explanation()), Secrets.redact(i.recommendation()), i.codes())).toList(),
        totalTokens);
  }

  /** @param codes the checks whose findings it is about, none for an observation of the model */
  public record Issue(String severity, String title, String explanation, String recommendation, List<String> codes) {

    public Issue(String severity, String title, String explanation, String recommendation) {
      this(severity, title, explanation, recommendation, List.of());
    }

    /** What the reports say about where it comes from. */
    public String basis() {
      return codes.isEmpty() ? "An observation of the model that no check confirms." : "Based on " + String.join(", ", codes);
    }
  }
}
