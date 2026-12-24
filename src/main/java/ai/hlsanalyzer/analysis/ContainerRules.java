package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TimestampRules.Checked;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.probe.Container;
import ai.hlsanalyzer.probe.Container.Times;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Compares the exact times in the containers of fMP4 segments: with the segment before, and with the same segment of another
 * quality. {@link TimestampRules} finds the large differences, for all formats.
 */
final class ContainerRules {

  /** Timestamps are rounded to the timescale. */
  private static final double ROUNDING = 0.002;

  private ContainerRules() {}

  /** Segments must continue each other without a gap. Encoders that are restarted or badly rounded leave small ones. */
  static List<Finding> continuity(Checked c) {
    if (c.playlist().iFramesOnly()) {
      return List.of();
    }
    Map<Long, SegmentReport> bySequence = bySequence(c);
    List<MediaSegment> all = c.playlist().segments();
    for (int i = 1; i < all.size(); i++) {
      MediaSegment next = all.get(i);
      SegmentReport a = bySequence.get(all.get(i - 1).sequence());
      SegmentReport b = bySequence.get(next.sequence());
      if (a == null || b == null || next.discontinuity()) {
        continue;
      }
      for (Map.Entry<Long, Times> e : b.container().times().entrySet()) {
        Times before = a.container().times().get(e.getKey());
        Times now = e.getValue();
        if (before == null || before.end() == null || before.timescale() != now.timescale() || !before.type().equals(now.type())) {
          continue;
        }
        double gap = (double) (now.start() - before.end()) / now.timescale();
        if (Math.abs(gap) > ROUNDING && Math.abs(gap) <= TimestampRules.TOLERANCE) {
          return List.of(Container.gap(gap, now.type(), b.uri())); // the same encoder makes the same mistake in every segment
        }
      }
    }
    return List.of();
  }

  /**
   * In CMAF, the fragments of all qualities begin at exactly the same times, so that a player can change at each of them.
   *
   * @param required whether fMP4 should be CMAF, although it doesn't say so
   */
  static List<Finding> alignment(List<Checked> variants, boolean required) {
    List<Checked> cmaf = variants.stream().filter(c -> !c.playlist().isLive() && !c.playlist().iFramesOnly()
        && c.segments().stream().anyMatch(s -> s.container() != null && (s.container().cmaf() != null || required && !s.container().times().isEmpty()))).toList();
    // Players don't change between codecs, so each has a switching set of its own.
    Map<String, List<Checked>> sets = new LinkedHashMap<>();
    cmaf.forEach(c -> sets.computeIfAbsent(codec(c), k -> new ArrayList<>()).add(c));
    return sets.values().stream().flatMap(set -> aligned(set).stream()).toList();
  }

  private static String codec(Checked c) {
    return c.segments().stream().filter(s -> s.container() != null).flatMap(s -> s.container().times().values().stream())
        .filter(t -> t.type().equals("video")).map(t -> String.valueOf(t.codec())).findFirst().orElse("");
  }

  private static List<Finding> aligned(List<Checked> set) {
    List<Finding> out = new ArrayList<>();
    Map<Integer, SegmentReport> expected = byPosition(set.get(0));
    for (Checked c : set.subList(1, set.size())) {
      for (Map.Entry<Integer, SegmentReport> e : byPosition(c).entrySet()) {
        Double a = expected.get(e.getKey()) == null ? null : video(expected.get(e.getKey()));
        Double b = video(e.getValue());
        if (a != null && b != null && Math.abs(a - b) > ROUNDING && (e.getKey() > 0 || Math.abs(a - b) <= TimestampRules.TOLERANCE)) {
          out.add(new Finding(Severity.WARNING, "CMAF_SEGMENTS_NOT_ALIGNED", String.format(Locale.ROOT, "Segment %d of this quality starts at "
              + "%.3fs, but at %.3fs in the first one. In CMAF, all qualities have the same segment boundaries. Otherwise a picture is shown "
              + "twice or left out when the player changes.", e.getKey() + 1, b, a), e.getValue().uri(), null, "ISO/IEC 23000-19 §7.3.4"));
          break;
        }
      }
    }
    return out;
  }

  private static Double video(SegmentReport s) {
    return s.container().times().values().stream().filter(t -> t.type().equals("video")).findFirst()
        .map(t -> (double) t.start() / t.timescale()).orElse(null);
  }

  private static Map<Long, SegmentReport> bySequence(Checked c) {
    Map<Long, SegmentReport> out = new HashMap<>();
    c.segments().stream().filter(s -> s.container() != null).forEach(s -> out.putIfAbsent(s.sequence(), s));
    return out;
  }

  private static Map<Integer, SegmentReport> byPosition(Checked c) {
    Map<Long, SegmentReport> reports = bySequence(c);
    Map<Integer, SegmentReport> out = new java.util.TreeMap<>();
    List<MediaSegment> all = c.playlist().segments();
    for (int i = 0; i < all.size(); i++) {
      SegmentReport r = reports.get(all.get(i).sequence());
      if (r != null) {
        out.put(i, r);
      }
    }
    return out;
  }
}
