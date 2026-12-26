package ai.hlsanalyzer.fetch;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * How a server answers a web page on another site. The browser gives the content to the page only when the server allows it
 * (CORS, in the Fetch standard).
 *
 * @param uri     the last address of a chain of redirects: the one with the content, or the one that didn't allow it
 * @param status  HTTP status, or 0 when a browser wouldn't even ask
 * @param sent    the {@code Origin} of the request: that of the page, "null" after a redirect to a third site, or null without one
 * @param allowed each {@code Access-Control-Allow-Origin} in the answer
 * @param varies  whether the answer says that it depends on the page, with {@code Vary: Origin}
 * @param mixed   whether the page is encrypted and the address isn't, which browsers block
 */
public record CrossOrigin(URI uri, int status, String sent, List<String> allowed, boolean varies, boolean mixed) {

  /** Whether the page gets the answer. */
  public boolean allows() {
    if (mixed) {
      return false;
    }
    // With two headers, a browser reads "*, *", which allows nobody.
    return originOf(uri).equals(sent) || allowed.size() == 1 && (allowed.get(0).equals("*") || allowed.get(0).equals(sent));
  }

  /** Whether it is an answer with the content. */
  public boolean ok() {
    return status >= 200 && status < 300;
  }

  /** Such as {@code https://www.example.com}, with the port when it isn't the usual one. */
  public static String originOf(URI uri) {
    String scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
    int port = uri.getPort();
    boolean usual = port < 0 || port == (scheme.equals("https") ? 443 : 80);
    return scheme + "://" + String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT) + (usual ? "" : ":" + port);
  }

  /**
   * The origin of a page.
   *
   * @throws IllegalArgumentException when it isn't the address of a web page
   */
  public static String ofPage(String address) {
    URI uri = URI.create(address.strip());
    if (!isHttp(uri) || uri.getHost() == null) {
      throw new IllegalArgumentException("not the address of a web page");
    }
    return originOf(uri);
  }

  public static boolean isHttp(URI uri) {
    return uri.getScheme() != null && uri.getScheme().toLowerCase(Locale.ROOT).matches("https?");
  }

  /** Encrypted pages can't load plain http, except from the same computer. */
  static boolean isMixed(String origin, URI uri) {
    String host = String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT);
    boolean local = host.equals("localhost") || host.endsWith(".localhost") || host.matches("127(?:\\.\\d{1,3}){3}") || host.equals("[::1]");
    return origin.startsWith("https://") && "http".equalsIgnoreCase(uri.getScheme()) && !local;
  }

  /** Whether one of these {@code Vary} headers names {@code Origin}, or everything. */
  static boolean varies(List<String> vary) {
    return vary.stream().flatMap(v -> Arrays.stream(v.split(","))).map(String::strip).anyMatch(v -> v.equals("*") || v.equalsIgnoreCase("Origin"));
  }
}
