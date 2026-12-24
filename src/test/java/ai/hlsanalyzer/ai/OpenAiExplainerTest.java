package ai.hlsanalyzer.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.config.AiProvider;
import ai.hlsanalyzer.config.Settings;
import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class OpenAiExplainerTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String KEY = "test-key-not-real";
  private static final String PATH = "/v1/chat/completions";

  static String completion(String content) throws IOException {
    return completion(content, 321);
  }

  static String completion(String content, Integer totalTokens) throws IOException {
    com.fasterxml.jackson.databind.node.ObjectNode root = JSON.createObjectNode();
    root.putArray("choices").addObject().putObject("message").put("role", "assistant").put("content", content);
    if (totalTokens != null) {
      root.putObject("usage").put("total_tokens", totalTokens);
    }
    return JSON.writeValueAsString(root);
  }

  static final String REVIEW = "{\"status\":\"FAIL\",\"summary\":\"Two problems.\",\"issues\":["
      + "{\"severity\":\"error\",\"title\":\"Segment too long\",\"explanation\":\"EXTINF above target.\","
      + "\"recommendation\":\"Raise EXT-X-TARGETDURATION.\"}]}";

  private TestServer server;

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private Settings settings(String project) {
    return new Settings(AiProvider.OPENAI, KEY, project, "test-model", URI.create(server.base()), "test");
  }

  private OpenAiExplainer explainer() {
    return new OpenAiExplainer(settings(null), Duration.ofSeconds(5));
  }

  private static AnalysisReport report() {
    return Reports.report(new Finding(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", "1 segment(s) are longer.",
        Reports.URL, 7, "RFC 8216 §4.3.3.1"));
  }

  private JsonNode body(int request) throws IOException {
    return JSON.readTree(server.requests(PATH).get(request).body());
  }

  @Nested
  class StructuredOutputs {

    @Test
    void sendsStrictSchemaRequestAndParsesTheReview() throws Exception {
      server.route(PATH, TestServer.text(200, "application/json", completion(REVIEW)));
      AiSummary s = explainer().explain(report());

      assertEquals("test-model", s.model());
      assertEquals("FAIL", s.status());
      assertEquals("Two problems.", s.summary());
      assertEquals(List.of(new AiSummary.Issue("error", "Segment too long", "EXTINF above target.",
          "Raise EXT-X-TARGETDURATION.")), s.issues());
      assertEquals(321, s.totalTokens());

      TestServer.Request req = server.requests(PATH).get(0);
      assertEquals("POST", req.method());
      assertEquals("Bearer " + KEY, req.header("Authorization"));
      assertTrue(req.header("Content-Type").startsWith("application/json"));
      assertNull(req.header("OpenAI-Project"), "no project header without a project id");

      JsonNode b = body(0);
      assertEquals("test-model", b.path("model").asText());
      assertEquals("system", b.path("messages").get(0).path("role").asText());
      assertEquals(ReviewPrompt.SYSTEM, b.path("messages").get(0).path("content").asText());
      assertEquals("user", b.path("messages").get(1).path("role").asText());
      assertEquals(ReviewPrompt.userContent(report()), b.path("messages").get(1).path("content").asText());
      JsonNode format = b.path("response_format");
      assertEquals("json_schema", format.path("type").asText());
      assertEquals("hls_stream_review", format.path("json_schema").path("name").asText());
      assertTrue(format.path("json_schema").path("strict").asBoolean());
      JsonNode schema = format.path("json_schema").path("schema");
      assertFalse(schema.path("additionalProperties").asBoolean(true));
      assertEquals("[\"status\",\"summary\",\"issues\"]", schema.path("required").toString());
      assertEquals("[\"OK\",\"WARN\",\"FAIL\"]", schema.path("properties").path("status").path("enum").toString());
      JsonNode issue = schema.path("properties").path("issues").path("items");
      assertEquals("[\"severity\",\"title\",\"explanation\",\"recommendation\",\"codes\"]", issue.path("required").toString());
      assertEquals("{\"type\":\"array\",\"items\":{\"type\":\"string\"}}", issue.path("properties").path("codes").toString());
    }

    @Test
    void projectHeaderWhenConfigured() throws Exception {
      server.route(PATH, TestServer.text(200, "application/json", completion(REVIEW)));
      new OpenAiExplainer(settings("proj_test"), Duration.ofSeconds(5)).explain(report());
      assertEquals("proj_test", server.requests(PATH).get(0).header("OpenAI-Project"));
      new OpenAiExplainer(settings("  "), Duration.ofSeconds(5)).explain(report());
      assertNull(server.requests(PATH).get(1).header("OpenAI-Project"), "blank project id is not sent");
    }

    @Test
    void modelComesFromSettings() {
      assertEquals("test-model", explainer().model());
    }

    private String answeredBy(String modelJson) throws Exception {
      String reply = completion(REVIEW);
      server.route(PATH, TestServer.text(200, "application/json",
          modelJson == null ? reply : "{\"model\":" + modelJson + "," + reply.substring(1)));
      return explainer().explain(report()).model();
    }

    /** {@code gpt-x} can be a name for {@code gpt-x-2026-05-01}. */
    @Test
    void theReviewNamesTheModelThatAnswered() throws Exception {
      assertEquals("test-model-2026-05-01", answeredBy("\"test-model-2026-05-01\""));
      assertEquals("test-model", body(0).path("model").asText(), "the request has the configured name");
      assertEquals("test-model", explainer().model());
    }

    /** Not every server that speaks this API fills it in. */
    @Test
    void withoutANameItIsTheConfiguredModel() throws Exception {
      for (String modelJson : new String[] {null, "null", "\"\"", "\"  \""}) {
        assertEquals("test-model", answeredBy(modelJson), "model: " + modelJson);
      }
    }

    @Test
    void missingUsageMeansNoTokenCount() throws Exception {
      server.route(PATH, TestServer.text(200, "application/json", completion(REVIEW, null)));
      assertNull(explainer().explain(report()).totalTokens());
    }
  }

  @Nested
  class Fallback {

    @Test
    void fallsBackToJsonModeWhenSchemaIsRejected() throws Exception {
      server.route(PATH, TestServer.sequence(
          TestServer.text(400, "application/json", "{\"error\":{\"message\":\"Invalid parameter: 'response_format' "
              + "of type 'json_schema' is not supported with this model.\"}}"),
          TestServer.text(200, "application/json", completion(REVIEW))));
      AiSummary s = explainer().explain(report());
      assertEquals("FAIL", s.status());
      assertEquals(2, server.requests(PATH).size());
      JsonNode retry = body(1);
      assertEquals("json_object", retry.path("response_format").path("type").asText());
      assertTrue(retry.path("response_format").path("json_schema").isMissingNode());
      String system = retry.path("messages").get(0).path("content").asText();
      assertTrue(system.startsWith(ReviewPrompt.SYSTEM), system);
      assertTrue(system.contains("Respond with a JSON object"), system);
    }

    @Test
    void messageMentioningOnlyJsonSchemaAlsoTriggersFallback() throws Exception {
      server.route(PATH, TestServer.sequence(
          TestServer.text(400, "application/json", "{\"error\":{\"message\":\"json_schema unsupported\"}}"),
          TestServer.text(200, "application/json", completion(REVIEW))));
      explainer().explain(report());
      assertEquals(2, server.requests(PATH).size());
    }

    @Test
    void errorGivenAsAStringAlsoTriggersFallback() throws Exception {
      server.route(PATH, TestServer.sequence(
          TestServer.text(400, "application/json", "{\"error\":\"response_format.type must be json_object\"}"),
          TestServer.text(200, "application/json", completion(REVIEW))));
      assertEquals("FAIL", explainer().explain(report()).status());
      assertEquals(2, server.requests(PATH).size());
    }

    @Test
    void otherBadRequestsDoNotRetry() {
      server.route(PATH, TestServer.text(400, "application/json",
          "{\"error\":{\"message\":\"maximum context length exceeded\"}}"));
      AiException e = assertThrows(AiException.class, () -> explainer().explain(report()));
      assertEquals("OpenAI returned HTTP 400: maximum context length exceeded", e.getMessage());
      assertEquals(1, server.requests(PATH).size());
    }

    @Test
    void fallbackThatAlsoFailsGivesUpAfterTwoRequests() {
      server.route(PATH, TestServer.text(400, "application/json",
          "{\"error\":{\"message\":\"response_format is not supported\"}}"));
      AiException e = assertThrows(AiException.class, () -> explainer().explain(report()));
      assertEquals("OpenAI returned HTTP 400: response_format is not supported", e.getMessage());
      assertEquals(2, server.requests(PATH).size());
    }

    @Test
    void schemaRejectionWithOtherStatusDoesNotRetry() {
      server.route(PATH, TestServer.text(422, "application/json",
          "{\"error\":{\"message\":\"response_format invalid\"}}"));
      assertThrows(AiException.class, () -> explainer().explain(report()));
      assertEquals(1, server.requests(PATH).size());
    }
  }

  @Nested
  class Failures {

    @Test
    void non2xxWithJsonError() {
      server.route(PATH, TestServer.text(401, "application/json",
          "{\"error\":{\"message\":\"Incorrect API key provided\"}}"));
      assertEquals("OpenAI returned HTTP 401: Incorrect API key provided",
          assertThrows(AiException.class, () -> explainer().explain(report())).getMessage());
    }

    @Test
    void non2xxWithoutErrorMessage() {
      server.route(PATH, TestServer.text(503, "application/json", "{}"));
      assertEquals("OpenAI returned HTTP 503",
          assertThrows(AiException.class, () -> explainer().explain(report())).getMessage());
    }

    @Test
    void nonJsonBody() {
      server.route(PATH, TestServer.text(502, "text/html", "<html>bad gateway</html>"));
      assertEquals("OpenAI returned HTTP 502 with a non-JSON body",
          assertThrows(AiException.class, () -> explainer().explain(report())).getMessage());
    }

    @Test
    void refusal() {
      server.route(PATH, TestServer.text(200, "application/json",
          "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,\"refusal\":\"I can't help.\"}}]}"));
      assertEquals("the model refused: I can't help.",
          assertThrows(AiException.class, () -> explainer().explain(report())).getMessage());
    }

    /** finish_reason isn't checked, so a truncated answer is reported as bad JSON from the model. */
    @Test
    void truncated() {
      server.route(PATH, TestServer.text(200, "application/json",
          "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"{\\\"status\\\":\"}}]}"));
      assertEquals("OpenAI cut the answer off at its length limit",
          assertThrows(AiException.class, () -> explainer().explain(report())).getMessage());
    }

    @Test
    void missingOrBlankContent() {
      server.route(PATH, TestServer.sequence(
          TestServer.text(200, "application/json", "{\"choices\":[]}"),
          TestServer.text(200, "application/json", "{\"choices\":[{\"message\":{\"content\":\"  \"}}]}"),
          TestServer.text(200, "application/json", "{\"choices\":[{\"message\":{\"content\":null}}]}")));
      for (int i = 0; i < 3; i++) {
        assertEquals("OpenAI response had no content",
            assertThrows(AiException.class, () -> explainer().explain(report())).getMessage());
      }
    }

    @Test
    void contentThatIsNotJson() throws Exception {
      server.route(PATH, TestServer.text(200, "application/json", completion("Sure! The stream looks fine.")));
      AiException e = assertThrows(AiException.class, () -> explainer().explain(report()));
      assertTrue(e.getMessage().startsWith("could not parse the model's JSON"), e.getMessage());
    }

    @Test
    void timeout() {
      server.route(PATH, server.hang());
      AiException e = assertThrows(AiException.class,
          () -> new OpenAiExplainer(settings(null), Duration.ofMillis(300)).explain(report()));
      assertTrue(e.getMessage().startsWith("OpenAI request timed out"), e.getMessage());
    }

    @Test
    void connectionRefused() throws Exception {
      int port;
      try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
        port = s.getLocalPort();
      }
      Settings dead = new Settings(AiProvider.OPENAI, KEY, null, "m", URI.create("http://127.0.0.1:" + port), "test");
      AiException e = assertThrows(AiException.class,
          () -> new OpenAiExplainer(dead, Duration.ofSeconds(2)).explain(report()));
      assertTrue(e.getMessage().startsWith("OpenAI request failed"), e.getMessage());
    }

    /** Gateways are often mounted under a path. */
    @Test
    void baseUrlPathPrefixIsKept() throws Exception {
      server.route("/proxy" + PATH, TestServer.text(200, "application/json", completion(REVIEW)));
      Settings proxied = new Settings(AiProvider.OPENAI, KEY, null, "m", URI.create(server.base() + "/proxy"), "test");
      new OpenAiExplainer(proxied, Duration.ofSeconds(5)).explain(report());
      assertEquals(1, server.requests("/proxy" + PATH).size());
    }
  }

  @Nested
  class Content {

    @Test
    void parseSummaryFillsDefaults() throws Exception {
      AiSummary s = ReviewPrompt.parse("{\"issues\":[{}]}", "m", null);
      assertEquals("WARN", s.status());
      assertEquals("", s.summary());
      assertEquals(List.of(new AiSummary.Issue("info", "", "", "")), s.issues());
      assertEquals("m", s.model());
      assertNull(s.totalTokens());
      assertTrue(ReviewPrompt.parse("[]", "m", 1).issues().isEmpty());
    }

    @Test
    void parseSummaryRejectsInvalidJson() {
      assertThrows(AiException.class, () -> ReviewPrompt.parse("{\"status\":", "m", null));
    }

    @Test
    void userContentCarriesTheEvidence() throws Exception {
      ProbeResult probe = new ProbeResult("mpegts", 2.0, 1.4, List.of());
      PlaylistReport withSegments = new PlaylistReport("variant", "http://example.com/stream/v1/index.m3u8", "label",
          "media", 3, 2L, 1, 2.0, false, "VOD", null, null,
          List.of(new SegmentReport(0, "http://example.com/stream/v1/s0.ts", 200, 1000L, 2.0, 4.0, false, probe, null)),
          null);
      AnalysisReport r = Reports.report(List.of(
          new Finding(Severity.ERROR, "A", "with line", "src", 3, "RFC 8216 §4"),
          new Finding(Severity.INFO, "B", "bare", null, null, null)),
          List.of(Reports.master(), withSegments), null, List.of());
      JsonNode c = JSON.readTree(ReviewPrompt.userContent(r));
      assertEquals(Reports.URL, c.path("url").asText());
      assertEquals("master", c.path("playlistType").asText());
      assertEquals(1, c.path("counts").path("errors").asInt());
      JsonNode first = c.path("findings").get(0);
      assertEquals("ERROR", first.path("severity").asText());
      assertEquals(3, first.path("line").asInt());
      assertEquals("RFC 8216 §4", first.path("reference").asText());
      JsonNode bare = c.path("findings").get(1);
      assertTrue(bare.path("source").isMissingNode() && bare.path("line").isMissingNode()
          && bare.path("reference").isMissingNode(), bare.toString());
      assertTrue(c.path("findingsOmitted").isMissingNode());
      JsonNode v = c.path("playlists").get(1);
      assertTrue(v.path("segments").isMissingNode(), "segments are renamed");
      assertEquals("mpegts", v.path("segmentsChecked").get(0).path("probe").path("formatName").asText());
      assertEquals("#EXTM3U\n#EXT-X-VERSION:3", c.path("playlistExcerpts").path(Reports.URL).asText());
    }

    @Test
    void findingsAreCappedAt80() throws Exception {
      List<Finding> many = new ArrayList<>();
      for (int i = 0; i < 95; i++) {
        many.add(new Finding(Severity.WARNING, "W" + i, "m", "s", i + 1, null));
      }
      JsonNode c = JSON.readTree(ReviewPrompt.userContent(
          Reports.report(many, List.of(Reports.master()), null, List.of())));
      assertEquals(80, c.path("findings").size());
      assertEquals(15, c.path("findingsOmitted").asInt());
    }

    @Test
    void apiKeyIsNeverPartOfThePrompt() {
      assertFalse(ReviewPrompt.userContent(report()).contains(KEY));
    }
  }
}
