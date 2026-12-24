package ai.hlsanalyzer.ai;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.config.AiProvider;
import ai.hlsanalyzer.config.Settings;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Calls the Anthropic Messages API (Claude) with structured outputs. */
public final class AnthropicExplainer implements AiExplainer {

  static final String API_VERSION = "2026-10-21";
  static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";
  /** Room for adaptive thinking plus a review of up to 80 findings. */
  private static final int MAX_TOKENS = 16_000;
  /**
   * Models whose safety classifiers can decline a request, and for which the API can re-run a
   * declined request on another Claude model. Stream security findings can trip such a classifier.
   */
  private static final Pattern FALLBACK_MODELS = Pattern.compile("claude-(opus-5|opus-5-[56]|sonnet-5-[56]|fable-5.*)");

  private final JsonHttp http;
  private final Settings settings;

  public AnthropicExplainer(Settings settings, Duration timeout) {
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
    body.put("max_tokens", MAX_TOKENS);
    body.put("system", ReviewPrompt.SYSTEM);
    body.putArray("messages").addObject().put("role", "user").put("content", ReviewPrompt.userContent(report));
    ObjectNode format = body.putObject("output_config").putObject("format");
    format.put("type", "json_schema");
    format.set("schema", ReviewPrompt.schema());

    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("x-api-key", settings.apiKey());
    headers.put("anthropic-version", API_VERSION);
    if (usesFallback()) {
      headers.put("anthropic-beta", FALLBACK_BETA);
      body.put("fallbacks", "default");
    }

    JsonHttp.Reply reply = http.post(endpoint(settings.baseUrl()), headers, body);
    http.requireOk(reply);
    JsonNode json = reply.body();
    // A declined or truncated answer is still HTTP 200, so look at stop_reason before the content.
    switch (json.path("stop_reason").asText("")) {
      case "refusal" -> {
        String category = json.path("stop_details").path("category").asText("");
        throw new AiException("the model refused" + (category.isEmpty() ? "" : " (" + category + ")"), null);
      }
      case "max_tokens", "model_context_window_exceeded" -> throw http.cutOff();
      case "schema_enforcement_failed" -> throw new AiException("the model's answer didn't have the form it was asked for", null);
      default -> { }
    }
    StringBuilder text = new StringBuilder();
    for (JsonNode block : json.path("content")) {
      if (block.path("type").asText().equals("text")) {
        text.append(block.path("text").asText());
      }
    }
    if (text.toString().isBlank()) {
      throw http.noContent();
    }
    JsonNode usage = json.path("usage");
    Integer tokens = usage.has("input_tokens") && usage.has("output_tokens")
        ? usage.get("input_tokens").asInt() + usage.get("output_tokens").asInt() : null;
    // After a fallback this is the model that really answered.
    return ReviewPrompt.parse(text.toString(), json.path("model").asText(settings.model()), tokens);
  }

  /** Only on Anthropic's own endpoint: gateways may not know the beta. */
  private boolean usesFallback() {
    return settings.baseUrl().toString().equals(AiProvider.ANTHROPIC.defaultBaseUrl())
        && supportsFallback(settings.model());
  }

  static boolean supportsFallback(String model) {
    return FALLBACK_MODELS.matcher(model).matches();
  }

  static URI endpoint(URI base) {
    return JsonHttp.endpoint(base, "v1", "messages");
  }
}
