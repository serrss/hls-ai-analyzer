package ai.hlsanalyzer.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** All environments are fake maps; no real environment variable or key is ever read. */
class SettingsTest {

  @TempDir
  Path dir;

  private Path config(String... lines) throws IOException {
    return Files.writeString(dir.resolve("settings-" + System.nanoTime() + ".properties"),
        String.join("\n", lines) + "\n");
  }

  @Nested
  class Precedence {

    @Test
    void defaultsWhenNothingIsSet() throws Exception {
      Settings s = Settings.resolve(Map.of(), config(), null, null);
      assertNull(s.apiKey());
      assertFalse(s.hasApiKey());
      assertNull(s.keySource());
      assertNull(s.projectId());
      assertEquals(AiProvider.OPENAI.defaultModel(), s.model());
      assertEquals(URI.create(AiProvider.OPENAI.defaultBaseUrl()), s.baseUrl());
    }

    @Test
    void configFileBeatsDefaults() throws Exception {
      Path file = config("openai.api.key=file-key", "openai.project.id=proj_file", "openai.model=file-model",
          "openai.base.url=https://llm.example.com");
      Settings s = Settings.resolve(Map.of(), file, null, null);
      assertEquals("file-key", s.apiKey());
      assertEquals(file.toString(), s.keySource());
      assertEquals("proj_file", s.projectId());
      assertEquals("file-model", s.model());
      assertEquals(URI.create("https://llm.example.com"), s.baseUrl());
    }

    @Test
    void environmentBeatsConfigFile() throws Exception {
      Path file = config("openai.api.key=file-key", "openai.project.id=proj_file", "openai.model=file-model",
          "openai.base.url=https://llm.example.com");
      Map<String, String> env = Map.of("OPENAI_API_KEY", "env-key", "OPENAI_PROJECT_ID", "proj_env",
          "OPENAI_MODEL", "env-model", "OPENAI_BASE_URL", "https://env.example.com");
      Settings s = Settings.resolve(env, file, null, null);
      assertEquals("env-key", s.apiKey());
      assertEquals("OPENAI_API_KEY", s.keySource());
      assertEquals("proj_env", s.projectId());
      assertEquals("env-model", s.model());
      assertEquals(URI.create("https://env.example.com"), s.baseUrl());
    }

    @Test
    void commandLineModelBeatsEverything() throws Exception {
      Settings s = Settings.resolve(Map.of("OPENAI_MODEL", "env-model"), config("openai.model=file-model"),
          null, "cli-model");
      assertEquals("cli-model", s.model());
    }

    @Test
    void blankValuesFallThroughAndValuesAreTrimmed() throws Exception {
      Map<String, String> env = new HashMap<>();
      env.put("OPENAI_API_KEY", "   ");
      env.put("OPENAI_MODEL", "");
      Settings s = Settings.resolve(env, config("openai.api.key=  file-key  ", "openai.model=  "), null, "  ");
      assertEquals("file-key", s.apiKey());
      assertEquals(AiProvider.OPENAI.defaultModel(), s.model());
    }

    @Test
    void missingExplicitConfigFileIsAnError() {
      assertThrows(IOException.class, () -> Settings.resolve(Map.of(), dir.resolve("missing.properties"), null, null));
    }
  }

  @Nested
  class Provider {

    private AiProvider choose(Map<String, String> env, Path file, String override) throws Exception {
      return Settings.resolve(env, file, override, "m").provider();
    }

    @Test
    void optionThenEnvironmentThenFileThenKey() throws Exception {
      Path file = config("ai.provider=gemini", "openai.api.key=k");
      Map<String, String> env = Map.of("HLS_AI_PROVIDER", "ollama", "OPENAI_API_KEY", "k");
      assertEquals(AiProvider.ANTHROPIC, choose(env, file, "claude"));
      assertEquals(AiProvider.OLLAMA, choose(env, file, null));
      assertEquals(AiProvider.OLLAMA, choose(env, file, " "), "a blank option is no option");
      assertEquals(AiProvider.GEMINI, choose(Map.of("HLS_AI_PROVIDER", " ", "OPENAI_API_KEY", "k"), file, null));
      assertEquals(AiProvider.OPENAI, choose(Map.of(), config("ai.provider=", "openai.api.key=k"), null));
    }

