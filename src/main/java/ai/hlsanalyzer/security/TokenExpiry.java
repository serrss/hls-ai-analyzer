package ai.hlsanalyzer.security;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the expiry time out of signed URLs: Akamai tokens (hdnts, hdnea, hdntl), CloudFront canned and
 * custom policies, AWS and Google signed URLs, plain {@code expires=} parameters, and JWTs.
 */
final class TokenExpiry {

  private static final Pattern EPOCH_PARAM =
      Pattern.compile("[?&;/~=](?:expires|expiry|exp)=(\\d{10}|\\d{13})(?!\\d)", Pattern.CASE_INSENSITIVE);
  private static final Pattern SIGNED_AT =
      Pattern.compile("[?&]X-(?:Amz|Goog)-Date=(\\d{8}T\\d{6}Z)", Pattern.CASE_INSENSITIVE);
  private static final Pattern VALID_FOR =
      Pattern.compile("[?&]X-(?:Amz|Goog)-Expires=(\\d{1,9})(?!\\d)", Pattern.CASE_INSENSITIVE);
  private static final Pattern POLICY = Pattern.compile("[?&]Policy=([A-Za-z0-9\\-_~]+)");
  private static final Pattern POLICY_EXPIRY = Pattern.compile(
      "\"DateLessThan\"\\s*:\\s*\\{\\s*\"AWS:EpochTime\"\\s*:\\s*(\\d{10})\\s*}");
  private static final Pattern JWT = Pattern.compile("(?<![A-Za-z0-9_.\\-])eyJ[A-Za-z0-9_\\-]+\\.(eyJ[A-Za-z0-9_\\-]+)\\.");
  private static final Pattern JWT_EXPIRY = Pattern.compile("\"exp\"\\s*:\\s*(\\d{10})(?!\\d)");
  private static final DateTimeFormatter BASIC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");

  private TokenExpiry() {}

  /** When access through {@code uri} ends, or empty when the URL doesn't say. */
  static Optional<Instant> of(String uri) {
    if (uri == null || uri.indexOf('=') < 0) {
      return Optional.empty();
    }
    String u = decode(uri);
    Matcher signedAt = SIGNED_AT.matcher(u);
    Matcher validFor = VALID_FOR.matcher(u);
    if (signedAt.find() && validFor.find()) {
      try {
        return Optional.of(LocalDateTime.parse(signedAt.group(1), BASIC).toInstant(ZoneOffset.UTC)
            .plusSeconds(Long.parseLong(validFor.group(1))));
      } catch (DateTimeException e) {
        return Optional.empty();
      }
    }
    Matcher policy = POLICY.matcher(u);
    if (policy.find()) {
      // CloudFront replaces the characters of Base64 that are special in URLs.
      return epoch(POLICY_EXPIRY, base64(policy.group(1).replace('-', '+').replace('_', '=').replace('~', '/')));
    }
    Matcher jwt = JWT.matcher(u);
    if (jwt.find()) {
      return epoch(JWT_EXPIRY, base64(jwt.group(1).replace('-', '+').replace('_', '/')));
    }
    return epoch(EPOCH_PARAM, u);
  }

  private static Optional<Instant> epoch(Pattern pattern, String text) {
    Matcher m = pattern.matcher(text);
    if (!m.find()) {
      return Optional.empty();
    }
    long n = Long.parseLong(m.group(1));
    return Optional.of(m.group(1).length() == 13 ? Instant.ofEpochMilli(n) : Instant.ofEpochSecond(n));
  }

  private static String base64(String s) {
    try {
      return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return "";
    }
  }

  private static String decode(String uri) {
    try {
      return URLDecoder.decode(uri.replace("+", "%2B"), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return uri;
    }
  }
}
