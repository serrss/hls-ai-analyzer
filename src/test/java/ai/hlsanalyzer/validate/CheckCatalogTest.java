package ai.hlsanalyzer.validate;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.Fixtures;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CheckCatalogTest {

  private static final CheckCatalog CATALOG = CheckCatalog.get();

  /** The document as it is packed next to the class. */
  private static String document() throws IOException {
    try (InputStream in = CheckCatalog.class.getResourceAsStream("CHECKS.md")) {
      assertNotNull(in, "CHECKS.md is not on the classpath");
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Nested
  class Document {

    @Test
    void hasAsManyChecksAsTheDocumentSays() throws IOException {
      Matcher total = Pattern.compile("(?m)^(\\d+) checks in total\\.").matcher(document());
      assertTrue(total.find(), "the document no longer states its total");
      assertEquals(Integer.parseInt(total.group(1)), CATALOG.all().size());
    }

    /** The numbers on the first page that people see are forgotten easily. */
    @Test
    void theReadmeHasTheSameNumbers() throws IOException {
      String readme = Files.readString(Path.of("README.md"));
      Matcher checks = Pattern.compile("\\(docs/CHECKS\\.md\\) lists all (\\d+)\\.").matcher(readme);
      assertTrue(checks.find(), "the README no longer says how many checks there are");
      assertEquals(CATALOG.all().size(), Integer.parseInt(checks.group(1)));
      Matcher examples = Pattern.compile("(\\d+) of them have \\[an example]").matcher(readme);
      assertTrue(examples.find(), "the README no longer says how many examples there are");
      assertEquals(Files.readString(Path.of("docs/EXAMPLES.md")).lines().filter(l -> l.startsWith("### ")).count(), Integer.parseInt(examples.group(1)));
    }

    @Test
    void noCodeIsListedTwice() {
      Set<String> seen = new HashSet<>();
      List<String> repeated = CATALOG.all().stream().map(CheckCatalog.Check::code).filter(c -> !seen.add(c)).toList();
      assertEquals(List.of(), repeated);
    }

    @Test
    void everyCheckIsComplete() {
      for (CheckCatalog.Check c : CATALOG.all()) {
        assertTrue(c.code().matches("[A-Z][A-Z0-9_]*"), "code: " + c);
        assertTrue(c.severity().matches("(ERROR|WARNING|INFO)(\\W+(ERROR|WARNING|INFO))*"), "severity: " + c);
        assertFalse(c.description().isBlank(), "description: " + c);
        assertFalse(c.section().isBlank(), "section: " + c);
        assertTrue(c.reference() == null || c.reference().startsWith("RFC 8216")
            || c.reference().startsWith("WebVTT §") || c.reference().startsWith("TTML2 §") || c.reference().startsWith("Apple ")
            || c.reference().equals("ANSI/SCTE 35") || c.reference().startsWith("ISO/IEC ") || c.reference().startsWith("ITU-R BS.1770")
            || c.reference().startsWith("Fetch standard, ") || c.reference().equals("W3C Mixed Content")
            || c.reference().equals("Documentation of the player") || c.reference().startsWith("AVPlayer, macOS "), "reference: " + c);
        assertFalse((c.description() + c.severity() + c.section()).contains("`"), "Markdown left over: " + c);
        assertFalse(c.description().contains("\\|"), "escape left over: " + c);
      }
    }

    @Test
    void sectionsComeFromTheHeadings() {
      assertEquals(List.of("Playlist rules", "Across playlists", "Segments", "CMAF", "Picture and sound", "Quality ladder",
          "DRM and sample encryption", "Content steering", "Playback", "Players", "Web pages", "Loudness of the ads", "Subtitles", "Live streams",
          "Recordings", "Interstitials", "Apple devices", "Security"),
          CATALOG.all().stream().map(CheckCatalog.Check::section).distinct().toList());
      assertTrue(CATALOG.all().stream().filter(c -> c.code().startsWith("SEC_"))
          .allMatch(c -> c.section().equals("Security")));
      assertEquals(CATALOG.all().stream().filter(c -> c.code().startsWith("DRM_")).toList(),
          CATALOG.all().stream().filter(c -> c.section().equals("DRM and sample encryption")).toList());
    }

    @Test
    void theListCannotBeChanged() {
      assertThrows(UnsupportedOperationException.class, () -> CATALOG.all().clear());
    }
  }

  /** A code the analyzer reports but the catalog lacks can't be ignored, explained or linked. */
  @Nested
  class CoversReportedCodes {

    private void assertListed(List<Finding> findings) {
      assertFalse(findings.isEmpty(), "the playlist should have findings");
      List<String> missing = findings.stream().map(Finding::code).distinct()
          .filter(c -> CATALOG.find(c).isEmpty()).toList();
      assertEquals(List.of(), missing, "reported, but not in docs/CHECKS.md");
    }

    @ParameterizedTest
    @ValueSource(strings = {"playlists/media-broken.m3u8", "playlists/master-broken.m3u8", "playlists/pdt-drift.m3u8",
        "llhls/broken-llhls.m3u8", "llhls/parts-without-info.m3u8"})
    void brokenFixtures(String resource) {
      assertListed(PlaylistValidator.validate(PlaylistParser.parse(Fixtures.text(resource), Fixtures.BASE)));
    }

    @Test
    void deprecatedTag() {
      List<Finding> findings = PlaylistValidator.validate(Fixtures.parse("#EXTM3U", "#EXT-X-VERSION:7",
          "#EXT-X-TARGETDURATION:10", "#EXT-X-ALLOW-CACHE:YES", "#EXTINF:10,", "a.ts", "#EXT-X-ENDLIST"));
      assertEquals(List.of("DEPRECATED_TAG"), Fixtures.codes(findings));
      assertListed(findings);
    }
  }

  @Nested
  class Lookup {

    @Test
    void findReturnsTheWholeCheck() {
      CheckCatalog.Check c = CATALOG.find("TAB_CHARACTER").orElseThrow();
      assertEquals("INFO", c.severity());
      assertEquals("RFC 8216 §4.1", c.reference());
      assertEquals("Playlist rules", c.section());
      assertTrue(c.description().startsWith("A line contains a tab character"), c.description());
    }

    @Test
    void missingReferenceIsNull() {
      assertNull(CATALOG.find("SEGMENT_EMPTY").orElseThrow().reference());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "NO_SUCH_CHECK", "SEC_*", "TAB_CHARACTER "})
    void unknownCodesAreEmpty(String code) {
      assertEquals(Optional.empty(), CATALOG.find(code));
    }

    @Test
    void urlPointsAtTheCheck() {
      assertEquals("https://hls-ai-analyzer.com/checks/SEC_KEY_PUBLIC", CATALOG.find("SEC_KEY_PUBLIC").orElseThrow().url());
    }
  }

  @Nested
  class Parsing {

    @Test
    void readsRowsAndSkipsEverythingElse() {
      List<CheckCatalog.Check> checks = CheckCatalog.parse(lines("# Checks", "", "2 checks in total.", "",
          "## First group (with a remark)", "", "| Code | Severity | Reference | Message |", "|---|---|---|---|",
          "| `ONE` | ERROR | RFC 8216 §4 | `<tag>`: broken. |", "", "Some prose with `CODE`.", "",
          "## Second", "", "| `TWO` | WARNING / INFO |  | No reference. |", "| `TOO_SHORT` | ERROR |"));
      assertEquals(List.of(
          new CheckCatalog.Check("ONE", "ERROR", "RFC 8216 §4", "<tag>: broken.", "First group"),
          new CheckCatalog.Check("TWO", "WARNING / INFO", null, "No reference.", "Second")), checks);
    }

    @Test
    void escapedPipeStaysInItsCell() {
      List<CheckCatalog.Check> checks = CheckCatalog.parse(
          "| `PIPE` | ERROR | RFC 8216 §4.1 | Use `a\\|b` or c \\| d. |\n");
      assertEquals(1, checks.size());
      assertEquals("Use a|b or c | d.", checks.get(0).description());
      assertEquals("RFC 8216 §4.1", checks.get(0).reference());
    }

    @Test
    void windowsLineEndings() {
      List<CheckCatalog.Check> checks = CheckCatalog.parse("## Group\r\n| `ONE` | INFO |  | Text. |\r\n");
      assertEquals(List.of(new CheckCatalog.Check("ONE", "INFO", null, "Text.", "Group")), checks);
    }

    @Test
    void emptyDocumentHasNoChecks() {
      assertEquals(List.of(), CheckCatalog.parse(""));
    }
  }

  /** The descriptions are shown on their own, so they must read as sentences without gaps. */
  @Test
  void descriptionsAreCompleteSentences() {
    for (CheckCatalog.Check c : CheckCatalog.get().all()) {
      org.junit.jupiter.api.Assertions.assertFalse(c.description().contains("\u2026 "), c.code() + ": " + c.description());
      org.junit.jupiter.api.Assertions.assertTrue(c.description().matches("(?s).*[.)]"), c.code() + ": " + c.description());
    }
  }
}
