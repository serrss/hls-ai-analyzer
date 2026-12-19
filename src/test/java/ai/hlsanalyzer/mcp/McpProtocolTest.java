package ai.hlsanalyzer.mcp;

import static ai.hlsanalyzer.testutil.McpClient.JSON;
import static ai.hlsanalyzer.testutil.McpClient.META;
import static ai.hlsanalyzer.testutil.McpClient.call;
import static ai.hlsanalyzer.testutil.McpClient.initialize;
import static ai.hlsanalyzer.testutil.McpClient.talk;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.McpClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Messages that clients get wrong or rarely send. Whatever comes, the next request must still be answered. */
@Timeout(60)
class McpProtocolTest {

  private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":\"next\",\"method\":\"ping\"}";

  /** Answers with its argument {@code say}. With {@code wait}, only when it is released or interrupted. */
  private static final class Echo implements McpServer.Tools {
    final Semaphore started = new Semaphore(0);
    final CountDownLatch release = new CountDownLatch(1);
    final Map<String, String> ended = new ConcurrentHashMap<>();

    @Override
    public ArrayNode list() {
      return JSON.createArrayNode();
    }

    @Override
    public boolean has(String name) {
      return name.equals("echo");
    }

    @Override
    public String call(String name, JsonNode arguments, Consumer<String> progress) {
      String say = arguments.path("say").asText();
      if (arguments.path("wait").asBoolean()) {
        started.release();
        try {
          ended.put(say, release.await(30, TimeUnit.SECONDS) ? "released" : "timeout");
        } catch (InterruptedException e) {
          ended.put(say, "interrupted");
        }
      }
      return say;
    }
  }

  private static String waiting(String id, String say) {
    return call(id, "echo", "{\"wait\":true,\"say\":\"" + say + "\"}");
  }

