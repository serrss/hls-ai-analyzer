package ai.hlsanalyzer.report;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * SARIF 2.1.0, the format GitHub code scanning and other security dashboards read. Files under the
 * working directory get relative paths, so findings show up on the lines of a pull request.
 */
public final class SarifRenderer implements ReportRenderer {

  private static final String INFORMATION_URI = "https://hls-ai-analyzer.com";
  private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

  private final String workingDir;

  public SarifRenderer(Path workingDir) {
    this.workingDir = workingDir.toAbsolutePath().normalize().toUri().toASCIIString();
  }

  @Override
  public String render(AnalysisReport r) {
    return render(r.version(), List.of(r));
  }

  @Override
  public String render(Overview overview) {
    return render(overview.version(), overview.streams().stream().map(Overview.Stream::report).filter(Objects::nonNull).toList());
  }

  private String render(String version, List<AnalysisReport> reports) {
    ObjectNode root = JSON.createObjectNode();
    root.put("$schema", "https://json.schemastore.org/sarif-2.1.0.json");
    root.put("version", "2.1.0");
    ObjectNode run = root.putArray("runs").addObject();
    ObjectNode driver = run.putObject("tool").putObject("driver");
    driver.put("name", "HLS AI Analyzer");
    driver.put("version", version);
    driver.put("informationUri", INFORMATION_URI);

    ArrayNode rules = driver.putArray("rules");
    List<String> codes = new ArrayList<>();
    ArrayNode results = run.putArray("results");
    for (AnalysisReport r : reports) {
      for (Finding f : r.findings()) {
        if (!codes.contains(f.code())) {
          codes.add(f.code());
          rules.add(rule(f));
        }
        result(results.addObject(), f, codes.indexOf(f.code()), r.url());
      }
    }
    try {
      return JSON.writeValueAsString(root) + System.lineSeparator();
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("could not serialize report", e);
    }
  }

  private void result(ObjectNode result, Finding f, int rule, String url) {
    result.put("ruleId", f.code());
    result.put("ruleIndex", rule);
    result.put("level", level(f.severity()));
    result.putObject("message").put("text", Sanitize.text(f.message()).replace("](", "]\\(") // SARIF reads [text](url) as a link
        + (f.reference() == null ? "" : " (" + f.reference() + ")"));
    ObjectNode physical = result.putArray("locations").addObject().putObject("physicalLocation");
    ObjectNode artifact = physical.putObject("artifactLocation");
    locate(f.source() == null ? url : f.source(), artifact);
    physical.putObject("region").put("startLine", f.line() == null ? 1 : Math.max(1, f.line()));
  }

  private static ObjectNode rule(Finding f) {
    ObjectNode rule = JSON.createObjectNode();
    rule.put("id", f.code());
    CheckCatalog.get().find(f.code()).ifPresent(c -> {
      rule.putObject("shortDescription").put("text", c.description());
      rule.put("helpUri", c.url());
    });
    ObjectNode properties = rule.putObject("properties");
    ArrayNode tags = properties.putArray("tags").add("hls");
    if (f.code().startsWith("SEC_")) {
      // GitHub shows rules with this tag and score as security alerts.
      tags.add("security");
      properties.put("security-severity", f.severity() == Severity.INFO ? "2.0" : "5.0");
    }
    return rule;
  }

  private static String level(Severity s) {
    return switch (s) {
      case ERROR -> "error";
      case WARNING -> "warning";
      case INFO -> "note";
    };
  }

  private void locate(String source, ObjectNode artifact) {
    String uri = ascii(source.startsWith("file:") ? source.replaceFirst("^file:/+", "file:///") : source);
    if (uri.startsWith(workingDir)) {
      artifact.put("uri", uri.substring(workingDir.length()));
      artifact.put("uriBaseId", "%SRCROOT%");
    } else {
      artifact.put("uri", uri);
    }
  }

  /** Percent-encodes what RFC 3986 doesn't allow in a URI, as SARIF requires. */
  private static String ascii(String uri) {
    try {
      return new URI(uri).toASCIIString();
    } catch (URISyntaxException e) {
      return uri;
    }
  }
}
