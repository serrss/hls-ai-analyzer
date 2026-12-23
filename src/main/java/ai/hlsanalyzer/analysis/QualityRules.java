package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.PictureQuality.Step;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.probe.Ffprobe;
import ai.hlsanalyzer.probe.MediaFiles;
import ai.hlsanalyzer.probe.ProbeResult.StreamInfo;
import ai.hlsanalyzer.probe.QualityMeter;
import ai.hlsanalyzer.probe.QualityMeter.Metric;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Does each step of the ladder look better than the one below, for what it costs? */
final class QualityRules {

  /** One quality with its checked segments. */
  record Quality(String name, Variant variant, TimestampRules.Checked checked) {}

  private QualityRules() {}

  // ---------------------------------------------------------------- measuring

  /** The same moment in two qualities. */
  private record Pair(SegmentReport best, SegmentReport other) {}

  /**
   * @param jobs how many comparisons may run at the same time
   * @return null when there was nothing to compare. Then {@code notes} says why.
   */
  static PictureQuality measure(List<Quality> all, MediaFiles files, QualityMeter meter, int jobs, Consumer<String> progress, List<String> notes) {
    Map<String, List<Quality>> ladders = new LinkedHashMap<>();
    boolean hdr = false;
    for (Quality q : all) {
      StreamInfo video = video(q);
      if (video == null || video.width() == null || video.height() == null || video.width() < 2 || video.height() < 2) {
        continue;
      }
      String range = q.variant() == null ? null : q.variant().attributes().getOrNull("VIDEO-RANGE");
      if (range != null && !range.equals("SDR")) {
        hdr = true;
        continue;
      }
      ladders.computeIfAbsent(video.codec() == null ? "unknown" : video.codec(), k -> new ArrayList<>()).add(q);
    }
    if (hdr) {
      notes.add("--quality: HDR qualities were left out, because the metrics are made for SDR.");
    }
    List<Step> steps = new ArrayList<>();
    ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, jobs));
    try {
      for (Map.Entry<String, List<Quality>> ladder : ladders.entrySet()) {
        if (ladder.getValue().size() > 1) {
          steps.addAll(ladder(ladder.getKey(), ladder.getValue(), files, meter, pool, progress, notes));
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted", e);
    } finally {
      pool.shutdownNow();
    }
    if (steps.isEmpty()) {
      notes.add("--quality: there were no two qualities with the same codec whose pictures could be compared.");
      return null;
    }
    return new PictureQuality(meter.metric().name(), List.copyOf(steps));
  }

  private static List<Step> ladder(String codec, List<Quality> list, MediaFiles files, QualityMeter meter, ExecutorService pool,
                                   Consumer<String> progress, List<String> notes) throws InterruptedException {
    Quality best = list.stream().max(Comparator.<Quality>comparingInt(q -> video(q).height()).thenComparingDouble(q -> kbps(q.checked().segments()))).orElseThrow();
    Map<Quality, List<Pair>> pairs = new LinkedHashMap<>();
    List<String> without = new ArrayList<>();
    for (Quality q : list) {
      List<Pair> p = pairs(best, q, files);
      if (p.isEmpty()) {
        without.add(q.name());
      } else {
        pairs.put(q, p);
      }
    }
    // Scenes differ in how hard they are to encode, so each quality is judged by the same ones.
    List<SegmentReport> common = best.checked().segments().stream()
        .filter(s -> pairs.values().stream().allMatch(p -> p.stream().anyMatch(x -> x.best() == s))).toList();
    pairs.values().forEach(p -> p.removeIf(x -> !common.contains(x.best())));
    if (!without.isEmpty()) {
      notes.add("--quality: " + String.join(", ", without) + (without.size() == 1 ? " was" : " were") + " left out, because no checked segment starts at the "
          + "same time as in " + best.name() + ", or none could be read.");
    }
    if (pairs.size() < 2 || common.isEmpty()) {
      return List.of();
    }
    Map<Quality, List<Future<Double>>> running = new LinkedHashMap<>();
    StreamInfo size = video(best);
    pairs.forEach((q, list2) -> running.put(q, list2.stream().map(p -> pool.submit(() -> {
      progress.accept("picture quality of " + q.name() + ", segment " + p.other().sequence());
      return meter.measure(files.get(q.checked().playlist().uri(), p.other().sequence()), files.get(best.checked().playlist().uri(), p.best().sequence()),
          size.width(), size.height(), Math.min(rate(size), rate(video(q))));
    })).toList()));
    List<Step> steps = new ArrayList<>();
    for (Map.Entry<Quality, List<Future<Double>>> e : running.entrySet()) {
      Quality q = e.getKey();
      double sum = 0;
      try {
        for (Future<Double> f : e.getValue()) {
          sum += f.get();
        }
      } catch (ExecutionException x) {
        if (x.getCause() instanceof Ffprobe.ProbeException p) {
          notes.add("--quality: " + q.name() + " was left out: " + p.getMessage() + ".");
          if (q == best) {
            return List.of();
          }
          continue;
        }
        throw new IllegalStateException(x.getCause());
      }
      StreamInfo v = video(q);
      steps.add(new Step(q.name(), q.checked().playlist().uri().toString(), codec, v.width(), v.height(),
          Math.round(kbps(pairs.get(q).stream().map(Pair::other).toList())), round(sum / e.getValue().size(), meter.metric()), q == best, common.size()));
    }
    steps.sort(Comparator.comparingDouble(Step::bitrateKbps).thenComparingDouble(Step::score));
    return steps.size() < 2 ? List.of() : steps;
  }

  private static double round(double score, Metric metric) {
    double digits = metric == Metric.VMAF ? 100 : 100_000;
    return Math.round(score * digits) / digits;
  }

  static StreamInfo video(Quality q) {
    return q.checked().segments().stream().filter(s -> s.probe() != null).flatMap(s -> s.probe().ofType("video").stream()).findFirst().orElse(null);
  }

  /** Of all segments together. */
  private static double kbps(List<SegmentReport> segments) {
    double bits = 0;
    double seconds = 0;
    for (SegmentReport s : segments) {
      if (s.bytes() != null && s.extinf() != null && s.extinf() > 0) {
        bits += s.bytes() * 8.0;
        seconds += s.extinf();
      }
    }
    return seconds == 0 ? 0 : bits / seconds / 1000;
  }

  /** "30000/1001" as a number, or 25 when it isn't known. */
  static double rate(StreamInfo v) {
    String r = v.frameRate() == null ? "" : v.frameRate();
    try {
      int slash = r.indexOf('/');
      double d = slash < 0 ? Double.parseDouble(r) : Double.parseDouble(r.substring(0, slash)) / Double.parseDouble(r.substring(slash + 1));
      return d > 0 && d <= 240 ? d : 25;
    } catch (NumberFormatException e) {
      return 25;
    }
  }

  private static List<Pair> pairs(Quality best, Quality other, MediaFiles files) {
    List<Pair> out = new ArrayList<>();
    Map<Long, Long> x = parts(best);
    Map<Long, Long> y = parts(other);
    for (SegmentReport a : best.checked().segments()) {
      for (SegmentReport b : other.checked().segments()) {
        if (usable(best, a, files) && usable(other, b, files) && x.getOrDefault(a.sequence(), 0L).equals(y.getOrDefault(b.sequence(), 0L))
            && Math.abs(TimestampRules.difference(TimestampRules.start(a), TimestampRules.start(b), a)) < 0.1
            && a.extinf() != null && b.extinf() != null && Math.abs(a.extinf() - b.extinf()) < 0.1) {
          out.add(new Pair(a, b));
          break;
        }
      }
    }
    return out;
  }

  /** The timestamps may start again at each discontinuity. */
  private static Map<Long, Long> parts(Quality q) {
    Map<Long, Long> parts = new HashMap<>();
    long part = q.checked().playlist().discontinuitySequence();
    for (MediaSegment s : q.checked().playlist().segments()) {
      part += s.discontinuity() ? 1 : 0;
      parts.put(s.sequence(), part);
    }
    return parts;
  }

  /** Without a key frame at the start, ffmpeg begins later, and with another picture than in the other quality. */
  private static boolean usable(Quality q, SegmentReport s, MediaFiles files) {
    Path file = files.get(q.checked().playlist().uri(), s.sequence());
    return file != null && TimestampRules.start(s) != null && (s.probe().keyFrames() == null || s.probe().keyFrames().atStart());
  }

  // ---------------------------------------------------------------- judging

  /** Less than this is an accident of the bitrate, and not a step. */
  private static final double COSTS_MORE = 1.15;
  private static final double COSTS_MUCH_MORE = 1.25;
  /** Fewer segments can all be from one scene. */
  private static final int ENOUGH = 3;

  /** @param rates pictures per second of each quality, by the address of its playlist */
  static List<Finding> check(PictureQuality measured, Map<String, Double> rates, List<String> notes) {
    boolean vmaf = measured.metric().equals("VMAF");
    double same = vmaf ? 1 : 0;
    List<Finding> out = new ArrayList<>();
    Map<String, List<Step>> ladders = new LinkedHashMap<>();
    measured.variants().forEach(s -> ladders.computeIfAbsent(s.codec(), k -> new ArrayList<>()).add(s));
    for (List<Step> ladder : ladders.values()) {
      double low = ladder.stream().mapToDouble(Step::score).min().orElse(0);
      double high = ladder.stream().mapToDouble(Step::score).max().orElse(0);
      if (high - low < (vmaf ? 3 : 0.01)) {
        notes.add("--quality: all " + ladder.get(0).codec() + " qualities look almost the same in the checked segments. These may be too simple to judge, such as a "
            + "title or a black picture. --segments 5 --sample spread looks at more of them.");
        continue;
      }
      for (int i = 1; i < ladder.size(); i++) {
        Step s = ladder.get(i);
        Step cheaper = null; // the cheapest one that looks as good
        for (int j = i - 1; j >= 0; j--) {
          Step c = ladder.get(j);
          if (c.bitrateKbps() > 0 && s.bitrateKbps() >= c.bitrateKbps() * COSTS_MORE && s.score() - c.score() <= same && !smoother(s, c, rates)) {
            cheaper = c;
          }
        }
        if (cheaper != null) {
          double less = cheaper.score() - s.score();
          out.add(new Finding(s.segments() >= ENOUGH ? Severity.WARNING : Severity.INFO, "QUALITY_NOT_BETTER", String.format(Locale.ROOT, "This quality uses %.0f%% more "
              + "bandwidth than %s (%s instead of %s) and looks %s: %s %s instead of %s in %s.%s", (s.bitrateKbps() / cheaper.bitrateKbps() - 1) * 100, cheaper.name(),
              rate(s), rate(cheaper), less > same ? "worse" : "no better", measured.metric(), measured.score(s), measured.score(cheaper),
              s.segments() == 1 ? "one segment" : s.segments() + " segments", vmaf && less > 20
                  ? " So much less can also mean that it shows another picture, which --content finds out." : ""), s.uri(), null, null));
          continue;
        }
        Step below = ladder.get(i - 1);
        if (vmaf && below.bitrateKbps() > 0 && s.bitrateKbps() >= below.bitrateKbps() * COSTS_MUCH_MORE && s.score() - below.score() < 3 && !smoother(s, below, rates)) {
          out.add(new Finding(Severity.INFO, "QUALITY_GAIN_SMALL", String.format(Locale.ROOT, "This quality uses %.0f%% more bandwidth than %s (%s instead of %s), but it "
              + "gains only %.1f points of VMAF, which few viewers will notice. The ladder could do without one of them.",
              (s.bitrateKbps() / below.bitrateKbps() - 1) * 100, below.name(), rate(s), rate(below), s.score() - below.score()), s.uri(), null, null));
        }
      }
    }
    return out;
  }

  /** More pictures per second cost more, and neither metric sees what they are good for. */
  private static boolean smoother(Step s, Step than, Map<String, Double> rates) {
    return rates.getOrDefault(s.uri(), 0.0) > rates.getOrDefault(than.uri(), 0.0) * 1.2;
  }

  private static String rate(Step s) {
    return s.bitrateKbps() >= 1000 ? String.format(Locale.ROOT, "%.1f Mbps", s.bitrateKbps() / 1000) : String.format(Locale.ROOT, "%.0f kbps", s.bitrateKbps());
  }
}
