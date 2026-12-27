package ai.hlsanalyzer.ai;

import static ai.hlsanalyzer.testutil.RawServer.head;
import static ai.hlsanalyzer.testutil.RawServer.part;
import static ai.hlsanalyzer.testutil.RawServer.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.RawServer;
import ai.hlsanalyzer.testutil.TimeLimit;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The transport below the providers, whose common behaviour is in {@link ExplainersTest}. */
@Timeout(10)
class JsonHttpTest {

  private static final ObjectNode BODY = JsonHttp.JSON.createObjectNode().put("model", "m");

  private static AiException failure(int timeoutMs, URI uri) {
    JsonHttp http = new JsonHttp("Ollama", Duration.ofMillis(timeoutMs));
    return assertThrows(AiException.class, () -> http.post(uri, Map.of(), BODY));
  }

  @ParameterizedTest
  @CsvSource({"true, ''", "true, '{\"a\":'", "false, ''", "false, '{\"a\":'"})
  void aBodyThatStopsArrivingTimesOut(boolean chunked, String sent) throws Exception {
    try (RawServer server = RawServer.start(out -> {
      write(out, head(chunked ? -1 : 1000));
      if (!sent.isEmpty()) {
        write(out, part(chunked, sent));
      }
    })) {
      long start = System.nanoTime();
      String message = failure(300, server.uri("/api/chat")).getMessage();
      long ms = (System.nanoTime() - start) / 1_000_000;
      assertTrue(message.startsWith("Ollama request timed out after "), message);
      assertTrue(ms >= 300 && ms < TimeLimit.millis(2000), ms + " ms");
      assertTrue(server.closedByClient(1), "the connection is still open");
    }
  }

  @Test
  void theMessageHasTheTimeout() throws Exception {
    try (RawServer server = RawServer.start(out -> write(out, head(10)))) {
      assertEquals("Ollama request timed out after 1s", failure(1000, server.uri("/api/chat")).getMessage());
    }
  }

  /** Unlike a segment, an answer has one limit, however it arrives. */
  @Test
  void aBodyThatDripsForeverTimesOutToo() throws Exception {
    try (RawServer server = RawServer.start(out -> {
      write(out, head(-1));
      while (true) {
        write(out, part(true, " "));
        Thread.sleep(20);
      }
    })) {
      assertTrue(failure(300, server.uri("/api/chat")).getMessage().startsWith("Ollama request timed out"));
      assertTrue(server.closedByClient(1), "the connection is still open");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"http", "HTTP"})
  void withoutTlsTheRequestIsPlainHttp11(String scheme) throws Exception {
    try (RawServer server = RawServer.start(out -> write(out, head(2) + "{}"))) {
      URI uri = URI.create(server.uri("/api/chat").toString().replaceFirst("http", scheme));
      JsonHttp.Reply reply = new JsonHttp("Ollama", Duration.ofSeconds(5)).post(uri, Map.of("X-Key", "k"), BODY);
      assertEquals(200, reply.status());
      assertEquals(1, server.heads().size());
      String head = server.heads().get(0);
      assertTrue(head.startsWith("POST /api/chat HTTP/1.1\r\n"), head);
      String lower = head.toLowerCase(Locale.ROOT);
      assertFalse(lower.contains("upgrade") || lower.contains("http2-settings"), head);
      assertTrue(lower.contains("content-length: " + BODY.toString().length()) && lower.contains("x-key: k"), head);
    }
  }

  private static String rejected(int status, String message) {
    ObjectNode body = JsonHttp.JSON.createObjectNode();
    body.putObject("error").put("message", message);
    return assertThrows(AiException.class,
        () -> new JsonHttp("OpenAI", Duration.ofSeconds(1)).requireOk(new JsonHttp.Reply(status, body))).getMessage();
  }

  /** Providers retire models, so the message says what to do. It gets one full stop, whether it had one or not. */
  @ParameterizedTest
  @ValueSource(strings = {"The model 'x' has been shut down", "The model 'x' has been shut down.", "MODEL x: not found",
      "models/x is not found for API version v1beta.", "The model 'x' has been shut down.\n"})
  void aModelThatIsGone(String message) {
    String sentence = message.strip().endsWith(".") ? message.strip() : message + ".";
    assertEquals("OpenAI returned HTTP 404: " + sentence + " Choose another one with --model.", rejected(404, message));
  }

  @ParameterizedTest
  @CsvSource({"400, model 'x' not found", "401, no access to this model", "403, no access to this model.", "429, the model is overloaded",
      "500, model error", "404, no such page", "404, Not Found.", "404, ''"})
  void otherErrorsComeWithoutThatAdvice(int status, String message) {
    assertEquals("OpenAI returned HTTP " + status + (message.isEmpty() ? "" : ": " + message), rejected(status, message));
  }

  @Test
  void connectionRefusedIsReadable() throws Exception {
    int port;
    try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      port = s.getLocalPort();
    }
    String message = failure(5000, URI.create("http://127.0.0.1:" + port + "/api/chat")).getMessage();
    assertTrue(message.matches("Ollama request failed: .*[Cc]onne.*"), message);
    assertFalse(message.contains("null") || message.contains("java."), message);
  }
}
