package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.report.ReportRenderer.Format;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** The report of a list in every format. Names, addresses and errors in it come from somebody else. */
class OverviewRendererTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String MEDIA = "http://example.com/stream/v1/index.m3u8";
  private static final Finding ERROR = new Finding(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", "Too long.", MEDIA, 7, "RFC 8216 §4.3.3.1");
  private static final Finding WARNING = new Finding(Severity.WARNING, "VOD_WITHOUT_ENDLIST", "No end.", MEDIA, 9, null);
  private static final Finding INFO = new Finding(Severity.INFO, "UNKNOWN_TAG", "Unknown.", MEDIA, 2, null);

  private static Overview.Stream stream(String name, Finding... findings) {
    return new Overview.Stream(name, Reports.URL, null, Reports.report(findings));
  }

  private static Overview.Stream missing(String name, String url, String error) {
    return new Overview.Stream(name, url, error, null);
  }

  private static Overview of(List<Overview.Stream> streams) {
    return Overview.of(streams, Reports.STARTED, 1500, List.of("2 addresses are in the list more than once and checked once."));
  }

  private static final Overview MIXED = of(List.of(stream("News"), stream("Sports", ERROR, INFO),
      missing("Movies", "https://example.com/movies.m3u8", "HTTP 404"), stream("Music", WARNING), stream("Kids", ERROR, WARNING)));

  private static String render(Format format, Overview o) {
    return ReportRenderer.of(format, false, Path.of("/work"), Severity.ERROR).render(o);
  }

  private static Document xml(String text) throws Exception {
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    return factory.newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
  }

  private static List<Element> all(Document d, String tag) {
    NodeList nodes = d.getElementsByTagName(tag);
    return IntStream.range(0, nodes.getLength()).mapToObj(i -> (Element) nodes.item(i)).toList();
  }

  private static int number(Element e, String attribute) {
    return Integer.parseInt(e.getAttribute(attribute));
  }

  private static List<String> matches(String regex, String text) {
    return Pattern.compile(regex).matcher(text).results().map(MatchResult::group).toList();
  }

  // ------------------------------------------------------------------ content

  @ParameterizedTest
  @EnumSource(value = Format.class, names = "SARIF", mode = EnumSource.Mode.EXCLUDE)
  void everyStreamIsInTheReport(Format format) {
    String report = render(format, MIXED);
    for (String name : List.of("News", "Sports", "Movies", "Music", "Kids")) {
      assertTrue(report.contains(name), name + " is missing:\n" + report);
    }
    assertTrue(report.contains("HTTP 404"), report);
  }

  @Test
  void textHasOneLinePerStreamWithTheMostUrgentFirst() {
    List<String> lines = render(Format.TEXT, MIXED).lines().toList();
    assertTrue(lines.get(0).endsWith("5 streams: 1 could not be loaded, 2 have errors, 1 has warnings, 1 is fine"), lines.get(0));
    int from = lines.indexOf("Streams") + 1;
    assertEquals(List.of(
        "  GONE  Movies  not loaded: HTTP 404",
        "  FAIL  Sports  EXTINF_EXCEEDS_TARGET",
        "  FAIL  Kids    EXTINF_EXCEEDS_TARGET, VOD_WITHOUT_ENDLIST",
        "  WARN  Music   VOD_WITHOUT_ENDLIST",
        "  OK    News    no problems found"), lines.subList(from, from + 5));
    String text = String.join("\n", lines);
    assertTrue(text.contains("EXTINF_EXCEEDS_TARGET  in 2 streams: Sports, Kids\n"), text);
    assertTrue(text.contains("Result: FAIL — 2 error(s), 2 warning(s), 1 info in 1.5s"), text);
    assertTrue(text.contains("note: 2 addresses"), text);
  }

  @Test
  void textSaysWhenEveryStreamHasIt() {
    String text = render(Format.TEXT, of(List.of(stream("A", ERROR), stream("B", ERROR), missing("C", "x", "HTTP 404"))));
    assertTrue(text.contains("EXTINF_EXCEEDS_TARGET  in all 2 streams"), text);
    assertTrue(render(Format.TEXT, of(List.of(stream("A", ERROR)))).contains("in 1 stream: A"));
    String many = render(Format.TEXT, of(IntStream.range(0, 9).mapToObj(i -> i == 8 ? stream("last") : stream("a," + i, ERROR)).toList()));
    assertTrue(many.contains("in 8 streams: \"a,0\", \"a,1\", \"a,2\", \"a,3\", \"a,4\", \"a,5\" and 2 more"), many);
  }

  @Test
  void jsonKeepsTheOrderOfTheListAndEachReportWithItsStream() throws Exception {
    JsonNode j = JSON.readTree(render(Format.JSON, MIXED));
    assertEquals("FAIL", j.path("status").asText());
    assertEquals(JSON.readTree("{\"streams\":5,\"ok\":1,\"warn\":1,\"fail\":2,\"notLoaded\":1}"), j.path("totals"));
    assertEquals(JSON.readTree("{\"errors\":2,\"warnings\":2,\"info\":1}"), j.path("counts"));
    List<String> seen = new ArrayList<>();
    j.path("streams").forEach(s -> seen.add(s.path("name").asText() + " " + s.path("report").path("status").asText("-") + " "
        + s.path("report").path("findings").findValuesAsText("code") + " " + s.path("error").asText("-")));
    assertEquals(List.of("News OK [] -", "Sports FAIL [EXTINF_EXCEEDS_TARGET, UNKNOWN_TAG] -", "Movies - [] HTTP 404",
        "Music WARN [VOD_WITHOUT_ENDLIST] -", "Kids FAIL [EXTINF_EXCEEDS_TARGET, VOD_WITHOUT_ENDLIST] -"), seen);
    assertEquals("[\"Sports\",\"Kids\"]", j.path("checks").get(0).path("streams").toString());
  }

  /** scripts/action-run.sh takes the first status in the file for that of the run. */
  @Test
  void jsonHasTheStatusOfAllBeforeThatOfEachStream() {
    assertEquals("\"status\" : \"FAIL\"", matches("\"status\"\\s*:\\s*\"[A-Z]+\"", render(Format.JSON, MIXED)).get(0));
  }

  @Test
  void junitHasAnErrorForAStreamThatCouldntBeLoaded() throws Exception {
    Document d = xml(render(Format.JUNIT, MIXED));
    Element root = d.getDocumentElement();
    assertEquals(1, number(root, "errors"));
    assertEquals(2, number(root, "failures"));
    assertEquals(all(d, "testcase").size(), number(root, "tests"));
    assertEquals(all(d, "error").size(), number(root, "errors"));
    assertEquals(all(d, "failure").size(), number(root, "failures"));
    for (String count : List.of("tests", "failures", "errors", "skipped")) {
      assertEquals(number(root, count), all(d, "testsuite").stream().mapToInt(s -> number(s, count)).sum(), count);
    }
    Element error = all(d, "error").get(0);
    assertEquals("HTTP 404", error.getAttribute("message"));
    assertEquals("https://example.com/movies.m3u8", error.getTextContent());
    assertEquals("Movies", ((Element) error.getParentNode().getParentNode()).getAttribute("name"));
  }

  @Test
  void junitSaysWhichStreamAFileBelongsTo() throws Exception {
    Document d = xml(render(Format.JUNIT, MIXED));
    for (Element failure : all(d, "failure")) {
      assertTrue(((Element) failure.getParentNode()).getAttribute("classname").matches("(Sports|Kids): v1/index\\.m3u8"));
    }
    List<String> suites = all(d, "testsuite").stream().map(s -> s.getAttribute("name")).toList();
    assertEquals(suites.size(), suites.stream().distinct().count(), "each suite has its own name: " + suites);
    assertTrue(suites.containsAll(List.of("News: master.m3u8", "News: v1/index.m3u8", "Sports: v1/index.m3u8")), suites.toString());
  }

  @Test
  void sarifHasTheFindingsOfEveryStreamAndEachRuleOnce() throws Exception {
    JsonNode run = JSON.readTree(render(Format.SARIF, MIXED)).path("runs").get(0);
    List<String> rules = run.path("tool").path("driver").path("rules").findValuesAsText("id");
    assertEquals(List.of("EXTINF_EXCEEDS_TARGET", "UNKNOWN_TAG", "VOD_WITHOUT_ENDLIST"), rules);
    assertEquals(5, run.path("results").size());
    for (JsonNode r : run.path("results")) {
      assertEquals(r.path("ruleId").asText(), rules.get(r.path("ruleIndex").asInt()));
    }
  }

  @Test
  void sarifIsWellFormedWithoutAnyReport() throws Exception {
    JsonNode run = JSON.readTree(render(Format.SARIF, of(List.of(missing("A", "x", "HTTP 404"))))).path("runs").get(0);
    assertTrue(run.path("results").isArray() && run.path("results").isEmpty());
  }

  @Test
  void markdownHasARowPerStreamAndItsFindings() {
    List<String> lines = render(Format.MARKDOWN, MIXED).lines().toList();
    assertTrue(lines.containsAll(List.of(
        "| **GONE** | Movies |  |  |  | not loaded: HTTP 404 |",
        "| **FAIL** | Kids | 1 | 1 | 0 | EXTINF_EXCEEDS_TARGET, VOD_WITHOUT_ENDLIST |",
        "| OK | News | 0 | 0 | 0 | no problems found |",
        "| ERROR | `EXTINF_EXCEEDS_TARGET` | in 2 streams: Sports, Kids | Too long. |",
        "<details><summary>Sports: FAIL</summary>")), String.join("\n", lines));
    assertEquals(3, lines.stream().filter("</details>"::equals).count(), "one for each stream with findings");
  }

  /** GitHub shows no job summary above 1 MiB. */
  @Test
  void markdownOfALongListStaysBelowTheLimitOfGitHubAndSaysWhatIsMissing() {
    Finding big = new Finding(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", "\u4e2d".repeat(1500), MEDIA, 7, null);
    List<Overview.Stream> streams = IntStream.range(0, 1000).mapToObj(i -> stream("Stream " + i, big, WARNING)).toList();
    String md = render(Format.MARKDOWN, of(streams));
    assertTrue(md.getBytes(StandardCharsets.UTF_8).length < 1 << 20, "bytes: " + md.getBytes(StandardCharsets.UTF_8).length);
    for (int i = 0; i < 1000; i++) {
      assertTrue(md.contains("| Stream " + i + " |"), "stream " + i + " isn't in the table");
    }
    assertTrue(md.contains("The findings of the other streams are in the JSON and HTML reports."));
  }

  @Test
  void htmlOpensTheReportOfEachStream() {
    String html = render(Format.HTML, MIXED);
    assertEquals(4, matches("<details", html).size());
    assertEquals(4, matches("</details>", html).size());
    assertTrue(html.contains("<b class=\"FAIL\">GONE</b><strong>Movies</strong>"), html);
    assertEquals(1, matches("<h1>", html).size());
    assertTrue(html.startsWith("<!DOCTYPE html>") && html.endsWith("</html>\n"));
  }

  // ------------------------------------------------------------------ text that wants to be more

  @Nested
  class Hostile {

    /** {@code text} in every place that a list, a server or a playlist decides about. */
    private static Overview filledWith(String text) {
      Finding f = new Finding(Severity.WARNING, "UNKNOWN_TAG", text, "http://example.com/stream/" + text, 3, null);
      return of(List.of(stream(text, f), missing("gone " + text, "http://example.com/" + text, "server said " + text), stream("clean " + text)));
    }

    private static final String PLAIN = "harmless";

    @ParameterizedTest
    @ValueSource(strings = {"<script>alert(1)</script>", "</summary></details></table><h1>x", "\"><img src=x onerror=alert(1)>",
        "' onclick='x", "<!-- ", "&lt;b&gt;", "<a href=javascript:x>"})
    void htmlHasTheSameTagsWhateverTheTextSays(String text) {
      assertEquals(matches("<[^>]*>", render(Format.HTML, filledWith(PLAIN))), matches("<[^>]*>", render(Format.HTML, filledWith(text))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"<script>alert(1)</script>", "</summary></details><h1>x", "a | b | c", "a \\| b", "ends with \\", "`code` ` |",
        "<!-- ", "<img src=x>", "<a@example.com>"})
    void markdownHasTheSameRowsAndTagsWhateverTheTextSays(String text) {
      String plain = render(Format.MARKDOWN, filledWith(PLAIN));
      String md = render(Format.MARKDOWN, filledWith(text));
      assertEquals(tags(plain), tags(md), md);
      assertEquals(cells(plain), cells(md), md);
    }

    /** Between backticks, everything is text. */
    private static List<String> tags(String md) {
      return matches("<[/A-Za-z!?][^>]*>", md.replaceAll("`[^`\n]*`", ""));
    }

    /** How many cells each row has. A pipe behind a backslash is text. */
    private static List<Integer> cells(String md) {
      return md.lines().filter(l -> l.startsWith("|")).map(l -> matches("(?<!\\\\)\\|", l).size()).toList();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[click](https://example.com/x)", "![pixel](https://example.com/x.png)", "[x]\\(y)](https://example.com/z)"})
    void markdownHasNoLinksAndImages(String text) {
      String md = render(Format.MARKDOWN, filledWith(text));
      assertEquals(List.of(), matches("(?<!\\\\)\\]\\(", md.replaceAll("`[^`]*`", "").replaceAll("<summary>.*</summary>", "")), md);
    }

    @ParameterizedTest
    @ValueSource(strings = {"<x>", "]]>", "\"quoted\" & 'quoted'", "\u001b[31m\u0000\u0007", "\uFFFE\uFFFF", "&#x1b;", "<!DOCTYPE x>"})
    void xmlAndJsonAreWellFormedWhateverTheTextSays(String text) throws Exception {
      Document d = xml(render(Format.JUNIT, filledWith(text)));
      assertEquals(all(xml(render(Format.JUNIT, filledWith(PLAIN))), "*").size(), all(d, "*").size());
      assertEquals(text, JSON.readTree(render(Format.JSON, filledWith(text))).path("streams").get(0).path("name").asText());
      assertEquals(1, JSON.readTree(render(Format.SARIF, filledWith(text))).path("runs").get(0).path("results").size());
    }

    @ParameterizedTest
    @EnumSource(value = Format.class)
    void noFormatHasTerminalEscapes(Format format) {
      String report = render(format, filledWith("\u001b]0;title\u0007\u001b[2J\u009b31m"));
      // JSON has U+009B as it is, also in the report of one stream.
      String control = format == Format.JSON || format == Format.SARIF ? "[\\x00-\\x08\\x0B-\\x1F]" : "[\\x00-\\x08\\x0B-\\x1F\\x7F-\\x9F]";
      assertEquals(List.of(), matches(control, report.replace("\r\n", "\n")));
    }

    @Test
    void textKeepsOneLinePerStream() {
      assertEquals(render(Format.TEXT, filledWith(PLAIN)).lines().count(), render(Format.TEXT, filledWith("\u001b[2J\tx\r")).lines().count());
    }
  }

  @ParameterizedTest
  @EnumSource(value = Format.class)
  void noFormatHasCredentialsAfterRedaction(Format format) {
    String url = "https://user:s3cret@example.com/live/master.m3u8?token=s3cret&x=1";
    Finding f = new Finding(Severity.ERROR, "X", "See \"" + url + "\".", url, 1, null);
    Overview o = of(List.of(stream(url, f), missing("example.com/token=s3cret/a.m3u8", url, "no answer from " + url)));
    assertFalse(render(format, o.redacted()).contains("s3cret"), render(format, o.redacted()));
  }
}
