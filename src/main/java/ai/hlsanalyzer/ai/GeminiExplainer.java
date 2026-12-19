package ai.hlsanalyzer.ai;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.config.Settings;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/** Calls the Gemini API ({@code generateContent}) with a JSON schema. */
public final class GeminiExplainer implements AiExplainer {

  private final JsonHttp http;
  private final Settings settings;

  public GeminiExplainer(Settings settings, Duration timeout) {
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
    body.putObject("systemInstruction").putArray("parts").addObject().put("text", ReviewPrompt.SYSTEM);
    ObjectNode user = body.putArray("contents").addObject();
    user.put("role", "user");
    user.putArray("parts").addObject().put("text", ReviewPrompt.userContent(report));
    ObjectNode format = body.putObject("generationConfig").putObject("responseFormat").putObject("text");
    format.put("mimeType", "APPLICATION_JSON");
    format.set("schema", ReviewPrompt.schema());

    // The key goes in a header, never in the URL, so it can't end up in a proxy or access log.
    JsonHttp.Reply reply = http.post(endpoint(settings.baseUrl(), settings.model()),
        Map.of("x-goog-api-key", settings.apiKey()), body);
    http.requireOk(reply);
    JsonNode json = reply.body();
    String blocked = json.path("promptFeedback").path("blockReason").asText("");
    if (!blocked.isEmpty()) {
      throw new AiException("the model refused (" + blocked + ")", null);
    }
    JsonNode candidate = json.path("candidates").path(0);
    StringBuilder text = new StringBuilder();
    for (JsonNode part : candidate.path("content").path("parts")) {
      if (!part.path("thought").asBoolean(false)) {
        text.append(part.path("text").asText(""));
      }
    }
    String finish = candidate.path("finishReason").asText("STOP");
    if (finish.equals("MAX_TOKENS")) {
      throw http.cutOff();
    }
    if (!finish.equals("STOP")) {
      throw new AiException("the model refused (" + finish + ")", null); // any text it did send is incomplete
    }
    if (text.toString().isBlank()) {
      throw http.noContent();
    }
    JsonNode usage = json.path("usageMetadata");
    Integer tokens = usage.has("totalTokenCount") ? usage.get("totalTokenCount").asInt() : null;
    // The default model is a moving alias, so report the version that answered.
    return ReviewPrompt.parse(text.toString(), json.path("modelVersion").asText(settings.model()), tokens);
  }

  static URI endpoint(URI base, String model) {
    String name = model.startsWith("models/") ? model.substring("models/".length()) : model;
    return JsonHttp.endpoint(base, "v1beta",
        "models/" + URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20") + ":generateContent");
  }
}
