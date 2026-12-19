package ai.hlsanalyzer.config;

import ai.hlsanalyzer.security.Secrets;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

/**
 * Settings of the AI review. Each value is resolved in this order:
 * command-line option, environment variable, config file, built-in default.
 *
 * <p>The provider is {@code --ai-provider}, else {@code HLS_AI_PROVIDER}, else {@code ai.provider}
 * in the config file, else the first of OpenAI, Anthropic and Gemini that has an API key. The other
 * settings belong to that provider; {@code <P>} is {@code OPENAI}, {@code ANTHROPIC}, {@code GEMINI}
 * or {@code OLLAMA}, and properties use the same names in lower case:
 *
 * <table>
 *   <tr><th>Setting</th><th>Environment</th><th>Property</th></tr>
 *   <tr><td>API key</td><td>{@code <P>_API_KEY}</td><td>{@code <p>.api.key}</td></tr>
 *   <tr><td>Model</td><td>{@code <P>_MODEL}</td><td>{@code <p>.model}</td></tr>
 *   <tr><td>Base URL</td><td>{@code <P>_BASE_URL}</td><td>{@code <p>.base.url}</td></tr>
 *   <tr><td>Project (OpenAI only)</td><td>OPENAI_PROJECT_ID</td><td>openai.project.id</td></tr>
 * </table>
 *
 * <p>Config file: {@code --config <file>} if given, else {@code config.properties} on the
 * classpath (for jars built with the old instructions). A {@code config.properties} in the
 * current directory is deliberately <em>not</em> loaded: running the tool inside an untrusted
 * checkout must not let that checkout redirect your API key to another server.
 *
 * @param keySource where the API key came from (for messages; never the key itself)
 */
public record Settings(AiProvider provider, String apiKey, String projectId, String model, URI baseUrl,
                       String keySource) {

  /** The configuration is unusable (e.g. a base URL that would send the key in clear text). */
  public static final class InvalidSettingsException extends Exception {
    public InvalidSettingsException(String message) {
      super(message);
    }
  }

  public boolean hasApiKey() {
    return apiKey != null && !apiKey.isBlank();
  }

  /** True when the provider can be called: it has a key, or doesn't need one. */
  public boolean ready() {
    return hasApiKey() || !provider.needsApiKey();
  }

  /**
   * @param env              environment variables (System.getenv() in production)
   * @param configFile       explicit --config file, or null
   * @param providerOverride --ai-provider value, or null
   * @param modelOverride    --model value, or null
   * @throws IOException              when an explicit config file can't be read
   * @throws InvalidSettingsException when the provider is unknown, a model is missing, or the base
   *                                  URL is not https (or http to a loopback host)
   */
  public static Settings resolve(Map<String, String> env, Path configFile, String providerOverride,
                                 String modelOverride) throws IOException, InvalidSettingsException {
    Properties props = new Properties();
    String fileSource = null;
    if (configFile != null) {
      try (Reader r = Files.newBufferedReader(configFile, StandardCharsets.UTF_8)) {
        props.load(r);
      }
      fileSource = configFile.toString();
    } else {
      try (InputStream in = Settings.class.getClassLoader().getResourceAsStream("config.properties")) {
        if (in != null) {
          props.load(in);
          fileSource = "classpath:config.properties";
        }
      }
    }

    AiProvider p = provider(env, props, providerOverride);
    String key = nonBlank(env.get(p.env("API_KEY")));
    String keySource = key != null ? p.env("API_KEY") : null;
    if (key == null) {
      key = nonBlank(props.getProperty(p.property("api.key")));
      keySource = key != null ? fileSource : null;
    }
    String project = p == AiProvider.OPENAI
        ? first(env.get("OPENAI_PROJECT_ID"), props.getProperty("openai.project.id")) : null;
    String model = first(modelOverride, env.get(p.env("MODEL")), props.getProperty(p.property("model")),
        p.defaultModel());
    if (model == null) {
      throw new InvalidSettingsException(p.label() + " needs a model: pass --model or set " + p.env("MODEL")
          + " to one you have pulled");
    }
    String base = first(env.get(p.env("BASE_URL")), props.getProperty(p.property("base.url")), p.defaultBaseUrl());
    return new Settings(p, key, project, model, checkBaseUrl(p.label(), base), keySource);
  }

  private static AiProvider provider(Map<String, String> env, Properties props, String override)
      throws InvalidSettingsException {
    String named = first(override, env.get("HLS_AI_PROVIDER"), props.getProperty("ai.provider"));
    if (named != null) {
      return AiProvider.parse(named);
    }
    for (AiProvider p : AiProvider.values()) {
      if (p.needsApiKey() && first(env.get(p.env("API_KEY")), props.getProperty(p.property("api.key"))) != null) {
        return p;
      }
    }
    return AiProvider.OPENAI;
  }

  /** Accepts https URLs, and http only for loopback hosts (local proxies and tests). */
  static URI checkBaseUrl(String provider, String base) throws InvalidSettingsException {
    URI uri;
    try {
      uri = URI.create(base);
    } catch (IllegalArgumentException e) {
      throw new InvalidSettingsException(provider + " base URL is not a valid URL: " + Secrets.redact(base));
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
    if (uri.getHost() == null || !(scheme.equals("https") || scheme.equals("http"))) {
      throw new InvalidSettingsException(provider + " base URL must be an http(s) URL with a host: "
          + Secrets.redact(base));
    }
    if (scheme.equals("http") && !isLoopback(uri.getHost())) {
      throw new InvalidSettingsException(provider + " base URL must use https (http is only allowed for localhost): "
          + Secrets.redact(base));
    }
    return uri;
  }

  private static boolean isLoopback(String host) {
    if (host.equalsIgnoreCase("localhost")) {
      return true;
    }
    try {
      // Only literal addresses; never resolve names here.
      if (host.matches("[0-9.]+") || host.contains(":")) {
        return InetAddress.getByName(host.replace("[", "").replace("]", "")).isLoopbackAddress();
      }
    } catch (UnknownHostException e) {
      return false;
    }
    return false;
  }

  private static String first(String... values) {
    for (String v : values) {
      String nb = nonBlank(v);
      if (nb != null) {
        return nb;
      }
    }
    return null;
  }

  private static String nonBlank(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }

  @Override
  public String toString() {
    // Never print the key, nor a password in the base URL.
    return "Settings[provider=" + provider.id() + ", model=" + model + ", baseUrl="
        + Secrets.redact(String.valueOf(baseUrl)) + ", project=" + (projectId == null ? "-" : "set") + ", key=" + (hasApiKey() ? "from " + keySource : "missing") + "]";
  }
}
