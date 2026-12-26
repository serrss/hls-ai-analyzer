package ai.hlsanalyzer.playlist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.net.URISyntaxException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link Uris#resolve} claims RFC 3986 reference resolution. */
class UrisTest {

  /** The base URI used by RFC 3986 §5.4. */
  private static final URI RFC_BASE = URI.create("http://a/b/c/d;p?q");

  @ParameterizedTest(name = "[{0}] -> {1}")
  @CsvSource(delimiter = '|', value = {
      "g:h        | g:h",
      "g          | http://a/b/c/g",
      "./g        | http://a/b/c/g",
      "g/         | http://a/b/c/g/",
      "/g         | http://a/g",
      "//g        | http://g",
      "g?y        | http://a/b/c/g?y",
      "'#s'       | http://a/b/c/d;p?q#s",
      "g#s        | http://a/b/c/g#s",
      "g?y#s      | http://a/b/c/g?y#s",
      ";x         | http://a/b/c/;x",
      "g;x        | http://a/b/c/g;x",
      "g;x?y#s    | http://a/b/c/g;x?y#s",
      ".          | http://a/b/c/",
      "./         | http://a/b/c/",
      "..         | http://a/b/",
      "../        | http://a/b/",
      "../g       | http://a/b/g",
      "../..      | http://a/",
      "../../     | http://a/",
      "../../g    | http://a/g",
      "g.         | http://a/b/c/g.",
      ".g         | http://a/b/c/.g",
      "g..        | http://a/b/c/g..",
      "..g        | http://a/b/c/..g",
      "./../g     | http://a/b/g",
      "./g/.      | http://a/b/c/g/",
      "g/./h      | http://a/b/c/g/h",
      "g/../h     | http://a/b/c/h",
      "g;x=1/./y  | http://a/b/c/g;x=1/y",
      "g;x=1/../y | http://a/b/c/y"})
  void rfc3986ExamplesThatResolveCorrectly(String ref, String expected) {
    assertEquals(URI.create(expected), Uris.resolve(RFC_BASE, ref));
  }

  /**
   * java.net.URI.resolve implements RFC 2396, and these RFC 3986 §5.4 examples resolve
   * differently (query-only and empty references drop the last path segment; dot-segments above the
   * root are kept). {@link Uris#resolve} documents RFC 3986 behaviour.
   */
  @ParameterizedTest(name = "[{0}] -> {1}")
  @CsvSource(delimiter = '|', value = {
      "?y            | http://a/b/c/d;p?y",
      "''            | http://a/b/c/d;p?q",
      "../../../g    | http://a/g",
      "../../../../g | http://a/g",
      "/./g          | http://a/g",
      "/../g         | http://a/g"})
  void rfc3986ExamplesThatJavaNetUriGetsWrong(String ref, String expected) {
    assertEquals(URI.create(expected), Uris.resolve(RFC_BASE, ref));
  }

  @Test
  void emptyBasePathGetsASlash() {
    assertEquals(URI.create("http://example.com/a.m3u8"), Uris.resolve(URI.create("http://example.com"), "a.m3u8"));
    assertEquals(URI.create("http://example.com/a.m3u8"),
        Uris.resolve(URI.create("http://example.com?token=1"), "a.m3u8"));
  }

  @Test
  void baseQueryIsNotInheritedButReferenceQueryIsKept() {
    URI base = URI.create("http://example.com/live/index.m3u8?token=abc");
    assertEquals(URI.create("http://example.com/live/seg.ts"), Uris.resolve(base, "seg.ts"));
    assertEquals(URI.create("http://example.com/live/seg.ts?x=1"), Uris.resolve(base, "seg.ts?x=1"));
  }

  @Test
  void networkPathAndAbsoluteReferences() {
    URI base = URI.create("https://example.com/live/index.m3u8");
    assertEquals(URI.create("https://cdn.example.com/x.ts"), Uris.resolve(base, "//cdn.example.com/x.ts"));
    assertEquals(URI.create("http://other.example.com/y.ts"), Uris.resolve(base, "http://other.example.com/y.ts"));
  }

