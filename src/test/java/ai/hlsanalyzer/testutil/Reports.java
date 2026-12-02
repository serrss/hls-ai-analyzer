package ai.hlsanalyzer.testutil;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Builds {@link AnalysisReport} instances for renderer, AI and watcher tests. */
public final class Reports {

  public static final String URL = "http://example.com/stream/master.m3u8";
  public static final Instant STARTED = Instant.parse("2026-01-02T03:04:05Z");

  private Reports() {}

  public static AnalysisReport report(List<Finding> findings, List<PlaylistReport> playlists, AiSummary ai,
                                      List<String> notes) {
    AnalysisReport.Counts c = AnalysisReport.Counts.of(findings);
    return new AnalysisReport("hls-analyzer", "test", URL, playlists.isEmpty() ? "media" : playlists.get(0).type(),
        STARTED, 1500, AnalysisReport.statusOf(c), c, playlists, findings, null, ai, notes,
        Map.of(URL, "#EXTM3U\n#EXT-X-VERSION:3"));
  }

  public static AnalysisReport report(Finding... findings) {
    return report(List.of(findings), List.of(master(), variant("v1/index.m3u8")), null, List.of());
  }

  public static Finding finding(Severity s, String code, String message, String source, Integer line) {
    return new Finding(s, code, message, source, line, "RFC 8216 §4.1");
  }

  public static PlaylistReport master() {
    return new PlaylistReport("master", URL, null, "master", 3, null, null, null, null, null, 2, 1, null, null);
  }

  public static PlaylistReport variant(String relative) {
    return new PlaylistReport("variant", "http://example.com/stream/" + relative, "1280x720 2.50 Mbps", "media", 3,
        6L, 10, 60.0, false, "VOD", null, null, null, null);
  }

  public static PlaylistReport liveMedia(String uri, String role) {
    return new PlaylistReport(role, uri, null, "media", 3, 6L, 3, 18.0, true, null, null, null, null, null);
  }

  public static AiSummary ai(String summary) {
    return new AiSummary("test-model", "WARN", summary,
        List.of(new AiSummary.Issue("warning", "Short title", "An explanation.", "A recommendation.")), 42);
  }
}