    @Test
    void firstProviderWithAKey() throws Exception {
      Map<String, String> env = new HashMap<>(Map.of("GEMINI_API_KEY", "g", "OLLAMA_API_KEY", "o"));
      assertEquals(AiProvider.GEMINI, choose(env, config(), null));
      assertEquals(AiProvider.ANTHROPIC, choose(env, config("anthropic.api.key=a"), null), "a key in the file counts");
      env.put("ANTHROPIC_API_KEY", "a");
      env.put("OPENAI_API_KEY", "  ");
      assertEquals(AiProvider.ANTHROPIC, choose(env, config(), null), "a blank key doesn't count");
      env.put("OPENAI_API_KEY", "k");
      assertEquals(AiProvider.OPENAI, choose(env, config(), null));
      assertEquals(AiProvider.OPENAI, choose(Map.of(), config(), null), "no key at all");
      assertEquals(AiProvider.OPENAI, choose(Map.of("OLLAMA_API_KEY", "o", "OLLAMA_MODEL", "m"), config(), null),
          "Ollama is only used when asked for");
    }

    @ParameterizedTest
    @EnumSource(value = AiProvider.class, names = "OLLAMA", mode = EnumSource.Mode.EXCLUDE)
    void defaultsWithOnlyAKey(AiProvider p) throws Exception {
      Settings s = Settings.resolve(Map.of(p.env("API_KEY"), "k"), config(), null, null);
      assertEquals(new Settings(p, "k", null, p.defaultModel(), URI.create(p.defaultBaseUrl()), p.env("API_KEY")), s);
      assertTrue(s.ready());
    }

    @ParameterizedTest
    @EnumSource(AiProvider.class)
    void settingsBelongToTheChosenProvider(AiProvider p) throws Exception {
      Map<String, String> env = new HashMap<>();
      StringBuilder file = new StringBuilder("openai.project.id=proj_file\n");
      for (AiProvider each : AiProvider.values()) {
        env.put(each.env("MODEL"), each.id() + "-env-model");
        file.append(each.property("api.key")).append('=').append(each.id()).append("-file-key\n")
            .append(each.property("model")).append('=').append(each.id()).append("-file-model\n")
            .append(each.property("base.url")).append("=https://").append(each.id()).append(".example.com\n");
      }
      Path path = config(file.toString());
      assertEquals(new Settings(p, p.id() + "-file-key", p == AiProvider.OPENAI ? "proj_file" : null,
          p.id() + "-env-model", URI.create("https://" + p.id() + ".example.com"), path.toString()),
          Settings.resolve(env, path, p.id(), null));
      assertEquals("cli-model", Settings.resolve(env, path, p.id(), "cli-model").model());
    }

    @Test
    void anotherProvidersKeyIsNeverUsed() throws Exception {
      Settings s = Settings.resolve(Map.of("OPENAI_API_KEY", "k"), config("gemini.api.key=g"), "anthropic", null);
      assertNull(s.apiKey());
      assertNull(s.keySource());
      assertFalse(s.ready());
    }

    @Test
    void ollamaNeedsAModelButNoKey() throws Exception {
      Settings.InvalidSettingsException e = assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.resolve(Map.of("OPENAI_MODEL", "other"), config(), "ollama", null));
      assertEquals("Ollama needs a model: pass --model or set OLLAMA_MODEL to one you have pulled", e.getMessage());
      Settings s = Settings.resolve(Map.of(), config("ollama.model=qwen-test"), "ollama", null);
      assertEquals("qwen-test", s.model());
      assertEquals(URI.create("http://localhost:11434"), s.baseUrl());
      assertFalse(s.hasApiKey());
      assertTrue(s.ready());
    }

    @Test
    void unknownProvider() {
      for (Map<String, String> env : List.of(Map.of("HLS_AI_PROVIDER", "gpt"), Map.<String, String>of())) {
        Settings.InvalidSettingsException e = assertThrows(Settings.InvalidSettingsException.class,
            () -> Settings.resolve(env, config("ai.provider=gpt"), null, null));
        assertEquals("unknown AI provider 'gpt' (use openai, anthropic, gemini, ollama)", e.getMessage());
      }
    }

