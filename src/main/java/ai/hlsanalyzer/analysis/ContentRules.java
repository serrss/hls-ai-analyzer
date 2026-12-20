package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TimestampRules.Checked;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.probe.Content;
import ai.hlsanalyzer.probe.Content.Frames;
import ai.hlsanalyzer.probe.ProbeResult.KeyFrames;
import ai.hlsanalyzer.probe.ProbeResult.StreamInfo;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * What viewers see and hear: a picture that stays black or still, silence, broken data, and qualities that don't show the
 * same thing at the same time. Nothing in a playlist tells any of that.
 */
final class ContentRules {

  /** One playlist with its decoded segments, and how a person calls it. */
  record Decoded(String name, Checked checked, Rendition rendition) {}

  private ContentRules() {}

  // ---------------------------------------------------------------- one playlist

  static List<Finding> playlist(Checked c) {
    List<Finding> out = new ArrayList<>();
    String source = c.playlist().uri() == null ? "(input)" : c.playlist().uri().toString();
    List<SegmentReport> seen = c.segments().stream().filter(s -> s.content() != null).toList();
    all(out, seen, s -> s.content().frames() != null, s -> s.content().allBlack(), "PICTURE_BLACK", "The picture is black", source);
    all(out, seen, s -> s.content().frames() != null, s -> s.content().allFrozen(), "PICTURE_FROZEN", "The picture doesn't move",
        source);
    all(out, seen, s -> s.content().silent() != null, s -> s.content().silent(), "SOUND_SILENT", "The sound is silent", source);

    List<SegmentReport> broken = seen.stream().filter(s -> s.content().damage() > 0).toList();
    if (!broken.isEmpty()) {
      SegmentReport first = broken.get(0);
      out.add(new Finding(Severity.ERROR, "MEDIA_DAMAGED", "Parts of the media are broken in " + of(broken.size(), seen.size())
          + ". In this one, the decoder complains " + times(first.content().damage()) + ", first with \""
          + cut(first.content().firstError()) + "\". Viewers see blocks or hear clicks.", first.uri(), null, null));
    }
    return out;
  }

  /** The beginning and the end of a film may be black and silent, so one segment alone doesn't say much. */
  private static void all(List<Finding> out, List<SegmentReport> seen, Predicate<SegmentReport> has, Predicate<SegmentReport> bad,
                          String code, String what, String source) {
    List<SegmentReport> able = seen.stream().filter(has).toList();
    long n = able.stream().filter(bad).count();
    if (n == 0) {
      return;
    }
    boolean every = n == able.size() && n > 1;
    out.add(new Finding(every ? Severity.WARNING : Severity.INFO, code, what + " from beginning to end in "
        + (every ? "all " + n + " checked segments" : of(n, able.size())) + "."
        + (every ? "" : able.size() == 1 ? " To look at more of them, use --segments 5 --sample spread." : ""), source, null, null));
  }

  private static String of(long n, int all) {
    return all == 1 ? "the checked segment" : n == all ? "all " + all + " checked segments" : n + " of " + all + " checked segments";
  }

  private static String times(int n) {
    return n == 1 ? "once" : n + " times";
  }

  private static String cut(String s) {
    return s == null ? "" : s.length() > 120 ? s.substring(0, 120) : s;
  }

  // ---------------------------------------------------------------- between playlists

  static List<Finding> across(List<Decoded> variants, List<Decoded> renditions) {
    List<Finding> out = new ArrayList<>();
    pictures(variants, out);
    Map<String, List<Decoded>> alike = new LinkedHashMap<>();
    for (Decoded d : variants) {
      alike.computeIfAbsent("variant|" + channels(d), k -> new ArrayList<>()).add(d);
    }
    for (Decoded d : renditions) {
      if (d.rendition() != null) {
        alike.computeIfAbsent(d.rendition().attributes().getOrNull("LANGUAGE") + "|" + d.rendition().name() + "|" + channels(d), k -> new ArrayList<>()).add(d);
      }
    }
    alike.values().forEach(g -> loudness(g, out));
    return out;
  }

