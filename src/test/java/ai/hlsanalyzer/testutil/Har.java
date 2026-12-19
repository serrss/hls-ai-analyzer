package ai.hlsanalyzer.testutil;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;

/** Builds HAR files. Requests follow each other by one second unless {@link #at} says otherwise. */
public final class Har {

  private static final ObjectMapper JSON = new ObjectMapper();
  public static final Instant START = Instant.parse("2026-01-01T12:00:00Z");

  private final ObjectNode root = JSON.createObjectNode();
  private final ArrayNode entries;
  private double seconds;

  public Har() {
    ObjectNode log = root.putObject("log");
    log.put("version", "1.2").putObject("creator").put("name", "test").put("version", "1");
    log.putArray("pages");
    entries = log.putArray("entries");
  }

  /** The time of the next request, in seconds since the start. */
  public Har at(double seconds) {
    this.seconds = seconds;
    return this;
  }

  public Har playlist(String url, String... lines) {
    entry(url, 200, 50, "application/vnd.apple.mpegurl").put("text", String.join("\n", lines) + "\n");
    return this;
  }

  public Har media(String url, byte[] body, double took) {
    entry(url, 200, took * 1000, "video/mp2t").put("size", body.length).put("encoding", "base64")
        .put("text", Base64.getEncoder().encodeToString(body));
    return this;
  }

  /** A successful request whose content isn't in the recording. */
  public Har loaded(String url, double took) {
    entry(url, 200, took * 1000, "video/mp2t").put("size", 1000);
    return this;
  }

  public Har failed(String url, int status) {
    entry(url, status, 20, "text/plain").put("size", 3).put("text", "no.");
    return this;
  }

  public Har redirect(String from, String to) {
    entry(from, 302, 5, "").put("size", 0);
    ((ObjectNode) last().get("response")).put("redirectURL", to);
    return this;
  }

  /** A request header of the entry that was added last. */
  public Har requestHeader(String name, String value) {
    ((ArrayNode) last().get("request").get("headers")).addObject().put("name", name).put("value", value);
    return this;
  }

  /** The Content-Type of the entry that was added last. */
  public Har type(String type) {
    ((ObjectNode) response().get("headers").get(0)).put("value", type);
    content().put("mimeType", type);
    return this;
  }

  /** The status of the entry that was added last. */
  public Har status(int status) {
    response().put("status", status);
    return this;
  }

  /** Why the browser gave up the entry that was added last, as Chrome writes it. */
  public Har error(String error) {
    response().put("_error", error);
    return this;
  }

  public ObjectNode response() {
    return (ObjectNode) last().get("response");
  }

  public ObjectNode content() {
    return (ObjectNode) response().get("content");
  }

  /** The entry that was added last, to change it. */
  public ObjectNode last() {
    return (ObjectNode) entries.get(entries.size() - 1);
  }

  private ObjectNode entry(String url, int status, double millis, String type) {
    ObjectNode e = entries.addObject();
    e.put("startedDateTime", START.plusMillis((long) (seconds++ * 1000)).toString()).put("time", millis + 500);
    e.putObject("request").put("method", "GET").put("url", url).putArray("headers");
    ObjectNode response = e.putObject("response").put("status", status).put("redirectURL", "");
    response.putArray("headers").addObject().put("name", "Content-Type").put("value", type);
    e.putObject("timings").put("blocked", 500).put("wait", millis / 2).put("receive", millis / 2);
    return response.putObject("content").put("mimeType", type);
  }

  @Override
  public String toString() {
    return root.toString();
  }

  public Path write(Path file) {
    try {
      return Files.writeString(file, toString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