  private static String cancel(String id) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":" + id + ",\"reason\":\"x\"}}";
  }

  // ---------------------------------------------------------------- messages

  @ParameterizedTest
  @ValueSource(strings = {"0", "-1", "9007199254740993", "123456789012345678901234567890", "\"\"", "\"7\"", "\"ü \\\" \\n\"", "\"null\""})
  void idsComeBackAsTheyWere(String id) throws Exception {
    List<JsonNode> a = talk(new Echo(), "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"ping\"}", call(id, "echo", "{\"say\":\"hi\"}"),
        "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"nope\",\"params\":{" + META + "}}");
    assertEquals(3, a.size());
    a.forEach(m -> assertEquals(json(id), m.get("id")));
  }

  private static JsonNode json(String text) {
    try {
      return JSON.readTree(text);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"1.5", "true", "{}", "[1]"})
  void otherIdsAreRefused(String id) throws Exception {
    List<JsonNode> a = talk(new Echo(), "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"ping\"}", PING);
    assertEquals(2, a.size());
    assertEquals(-32600, a.get(0).get("error").get("code").asInt());
    assertTrue(a.get(0).get("id").isNull());
    assertEquals("next", a.get(1).get("id").asText());
  }

  @ParameterizedTest
  @ValueSource(strings = {"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}}", "nul",
      "{'id':1}", "\u0000", "{\"jsonrpc\":\"2.0\",\"id\":NaN,\"method\":\"ping\"}", "Content-Length: 46", "\"unterminated"})
  void brokenJson(String line) throws Exception {
    List<JsonNode> a = talk(new Echo(), line, PING);
    assertEquals(2, a.size(), a.toString());
    assertEquals(-32700, a.get(0).get("error").get("code").asInt());
    assertTrue(a.get(0).get("id").isNull());
    assertEquals("{}", a.get(1).get("result").toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"[", "{\"a\":", "[{\"a\":"})
  void deepJson(String open) throws Exception {
    List<JsonNode> a = talk(new Echo(), open.repeat(100_000), PING);
    assertEquals(List.of(-32700, 0), a.stream().map(m -> m.path("error").path("code").asInt()).toList());
  }

  @Test
  void linesThatAreTooLong() throws Exception {
    String text = "x".repeat(3_000_000);
    List<JsonNode> a = talk(new Echo(), call("1", "echo", "{\"say\":\"" + text + "\"}"), text, "9".repeat(2_000_000), PING);
    assertEquals(List.of(true, true, true, false), a.stream().map(m -> m.has("error")).toList());
    assertTrue(a.toString().length() < 2_000, "the line isn't repeated");
    List<JsonNode> b = talk(new Echo(), call("1", "echo", "{\"say\":\"" + "x".repeat(900_000) + "\"}"));
    assertEquals(900_000, McpClient.text(b.get(0).get("result")).length());
  }

  @Test
  void lineEndingsAndUnicode() throws Exception {
    String say = "ü \uD83D\uDE00 \u2028 \\n";
    List<JsonNode> a = talk(new Echo(), PING + "\r", "\r", "\t ", call("1", "echo", "{\"say\":\"" + say + "\"}") + "\r");
    assertEquals(2, a.size(), a.toString());
    assertEquals("ü \uD83D\uDE00 \u2028 \n", McpClient.text(a.get(1).get("result")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"null", "5", "\"x\"", "[]", "[1,2]", "{\"_meta\":null}", "{\"_meta\":[]}", "{\"_meta\":{\"progressToken\":{}}}"})
  void parametersOfTheWrongType(String params) throws Exception {
    for (String method : List.of("tools/list", "tools/call", "server/discover", "initialize")) {
      String request = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}";
      assertEquals(2, talk(new Echo(), request, PING).size(), request);
      assertEquals(3, talk(new Echo(), initialize("2025-11-25"), request, PING).size(), request);
    }
    assertEquals(1, talk(new Echo(), "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":" + params + "}", PING).size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"1900-01-01\"", "\"\"", "null", "20260728", "[\"2026-07-28\"]"})
  void versionsThatAreNotSupported(String version) throws Exception {
    JsonNode e = talk(new Echo(), "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{\"_meta\":"
        + "{\"io.modelcontextprotocol/protocolVersion\":" + version + "}}}").get(0).get("error");
    assertEquals(-32022, e.get("code").asInt());
    assertEquals(json(version), e.get("data").get("requested"));
  }

  @Test
  void longNamesInErrorsAreCut() throws Exception {
    String name = "n".repeat(100_000);
    List<JsonNode> a = talk(new Echo(), call("1", name, "{}"), "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"" + name + "\",\"params\":{"
        + META + "}}");
    assertEquals(2, a.size());
    a.forEach(m -> assertTrue(m.toString().length() < 300, "cut"));
  }

  @Test
  void oneClientMaySpeakBothWays() throws Exception {
    List<JsonNode> a = talk(new Echo(), call("1", "echo", "{\"say\":\"new\"}"), initialize("2025-06-18"),
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"echo\",\"arguments\":{\"say\":\"old\"}}}",
        "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"echo\"}}");
    Map<String, JsonNode> byId = a.stream().collect(Collectors.toMap(m -> m.get("id").asText(), m -> m.get("result")));
    assertEquals(4, byId.size());
    assertEquals("complete", byId.get("1").get("resultType").asText());
    assertEquals("old", McpClient.text(byId.get("2")));
    assertFalse(byId.get("2").has("resultType"), "earlier versions don't know it");
    assertEquals("", McpClient.text(byId.get("3")), "arguments are optional");
  }

  // ---------------------------------------------------------------- cancellation

  /** Runs the server while {@code client} writes to it, and returns what it answered. */
  private static List<JsonNode> session(Echo tools, Client client) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    PipedOutputStream to = new PipedOutputStream();
    PipedInputStream in = new PipedInputStream(to, 1 << 16);
    Thread server = new Thread(() -> {
      try {
        new McpServer(tools, "", out).run(in, 20);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    });
    server.start();
    try (to) {
      client.talk(new Server(line -> {
        try {
          to.write((line + "\n").getBytes(StandardCharsets.UTF_8));
          to.flush();
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      }, out));
    } finally {
      tools.release.countDown();
    }
    server.join(30_000);
    assertFalse(server.isAlive());
    return McpClient.parse(out);
  }

  private interface Client {
    void talk(Server server) throws Exception;
  }

  private record Server(Consumer<String> in, ByteArrayOutputStream out) {
    void accept(String line) {
      in.accept(line);
    }

    /** The server reads one line after the other, so after this it has read everything. */
    void sync() throws Exception {
      accept(PING);
      for (int i = 0; i < 2_000 && !out.toString(StandardCharsets.UTF_8).contains("\"next\""); i++) {
        Thread.sleep(10);
      }
    }
  }

  private static List<String> ids(List<JsonNode> answers) {
    return answers.stream().map(m -> m.get("id").toString()).sorted().toList();
  }

  @Test
  void cancelingIsAboutOneIdOnly() throws Exception {
    Echo tools = new Echo();
    List<JsonNode> a = session(tools, server -> {
      server.accept(waiting("7", "number"));
      server.accept(waiting("\"7\"", "text"));
      assertTrue(tools.started.tryAcquire(2, 20, TimeUnit.SECONDS));
      server.accept(cancel("\"7\""));
      server.accept(cancel("\"7\""));
      server.accept(cancel("8"));
      server.sync();
    });
    assertEquals(List.of("\"next\"", "7"), ids(a));
    assertEquals(Map.of("number", "released", "text", "interrupted"), tools.ended);
  }

  @Test
  void callsThatStillWaitCanBeCanceled() throws Exception {
    Echo tools = new Echo();
    List<JsonNode> a = session(tools, server -> {
      for (int i = 1; i <= 6; i++) {
        server.accept(waiting("" + i, "c" + i));
      }
      assertTrue(tools.started.tryAcquire(4, 20, TimeUnit.SECONDS));
      server.accept(cancel("5"));
      server.sync();
    });
    assertEquals(List.of("\"next\"", "1", "2", "3", "4", "6"), ids(a));
    assertFalse(tools.ended.containsKey("c5"), "it never started");
  }

  @Test
  void aCallThatIsDoneCannotBeCanceled() throws Exception {
    List<JsonNode> a = talk(new Echo(), call("1", "echo", "{\"say\":\"a\"}"), PING);
    assertEquals(List.of("\"next\"", "1"), ids(a));
    Echo tools = new Echo();
    assertEquals(List.of("1", "2"), ids(session(tools, server -> {
      server.accept(waiting("1", "x"));
      assertTrue(tools.started.tryAcquire(20, TimeUnit.SECONDS));
      tools.release.countDown();
      server.accept(call("2", "echo", "{}"));
    })));
  }
}
