package ai.hlsanalyzer.security;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognizes credentials in URLs (CDN tokens, signatures, API keys, passwords) so they can be
 * reported by the security checks and kept out of AI prompts.
 */
public final class Secrets {

  /** What a hidden value is replaced with. */
  public static final String REDACTED = "REDACTED";

  /** Names that hold a signature, a token or a password in common CDNs, cloud stores and APIs (lower case). */
  private static final Set<String> CREDENTIALS = Set.of(
      "access_token", "accesstoken", "api_key", "api-key", "apikey", "auth_token", "authorization", "authtoken",
      "bearer", "client_secret", "hdnea", "hdntl", "hdnts", "hmac", "id_token", "jwt", "passwd", "password",
      "private_key", "pwd", "refresh_token", "secret", "sig", "signature", "token", "wmsauthsign",
      "x-amz-security-token", "x-amz-signature", "x-api-key", "x-goog-signature");

  /** Names that often hold a credential but are also used for harmless values. Hidden, never reported. */
  private static final Set<String> POSSIBLE_CREDENTIALS = Set.of(
      "auth", "awsaccesskeyid", "hash", "key", "key-pair-id", "pass", "policy", "session", "session_id", "sessionid",
      "sid", "sign", "ticket", "urlprefix", "x-amz-credential", "x-goog-credential");

  private static final String NAME = "([A-Za-z0-9_.\\-]{1,64})";
  /** {@code name=value} in a query string. */
  private static final Pattern QUERY_PARAM = Pattern.compile("(?<=[?&;])" + NAME + "=([^&;#\\s\"'<>,]+)");
  /** {@code /name=value/} as a path segment, where some CDNs put the token. */
  private static final Pattern PATH_PARAM = Pattern.compile("(?<=/)" + NAME + "=([^/?#\\s\"'<>,]+)");
  private static final Pattern USER_INFO = Pattern.compile("(?<=[a-zA-Z]://)[^/?#\\s\"'<>@]+(?=@)");

  private Secrets() {}

  /** True when a URL parameter with this name holds a credential. */
  public static boolean isCredential(String name) {
    return name != null && CREDENTIALS.contains(name.toLowerCase(Locale.ROOT));
  }

  /** Replaces credentials in every URL found in {@code text}; everything else is returned unchanged. */
  public static String redact(String text) {
    if (text == null || text.isEmpty()) {
      return text;
    }
    String out = text;
    if (out.indexOf('=') >= 0) {
      out = hideValues(PATH_PARAM, hideValues(QUERY_PARAM, out));
    }
    return out.contains("://") ? USER_INFO.matcher(out).replaceAll(REDACTED) : out;
  }

  private static String hideValues(Pattern pattern, String text) {
    return pattern.matcher(text).replaceAll(m -> Matcher.quoteReplacement(
        isCredential(m.group(1)) || POSSIBLE_CREDENTIALS.contains(m.group(1).toLowerCase(Locale.ROOT))
            ? m.group(1) + "=" + REDACTED : m.group()));
  }
}
