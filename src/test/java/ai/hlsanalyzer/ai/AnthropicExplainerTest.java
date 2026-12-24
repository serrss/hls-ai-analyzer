package ai.hlsanalyzer.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.config.AiProvider;
import ai.hlsanalyzer.config.Settings;
import ai.hlsanalyzer.testutil.LoopbackClient;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AnthropicExplainerTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String KEY = "test-key-not-real";
  private static final String PATH = "/v1/messages";
  private static final String REVIEW = OpenAiExplainerTest.REVIEW;

  private TestServer server;

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private static Settings settings(String model, String base) {
    return new Settings(AiProvider.ANTHROPIC, KEY, null, model, URI.create(base), "test");
  }

  private AiSummary explain(String model) throws AiException {
    return new AnthropicExplainer(settings(model, server.base()), Duration.ofSeconds(5)).explain(Reports.report());
  }

  private String failure(String responseBody) {
    server.route(PATH, TestServer.text(200, "application/json", responseBody));
    return assertThrows(AiException.class, () -> explain("test-model")).getMessage();
  }

  private static String message(String stopReason, String... typeAndText) {
    ObjectNode root = JSON.createObjectNode().put("stop_reason", stopReason);
    ArrayNode content = root.putArray("content");
    for (int i = 0; i < typeAndText.length; i += 2) {
      String type = typeAndText[i];
      content.addObject().put("type", type).put(type.equals("thinking") ? "thinking" : "text", typeAndText[i + 1]);
    }
    return root.toString();
  }

  private static List<String> fields(JsonNode node) {
    List<String> names = new ArrayList<>();
    node.fieldNames().forEachRemaining(names::add);
    return names;
  }

  @Nested
  class Request {

    @Test
    void exactBodyAndHeaders() throws Exception {
      server.route(PATH, TestServer.text(200, "application/json", message("end_turn", "text", REVIEW)));
      explain("test-model");

      TestServer.Request req = server.requests(PATH).get(0);
      assertEquals(KEY, req.header("x-api-key"));
      assertEquals(AnthropicExplainer.API_VERSION, req.header("anthropic-version"));
      assertNull(req.header("Authorization"));

      JsonNode b = JSON.readTree(req.body());
      assertEquals(List.of("model", "max_tokens", "system", "messages", "output_config"), fields(b));
      assertEquals("test-model", b.path("model").asText());
      assertEquals(16_000, b.path("max_tokens").asInt());
      assertEquals(ReviewPrompt.SYSTEM, b.path("system").asText());
      assertEquals(1, b.path("messages").size());
      assertEquals("user", b.at("/messages/0/role").asText());
      assertEquals("json_schema", b.at("/output_config/format/type").asText());
      assertEquals(List.of("type", "schema"), fields(b.at("/output_config/format")));
    }
  }

  @Nested
  class ServerSideFallback {

    /** Runs against the given base URL, with the connection rerouted to the mock server. */
    private TestServer.Request send(String model, String base) throws Exception {
      server.route(PATH, TestServer.text(200, "application/json", message("end_turn", "text", REVIEW)));
      AnthropicExplainer explainer = new AnthropicExplainer(settings(model, base), Duration.ofSeconds(5));
      Field jsonHttp = AnthropicExplainer.class.getDeclaredField("http");
      jsonHttp.setAccessible(true);
      Field client = JsonHttp.class.getDeclaredField("http");
      client.setAccessible(true);
      LoopbackClient loopback = new LoopbackClient(server);
      client.set(jsonHttp.get(explainer), loopback);
      explainer.explain(Reports.report());
      assertEquals(List.of(URI.create(base + PATH)), loopback.intended());
      List<TestServer.Request> all = server.requests(PATH);
      return all.get(all.size() - 1);
    }

    private void assertNoFallback(TestServer.Request req) throws IOException {
      assertNull(req.header("anthropic-beta"));
      assertTrue(JSON.readTree(req.body()).path("fallbacks").isMissingNode(), req.body());
    }

    @Test
    void requestedForTheDefaultModel() {
      assertTrue(AnthropicExplainer.supportsFallback(AiProvider.ANTHROPIC.defaultModel()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"claude-opus-5-6", "claude-sonnet-5-6", "claude-opus-5-5"})
    void requestedForASupportedModelOnTheDefaultBaseUrl(String model) throws Exception {
      TestServer.Request req = send(model, AiProvider.ANTHROPIC.defaultBaseUrl());
      assertEquals(AnthropicExplainer.FALLBACK_BETA, req.header("anthropic-beta"));
      assertEquals("default", JSON.readTree(req.body()).path("fallbacks").asText());
    }

    @Test
    void notRequestedForOtherModels() throws Exception {
      assertNoFallback(send("claude-haiku-5-5", AiProvider.ANTHROPIC.defaultBaseUrl()));
    }

    @Test
    void notRequestedFromGateways() throws Exception {
      assertNoFallback(send("claude-opus-5-5", "https://gateway.example.com"));
      assertNoFallback(send("claude-opus-5-6", "https://gateway.example.com"));
      assertNoFallback(send("claude-opus-5-5", "https://api.anthropic.com.example.com"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"claude-opus-5", "claude-opus-5-5", "claude-opus-5-6", "claude-sonnet-5-5", "claude-sonnet-5-6", "claude-fable-5",
        "claude-fable-5-1"})
    void supported(String model) {
      assertTrue(AnthropicExplainer.supportsFallback(model));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "claude-haiku-5-5", "claude-sonnet-5", "claude-opus-4-8", "claude-opus-5-50", "claude-opus-5-60",
        "claude-sonnet-5-60", "claude-haiku-5-6", "anthropic/claude-opus-5-5", "claude-opus-5-5 "})
    void unsupported(String model) {
      assertFalse(AnthropicExplainer.supportsFallback(model));
    }
  }

  @Nested
  class Answers {

    @Test
    void addsUpTokensAndReportsTheModelThatAnswered() throws Exception {
      ObjectNode reply = (ObjectNode) JSON.readTree(message("end_turn", "text", REVIEW));
      reply.put("model", "other-model").putObject("usage").put("input_tokens", 1200).put("output_tokens", 34);
      server.route(PATH, TestServer.text(200, "application/json", reply.toString()));
      AiSummary s = explain("test-model");
      assertEquals(1234, s.totalTokens());
      assertEquals("other-model", s.model());
    }

    @Test
    void incompleteUsageMeansNoTokenCount() throws Exception {
      ObjectNode reply = (ObjectNode) JSON.readTree(message("end_turn", "text", REVIEW));
      reply.putObject("usage").put("input_tokens", 1200);
      server.route(PATH, TestServer.text(200, "application/json", reply.toString()));
      AiSummary s = explain("test-model");
      assertNull(s.totalTokens());
      assertEquals("test-model", s.model());
    }

    @Test
    void thinkingIsSkippedAndTextBlocksAreJoined() throws Exception {
      int half = REVIEW.length() / 2;
      server.route(PATH, TestServer.text(200, "application/json", message("end_turn", "thinking", "{\"status\":\"OK\"}",
          "text", REVIEW.substring(0, half), "redacted_thinking", "xx", "text", REVIEW.substring(half))));
      assertEquals("Two problems.", explain("test-model").summary());
    }

    @Test
    void onlyThinkingOrBlankTextIsNoContent() {
      assertEquals("Anthropic response had no content", failure(message("end_turn", "thinking", "hmm")));
      assertEquals("Anthropic response had no content", failure(message("end_turn", "text", " \n")));
    }

    @Test
    void refusal() {
      assertEquals("the model refused (cyber)", failure("{\"stop_reason\":\"refusal\",\"content\":[],"
          + "\"stop_details\":{\"type\":\"refusal\",\"category\":\"cyber\"}}"));
      assertEquals("the model refused", failure("{\"stop_reason\":\"refusal\",\"stop_details\":{\"category\":null}}"));
      assertEquals("the model refused", failure("{\"stop_reason\":\"refusal\",\"stop_details\":null}"));
      assertEquals("the model refused", failure(message("refusal", "text", REVIEW)), "even with text");
    }

    /** Whatever text came with it can't be used. */
    @Test
    void anAnswerInAnotherForm() {
      String message = "the model's answer didn't have the form it was asked for";
      assertEquals(message, failure(message("schema_enforcement_failed", "text", "{\"status\":")));
      assertEquals(message, failure(message("schema_enforcement_failed")), "without any text");
      assertEquals(message, failure(message("schema_enforcement_failed", "text", REVIEW)), "even with a review");
    }

    @Test
    void truncated() {
      assertEquals("Anthropic cut the answer off at its length limit",
          failure(message("max_tokens", "text", REVIEW.substring(0, 30))));
      assertEquals("Anthropic cut the answer off at its length limit", failure(message("max_tokens", "thinking", "h")));
      assertEquals("Anthropic cut the answer off at its length limit",
          failure(message("model_context_window_exceeded", "text", REVIEW.substring(0, 30))));
    }
  }
}