  private static Integer channels(Decoded d) {
    return d.checked().segments().stream().filter(s -> s.probe() != null).flatMap(s -> s.probe().ofType("audio").stream())
        .map(StreamInfo::channels).filter(Objects::nonNull).findFirst().orElse(null);
  }

  /** Steps between qualities that people notice when the player changes from one to the other. */
  private static final double LOUDNESS_STEP = 3 - 1e-6; // sums of decimal numbers are a little more or less

  private static void loudness(List<Decoded> group, List<Finding> out) {
    List<Decoded> heard = group.stream().filter(d -> loudness(d) != null).toList();
    // The one that most others are like, so the odd one out is the one that is reported.
    Decoded first = null;
    long most = -1;
    for (Decoded d : heard) {
      long alike = heard.stream().filter(o -> Math.abs(loudness(o) - loudness(d)) < LOUDNESS_STEP).count();
      if (alike > most) {
        most = alike;
        first = d;
      }
    }
    for (Decoded d : heard) {
      if (d == first) {
        continue;
      }
      double step = loudness(d) - loudness(first);
      if (Math.abs(step) >= LOUDNESS_STEP && sameTimes(first, d)) {
        out.add(new Finding(Severity.WARNING, "LOUDNESS_DIFFERS", String.format("The sound is %.1f LU %s than in %s (%.1f instead "
            + "of %.1f LUFS). It changes suddenly when the player changes the quality.", Math.abs(step), step > 0 ? "louder" : "quieter",
            first.name(), loudness(d), loudness(first)), source(d), null, null));
      }
    }
  }

  /** Of all checked segments together, or null when one of them is silent or has no sound. */
  private static Double loudness(Decoded d) {
    double power = 0;
    int n = 0;
    for (SegmentReport s : d.checked().segments()) {
      if (s.content() == null || s.content().loudness() == null) {
        return null;
      }
      power += Math.pow(10, s.content().loudness() / 10);
      n++;
    }
    return n == 0 ? null : 10 * Math.log10(power / n);
  }

  /** The same parts of the content. In live streams, the first segments of two playlists may be different ones. */
  private static boolean sameTimes(Decoded a, Decoded b) {
    List<SegmentReport> x = a.checked().segments();
    List<SegmentReport> y = b.checked().segments();
    if (x.size() != y.size()) {
      return false;
    }
    for (int i = 0; i < x.size(); i++) {
      Double p = TimestampRules.start(x.get(i));
      Double q = TimestampRules.start(y.get(i));
      if (p != null && q != null ? Math.abs(TimestampRules.difference(p, q, y.get(i))) > 1 : a.checked().playlist().isLive()) {
        return false;
      }
      if (x.get(i).extinf() != null && y.get(i).extinf() != null && Math.abs(x.get(i).extinf() - y.get(i).extinf()) > 1) {
        return false;
      }
    }
    return true;
  }

  private static String source(Decoded d) {
    return d.checked().playlist().uri() == null ? "(input)" : d.checked().playlist().uri().toString();
  }

  // ---------------------------------------------------------------- do all qualities show the same picture?

  /** In steps of 1/8 second. */
  private static final int MAX_SHIFT = 4 * Frames.PER_SECOND;
  private static final int MIN_SHIFT = Frames.PER_SECOND / 2;
  /** Pictures that both qualities must have at the same time: two seconds. */
  private static final int MIN_PICTURES = 2 * Frames.PER_SECOND;

  /**
   * How one quality's pictures fit another's.
   *
   * @param shift how many steps later the second one shows the same, 0 when both are in step
   * @param other whether it shows something else altogether
   */
  record Match(int shift, boolean other) {
    boolean agrees() {
      return shift == 0 && !other;
    }
  }

