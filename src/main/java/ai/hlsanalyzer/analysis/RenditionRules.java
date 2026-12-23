package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TimestampRules.Checked;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.probe.WebVtt;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Compares subtitles and alternative audio with the video that they belong to. Complete playlists only. */
final class RenditionRules {

  /** Segments of subtitles and video rarely have exactly the same limits. */
  private static final double TOLERANCE = 1.0;

  /** A rendition's media playlist. */
  record Rendered(String role, Checked checked) {}

  /**
   * A probed segment of a variant, which tells where the stream is on the media timeline.
   *
   * @param segment  the probed segment
   * @param position where the segment begins in the playlist, in seconds
   * @param until    where the playlist has its first discontinuity, or its end
   */
  private record Anchor(SegmentReport segment, double position, double until) {}

  private RenditionRules() {}

  static List<Finding> check(List<Checked> variants, List<Rendered> renditions) {
    List<Finding> out = new ArrayList<>();
    Checked video = variants.stream().filter(c -> c.playlist().hasEndList()).findFirst().orElse(null);
    if (video == null) {
      return out;
    }
    Anchor anchor = variants.stream().map(RenditionRules::anchor).filter(a -> a != null).findFirst().orElse(null);
    for (Rendered r : renditions) {
      if (!r.checked().playlist().hasEndList()) {
        continue;
      }
      duration(video.playlist(), r, out);
      if (anchor != null) {
        synchronicity(anchor, r.checked(), out);
      }
    }
    return out;
  }

  private static void duration(Playlist video, Rendered r, List<Finding> out) {
    Playlist p = r.checked().playlist();
    double difference = p.totalDuration() - video.totalDuration();
    long limit = Math.max(1, Math.max(target(p), target(video)));
    if (p.segments().isEmpty() || Math.abs(difference) <= limit || !r.role().equals("audio") && !r.role().equals("subtitles")) {
      return;
    }
    out.add(new Finding(Severity.WARNING, "RENDITION_DURATION_MISMATCH", String.format(Locale.ROOT, "The %s lasts %.1fs, but the "
        + "video lasts %.1fs.", r.role().equals("audio") ? "audio" : "subtitle playlist", p.totalDuration(),
        video.totalDuration()), source(p), null, "RFC 8216 §6.2.4"));
  }

  private static long target(Playlist p) {
    return p.targetDuration() == null ? 0 : p.targetDuration();
  }

  private static Anchor anchor(Checked c) {
    if (!c.playlist().hasEndList()) {
      return null;
    }
    List<MediaSegment> all = c.playlist().segments();
    double position = 0;
    Anchor found = null;
    for (int i = 0; i < all.size(); i++) {
      MediaSegment s = all.get(i);
      if (i > 0 && s.discontinuity()) {
        break;
      }
      for (SegmentReport r : found == null ? c.segments() : List.<SegmentReport>of()) {
        if (r.sequence() == s.sequence() && TimestampRules.start(r) != null && !TimestampRules.wholeFile(s, r)) {
          found = new Anchor(r, position, 0);
          break;
        }
      }
      position += s.duration() == null ? 0 : s.duration();
    }
    return found == null ? null : new Anchor(found.segment(), found.position(), position);
  }

  /** The cues of a segment must be shown while the segment plays. */
  private static void synchronicity(Anchor anchor, Checked c, List<Finding> out) {
    double position = 0;
    for (MediaSegment s : c.playlist().segments()) {
      double end = position + (s.duration() == null ? 0 : s.duration());
      if (end > anchor.until() + TOLERANCE) {
        return; // after a discontinuity, the media has other timestamps
      }
      for (SegmentReport r : c.segments()) {
        WebVtt.Cues cues = r.sequence() == s.sequence() ? r.cues() : null;
        if (cues == null) {
          continue;
        }
        double zero = TimestampRules.start(anchor.segment()) - anchor.position(); // the media time at the start of the playlist
        double from = TimestampRules.difference(cues.start(), zero, anchor.segment());
        double to = from + cues.end() - cues.start();
        if (to < position - TOLERANCE || from > end + TOLERANCE) {
          out.add(new Finding(Severity.WARNING, "SUBTITLES_OUT_OF_SYNC", String.format(Locale.ROOT, "This segment plays from %.1fs to "
              + "%.1fs, but its subtitles belong to %.1fs to %.1fs. The stream starts at %.2fs on the media timeline, which "
              + (cues.format() == null ? "X-TIMESTAMP-MAP" : "the times in the file") + " must take into account.", position, end, from, to, zero), r.uri(), null, "RFC 8216 §3.5"));
          return; // the same packager makes the same mistake in every segment
        }
      }
      position = end;
    }
  }

  private static String source(Playlist p) {
    return p.uri() == null ? "(input)" : p.uri().toString();
  }
}
