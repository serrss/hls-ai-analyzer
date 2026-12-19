package ai.hlsanalyzer.config;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/** An AI service that can review the findings, with the names of its settings and its defaults. */
public enum AiProvider {
  /** OpenAI, or any server that speaks its Chat Completions API (set the base URL). */
  OPENAI("OpenAI", "OPENAI", "gpt-4.1-nano", "https://api.openai.com"),
  /** Claude. */
  ANTHROPIC("Anthropic", "ANTHROPIC", "claude-opus-5-5", "https://api.anthropic.com"),
  /** Google Gemini. The default is Google's alias for its current Flash model. */
  GEMINI("Gemini", "GEMINI", "gemini-flash-latest", "https://generativelanguage.googleapis.com"),
  /** Models on this machine. There is no default model: only pulled models can be used. */
  OLLAMA("Ollama", "OLLAMA", null, "http://localhost:11434");

  private final String label;
  private final String envPrefix;
  private final String defaultModel;
  private final String defaultBaseUrl;

  AiProvider(String label, String envPrefix, String defaultModel, String defaultBaseUrl) {
    this.label = label;
    this.envPrefix = envPrefix;
    this.defaultModel = defaultModel;
    this.defaultBaseUrl = defaultBaseUrl;
  }

  /** Name for messages. */
  public String label() {
    return label;
  }

  /** The name used on the command line and as the property prefix, e.g. {@code anthropic}. */
  public String id() {
    return name().toLowerCase(Locale.ROOT);
  }

  /** The model used when none is configured, or null when one must be. */
  public String defaultModel() {
    return defaultModel;
  }

  public String defaultBaseUrl() {
    return defaultBaseUrl;
  }

  /** False for local servers, which run without an API key. */
  public boolean needsApiKey() {
    return this != OLLAMA;
  }

  /** Environment variable for a setting, e.g. {@code ANTHROPIC_API_KEY} for {@code API_KEY}. */
  public String env(String setting) {
    return envPrefix + "_" + setting;
  }

  /** Config file property for a setting, e.g. {@code anthropic.api.key} for {@code api.key}. */
  public String property(String setting) {
    return id() + "." + setting;
  }

  /** Accepts a provider id in any case, and the product names {@code claude} and {@code google}. */
  static AiProvider parse(String text) throws Settings.InvalidSettingsException {
    String t = text.strip().toLowerCase(Locale.ROOT);
    return switch (t) {
      case "claude" -> ANTHROPIC;
      case "google" -> GEMINI;
      default -> Arrays.stream(values()).filter(p -> p.id().equals(t)).findFirst()
          .orElseThrow(() -> new Settings.InvalidSettingsException("unknown AI provider '" + text + "' (use "
              + Arrays.stream(values()).map(AiProvider::id).collect(Collectors.joining(", ")) + ")"));
    };
  }
}
