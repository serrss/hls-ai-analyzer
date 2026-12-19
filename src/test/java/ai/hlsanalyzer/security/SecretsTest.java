package ai.hlsanalyzer.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** All credentials are made up. */
class SecretsTest {

  @Nested
  class Redacted {

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "https://h.example.com/a.m3u8?token=abc | https://h.example.com/a.m3u8?token=REDACTED",
        "https://h.example.com/a?q=1&TOKEN=abc&b=2#f | https://h.example.com/a?q=1&TOKEN=REDACTED&b=2#f",
        "https://h.example.com/a?Policy=P_&Signature=S~&Key-Pair-Id=K | "
            + "https://h.example.com/a?Policy=REDACTED&Signature=REDACTED&Key-Pair-Id=REDACTED",
        "https://h.example.com/a?X-Amz-Date=1&X-Amz-Signature=ab | "
            + "https://h.example.com/a?X-Amz-Date=1&X-Amz-Signature=REDACTED",
        "https://h.example.com/a?sv=1&sig=a%2Bb%3D | https://h.example.com/a?sv=1&sig=REDACTED",
        "https://h.example.com/a?token=YWJj==&x=1 | https://h.example.com/a?token=REDACTED&x=1",
        "https://h.example.com/a?hdnts=exp=1~acl=/*~hmac=ab&x=1 | https://h.example.com/a?hdnts=REDACTED&x=1",
        "https://h.example.com/a?x=1&amp;token=abc | https://h.example.com/a?x=1&amp;token=REDACTED",
        "seg1.ts?token=abc | seg1.ts?token=REDACTED"})
    void queryTokens(String text, String expected) {
      assertEquals(expected, Secrets.redact(text));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "https://h.example.com/hdntl=exp=1~acl=%2f*~hmac=ab/v/a.m3u8 | https://h.example.com/hdntl=REDACTED/v/a.m3u8",
        "/live/token=abc/a.m3u8?x=1 | /live/token=REDACTED/a.m3u8?x=1",
        "https://h.example.com/v/sig=abc | https://h.example.com/v/sig=REDACTED"})
    void pathTokens(String text, String expected) {
      assertEquals(expected, Secrets.redact(text));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "https://user:pass@h.example.com/a | https://REDACTED@h.example.com/a",
        "https://onlytoken@h.example.com | https://REDACTED@h.example.com",
        "http://u:p%40ss@127.0.0.1:8080/a?token=abc | http://REDACTED@127.0.0.1:8080/a?token=REDACTED"})
    void userInfo(String text, String expected) {
      assertEquals(expected, Secrets.redact(text));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "https://h.example.com/a?auth_key=1-0-0-ab | https://h.example.com/a?auth_key=REDACTED",
        "https://h.example.com/a?md5=ab&expires=1 | https://h.example.com/a?md5=REDACTED&expires=1",
        "https://h.example.com/a?wsSecret=ab&wsTime=1 | https://h.example.com/a?wsSecret=REDACTED&wsTime=1",
        "https://h.example.com/bcdn_token=ab/a.m3u8 | https://h.example.com/bcdn_token=REDACTED/a.m3u8",
        "https://h.example.com/a?verify=1-ab | https://h.example.com/a?verify=REDACTED"})
    void namesUsedByOtherCdns(String text, String expected) {
      assertEquals(expected, Secrets.redact(text));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "https://h.example.com/a#access_token=ab&x=1 | https://h.example.com/a#access_token=REDACTED&x=1",
        "https://h.example.com/a?token=ab;cd;x=1 | https://h.example.com/a?token=REDACTED;x=1",
        "//user:pass@h.example.com/a | //REDACTED@h.example.com/a",
        "https://user:p@ss@h.example.com/a | https://REDACTED@h.example.com/a",
        "https://h.example.com/p?url=https%3A%2F%2Fo.example.com%2Fa%3Ftoken%3Dab%26x%3D1 | "
            + "https://h.example.com/p?url=https%3A%2F%2Fo.example.com%2Fa%3Ftoken%3DREDACTED%26x%3D1"})
    void unusualPlaces(String text, String expected) {
      assertEquals(expected, Secrets.redact(text));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "https://h.example.com/a?token[]=ab&x=1 | https://h.example.com/a?token[]=REDACTED&x=1",
        "https://h.example.com/a?token%5B0%5D=ab&x=1 | https://h.example.com/a?token%5B0%5D=REDACTED&x=1",
        "https://h.example.com/a?p[token]=ab&p[x]=1 | https://h.example.com/a?p[token]=REDACTED&p[x]=1",
        "https://h.example.com/a?access_key_id=ab&x=1 | https://h.example.com/a?access_key_id=REDACTED&x=1",
        "https://h.example.com/a?st=ab_c&e=1 | https://h.example.com/a?st=REDACTED&e=1"})
    void namesWithBracketsAndKeyIds(String text, String expected) {
      assertEquals(expected, Secrets.redact(text));
    }

    /** A URL inside a URL inside a URL: each level encodes the percent signs again. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "https://h.example.com/p?u=https%253A%252F%252Fo.example.com%252Fa%253Ftoken%253Dab%2526x%253D1 | "
            + "https://h.example.com/p?u=https%253A%252F%252Fo.example.com%252Fa%253Ftoken%253DREDACTED%2526x%253D1",
        "https://h.example.com/p?u=https%253A%252F%252Fme%253Apw%2540o.example.com%252Fa | "
            + "https://h.example.com/p?u=https%253A%252F%252FREDACTED%2540o.example.com%252Fa",
        "https://h.example.com/p?u=a%3Ftoken%3Dab%2526cd%26x%3D1 | https://h.example.com/p?u=a%3Ftoken%3DREDACTED%26x%3D1"})
    void encodedMoreThanOnce(String text, String expected) {
      assertEquals(expected, Secrets.redact(text));
    }

    @Test
    void everyLevelOfEncoding() {
      String text = "https://h.example.com/a?access_key_id=ab&x=1";
      String expected = "https://h.example.com/a?access_key_id=REDACTED&x=1";
      for (int level = 0; level <= 4; level++) {
        assertEquals("https://p.example.com/?u=" + expected, Secrets.redact("https://p.example.com/?u=" + text), "level " + level);
        text = java.net.URLEncoder.encode(text, java.nio.charset.StandardCharsets.UTF_8);
        expected = java.net.URLEncoder.encode(expected, java.nio.charset.StandardCharsets.UTF_8);
      }
    }

    @Test
    void bracketsAndEncodingTwiceIsTheSameAsOnce() {
      String[] parts = {"?", "&", "#", "/", "//", "=", "@", "token", "st", "key_id", "x", "[", "]", "%5B", "%5D", "%255B", "%25",
          "%2526", "%253F", "%253D", "%252F%252F", "%2540", "%3F", "%26", "%3D", "%2F%2F", "%40", "\""};
      java.util.Random random = new java.util.Random(2);
      for (int i = 0; i < 100_000; i++) {
        StringBuilder text = new StringBuilder();
        for (int n = random.nextInt(2, 12); n > 0; n--) {
          text.append(parts[random.nextInt(parts.length)]);
        }
        String once = Secrets.redact(text.toString());
        assertEquals(once, Secrets.redact(once), text::toString);
      }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "https://h.example.com/eyJhbGci.eyJzdWIi.c2ln/v/a.m3u8 | https://h.example.com/REDACTED/v/a.m3u8",
        "https://h.example.com/eyJhbGci.key.iv.text.tag/a.m3u8 | https://h.example.com/REDACTED/a.m3u8",
        "https://h.example.com/eyJhbGci..iv.text.tag/a.m3u8 | https://h.example.com/REDACTED/a.m3u8",
        "https://h.example.com/eyJhbGci.eyJzdWIi./a.m3u8 | https://h.example.com/REDACTED/a.m3u8",
        "https://h.example.com/eyJhbGci.eyJzdWIi.c2-_n.m3u8 | https://h.example.com/REDACTED.m3u8",
        "https://h.example.com/a?x=eyJhbGci.eyJzdWIi.c2ln&y=1 | https://h.example.com/a?x=REDACTED&y=1",
        "https://h.example.com/a?token=eyJhbGci.eyJzdWIi.c2ln | https://h.example.com/a?token=REDACTED",
        "eyJhbGci.eyJzdWIi.c2ln/a.ts | REDACTED/a.ts",
        "HTTP 403 for \"eyJhbGci.eyJzdWIi.c2ln\", eyJhbGci.eyJzdWIi.c2ln | HTTP 403 for \"REDACTED\", REDACTED"})
    void jsonWebTokensAnywhere(String text, String expected) {
      assertEquals(expected, Secrets.redact(text));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "https://h.example.com/p?url=https://o.example.com/a?token=ab&y=1 | "
            + "https://h.example.com/p?url=https://o.example.com/a?token=REDACTED&y=1",
        "https://h.example.com/p?url=https://o.example.com/a?x=1&sig=ab | "
            + "https://h.example.com/p?url=https://o.example.com/a?x=1&sig=REDACTED",
        "https://h.example.com/p?a=https://o.example.com/b?c=//n.example.com/d?token=ab | "
            + "https://h.example.com/p?a=https://o.example.com/b?c=//n.example.com/d?token=REDACTED",
        "https://h.example.com/p?x=?token=ab | https://h.example.com/p?x=?token=REDACTED"})
    void aUrlInsideAUrlWithoutEncoding(String text, String expected) {
      assertEquals(expected, Secrets.redact(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab?cd", "?ab", "ab??cd?", "ab?/cd?ef", "?"})
    void aQuestionMarkInAValue(String value) {
      assertEquals("https://h.example.com/a?token=REDACTED&x=1",
          Secrets.redact("https://h.example.com/a?token=" + value + "&x=1"));
    }

    @Test
    void variablesDefinedInThePlaylist() {
      assertEquals("#EXT-X-DEFINE:NAME=\"token\",VALUE=\"REDACTED\"",
          Secrets.redact("#EXT-X-DEFINE:NAME=\"token\",VALUE=\"abc\""));
      assertEquals("#EXT-X-DEFINE:VALUE=\"REDACTED\",NAME=\"token\"",
          Secrets.redact("#EXT-X-DEFINE:VALUE=\"abc\",NAME=\"token\""));
      String harmless = "#EXT-X-DEFINE:NAME=\"quality\",VALUE=\"hd\"";
      assertEquals(harmless, Secrets.redact(harmless));
    }

    @Test
    void everyUrlInTheText() {
      assertEquals("GET https://a.example.com/x?sig=REDACTED then http://REDACTED@b.example.com/y?token=REDACTED\n"
              + "<https://c.example.com/hdntl=REDACTED/z> \"https://d.example.com/?jwt=REDACTED\"",
          Secrets.redact("GET https://a.example.com/x?sig=one then http://u:p@b.example.com/y?token=two\n"
              + "<https://c.example.com/hdntl=three/z> \"https://d.example.com/?jwt=four\""));
    }

    @Test
    void twiceIsTheSameAsOnce() {
      String once = Secrets.redact("https://u:p@h.example.com/hdntl=a/b?token=c&x=1");
      assertEquals(once, Secrets.redact(once));
      String[] parts = {"?", "&", ";", "#", "/", "//", "=", "@", "token", "url", "hdnts=", "~hmac=", "exp=1", "eyJa",
          ".eyJb", ".", "%3F", "%26", "%3D", "%2F%2F", "%40", "\"", "NAME=\"token\",", "VALUE=\"b\"", "\n", "x", "_key"};
      java.util.Random random = new java.util.Random(1);
      for (int i = 0; i < 100_000; i++) {
        StringBuilder text = new StringBuilder();
        for (int n = random.nextInt(2, 11); n > 0; n--) {
          text.append(parts[random.nextInt(parts.length)]);
        }
        once = Secrets.redact(text.toString());
        assertEquals(once, Secrets.redact(once), text::toString);
      }
    }
  }

  /** Each input is valid per RFC 3986, and part or all of the credential survives. */
  @Nested
  class KnownLeaks {

    /** APP BUG: Akamai's usual ACL is {@code /*}; the path pattern stops at its slash and leaves the HMAC. */
    @Test
    void akamaiPathTokenWithASlashInItsAcl() {
      String out = Secrets.redact("https://h.example.com/hdntl=exp=1700000000~acl=/*~data=hdntl~hmac=canary/v/a.m3u8");
      assertFalse(out.contains("canary"), out);
      assertTrue(out.endsWith("/v/a.m3u8"), out);
    }

    /** APP BUG: a comma ends the value, so the rest of the token is kept. */
    @Test
    void commaInsideAQueryToken() {
      String out = Secrets.redact("https://h.example.com/a.m3u8?token=abc,canary&x=1");
      assertFalse(out.contains("canary"), out);
    }

    /** APP BUG: an apostrophe is legal in user info but makes the pattern miss the whole password. */
    @Test
    void apostropheInAPassword() {
      String out = Secrets.redact("https://user:canary's@h.example.com/a.m3u8");
      assertFalse(out.contains("canary"), out);
    }

    /** The character before the token may be a letter, digit, - or _, such as the F of %2F. */
    @ParameterizedTest
    @ValueSource(strings = {"p?url=https%3A%2F%2Fo.example.com%2FJWT%2Fa.m3u8", "p?next=a%3Fx%3DJWT", "v-JWT/a.m3u8",
        "v_JWT/a.m3u8"})
    void jsonWebTokenAfterAnEscapeOrAPrefix(String path) {
      String out = Secrets.redact("https://h.example.com/" + path.replace("JWT", "eyJhbGci.eyJzdWIi.canary"));
      assertFalse(out.contains("canary"), out);
    }

    /** A question mark with a name after it begins a nested query, but not inside the value of a credential. */
    @ParameterizedTest
    @ValueSource(strings = {"token=ab?canary=1", "password=ab?canary==", "sig=ab?x=canary"})
    void questionMarkAndANameInsideACredential(String parameter) {
      String out = Secrets.redact("https://h.example.com/a?" + parameter + "&y=1");
      assertFalse(out.contains("canary"), out);
      assertTrue(out.endsWith("&y=1"), out);
    }

    /** APP BUG: a playlist line can be a relative URI whose first path segment is the token. */
    @Test
    void relativeUriStartingWithAPathToken() {
      String out = Secrets.redact("#EXTM3U\nhdntl=exp=1~acl=%2f*~hmac=canary/v/a.m3u8\n");
      assertFalse(out.contains("canary"), out);
    }
  }

  /** Playlists are untrusted: a line made to be slow must not hang or crash the analyzer. */
  @Nested
  class HostileInput {

    @ParameterizedTest
    @ValueSource(strings = {"hdnts=", "/hdntl=a~", "hdnts=a=b~", "/hdnts=x=1~hdnts=x=1~", "?token=", ";", "a;", "&sig=x;",
        "%3Ftoken%3D", "%3Ftoken%3Da", "//", "//a", "//a:b", "https://u:p", "VALUE=\"", "VALUE=\"a\",NAME=\"", "=", "~hmac=",
        "/token=a", "\"token=a", "?a=", "?a=b?", "?token=a?", "eyJ", "eyJa.", ".eyJa", "eyJa.eyJb.", "/eyJa.b.c", "%25", "%2526",
        "%252F", "%252F%252Fa", "%253Ftoken%253Da", "?token[", "?a[b]=", "?token%5B%5D=a", "?token[b]",
        "[b]", "%5B%5D", "%253Fa%255Bb%255D"})
    void longLinesAreHandledInLinearTime(String piece) {
      for (String start : new String[] {"", "?token", "?token=", "/hdntl=exp=1~", "%3Ftoken%3D", "https://"}) {
        String line = start + piece.repeat(1_000_000 / piece.length());
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5),
            () -> Secrets.redact(line), start);
      }
    }

    @Test
    void longTokensAreHiddenCompletely() {
      String token = "a;b".repeat(100_000);
      assertEquals("https://h.example.com/a?token=REDACTED&x=1",
          Secrets.redact("https://h.example.com/a?token=" + token + "&x=1"));
    }
  }

  @Nested
  class Unchanged {

    @ParameterizedTest
    @NullAndEmptySource
    void nullAndEmpty(String text) {
      if (text == null) {
        assertNull(Secrets.redact(null));
      } else {
        assertEquals("", Secrets.redact(text));
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "plain text, 100% = fine", "mail me@example.com", "a=b&c=d", "$1 \\2 a=$0",
        "https://h.example.com/a.m3u8?quality=hd&start=10&monkey=1&tokens=3&design=x",
        "https://h.example.com/a?ids[]=1&p[x]=2&list%5B0%5D=3", "https://h.example.com/a?start=1&best=2&est=3&st&key_ids=4",
        "https://h.example.com/p?u=https%253A%252F%252Fo.example.com%252Fa%253Fstart%253D1%2526x%253D2",
        "https://h.example.com/eyJ.ts", "https://h.example.com/eyJabc.ts", "https://h.example.com/eyJabc.v1.2.ts",
        "https://h.example.com/a?url=https://o.example.com/a?x=1&y=2?",
        "https://h.example.com/a?x=$1\\2", "https://h.example.com/a?token=&x=1", "https://h.example.com/a?token",
        "https://h.example.com/token/key/a.m3u8", "https://h.example.com/quality=hd/a.m3u8",
        "https://h.example.com/@channel/a.m3u8", "https://h.example.com/a?contact=me@example.com",
        "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:6.0,Title, key=value\nseg-1.ts\n",
        "#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS=\"avc1\"",
        "#EXT-X-KEY:METHOD=AES-128,URI=\"https://example.com/k\",IV=0x0123,KEYFORMAT=\"identity\"",
        "#EXT-X-BYTERANGE:100@200", "#EXT-X-MAP:URI=\"init.mp4\",BYTERANGE=\"616@0\""})
    void harmlessText(String text) {
      assertEquals(text, Secrets.redact(text));
    }

    @Test
    void onlyTheTokenValueInAKeyTagChanges() {
      assertEquals("#EXT-X-KEY:METHOD=AES-128,URI=\"https://example.com/k?token=REDACTED\",IV=0x1",
          Secrets.redact("#EXT-X-KEY:METHOD=AES-128,URI=\"https://example.com/k?token=abc\",IV=0x1"));
    }
  }

  @Test
  void isCredential() {
    for (String name : new String[] {"token", "Token", "X-Amz-Signature", "hdnts", "SIG"}) {
      assertTrue(Secrets.isCredential(name), name);
    }
    // "key" and "session" are hidden but not reported: they are often harmless.
    for (String name : new String[] {null, "", "quality", "key", "session", "tokens"}) {
      assertFalse(Secrets.isCredential(name), name);
    }
  }

  /** Services invent names such as these; they are hidden but, not being known ones, not reported. */
  @Test
  void namesThatEndLikeACredentialAreHidden() {
    for (String name : new String[] {"cdn_token", "X-Plex-Token", "sessionToken", "streamSecret", "user-password",
        "myApiKey", "url_signature", "wowzatokenhash", "WowzaTokenHash", "secret_key", "access_key", "access-key",
        "SecretKey", "passphrase", "srt_passphrase"}) {
      assertEquals("https://example.com/a?x=1&" + name + "=REDACTED", Secrets.redact("https://example.com/a?x=1&" + name
          + "=fake1"));
      assertFalse(Secrets.isCredential(name), name);
    }
    assertEquals("https://example.com/a?tokens=3", Secrets.redact("https://example.com/a?tokens=3"));
  }

  @Test
  void passwordInAnEncodedUrl() {
    assertEquals("https://example.com/?url=https%3A%2F%2FREDACTED%40example.net%2Fa",
        Secrets.redact("https://example.com/?url=https%3A%2F%2Fme%3Afake1%40example.net%2Fa"));
    String mail = "https://example.com/?url=https%3A%2F%2Fexample.net%2Fa%40b";
    assertEquals(mail, Secrets.redact(mail), "an @ in the path is no password");
  }
}
