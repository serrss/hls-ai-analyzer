package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.PictureQuality.Step;
import ai.hlsanalyzer.report.HtmlRenderer;
import ai.hlsanalyzer.report.JsonRenderer;
import ai.hlsanalyzer.report.MarkdownRenderer;
import ai.hlsanalyzer.report.ReportRenderer;
import ai.hlsanalyzer.report.TextRenderer;
import ai.hlsanalyzer.testutil.Reports;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The section of the report about {@code --quality}. */
class PictureQualityTest {

  private static final String SECRET = "s3cr3tvalue";

  private static Step step(String name, String codec, double kbps, double score, boolean best) {
    return new Step(name, "https://example.com/" + name + ".m3u8?token=" + SECRET, codec, 640, 360, kbps, score, best, 3);
  }

  private static final PictureQuality VMAF = new PictureQuality("VMAF", List.of(step("360p", "h264", 800.4, 71.26, false), step("720p", "h264", 2500, 70.5, false),
      step("1080p", "h264", 5000, 99.31, true), step("4K", "hevc", 9000, 98, true)));
  private static final PictureQuality SSIM = new PictureQuality("SSIM", List.of(step("360p", "h264", 800, 0.91236, false), step("720p", "h264", 2500, 1, true)));

  private static AnalysisReport report(PictureQuality q) {
    return Reports.report().withQuality(q);
  }

  private static String render(ReportRenderer renderer, PictureQuality q) {
    return renderer.render(report(q));
  }

  @Test
  void gains() {
    assertEquals(List.of("", "-0.8", "+28.8, best", "best"), VMAF.variants().stream().map(VMAF::gain).toList());
    assertEquals(List.of("", "+0.0876, best"), SSIM.variants().stream().map(SSIM::gain).toList());
    assertEquals("71.3", VMAF.score(VMAF.variants().get(0)));
    assertEquals("0.9124", SSIM.score(SSIM.variants().get(0)));
  }

  @Test
  void whatTheNumbersAre() {
    assertTrue(VMAF.explained().startsWith("VMAF, compared with the best quality of the same codec. 100 looks the same."), VMAF.explained());
    assertTrue(SSIM.explained().startsWith("SSIM, compared with the best quality of the same codec. 1 is the same picture."), SSIM.explained());
  }

  @Test
  void text() {
    String out = render(new TextRenderer(false), VMAF);
    assertTrue(out.contains("Picture quality" + System.lineSeparator() + "  VMAF, compared with"), out);
    assertTrue(out.contains("  360p   h264      800 kbps     71.3"), out);
    assertTrue(out.contains("  1080p  h264     5000 kbps     99.3  +28.8, best"), out);
    assertTrue(render(new TextRenderer(false), SSIM).contains("  720p  h264     2500 kbps   1.0000  +0.0876, best"));
  }

  @Test
  void markdown() {
    String out = render(new MarkdownRenderer(), VMAF);
    assertTrue(out.contains("\n## Picture quality\n\nVMAF, compared"), out);
    assertTrue(out.contains("\n| Quality | Codec | Bitrate | VMAF | Gain |\n|---|---|---|---|---|\n| 360p | h264 | 800 kbps | 71.3 |  |\n| 720p | h264 | 2500 kbps | 70.5 | -0.8 |\n"), out);
  }

  @Test
  void html() {
    String out = render(new HtmlRenderer(), VMAF);
    assertTrue(out.contains("<h2>Picture quality</h2>"), out);
    assertTrue(out.contains("<tr><td>1080p</td><td>h264</td><td>5000 kbps</td><td>99.3</td><td>+28.8, best</td>"), out);
    assertTrue(out.contains("<rect width=\"159\" height=\"10\""), out);
    assertTrue(render(new HtmlRenderer(), SSIM).contains("<rect width=\"146\" height=\"10\""));
  }

  @Test
  void json() throws Exception {
    JsonNode q = new ObjectMapper().readTree(render(new JsonRenderer(), VMAF)).get("quality");
    assertEquals("VMAF", q.get("metric").asText());
    assertEquals(2, q.size(), q.toString());
    assertEquals("{\"name\":\"360p\",\"uri\":\"https://example.com/360p.m3u8?token=" + SECRET + "\",\"codec\":\"h264\",\"width\":640,\"height\":360,\"bitrateKbps\":800.4,"
        + "\"score\":71.26,\"best\":false,\"segments\":3}", q.get("variants").get(0).toString());
  }

  @Test
  void withoutIt() {
    for (ReportRenderer r : List.of(new TextRenderer(false), new MarkdownRenderer(), new HtmlRenderer(), new JsonRenderer())) {
      String out = render(r, null);
      assertFalse(out.contains("Picture quality") || out.contains("\"quality\""), out);
    }
  }

  @Test
  void secretsAreRemoved() {
    AnalysisReport clean = report(new PictureQuality("VMAF", List.of(new Step("https://example.com/a?token=" + SECRET, "https://example.com/a.m3u8?token=" + SECRET,
        "h264", 640, 360, 800, 71, true, 3)))).redacted();
    assertFalse(clean.quality().toString().contains(SECRET), clean.quality().toString());
    Step s = clean.quality().variants().get(0);
    assertEquals(List.of("h264", 640, 360, 800.0, 71.0, true, 3), List.of(s.codec(), s.width(), s.height(), s.bitrateKbps(), s.score(), s.best(), s.segments()));
    assertEquals("VMAF", clean.quality().metric());
    assertEquals(null, report(null).redacted().quality());
  }

  /** Changing one part of a report must not lose this one. */
  @Test
  void otherChangesKeepIt() {
    AnalysisReport r = report(VMAF);
    assertEquals(VMAF, r.withFixes(List.of(), "note").quality());
    assertEquals(VMAF, r.withComparison(null).quality());
    assertEquals(VMAF, r.withExtra(List.of(), List.of("note"), null).quality());
  }

  @Test
  void hostileNames() {
    assertFalse(named(new TextRenderer(false), "\u001b[2Jx").contains("\u001b"));
    assertFalse(named(new HtmlRenderer(), "<script>x").contains("<script>"));
    assertFalse(named(new MarkdownRenderer(), "a|b").contains("| a|b |"));
  }

  private static String named(ReportRenderer renderer, String name) {
    return render(renderer, new PictureQuality("VMAF", List.of(step(name, name, 800, 71, false), step("ok", "h264", 900, 99, true))));
  }
}