    /** The template must load, choose nothing by itself, and not override a newer built-in default. */
    @Test
    void exampleConfigMatchesTheDefaults() throws Exception {
      Path example = Path.of("config.properties.example");
      assertFalse(Settings.resolve(Map.of(), example, null, null).ready());
      for (AiProvider p : AiProvider.values()) {
        if (p.needsApiKey()) {
          Settings s = Settings.resolve(Map.of(p.env("API_KEY"), "k"), example, null, null);
          assertEquals(p, s.provider());
          assertEquals(p.defaultModel(), s.model());
        }
        assertEquals(URI.create(p.defaultBaseUrl()), Settings.resolve(Map.of(), example, p.id(), "m").baseUrl());
      }
    }
  }

  @Nested
  class BaseUrl {

    @ParameterizedTest
    @EnumSource(AiProvider.class)
    void insecureBaseUrlNamesTheProvider(AiProvider p) throws Exception {
      Settings.InvalidSettingsException e = assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.resolve(Map.of(p.env("BASE_URL"), "http://api.example.com"), config(), p.id(), "m"));
      assertEquals(p.label() + " base URL must use https (http is only allowed for localhost): http://api.example.com",
          e.getMessage());
      assertEquals(p, Settings.resolve(Map.of(p.env("BASE_URL"), "http://localhost:1"), config(), p.id(), "m")
          .provider());
    }

    /** APP BUG: the URL is repeated as is, so a gateway password ends up in the terminal or CI log. */
    @Test
    void passwordInTheBaseUrlIsNotShown() throws Exception {
      Settings.InvalidSettingsException e = assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.checkBaseUrl("OpenAI", "http://user:canary@gw.example.com"));
      assertFalse(e.getMessage().contains("canary"), e.getMessage());
      String text = Settings.resolve(Map.of("OPENAI_BASE_URL", "https://user:canary@gw.example.com"), config(), null,
          null).toString();
      assertFalse(text.contains("canary"), text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://api.example.com", "https://api.example.com/v2/", "HTTPS://api.example.com",
        "http://localhost:8080", "http://LOCALHOST", "http://127.0.0.1:4000", "http://127.1.2.3", "http://[::1]:8080"})
    void accepted(String url) throws Exception {
      assertEquals(URI.create(url), Settings.checkBaseUrl("OpenAI", url));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://api.example.com", "http://10.0.0.5:8080", "http://192.168.1.10",
        "http://[fd00::1]:8080", "http://8.8.8.8"})
    void plainHttpOnlyForLoopback(String url) {
      Settings.InvalidSettingsException e = assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.checkBaseUrl("OpenAI", url));
      assertTrue(e.getMessage().contains("must use https"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftp://api.example.com", "api.example.com", "file:///tmp/x", "https:///nohost"})
    void needsAnHttpSchemeAndHost(String url) {
      Settings.InvalidSettingsException e = assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.checkBaseUrl("OpenAI", url));
      assertTrue(e.getMessage().contains("http(s) URL with a host"), e.getMessage());
    }

    @Test
    void unparseable() {
      Settings.InvalidSettingsException e = assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.checkBaseUrl("OpenAI", "https://exa mple.com"));
      assertTrue(e.getMessage().contains("not a valid URL"), e.getMessage());
    }

    @Test
    void resolveRejectsInsecureBaseFromEnvironmentOrFile() throws Exception {
      assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.resolve(Map.of("OPENAI_BASE_URL", "http://api.example.com"), config(), null, null));
      Path file = config("openai.base.url=http://api.example.com");
      assertThrows(Settings.InvalidSettingsException.class, () -> Settings.resolve(Map.of(), file, null, null));
      assertEquals(URI.create("http://127.0.0.1:9"),
          Settings.resolve(Map.of("OPENAI_BASE_URL", "http://127.0.0.1:9"), config(), null, null).baseUrl());
    }
  }

  @Nested
  class Display {

    @Test
    void toStringNeverContainsTheKey() throws Exception {
      Settings s = Settings.resolve(Map.of("OPENAI_API_KEY", "test-secret-value-123", "OPENAI_PROJECT_ID", "proj_x"),
          config(), null, null);
      String text = s.toString();
      assertFalse(text.contains("test-secret-value-123"), text);
      assertFalse(text.contains("proj_x"), text);
      assertTrue(text.contains("key=from OPENAI_API_KEY"), text);
      assertTrue(text.contains("project=set"), text);
      assertTrue(text.contains("model=" + AiProvider.OPENAI.defaultModel()), text);
    }

    @ParameterizedTest
    @EnumSource(AiProvider.class)
    void toStringNamesTheProviderButNotItsKey(AiProvider p) throws Exception {
      String text = Settings.resolve(Map.of(p.env("API_KEY"), "test-secret-value-123"), config(), p.id(), "m")
          .toString();
      assertFalse(text.contains("test-secret-value-123"), text);
      assertTrue(text.contains("provider=" + p.id()) && text.contains("key=from " + p.env("API_KEY")), text);
    }

    @Test
    void toStringWithoutKey() throws Exception {
      String text = Settings.resolve(Map.of(), config(), null, null).toString();
      assertTrue(text.contains("key=missing"), text);
      assertTrue(text.contains("project=-"), text);
    }

    @Test
    void hasApiKey() {
      assertTrue(new Settings(AiProvider.OPENAI, "k", null, "m", URI.create("https://a.example.com"), "x").hasApiKey());
      assertFalse(new Settings(AiProvider.OPENAI, " ", null, "m", URI.create("https://a.example.com"), "x").hasApiKey());
      assertFalse(new Settings(AiProvider.OPENAI, null, null, "m", URI.create("https://a.example.com"), "x").hasApiKey());
    }
  }

  /**
   * The classpath fallback, tested by loading Settings in an isolated class loader whose first
   * entry is a temp directory holding a fake config.properties.
   */
  @Nested
  class ClasspathConfig {

    private Object resolveIsolated(Path classpathDir, Map<String, String> env, Path configFile) throws Exception {
      URL classes = Settings.class.getProtectionDomain().getCodeSource().getLocation();
      try (URLClassLoader loader = new URLClassLoader(new URL[] {classpathDir.toUri().toURL(), classes},
          ClassLoader.getPlatformClassLoader())) {
        Class<?> isolated = loader.loadClass(Settings.class.getName());
        Method resolve = isolated.getMethod("resolve", Map.class, Path.class, String.class, String.class);
        try {
          return resolve.invoke(null, env, configFile, null, null);
        } catch (InvocationTargetException e) {
          throw (Exception) e.getCause();
        }
      }
    }

    private static Object call(Object target, String accessor) throws Exception {
      return target.getClass().getMethod(accessor).invoke(target);
    }

    @Test
    void classpathConfigIsUsedWithoutConfigFile() throws Exception {
      Path cp = Files.createDirectories(dir.resolve("cp"));
      Files.writeString(cp.resolve("config.properties"), "openai.api.key=classpath-key\nopenai.model=cp-model\n");
      Object s = resolveIsolated(cp, Map.of(), null);
      assertEquals("classpath-key", call(s, "apiKey"));
      assertEquals("classpath:config.properties", call(s, "keySource"));
      assertEquals("cp-model", call(s, "model"));
    }

    @Test
    void environmentBeatsClasspath() throws Exception {
      Path cp = Files.createDirectories(dir.resolve("cp2"));
      Files.writeString(cp.resolve("config.properties"), "openai.api.key=classpath-key\n");
      Object s = resolveIsolated(cp, Map.of("OPENAI_API_KEY", "env-key"), null);
      assertEquals("env-key", call(s, "apiKey"));
      assertEquals("OPENAI_API_KEY", call(s, "keySource"));
    }

    @Test
    void explicitConfigFileReplacesClasspathEntirely() throws Exception {
      Path cp = Files.createDirectories(dir.resolve("cp3"));
      Files.writeString(cp.resolve("config.properties"), "openai.api.key=classpath-key\nopenai.model=cp-model\n");
      Path explicit = config("openai.project.id=proj_explicit");
      Object s = resolveIsolated(cp, Map.of(), explicit);
      assertNull(call(s, "apiKey"), "the classpath file is not consulted when --config is given");
      assertEquals(AiProvider.OPENAI.defaultModel(), call(s, "model"));
      assertEquals("proj_explicit", call(s, "projectId"));
    }

    @Test
    void classpathBaseUrlIsCheckedToo() throws Exception {
      Path cp = Files.createDirectories(dir.resolve("cp4"));
      Files.writeString(cp.resolve("config.properties"), "openai.base.url=http://api.example.com\n");
      Exception e = assertThrows(Exception.class, () -> resolveIsolated(cp, Map.of(), null));
      assertEquals("InvalidSettingsException", e.getClass().getSimpleName());
    }
  }
}
