package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.play.Ladder;
import ai.hlsanalyzer.play.Network;
import ai.hlsanalyzer.play.Simulation;
import ai.hlsanalyzer.testutil.Ladders;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/** The simulated playback in each kind of report. */
class SimulationReportTest {

  private static final Pattern SVG = Pattern.compile("<svg.*?</svg>");

  private static Ladder ladder() {
    return Ladders.ladder(1, Ladders.quality("640x360", 900, 6, 180, i -> 0.9), Ladders.quality("1280x720", 3000, 6, 180, i -> 0.9));
  }

  private static AnalysisReport report(Ladder l, String... networks) {
    return Reports.report().withSimulation(Simulation.of(l, java.util.Arrays.stream(networks).map(Network::parse).toList(), Reports.URL));
  }

  private static String render(AnalysisReport r, ReportRenderer.Format format) {
    return ReportRenderer.of(format, false, Path.of("."), Severity.ERROR).render(r);
  }

  private static Element svg(String text) throws Exception {
    return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new InputSource(new StringReader(text))).getDocumentElement();
  }

  @Test
  void text() {
    String out = render(report(ladder(), "4g", "0", "train"), ReportRenderer.Format.TEXT);
    assertTrue(out.contains("Playback, simulated"), out);
    assertTrue(out.contains("2 qualities from 900 kbps to 3.0 Mbps, starting with 1280x720. 180 s of the stream."), out);
    assertTrue(Pattern.compile("4g \\(9\\.0 Mbps\\)  starts after \\d\\.\\ds, no stalls, 2\\.7 Mbps on average").matcher(out).find(), out);
    assertTrue(Pattern.compile("\n  0 +never starts\\R").matcher(out).find(), out);
    assertTrue(out.contains("1280x720 100%"), out);
  }

  @Test
  void markdown() {
    String out = render(report(ladder(), "4g", "0", "700kbps"), ReportRenderer.Format.MARKDOWN);
    String table = out.substring(out.indexOf("## Playback, simulated"));
    List<String> rows = table.lines().filter(l -> l.startsWith("|")).limit(5).toList();
    assertEquals("| Connection | First picture | Stalls | Average | On screen |", rows.get(0));
    for (String row : rows) {
      assertEquals(6, row.chars().filter(c -> c == '|').count(), row);
    }
    assertTrue(rows.get(2).startsWith("| 4g (9.0 Mbps) | ") && rows.get(2).endsWith("| no stalls | 2.7 Mbps | 1280x720 100% |"), rows.get(2));
    assertEquals("| 0 | never |  | 0 kbps |  |", rows.get(3));
    assertTrue(rows.get(4).contains(" stalls ("), rows.get(4));
  }

  @Test
  void json() throws Exception {
    JsonNode s = new ObjectMapper().readTree(render(report(ladder(), "4g", "0"), ReportRenderer.Format.JSON)).get("simulation");
    assertEquals("1280x720", s.get("first").asText());
    assertEquals(180, s.get("seconds").asDouble());
    assertEquals(900, s.get("qualities").get(0).get("kbps").asInt());
    JsonNode p = s.get("connections").get(0);
    assertEquals("4g", p.get("network").asText());
    assertEquals(30, p.get("loads").size());
    assertTrue(p.get("finished").asBoolean());
    assertFalse(s.get("connections").get(1).has("startup"), "it never started");
    assertFalse(s.has("findings") || s.has("notes"), "they are in the report");
    assertFalse(new ObjectMapper().readTree(render(Reports.report(), ReportRenderer.Format.JSON)).has("simulation"));
  }

  @Test
  void htmlHasAPictureForEachConnection() throws Exception {
    String out = render(report(ladder(), "4g", "train", "0"), ReportRenderer.Format.HTML);
    List<String> all = SVG.matcher(out).results().map(MatchResult::group).toList();
    assertEquals(3, all.size());
    for (String one : all) {
      Element e = svg(one);
      assertEquals("0 0 720 44", e.getAttribute("viewBox"));
      assertEquals(2, e.getElementsByTagName("line").getLength());
    }
    assertEquals("never starts", svg(all.get(2)).getAttribute("aria-label"));
    assertTrue(out.contains("<li>1280x720</li><li>640x360</li>"), "the highest on top");
  }

  /** Nothing may be drawn outside of the picture, whatever happened. */
  @Test
  void theBlocksAreInThePicture() throws Exception {
    Random r = new Random(21);
    for (int i = 0; i < 300; i++) {
      Ladder l = Ladders.random(r, true);
      Simulation s = Simulation.of(l, List.of(Ladders.randomNetwork(r)), Reports.URL);
      String text = PlaybackChart.html(s, s.connections().get(0));
      assertFalse(text.contains("NaN") || text.contains("Infinity"), text);
      int height = 22 * l.qualities().size();
      NodeList blocks = svg(SVG.matcher(text).results().findFirst().orElseThrow().group()).getElementsByTagName("rect");
      for (int k = 0; k < blocks.getLength(); k++) {
        Element b = (Element) blocks.item(k);
        double x = Double.parseDouble(b.getAttribute("x"));
        double y = Double.parseDouble(b.getAttribute("y"));
        double width = Double.parseDouble(b.getAttribute("width"));
        assertTrue(x >= 0 && x + width <= 721.1 && width >= 1, "x=" + x + " width=" + width);
        assertTrue(y >= 0 && y + Double.parseDouble(b.getAttribute("height")) <= height, "y=" + y);
      }
      assertEquals(s.connections().get(0).loads().size(), text.split("class=\"(load|gone)\"", -1).length - 1);
    }
  }

  @Test
  void namesAreText() {
    String evil = "\"><script>alert(1)</script>|`x`\n# y";
    Ladder l = Ladders.ladder(1, Ladders.quality(evil, 900, 6, 60, i -> 0.9), Ladders.quality("b" + evil, 3000, 6, 60, i -> 0.9));
    AnalysisReport r = Reports.report().withSimulation(Simulation.of(l, List.of(new Network(evil, List.of(new Network.Span(60, 5000)), 0.1)), Reports.URL));
    String html = render(r, ReportRenderer.Format.HTML);
    assertFalse(html.contains("<script>alert"), "not escaped");
    assertTrue(html.contains("&lt;script&gt;alert(1)"));
    String md = render(r, ReportRenderer.Format.MARKDOWN);
    assertFalse(md.contains("\n# y"), md);
  }

  /** Numbers have a point in every language of the computer. */
  @Test
  void anyLocale() {
    Locale before = Locale.getDefault();
    Simulation s = report(ladder(), "4g", "700kbps").simulation();
    String expected = drawn(s);
    try {
      Locale.setDefault(Locale.GERMANY);
      assertEquals(expected, drawn(report(ladder(), "4g", "700kbps").simulation()));
    } finally {
      Locale.setDefault(before);
    }
  }

  private static String drawn(Simulation s) {
    StringBuilder b = new StringBuilder(PlaybackChart.headline(s)).append(s.findings());
    s.connections().forEach(p -> b.append(PlaybackChart.html(s, p)).append(PlaybackChart.summary(p)).append(PlaybackChart.shares(p)).append(PlaybackChart.name(p)));
    return b.toString();
  }

  @ParameterizedTest
  @EnumSource(ReportRenderer.Format.class)
  void everyFormatTakesIt(ReportRenderer.Format format) {
    assertFalse(render(report(ladder(), "4g", "0"), format).isBlank());
  }

  @Test
  void otherChangesOfAReportKeepIt() {
    AnalysisReport r = report(ladder(), "4g");
    Simulation s = r.simulation();
    assertEquals(s, r.redacted().simulation());
    assertEquals(s, r.withExtra(List.of(), List.of("x"), null).simulation());
    assertEquals(s, r.withFixes(List.of(), "x").simulation());
    assertEquals(s, r.withComparison(null).simulation());
    assertEquals(s, r.withAi(Reports.ai("x"), List.of()).simulation());
  }
}
