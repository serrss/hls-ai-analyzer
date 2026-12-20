package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * Summary of one playlist that was fetched.
 *
 * @param role  master, media, variant, audio, video, subtitles, iframe or interstitial
 * @param label short description, e.g. "1280x720 2.50 Mbps" or "English"
 * @param error why the playlist could not be fetched, or null
 * @param partTarget Low-Latency HLS PART-TARGET in seconds, or null when the playlist isn't LL-HLS
 * @param drm the DRM systems that the keys are for, such as Widevine, or null when there are none
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlaylistReport(String role, String uri, String label, String type, Integer version,
                             Long targetDuration, Integer segmentCount, Double totalDuration, Boolean live,
                             String playlistType, Integer variantCount, Integer renditionCount,
                             List<SegmentReport> segments, String error, Double partTarget, List<String> drm) {

  /** A report for a playlist without DRM. */
  public PlaylistReport(String role, String uri, String label, String type, Integer version, Long targetDuration,
                        Integer segmentCount, Double totalDuration, Boolean live, String playlistType,
                        Integer variantCount, Integer renditionCount, List<SegmentReport> segments, String error,
                        Double partTarget) {
    this(role, uri, label, type, version, targetDuration, segmentCount, totalDuration, live, playlistType,
        variantCount, renditionCount, segments, error, partTarget, null);
  }

  /** A report for a playlist that isn't Low-Latency HLS. */
  public PlaylistReport(String role, String uri, String label, String type, Integer version, Long targetDuration,
                        Integer segmentCount, Double totalDuration, Boolean live, String playlistType,
                        Integer variantCount, Integer renditionCount, List<SegmentReport> segments, String error) {
    this(role, uri, label, type, version, targetDuration, segmentCount, totalDuration, live, playlistType,
        variantCount, renditionCount, segments, error, null);
  }

  /** The same report with the credentials in its URLs hidden. */
  PlaylistReport redacted() {
    return new PlaylistReport(role, Secrets.redact(uri), Secrets.redact(label), type, version, targetDuration,
        segmentCount, totalDuration, live, playlistType, variantCount, renditionCount,
        segments == null ? null : segments.stream().map(SegmentReport::redacted).toList(), Secrets.redact(error),
        partTarget, drm);
  }
}
