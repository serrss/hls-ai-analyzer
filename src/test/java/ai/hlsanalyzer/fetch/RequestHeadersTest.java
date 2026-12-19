package ai.hlsanalyzer.fetch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Which lines are accepted as headers, and the one origin they may go to. */
class RequestHeadersTest {

  private static final URI INPUT = URI.create("https://example.com/live/master.m3u8");
  /** Fake, and recognizable in any output. */
  private static final String SECRET = "fake" + "-header-" + "7d20";

  private static RequestHeaders parse(String... lines) {
    return RequestHeaders.parse(List.of(lines), INPUT);
  }

  /** What a request with the default User-Agent looks like after the headers were added. */
  private static Map<String, List<String>> sent(String... lines) {
    HttpRequest.Builder b = HttpRequest.newBuilder(INPUT).header("User-Agent", "default");
    parse(lines).addTo(b);
    return b.build().headers().map();
  }

  // ------------------------------------------------------------------ destinations

  @Nested
  class Origin {

    private boolean applies(String input, String target) {
      return RequestHeaders.parse(List.of("Authorization: " + SECRET), URI.create(input)).appliesTo(URI.create(target));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value = {
        "https://example.com/a.m3u8       | https://example.com/other/b.ts?x=1#f",
        "https://example.com/a.m3u8       | https://EXAMPLE.com/b.ts",
        "HTTPS://Example.COM/a.m3u8       | https://example.com/b.ts",
        "https://example.com/a.m3u8       | HTTPS://example.com/b.ts",
        "https://example.com/a.m3u8       | https://example.com:443/b.ts",
        "https://example.com:443/a.m3u8   | https://example.com/b.ts",
        "http://example.com/a.m3u8        | http://example.com:80/b.ts",
        "http://example.com:80/a.m3u8     | http://example.com/b.ts",
        "http://example.com:8080/a.m3u8   | http://example.com:8080/b.ts",
        "https://user:pw@example.com/a    | https://example.com/b.ts",
        "https://example.com/a.m3u8       | https://other@example.com/b.ts",
        "https://[2001:db8::1]/a.m3u8     | https://[2001:DB8::1]:443/b.ts",
        "http://[::1]:8080/a.m3u8         | http://[::1]:8080/b.ts"})
    void sameOrigin(String input, String target) {
      assertTrue(applies(input, target));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value = {
        "http://example.com/a.m3u8    | https://example.com/b.ts",
        "http://example.com:80/a.m3u8 | https://example.com:443/b.ts",
        "http://EXAMPLE.com/a.m3u8    | HTTPS://example.com/b.ts",
        "http://[2001:db8::1]/a.m3u8  | https://[2001:db8::1]/b.ts"})
    void upgradeToHttpsOnTheDefaultPorts(String input, String target) {
      assertTrue(applies(input, target));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value = {
        // no upgrade: downgrades and other ports
        "https://example.com/a.m3u8     | http://example.com/b.ts",
        "https://example.com/a.m3u8     | http://example.com:443/b.ts",
        "https://example.com:8443/a     | http://example.com:8443/b.ts",
        "http://example.com/a.m3u8      | https://example.com:8443/b.ts",
        "http://example.com/a.m3u8      | https://example.com:80/b.ts",
        "http://example.com:8080/a.m3u8 | https://example.com/b.ts",
        "http://example.com:8080/a.m3u8 | https://example.com:8080/b.ts",
        "http://example.com:8080/a.m3u8 | http://example.com/b.ts",
        "http://example.com/a.m3u8      | http://example.com:8080/b.ts",
        "https://example.com/a.m3u8     | https://example.com:8443/b.ts",
        // other hosts, some of which look like the right one
        "https://example.com/a.m3u8     | https://cdn.example.com/b.ts",
        "https://cdn.example.com/a.m3u8 | https://example.com/b.ts",
        "https://example.com/a.m3u8     | https://example.com.example.net/b.ts",
        "https://example.com/a.m3u8     | https://notexample.com/b.ts",
        "https://example.com/a.m3u8     | https://example.com@example.net/b.ts",
        "https://example.com/a.m3u8     | https://example.com:443@example.net/b.ts",
        "https://example.com/a.m3u8     | https://example.net/example.com/?u=https://example.com/#example.com",
        "http://127.0.0.1/a.m3u8        | http://localhost/b.ts",
        "http://127.0.0.1/a.m3u8        | http://[::1]/b.ts",
        "https://[2001:db8::1]/a.m3u8   | https://[2001:db8::2]/b.ts",
        "http://[::1]:8080/a.m3u8       | http://[::1]:8081/b.ts",
        // nothing a header could be sent to
        "https://example.com/a.m3u8     | ftp://example.com/b.ts",
        "http://example.com/a.m3u8      | ftp://example.com/b.ts",
        "https://example.com/a.m3u8     | skd://example.com/key",
        "https://example.com/a.m3u8     | //example.com/b.ts",
        "https://example.com/a.m3u8     | file:///srv/b.ts",
        "https://example.com/a.m3u8     | b.ts"})
    void everythingElseGetsNothing(String input, String target) {
      assertFalse(applies(input, target));
    }

    /** Port 80 of the input only means "before an upgrade" when the input was http. */
    @Test
    void httpsOnPort80AndHttpsOnPort443AreDifferentOrigins() {
      assertFalse(applies("https://example.com:80/a.m3u8", "https://example.com/b.ts"));
    }

    @Test
    void withoutHeadersNothingApplies() {
      assertFalse(RequestHeaders.none().appliesTo(INPUT));
      assertFalse(parse("", "  ").appliesTo(INPUT));
    }

