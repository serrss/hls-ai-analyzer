package ai.hlsanalyzer.ai;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.config.Settings;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.time.Duration;
import java.util.Map;

/**
 * Calls a local Ollama server, so nothing about the stream leaves the machine. Uses Ollama's own API
 * instead of its OpenAI-compatible one because only the former can raise the context window, and the
 * default window silently drops the start of a long prompt.
 */
public final class OllamaExplainer implements AiExplainer {

  private static final int CONTEXT_TOKENS = 16_384;

  private final JsonHttp http;
  private final Settings settings;

  public OllamaExplainer(Settings settings, Duration timeout) {
    this.settings = settings;
    this.http = new JsonHttp(settings.provider().label(), timeout);
  }

  @Override
  public String model() {
    return settings.model();
  }

  @Override
  public AiSummary explain(AnalysisReport report) throws AiException {
    ObjectNode body = JsonHttp.JSON.createObjectNode();
    body.put("model", settings.model());
    body.put("stream", false);
    ArrayNode messages = body.putArray("messages");
    // Small local models follow the schema better when the prompt describes it too.
    messages.addObject().put("role", "system").put("content", ReviewPrompt.SYSTEM_WITHOUT_SCHEMA);
    messages.addObject().put("role", "user").put("content", ReviewPrompt.userContent(report));
    body.set("format", ReviewPrompt.schema());
    body.putObject("options").put("num_ctx", CONTEXT_TOKENS);

    JsonHttp.Reply reply = http.post(endpoint(settings.baseUrl()),
        settings.hasApiKey() ? Map.of("Authorization", "Bearer " + settings.apiKey()) : Map.of(), body);
    http.requireOk(reply);
    JsonNode json = reply.body();
    if (json.path("done_reason").asText("").equals("length")) {
      throw http.cutOff();
    }
    String content = json.path("message").path("content").asText("");
    if (content.isBlank()) {
      throw http.noContent();
    }
    Integer tokens = json.has("prompt_eval_count") && json.has("eval_count")
        ? json.get("prompt_eval_count").asInt() + json.get("eval_count").asInt() : null;
    return ReviewPrompt.parse(content, settings.model(), tokens);
  }

  static URI endpoint(URI base) {
    return JsonHttp.endpoint(base, "api", "chat");
  }
}
