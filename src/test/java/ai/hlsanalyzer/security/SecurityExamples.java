package ai.hlsanalyzer.security;

import static ai.hlsanalyzer.testutil.Fixtures.lines;

import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builders for security check inputs, and one input per {@code SEC_} code that triggers it. Every
 * credential is fake and contains {@link #MARKER}, so tests can search output for it.
 */
final class SecurityExamples {

  static final Instant NOW = Instant.parse("2026-03-01T12:00:00Z");
  static final String HTTPS = "https://example.com/live/index.m3u8";
  static final String HTTP = "http://example.com/live/index.m3u8";
  static final String MARKER = "Fake0";

  private SecurityExamples() {}

  /** A made-up secret of {@code n} letters and digits that starts with {@link #MARKER}. */
  static String fake(int n) {
    return (MARKER + "Value1").repeat(n / 11 + 1).substring(0, n);
  }

  /** Parses a media playlist; {@code body} starts on line 3. */
  static Playlist parse(String uri, String... body) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-TARGETDURATION:2"));
    l.addAll(List.of(body));
    return PlaylistParser.parse(lines(l.toArray(String[]::new)), uri == null ? null : URI.create(uri));
  }

  static List<Finding> check(String uri, String... body) {
    return SecurityValidator.playlist(parse(uri, body), NOW);
  }

  /** {@code name, value, name, value...}; a repeated name gets several values. */
  static Response response(String requested, String finalUri, int status, Instant certificateExpires,
                           String... headers) {
    Map<String, List<String>> h = new LinkedHashMap<>();
    for (int i = 0; i < headers.length; i += 2) {
      h.computeIfAbsent(headers[i], k -> new ArrayList<>()).add(headers[i + 1]);
    }
    return new Response(URI.create(requested), URI.create(finalUri), status, new byte[16], null, 1, false, h,
        certificateExpires);
  }

  static Response response(String uri, String... headers) {
    return response(uri, uri, 200, null, headers);
  }

  static List<Finding> checkResponse(String uri, String... headers) {
    return SecurityValidator.response(response(uri, headers), NOW);
  }

  static String akamai(Instant expires) {
    return "hdnts=exp=" + expires.getEpochSecond() + "~acl=/*~hmac=" + fake(32);
  }

  /** What each code's example reports (other codes may be reported with it). */
  static Map<String, List<Finding>> all() {
    String key = "#EXT-X-KEY:METHOD=AES-128,URI=";
    Map<String, List<Finding>> m = new LinkedHashMap<>();
    m.put("SEC_PLAYLIST_OVER_HTTP", check(HTTP + "?token=" + fake(20), "#EXTINF:2,", "a.ts"));
    m.put("SEC_MIXED_CONTENT", check(HTTPS, "#EXTINF:2,", "http://cdn.example.com/a.ts?token=" + fake(20)));
    m.put("SEC_PRIVATE_ADDRESS", check(HTTPS, "#EXTINF:2,", "https://10.0.0.5/a.ts?token=" + fake(20)));
    m.put("SEC_DANGEROUS_SCHEME", check(HTTPS, "#EXTINF:2,", "file:///srv/" + fake(20)));
    m.put("SEC_PASSWORD_IN_URL", check(HTTPS, "#EXTINF:2,", "https://user:" + fake(12) + "@cdn.example.com/a.ts"));
    m.put("SEC_SECRET_IN_PLAYLIST", check(HTTPS, "#EXTINF:2,", "a.ts?api_key=" + fake(20)));
    m.put("SEC_TOKEN_EXPIRED", check(HTTPS, "#EXTINF:2,", "a.ts?" + akamai(NOW.minus(Duration.ofDays(1)))));
    m.put("SEC_TOKEN_LONG_LIVED", check(HTTPS, "#EXTINF:2,", "a.ts?" + akamai(NOW.plus(Duration.ofDays(30)))));
    m.put("SEC_KEY_OVER_HTTP", check(HTTPS, key + "\"http://keys.example.com/k?token=" + fake(20) + "\"",
        "#EXTINF:2,", "a.ts"));
    m.put("SEC_KEY_IN_PLAYLIST", check(HTTPS, key + "\"data:text/plain;base64," + fake(22) + "==\"", "#EXTINF:2,",
        "a.ts"));
    m.put("SEC_PARTLY_ENCRYPTED", check(HTTPS, "#EXTINF:2,", "ad.ts", key + "\"k?token=" + fake(20) + "\"",
        "#EXTINF:2,", "a.ts"));
    m.put("SEC_KEY_IV_REUSED", check(HTTPS, key + "\"k?token=" + fake(20) + "\",IV=0x" + "0".repeat(31) + "1",
        "#EXTINF:2,", "a.ts", "#EXTINF:2,", "b.ts"));

    m.put("SEC_REDIRECT_TO_HTTP", SecurityValidator.response(response(HTTPS + "?token=" + fake(20),
        HTTP + "?token=" + fake(20), 200, null), NOW));
    m.put("SEC_CERT_EXPIRES_SOON", SecurityValidator.response(response(HTTPS, HTTPS, 200,
        NOW.plus(Duration.ofDays(3))), NOW));
    m.put("SEC_CORS_WILDCARD_CREDENTIALS", checkResponse(HTTPS, "access-control-allow-origin", "*",
        "access-control-allow-credentials", "true"));
    m.put("SEC_COOKIE_NOT_PROTECTED", checkResponse(HTTPS, "set-cookie", "hdntl=" + fake(30) + "; Path=/"));
    m.put("SEC_TOKEN_NOT_ENFORCED", checkResponse(HTTPS + "?" + akamai(NOW.minus(Duration.ofDays(1)))));
    m.put("SEC_KEY_PUBLIC", SecurityValidator.key(response("https://example.com/" + fake(16) + ".key",
        "cache-control", "no-store")));
    m.put("SEC_KEY_CACHEABLE", SecurityValidator.key(response("https://example.com/k?token=" + fake(16))));
    m.put("SEC_VARIANTS_PARTLY_ENCRYPTED", SecurityValidator.variants(List.of(
        parse(HTTPS, key + "\"k?token=" + fake(20) + "\"", "#EXTINF:2,", "a.ts"),
        parse(HTTPS, "#EXTINF:2,", "a.ts")), HTTPS));
    return m;
  }
}