  private static void pictures(List<Decoded> variants, List<Finding> out) {
    List<Decoded> list = variants.stream().filter(d -> d.checked().segments().stream()
        .anyMatch(s -> s.content() != null && s.content().frames() != null && TimestampRules.start(s) != null)).toList();
    List<List<Shown>> shown = list.stream().map(ContentRules::shown).toList();
    Match[][] matches = new Match[list.size()][list.size()];
    int reference = 0;
    double most = -1;
    for (int i = 0; i < list.size(); i++) {
      double agree = 1 - blackShare(list.get(i)); // between two that fit equally well, the one that shows more
      for (int j = 0; j < list.size(); j++) {
        matches[i][j] = i == j ? null : i < j ? match(shown.get(i), shown.get(j)) : inverse(matches[j][i]);
        agree += matches[i][j] != null && matches[i][j].agrees() ? 1 : 0;
      }
      if (agree > most) { // the one that most others agree with, so the odd one out is the one that is reported
        most = agree;
        reference = i;
      }
    }
    for (int j = 0; j < list.size(); j++) {
      String name = list.get(reference).name();
      int black = j == reference ? 0 : onlyBlack(shown.get(reference), shown.get(j));
      if (black >= Frames.PER_SECOND) {
        out.add(new Finding(Severity.ERROR, "VARIANT_PICTURE_DIFFERS", String.format("This quality is black for %.1fs in which %s "
            + "shows a picture.", black / (double) Frames.PER_SECOND, name), source(list.get(j)), null, "RFC 8216 §6.2.4"));
      }
      Match m = matches[reference][j];
      if (m == null || m.agrees()) {
        continue;
      }
      out.add(m.other()
          ? new Finding(Severity.ERROR, "VARIANT_PICTURE_DIFFERS", "This quality shows something else than " + name
              + " at the same time. Viewers land in another picture when the player changes the quality.", source(list.get(j)), null,
              "RFC 8216 §6.2.4")
          : new Finding(Severity.ERROR, "VARIANT_PICTURE_SHIFTED", String.format("This quality shows the same picture %.1fs %s than %s, "
              + "although the timestamps are the same. Viewers see a part twice, or miss one, when the player changes the quality.",
              Math.abs(m.shift()) / (double) Frames.PER_SECOND, m.shift() > 0 ? "later" : "earlier", name), source(list.get(j)), null, "RFC 8216 §6.2.4"));
    }
  }

  private static double blackShare(Decoded d) {
    double all = 0;
    double black = 0;
    for (SegmentReport s : d.checked().segments()) {
      if (s.content() != null && s.content().frames() != null) {
        all += s.content().frames().count() / (double) Frames.PER_SECOND;
        black += s.content().black();
      }
    }
    return all == 0 ? 1 : Math.min(1, black / all);
  }

  /** How many pictures of {@code b} are black at a time at which {@code a} shows something. */
  private static int onlyBlack(List<Shown> a, List<Shown> b) {
    int n = 0;
    for (Shown x : a) {
      for (Shown y : b) {
        int offset = offset(x, y);
        for (int k = Math.max(0, -offset); k < y.pictures().length && k + offset < x.pictures().length; k++) {
          n += x.pictures()[k + offset] != null && y.pictures()[k] == null && y.segment().content().frames().black(k) ? 1 : 0;
        }
      }
    }
    return n;
  }

  /**
   * Which picture of {@code x} belongs to the first one of {@code y}. Out of reach when they are far apart, or in different
   * parts: the timestamps may start again at each discontinuity.
   */
  private static int offset(Shown x, Shown y) {
    if (x.part() != y.part()) {
      return 1_000_000;
    }
    double apart = TimestampRules.difference(y.start(), x.start(), y.segment()) * Frames.PER_SECOND;
    return Math.abs(apart) > 100_000 ? 1_000_000 : (int) Math.round(apart);
  }

  private static Match inverse(Match m) {
    return m == null ? null : new Match(-m.shift(), m.other());
  }

  /** The pictures of one segment, made comparable: without brightness and contrast. Null for a flat one. */
  private record Shown(double start, long part, SegmentReport segment, float[][] pictures) {}

