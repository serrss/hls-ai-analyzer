package ai.hlsanalyzer.playlist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.PlaylistValidator;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** EXT-X-DEFINE, RFC 8216bis §4.3 and §4.4.2.3. */
class VariablesTest {

  private static final URI PLAYLIST = URI.create("https://example.com/live/a.m3u8?id=x%2Fy+z&empty=");

  private static Playlist media(Map<String, String> imported, String... lines) {
    return PlaylistParser.parse("#EXTM3U\n#EXT-X-VERSION:11\n#EXT-X-TARGETDURATION:6\n" + String.join("\n", lines)
        + "\n#EXT-X-ENDLIST\n", PLAYLIST, imported);
  }

  private static List<String> codes(Playlist p) {
    return PlaylistValidator.validate(p).stream().map(Finding::code)
        .filter(c -> c.contains("VARIABLE") || c.equals("INVALID_URI")).toList();
  }

  @Test
  void valuesAreFilledInInUrisAndAttributes() {
    Playlist p = media(null, "#EXT-X-DEFINE:NAME=\"base\",VALUE=\"/v1\"", "#EXT-X-DEFINE:QUERYPARAM=\"id\"",
        "#EXT-X-KEY:METHOD=AES-128,URI=\"{$base}/key\"", "#EXTINF:6,{$title}", "{$base}/{$id}.ts");
    assertEquals(URI.create("https://example.com/v1/x/y+z.ts"), p.segments().get(0).resolvedUri());
    assertEquals("/v1/key", p.segments().get(0).key().attributes().getOrNull("URI"));
    assertEquals(List.of(), codes(p));
  }

  @Test
  void importsComeFromTheMasterPlaylist() {
    String[] lines = {"#EXT-X-DEFINE:IMPORT=\"cdn\"", "#EXTINF:6,", "{$cdn}/a.ts"};
    Playlist known = media(Map.of("cdn", "https://cdn.example.com"), lines);
    assertEquals(URI.create("https://cdn.example.com/a.ts"), known.segments().get(0).resolvedUri());
    assertEquals(List.of(), codes(known));
    assertEquals(List.of("UNDEFINED_VARIABLE"), codes(media(Map.of(), lines)), "the master doesn't define it");
    assertEquals(List.of("VARIABLE_NOT_AVAILABLE"), codes(media(null, lines)), "there is no master to look in");
  }

  @Test
  void aVariableMustBeDefinedBeforeItIsUsed() {
    Playlist p = media(null, "#EXTINF:6,", "{$a}/1.ts", "#EXTINF:6,", "{$a}/2.ts", "#EXT-X-DEFINE:NAME=\"a\",VALUE=\"b\"",
        "#EXTINF:6,", "{$a}/3.ts");
    assertEquals(List.of("UNDEFINED_VARIABLE"), codes(p), "once, not for every line");
    assertEquals(Map.of("a", List.of(5, 7)), p.undefinedVariables());
    assertEquals(URI.create("https://example.com/live/b/3.ts"), p.segments().get(2).resolvedUri());
  }

  @Test
  void aQueryParameterMustExistAndHaveAValue() {
    for (String name : List.of("missing", "empty")) {
      assertEquals(List.of("UNDEFINED_VARIABLE"), codes(media(null, "#EXT-X-DEFINE:QUERYPARAM=\"" + name + "\"", "#EXTINF:6,",
          "{$" + name + "}.ts")));
    }
  }

  /** Before version 8 there are no variables, and tags nobody knows aren't read at all. */
  @Test
  void textThatOnlyLooksLikeAVariableIsLeftAlone() {
    Playlist old = PlaylistParser.parse("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:6\n"
        + "#EXT-X-DATERANGE:ID=\"{$a}\",START-DATE=\"2026-01-01T00:00:00Z\"\n#EXTINF:6,\na.ts\n", PLAYLIST);
    assertEquals(List.of(), codes(old));
    assertEquals(List.of(), codes(media(null, "#EXT-X-VENDOR:X=\"{$a}\"", "#EXTINF:6,{$a}", "a.ts")));
  }

  @Test
  void valuesAreNotSearchedForOtherVariables() {
    Playlist p = media(null, "#EXT-X-DEFINE:NAME=\"a\",VALUE=\"1\"", "#EXT-X-DEFINE:NAME=\"b\",VALUE=\"$a}\"", "#EXTINF:6,",
        "x{{$b}.ts");
    assertEquals("x{$a}.ts", p.segments().get(0).uri());
  }

  /** Each definition doubles the one before; forty of them would need a terabyte. */
  @Test
  void aSmallPlaylistCantAskForGigabytes() {
    StringBuilder lines = new StringBuilder("#EXT-X-DEFINE:NAME=\"v0\",VALUE=\"0123456789\"");
    for (int i = 1; i <= 40; i++) {
      lines.append("\n#EXT-X-DEFINE:NAME=\"v").append(i).append("\",VALUE=\"{$v").append(i - 1).append("}{$v")
          .append(i - 1).append("}\"");
    }
    Playlist p = media(null, lines.toString(), "#EXTINF:6,", "{$v40}.ts");
    assertTrue(p.segments().get(0).uri().length() < 10_000_000);
  }
}
