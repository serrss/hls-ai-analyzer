package ai.hlsanalyzer.report;

import ai.hlsanalyzer.play.Network;
import ai.hlsanalyzer.play.Playback;
import ai.hlsanalyzer.play.Simulation;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Draws one simulated connection: the quality of each segment while it was loading, and where playback stopped. */
final class PlaybackChart {

  private static final int WIDTH = 720;
  private static final int ROW = 22;

  private PlaybackChart() {}

  /**
   * An SVG picture that stretches to any width, with the times below. One row of {@link #ROW} pixels for each quality, the highest on
   * top. Time goes from left to right.
   */
  static String html(Simulation s, Playback p) {
    List<Simulation.Quality> qualities = s.qualities();
    Map<String, Integer> row = new HashMap<>();
    for (int i = 0; i < qualities.size(); i++) {
      row.put(qualities.get(i).name(), qualities.size() - 1 - i);
    }
    double end = p.loads().stream().mapToDouble(Playback.Load::to).max().orElse(0);
    end = Math.max(end, p.stalls().stream().mapToDouble(x -> x.at() + x.seconds()).max().orElse(0));
    end = Math.max(end, 1);
    int height = qualities.size() * ROW;
    StringBuilder b = new StringBuilder(String.format(Locale.ROOT, "<svg viewBox=\"0 0 %d %d\" height=\"%d\" preserveAspectRatio=\"none\" role=\"img\" aria-label=\"%s\">",
        WIDTH, height, height, HtmlRenderer.esc(summary(p))));
    for (Playback.Stall x : p.stalls()) {
      b.append(rect("stall", x.at() / end, (x.at() + x.seconds()) / end, 0, height));
    }
    if (p.startup() != null) {
      b.append(rect("wait", 0, p.startup() / end, 0, height));
    }
    for (int i = 0; i < qualities.size(); i++) {
      b.append(String.format(Locale.ROOT, "<line x1=\"0\" x2=\"%d\" y1=\"%d\" y2=\"%d\"/>", WIDTH, (i + 1) * ROW, (i + 1) * ROW));
    }
    for (Playback.Load l : p.loads()) {
      b.append(rect(l.abandoned() ? "gone" : "load", l.from() / end, l.to() / end, row.getOrDefault(l.quality(), 0) * ROW + 5, ROW - 10));
    }
    b.append("</svg><p>");
    double step = end > 400 ? 120 : end > 150 ? 60 : end > 60 ? 30 : 10;
    for (double t = 0; t < end - step / 4; t += step) {
      b.append(String.format(Locale.ROOT, "<span style=\"left:%.1f%%\">%d s</span>", t / end * 100, Math.round(t)));
    }
    return b.append("</p>").toString();
  }

  private static String rect(String type, double from, double to, int y, int height) {
    return String.format(Locale.ROOT, "<rect class=\"%s\" x=\"%.1f\" y=\"%d\" width=\"%.1f\" height=\"%d\"/>", type, from * WIDTH, y,
        Math.max(1, (to - from) * WIDTH - (type.equals("load") || type.equals("gone") ? 1 : 0)), height);
  }

  /** In one line, such as "starts after 1.2s, 2 stalls (7.5s), 2.4 Mbps on average". */
  static String summary(Playback p) {
    if (p.startup() == null) {
      return "never starts";
    }
    return String.format(Locale.ROOT, "starts after %.1fs, %s, %s on average", p.startup(), stalls(p), rate(p.kbps()))
        + (p.finished() ? "" : ", too slow to get to the end");
  }

  static String stalls(Playback p) {
    int n = p.stalls().size();
    return n == 0 ? "no stalls" : String.format(Locale.ROOT, "%d %s (%.1fs)", n, n == 1 ? "stall" : "stalls", p.stalled());
  }

  static String rate(double kbps) {
    return kbps >= 1000 ? String.format(Locale.ROOT, "%.1f Mbps", kbps / 1000) : Math.round(kbps) + " kbps";
  }

  /** How long each quality was on screen, such as "1280x720 85%, 640x360 15%". */
  static String shares(Playback p) {
    double all = p.watched().stream().mapToDouble(Playback.Watched::seconds).sum();
    return String.join(", ", p.watched().stream().filter(w -> w.seconds() >= all * 0.005)
        .map(w -> w.quality() + " " + Math.round(w.seconds() * 100 / all) + "%").toList());
  }

  /** What the simulation played. */
  static String headline(Simulation s) {
    List<Simulation.Quality> q = s.qualities();
    return (q.size() == 1 ? "One quality with " + rate(q.get(0).kbps()) : q.size() + " qualities from " + rate(q.get(0).kbps()) + " to "
        + rate(q.get(q.size() - 1).kbps()) + ", starting with " + s.first()) + ". " + Math.round(s.seconds()) + " s of the stream.";
  }

  /** The name of a connection, with its speed when the name doesn't tell. */
  static String name(Playback p) {
    for (Network n : Network.known()) {
      if (n.name().equals(p.network()) && n.steady()) {
        return n.name() + " (" + rate(n.spans().get(0).kbps()) + ")";
      }
    }
    return p.network();
  }
}
