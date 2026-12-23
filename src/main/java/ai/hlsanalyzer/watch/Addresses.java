package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.security.Secrets;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Whether two addresses are the same file. A CDN that signs addresses writes a new signature and a later end into them every
 * hour, or into each answer, and that doesn't change what players get.
 */
final class Addresses {

  /** When a signature starts, ends or was made. Only looked for in addresses that have one. */
  private static final Pattern TIME = Pattern.compile("(?:.*(?:expir|valid|date|time|nonce).*|exp|e|ts|t|iat|nbf|start|end)",
      Pattern.CASE_INSENSITIVE);

  private Addresses() {}

  static boolean same(String a, String b) {
    return a.equals(b) || unsigned(a).equals(unsigned(b));
  }

  /** The address without its signature and what belongs to it. */
  static String unsigned(String uri) {
    String hidden = Secrets.redact(uri);
    int query = hidden.indexOf('?');
    if (hidden.equals(uri) || query < 0) {
      return hidden;
    }
    String rest = Arrays.stream(hidden.substring(query + 1).split("&"))
        .filter(p -> !p.endsWith("=" + Secrets.REDACTED) && !TIME.matcher(p.split("=", 2)[0]).matches())
        .collect(Collectors.joining("&"));
    return hidden.substring(0, query) + (rest.isEmpty() ? "" : "?" + rest);
  }
}
