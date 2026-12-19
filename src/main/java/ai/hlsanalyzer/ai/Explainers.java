package ai.hlsanalyzer.ai;

import ai.hlsanalyzer.config.Settings;
import java.time.Duration;

/** Picks the client for the configured provider. */
public final class Explainers {

  private Explainers() {}

  public static AiExplainer create(Settings settings, Duration timeout) {
    return switch (settings.provider()) {
      case OPENAI -> new OpenAiExplainer(settings, timeout);
      case ANTHROPIC -> new AnthropicExplainer(settings, timeout);
      case GEMINI -> new GeminiExplainer(settings, timeout);
      case OLLAMA -> new OllamaExplainer(settings, timeout);
    };
  }
}
