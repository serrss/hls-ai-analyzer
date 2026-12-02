package ai.hlsanalyzer.ai;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.config.Settings;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Calls the OpenAI Chat Completions API with a strict JSON schema so the review always parses.
 * Falls back to plain JSON mode for models that don't support structured outputs.
 */
public final class OpenAiExplainer implements AiExplainer {

  static final String SYSTEM_PROMPT = """
      You are an HLS streaming expert reviewing an automated analysis of an HLS stream against RFC 8216.
      The deterministic findings are authoritative: never contradict them, and never invent problems that the \
      findings, playlist excerpts or ffprobe data don't support.
      Explain what matters in plain language, most serious playback impact first, merging findings that share a \
      root cause. Give one concrete fix per issue. You may add observations that are clearly visible in the \
      excerpts or probe data, marked as severity "info".
      Keep each explanation and recommendation under 300 characters and the summary under 400.
      status: FAIL if an error-level finding can break or degrade playback, WARN if there are only warnings, \
      otherwise OK.""";

  private static final int MAX_FINDINGS = 80;
  private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

  private final HttpClient http;
  private final Settings settings;
  private final Duration timeout;

  public OpenAiExplainer(Settings settings, Duration timeout) {
    this.settings = settings;
    this.timeout = timeout;
    this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
  }

  @Override
  public String model() {
    return settings.model();
  }

  @Override
  public AiSummary explain(AnalysisReport report) throws AiException {
    String userContent = buildUserContent(report);
    try {
      return call(userContent, true);
    } catch (StructuredOutputsUnsupported e) {
      try {
        return call(userContent, false);
      } catch (StructuredOutputsUnsupported e2) {
        throw new AiException(e2.getMessage(), e2);
      }
    }
  }

