package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Whether all playlists of a live stream get new media at the same pace. One that gets less is missing the newest part, and a
 * player that changes to it stops there. Segments don't arrive at the same moment, so two of them more or less say nothing.
 */
public final class Pace {

  private static final double SEGMENTS = 2.5;
  /** How old the last load of a playlist may be, in target durations. Nobody knows what came after it. */
  private static final double RECENT = 1.5;

  /**
   * How much one playlist got.
   *
   * @param name    for people, such as {@code 1280x720}
   * @param target  its target duration, or null
   * @param seconds of new media since the first load
   * @param loaded  when it was loaded the last time, in milliseconds
   */
  public record Progress(String uri, String name, Long target, double seconds, long loaded, boolean ended) {}

  /** One playlist, and what it had when each of the others was loaded for the first time. */
  private static final class Line {
    final Progress first;
    Progress last;
    /** Seconds at the last load before another one joined, by its address. */
    final Map<String, Double> before = new HashMap<>();
    /** The same when the other one joined, as far as the first load after that tells: media can't come faster than time passes. */
    final Map<String, Double> after = new HashMap<>();
    /** Since when it is behind, or null. */
    Long behind;
    boolean told;

    Line(Progress first) {
      this.first = first;
      this.last = first;
    }

    /** What it got since both are loaded, at most. */
    double most(Line other) {
      return last.seconds() - before.getOrDefault(other.first.uri(), first.seconds());
    }

    /** What it got since both are loaded, at least. More than that time can't be new, it was only missing in an old copy. */
    double least(Line other) {
      String uri = other.first.uri();
      double start = !before.containsKey(uri) ? first.seconds() : after.getOrDefault(uri, last.seconds());
      double passed = (last.loaded() - Math.max(first.loaded(), other.first.loaded())) / 1000.0;
      return Math.max(0, Math.min(passed, last.seconds() - start));
    }
  }

  private final Map<String, Line> lines = new LinkedHashMap<>();

  private Line joined(Progress p) {
    for (Line other : lines.values()) {
      other.before.put(p.uri(), other.last.seconds());
    }
    return new Line(p);
  }

  /**
   * Call it after each load, with the playlist that was loaded. Returns a finding once, when it has been behind for a target
   * duration, or null. Servers that publish several segments at a time are not behind for as long.
   */
  public synchronized Finding loaded(Progress p) {
    Line line = lines.computeIfAbsent(p.uri(), uri -> joined(p));
    line.last = p;
    line.before.forEach((uri, before) -> line.after.computeIfAbsent(uri, u ->
        Math.max(before, p.seconds() - Math.max(0, p.loaded() - lines.get(u).first.loaded()) / 1000.0)));
    if (p.target() == null || p.ended() || line.told) {
      return null;
    }
    Line most = null;
    double missing = 0;
    for (Line other : lines.values()) {
      if (other == line || other.last.target() == null) {
        continue;
      }
      long target = Math.max(p.target(), other.last.target());
      double less = other.least(line) - line.most(other);
      if (less > SEGMENTS * target && less > missing && other.last.loaded() - p.loaded() <= RECENT * 1000 * target) {
        most = other;
        missing = less;
      }
    }
    if (most == null) {
      line.behind = null;
      return null;
    }
    if (line.behind == null) {
      line.behind = p.loaded();
    }
    if (p.loaded() - line.behind < 1000 * Math.max(p.target(), most.last.target())) {
      return null;
    }
    line.told = true;
    return new Finding(Severity.ERROR, "PLAYLIST_FALLS_BEHIND", "This playlist got " + Math.round(line.most(most)) + " s of new media while "
        + most.last.name() + " got " + Math.round(most.least(line)) + " s. Playback stops when the player needs the rest.", p.uri(), null,
        "RFC 8216 §6.2.2");
  }
}
