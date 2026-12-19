package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Compares when the media in the probed segments starts. A player joins segments, and changes between variants, by
 * these timestamps.
 */
final class TimestampRules {

  /** Streams in a segment don't start and end at exactly the same time. */
  static final double TOLERANCE = 0.5;
  /** MPEG-TS timestamps have 33 bits and start again after about 26.5 hours. */
  private static final double WRAP = (1L << 33) / 90_000.0;

  /** One checked media playlist. */
  record Checked(Playlist playlist, List<SegmentReport> segments) {
    Checked {
      segments = segments == null ? List.of() : segments; // a report leaves an empty list out
    }
  }

  private TimestampRules() {}

  /** Segments that follow each other must continue each other, or say so with EXT-X-DISCONTINUITY. */
  static List<Finding> continuity(Checked c) {
    if (c.playlist().iFramesOnly()) {
      return List.of(); // EXTINF is the time to the next I-frame there, not the duration of the media
    }
    Map<Long, SegmentReport> bySequence = c.segments().stream().filter(s -> start(s) != null)
        .collect(Collectors.toMap(SegmentReport::sequence, Function.identity(), (a, b) -> a));
    List<Finding> out = new ArrayList<>();
    List<MediaSegment> all = c.playlist().segments();
    for (int i = 1; i < all.size(); i++) {
      MediaSegment next = all.get(i);
      SegmentReport a = bySequence.get(all.get(i - 1).sequence());
      SegmentReport b = bySequence.get(next.sequence());
      if (a == null || b == null || next.discontinuity() || !family(a).equals(family(b))
          || a.probe().mediaDuration() == null || wholeFile(all.get(i - 1), a) || wholeFile(next, b)) {
        continue;
      }
      double gap = difference(start(b), start(a) + a.probe().mediaDuration(), b);
      // MPEG-TS doesn't say how long the last picture stays, and sound and picture may be cut at different times.
      Double declared = all.get(i - 1).duration();
      boolean asDeclared = declared != null && Math.abs(difference(start(b), start(a) + declared, b)) <= TOLERANCE;
      if (Math.abs(gap) > TOLERANCE + Math.max(apart(a), apart(b)) && !asDeclared) {
        out.add(new Finding(Severity.WARNING, "TIMESTAMPS_JUMP", String.format("The media of this segment starts %.2fs %s "
            + "the one before it ends (at %.2fs, not %.2fs). Without EXT-X-DISCONTINUITY, players stall there or lose the "
            + "sync between sound and picture.", Math.abs(gap), gap > 0 ? "after" : "before", start(b),
            start(a) + a.probe().mediaDuration()), b.uri(), null, "RFC 8216 §4.3.2.3"));
        break; // the same encoder makes the same mistake in every segment
      }
    }
    return out;
  }

  /** How far sound and picture of a segment start from each other. */
  private static double apart(SegmentReport s) {
    return s.probe().avOffset() == null ? 0 : Math.abs(s.probe().avOffset());
  }

  /** The server ignored the range, which is reported already. Then each probe has seen the whole file. */
  private static boolean wholeFile(MediaSegment s, SegmentReport r) {
    return s.byteRange() != null && r.bytes() != null && r.bytes() > s.byteRange().length();
  }

  /** The same content must have the same timestamps in every variant. */
  static List<Finding> alignment(List<Checked> variants) {
    List<Finding> out = new ArrayList<>();
    List<Checked> comparable = variants.stream().filter(c -> first(c) != null).toList();
    for (String family : List.of("mpegts", "mp4")) {
      List<Checked> same = comparable.stream().filter(c -> family(first(c)).equals(family)).toList();
      if (same.size() < 2) {
        continue;
      }
      SegmentReport reference = first(same.get(0));
      for (Checked c : same.subList(1, same.size())) {
        SegmentReport s = first(c);
        double difference = difference(start(s), start(reference), s);
        if (Math.abs(difference) > TOLERANCE + Math.max(extra(same.get(0)), extra(c))) {
          out.add(new Finding(Severity.WARNING, "VARIANT_TIMESTAMPS_DIFFER", String.format("The content of this variant starts "
              + "at %.2fs, but at %.2fs in the first variant. Matching content must have matching timestamps. Players jump or "
              + "stall when they change the quality.", start(s), start(reference)), c.playlist().uri() == null ? "(input)"
              : c.playlist().uri().toString(), null, "RFC 8216 §6.2.4"));
        }
      }
    }
    return out;
  }

  /** Only VOD playlists must start together. Others may have up to a target duration more at the beginning. */
  private static double extra(Checked c) {
    Long target = c.playlist().targetDuration();
    return "VOD".equals(c.playlist().playlistType()) || target == null ? 0 : target;
  }

  /** The very first segment of a complete playlist. In live playlists, nothing says which segments match. */
  private static SegmentReport first(Checked c) {
    if (c.playlist().isLive() || c.playlist().segments().isEmpty() || c.segments().isEmpty()) {
      return null;
    }
    SegmentReport s = c.segments().get(0);
    return s.sequence() == c.playlist().segments().get(0).sequence() && start(s) != null ? s : null;
  }

  private static Double start(SegmentReport s) {
    return s.probe() == null || family(s).isEmpty() ? null : s.probe().startTime();
  }

  private static double difference(double a, double b, SegmentReport s) {
    double d = a - b;
    return family(s).equals("mpegts") ? d - WRAP * Math.round(d / WRAP) : d;
  }

  /** Packed audio has no timestamps that ffprobe knows of, so it belongs to no family. */
  private static String family(SegmentReport s) {
    ProbeResult p = s.probe();
    String format = p == null || p.formatName() == null ? "" : p.formatName().toLowerCase(Locale.ROOT);
    return format.equals("mpegts") ? "mpegts" : format.contains("mp4") ? "mp4" : "";
  }
}