  private AiSummary call(String userContent, boolean strictSchema) throws AiException, StructuredOutputsUnsupported {
    ObjectNode body = JSON.createObjectNode();
    body.put("model", settings.model());
    ArrayNode messages = body.putArray("messages");
    String system = strictSchema ? SYSTEM_PROMPT : SYSTEM_PROMPT + "\nRespond with a JSON object with keys status "
        + "(OK|WARN|FAIL), summary (string) and issues (array of {severity: error|warning|info, title, explanation, "
        + "recommendation}).";
    messages.addObject().put("role", "system").put("content", system);
    messages.addObject().put("role", "user").put("content", userContent);
    if (strictSchema) {
      ObjectNode format = body.putObject("response_format");
      format.put("type", "json_schema");
      ObjectNode js = format.putObject("json_schema");
      js.put("name", "hls_stream_review");
      js.put("strict", true);
      js.set("schema", schema());
    } else {
      body.putObject("response_format").put("type", "json_object");
    }

    URI endpoint = endpoint(settings.baseUrl());
    HttpRequest.Builder req = HttpRequest.newBuilder(endpoint)
        .timeout(timeout)
        .header("Authorization", "Bearer " + settings.apiKey())
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
    if (settings.projectId() != null && !settings.projectId().isBlank()) {
      req.header("OpenAI-Project", settings.projectId());
    }

    HttpResponse<String> resp;
    try {
      resp = http.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    } catch (HttpTimeoutException e) {
      throw new AiException("OpenAI request timed out after " + timeout.toSeconds() + "s", e);
    } catch (IOException e) {
      throw new AiException("OpenAI request failed: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AiException("interrupted", e);
    }

    JsonNode json;
    try {
      json = JSON.readTree(resp.body());
    } catch (IOException e) {
      throw new AiException("OpenAI returned HTTP " + resp.statusCode() + " with a non-JSON body", e);
    }
    if (resp.statusCode() / 100 != 2) {
      String msg = json.path("error").path("message").asText("");
      if (strictSchema && resp.statusCode() == 400 && (msg.contains("response_format") || msg.contains("json_schema"))) {
        throw new StructuredOutputsUnsupported(msg);
      }
      throw new AiException("OpenAI returned HTTP " + resp.statusCode() + (msg.isEmpty() ? "" : ": " + msg), null);
    }
    JsonNode message = json.path("choices").path(0).path("message");
    if (message.hasNonNull("refusal")) {
      throw new AiException("the model refused: " + message.get("refusal").asText(), null);
    }
    String content = message.path("content").asText(null);
    if (content == null || content.isBlank()) {
      throw new AiException("OpenAI response had no content", null);
    }
    Integer tokens = json.path("usage").has("total_tokens") ? json.path("usage").get("total_tokens").asInt() : null;
    return parseSummary(content, settings.model(), tokens);
  }

  /**
   * The chat completions URL under {@code base}, keeping any path prefix (gateways and proxies are
   * often mounted under one). A base that already ends in /v1, as in the OpenAI SDK convention,
   * doesn't get a second /v1.
   */
  static URI endpoint(URI base) {
    String b = base.toString();
    while (b.endsWith("/")) {
      b = b.substring(0, b.length() - 1);
    }
    return URI.create(b.endsWith("/v1") ? b + "/chat/completions" : b + "/v1/chat/completions");
  }

  static AiSummary parseSummary(String content, String model, Integer tokens) throws AiException {
    try {
      JsonNode r = JSON.readTree(content);
      List<AiSummary.Issue> issues = new ArrayList<>();
      for (JsonNode i : r.path("issues")) {
        issues.add(new AiSummary.Issue(i.path("severity").asText("info"), i.path("title").asText(""),
            i.path("explanation").asText(""), i.path("recommendation").asText("")));
      }
      return new AiSummary(model, r.path("status").asText("WARN"), r.path("summary").asText(""), List.copyOf(issues),
          tokens);
    } catch (IOException e) {
      throw new AiException("could not parse the model's JSON: " + e.getMessage(), e);
    }
  }

  /** Compact JSON with the evidence the model needs. Playlist excerpts are capped to keep the prompt small. */
  static String buildUserContent(AnalysisReport report) {
    ObjectNode root = JSON.createObjectNode();
    root.put("url", report.url());
    root.put("playlistType", report.playlistType());
    root.set("counts", JSON.valueToTree(report.counts()));
    ArrayNode findings = root.putArray("findings");
    for (Finding f : report.findings().stream().limit(MAX_FINDINGS).toList()) {
      ObjectNode n = findings.addObject();
      n.put("severity", f.severity().name());
      n.put("code", f.code());
      n.put("message", f.message());
      if (f.source() != null) {
        n.put("source", f.source());
      }
      if (f.line() != null) {
        n.put("line", f.line());
      }
      if (f.reference() != null) {
        n.put("reference", f.reference());
      }
    }
    if (report.findings().size() > MAX_FINDINGS) {
      root.put("findingsOmitted", report.findings().size() - MAX_FINDINGS);
    }
    ArrayNode playlists = root.putArray("playlists");
    for (PlaylistReport p : report.playlists()) {
      ObjectNode n = JSON.valueToTree(p);
      n.remove("segments");
      if (p.segments() != null) {
        ArrayNode segs = n.putArray("segmentsChecked");
        for (SegmentReport s : p.segments()) {
          segs.add(JSON.valueToTree(s));
        }
      }
      playlists.add(n);
    }
    ObjectNode excerpts = root.putObject("playlistExcerpts");
    for (Map.Entry<String, String> e : report.excerpts().entrySet()) {
      excerpts.put(e.getKey(), e.getValue());
    }
    return root.toString();
  }

  private static ObjectNode schema() {
    ObjectNode issue = JSON.createObjectNode();
    issue.put("type", "object");
    issue.put("additionalProperties", false);
    issue.putArray("required").add("severity").add("title").add("explanation").add("recommendation");
    ObjectNode ip = issue.putObject("properties");
    ip.putObject("severity").put("type", "string").putArray("enum").add("error").add("warning").add("info");
    ip.putObject("title").put("type", "string");
    ip.putObject("explanation").put("type", "string");
    ip.putObject("recommendation").put("type", "string");

    ObjectNode s = JSON.createObjectNode();
    s.put("type", "object");
    s.put("additionalProperties", false);
    s.putArray("required").add("status").add("summary").add("issues");
    ObjectNode props = s.putObject("properties");
    props.putObject("status").put("type", "string").putArray("enum").add("OK").add("WARN").add("FAIL");
    props.putObject("summary").put("type", "string");
    ObjectNode issues = props.putObject("issues");
    issues.put("type", "array");
    issues.set("items", issue);
    return s;
  }

  /** The model rejected response_format=json_schema; retry in JSON mode. */
  private static final class StructuredOutputsUnsupported extends Exception {
    StructuredOutputsUnsupported(String message) {
      super(message);
    }
  }
}
