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
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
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
      Settings s = Settings.resolve(Map.of(), config(), null);
      assertNull(s.apiKey());
      assertFalse(s.hasApiKey());
      assertNull(s.keySource());
      assertNull(s.projectId());
      assertEquals(Settings.DEFAULT_MODEL, s.model());
      assertEquals(URI.create(Settings.DEFAULT_BASE_URL), s.baseUrl());
    }

    @Test
    void configFileBeatsDefaults() throws Exception {
      Path file = config("openai.api.key=file-key", "openai.project.id=proj_file", "openai.model=file-model",
          "openai.base.url=https://llm.example.com");
      Settings s = Settings.resolve(Map.of(), file, null);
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
      Settings s = Settings.resolve(env, file, null);
      assertEquals("env-key", s.apiKey());
      assertEquals("OPENAI_API_KEY", s.keySource());
      assertEquals("proj_env", s.projectId());
      assertEquals("env-model", s.model());
      assertEquals(URI.create("https://env.example.com"), s.baseUrl());
    }

    @Test
    void commandLineModelBeatsEverything() throws Exception {
      Settings s = Settings.resolve(Map.of("OPENAI_MODEL", "env-model"), config("openai.model=file-model"),
          "cli-model");
      assertEquals("cli-model", s.model());
    }

    @Test
    void blankValuesFallThroughAndValuesAreTrimmed() throws Exception {
      Map<String, String> env = new HashMap<>();
      env.put("OPENAI_API_KEY", "   ");
      env.put("OPENAI_MODEL", "");
      Settings s = Settings.resolve(env, config("openai.api.key=  file-key  ", "openai.model=  "), "  ");
      assertEquals("file-key", s.apiKey());
      assertEquals(Settings.DEFAULT_MODEL, s.model());
    }

    @Test
    void missingExplicitConfigFileIsAnError() {
      assertThrows(IOException.class, () -> Settings.resolve(Map.of(), dir.resolve("missing.properties"), null));
    }
  }

  @Nested
  class BaseUrl {

    @ParameterizedTest
    @ValueSource(strings = {"https://api.example.com", "https://api.example.com/v2/", "HTTPS://api.example.com",
        "http://localhost:8080", "http://LOCALHOST", "http://127.0.0.1:4000", "http://127.1.2.3", "http://[::1]:8080"})
    void accepted(String url) throws Exception {
      assertEquals(URI.create(url), Settings.checkBaseUrl(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://api.example.com", "http://10.0.0.5:8080", "http://192.168.1.10",
        "http://[fd00::1]:8080", "http://8.8.8.8"})
    void plainHttpOnlyForLoopback(String url) {
      Settings.InvalidSettingsException e = assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.checkBaseUrl(url));
      assertTrue(e.getMessage().contains("must use https"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftp://api.example.com", "api.example.com", "file:///tmp/x", "https:///nohost"})
    void needsAnHttpSchemeAndHost(String url) {
      Settings.InvalidSettingsException e = assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.checkBaseUrl(url));
      assertTrue(e.getMessage().contains("http(s) URL with a host"), e.getMessage());
    }

    @Test
    void unparseable() {
      Settings.InvalidSettingsException e = assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.checkBaseUrl("https://exa mple.com"));
      assertTrue(e.getMessage().contains("not a valid URL"), e.getMessage());
    }

    @Test
    void resolveRejectsInsecureBaseFromEnvironmentOrFile() throws Exception {
      assertThrows(Settings.InvalidSettingsException.class,
          () -> Settings.resolve(Map.of("OPENAI_BASE_URL", "http://api.example.com"), config(), null));
      Path file = config("openai.base.url=http://api.example.com");
      assertThrows(Settings.InvalidSettingsException.class, () -> Settings.resolve(Map.of(), file, null));
      assertEquals(URI.create("http://127.0.0.1:9"),
          Settings.resolve(Map.of("OPENAI_BASE_URL", "http://127.0.0.1:9"), config(), null).baseUrl());
    }
  }

  @Nested
  class Display {

    @Test
    void toStringNeverContainsTheKey() throws Exception {
      Settings s = Settings.resolve(Map.of("OPENAI_API_KEY", "test-secret-value-123", "OPENAI_PROJECT_ID", "proj_x"),
          config(), null);
      String text = s.toString();
      assertFalse(text.contains("test-secret-value-123"), text);
      assertFalse(text.contains("proj_x"), text);
      assertTrue(text.contains("key=from OPENAI_API_KEY"), text);
      assertTrue(text.contains("project=set"), text);
      assertTrue(text.contains("model=" + Settings.DEFAULT_MODEL), text);
    }

    @Test
    void toStringWithoutKey() throws Exception {
      String text = Settings.resolve(Map.of(), config(), null).toString();
      assertTrue(text.contains("key=missing"), text);
      assertTrue(text.contains("project=-"), text);
    }

    @Test
    void hasApiKey() {
      assertTrue(new Settings("k", null, "m", URI.create("https://a.example.com"), "x").hasApiKey());
      assertFalse(new Settings(" ", null, "m", URI.create("https://a.example.com"), "x").hasApiKey());
      assertFalse(new Settings(null, null, "m", URI.create("https://a.example.com"), "x").hasApiKey());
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
        Method resolve = isolated.getMethod("resolve", Map.class, Path.class, String.class);
        try {
          return resolve.invoke(null, env, configFile, null);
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
      assertEquals(Settings.DEFAULT_MODEL, call(s, "model"));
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
