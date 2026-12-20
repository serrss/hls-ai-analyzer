package ai.hlsanalyzer.security;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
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
      "sid", "sign", "st", "ticket", "urlprefix", "verify", "x-amz-credential", "x-goog-credential");

  /** Endings of names that services make up themselves, such as {@code cdn_token}. Hidden, never reported. */
  private static final List<String> CREDENTIAL_ENDINGS =
      List.of("token", "tokenhash", "signature", "password", "passphrase", "secret", "apikey", "_key", "-key",
          "secretkey", "accesskey", "privatekey", "key_id", "keyid");

  // The text comes from playlists nobody vouches for. Possessive quantifiers (++ and *+) keep every
  // pattern linear and free of recursion, so a long line can't hang or overflow the matcher.

  private static final String NAME = "([A-Za-z0-9_.\\-]{1,64})";
  /** A percent sign, or one that was percent-encoded again, once for each URL it is inside of. */
  private static final String PERCENT = "%(?:25){0,3}";
  /** What web frameworks append to a name: {@code token[]}, {@code auth[user][token]}, also percent-encoded. */
  private static final String IN_BRACKETS = "((?:(?:\\[|" + PERCENT + "5[Bb])[A-Za-z0-9_.\\-]*+(?:\\]|" + PERCENT
      + "5[Dd]))*+)";
  private static final Pattern BRACKET = Pattern.compile("\\[|\\]|" + PERCENT + "5[BbDd]");
  /** Akamai tokens. Their ACL may contain slashes, so the value runs up to the end of the HMAC. */
  private static final Pattern AKAMAI = Pattern.compile(
      "(?<![A-Za-z0-9_\\-])(hdntl|hdnea|hdnts)=(?:(?!hmac=)[A-Za-z]{1,16}=[^~=\\s\"?#&;]*+~)*+hmac=[^/?#&;\\s\"<>]++",
      Pattern.CASE_INSENSITIVE);
  /** An HMAC that is left when the token around it has another form. */
  private static final Pattern HMAC = Pattern.compile("(?<=~)hmac=[^/?#&;\\s\"<>]++", Pattern.CASE_INSENSITIVE);
  /** The name of a parameter in a query string or fragment, also in the query of a URL that is itself a value. */
  private static final Pattern QUERY_NAME = Pattern.compile("(?<=[?&;#])" + NAME + IN_BRACKETS + "=");
  /** Its value. A semicolon separates only when a name follows. */
  private static final Pattern QUERY_VALUE = Pattern.compile("(?:[^&;#\\s\"<>]++|;(?!" + NAME + "=))++");
  /** {@code /name=value} as a path segment, where some CDNs put the token. */
  private static final Pattern PATH_PARAM = Pattern.compile("(?<=/)" + NAME + "=([^/?#\\s\"<>]++)");
  /** The same at the start of a relative URI: {@code name=value/} on its own line or after a quote. */
  private static final Pattern LEADING_PATH_PARAM =
      Pattern.compile("(?:(?<=[\\s\"])|^)" + NAME + "=([^/?#\\s\"<>]++)(?=/)", Pattern.MULTILINE);
  /** A parameter of a URL that is itself percent-encoded inside another URL. It ends at its own level of encoding. */
  private static final Pattern ENCODED_PARAM = Pattern.compile("(?<=" + PERCENT + "(?:3F|26))" + NAME
      + IN_BRACKETS + "(%((?:25){0,3})3D)(?:(?!%\\4(?:26|23))[^&;#\\s\"<>])++", Pattern.CASE_INSENSITIVE);
  private static final Pattern DEFINE_NAME_FIRST = Pattern.compile("NAME=\"" + NAME + "\",\\s*VALUE=\"[^\"]*\"");
  private static final Pattern DEFINE_VALUE_FIRST = Pattern.compile("VALUE=\"[^\"]*\",\\s*NAME=\"" + NAME + "\"");
  /** Up to the last @ before the path, because a careless password may contain one. */
  private static final Pattern USER_INFO = Pattern.compile("(?<=//)[^/?#\\s\"<>]+(?=@)");

  /** The same in a URL that is percent-encoded inside another URL. */
  private static final Pattern ENCODED_USER_INFO =
      Pattern.compile("(?<=" + PERCENT + "2F" + PERCENT + "2F)(?:(?!" + PERCENT + "(?:2F|3F|23|40))[^/?#&\\s\"<>])++(?="
          + PERCENT + "40)", Pattern.CASE_INSENSITIVE);

  /**
   * A signed or encrypted JSON Web Token. Some CDNs put it in the path, where it has no name. What stands
   * before it ({@code %2F}, {@code v-}) is matched too, because only the start of a word is a starting point:
   * with one at every {@code eyJ}, a line of them would take quadratic time.
   */
  private static final Pattern JWT = Pattern.compile(
      "(?<![A-Za-z0-9_\\-])(?>([A-Za-z0-9_\\-]*?)eyJ)[A-Za-z0-9_\\-]++(?:\\.eyJ[A-Za-z0-9_\\-]++\\.[A-Za-z0-9_\\-]*+|(?:\\.[A-Za-z0-9_\\-]*+){4})");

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
    String out = text.contains("eyJ") ? JWT.matcher(text).replaceAll("$1" + REDACTED) : text;
    if (out.indexOf('=') >= 0) {
      out = AKAMAI.matcher(out).replaceAll("$1=" + REDACTED);
      out = HMAC.matcher(out).replaceAll("hmac=" + REDACTED);
      out = hideQueryValues(out);
      out = hide(PATH_PARAM, out, name -> name + "=" + REDACTED);
      out = hide(LEADING_PATH_PARAM, out, name -> name + "=" + REDACTED);
      out = hide(DEFINE_NAME_FIRST, out, name -> "NAME=\"" + name + "\",VALUE=\"" + REDACTED + "\"");
      out = hide(DEFINE_VALUE_FIRST, out, name -> "VALUE=\"" + REDACTED + "\",NAME=\"" + name + "\"");
    }
    if (out.indexOf('%') >= 0) {
      out = replaceEach(ENCODED_PARAM, out, m -> anyMayBeCredential(m.group(1), m.group(2))
          ? m.group(1) + m.group(2) + m.group(3) + REDACTED : m.group());
      out = ENCODED_USER_INFO.matcher(out).replaceAll(REDACTED);
    }
    return out.contains("//") ? USER_INFO.matcher(out).replaceAll(REDACTED) : out;
  }

  private static String hideQueryValues(String text) {
    Matcher name = QUERY_NAME.matcher(text);
    Matcher value = QUERY_VALUE.matcher(text);
    StringBuilder out = new StringBuilder();
    int done = 0;
    while (name.find()) {
      // Inside a hidden value, anything that looks like a parameter is part of the credential.
      if (name.start() >= done && anyMayBeCredential(name.group(1), name.group(2))
          && value.region(name.end(), text.length()).lookingAt()) {
        out.append(text, done, name.end()).append(REDACTED);
        done = value.end();
      }
    }
    return done == 0 ? text : out.append(text, done, text.length()).toString();
  }

  private static boolean anyMayBeCredential(String name, String inBrackets) {
    return mayBeCredential(name) || (!inBrackets.isEmpty()
        && Arrays.stream(BRACKET.split(inBrackets)).anyMatch(Secrets::mayBeCredential));
  }

  private static boolean mayBeCredential(String anyCase) {
    String name = anyCase.toLowerCase(Locale.ROOT);
    return CREDENTIALS.contains(name) || POSSIBLE_CREDENTIALS.contains(name)
        || CREDENTIAL_ENDINGS.stream().anyMatch(name::endsWith);
  }

  /** Replaces the matches whose first group names a possible credential. */
  private static String hide(Pattern pattern, String text, UnaryOperator<String> replacement) {
    return replaceEach(pattern, text, m -> mayBeCredential(m.group(1)) ? replacement.apply(m.group(1)) : m.group());
  }

  private static String replaceEach(Pattern pattern, String text, Function<Matcher, String> replacement) {
    Matcher m = pattern.matcher(text);
    StringBuilder out = new StringBuilder();
    int done = 0;
    while (m.find()) {
      out.append(text, done, m.start()).append(replacement.apply(m));
      done = m.end();
    }
    return done == 0 ? text : out.append(text, done, text.length()).toString();
  }
}
