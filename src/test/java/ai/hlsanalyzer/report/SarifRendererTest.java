package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SarifRendererTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String MEDIA = "http://example.com/stream/v1/index.m3u8";
  /** Has no decomposed form, so it is the same on every file system. */
  private static final String NON_ASCII = "\u043f\u043e\u0442\u0456\u043a";

  @TempDir
  Path work;

  private JsonNode run(AnalysisReport report) throws IOException {
    return JSON.readTree(new SarifRenderer(work).render(report)).path("runs").get(0);
  }

  private JsonNode run(Finding... findings) throws IOException {
    return run(Reports.report(findings));
  }

  private static Finding finding(Severity severity, String code, String source, Integer line) {
    return new Finding(severity, code, "Message for " + code + ".", source, line, null);
  }

  private static JsonNode location(JsonNode run, int result) {
    return run.path("results").get(result).path("locations").get(0).path("physicalLocation");
  }

  private JsonNode artifact(String source) throws IOException {
    return location(run(finding(Severity.ERROR, "EXTINF_INVALID", source, 3)), 0).path("artifactLocation");
  }

  private static List<String> texts(JsonNode array) {
    List<String> out = new ArrayList<>();
    array.forEach(n -> out.add(n.asText()));
    return out;
  }

  // ------------------------------------------------------------------ structure

  @Nested
  class Structure {

    @Test
    void logAndDriver() throws IOException {
      String out = new SarifRenderer(work).render(Reports.report());
      assertTrue(out.endsWith(System.lineSeparator()));
      JsonNode log = JSON.readTree(out);
      assertEquals("2.1.0", log.path("version").asText());
      assertEquals("https://json.schemastore.org/sarif-2.1.0.json", log.path("$schema").asText());
      assertEquals(1, log.path("runs").size());
      JsonNode driver = log.path("runs").get(0).path("tool").path("driver");
      assertEquals("HLS AI Analyzer", driver.path("name").asText());
      assertEquals("test", driver.path("version").asText());
      assertEquals("https://hls-ai-analyzer.com", driver.path("informationUri").asText());
    }

    @Test
    void aCleanReportStillHasEmptyResults() throws IOException {
      JsonNode run = run();
      assertTrue(run.path("results").isArray(), "results must be present, or the upload means 'not analyzed'");
      assertEquals(0, run.path("results").size());
      assertEquals(0, run.path("tool").path("driver").path("rules").size());
    }

    @ParameterizedTest
    @CsvSource({"ERROR, error", "WARNING, warning", "INFO, note"})
    void levels(Severity severity, String level) throws IOException {
      assertEquals(level, run(finding(severity, "UNKNOWN_TAG", MEDIA, 1)).path("results").get(0).path("level")
          .asText());
    }

    @Test
    void rulesAreListedOnceAndResultsPointAtThem() throws IOException {
      List<Finding> findings = List.of(finding(Severity.ERROR, "EXTINF_INVALID", MEDIA, 3),
          finding(Severity.WARNING, "SEC_MIXED_CONTENT", MEDIA, 9),
          finding(Severity.ERROR, "EXTINF_INVALID", MEDIA, 5),
          finding(Severity.INFO, "UNKNOWN_TAG", MEDIA, 2),
          finding(Severity.WARNING, "SEC_MIXED_CONTENT", Reports.URL, 4));
      JsonNode run = run(findings.toArray(Finding[]::new));
      JsonNode rules = run.path("tool").path("driver").path("rules");
      List<String> ids = new ArrayList<>();
      rules.forEach(r -> ids.add(r.path("id").asText()));
      assertEquals(List.of("EXTINF_INVALID", "SEC_MIXED_CONTENT", "UNKNOWN_TAG"), ids);
      assertEquals(ids.size(), new HashSet<>(ids).size());

      JsonNode results = run.path("results");
      assertEquals(findings.size(), results.size());
      for (int i = 0; i < findings.size(); i++) {
        JsonNode r = results.get(i);
        assertEquals(findings.get(i).code(), r.path("ruleId").asText());
        assertTrue(r.path("ruleIndex").isInt(), r.toString());
        assertEquals(r.path("ruleId").asText(), rules.path(r.path("ruleIndex").asInt()).path("id").asText());
      }
    }

    @Test
    void rulesDescribeTheCheck() throws IOException {
      JsonNode rule = run(finding(Severity.INFO, "TAB_CHARACTER", MEDIA, 1)).path("tool").path("driver")
          .path("rules").get(0);
      assertTrue(rule.path("shortDescription").path("text").asText().startsWith("A line contains a tab character"),
          rule.toString());
      assertEquals("https://hls-ai-analyzer.com/checks#TAB_CHARACTER", rule.path("helpUri").asText());
    }

    @Test
    void aCodeThatIsNotInTheCatalogStillMakesAValidRule() throws IOException {
      JsonNode rule = run(finding(Severity.INFO, "NOT_IN_THE_CATALOG", MEDIA, 1)).path("tool").path("driver")
          .path("rules").get(0);
      assertEquals("NOT_IN_THE_CATALOG", rule.path("id").asText());
      assertFalse(rule.has("helpUri"));
      assertFalse(rule.has("shortDescription"), "no empty description");
    }
  }

  // ------------------------------------------------------------------ security rules

  @Nested
  class SecurityRules {

    private JsonNode properties(Severity severity, String code) throws IOException {
      return run(finding(severity, code, MEDIA, 1)).path("tool").path("driver").path("rules").get(0)
          .path("properties");
    }

    @ParameterizedTest
    @CsvSource({"WARNING, SEC_KEY_PUBLIC, 5.0", "INFO, SEC_KEY_CACHEABLE, 2.0"})
    void haveTheTagAndAScore(Severity severity, String code, String score) throws IOException {
      JsonNode p = properties(severity, code);
      assertEquals(List.of("hls", "security"), texts(p.path("tags")));
      assertTrue(p.path("security-severity").isTextual(), "the score must be a string: " + p);
      assertEquals(score, p.path("security-severity").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"EXTINF_INVALID", "SEGMENT_EMPTY"})
    void otherChecksAreNotSecurityAlerts(String code) throws IOException {
      JsonNode p = properties(Severity.ERROR, code);
      assertEquals(List.of("hls"), texts(p.path("tags")));
      assertFalse(p.has("security-severity"), p.toString());
    }
  }

  // ------------------------------------------------------------------ messages and lines

  @Nested
  class MessagesAndLines {

    @Test
    void messageHasTheReferenceWhenThereIsOne() throws IOException {
      JsonNode results = run(
          new Finding(Severity.ERROR, "EXTINF_INVALID", "Bad.", MEDIA, 3, "RFC 8216 §4.3.2.1"),
          new Finding(Severity.ERROR, "SEGMENT_EMPTY", "Empty.", MEDIA, 3, null)).path("results");
      assertEquals("Bad. (RFC 8216 §4.3.2.1)", results.get(0).path("message").path("text").asText());
      assertEquals("Empty.", results.get(1).path("message").path("text").asText());
    }

    @Test
    void controlCharactersAndMarkupAreOnlyText() throws IOException {
      String message = "Tag \u001b]0;owned\u0007 \"quoted\" \\ <script>alert(1)</script>";
      String out = new SarifRenderer(work).render(Reports.report(
          new Finding(Severity.INFO, "UNKNOWN_TAG", message, MEDIA, 1, null)));
      assertFalse(out.contains("\u001b"), out);
      assertEquals("Tag \\x1b]0;owned\\x07 \"quoted\" \\ <script>alert(1)</script>", JSON.readTree(out).path("runs")
          .get(0).path("results").get(0).path("message").path("text").asText());
    }

    /** In a SARIF message, [text](target) is a link, with a URL or the number of a related location as target. */
    @ParameterizedTest
    @CsvSource({"[a](http://x), [a]\\(http://x)", "[a](1) and ![b](2), [a]\\(1) and ![b]\\(2)",
        "[a]\\](http://x), [a]\\]\\(http://x)", "a[0] (b), a[0] (b)", "[a], [a]"})
    void textFromAPlaylistCantBecomeALink(String message, String expected) throws IOException {
      String text = run(new Finding(Severity.INFO, "UNKNOWN_TAG", message, MEDIA, 1, "RFC 8216 §4.1")).path("results")
          .get(0).path("message").path("text").asText();
      assertEquals(expected + " (RFC 8216 §4.1)", text);
      assertFalse(text.contains("]("), text);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {"null, 1", "0, 1", "-3, 1", "1, 1", "42, 42"})
    void startLineIsAtLeastOne(Integer line, int expected) throws IOException {
      JsonNode start = location(run(finding(Severity.ERROR, "SEGMENT_EMPTY", MEDIA, line)), 0).path("region")
          .path("startLine");
      assertTrue(start.isInt());
      assertEquals(expected, start.asInt());
    }
  }

  // ------------------------------------------------------------------ locations

  @Nested
  class Locations {

    private void assertRelative(String expected, JsonNode artifact) {
      assertEquals("%SRCROOT%", artifact.path("uriBaseId").asText(), artifact.toString());
      assertEquals(expected, artifact.path("uri").asText());
    }

    private void assertAbsolute(String expected, JsonNode artifact) {
      assertEquals(expected, artifact.path("uri").asText());
      assertFalse(artifact.has("uriBaseId"), artifact.toString());
    }

    private void assumeNonAsciiFileNames() {
      assumeTrue(Charset.forName(System.getProperty("sun.jnu.encoding")).newEncoder().canEncode(NON_ASCII),
          "this platform can't write such file names");
    }

    private Path file(String relative) throws IOException {
      Path file = work.resolve(relative);
      Files.createDirectories(file.getParent());
      return Files.writeString(file, "#EXTM3U\n");
    }

    @Test
    void fileUnderTheWorkingDirectoryIsRelative() throws IOException {
      assertRelative("streams/v1/index.m3u8", artifact(file("streams/v1/index.m3u8").toUri().toString()));
      assertRelative("top.m3u8", artifact(file("top.m3u8").toUri().toString()));
    }

    /** {@code Path.toUri()} writes file:///x, {@code URI.resolve()} writes file:/x. */
    @Test
    void bothSpellingsOfAFileUriAreRecognized() throws IOException {
      String uri = file("streams/index.m3u8").toUri().toString();
      assertTrue(uri.startsWith("file:///"), uri);
      assertRelative("streams/index.m3u8", artifact(uri.replaceFirst("file:///", "file:/")));
    }

    @Test
    void spacesAndNonAsciiCharactersStayEncoded() throws IOException {
      assumeNonAsciiFileNames();
      Path file = file("my streams/" + NON_ASCII + "/a b.m3u8");
      JsonNode artifact = artifact(file.toUri().toString());
      assertRelative("my%20streams/" + URLEncoder.encode(NON_ASCII, StandardCharsets.UTF_8) + "/a%20b.m3u8",
          artifact);
      assertTrue(Files.isSameFile(file, Path.of(work.toUri().resolve(artifact.path("uri").asText()))));
    }

    @Test
    void workingDirectoryWithASpaceAndNonAsciiCharacters() throws IOException {
      assumeNonAsciiFileNames();
      String name = "my " + NON_ASCII;
      Path file = file(name + "/v1/index.m3u8");
      String out = new SarifRenderer(work.resolve(name)).render(
          Reports.report(finding(Severity.ERROR, "EXTINF_INVALID", file.toUri().toString(), 3)));
      assertRelative("v1/index.m3u8",
          location(JSON.readTree(out).path("runs").get(0), 0).path("artifactLocation"));
    }

    @Test
    void fileOutsideTheWorkingDirectoryStaysAbsolute() throws IOException {
      Path cwd = Files.createDirectories(work.resolve("repo"));
      Path sibling = file("repo-old/index.m3u8");
      Path parent = file("index.m3u8");
      for (Path file : List.of(sibling, parent)) {
        String uri = file.toUri().toString();
        String out = new SarifRenderer(cwd).render(Reports.report(finding(Severity.ERROR, "EXTINF_INVALID", uri, 3)));
        assertAbsolute(uri, location(JSON.readTree(out).path("runs").get(0), 0).path("artifactLocation"));
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://example.com/stream/v1/index.m3u8",
        "https://example.com/a%20b/index.m3u8?x=1&y=2", "http://127.0.0.1:8080/file:/x.m3u8"})
    void webAddressesStayAbsolute(String url) throws IOException {
      assertAbsolute(url, artifact(url));
    }

    @Test
    void aFindingWithoutASourceIsAboutTheInput() throws IOException {
      assertAbsolute(Reports.URL, artifact(null));
    }

    /** A playlist may name a file with raw UTF-8; SARIF wants an RFC 3986 URI, which is ASCII. */
    @Test
    void rawNonAsciiReferencesAreStillValidUris() throws IOException {
      JsonNode artifact = artifact(work.toUri() + NON_ASCII + "/index.m3u8");
      assertRelative(URI.create(NON_ASCII + "/index.m3u8").toASCIIString(), artifact);
    }

    /** The input may be typed as a file: URI without percent-encoding. */
    @Test
    void rawFileUriUnderANonAsciiWorkingDirectoryIsRelative() throws IOException {
      assumeNonAsciiFileNames();
      Path cwd = Files.createDirectories(work.resolve(NON_ASCII));
      String raw = work.toUri() + NON_ASCII + "/v1/index.m3u8";
      String out = new SarifRenderer(cwd).render(Reports.report(finding(Severity.ERROR, "EXTINF_INVALID", raw, 3)));
      assertRelative("v1/index.m3u8",
          location(JSON.readTree(out).path("runs").get(0), 0).path("artifactLocation"));
    }
  }
}
