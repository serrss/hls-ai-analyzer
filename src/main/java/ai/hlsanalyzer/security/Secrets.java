package ai.hlsanalyzer.security;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;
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
      "access_token", "accesstoken", "api_key", "api-key", "apikey", "auth_key", "auth_token", "authorization", "authtoken",
      "bcdn_token", "bearer", "client_secret", "hdnea", "hdntl", "hdnts", "hmac", "id_token", "jwt", "passwd", "password",
      "private_key", "pwd", "refresh_token", "secret", "sig", "signature", "token", "wmsauthsign", "wssecret",
      "x-amz-security-token", "x-amz-signature", "x-api-key", "x-goog-signature");

  /** Names that often hold a credential but are also used for harmless values. Hidden, never reported. */
  private static final Set<String> POSSIBLE_CREDENTIALS = Set.of(
      "auth", "awsaccesskeyid", "hash", "key", "key-pair-id", "md5", "pass", "policy", "session", "session_id", "sessionid",
      "sid", "sign", "ticket", "urlprefix", "verify", "x-amz-credential", "x-goog-credential");

  /** Endings of names that services make up themselves, such as {@code cdn_token}. Hidden, never reported. */
  private static final List<String> CREDENTIAL_ENDINGS =
      List.of("token", "signature", "password", "secret", "apikey", "api_key", "api-key");

  // The text comes from playlists nobody vouches for. Possessive quantifiers (++ and *+) keep every
  // pattern linear and free of recursion, so a long line can't hang or overflow the matcher.

  private static final String NAME = "([A-Za-z0-9_.\\-]{1,64})";
  /** Akamai tokens. Their ACL may contain slashes, so the value runs up to the end of the HMAC. */
  private static final Pattern AKAMAI = Pattern.compile(
      "(?<![A-Za-z0-9_\\-])(hdntl|hdnea|hdnts)=(?:(?!hmac=)[A-Za-z]{1,16}=[^~=\\s\"?#&;]*+~)*+hmac=[^/?#&;\\s\"<>]++",
      Pattern.CASE_INSENSITIVE);
  /** An HMAC that is left when the token around it has another form. */
  private static final Pattern HMAC = Pattern.compile("(?<=~)hmac=[^/?#&;\\s\"<>]++", Pattern.CASE_INSENSITIVE);
  /** {@code name=value} in a query string or fragment. A semicolon separates only when a name follows. */
  private static final Pattern QUERY_PARAM =
      Pattern.compile("(?<=[?&;#])" + NAME + "=((?:[^&;#\\s\"<>]++|;(?!" + NAME + "=))++)");
  /** {@code /name=value} as a path segment, where some CDNs put the token. */
  private static final Pattern PATH_PARAM = Pattern.compile("(?<=/)" + NAME + "=([^/?#\\s\"<>]++)");
  /** The same at the start of a relative URI: {@code name=value/} on its own line or after a quote. */
  private static final Pattern LEADING_PATH_PARAM =
      Pattern.compile("(?:(?<=[\\s\"])|^)" + NAME + "=([^/?#\\s\"<>]++)(?=/)", Pattern.MULTILINE);
  /** A parameter of a URL that is itself percent-encoded inside another URL. */
  private static final Pattern ENCODED_PARAM = Pattern.compile(
      "(?<=%3F|%26)" + NAME + "%3D((?:(?!%26|%23)[^&;#\\s\"<>])++)", Pattern.CASE_INSENSITIVE);
  private static final Pattern DEFINE_NAME_FIRST = Pattern.compile("NAME=\"" + NAME + "\",\\s*VALUE=\"[^\"]*\"");
  private static final Pattern DEFINE_VALUE_FIRST = Pattern.compile("VALUE=\"[^\"]*\",\\s*NAME=\"" + NAME + "\"");
  /** Up to the last @ before the path, because a careless password may contain one. */
  private static final Pattern USER_INFO = Pattern.compile("(?<=//)[^/?#\\s\"<>]+(?=@)");

  /** The same in a URL that is percent-encoded inside another URL. */
  private static final Pattern ENCODED_USER_INFO =
      Pattern.compile("(?<=%2F%2F)(?:(?!%2F|%3F|%23|%40)[^/?#&\\s\"<>])++(?=%40)", Pattern.CASE_INSENSITIVE);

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
      out = AKAMAI.matcher(out).replaceAll("$1=" + REDACTED);
      out = HMAC.matcher(out).replaceAll("hmac=" + REDACTED);
      out = hide(QUERY_PARAM, out, name -> name + "=" + REDACTED);
      out = hide(PATH_PARAM, out, name -> name + "=" + REDACTED);
      out = hide(LEADING_PATH_PARAM, out, name -> name + "=" + REDACTED);
      out = hide(DEFINE_NAME_FIRST, out, name -> "NAME=\"" + name + "\",VALUE=\"" + REDACTED + "\"");
      out = hide(DEFINE_VALUE_FIRST, out, name -> "VALUE=\"" + REDACTED + "\",NAME=\"" + name + "\"");
    }
    if (out.indexOf('%') >= 0) {
      out = hide(ENCODED_PARAM, out, name -> name + "%3D" + REDACTED);
      out = ENCODED_USER_INFO.matcher(out).replaceAll(REDACTED);
    }
    return out.contains("//") ? USER_INFO.matcher(out).replaceAll(REDACTED) : out;
  }

  private static boolean mayBeCredential(String name) {
    return CREDENTIALS.contains(name) || POSSIBLE_CREDENTIALS.contains(name)
        || CREDENTIAL_ENDINGS.stream().anyMatch(name::endsWith);
  }

  /** Replaces the matches whose first group names a possible credential. */
  private static String hide(Pattern pattern, String text, UnaryOperator<String> replacement) {
    return pattern.matcher(text).replaceAll(m -> Matcher.quoteReplacement(
        mayBeCredential(m.group(1).toLowerCase(Locale.ROOT)) ? replacement.apply(m.group(1)) : m.group()));
  }
}
