package ai.hlsanalyzer.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.config.AiProvider;
import ai.hlsanalyzer.config.Settings;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What every provider's client must do the same way. Provider-specific behaviour is in its own test. */
class ExplainersTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String KEY = "test-key-not-real";
  private static final String JSON_TYPE = "application/json";

  private TestServer server;

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  // ------------------------------------------------------------------ per-provider wire format

  private static String version(AiProvider p) {
    return switch (p) {
      case OPENAI, ANTHROPIC -> "v1";
      case GEMINI -> "v1beta";
      case OLLAMA -> "api";
    };
  }

  private static String path(AiProvider p) {
    return "/" + version(p) + switch (p) {
      case OPENAI -> "/chat/completions";
      case ANTHROPIC -> "/messages";
      case GEMINI -> "/models/test-model:generateContent";
      case OLLAMA -> "/chat";
    };
  }

  private static String keyHeader(AiProvider p) {
    return switch (p) {
      case OPENAI, OLLAMA -> "Authorization";
      case ANTHROPIC -> "x-api-key";
      case GEMINI -> "x-goog-api-key";
    };
  }

  private static String success(AiProvider p) throws IOException {
    ObjectNode root = JSON.createObjectNode();
    switch (p) {
      case OPENAI -> {
        return OpenAiExplainerTest.completion(OpenAiExplainerTest.REVIEW);
      }
      case ANTHROPIC -> root.put("stop_reason", "end_turn").putArray("content").addObject().put("type", "text")
          .put("text", OpenAiExplainerTest.REVIEW);
      case GEMINI -> root.putArray("candidates").addObject().put("finishReason", "STOP").putObject("content")
          .putArray("parts").addObject().put("text", OpenAiExplainerTest.REVIEW);
      case OLLAMA -> root.put("done_reason", "stop").putObject("message").put("content", OpenAiExplainerTest.REVIEW);
    }
    return root.toString();
  }

  private static Settings settings(AiProvider p, String key, String base) {
    return new Settings(p, key, null, "test-model", URI.create(base), "test");
  }

  private AiExplainer explainer(AiProvider p) {
    return Explainers.create(settings(p, KEY, server.base()), Duration.ofSeconds(5));
  }

  private static AnalysisReport report() {
    return Reports.report(Reports.finding(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", "too long", Reports.URL, 7));
  }

  private String failure(AiProvider p) {
    return assertThrows(AiException.class, () -> explainer(p).explain(report())).getMessage();
  }

  // ------------------------------------------------------------------ tests

  @Test
  void createsTheClientOfTheConfiguredProvider() {
    assertInstanceOf(OpenAiExplainer.class, explainer(AiProvider.OPENAI));
    assertInstanceOf(AnthropicExplainer.class, explainer(AiProvider.ANTHROPIC));
    assertInstanceOf(GeminiExplainer.class, explainer(AiProvider.GEMINI));
    assertInstanceOf(OllamaExplainer.class, explainer(AiProvider.OLLAMA));
    for (AiProvider p : AiProvider.values()) {
      assertEquals("test-model", explainer(p).model());
    }
  }

  @ParameterizedTest
  @EnumSource(AiProvider.class)
  void postsOnceAndParsesTheReview(AiProvider p) throws Exception {
    server.route(path(p), TestServer.text(200, JSON_TYPE, success(p)));
    AiSummary s = explainer(p).explain(report());

    assertEquals("FAIL", s.status());
    assertEquals("Two problems.", s.summary());
    assertEquals(List.of(new AiSummary.Issue("error", "Segment too long", "EXTINF above target.",
        "Raise EXT-X-TARGETDURATION.")), s.issues());
    assertEquals("test-model", s.model());
    assertEquals(1, server.requests().size());
    assertEquals("POST", server.requests().get(0).method());
    assertEquals(JSON_TYPE, server.requests().get(0).header("Content-Type"));
  }

  @ParameterizedTest
  @EnumSource(AiProvider.class)
  void keyIsOnlyEverSentInItsHeader(AiProvider p) throws Exception {
    server.route(path(p), TestServer.text(200, JSON_TYPE, success(p)));
    explainer(p).explain(report());

    TestServer.Request req = server.requests().get(0);
    assertEquals(path(p), req.path());
    assertNull(req.query(), "nothing belongs in the query string");
    assertFalse(req.body().contains(KEY), req.body());
    for (Map.Entry<String, List<String>> h : req.headers().entrySet()) {
      assertEquals(h.getKey().equalsIgnoreCase(keyHeader(p)), h.getValue().toString().contains(KEY), h.toString());
    }
  }

  @ParameterizedTest
  @EnumSource(AiProvider.class)
  void redirectIsNotFollowed(AiProvider p) throws Exception {
    try (TestServer other = TestServer.start()) {
      other.route(path(p), TestServer.text(200, JSON_TYPE, success(p)));
      for (int status : new int[] {301, 302, 303, 307, 308}) {
        server.route(path(p), TestServer.redirect(status, other.uri(path(p)).toString()));
        assertEquals(p.label() + " returned HTTP " + status, failure(p));
      }
      assertTrue(other.requests().isEmpty(), "the key reached the second host: " + other.requests());
    }
  }

  @ParameterizedTest
  @EnumSource(AiProvider.class)
  void basePathPrefixTrailingSlashAndVersionAreHandled(AiProvider p) throws Exception {
    String v = "/" + version(p);
    Map<String, String> expected = Map.of("/", "", "//", "", "/gw", "/gw", "/gw/team/", "/gw/team", v, "", v + "/", "",
        "/gw" + v, "/gw", "/gw" + v + "/", "/gw");
    for (Map.Entry<String, String> e : expected.entrySet()) {
      String path = e.getValue() + path(p);
      server.route(path, TestServer.text(200, JSON_TYPE, success(p)));
      int before = server.requests(path).size();
      Explainers.create(settings(p, KEY, server.base() + e.getKey()), Duration.ofSeconds(5)).explain(report());
      assertEquals(before + 1, server.requests(path).size(), "base path " + e.getKey());
    }
  }

  @ParameterizedTest
  @EnumSource(AiProvider.class)
  void httpErrorsNameTheProvider(AiProvider p) {
    String path = path(p);
    server.route(path, TestServer.text(401, JSON_TYPE, "{\"error\":{\"type\":\"auth\",\"message\":\"bad key\"}}"));
    assertEquals(p.label() + " returned HTTP 401: bad key", failure(p));
    server.route(path, TestServer.text(404, JSON_TYPE, "{\"error\":\"model 'x' not found\"}"));
    assertEquals(p.label() + " returned HTTP 404: model 'x' not found. Choose another one with --model.", failure(p));
    server.route(path, TestServer.text(529, JSON_TYPE, "{\"error\":{\"message\":null}}"));
    assertEquals(p.label() + " returned HTTP 529", failure(p));
    server.route(path, TestServer.text(500, JSON_TYPE, ""));
    assertEquals(p.label() + " returned HTTP 500", failure(p));
    server.route(path, TestServer.text(502, "text/html", "<html>bad gateway</html>"));
    assertEquals(p.label() + " returned HTTP 502 with a non-JSON body", failure(p));
  }

  @ParameterizedTest
  @EnumSource(AiProvider.class)
  void successWithoutAnAnswerIsAnError(AiProvider p) {
    for (String body : new String[] {"", "{}", "null", "[]"}) {
      server.route(path(p), TestServer.text(200, JSON_TYPE, body));
      assertEquals(p.label() + " response had no content", failure(p), "body: " + body);
    }
    server.route(path(p), TestServer.text(200, "text/html", "<html>login</html>"));
    assertEquals(p.label() + " returned HTTP 200 with a non-JSON body", failure(p));
  }

  @ParameterizedTest
  @EnumSource(AiProvider.class)
  void timeoutNamesTheProvider(AiProvider p) {
    server.route(path(p), server.hang());
    AiExplainer impatient = Explainers.create(settings(p, KEY, server.base()), Duration.ofMillis(300));
    AiException e = assertThrows(AiException.class, () -> impatient.explain(report()));
    assertTrue(e.getMessage().startsWith(p.label() + " request timed out"), e.getMessage());
  }

  @ParameterizedTest
  @EnumSource(AiProvider.class)
  void promptCarriesNoCredentialFromTheStream(AiProvider p) throws Exception {
    server.route(path(p), TestServer.text(200, JSON_TYPE, success(p)));
    explainer(p).explain(Reports.report(Reports.finding(Severity.ERROR, "SEGMENT_UNREACHABLE",
        "HTTP 403 for https://cdn.example.com/s.ts?token=canary-1", "https://u:canary-2@cdn.example.com/a.m3u8", 1)));
    String body = server.requests().get(0).body();
    assertFalse(body.contains("canary"), body);
    assertTrue(body.contains("https://cdn.example.com/s.ts?token=REDACTED"), body);
  }

  /**
   * a key with a character that isn't allowed in a header (a pasted curly quote, a line
   * break) makes HttpRequest throw IllegalArgumentException with the key in its message.
   */
  @Test
  void malformedKeyFailsCleanlyWithoutShowingIt() {
    for (AiProvider p : AiProvider.values()) {
      for (String key : new String[] {"\u201c" + KEY + "\u201d", "test-key\n-not-real"}) {
        AiExplainer ex = Explainers.create(settings(p, key, server.base()), Duration.ofSeconds(5));
        AiException e = assertThrows(AiException.class, () -> ex.explain(report()), p.label());
        assertFalse(e.getMessage().contains("not-real"), e.getMessage());
      }
    }
    assertTrue(server.requests().isEmpty());
  }

  @ParameterizedTest
  @EnumSource(AiProvider.class)
  void schemaAndPromptAreTheSharedOnes(AiProvider p) throws Exception {
    server.route(path(p), TestServer.text(200, JSON_TYPE, success(p)));
    explainer(p).explain(report());
    JsonNode b = JSON.readTree(server.requests().get(0).body());
    String system = switch (p) {
      case OPENAI, OLLAMA -> "/messages/0/content";
      case ANTHROPIC -> "/system";
      case GEMINI -> "/systemInstruction/parts/0/text";
    };
    String user = switch (p) {
      case OPENAI, OLLAMA -> "/messages/1/content";
      case ANTHROPIC -> "/messages/0/content";
      case GEMINI -> "/contents/0/parts/0/text";
    };
    String schema = switch (p) {
      case OPENAI -> "/response_format/json_schema/schema";
      case ANTHROPIC -> "/output_config/format/schema";
      case GEMINI -> "/generationConfig/responseFormat/text/schema";
      case OLLAMA -> "/format";
    };
    assertTrue(b.at(system).asText().startsWith(ReviewPrompt.SYSTEM), b.at(system).toString());
    assertEquals(ReviewPrompt.userContent(report()), b.at(user).asText());
    assertEquals(ReviewPrompt.schema(), b.at(schema));
  }

  @ParameterizedTest
  @CsvSource({"https://h.example.com, https://h.example.com/v1/chat",
      "https://h.example.com/proxy/v1/, https://h.example.com/proxy/v1/chat",
      "https://h.example.com/openai?api-version=1, https://h.example.com/openai/v1/chat?api-version=1",
      "https://h.example.com/v1?a=b, https://h.example.com/v1/chat?a=b"})
  void endpointKeepsThePathAndQueryOfTheBaseUrl(String base, String expected) {
    assertEquals(expected, JsonHttp.endpoint(java.net.URI.create(base), "v1", "chat").toString());
  }
}
