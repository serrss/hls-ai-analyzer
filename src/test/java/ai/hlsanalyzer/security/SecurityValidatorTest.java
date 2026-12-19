package ai.hlsanalyzer.security;

import static ai.hlsanalyzer.security.SecurityExamples.HTTP;
import static ai.hlsanalyzer.security.SecurityExamples.HTTPS;
import static ai.hlsanalyzer.security.SecurityExamples.NOW;
import static ai.hlsanalyzer.security.SecurityExamples.akamai;
import static ai.hlsanalyzer.security.SecurityExamples.check;
import static ai.hlsanalyzer.security.SecurityExamples.checkResponse;
import static ai.hlsanalyzer.security.SecurityExamples.fake;
import static ai.hlsanalyzer.security.SecurityExamples.parse;
import static ai.hlsanalyzer.security.SecurityExamples.response;
import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** When each check fires and, just as important, the near misses that must stay quiet. */
class SecurityValidatorTest {

  private static void assertClean(List<Finding> findings) {
    assertTrue(findings.isEmpty(), describe(findings));
  }

  private static void assertAbsent(List<Finding> findings, String code) {
    assertFalse(codes(findings).contains(code), describe(findings));
  }

  /** One grouped finding: {@code count} places, the first on {@code line}. */
  private static void assertGrouped(List<Finding> findings, String code, int count, int line) {
    Finding f = single(findings, code);
    assertTrue(f.message().startsWith(count + " "), f.message());
    assertEquals(line, f.line());
  }

  // ------------------------------------------------------------------ transport and hosts

  @Nested
  class Transport {

    @Test
    void httpsPlaylistWithRelativeUrisIsClean() {
      assertClean(check(HTTPS, "#EXT-X-MAP:URI=\"init.mp4\"", "#EXTINF:2,", "a.ts", "#EXTINF:2,", "/b.ts"));
    }

    @Test
    void publicPlaylistOverHttp() {
      Finding f = single(check(HTTP, "#EXTINF:2,", "a.ts"), "SEC_PLAYLIST_OVER_HTTP");
      assertEquals(HTTP, f.source());
      assertNull(f.line(), "about the whole playlist");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1:8080/a.m3u8", "http://localhost/a.m3u8", "http://[::1]/a.m3u8",
        "http://192.168.1.20/a.m3u8", "http://10.1.2.3/a.m3u8", "http://origin.internal/a.m3u8",
        "http://packager/a.m3u8", "file:///srv/a.m3u8"})
    void plainHttpIsFineInsideANetwork(String uri) {
      assertClean(check(uri, "#EXTINF:2,", "a.ts"));
    }

    @Test
    void playlistWithoutAUri() {
      assertClean(check(null, "#EXTINF:2,", "a.ts"));
      assertEquals("(input)", single(check(null, "#EXTINF:2,", "a.ts?api_key=" + fake(10)), "SEC_SECRET_IN_PLAYLIST")
          .source());
    }

