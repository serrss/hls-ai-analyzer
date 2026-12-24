package ai.hlsanalyzer.ai;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.config.Settings;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Calls the OpenAI Chat Completions API (or any server that speaks it) with a strict JSON schema so
 * the review always parses. Falls back to plain JSON mode for models without structured outputs.
 */
public final class OpenAiExplainer implements AiExplainer {

  private final JsonHttp http;
  private final Settings settings;

  public OpenAiExplainer(Settings settings, Duration timeout) {
    this.settings = settings;
    this.http = new JsonHttp(settings.provider().label(), timeout);
  }

  @Override
  public String model() {
    return settings.model();
  }

  @Override
  public AiSummary explain(AnalysisReport report) throws AiException {
    String userContent = ReviewPrompt.userContent(report);
    JsonHttp.Reply reply = send(userContent, true);
    if (reply.status() == 400 && schemaRejected(reply.errorMessage())) {
      reply = send(userContent, false);
    }
    http.requireOk(reply);

    JsonNode json = reply.body();
    JsonNode message = json.path("choices").path(0).path("message");
    if (message.hasNonNull("refusal")) {
      throw new AiException("the model refused: " + message.get("refusal").asText(), null);
    }
    if ("length".equals(json.path("choices").path(0).path("finish_reason").asText())) {
      throw http.cutOff();
    }
    String content = message.path("content").asText(null);
    if (content == null || content.isBlank()) {
      throw http.noContent();
    }
    Integer tokens = json.path("usage").has("total_tokens") ? json.path("usage").get("total_tokens").asInt() : null;
    // The name of a model can stand for its latest version, so report the one that answered.
    String answered = json.path("model").asText("");
    return ReviewPrompt.parse(content, answered.isBlank() ? settings.model() : answered, tokens);
  }

  private static boolean schemaRejected(String error) {
    return error.contains("response_format") || error.contains("json_schema");
  }

  private JsonHttp.Reply send(String userContent, boolean strictSchema) throws AiException {
    ObjectNode body = JsonHttp.JSON.createObjectNode();
    body.put("model", settings.model());
    ArrayNode messages = body.putArray("messages");
    messages.addObject().put("role", "system")
        .put("content", strictSchema ? ReviewPrompt.SYSTEM : ReviewPrompt.SYSTEM_WITHOUT_SCHEMA);
    messages.addObject().put("role", "user").put("content", userContent);
    ObjectNode format = body.putObject("response_format");
    if (strictSchema) {
      format.put("type", "json_schema");
      ObjectNode js = format.putObject("json_schema");
      js.put("name", "hls_stream_review");
      js.put("strict", true);
      js.set("schema", ReviewPrompt.schema());
    } else {
      format.put("type", "json_object");
    }

    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Authorization", "Bearer " + settings.apiKey());
    if (settings.projectId() != null && !settings.projectId().isBlank()) {
      headers.put("OpenAI-Project", settings.projectId());
    }
    return http.post(endpoint(settings.baseUrl()), headers, body);
  }

  static URI endpoint(URI base) {
    return JsonHttp.endpoint(base, "v1", "chat/completions");
  }
}
