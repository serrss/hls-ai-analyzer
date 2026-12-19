package ai.hlsanalyzer.mcp;

import ai.hlsanalyzer.Version;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * A Model Context Protocol server with tools only, over stdin and stdout: one JSON-RPC message per line.
 * It speaks the protocol of 2026-07-28, where every request names its version, and the earlier ones, where the
 * client starts with {@code initialize}.
 */
public final class McpServer {

  /** What the client can call. */
  public interface Tools {
    /** Tool definitions, as the protocol wants them. */
    ArrayNode list();

    boolean has(String name);

    /** @throws ToolException when it can't be done; the message is for the model */
    String call(String name, JsonNode arguments, Consumer<String> progress) throws ToolException;
  }

  /** The tool ran and failed, or an argument has a value it can't use. */
  public static final class ToolException extends Exception {
    public ToolException(String message) {
      super(message);
    }
  }

  /** A request that gets an error instead of a result. */
  private static final class RpcException extends Exception {
    final int code;
    final transient JsonNode data;

    RpcException(int code, String message, JsonNode data) {
      super(message);
      this.code = code;
      this.data = data;
    }
  }

  static final String CURRENT = "2026-07-28";
  /** With initialize, the newest first. */
  static final List<String> EARLIER = List.of("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05");
  /** The only version in which a message may be an array of messages. */
  private static final String WITH_BATCHES = "2025-03-26";
  private static final String PREFIX = "io.modelcontextprotocol/";
  private static final int PARSE_ERROR = -32700;
  private static final int INVALID_REQUEST = -32600;
  private static final int METHOD_NOT_FOUND = -32601;
  private static final int INVALID_PARAMS = -32602;
  private static final int UNSUPPORTED_VERSION = -32022;
  /** The tools only change with the version of the analyzer. */
  private static final long TTL_MILLIS = 3_600_000;
  private static final int MAX_LINE = 1024 * 1024;
  private static final int MAX_CALLS = 4;

  private final ObjectMapper json = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
  private final Tools tools;
  private final String instructions;
  private final OutputStream out;
  private final ExecutorService pool = Executors.newFixedThreadPool(MAX_CALLS, r -> {
    Thread t = new Thread(r, "mcp-call");
    t.setDaemon(true);
    return t;
  });
  /** Calls that still run, by the JSON text of their ID. */
  private final Map<String, Future<?>> running = new ConcurrentHashMap<>();
  private boolean initialized;
  private boolean batches;

  public McpServer(Tools tools, String instructions, OutputStream out) {
    this.tools = tools;
    this.instructions = instructions;
    this.out = out;
  }

