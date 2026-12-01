package ai.hlsanalyzer.fetch;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/**
 * A fetched resource.
 *
 * @param requested   the URI that was asked for
 * @param finalUri    the URI after redirects (use this as the base for relative URIs)
 * @param status      HTTP status (200 for local files)
 * @param body        response bytes (possibly truncated, see {@code truncated})
 * @param contentType Content-Type header, or null
 * @param elapsedMs   time to fetch
 * @param truncated   true when the body was cut at the size limit
 */
public record Response(URI requested, URI finalUri, int status, byte[] body, String contentType, long elapsedMs,
                       boolean truncated) {

  public String text() {
    return new String(body, StandardCharsets.UTF_8);
  }

  public boolean ok() {
    return status >= 200 && status < 300;
  }
}
