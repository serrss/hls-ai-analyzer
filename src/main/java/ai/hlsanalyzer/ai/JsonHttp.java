package ai.hlsanalyzer.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Posts JSON to an AI provider and turns every failure into an {@link AiException} that names the provider. */
final class JsonHttp {

  static final ObjectMapper JSON = new ObjectMapper();

  private final String provider;
  private final Duration timeout;
  private final HttpClient http;

  JsonHttp(String provider, Duration timeout) {
    this.provider = provider;
    this.timeout = timeout;
    // Redirects stay off (the default): following one could hand the API key to another host.
    this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
  }

  /** An HTTP status and its JSON body. */
  record Reply(int status, JsonNode body) {
    boolean ok() {
      return status / 100 == 2;
    }

    /** The provider's error text: {@code error.message}, or {@code error} when that is a string. */
    String errorMessage() {
      JsonNode error = body.path("error");
      return error.isTextual() ? error.asText() : error.path("message").asText("");
    }
  }

  Reply post(URI endpoint, Map<String, String> headers, JsonNode body) throws AiException {
    HttpRequest.Builder req = HttpRequest.newBuilder(endpoint)
        .timeout(timeout)
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
    if ("http".equalsIgnoreCase(endpoint.getScheme())) {
      // Without TLS, HTTP/2 starts with an upgrade request, and some local model servers then lose the body.
      req.version(HttpClient.Version.HTTP_1_1);
    }
    try {
      headers.forEach(req::header);
    } catch (IllegalArgumentException e) {
      // The exception's message repeats the value, which is the API key, so it isn't passed on.
      throw new AiException(provider + " request not sent: the API key contains characters that can't be part of a key, "
          + "such as a line break or typographic quotes", null);
    }
    HttpResponse<String> resp;
    // Waiting here limits the whole exchange; the timeout of HttpRequest ends when the headers arrive.
    CompletableFuture<HttpResponse<String>> pending =
        http.sendAsync(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    try {
      resp = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      pending.cancel(true);
      throw new AiException(provider + " request timed out after " + timeout.toSeconds() + "s", e);
    } catch (ExecutionException e) {
      Throwable cause = e.getCause() == null ? e : e.getCause();
      if (cause instanceof HttpTimeoutException) {
        throw new AiException(provider + " request timed out after " + timeout.toSeconds() + "s", cause);
      }
      String why = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
      throw new AiException(provider + " request failed: " + why, cause);
    } catch (InterruptedException e) {
      pending.cancel(true);
      Thread.currentThread().interrupt();
      throw new AiException("interrupted", e);
    }
    try {
      return new Reply(resp.statusCode(), JSON.readTree(resp.body()));
    } catch (IOException e) {
      throw new AiException(provider + " returned HTTP " + resp.statusCode() + " with a non-JSON body", e);
    }
  }

  /** Throws when {@code reply} isn't a success. */
  void requireOk(Reply reply) throws AiException {
    if (!reply.ok()) {
      String msg = reply.errorMessage().strip();
      // Providers retire models, and a name that worked last year can be gone.
      String advice = reply.status() != 404 || !msg.toLowerCase(Locale.ROOT).contains("model") ? ""
          : (msg.endsWith(".") ? "" : ".") + " Choose another one with --model.";
      throw new AiException(provider + " returned HTTP " + reply.status() + (msg.isEmpty() ? "" : ": " + msg) + advice, null);
    }
  }

  AiException noContent() {
    return new AiException(provider + " response had no content", null);
  }

  AiException cutOff() {
    return new AiException(provider + " cut the answer off at its length limit", null);
  }

  /**
   * {@code base} + {@code /version/path}, keeping any path prefix (gateways and proxies are often
   * mounted under one) and any query (some gateways want one). A base that already ends in the
   * version doesn't get it twice.
   */
  static URI endpoint(URI base, String version, String path) {
    String b = base.toString();
    int q = b.indexOf('?');
    String query = q < 0 ? "" : b.substring(q);
    b = q < 0 ? b : b.substring(0, q);
    while (b.endsWith("/")) {
      b = b.substring(0, b.length() - 1);
    }
    return URI.create(b.endsWith("/" + version) ? b + "/" + path + query : b + "/" + version + "/" + path + query);
  }
}