  /** Answers until {@code in} ends. Calls that still run then get {@code graceSeconds} to finish. */
  public void run(InputStream in, int graceSeconds) throws IOException {
    BufferedReader lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
    try {
      for (String line = readLine(lines); line != null; line = readLine(lines)) {
        if (!line.isBlank()) {
          receive(line);
        }
      }
      pool.shutdown();
      pool.awaitTermination(graceSeconds, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      pool.shutdownNow();
    }
  }

  /** A line that is too long comes back cut, which is no JSON anymore. */
  private static String readLine(BufferedReader in) throws IOException {
    StringBuilder s = new StringBuilder();
    int c = in.read();
    if (c < 0) {
      return null;
    }
    for (; c >= 0 && c != '\n'; c = in.read()) {
      if (s.length() < MAX_LINE) {
        s.append((char) c);
      }
    }
    return s.toString();
  }

  private void receive(String line) {
    JsonNode message;
    try {
      message = json.readTree(line);
    } catch (JsonProcessingException e) {
      error(null, PARSE_ERROR, "Parse error: not a JSON value on one line", null);
      return;
    }
    if (message.isArray() && !message.isEmpty() && batches) {
      message.forEach(this::receive);
    } else {
      receive(message);
    }
  }

  private void receive(JsonNode message) {
    JsonNode id = message.get("id");
    boolean validId = id != null && (id.isTextual() || id.isIntegralNumber());
    JsonNode method = message.get("method");
    if (!message.isObject() || !"2.0".equals(message.path("jsonrpc").asText()) || method == null || !method.isTextual()
        || id != null && !validId) {
      boolean answer = method == null && (message.has("result") || message.has("error"));
      if (!answer) { // not an answer to something this server never asked
        error(validId ? id : null, INVALID_REQUEST, "Invalid request: expected one JSON-RPC 2.0 request or notification",
            null);
      }
      return;
    }
    JsonNode params = message.path("params");
    if (id == null) {
      if (method.asText().equals("notifications/cancelled")) {
        Future<?> call = running.remove(params.path("requestId").toString());
        if (call != null) {
          call.cancel(true);
        }
      }
      return;
    }
    try {
      boolean modern = checkVersion(method.asText(), params);
      handle(id, method.asText(), params, modern);
    } catch (RpcException e) {
      error(id, e.code, e.getMessage(), e.data);
    }
  }

  /** Returns whether the request follows the current protocol, in which each one names the version. */
  private boolean checkVersion(String method, JsonNode params) throws RpcException {
    JsonNode version = params.path("_meta").get(PREFIX + "protocolVersion");
    if (version == null) {
      if (method.equals("initialize") || method.equals("ping") || initialized) {
        return false;
      }
      throw new RpcException(INVALID_PARAMS, "Send initialize first, or name the protocol version in _meta (" + PREFIX
          + "protocolVersion)", versions(null));
    }
    if (!CURRENT.equals(version.asText())) {
      throw new RpcException(UNSUPPORTED_VERSION, "Unsupported protocol version", versions(version));
    }
    return true;
  }

  private ObjectNode versions(JsonNode requested) {
    ObjectNode data = json.createObjectNode();
    ArrayNode supported = data.putArray("supported").add(CURRENT);
    EARLIER.forEach(supported::add);
    if (requested != null) {
      data.set("requested", requested);
    }
    return data;
  }

  private void handle(JsonNode id, String method, JsonNode params, boolean modern) throws RpcException {
    switch (method) {
      case "initialize" -> {
        String wanted = params.path("protocolVersion").asText();
        ObjectNode r = json.createObjectNode().put("protocolVersion", EARLIER.contains(wanted) ? wanted : EARLIER.get(0));
        r.putObject("capabilities").putObject("tools");
        r.set("serverInfo", serverInfo());
        initialized = true;
        batches = wanted.equals(WITH_BATCHES);
        result(id, r.put("instructions", instructions), false);
      }
      case "server/discover" -> {
        ObjectNode r = json.createObjectNode();
        r.putArray("supportedVersions").add(CURRENT);
        r.putObject("capabilities").putObject("tools");
        result(id, cacheable(r.put("instructions", instructions)), modern);
      }
      case "ping" -> result(id, json.createObjectNode(), modern);
      case "tools/list" -> {
        ObjectNode r = json.createObjectNode();
        r.set("tools", tools.list());
        result(id, modern ? cacheable(r) : r, modern);
      }
      case "tools/call" -> call(id, params, modern);
      default -> throw new RpcException(METHOD_NOT_FOUND, "Method not found: " + shorten(method), null);
    }
  }

  private void call(JsonNode id, JsonNode params, boolean modern) throws RpcException {
    String name = params.path("name").asText();
    JsonNode arguments = params.has("arguments") ? params.get("arguments") : json.createObjectNode();
    if (!tools.has(name)) {
      throw new RpcException(INVALID_PARAMS, "Unknown tool: " + shorten(name), null);
    }
    if (!arguments.isObject()) {
      throw new RpcException(INVALID_PARAMS, "\"arguments\" must be an object", null);
    }
    JsonNode token = params.path("_meta").get("progressToken");
    String key = id.toString();
    // The call can only finish, and leave the map, after it was put there.
    synchronized (running) {
      running.put(key, pool.submit(() -> {
        ObjectNode r = json.createObjectNode();
        try {
          text(r, tools.call(name, arguments, progress(token)), false);
        } catch (ToolException e) {
          text(r, e.getMessage(), true);
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
          text(r, "Unexpected error: " + e.getClass().getSimpleName(), true);
        }
        Future<?> self;
        synchronized (running) {
          self = running.remove(key);
        }
        if (self != null) { // a canceled call gets no answer
          result(id, r, modern);
        }
      }));
    }
  }

  private static void text(ObjectNode result, String text, boolean error) {
    result.putArray("content").addObject().put("type", "text").put("text", text);
    result.put("isError", error);
  }

  private Consumer<String> progress(JsonNode token) {
    if (token == null || !(token.isTextual() || token.isIntegralNumber())) {
      return s -> { };
    }
    int[] n = {0};
    return s -> {
      synchronized (n) { // playlists are checked in parallel, and the count must go up
        ObjectNode m = json.createObjectNode().put("jsonrpc", "2.0").put("method", "notifications/progress");
        m.putObject("params").put("progress", ++n[0]).put("message", s).set("progressToken", token);
        send(m);
      }
    };
  }

  private ObjectNode cacheable(ObjectNode result) {
    return result.put("ttlMs", TTL_MILLIS).put("cacheScope", "public");
  }

  private ObjectNode serverInfo() {
    return json.createObjectNode().put("name", "hls-ai-analyzer").put("title", "HLS AI Analyzer").put("version", Version.get());
  }

  private void result(JsonNode id, ObjectNode result, boolean modern) {
    if (modern) {
      result.put("resultType", "complete").putObject("_meta").set(PREFIX + "serverInfo", serverInfo());
    }
    ObjectNode m = json.createObjectNode().put("jsonrpc", "2.0");
    m.set("id", id);
    m.set("result", result);
    send(m);
  }

  private void error(JsonNode id, int code, String message, JsonNode data) {
    ObjectNode m = json.createObjectNode().put("jsonrpc", "2.0");
    m.set("id", id);
    ObjectNode e = m.putObject("error").put("code", code).put("message", message);
    if (data != null) {
      e.set("data", data);
    }
    send(m);
  }

  private void send(ObjectNode message) {
    try {
      byte[] line = (json.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8);
      synchronized (out) {
        out.write(line);
        out.flush();
      }
    } catch (IOException e) {
      pool.shutdownNow(); // the client is gone
    }
  }

  private static String shorten(String s) {
    return s.length() <= 80 ? s : s.substring(0, 77) + "...";
  }
}
