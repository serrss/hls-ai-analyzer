package ai.hlsanalyzer.config;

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
 * OpenAI settings. Each value is resolved in this order:
 * command-line option, environment variable, config file, built-in default.
 *
 * <p>Config file: {@code --config <file>} if given, else {@code config.properties} on the
 * classpath (for jars built with the old instructions). A {@code config.properties} in the
 * current directory is deliberately <em>not</em> loaded: running the tool inside an untrusted
 * checkout must not let that checkout redirect your API key to another server.
 *
 * <table>
 *   <tr><th>Setting</th><th>Environment</th><th>Property</th><th>Default</th></tr>
 *   <tr><td>API key</td><td>OPENAI_API_KEY</td><td>openai.api.key</td><td>none</td></tr>
 *   <tr><td>Project</td><td>OPENAI_PROJECT_ID</td><td>openai.project.id</td><td>none</td></tr>
 *   <tr><td>Model</td><td>OPENAI_MODEL</td><td>openai.model</td><td>gpt-4.1-nano</td></tr>
 *   <tr><td>Base URL</td><td>OPENAI_BASE_URL</td><td>openai.base.url</td><td>https://api.openai.com</td></tr>
 * </table>
 *
 * @param keySource where the API key came from (for messages; never the key itself)
 */
public record Settings(String apiKey, String projectId, String model, URI baseUrl, String keySource) {

  public static final String DEFAULT_MODEL = "gpt-4.1-nano";
  public static final String DEFAULT_BASE_URL = "https://api.openai.com";

  /** The configuration is unusable (e.g. a base URL that would send the key in clear text). */
  public static final class InvalidSettingsException extends Exception {
    public InvalidSettingsException(String message) {
      super(message);
    }
  }

  public boolean hasApiKey() {
    return apiKey != null && !apiKey.isBlank();
  }

  /**
   * @param env           environment variables (System.getenv() in production)
   * @param configFile    explicit --config file, or null
   * @param modelOverride --model value, or null
   * @throws IOException              when an explicit config file can't be read
   * @throws InvalidSettingsException when the base URL is not https (or http to a loopback host)
   */
  public static Settings resolve(Map<String, String> env, Path configFile, String modelOverride)
      throws IOException, InvalidSettingsException {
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

    String key = nonBlank(env.get("OPENAI_API_KEY"));
    String keySource = key != null ? "OPENAI_API_KEY" : null;
    if (key == null) {
      key = nonBlank(props.getProperty("openai.api.key"));
      keySource = key != null ? fileSource : null;
    }
    String project = first(env.get("OPENAI_PROJECT_ID"), props.getProperty("openai.project.id"));
    String model = first(modelOverride, env.get("OPENAI_MODEL"), props.getProperty("openai.model"), DEFAULT_MODEL);
    String base = first(env.get("OPENAI_BASE_URL"), props.getProperty("openai.base.url"), DEFAULT_BASE_URL);
    return new Settings(key, project, model, checkBaseUrl(base), keySource);
  }

  /** Accepts https URLs, and http only for loopback hosts (local proxies and tests). */
  static URI checkBaseUrl(String base) throws InvalidSettingsException {
    URI uri;
    try {
      uri = URI.create(base);
    } catch (IllegalArgumentException e) {
      throw new InvalidSettingsException("OpenAI base URL is not a valid URL: " + base);
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
    if (uri.getHost() == null || !(scheme.equals("https") || scheme.equals("http"))) {
      throw new InvalidSettingsException("OpenAI base URL must be an http(s) URL with a host: " + base);
    }
    if (scheme.equals("http") && !isLoopback(uri.getHost())) {
      throw new InvalidSettingsException("OpenAI base URL must use https (http is only allowed for localhost): "
          + base);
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
    // Never print the key.
    return "Settings[model=" + model + ", baseUrl=" + baseUrl + ", project=" + (projectId == null ? "-" : "set")
        + ", key=" + (hasApiKey() ? "from " + keySource : "missing") + "]";
  }
}
