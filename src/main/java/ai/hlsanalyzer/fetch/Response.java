package ai.hlsanalyzer.fetch;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A fetched resource.
 *
 * @param requested          the URI that was asked for
 * @param finalUri           the URI after redirects (use this as the base for relative URIs)
 * @param status             HTTP status (200 for local files)
 * @param body               response bytes (possibly truncated, see {@code truncated})
 * @param contentType        Content-Type header, or null
 * @param elapsedMs          time to fetch
 * @param truncated          true when the body was cut at the size limit
 * @param headers            response headers by lower-case name; empty for local files
 * @param certificateExpires when the server's TLS certificate expires, or null without TLS
 */
public record Response(URI requested, URI finalUri, int status, byte[] body, String contentType, long elapsedMs,
                       boolean truncated, Map<String, List<String>> headers, Instant certificateExpires) {

  /** A response without transport details. */
  public Response(URI requested, URI finalUri, int status, byte[] body, String contentType, long elapsedMs,
                  boolean truncated) {
    this(requested, finalUri, status, body, contentType, elapsedMs, truncated, Map.of(), null);
  }

  /** The first value of a header, or null. */
  public String header(String name) {
    List<String> values = headers(name);
    return values.isEmpty() ? null : values.get(0);
  }

  /** Every value of a header. */
  public List<String> headers(String name) {
    return headers.getOrDefault(name.toLowerCase(Locale.ROOT), List.of());
  }

  public String text() {
    return new String(body, StandardCharsets.UTF_8);
  }

  public boolean ok() {
    return status >= 200 && status < 300;
  }
}
