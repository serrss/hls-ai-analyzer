package ai.hlsanalyzer.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ai.hlsanalyzer.config.AiProvider;
import ai.hlsanalyzer.config.Settings;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class GeminiExplainerTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String KEY = "test-key-not-real";
  private static final String PATH = "/v1beta/models/test-model:generateContent";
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

  private AiSummary explain(String model, String responseBody) throws AiException {
    server.route(PATH, TestServer.text(200, "application/json", responseBody));
    Settings s = new Settings(AiProvider.GEMINI, KEY, null, model, URI.create(server.base()), "test");
    return new GeminiExplainer(s, Duration.ofSeconds(5)).explain(Reports.report());
  }

  private String failure(String responseBody) {
    return assertThrows(AiException.class, () -> explain("test-model", responseBody)).getMessage();
  }

  /** One candidate; a part starting with "thought:" is marked as a thought. */
  private static ObjectNode reply(String finishReason, String... parts) {
    ObjectNode root = JSON.createObjectNode();
    ObjectNode candidate = root.putArray("candidates").addObject();
    if (finishReason != null) {
      candidate.put("finishReason", finishReason);
    }
    ArrayNode array = candidate.putObject("content").putArray("parts");
    for (String p : parts) {
      ObjectNode part = array.addObject().put("text", p);
      if (p.startsWith("thought:")) {
        part.put("thought", true);
      }
    }
    return root;
  }

  @Test
  void exactRequest() throws Exception {
    explain("test-model", reply("STOP", REVIEW).toString());
    TestServer.Request req = server.requests(PATH).get(0);
    assertEquals(KEY, req.header("x-goog-api-key"));
    assertNull(req.header("Authorization"));
    assertNull(req.query());

    ObjectNode expected = JSON.createObjectNode();
    expected.putObject("systemInstruction").putArray("parts").addObject().put("text", ReviewPrompt.SYSTEM);
    expected.putArray("contents").addObject().put("role", "user").putArray("parts").addObject()
        .put("text", ReviewPrompt.userContent(Reports.report()));
    expected.putObject("generationConfig").putObject("responseFormat").putObject("text")
        .put("mimeType", "APPLICATION_JSON").set("schema", ReviewPrompt.schema());
    JsonNode sent = JSON.readTree(req.body());
    assertEquals(expected, sent);
  }

  @Test
  void tokensAndTheVersionBehindTheAlias() throws Exception {
    ObjectNode reply = reply("STOP", REVIEW).put("modelVersion", "gemini-test-001");
    reply.putObject("usageMetadata").put("promptTokenCount", 100).put("totalTokenCount", 150);
    AiSummary s = explain("test-model", reply.toString());
    assertEquals("gemini-test-001", s.model());
    assertEquals(150, s.totalTokens());

    AiSummary bare = explain("test-model", reply(null, REVIEW).toString());
    assertEquals("test-model", bare.model());
    assertNull(bare.totalTokens());
  }

  @Test
  void thoughtPartsAreSkippedAndTextPartsAreJoined() throws Exception {
    String body = reply("STOP", "thought: {\"status\":\"OK\"}", REVIEW.substring(0, 20), REVIEW.substring(20))
        .toString();
    assertEquals("Two problems.", explain("test-model", body).summary());
    assertEquals("Gemini response had no content", failure(reply("STOP", "thought: hmm").toString()));
  }

  @Test
  void blockedPrompt() {
    assertEquals("the model refused (PROHIBITED_CONTENT)",
        failure("{\"promptFeedback\":{\"blockReason\":\"PROHIBITED_CONTENT\"}}"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"SAFETY", "RECITATION", "BLOCKLIST"})
  void stoppedWithoutText(String reason) {
    assertEquals("the model refused (" + reason + ")",
        failure("{\"candidates\":[{\"finishReason\":\"" + reason + "\"}]}"));
    assertEquals("the model refused (" + reason + ")",
        failure(reply(reason, REVIEW.substring(0, 30)).toString()), "a partial answer is not used");
  }

  @Test
  void truncated() {
    assertEquals("Gemini cut the answer off at its length limit",
        failure(reply("MAX_TOKENS", REVIEW.substring(0, 30)).toString()));
    assertEquals("Gemini cut the answer off at its length limit", failure(reply("MAX_TOKENS").toString()));
  }

  @Test
  void emptyAnswer() {
    assertEquals("Gemini response had no content", failure(reply("STOP", "  ").toString()));
    assertEquals("Gemini response had no content", failure("{\"candidates\":[]}"));
  }

  @Test
  void modelNameMayIncludeTheResourcePrefix() throws Exception {
    assertEquals("Two problems.", explain("models/test-model", reply("STOP", REVIEW).toString()).summary());
  }

  /** A model name can't change the path or add a query to the request. */
  @ParameterizedTest
  @CsvSource({"gemini-flash-latest, gemini-flash-latest", "a/../b?key=c#d, a%2F..%2Fb%3Fkey%3Dc%23d", "a b, a%20b"})
  void modelNameIsEncoded(String model, String encoded) {
    assertEquals("https://h.example.com/v1beta/models/" + encoded + ":generateContent",
        GeminiExplainer.endpoint(URI.create("https://h.example.com"), model).toString());
  }
}
