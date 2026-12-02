package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.probe.SegmentReport;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * Summary of one playlist that was fetched.
 *
 * @param role  master, media, variant, audio, video, subtitles or iframe
 * @param label short description, e.g. "1280x720 2.50 Mbps" or "English"
 * @param error why the playlist could not be fetched, or null
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlaylistReport(String role, String uri, String label, String type, Integer version,
                             Long targetDuration, Integer segmentCount, Double totalDuration, Boolean live,
                             String playlistType, Integer variantCount, Integer renditionCount,
                             List<SegmentReport> segments, String error) {}