    @Test
    void hostForMessagesHasNoPasswordOrPort() {
      RequestHeaders h = RequestHeaders.parse(List.of("X-A: 1"), URI.create("https://me:" + SECRET + "@example.com:8443/"));
      assertEquals("example.com", h.host());
      assertNull(RequestHeaders.none().host());
    }
  }

  // ------------------------------------------------------------------ accepted lines

  @Nested
  class Accepted {

    @Test
    void nameAndValueAreTrimmedAndLaterColonsBelongToTheValue() {
      assertEquals(List.of("a:b: c"), sent("  X-Token :  a:b: c \t").get("X-Token"));
      assertEquals(List.of("v"), sent("X-Token:v").get("X-Token"));
      assertEquals(List.of("a=1; b=2"), sent("Cookie: a=1; b=2").get("Cookie"));
    }

    @Test
    void anEmptyValueIsSentEmpty() {
      assertEquals(List.of(""), sent("X-Empty:").get("X-Empty"));
      assertEquals(List.of(""), sent("X-Empty:   ").get("X-Empty"));
    }

    @Test
    void blankLinesAreSkipped() {
      RequestHeaders h = parse("", "  ", "X-A: 1", "\t", "X-B: 2", "");
      assertEquals(List.of("X-A", "X-B"), h.names());
      assertFalse(h.isEmpty());
    }

    @Test
    void onlyBlankLinesMeansNoHeadersWhateverTheInputIs() {
      RequestHeaders h = RequestHeaders.parse(List.of("", " \t"), URI.create("file:///srv/a.m3u8"));
      assertTrue(h.isEmpty());
      assertEquals(List.of(), h.names());
      assertTrue(RequestHeaders.parse(List.of(), INPUT).isEmpty());
    }

    @Test
    void aRepeatedNameKeepsEveryValueInOrder() {
      Map<String, List<String>> map = sent("X-Part: 1", "X-Other: o", "x-part: 2", "X-Part: 3");
      assertEquals(List.of("1", "2", "3"), map.get("X-Part"));
      assertEquals(List.of("o"), map.get("X-Other"));
      assertEquals(List.of("X-Part"), parse("X-Part: 1", "X-Part: 2").names());
    }

    @ParameterizedTest
    @ValueSource(strings = {"User-Agent", "user-agent", "USER-AGENT"})
    void theUserAgentIsReplaced(String name) {
      assertEquals(List.of("player/1.0"), sent(name + ": player/1.0").get("User-Agent"));
    }

    @Test
    void addingDoesNotDependOnTheLocale() {
      Locale before = Locale.getDefault();
      try {
        Locale.setDefault(Locale.forLanguageTag("tr-TR")); // lower-cases I to a dotless i
        assertEquals(List.of("1", "2"), sent("X-ID: 1", "x-id: 2").get("X-ID"));
      } finally {
        Locale.setDefault(before);
      }
    }
  }

  // ------------------------------------------------------------------ refused lines

  @Nested
  class Refused {

    private String message(URI input, String... lines) {
      String m = assertThrows(IllegalArgumentException.class, () -> RequestHeaders.parse(List.of(lines), input))
          .getMessage();
      assertFalse(m.contains(SECRET), m);
      assertEquals(1, m.lines().count(), m);
      return m;
    }

    @ParameterizedTest
    @ValueSource(strings = {"Host", "host", "Connection", "Content-Length", "Expect", "Upgrade"})
    void headersJavaReserves(String name) {
      assertTrue(message(INPUT, "X-A: 1", name + ": " + SECRET).contains("the header " + name + " can't be set"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Range", "range", "RANGE"})
    void range(String name) {
      assertEquals("the analyzer sets Range itself", message(INPUT, name + ": " + SECRET));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ": ", " : ", "Bearer ", "X Token: ", "Authorization Bearer: ", "X-T\u00f6ken: ",
        "X-A\r\nX-B: ", "(X): ", "X-A\0: "})
    void linesWithoutAValidName(String start) {
      assertEquals("write headers as 'Name: value'", message(INPUT, start + SECRET));
    }

    /** Anything that would end the header and start another one, or that HTTP doesn't allow in a value. */
    @ParameterizedTest
    @ValueSource(strings = {"\r\nX-Evil: 1", "\nX-Evil: 1", "\rX-Evil: 1", "\r\n\r\nGET /evil HTTP/1.1", "\r\n folded",
        "\0", "\u0001", "\u00e9", "\u001b[31m", "\u007f", "\u4f60", "\u560a\u560dX-Evil: 1", "\u2028X-Evil: 1"})
    void valuesThatCouldInjectAnotherHeader(String rest) {
      String m = message(INPUT, "X-Token: " + SECRET + rest + " ");
      assertTrue(m.startsWith("the header X-Token can't be set"), m);
      assertFalse(m.contains("Evil"), m);
    }

    @Test
    void aTrailingLineBreakIsNotAnInjection() {
      assertEquals(List.of("v"), sent("X-Token: v\r\n").get("X-Token"));
      assertEquals(List.of("v"), sent("X-Token\r\n: v").get("X-Token"), "nor one before the colon");
    }

    @ParameterizedTest
    @ValueSource(strings = {"file:///srv/a.m3u8", "ftp://example.com/a.m3u8", "http:/a.m3u8", "a.m3u8"})
    void inputsWithoutAnHttpHost(String input) {
      assertEquals("headers need an http or https URL to send them to",
          message(URI.create(input), "Authorization: " + SECRET));
    }

    @Test
    void oneBadLineRefusesAll() {
      message(INPUT, "X-A: " + SECRET, "oops", "X-B: " + SECRET);
    }
  }

  @Test
  void valuesAreNotInToString() {
    assertFalse(parse("Authorization: " + SECRET).toString().contains(SECRET));
  }
}
