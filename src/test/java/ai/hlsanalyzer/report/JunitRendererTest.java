package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions;
import ai.hlsanalyzer.analysis.Analyzer;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.validate.Severity;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

class JunitRendererTest {

  private static final String INPUT = "https://example.com/live/master.m3u8";
  private static final String MASTER = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000,CODECS=\"mp4a.40.2\"\ngood.m3u8\n"
      + "#EXT-X-STREAM-INF:BANDWIDTH=200000,CODECS=\"mp4a.40.2\"\nbad.m3u8\n";
  private static final String GOOD = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n";

  private static Document render(Severity failOn, String input, Map<String, String> files) throws Exception {
    Fetcher f = (uri, range, max) -> new Response(uri, uri, files.containsKey(uri.toString()) ? 200 : 404,
        files.getOrDefault(uri.toString(), "").getBytes(StandardCharsets.UTF_8), "application/vnd.apple.mpegurl", 1, false);
    String xml = ReportRenderer.of(ReportRenderer.Format.JUNIT, false, Path.of("/work"), failOn).render(
        new Analyzer(f, new SegmentChecker(f, null, SegmentChecker.Sample.FIRST),
            new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1), null).analyze(URI.create(input)));
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
  }

  private static List<Element> all(Document d, String tag) {
    NodeList nodes = d.getElementsByTagName(tag);
    List<Element> out = new ArrayList<>();
    for (int i = 0; i < nodes.getLength(); i++) {
      out.add((Element) nodes.item(i));
    }
    return out;
  }

  private static Element suite(Document d, String name) {
    return all(d, "testsuite").stream().filter(s -> s.getAttribute("name").equals(name)).findFirst().orElseThrow();
  }

  @Test
  void findingsFailAndCleanPlaylistsPass() throws Exception {
    Document d = render(Severity.ERROR, INPUT, Map.of(INPUT, MASTER, "https://example.com/live/good.m3u8", GOOD,
        "https://example.com/live/bad.m3u8", GOOD.replace("#EXTINF:6,", "#EXTINF:9,")));
    Element good = suite(d, "good.m3u8");
    assertEquals("0", good.getAttribute("failures"));
    assertEquals("no findings", ((Element) good.getElementsByTagName("testcase").item(0)).getAttribute("name"));

    Element failure = (Element) suite(d, "bad.m3u8").getElementsByTagName("failure").item(0);
    assertEquals("ERROR", failure.getAttribute("type"));
    assertEquals("EXTINF_EXCEEDS_TARGET line 4", ((Element) failure.getParentNode()).getAttribute("name"));
    assertTrue(failure.getTextContent().startsWith("bad.m3u8:4\n"), failure.getTextContent());
    assertTrue(failure.getTextContent().endsWith("(RFC 8216 §4.3.3.1)"), failure.getTextContent());
  }

  @Test
  void aPlaylistThatCantBeReadIsSkippedNotPassed() throws Exception {
    Document d = render(Severity.ERROR, INPUT, Map.of(INPUT, MASTER, "https://example.com/live/good.m3u8", GOOD));
    Element missing = suite(d, "bad.m3u8");
    assertEquals("1", missing.getAttribute("skipped"));
    assertEquals("HTTP 404", ((Element) missing.getElementsByTagName("skipped").item(0)).getAttribute("message"));
    assertEquals("1", d.getDocumentElement().getAttribute("skipped"));
    assertTrue(Integer.parseInt(suite(d, "master.m3u8").getAttribute("failures")) > 0, "the failure is in the master");
  }

  @Test
  void theCountsMatchTheTests() throws Exception {
    for (Severity failOn : Severity.values()) {
      Document d = render(failOn, INPUT, Map.of(INPUT, MASTER, "https://example.com/live/good.m3u8", GOOD));
      Element root = d.getDocumentElement();
      assertEquals(all(d, "testcase").size(), Integer.parseInt(root.getAttribute("tests")));
      assertEquals(all(d, "failure").size(), Integer.parseInt(root.getAttribute("failures")));
      int tests = 0;
      for (Element s : all(d, "testsuite")) {
        tests += Integer.parseInt(s.getAttribute("tests"));
        assertEquals(s.getElementsByTagName("failure").getLength(), Integer.parseInt(s.getAttribute("failures")));
      }
      assertEquals(all(d, "testcase").size(), tests);
    }
  }

  /** Like the exit code: a warning fails its test only with {@code --fail-on warning}. */
  @Test
  void failOnDecidesWhatFails() throws Exception {
    Map<String, String> files = Map.of("http://example.com/a.m3u8", GOOD);
    Document relaxed = render(Severity.ERROR, "http://example.com/a.m3u8", files);
    assertEquals(0, all(relaxed, "failure").size());
    assertTrue(all(relaxed, "system-out").get(0).getTextContent().startsWith("WARNING "));
    Document strict = render(Severity.WARNING, "http://example.com/a.m3u8", files);
    assertEquals("SEC_PLAYLIST_OVER_HTTP", ((Element) all(strict, "failure").get(0).getParentNode()).getAttribute("name"));
  }

  /** Parsing fails if anything from the playlist gets into the XML as it is. */
  @Test
  void hostileTextStaysText() throws Exception {
    String evil = "\"/><x a='1'>]]>&amp;&lt; \u0000\u0001\u001b[31m\u0085\uFFFE\uFFFF \uD83D\uDE00";
    Document d = render(Severity.INFO, INPUT, Map.of(INPUT,
        "#EXTM3U\n#EXT-X-TARGETDURATION:" + evil + "\n#EXTINF:" + evil + ",\n" + evil + "\n#EXT-X-" + evil + "\n"));
    assertEquals(0, all(d, "x").size());
    assertTrue(all(d, "failure").size() > 1);
  }
}
