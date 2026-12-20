package ai.hlsanalyzer.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.validate.CheckCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The protocol, and what the tools answer. */
@Timeout(60)
class McpServerTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String META = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
      + "\"io.modelcontextprotocol/clientCapabilities\":{}}";

  @TempDir
  Path dir;

  private List<JsonNode> talk(String... messages) throws Exception {
    return talk(new AnalyzerTools(dir, "/nonexistent", Duration.ofSeconds(5)), messages);
  }

  private static List<JsonNode> talk(McpServer.Tools tools, String... messages) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    new McpServer(tools, "How to use it", out).run(new ByteArrayInputStream((String.join("\n", messages) + "\n")
        .getBytes(StandardCharsets.UTF_8)), 30);
    List<JsonNode> answers = new ArrayList<>();
    for (String line : out.toString(StandardCharsets.UTF_8).split("\n")) {
      if (!line.isEmpty()) {
        answers.add(JSON.readTree(line));
      }
    }
    return answers;
  }

  private static String call(String tool, String arguments) {
    return "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{" + META + ",\"name\":\"" + tool
        + "\",\"arguments\":" + arguments + "}}";
  }

  private JsonNode result(String tool, String arguments) throws Exception {
    List<JsonNode> a = talk(call(tool, arguments));
    assertEquals(1, a.size(), a.toString());
    assertEquals(7, a.get(0).get("id").asInt());
    return a.get(0).get("result");
  }

  private String failure(String tool, String arguments) throws Exception {
    JsonNode r = result(tool, arguments);
    assertTrue(r.get("isError").asBoolean(), r.toString());
    return r.get("content").get(0).get("text").asText();
  }

  private String success(String tool, String arguments) throws Exception {
    JsonNode r = result(tool, arguments);
    assertFalse(r.get("isError").asBoolean(), r.toString());
    assertEquals("text", r.get("content").get(0).get("type").asText());
    return r.get("content").get(0).get("text").asText();
  }

  // ---------------------------------------------------------------- the protocol

  @Test
  void theCurrentProtocol() throws Exception {
    List<JsonNode> a = talk("{\"jsonrpc\":\"2.0\",\"id\":\"d\",\"method\":\"server/discover\",\"params\":{" + META + "}}",
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{" + META + "}}");
    JsonNode discover = a.get(0).get("result");
    assertEquals("d", a.get(0).get("id").asText());
    assertEquals("[\"2026-07-28\"]", discover.get("supportedVersions").toString());
    assertTrue(discover.get("capabilities").has("tools"));
    assertEquals("How to use it", discover.get("instructions").asText());
    for (JsonNode answer : a) {
      JsonNode r = answer.get("result");
      assertEquals("complete", r.get("resultType").asText());
      assertEquals("public", r.get("cacheScope").asText());
      assertTrue(r.get("ttlMs").asLong() > 0);
      assertEquals("hls-ai-analyzer", r.get("_meta").get("io.modelcontextprotocol/serverInfo").get("name").asText());
    }
  }

  @ParameterizedTest
  @CsvSource({"2025-11-25,2025-11-25", "2025-06-18,2025-06-18", "2024-11-05,2024-11-05", "2099-01-01,2025-11-25", "'',2025-11-25"})
  void theEarlierProtocols(String asked, String answered) throws Exception {
    List<JsonNode> a = talk("{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"" + asked
            + "\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}}",
        "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}",
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
    assertEquals(3, a.size());
    assertEquals(answered, a.get(0).get("result").get("protocolVersion").asText());
    assertEquals("hls-ai-analyzer", a.get(0).get("result").get("serverInfo").get("name").asText());
    assertEquals("{}", a.get(1).get("result").toString());
    assertEquals(List.of("tools"), List.copyOf(fields(a.get(2).get("result"))));
  }

  private static List<String> fields(JsonNode n) {
    List<String> out = new ArrayList<>();
    n.fieldNames().forEachRemaining(out::add);
    return out;
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "{ | -32700 | null",
      "[] | -32600 | null",
      "5 | -32600 | null",
      "{\"id\":1,\"method\":\"ping\"} | -32600 | 1",
      "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"} | -32600 | null",
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"} | -32602 | 1",
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"1900-01-01\"}}} | -32022 | 1",
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"resources/list\",\"params\":{META}} | -32601 | 1",
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{META,\"name\":\"rm\"}} | -32602 | 1",
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{META,\"name\":\"list_checks\",\"arguments\":[]}} | -32602 | 1"})
  void badRequests(String message, int code, String id) throws Exception {
    List<JsonNode> a = talk(message.replace("META", META));
    assertEquals(1, a.size(), a.toString());
    assertEquals(code, a.get(0).get("error").get("code").asInt(), a.toString());
    assertEquals(id, a.get(0).get("id").toString());
    if (code == -32022) {
      assertEquals("1900-01-01", a.get(0).get("error").get("data").get("requested").asText());
      assertEquals("2026-07-28", a.get(0).get("error").get("data").get("supported").get(0).asText());
    }
  }

  @Test
  void whatNeedsNoAnswerGetsNone() throws Exception {
    assertEquals(List.of(), talk("", "  ", "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/whatever\"}",
        "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":99}}",
        "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{}}"));
  }

  /** A tool that waits until it is interrupted or released. */
  private static final class Slow implements McpServer.Tools {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch interrupted = new CountDownLatch(1);

    @Override
    public ArrayNode list() {
      return JSON.createArrayNode();
    }

    @Override
    public boolean has(String name) {
      return true;
    }

    @Override
    public String call(String name, JsonNode arguments, Consumer<String> progress) throws McpServer.ToolException {
      if (name.equals("crash")) {
        throw new IllegalStateException("secret detail");
      }
      if (name.equals("fast")) {
        progress.accept("one");
        progress.accept("two");
        return "done";
      }
      started.countDown();
      try {
        Thread.sleep(50_000);
      } catch (InterruptedException e) {
        interrupted.countDown();
      }
      return "late";
    }
  }

  @Test
  void canceledCallsStopAndOthersGoOn() throws Exception {
    Slow tools = new Slow();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (PipedOutputStream client = new PipedOutputStream(); PipedInputStream in = new PipedInputStream(client)) {
      Thread server = new Thread(() -> {
        try {
          new McpServer(tools, "", out).run(in, 10);
        } catch (java.io.IOException e) {
          throw new java.io.UncheckedIOException(e);
        }
      });
      server.start();
      client.write((call("slow", "{}") + "\n").getBytes(StandardCharsets.UTF_8));
      client.flush();
      assertTrue(tools.started.await(10, TimeUnit.SECONDS));
      client.write((call("fast", "{}").replace("\"id\":7", "\"id\":8") + "\n{\"jsonrpc\":\"2.0\",\"method\":"
          + "\"notifications/cancelled\",\"params\":{\"requestId\":7}}\n").getBytes(StandardCharsets.UTF_8));
      client.flush();
      assertTrue(tools.interrupted.await(10, TimeUnit.SECONDS));
      client.close();
      server.join(20_000);
      assertFalse(server.isAlive());
    }
    String text = out.toString(StandardCharsets.UTF_8);
    assertEquals(1, text.lines().count(), text);
    assertEquals(8, JSON.readTree(text).get("id").asInt());
  }

  @Test
  void progressAndCrashes() throws Exception {
    List<JsonNode> a = talk(new Slow(), call("fast", "{}").replace("\"_meta\":{", "\"_meta\":{\"progressToken\":\"p\","));
    assertEquals(3, a.size());
    for (int i = 0; i < 2; i++) {
      assertEquals("notifications/progress", a.get(i).get("method").asText());
      assertNull(a.get(i).get("id"));
      assertEquals("p", a.get(i).get("params").get("progressToken").asText());
      assertEquals(i + 1, a.get(i).get("params").get("progress").asInt());
    }
    JsonNode crash = talk(new Slow(), call("crash", "{}")).get(0).get("result");
    assertTrue(crash.get("isError").asBoolean());
    assertFalse(crash.toString().contains("secret"), crash.toString());
  }

  // ---------------------------------------------------------------- the tools

  @Test
  void toolDefinitions() {
    JsonNode tools = new AnalyzerTools(dir, "ffprobe", Duration.ofSeconds(1)).list();
    assertEquals(3, tools.size());
    for (JsonNode t : tools) {
      assertTrue(t.get("annotations").get("readOnlyHint").asBoolean());
      assertEquals("object", t.get("inputSchema").get("type").asText());
      t.path("inputSchema").path("required").forEach(r -> assertTrue(t.get("inputSchema").get("properties").has(r.asText())));
    }
  }

  @Test
  void analyzesALocalPlaylist() throws Exception {
    Files.writeString(dir.resolve("a.m3u8"), "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXTINF:6,\n"
        + "https://example.com/a.ts?X-Amz-Signature=canary\n#EXT-X-ENDLIST\n");
    String report = success("analyze_stream", "{\"url\":\"a.m3u8\",\"segments\":0}");
    assertTrue(report.startsWith("# HLS analysis: FAIL"), report);
    assertTrue(report.contains("EXTINF_EXCEEDS_TARGET"), report);
    assertFalse(report.contains("canary"), report);
  }

  @Test
  void manyFindingsAreCut() throws Exception {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n");
    for (int i = 0; i < 300; i++) {
      s.append(i).append(".ts\n");
    }
    Files.writeString(dir.resolve("a.m3u8"), s + "#EXT-X-ENDLIST\n");
    String report = success("analyze_stream", "{\"url\":\"a.m3u8\",\"segments\":0}");
    String notes = report.substring(report.lastIndexOf("| ERROR |"));
    assertTrue(notes.matches("(?s).*Only the first 60 of 30\\d findings are listed\\..*"), notes);
    assertTrue(report.contains("**300** error(s)"), report.lines().limit(6).toList().toString());
  }

  @Test
  void otherFilesAreNotQuoted() throws Exception {
    Files.writeString(dir.resolve("secrets.txt"), "password-canary\n");
    String answer = failure("analyze_stream", "{\"url\":\"secrets.txt\"}");
    assertEquals("This is not an HLS playlist: its first line is not #EXTM3U.", answer);
    Files.writeString(dir.resolve("x.har"), "{\"password\":\"canary\"");
    assertFalse(failure("analyze_stream", "{\"url\":\"x.har\"}").contains("canary"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"url\":null}", "{\"url\":\" \"}", "{\"url\":5}", "{\"url\":\"none.m3u8\"}",
      "{\"url\":\"ftp://example.com/a.m3u8\"}", "{\"url\":\"http://exa mple.com/\"}", "{\"url\":\"none.har\"}",
      "{\"url\":\"a.m3u8\",\"segments\":11}", "{\"url\":\"a.m3u8\",\"segments\":-1}", "{\"url\":\"a.m3u8\",\"segments\":\"1\"}",
      "{\"url\":\"a.m3u8\",\"watch_seconds\":1e9}", "{\"url\":\"a.m3u8\",\"stream\":\"x\"}", "{\"url\":\"a.har\",\"watch_seconds\":5}",
      "{\"url\":\"http://169.254.169.254/latest/meta-data/\"}", "{\"url\":\"http://[fe80::1]/a.m3u8\"}"})
  void argumentsThatDoNotWork(String arguments) throws Exception {
    assertFalse(failure("analyze_stream", arguments).isBlank());
  }

  @Test
  void explainsAndListsChecks() throws Exception {
    assertTrue(success("explain_check", "{\"code\":\"extinf_exceeds_target\"}").startsWith("EXTINF_EXCEEDS_TARGET (ERROR, RFC 8216"));
    assertTrue(failure("explain_check", "{\"code\":\"NOPE\"}").contains("list_checks"));
    String all = success("list_checks", "{}");
    CheckCatalog.get().all().forEach(c -> assertTrue(all.contains(c.code()), c.code()));
    String some = success("list_checks", "{\"contains\":\"Steering\"}");
    assertTrue(some.contains("STEERING_INVALID") && !some.contains("EXTINF_MISSING"), some);
    assertEquals("No check contains this text.", success("list_checks", "{\"contains\":\"zzz\"}"));
  }

  @Test
  void explainsACheckWithItsExample() throws Exception {
    assertEquals("""
        SEC_PRIVATE_ADDRESS (WARNING)
        A public playlist points at a private, loopback or internal host.

        Example. Lines with - are wrong, lines with + replace them:
          #EXTM3U
          #EXT-X-TARGETDURATION:6
          #EXTINF:6,
        - https://192.168.1.20/1.ts
        + https://cdn.example.com/1.ts
          #EXT-X-ENDLIST

        https://hls-ai-analyzer.com/checks/SEC_PRIVATE_ADDRESS""", success("explain_check", "{\"code\":\"sec_private_address\"}"));
    assertEquals("""
        SEGMENT_EMPTY (ERROR)
        Segment is empty (0 bytes).
        https://hls-ai-analyzer.com/checks/SEGMENT_EMPTY""", success("explain_check", "{\"code\":\"SEGMENT_EMPTY\"}"));
  }
}
