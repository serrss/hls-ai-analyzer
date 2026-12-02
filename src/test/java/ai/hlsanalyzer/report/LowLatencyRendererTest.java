package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.testutil.Reports;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** How the renderers show a playlist's LL-HLS part target. */
class LowLatencyRendererTest {

  private static final String LL_URI = "http://example.com/stream/v1/live.m3u8";

  private static PlaylistReport llVariant(Double partTarget) {
    return new PlaylistReport("variant", LL_URI, "1280x720 2.50 Mbps", "media", 6, 4L, 5, 20.0, true, null, null,
        null, null, null, partTarget);
  }

  /** The renderers format with the default locale, so build the expectation the same way. */
  private static String partText(double partTarget) {
    return String.format("LL-HLS part %.3fs", partTarget);
  }

  private static AnalysisReport report(PlaylistReport... variants) {
    List<PlaylistReport> playlists = new java.util.ArrayList<>();
    playlists.add(Reports.master());
    playlists.addAll(List.of(variants));
    return Reports.report(List.of(), playlists, null, List.of());
  }

  @Nested
  class Details {

    @Test
    void partTargetFollowsTheTargetDuration() {
      String d = TextRenderer.details(llVariant(1.0));
      assertTrue(d.endsWith("target 4s · " + partText(1.0)), d);
      assertEquals("1280x720 2.50 Mbps · v6 · live · 5 segments · " + String.format("%.1fs", 20.0) + " · target 4s · "
          + partText(1.0), d);
    }

    @ParameterizedTest
    @CsvSource({"0.5", "0.334", "0.3334", "1.0005", "2"})
    void partTargetHasThreeDecimals(double partTarget) {
      assertTrue(TextRenderer.details(llVariant(partTarget)).contains(partText(partTarget)));
    }

    @Test
    void roundingToThreeDecimals() {
      String d = TextRenderer.details(llVariant(0.3334));
      assertTrue(d.contains(String.format("LL-HLS part %.3fs", 0.333)), d);
    }

    @Test
    void noPartTargetNoLowLatencyText() {
      assertFalse(TextRenderer.details(llVariant(null)).contains("LL-HLS"));
      assertFalse(TextRenderer.details(Reports.variant("v1/index.m3u8")).contains("LL-HLS"));
    }

    @Test
    void partTargetIsOnlyShownForMediaPlaylists() {
      PlaylistReport master = new PlaylistReport("master", Reports.URL, null, "master", 6, null, null, null, null,
          null, 1, 0, null, null, 1.0);
      assertFalse(TextRenderer.details(master).contains("LL-HLS"), TextRenderer.details(master));
    }

    @Test
    void fetchErrorWinsOverPartTarget() {
      PlaylistReport failed = new PlaylistReport("variant", LL_URI, null, "media", null, null, null, null, null, null,
          null, null, null, "HTTP 404", 1.0);
      assertEquals("not fetched: HTTP 404", TextRenderer.details(failed));
    }
  }

  @Nested
  class Renderers {

    @Test
    void textShowsPartTargetInThePlaylistSection() {
      String out = new TextRenderer(false).render(report(llVariant(1.0), Reports.variant("v2/index.m3u8")));
      List<String> lines = out.lines().toList();
      // Each playlist line is followed by an indented details line.
      String llDetails = lines.get(indexOf(lines, "  variant   v1/live.m3u8") + 1);
      assertEquals("            1280x720 2.50 Mbps · v6 · live · 5 segments · " + String.format("%.1fs", 20.0)
          + " · target 4s · " + partText(1.0), llDetails, out);
      String regularDetails = lines.get(indexOf(lines, "  variant   v2/index.m3u8") + 1);
      assertFalse(regularDetails.contains("LL-HLS"), out);
      assertEquals(1, out.split("LL-HLS part", -1).length - 1, out);
    }

    private static int indexOf(List<String> lines, String line) {
      int i = lines.indexOf(line);
      assertTrue(i >= 0, "missing line '" + line + "' in " + lines);
      return i;
    }

    @Test
    void markdownShowsPartTargetInThePlaylistTable() {
      String md = new MarkdownRenderer().render(report(llVariant(0.5)));
      assertTrue(md.contains("| variant | `v1/live.m3u8` | 1280x720 2.50 Mbps · v6 · live · 5 segments"), md);
      assertTrue(md.contains("target 4s · " + partText(0.5) + " |"), md);
    }

    @Test
    void jsonHasPartTargetOnlyForLowLatencyPlaylists() throws Exception {
      String out = new JsonRenderer().render(report(llVariant(0.5), Reports.variant("v2/index.m3u8")));
      JsonNode playlists = new ObjectMapper().readTree(out).path("playlists");
      assertTrue(playlists.get(0).path("partTarget").isMissingNode(), "null is omitted for the master");
      assertEquals(0.5, playlists.get(1).path("partTarget").asDouble());
      assertTrue(playlists.get(1).path("partTarget").isNumber());
      assertTrue(playlists.get(2).path("partTarget").isMissingNode(), "null is omitted for a regular variant");
    }
  }
}
