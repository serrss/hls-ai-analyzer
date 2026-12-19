package ai.hlsanalyzer.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class TokenExpiryTest {

  private static final Instant AT = Instant.parse("2026-03-01T12:00:00Z");
  private static final long EPOCH = AT.getEpochSecond();
  private static final String U = "https://example.com/live/a.m3u8";

  private static String base64Url(String s) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
  }

  private static String jwt(String claims) {
    return base64Url("{\"alg\":\"none\"}") + "." + base64Url(claims) + "." + SecurityExamples.fake(20);
  }

  /** A CloudFront custom policy, whose Base64 uses {@code - _ ~} for {@code + = /}. */
  private static String policy(String condition) {
    String json = "{\"Statement\":[{\"Resource\":\"https://example.com/?????>>>>>\",\"Condition\":{" + condition
        + "}}]}";
    while (json.getBytes(StandardCharsets.UTF_8).length % 3 == 0) {
      json += " ";
    }
    return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8))
        .replace('+', '-').replace('=', '_').replace('/', '~');
  }

  static List<String> signedUrls() {
    String sig = SecurityExamples.fake(32);
    return List.of(
        U + "?hdnts=exp=" + EPOCH + "~acl=/*~hmac=" + sig,
        U + "?hdnts=st=1700000000~exp=" + EPOCH + "~acl=/*~hmac=" + sig,
        U + "?hdnea=exp%3D" + EPOCH + "%7Eacl%3D%2F%2A%7Ehmac%3D" + sig,
        "https://example.com/hdntl=exp=" + EPOCH + "~acl=%2f*~hmac=" + sig + "/a.m3u8",
        U + "?Expires=" + EPOCH + "&Signature=" + sig + "&Key-Pair-Id=K1",
        U + "?x=1&expires=" + EPOCH + "000",
        U + "?Policy=" + policy("\"DateLessThan\":{\"AWS:EpochTime\":" + EPOCH + "}") + "&Signature=" + sig,
        U + "?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Date=20260301T110000Z&X-Amz-Expires=3600&X-Amz-Signature=" + sig,
        U + "?X-Goog-Expires=3600&X-Goog-Date=20260301T110000Z&X-Goog-Signature=" + sig,
        U + "?token=" + jwt("{\"sub\":\"viewer\",\"exp\":" + EPOCH + "}"),
        "a.ts?exp=" + EPOCH);
  }

  @ParameterizedTest
  @MethodSource("signedUrls")
  void readsTheExpiry(String url) {
    assertEquals(Optional.of(AT), TokenExpiry.of(url));
  }

  @Test
  void policyFixtureUsesEveryReplacedCharacter() {
    String p = policy("\"DateLessThan\":{\"AWS:EpochTime\":" + EPOCH + "}");
    assertTrue(p.contains("-") && p.contains("_") && p.contains("~"), p);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "a.ts", "a.ts?x=1", "a.ts?exp=", "a.ts?exp=soon", "a.ts?exp=177236640",
      "a.ts?exp=17723664001", "a.ts?experience=1772366400", "a.ts?X-Amz-Expires=3600",
      "a.ts?X-Amz-Expires=1772366400", "a.ts?X-Amz-Date=20260301T110000Z", "a.ts?%zz=1",
      "a.ts?X-Amz-Date=20261399T990000Z&X-Amz-Expires=3600", "a.ts?Policy=A", "a.ts?Policy=____", "a.ts?Policy=e30_",
      "a.ts?token=eyJ.eyJ.x", "a.ts?token=eyJh.eyJhA.x"})
  void unknownOrMalformedMeansNoExpiry(String url) {
    assertEquals(Optional.empty(), TokenExpiry.of(url));
  }

  @Test
  void jwtOrPolicyWithoutAnExpiryIsEmpty() {
    assertEquals(Optional.empty(), TokenExpiry.of(U + "?token=" + jwt("{\"sub\":\"viewer\"}")));
    assertEquals(Optional.empty(), TokenExpiry.of(U + "?Policy=" + policy("\"DateGreaterThan\":{\"AWS:EpochTime\":"
        + EPOCH + "}")), "a start time is not an expiry");
  }

  @ParameterizedTest
  @MethodSource("signedUrls")
  void truncatedOrCorruptedTokensNeverThrow(String url) {
    for (int i = 0; i <= url.length(); i++) {
      String cut = url.substring(0, i);
      assertDoesNotThrow(() -> TokenExpiry.of(cut), cut);
      for (String junk : List.of("%", "=", "\u0000", "\uD800", "é")) {
        String corrupted = cut + junk + url.substring(Math.min(i + 1, url.length()));
        assertDoesNotThrow(() -> TokenExpiry.of(corrupted), corrupted);
      }
    }
  }
}
