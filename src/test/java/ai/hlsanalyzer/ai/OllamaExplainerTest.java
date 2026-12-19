package ai.hlsanalyzer.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ai.hlsanalyzer.config.AiProvider;
import ai.hlsanalyzer.config.Settings;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OllamaExplainerTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PATH = "/api/chat";

  private TestServer server;

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private AiSummary explain(String key, String responseBody) throws AiException {
    server.route(PATH, TestServer.text(200, "application/json", responseBody));
    Settings s = new Settings(AiProvider.OLLAMA, key, null, "qwen-test", URI.create(server.base()), "test");
    return new OllamaExplainer(s, Duration.ofSeconds(5)).explain(Reports.report());
  }

  private static ObjectNode reply(String doneReason, String content) {
    ObjectNode root = JSON.createObjectNode().put("done", true).put("done_reason", doneReason);
    root.putObject("message").put("role", "assistant").put("content", content).put("thinking", "{\"status\":\"OK\"}");
    return root;
  }

  private String failure(ObjectNode reply) {
    return assertThrows(AiException.class, () -> explain(null, reply.toString())).getMessage();
  }

  @Test
  void exactRequestWithoutAKey() throws Exception {
    explain(null, reply("stop", OpenAiExplainerTest.REVIEW).toString());
    TestServer.Request req = server.requests(PATH).get(0);
    assertNull(req.header("Authorization"), "no key, no header");

    ObjectNode expected = JSON.createObjectNode().put("model", "qwen-test").put("stream", false);
    ArrayNode messages = expected.putArray("messages");
    messages.addObject().put("role", "system").put("content", ReviewPrompt.SYSTEM_WITHOUT_SCHEMA);
    messages.addObject().put("role", "user").put("content", ReviewPrompt.userContent(Reports.report()));
    expected.set("format", ReviewPrompt.schema());
    expected.putObject("options").put("num_ctx", 16_384);
    assertEquals(expected, JSON.readTree(req.body()));
  }

  @Test
  void keyIsSentWhenConfigured() throws Exception {
    explain("test-key-not-real", reply("stop", OpenAiExplainerTest.REVIEW).toString());
    assertEquals("Bearer test-key-not-real", server.requests(PATH).get(0).header("Authorization"));
    explain("  ", reply("stop", OpenAiExplainerTest.REVIEW).toString());
    assertNull(server.requests(PATH).get(1).header("Authorization"), "a blank key is no key");
  }

  @Test
  void tokensAreAddedUp() throws Exception {
    ObjectNode reply = reply("stop", OpenAiExplainerTest.REVIEW).put("prompt_eval_count", 900).put("eval_count", 77);
    AiSummary s = explain(null, reply.toString());
    assertEquals(977, s.totalTokens());
    assertEquals("Two problems.", s.summary(), "the thinking field is ignored");
    reply.remove("prompt_eval_count"); // Ollama leaves it out when the prompt was cached
    assertNull(explain(null, reply.toString()).totalTokens());
  }

  @Test
  void truncatedAndEmptyAnswers() {
    assertEquals("Ollama cut the answer off at its length limit", failure(reply("length", "{\"status\":")));
    assertEquals("Ollama cut the answer off at its length limit", failure(reply("length", "")));
    assertEquals("Ollama response had no content", failure(reply("stop", " ")));
  }
}
