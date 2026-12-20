package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.probe.Content;
import ai.hlsanalyzer.probe.ContentTestAccess;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.testutil.Pictures;
import ai.hlsanalyzer.testutil.Pictures.Scene;
import ai.hlsanalyzer.testutil.Reports;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** What the reports say about picture and sound. */
class ContentReportTest {

  private static final String SECTION = "<h2>What it shows</h2>";
  private static final Scene FILM = Pictures.moving(1);

  private static Content content(String log, Scene scene, boolean audio, byte[] picture) {
    Content c = ContentTestAccess.decoded(log, scene == null ? null : Pictures.pixels(scene, 0, 2), audio);
    return new Content(c.seconds(), c.black(), c.frozen(), c.loudness(), c.peak(), c.silent(), c.damage(), c.firstError(), c.frames(),
        picture);
  }

  private static PlaylistReport playlist(String label, Content... contents) {
    List<SegmentReport> segments = new ArrayList<>();
    for (Content c : contents) {
      segments.add(new SegmentReport(segments.size(), "https://example.com/" + segments.size() + ".ts", 200, 1L, 2.0, null, false, null,
          null, null, null, null, null, c));
    }
    return new PlaylistReport("variant", "https://example.com/v.m3u8", label, "media", 3, 6L, segments.size(), 12.0, false, "VOD", null,
        null, segments, null);
  }

  private static String html(PlaylistReport... playlists) {
    AnalysisReport r = Reports.report(List.of(), Stream.concat(Stream.of(Reports.master()), Arrays.stream(playlists)).toList(), null,
        List.of());
    return new HtmlRenderer().render(r);
  }

  private static int pictures(String html) {
    return html.split("<img ", -1).length - 1;
  }

  /** The text next to the picture. */
  private static String shows(Content c) {
    String h = html(playlist("a", c));
    String cell = h.substring(h.indexOf("<span class=\"muted\">", h.indexOf(SECTION)));
    return cell.substring("<span class=\"muted\">".length(), cell.indexOf("</span>"));
  }

  @Test
  void aPictureOfEachSegment() {
    Content c = content(Pictures.summary(-20), FILM, true, new byte[] {1, 2, 3});
    String h = html(playlist("640x360", c, null), playlist("1280x720", c, c));
    assertTrue(h.contains(SECTION), h);
    assertTrue(h.contains("<tr><td>640x360</td><td><img alt=\"\" src=\"data:image/jpeg;base64,AQID\"><span class=\"muted\">-20.0 LUFS"
        + "</span></td><td><span class=\"muted\">not decoded</span></td></tr>"), h);
    assertEquals(3, pictures(h));
  }

  @Test
  void whatItSaysNextToIt() {
    assertEquals("black, silent", shows(content(Pictures.SILENT, Pictures.BLACK, true, null)));
    assertEquals("frozen, -20.0 LUFS", shows(content(Pictures.summary(-20), Pictures.still(1), true, null)));
    assertEquals("very quiet", shows(content(Pictures.summary("-70.0", "-60.0"), FILM, true, null)));
    assertEquals("-9.5 LUFS, broken data", shows(content(Pictures.summary(-9.5) + "[error] x\n", null, true, null)));
    assertEquals("", shows(content("", FILM, false, null)));
  }

  /** A report must be small enough to send. */
  @Test
  void noMoreThan120Pictures() {
    Content[] many = new Content[50];
    Arrays.fill(many, content(Pictures.summary(-20), FILM, true, new byte[] {1}));
    assertEquals(100, pictures(html(playlist("a", many), playlist("b", many))));
    String h = html(playlist("a", many), playlist("b", many), playlist("c", many));
    assertEquals(120, pictures(h));
    assertEquals(150, h.split("-20\\.0 LUFS</span>", -1).length - 1, "the numbers of the others are still there");
  }

  @Test
  void withoutDecodedSegments() {
    assertFalse(html(playlist("a", null, null)).contains(SECTION));
    assertFalse(html().contains(SECTION));
  }

  @Test
  void namesAreEscaped() {
    String h = html(playlist("<img src=x>", content("", FILM, false, null)));
    assertEquals(0, pictures(h), h);
    assertTrue(h.contains("<td>&lt;img src=x&gt;</td>"), h);
  }

  @Test
  void theLoudnessInTheText() {
    assertTrue(TextRenderer.details(playlist("a", content(Pictures.summary(-20), FILM, true, null))).endsWith(" · -20.0 LUFS"));
    assertFalse(TextRenderer.details(playlist("a", content(Pictures.SILENT, FILM, true, null))).contains("LUFS"));
    assertFalse(TextRenderer.details(playlist("a", (Content) null)).contains("LUFS"));
  }

  @Test
  void theJsonHasNoPictures() throws Exception {
    String json = new JsonRenderer().render(Reports.report(List.of(), List.of(playlist("a", content(Pictures.summary(-20), FILM, true,
        new byte[] {1}))), null, List.of()));
    assertTrue(json.contains("\"loudness\" : -20.0"), json);
    assertFalse(json.contains("\"frames\"") || json.contains("\"picture\""), json);
  }
}
