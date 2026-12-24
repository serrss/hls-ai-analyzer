package ai.hlsanalyzer.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AiProviderTest {

  @ParameterizedTest
  @CsvSource({"openai, OPENAI", "OpenAI, OPENAI", "anthropic, ANTHROPIC", "claude, ANTHROPIC", "Claude, ANTHROPIC",
      "gemini, GEMINI", "google, GEMINI", "' GOOGLE ', GEMINI", "ollama, OLLAMA"})
  void parse(String text, AiProvider expected) throws Exception {
    assertEquals(expected, AiProvider.parse(text));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "gpt", "open ai", "openai,gemini", "api.openai.com"})
  void unknownNameListsTheValidOnes(String text) {
    assertEquals("unknown AI provider '" + text + "' (use openai, anthropic, gemini, ollama)",
        assertThrows(Settings.InvalidSettingsException.class, () -> AiProvider.parse(text)).getMessage());
  }

  @Test
  void settingNames() {
    assertEquals("ANTHROPIC_API_KEY", AiProvider.ANTHROPIC.env("API_KEY"));
    assertEquals("gemini.base.url", AiProvider.GEMINI.property("base.url"));
    assertEquals(List.of("openai", "anthropic", "gemini", "ollama"),
        Arrays.stream(AiProvider.values()).map(AiProvider::id).toList());
  }

  /** They are in the documentation, and a review costs what the model costs, so a change has to be on purpose. */
  @ParameterizedTest
  @CsvSource({"OPENAI, gpt-6-luna", "ANTHROPIC, claude-opus-5-6", "GEMINI, gemini-flash-latest", "OLLAMA,"})
  void defaultModels(AiProvider provider, String model) {
    assertEquals(model, provider.defaultModel());
  }

  /** In Turkish, "GEMINI".toLowerCase() has dotless i's. */
  @Test
  void namesDoNotDependOnTheLocale() throws Exception {
    Locale before = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR"));
      assertEquals("gemini", AiProvider.GEMINI.id());
      assertEquals(AiProvider.GEMINI, AiProvider.parse("GEMINI"));
    } finally {
      Locale.setDefault(before);
    }
  }
}
