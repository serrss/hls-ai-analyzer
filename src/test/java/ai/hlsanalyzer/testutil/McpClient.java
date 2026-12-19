package ai.hlsanalyzer.testutil;

import ai.hlsanalyzer.mcp.McpServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Sends lines to an MCP server and collects its answers. */
public final class McpClient {

  public static final ObjectMapper JSON = new ObjectMapper();
  /** What a request of the current protocol has in its parameters. */
  public static final String META = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
      + "\"io.modelcontextprotocol/clientCapabilities\":{},\"progressToken\":\"p\"}";

  private McpClient() {}

  public static String initialize(String version) {
    return "{\"jsonrpc\":\"2.0\",\"id\":\"init\",\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"" + version
        + "\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}}";
  }

  /** @param id the ID as JSON */
  public static String call(String id, String tool, String arguments) {
    return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{" + META + ",\"name\":\"" + tool
        + "\",\"arguments\":" + arguments + "}}";
  }

  public static List<JsonNode> talk(McpServer.Tools tools, String... lines) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    new McpServer(tools, "", out).run(new ByteArrayInputStream((String.join("\n", lines) + "\n").getBytes(
        StandardCharsets.UTF_8)), 60);
    return parse(out);
  }

  public static List<JsonNode> parse(ByteArrayOutputStream out) throws IOException {
    List<JsonNode> answers = new ArrayList<>();
    for (String line : out.toString(StandardCharsets.UTF_8).split("\n")) {
      if (!line.isEmpty()) {
        answers.add(JSON.readTree(line));
      }
    }
    return answers;
  }

  /** The result of the only call among {@code lines}, without its progress. */
  public static JsonNode result(McpServer.Tools tools, String tool, String arguments) throws IOException {
    List<JsonNode> a = talk(tools, call("1", tool, arguments)).stream().filter(m -> m.has("id")).toList();
    if (a.size() != 1 || !a.get(0).has("result")) {
      throw new AssertionError("expected one result: " + a);
    }
    return a.get(0).get("result");
  }

  public static String text(JsonNode result) {
    return result.get("content").get(0).get("text").asText();
  }
}