  private static List<Shown> shown(Decoded d) {
    List<Shown> out = new ArrayList<>();
    Map<Long, Long> parts = new HashMap<>();
    long part = d.checked().playlist().discontinuitySequence();
    for (MediaSegment s : d.checked().playlist().segments()) {
      part += s.discontinuity() ? 1 : 0;
      parts.put(s.sequence(), part);
    }
    for (SegmentReport s : d.checked().segments()) {
      Frames f = s.content() == null ? null : s.content().frames();
      KeyFrames keys = s.probe() == null ? null : s.probe().keyFrames();
      // The first picture is the one at the start only when the segment starts with a key frame. And when the sound starts much
      // earlier or later, the start may be the sound's.
      if (f != null && TimestampRules.start(s) != null && TimestampRules.apart(s) < 0.4 && (keys == null || keys.atStart())) {
        float[][] all = new float[f.count()][];
        for (int i = 0; i < all.length; i++) {
          all[i] = normalized(f, i);
        }
        out.add(new Shown(TimestampRules.start(s), parts.getOrDefault(s.sequence(), 0L), s, all));
      }
    }
    return out;
  }

  private static final int W = Frames.WIDTH / 2;
  private static final int H = Frames.HEIGHT / 2;
  /** Pictures with less contrast than this (in steps of brightness) are the same gray everywhere. */
  private static final double FLAT = 4;

  private static float[] normalized(Frames f, int frame) {
    float[] v = new float[W * H];
    double sum = 0;
    for (int y = 0; y < H; y++) {
      for (int x = 0; x < W; x++) {
        int at = frame * Frames.SIZE + 2 * y * Frames.WIDTH + 2 * x;
        byte[] p = f.pixels();
        float mean = ((p[at] & 0xFF) + (p[at + 1] & 0xFF) + (p[at + Frames.WIDTH] & 0xFF) + (p[at + Frames.WIDTH + 1] & 0xFF)) / 4f;
        v[y * W + x] = mean;
        sum += mean;
      }
    }
    double mean = sum / v.length;
    double squares = 0;
    for (int i = 0; i < v.length; i++) {
      v[i] -= (float) mean;
      squares += v[i] * v[i];
    }
    if (Math.sqrt(squares / v.length) < FLAT) {
      return null;
    }
    float length = (float) Math.sqrt(squares);
    for (int i = 0; i < v.length; i++) {
      v[i] /= length;
    }
    return v;
  }

  /** Null when both have too little in common to say anything. */
  private static Match match(List<Shown> a, List<Shown> b) {
    Double now = likeness(a, b, 0);
    if (now == null) {
      return null;
    }
    int best = 0;
    double most = now;
    for (int d = 1; d <= MAX_SHIFT; d++) {
      for (int shift : new int[] {d, -d}) {
        Double l = likeness(a, b, shift);
        if (l != null && l > most + 0.002) {
          most = l;
          best = shift;
        }
      }
    }
    if (most < 0.5) {
      return new Match(0, true);
    }
    // Two encoders never make the same pixels, but in step they are alike to about one percent. A still scene looks alike
    // at any time, so the pictures must fit much better at the other time.
    boolean shifted = Math.abs(best) >= MIN_SHIFT && most >= 0.95 && 1 - now >= 0.02 && 1 - most <= (1 - now) / 5;
    return new Match(shifted ? best : 0, false);
  }

  /** How alike the pictures are, up to 1, when {@code b} shows them {@code shift} steps later than {@code a}. */
  private static Double likeness(List<Shown> a, List<Shown> b, int shift) {
    double sum = 0;
    int n = 0;
    for (Shown x : a) {
      for (Shown y : b) {
        int offset = offset(x, y) - shift;
        for (int k = Math.max(0, -offset); k < y.pictures().length && k + offset < x.pictures().length; k++) {
          float[] p = x.pictures()[k + offset];
          float[] q = y.pictures()[k];
          if (p == null || q == null) {
            continue;
          }
          float dot = 0;
          for (int i = 0; i < p.length; i++) {
            dot += p[i] * q[i];
          }
          sum += dot;
          n++;
        }
      }
    }
    return n < MIN_PICTURES ? null : sum / n;
  }
}