    @Test
    void mixedContentIsGroupedWithCountAndFirstLine() {
      List<Finding> f = check(HTTPS, "#EXTINF:2,", "a.ts", "#EXT-X-MAP:URI=\"http://cdn.example.com/init.mp4\"",
          "#EXTINF:2,", "HTTP://cdn.example.com/b.ts", "#EXTINF:2,", "https://cdn.example.com/c.ts");
      assertGrouped(f, "SEC_MIXED_CONTENT", 2, 5);
      assertEquals(1, f.size(), describe(f));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"http://ads.example.com/a | SEC_MIXED_CONTENT", "https://10.0.0.5/a | SEC_PRIVATE_ADDRESS",
        "concat:https://ads.example.com/a | SEC_DANGEROUS_SCHEME", "https://viewer:pw@ads.example.com/a | SEC_PASSWORD_IN_URL",
        "https://ads.example.com/a?hdnts=exp=1700000000~acl=/*~hmac=ab | SEC_TOKEN_EXPIRED"})
    void adsAreCheckedLikeOtherUris(String uri, String code) {
      for (String name : List.of("X-ASSET-URI", "X-ASSET-LIST")) {
        List<Finding> f = check(HTTPS, "#EXTINF:2,", "a.ts", "#EXT-X-DATERANGE:ID=\"ad\",START-DATE=\"2026-01-01T00:00:04Z\","
            + "CLASS=\"com.apple.hls.interstitial\"," + name + "=\"" + uri + "\"");
        assertGrouped(f, code, 1, 5);
        assertEquals(1, f.size(), describe(f));
      }
    }

    @Test
    void anOrdinaryAdIsClean() {
      String ad = "#EXT-X-DATERANGE:ID=\"ad\",START-DATE=\"2026-01-01T00:00:04Z\",CLASS=\"com.apple.hls.interstitial\",";
      assertClean(check(HTTPS, ad + "X-ASSET-LIST=\"ads/list.json?id=1\"", ad + "X-ASSET-URI=\"https://ads.example.com/a.m3u8\"",
          ad + "X-RESUME-OFFSET=0", "#EXTINF:2,", "a.ts"));
    }

    @Test
    void httpUrisInAnHttpPlaylistAreNotMixedContent() {
      assertEquals(List.of("SEC_PLAYLIST_OVER_HTTP"), codes(check(HTTP, "#EXTINF:2,", "http://cdn.example.com/a.ts")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"a\",URI=\"http://cdn.example.com/a.m3u8\"",
        "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,URI=\"http://cdn.example.com/i.m3u8\"",
        "#EXT-X-SESSION-DATA:DATA-ID=\"com.example.t\",URI=\"http://cdn.example.com/d.json\"",
        "#EXT-X-CONTENT-STEERING:SERVER-URI=\"http://cdn.example.com/s.json\",PATHWAY-ID=\"a\"",
        "#EXT-X-STREAM-INF:BANDWIDTH=1\nhttp://cdn.example.com/v.m3u8",
        "#EXT-X-PART:DURATION=1,URI=\"http://cdn.example.com/p.mp4\"",
        "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"http://cdn.example.com/p.mp4\"",
        "#EXT-X-RENDITION-REPORT:URI=\"http://cdn.example.com/r.m3u8\""})
    void urisOfEveryTagAreChecked(String tag) {
      Playlist p = PlaylistParser.parse(lines("#EXTM3U", tag), URI.create(HTTPS));
      assertGrouped(SecurityValidator.playlist(p, NOW), "SEC_MIXED_CONTENT", 1, tag.contains("\n") ? 3 : 2);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {"file:///etc/hosts, SEC_DANGEROUS_SCHEME",
        "https://10.0.0.5/s.json, SEC_PRIVATE_ADDRESS", "https://steering.internal/s, SEC_PRIVATE_ADDRESS",
        "https://me:fake1@example.com/s, SEC_PASSWORD_IN_URL", "/s.json, null", "https://cdn.example.com/s.json, null",
        "'data:application/json,{}', null"})
    void theContentSteeringServerIsChecked(String uri, String code) {
      Playlist p = PlaylistParser.parse(lines("#EXTM3U", "#EXT-X-VERSION:7",
          "#EXT-X-CONTENT-STEERING:SERVER-URI=\"" + uri + "\""), URI.create(HTTPS));
      List<Finding> f = SecurityValidator.playlist(p, NOW);
      assertEquals(code == null ? List.of() : List.of(code), codes(f), describe(f));
      f.forEach(x -> assertEquals(3, x.line()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "localhost", "10.0.0.5", "172.20.0.1", "192.168.0.9", "169.254.169.254",
        "[::1]", "[fd00::1]", "db.internal", "nas.local", "packager"})
    void privateHostsInAPublicPlaylist(String host) {
      List<Finding> f = check(HTTPS, "#EXTINF:2,", "a.ts", "#EXTINF:2,", "https://" + host + "/b.ts", "#EXTINF:2,",
          "https://" + host + ":8443/c.ts");
      assertGrouped(f, "SEC_PRIVATE_ADDRESS", 2, 6);
      assertFalse(f.get(0).message().contains(host), f.get(0).message());
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "172.32.0.1", "cdn.example.com", "internal.example.com",
        "localhost.example.com"})
    void publicHostsAreNotPrivate(String host) {
      assertClean(check(HTTPS, "#EXTINF:2,", "https://" + host + "/a.ts"));
    }

    @Test
    void privateHostsInAnInternalPlaylistAreExpected() {
      assertClean(check("http://192.168.1.20/a.m3u8", "#EXTINF:2,", "http://192.168.1.21/a.ts"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"file:///etc/hosts", "FILE:///etc/hosts", "concat:a.ts|b.ts", "javascript:alert(1)",
        "subfile:,,start,0,end,9,,:a.ts", "tcp://example.com:80", "gopher://example.com/x", "crypto:a.ts"})
    void dangerousSchemes(String uri) {
      List<Finding> f = check(HTTPS, "#EXTINF:2,", "a.ts", "#EXTINF:2,", uri);
      assertGrouped(f, "SEC_DANGEROUS_SCHEME", 1, 6);
    }

    @Test
    void localPlaylistsAndOrdinaryNamesAreNotDangerous() {
      assertClean(check("file:///srv/a.m3u8", "#EXTINF:2,", "file:///srv/a.ts"));
      assertClean(check(HTTPS, "#EXTINF:2,", "file/a.ts", "#EXTINF:2,", "https://example.com/file:a.ts"));
      assertClean(check(HTTPS, "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"skd://id\",KEYFORMAT=\"com.example.drm\""));
    }
  }

  // ------------------------------------------------------------------ passwords and secrets

  @Nested
  class ExposedSecrets {

    @Test
    void userInfoIsGrouped() {
      assertGrouped(check(HTTPS, "#EXTINF:2,", "https://u:" + fake(9) + "@cdn.example.com/a.ts", "#EXTINF:2,",
          "https://u@cdn.example.com/b.ts"), "SEC_PASSWORD_IN_URL", 2, 4);
    }

    @Test
    void atSignOutsideTheAuthorityIsNotAPassword() {
      assertClean(check(HTTPS, "#EXTINF:2,", "https://cdn.example.com/u:p@a.ts", "#EXTINF:2,", "a.ts?mail=a@b"));
    }

    @Test
    void relativeUrisDoNotInheritThePasswordOfTheInputUrl() {
      // The password is in the URL the user typed, not in the playlist, so no viewer can read it there.
      List<Finding> f = check("https://u:" + fake(9) + "@example.com/live/index.m3u8", "#EXTINF:2,", "a.ts");
      assertAbsent(f, "SEC_PASSWORD_IN_URL");
    }

    /** Put together from pieces, so that scanners don't take this file for a leak. */
    static List<String> secrets() {
      return List.of("-----BEGIN " + "RSA PRIVATE " + "KEY-----", "-----BEGIN " + "PRIVATE " + "KEY-----",
          "AI" + "za" + fake(35), "gh" + "p_" + fake(36), "xo" + "xb-" + fake(10), "sk" + "_live_" + fake(16),
          "sk" + "-proj-" + fake(20), "a.ts?api_key=" + fake(8), "a.ts?x=1&CLIENT_SECRET=" + fake(8),
          "a.ts?password=" + fake(4));
    }

    @ParameterizedTest
    @MethodSource("secrets")
    void secretsAreReportedOnceAtTheirFirstLine(String secret) {
      List<Finding> f = check(HTTPS, "#EXTINF:2,", "a.ts", "# " + secret, "# " + secret);
      assertEquals(5, single(f, "SEC_SECRET_IN_PLAYLIST").line());
      assertEquals(1, f.size(), describe(f));
      assertFalse(f.get(0).message().contains(secret), f.get(0).message());
    }

    static List<String> harmless() {
      return List.of("-----BEGIN " + "CERTIFICATE-----", "-----BEGIN " + "PUBLIC KEY-----", "AI" + "za" + fake(34),
          "x" + "AI" + "za" + fake(35), "gh" + "p_" + fake(35), "sk" + "_test_" + fake(16), "sk" + "-" + fake(20),
          "a.ts?api_key=abc", "a.ts?my_password=" + fake(8), "a.ts?token=" + fake(30), "a.ts?secret=");
    }

    @ParameterizedTest
    @MethodSource("harmless")
    void lookalikesAndCdnTokensAreNotSecrets(String text) {
      assertClean(check(HTTPS, "#EXTINF:2,", "a.ts", "# " + text));
    }
  }

  // ------------------------------------------------------------------ tokens

  @Nested
  class Tokens {

    private List<Finding> segment(Instant expires) {
      return check(HTTPS, "#EXTINF:2,", "a.ts?" + akamai(expires));
    }

    @Test
    void fiveMinutesOfClockSkewAreTolerated() {
      assertClean(segment(NOW.minusSeconds(300)));
      assertEquals(List.of("SEC_TOKEN_EXPIRED"), codes(segment(NOW.minusSeconds(301))));
    }

    @Test
    void sevenDaysIsNotLongLived() {
      assertClean(segment(NOW.plus(Duration.ofDays(7))));
      assertEquals(List.of("SEC_TOKEN_LONG_LIVED"), codes(segment(NOW.plus(Duration.ofDays(7)).plusSeconds(1))));
    }

    @Test
    void expiredAndLongLivedAreGroupedSeparately() {
      String old = akamai(NOW.minus(Duration.ofHours(1)));
      String distant = akamai(NOW.plus(Duration.ofDays(365)));
      List<Finding> f = check(HTTPS, "#EXTINF:2,", "a.ts?" + akamai(NOW), "#EXTINF:2,", "b.ts?" + distant,
          "#EXTINF:2,", "c.ts?" + old, "#EXTINF:2,", "d.ts?" + old, "#EXTINF:2,", "e.ts");
      assertGrouped(f, "SEC_TOKEN_EXPIRED", 2, 8);
      assertGrouped(f, "SEC_TOKEN_LONG_LIVED", 1, 6);
      assertEquals(2, f.size(), describe(f));
    }

    @Test
    void theInputUrlsOwnTokenIsNotAProblemOfThePlaylist() {
      assertClean(check(HTTPS + "?" + akamai(NOW.minus(Duration.ofDays(1))), "#EXTINF:2,", "a.ts"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a.ts?token=eyJhbGciOi.eyJleHAiOj.", "a.ts?token=eyJ", "a.ts?Policy=eyJTdGF0", "a.ts?%zz=1",
        "a.ts?X-Amz-Date=2026&X-Amz-Expires=99", "a.ts?hdnts=exp=99999999999999999999", "a.ts?Expires="})
    void malformedTokensAreIgnored(String uri) {
      assertClean(assertDoesNotThrow(() -> check(HTTPS, "#EXTINF:2,", uri)));
    }

    @Test
    void expiredTokenThatStillWorks() {
      String expired = HTTPS + "?" + akamai(NOW.minusSeconds(301));
      assertEquals(List.of("SEC_TOKEN_NOT_ENFORCED"), codes(checkResponse(expired)));
      assertClean(SecurityValidator.response(response(expired, expired, 403, null), NOW));
      assertClean(checkResponse(HTTPS + "?" + akamai(NOW.minusSeconds(300))));
      assertClean(checkResponse(HTTPS));
    }
  }

  // ------------------------------------------------------------------ keys and encryption

  @Nested
  class Keys {

    private static final String IV = ",IV=0x00000000000000000000000000000001";

    private String key(String uri, String extra) {
      return "#EXT-X-KEY:METHOD=AES-128,URI=\"" + uri + "\"" + extra;
    }

    @Test
    void keysOverHttpAreGroupedAndNotMixedContent() {
      List<Finding> f = check(HTTPS, key("http://keys.example.com/1", ""), "#EXTINF:2,", "a.ts",
          key("http://keys.example.com/2", ",KEYFORMAT=\"identity\""), "#EXTINF:2,", "b.ts",
          key("https://keys.example.com/3", ""), "#EXTINF:2,", "c.ts");
      assertGrouped(f, "SEC_KEY_OVER_HTTP", 2, 3);
      assertEquals(1, f.size(), describe(f));
    }

    @Test
    void sessionKeysAndRelativeKeysCount() {
      assertGrouped(check(HTTPS, "#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"http://keys.example.com/1\""),
          "SEC_KEY_OVER_HTTP", 1, 3);
      assertGrouped(check(HTTP, key("k.bin", ""), "#EXTINF:2,", "a.ts"), "SEC_KEY_OVER_HTTP", 1, 3);
    }

    @Test
    void embeddedKey() {
      assertGrouped(check(HTTPS, key("DATA:text/plain;base64," + fake(22), ""), "#EXTINF:2,", "a.ts"),
          "SEC_KEY_IN_PLAYLIST", 1, 3);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "METHOD=SAMPLE-AES,URI=\"skd://asset-1\",KEYFORMAT=\"com.example.streamingkeydelivery\"",
        "METHOD=AES-128,URI=\"skd://asset-1\"",
        "METHOD=SAMPLE-AES-CTR,URI=\"data:text/plain;base64,AAAA\","
            + "KEYFORMAT=\"urn:uuid:00000000-0000-0000-0000-000000000000\"",
        "METHOD=SAMPLE-AES,URI=\"http://license.example.com/l\",KEYFORMAT=\"com.example.drm\"",
        "METHOD=AES-128,URI=\"http://10.0.0.5/k\",KEYFORMAT=\"com.example.drm\"",
        "METHOD=NONE"})
    void drmKeysAreNotClearKeys(String attributes) {
      List<Finding> f = check(HTTPS, "#EXT-X-KEY:" + attributes, "#EXTINF:2,", "a.ts");
      assertAbsent(f, "SEC_KEY_OVER_HTTP");
      assertAbsent(f, "SEC_KEY_IN_PLAYLIST");
    }

    @Test
    void keyOnAnInternalHostIsNotReportedAsPublicTraffic() {
      List<Finding> f = check("http://10.0.0.4/a.m3u8", key("http://10.0.0.5/k", ""), "#EXTINF:2,", "a.ts");
      assertClean(f);
    }

    @Test
    void partlyEncryptedPointsAtTheFirstClearSegment() {
      Finding f = single(check(HTTPS, key("k", ""), "#EXTINF:2,", "a.ts", "#EXT-X-KEY:METHOD=NONE", "#EXTINF:2,",
          "ad1.ts", "#EXTINF:2,", "ad2.ts"), "SEC_PARTLY_ENCRYPTED");
      assertTrue(f.message().startsWith("2 of 3 segments"), f.message());
      assertEquals(8, f.line());
    }

    @Test
    void fullyEncryptedFullyClearOrClearGapsAreFine() {
      assertClean(check(HTTPS, key("k", ""), "#EXTINF:2,", "a.ts", "#EXTINF:2,", "b.ts"));
      assertClean(check(HTTPS, "#EXT-X-KEY:METHOD=NONE", "#EXTINF:2,", "a.ts"));
      assertClean(check(HTTPS, "#EXT-X-GAP", "#EXTINF:2,", "gap.ts", key("k", ""), "#EXTINF:2,", "a.ts"));
    }

    @Test
    void reusedIv() {
      Finding f = single(check(HTTPS, key("k", IV), "#EXTINF:2,", "a.ts", "#EXTINF:2,", "b.ts", "#EXTINF:2,", "c.ts"),
          "SEC_KEY_IV_REUSED");
      assertTrue(f.message().startsWith("3 segments"), f.message());
      assertEquals(3, f.line());
    }

    @Test
    void sequenceNumberIvOrANewIvPerSegmentIsFine() {
      assertClean(check(HTTPS, key("k", ""), "#EXTINF:2,", "a.ts", "#EXTINF:2,", "b.ts"));
      assertClean(check(HTTPS, key("k", IV), "#EXTINF:2,", "a.ts", key("k", IV.replace("01", "02")), "#EXTINF:2,",
          "b.ts"));
    }

    @Test
    void reusedIvIsFoundWhenThePackagerRepeatsTheKeyTag() {
      // Same key and same IV for both segments: repeating the tag changes nothing.
      List<Finding> f = check(HTTPS, key("k", IV), "#EXTINF:2,", "a.ts", key("k", IV), "#EXTINF:2,", "b.ts");
      assertTrue(single(f, "SEC_KEY_IV_REUSED").message().startsWith("2 segments"), describe(f));
    }

    @Test
    void variantsPartlyEncrypted() {
      Playlist encrypted = parse(HTTPS, key("k", ""), "#EXTINF:2,", "a.ts");
      Playlist clear = parse(HTTPS, "#EXTINF:2,", "a.ts");
      Finding f = single(SecurityValidator.variants(List.of(encrypted, clear, clear), "master"),
          "SEC_VARIANTS_PARTLY_ENCRYPTED");
      assertTrue(f.message().startsWith("2 of 3 variants"), f.message());
      assertEquals("master", f.source());

      assertClean(SecurityValidator.variants(List.of(encrypted, encrypted), "master"));
      assertClean(SecurityValidator.variants(List.of(clear, clear), "master"));
      assertClean(SecurityValidator.variants(List.of(encrypted, parse(HTTPS)), "master"));
      assertClean(SecurityValidator.variants(List.of(), "master"));
    }
  }

  // ------------------------------------------------------------------ key responses

  @Nested
  class KeyResponses {

    @ParameterizedTest
    @CsvSource({"https://example.com/k.bin, true", "http://example.com/k.bin, true",
        "https://example.com/k.bin?token=x, false", "https://example.com/hdntl=x/k.bin, false",
        "https://example.com/eyJhbGci.eyJzdWIi.c2ln/k.bin, false", "https://example.com/eyJhbGci.k.iv.text.tag, false",
        "https://example.com/eyJ.key, true", "https://example.com/eyJkeys/v1.2/k.bin, true",
        "https://keys.internal/k.bin, false", "http://127.0.0.1/k.bin, false", "file:///srv/k.bin, false"})
    void publicKey(String uri, boolean reported) {
      List<Finding> f = SecurityValidator.key(response(uri, "cache-control", "no-store"));
      assertEquals(reported ? List.of("SEC_KEY_PUBLIC") : List.of(), codes(f));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"no-store | false", "No-Store, max-age=0 | false", "private | false",
        "no-cache | false", "public, max-age=60 | true", "max-age=0 | true", "'' | true"})
    void cacheableKey(String cacheControl, boolean reported) {
      List<Finding> f = SecurityValidator.key(response("https://example.com/k?t=1", "cache-control", cacheControl));
      assertEquals(reported ? List.of("SEC_KEY_CACHEABLE") : List.of(), codes(f));
    }

    @Test
    void missingCacheControlIsCacheableExceptOnInternalHosts() {
      assertEquals(List.of("SEC_KEY_CACHEABLE"), codes(SecurityValidator.key(response("https://example.com/k?t=1"))));
      assertClean(SecurityValidator.key(response("http://10.0.0.5/k")));
    }

    /** A key that came with the user's own login says nothing about what others get; its caching still matters. */
    @Test
    void aKeyFetchedWithOwnHeadersIsNotCalledPublic() {
      Response r = response("https://example.com/k.bin");
      assertEquals(List.of("SEC_KEY_PUBLIC", "SEC_KEY_CACHEABLE"), codes(SecurityValidator.key(r, false)));
      assertEquals(SecurityValidator.key(r), SecurityValidator.key(r, false));
      assertEquals(List.of("SEC_KEY_CACHEABLE"), codes(SecurityValidator.key(r, true)));
      assertClean(SecurityValidator.key(response("https://example.com/k.bin", "cache-control", "no-store"), true));
    }

    @Test
    void everyCacheControlHeaderLineCounts() {
      // Several lines of one header mean the same as one comma-separated line (RFC 9110 §5.3).
      assertClean(SecurityValidator.key(response("https://example.com/k?t=1", "cache-control", "max-age=0",
          "cache-control", "no-store")));
    }
  }

  // ------------------------------------------------------------------ responses

  @Nested
  class Responses {

    @Test
    void redirectFromHttpsToHttp() {
      Finding f = single(SecurityValidator.response(response(HTTPS, "http://cdn.example.com/a.m3u8", 200, null), NOW),
          "SEC_REDIRECT_TO_HTTP");
      assertEquals(HTTPS, f.source(), "the URL that was asked for");
      assertTrue(f.message().contains("cdn.example.com"), f.message());
    }

    @Test
    void otherRedirectsAreFine() {
      assertClean(SecurityValidator.response(response(HTTPS, "https://cdn.example.com/a.m3u8", 200, null), NOW));
      assertClean(SecurityValidator.response(response(HTTP, HTTPS, 200, null), NOW));
      assertClean(SecurityValidator.response(response(HTTP, HTTP, 200, null), NOW));
    }

    private List<Finding> certificate(Duration left) {
      return SecurityValidator.response(response(HTTPS, HTTPS, 200, NOW.plus(left)), NOW);
    }

    @Test
    void certificateWarnsBelowFourteenDays() {
      assertClean(certificate(Duration.ofDays(14)));
      Finding f = single(certificate(Duration.ofDays(14).minusSeconds(1)), "SEC_CERT_EXPIRES_SOON");
      assertTrue(f.message().contains("example.com expires on 2026-03-15 (in 13 day(s))"), f.message());
      assertTrue(single(certificate(Duration.ofDays(-2)), "SEC_CERT_EXPIRES_SOON").message().contains("in 0 day(s)"));
    }

    @ParameterizedTest
    @CsvSource({"*, true, true", "' * ', TRUE, true", "*, false, false", "https://example.com, true, false"})
    void corsWildcardWithCredentials(String origin, String credentials, boolean reported) {
      List<Finding> f = checkResponse(HTTPS, "access-control-allow-origin", origin,
          "access-control-allow-credentials", credentials);
      assertEquals(reported ? List.of("SEC_CORS_WILDCARD_CREDENTIALS") : List.of(), codes(f));
    }

    @Test
    void corsNeedsBothHeaders() {
      assertClean(checkResponse(HTTPS, "access-control-allow-origin", "*"));
      assertClean(checkResponse(HTTPS, "access-control-allow-credentials", "true"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "hdntl=V; Path=/ | Secure and HttpOnly", "hdntl=V; Secure | HttpOnly", "hdntl=V; HTTPONLY;Path=/ | Secure",
        "CloudFront-Signature=V; Path=/secure | Secure and HttpOnly", "Token=secure; httponly | Secure",
        "jwt=V;Max-Age=60; SECURE | HttpOnly"})
    void accessCookieWithoutFlags(String cookie, String missing) {
      Finding f = single(checkResponse(HTTPS, "set-cookie", cookie.replace("V", fake(20))), "SEC_COOKIE_NOT_PROTECTED");
      assertTrue(f.message().contains(" is set without " + missing + ","), f.message());
      assertFalse(f.message().contains(fake(20)), f.message());
    }

    @ParameterizedTest
    @ValueSource(strings = {"hdntl=x; Secure; HttpOnly", "CloudFront-Policy=x; path=/;httponly ; secure", "lang=en",
        "cloudfront-theme=dark", "", ";", "="})
    void protectedOrOrdinaryCookies(String cookie) {
      assertClean(checkResponse(HTTPS, "set-cookie", cookie));
    }

    @Test
    void ownHeadersSilenceOnlyTheTokenCheck() {
      Response r = response(HTTPS + "?" + akamai(NOW.minus(Duration.ofDays(1))), HTTP, 200, NOW.plus(Duration.ofDays(3)),
          "access-control-allow-origin", "*", "access-control-allow-credentials", "true", "set-cookie", "hdntl=x");
      List<Finding> without = SecurityValidator.response(r, NOW, false);
      assertEquals(List.of("SEC_REDIRECT_TO_HTTP", "SEC_CERT_EXPIRES_SOON", "SEC_CORS_WILDCARD_CREDENTIALS",
          "SEC_COOKIE_NOT_PROTECTED", "SEC_TOKEN_NOT_ENFORCED"), codes(without), describe(without));
      assertEquals(without, SecurityValidator.response(r, NOW));
      assertEquals(without.subList(0, 4), SecurityValidator.response(r, NOW, true));
    }

    @Test
    void everyCookieIsChecked() {
      List<Finding> f = checkResponse(HTTPS, "set-cookie", "lang=en", "set-cookie", "hdntl=x; Secure; HttpOnly",
          "set-cookie", "CloudFront-Policy=x", "set-cookie", "CloudFront-Signature=x");
      assertEquals(List.of("SEC_COOKIE_NOT_PROTECTED", "SEC_COOKIE_NOT_PROTECTED"), codes(f));
      assertTrue(f.get(0).message().contains("CloudFront-Policy"), f.get(0).message());
      assertTrue(f.get(1).message().contains("CloudFront-Signature"), f.get(1).message());
    }
  }
}
