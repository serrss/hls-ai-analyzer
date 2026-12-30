package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.drm.DrmData;
import ai.hlsanalyzer.drm.Protection;
import ai.hlsanalyzer.packager.PackagerReport;
import ai.hlsanalyzer.packager.Setting;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.report.ReportRenderer;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Fixer;
import ai.hlsanalyzer.validate.Severity;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link AnalysisReport#redacted()}: every text field is cleaned and everything else is kept. */
class RedactedReportTest {

  private static final String SECRET = "fake" + "-value-" + "7d1e";
  private static final String URL = "https://example.com/live/a.m3u8?token=" + SECRET;
  private static final String CLEAN = "https://example.com/live/a.m3u8?token=REDACTED";

  private static AnalysisReport report(String url) {
    Finding f = new Finding(Severity.WARNING, "C", "See " + url + " twice: " + url, url, 7, "RFC 8216 §4.1");
    DrmData drm = new DrmData("PlayReady", "id", "pssh box, version 0", List.of("k"), "cenc", null, null, url, true);
    SegmentReport seg = new SegmentReport(3, url, 200, 10L, 2.0, 1.5, true, null, "failed for " + url, "video/mp4", url, null,
        new Protection(List.of(new Protection.Track("video", "avc1", "cenc", "k", null, true)), List.of(drm)));
    PlaylistReport p = new PlaylistReport("media", url, "label " + url, "media", 3, 6L, 10, 60.0, true, "EVENT", 1, 2,
        List.of(seg), "error " + url, 0.5, List.of("PlayReady"));
    AnalysisReport.WatchSummary watch = new AnalysisReport.WatchSummary(url, 30, 5, 1, 3, 1L, 4L, 6.0, true).with(List.of(
        new AnalysisReport.WatchSummary(url, 30, 6, 0, 4, 2L, 6L, 5.5, false, 24.0, null),
        new AnalysisReport.WatchSummary(url, 30, 2, 2, 0, null, null, null, false, 0.0, null)), List.of());
    AiSummary review = new AiSummary("test-model", "WARN", "Summary " + url,
        List.of(new AiSummary.Issue("warning", "T " + url, "E " + url, "R " + url)), 42);
    return new AnalysisReport("hls-analyzer", "test", url, "media", Reports.STARTED, 1500, AnalysisReport.Status.WARN,
        new AnalysisReport.Counts(0, 1, 0), List.of(p), List.of(f), watch, review, List.of("note " + url),
        Map.of(url, "#EXTM3U\n" + url)).withComparison(comparison(url)).withPackagers(List.of(new PackagerReport("bento4", "Bento4", "1.2.0r639",
            "a comment in the playlist", "https://example.com/docs", List.of(new Setting(List.of("C"), "`--token=x`")))));
  }

  private static StreamComparison.Result comparison(String url) {
    return new StreamComparison.Result(url, 2, List.of(
        new StreamComparison.Difference(StreamComparison.Change.CHANGED, "audio", List.of("English", url), true, "Name", "a " + url, "b " + url,
            "An effect."),
        new StreamComparison.Difference(StreamComparison.Change.REMOVED, "quality", List.of(url), false, null, null, null, null)),
        List.of(new StreamComparison.Mistake(Severity.ERROR, "C", 0, 2, "See " + url)), List.of("note " + url));
  }

  @Test
  void onlyTheCredentialsChange() {
    assertTrue(report(URL).toString().contains(SECRET));
    assertEquals(report(CLEAN), report(URL).redacted());
  }

  @Test
  void aReportWithoutCredentialsIsUnchanged() {
    AnalysisReport plain = report("https://example.com/live/a.m3u8?bitrate=800");
    assertEquals(plain, plain.redacted());
  }

  /** New lines have no content before, and removed ones none after. */
  @Test
  void onlyTheCredentialsChangeInCorrections() {
    assertEquals(corrected(CLEAN), corrected(URL).redacted());
    assertEquals(corrected("https://example.com/a.m3u8?x=1"), corrected("https://example.com/a.m3u8?x=1").redacted());
  }

  private static AnalysisReport corrected(String url) {
    return report(url).withFixes(List.of(new AnalysisReport.Corrected(url, "out/a.m3u8", List.of(
        new Fixer.Change(List.of("INVALID_URI"), 4, 5, "my " + url, "my%20" + url),
        new Fixer.Change(List.of("VOD_WITHOUT_ENDLIST"), null, 9, null, "#EXT-X-MAP:URI=\"" + url + "\""),
        new Fixer.Change(List.of("DEPRECATED_TAG"), 7, null, "# " + url, null)))), "note about " + url);
  }

  @Test
  void missingPartsStayMissing() {
    AnalysisReport r = Reports.report().redacted();
    assertNull(r.watch());
    assertNull(r.ai());
    assertNull(r.fixes());
    assertNull(r.comparison());
    assertNull(r.packagers());
    assertNull(r.playlists().get(0).segments());
    assertNull(r.playlists().get(0).label());
    assertNull(r.playlists().get(0).error());
    Finding noSource = new Finding(Severity.INFO, "C", "m", null, null, null);
    assertEquals(List.of(noSource), Reports.report(noSource).redacted().findings());
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "https://example.com/a.m3u8?hdnts=exp=1~acl=/*~hmac=SECRET", "https://example.com/sig=SECRET/a.m3u8",
      "https://example.com/hdntl=exp=1~acl=%2f*~data=hdntl~hmac=SECRET/a.m3u8",
      "https://example.com/hdntl=exp=1~acl=/*~data=hdntl~hmac=SECRET/a.m3u8",
      "https://user:SECRET@example.com/a.m3u8", "https://example.com/a.m3u8?x=1&X-Amz-Signature=SECRET",
      "https://example.com/a.m3u8?Policy=SECRET&Signature=SECRET&Key-Pair-Id=SECRET"})
  void noFormatShowsTheCredential(String template) {
    AnalysisReport r = report(template.replace("SECRET", SECRET)).redacted();
    for (ReportRenderer.Format format : ReportRenderer.Format.values()) {
      String out = ReportRenderer.of(format, false, java.nio.file.Path.of(".")).render(r);
      assertFalse(out.contains(SECRET), format + ":\n" + out);
      assertTrue(out.contains("REDACTED"), format + ":\n" + out);
    }
  }
}