  @Test
  void fileBases() {
    assertEquals(URI.create("file:/tmp/a/seg.ts"), Uris.resolve(URI.create("file:/tmp/a/index.m3u8"), "seg.ts"));
    assertEquals(URI.create("file:/tmp/a/seg.ts"), Uris.resolve(URI.create("file:///tmp/a/index.m3u8"), "seg.ts"));
  }

  @Test
  void nullBaseReturnsReferenceAsIs() {
    assertEquals(URI.create("seg.ts"), Uris.resolve(null, "seg.ts"));
  }

  @Test
  void referenceIsTrimmed() {
    assertEquals(URI.create("http://example.com/x/seg.ts"),
        Uris.resolve(URI.create("http://example.com/x/"), "  seg.ts  "));
  }

  @Test
  void invalidOrNullReferenceIsNull() {
    URI base = URI.create("http://example.com/x/");
    assertNull(Uris.resolve(base, "seg 1.ts"));
    assertNull(Uris.resolve(base, "a|b.ts"));
    assertNull(Uris.resolve(base, null));
  }

  @ParameterizedTest
  @ValueSource(strings = {"seg\u00A01.ts", "seg\u2003.ts", "\u202Fseg.ts", "seg.ts\u3000", "seg\u2028.ts"})
  void specialSpacesAreNotAllowed(String uri) {
    assertThrows(URISyntaxException.class, () -> Uris.parse(uri));
    assertNull(Uris.resolve(RFC_BASE, uri));
  }

  @Test
  void otherCharactersAreAllowed() throws Exception {
    assertEquals(new URI("http://example.com/\u00FC/\u65E5.ts"), Uris.parse("http://example.com/\u00FC/\u65E5.ts"));
  }

  @Test
  void aHostMayEndWithADot() throws Exception {
    assertEquals("example.com.", Uris.parse("http://example.com.:8080/a.ts").getHost());
    assertEquals(URI.create("http://example.com./a.ts"), Uris.resolve(URI.create("http://example.com./b.m3u8"), "a.ts"));
  }

  /** Nobody can load it, and the class in the browser fails on it. */
  @ParameterizedTest
  @ValueSource(strings = {"http://.example.com/a.ts", "//.x", "http://user:pw@.x:80/a.ts", "x://..", "https://.", "http://..?a"})
  void aHostCantStartWithADot(String uri) {
    assertThrows(URISyntaxException.class, () -> Uris.parse(uri));
    assertNull(Uris.resolve(RFC_BASE, uri));
  }

  @ParameterizedTest
  @ValueSource(strings = {"http://a/.x", "http://a/x@.y", "http://a?x@.y", "http://a#x@.y", "a//.x", "?u=http://.x", "#http://.x", "a/b://.x", "./.x", "file:///.x", "//a.b", "http:///.x", "urn:.x", ".x"})
  void dotsElsewhereAreAllowed(String uri) throws Exception {
    assertEquals(new URI(uri), Uris.parse(uri));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "http://h/a/b/c.m3u8 | c.m3u8",
      "http://h/a/b/       | b/",
      "http://h/           | /",
      "http://h            | http://h"})
  void shortName(String uri, String expected) {
    assertEquals(expected, Uris.shortName(URI.create(uri)));
  }

  @Test
  void shortNameOfNull() {
    assertEquals("?", Uris.shortName(null));
  }

  /** The examples of RFC 3986 §5.2.4, the ends of the input, and what is left when nothing is above. */
  @ParameterizedTest
  @CsvSource({"/a/b/c/./../../g,/a/g", "mid/content=5/../6,mid/6", "/..,/", "/.,/", "/a/..,/", "/a/b/..,/a/", "/a/.,/a/",
      "/../../a,/a", "../../a,a", "./a,a", "/a//../b,/a/b", "//,//", "/...,/...", "/a/..b,/a/..b", "a/..,/"})
  void removesDotSegments(String path, String expected) {
    assertEquals(expected, Uris.removeDotSegments(path));
  }

  @Test
  void pathsThatAreOnlyDots() {
    assertEquals("", Uris.removeDotSegments("."));
    assertEquals("", Uris.removeDotSegments(".."));
    assertEquals("", Uris.removeDotSegments("../"));
  }
}
