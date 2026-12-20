package ai.hlsanalyzer.validate;

import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import java.util.List;

/**
 * The real bitrates of a media playlist whose segments are byte ranges. Their sizes are in the playlist, so nothing has to
 * be downloaded.
 *
 * @param average bits per second of all segments together
 * @param peak    the highest bitrate of neighboring segments that last 0.5 to 1.5 target durations together (RFC 8216 §4.1)
 */
public record Bitrates(double average, double peak) {

  /** Enough for 0.1 s segments. Without a limit, very short ones would take forever. */
  private static final int MAX_NEIGHBORS = 100;

  public Bitrates plus(Bitrates other) {
    return new Bitrates(average + other.average, peak + other.peak);
  }

  /** Returns null when a size, a duration or the target duration is missing. */
  public static Bitrates of(Playlist p) {
    List<MediaSegment> all = p.segments();
    Long target = p.targetDuration();
    if (all.isEmpty() || target == null || target <= 0
        || all.stream().anyMatch(s -> s.byteRange() == null || s.duration() == null || !(s.duration() > 0) || s.gap())) {
      return null;
    }
    double bits = 0;
    double seconds = 0;
    double peak = 0;
    for (int i = 0; i < all.size(); i++) {
      bits += all.get(i).byteRange().length() * 8.0;
      seconds += all.get(i).duration();
      double b = 0;
      double s = 0;
      for (int k = i; k < all.size() && k < i + MAX_NEIGHBORS; k++) {
        b += all.get(k).byteRange().length() * 8.0;
        s += all.get(k).duration();
        if (s > 1.5 * target) {
          break;
        }
        if (s >= 0.5 * target) {
          peak = Math.max(peak, b / s);
        }
      }
    }
    double average = bits / seconds;
    return new Bitrates(average, Math.max(average, peak));
  }
}
