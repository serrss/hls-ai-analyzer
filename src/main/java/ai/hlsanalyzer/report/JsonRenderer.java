package ai.hlsanalyzer.report;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/** Pretty-printed JSON of the full report, for CI and scripts. docs/report.schema.json describes it. */
public final class JsonRenderer implements ReportRenderer {

  /** Goes up only when a field is removed, renamed or gets another meaning, which needs a new major version. */
  public static final int SCHEMA_VERSION = 1;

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

  /** Something that happened while watching, in one line. */
  public static String line(String stream, AnalysisReport.WatchEvent e) {
    ObjectNode out = JSON.createObjectNode();
    if (stream != null) {
      out.put("stream", stream);
    }
    out.setAll((ObjectNode) JSON.valueToTree(e));
    return out.toString();
  }

  private static String json(Object report) {
    try {
      ObjectNode out = JSON.createObjectNode().put("schemaVersion", SCHEMA_VERSION);
      out.setAll((ObjectNode) JSON.valueToTree(report));
      return JSON.writeValueAsString(out) + System.lineSeparator();
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("could not serialize report", e);
    }
  }
}
