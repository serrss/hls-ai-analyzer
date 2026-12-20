package ai.hlsanalyzer.report;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/** Pretty-printed JSON of the full report, for CI and scripts. */
public final class JsonRenderer implements ReportRenderer {

  private static final ObjectMapper JSON = new ObjectMapper()
      .registerModule(new JavaTimeModule())
      .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
      .enable(SerializationFeature.INDENT_OUTPUT);

  @Override
  public String render(AnalysisReport report) {
    return json(report);
  }

  @Override
  public String render(Overview overview) {
    return json(overview);
  }

  private static String json(Object report) {
    try {
      return JSON.writeValueAsString(report) + System.lineSeparator();
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("could not serialize report", e);
    }
  }
}
