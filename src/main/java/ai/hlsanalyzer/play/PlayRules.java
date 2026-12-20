package ai.hlsanalyzer.play;

import ai.hlsanalyzer.play.Ladder.Quality;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.List;

/** What a simulation says about the stream. Connections that come and go stop any stream, so only steady ones count. */
public final class PlayRules {

  /** A start that takes longer than this is worth a hint, when another first variant would save that many seconds. */
  private static final double SLOW_START = 3;
  private static final double SAVES = 2;
  /** BANDWIDTH is what the largest segment needs, rounded somehow. */
  private static final double MORE = 1.05;

  private PlayRules() {}

  /** @param source the playlist that the findings are about */
  public static List<Finding> check(Ladder ladder, Network network, Playback p, String source) {
    List<Finding> out = new ArrayList<>();
    if (ladder.qualities().isEmpty() || !network.steady()) {
      return out;
    }
    double speed = network.spans().get(0).kbps();
    Quality lowest = ladder.qualities().get(0);
    if (p.startup() == null || !p.stalls().isEmpty() || !p.finished()) {
      boolean fits = lowest.kbps() <= Player.usable(speed, network.latency(), lowest) * Player.KEEP;
      boolean waits = !fits && lowest.kbps() <= speed * Player.KEEP;
      String stops = p.startup() == null ? "playback never starts" : p.stalls().isEmpty() ? "playback doesn't get to the end"
          : p.stalls().size() == 1 ? "playback stops once, for " + seconds(p.stalled())
          : "playback stops " + p.stalls().size() + " times, for " + seconds(p.stalled()) + " in total";
      if (fits && !larger(ladder, p)) {
        return out; // not because of the size of segments. A player may also load something twice, when qualities are cut at different times
      }
      out.add(fits
          ? new Finding(Severity.WARNING, "PLAYBACK_STALLS", "On a steady connection with " + rate(speed) + ", " + stops
              + (ladder.qualities().size() == 1 ? "." : ", although the lowest quality is declared with " + rate(lowest.kbps()) + ".")
              + " Look for segments that are much larger than the declared bandwidth.", source, null, "RFC 8216 §4.3.4.2")
          : new Finding(Severity.INFO, "CONNECTION_TOO_SLOW", "With " + rate(speed) + ", " + stops + ". The lowest quality needs "
              + rate(lowest.kbps()) + (waits ? ", and each of its segments first waits " + seconds(network.latency()) + " for an answer." : "."),
              source, null, null));
    }
    if (p.startup() != null && p.startup() > SLOW_START && ladder.first() > 0) {
      int better = 0;
      for (int q = 0; q < ladder.first(); q++) {
        better = ladder.qualities().get(q).kbps() <= speed * Player.RAISE ? q : better;
      }
      Playback other = Player.play(ladder, better, network);
      if (other.startup() != null && p.startup() - other.startup() >= SAVES) {
        Quality first = ladder.qualities().get(ladder.first());
        Quality instead = ladder.qualities().get(better);
        out.add(new Finding(Severity.INFO, "STARTUP_SLOW", "With " + rate(speed) + ", the first picture takes " + seconds(p.startup())
            + ", because the first variant in the playlist needs " + rate(first.kbps()) + ". If " + instead.name() + " (" + rate(instead.kbps())
            + ") came first, it would take " + seconds(other.startup()) + ". Many players start with the first one.", source, null, null));
      }
    }
    return out;
  }

  /** Whether the player loaded a segment that needs more than its quality declares. */
  private static boolean larger(Ladder ladder, Playback p) {
    for (Playback.Load l : p.loads()) {
      for (Quality q : ladder.qualities()) {
        if (q.name().equals(l.quality()) && q.pieces().stream().anyMatch(x -> x.end() > l.at() + 0.01 && x.at() < l.at() + 0.01
            && x.bytes() * 8 / 1000 / x.seconds() > q.kbps() * MORE)) {
          return true;
        }
      }
    }
    return false;
  }

  static String rate(double kbps) {
    return kbps >= 1000 ? tenth(kbps / 1000) + " Mbps" : Math.round(kbps) + " kbps";
  }

  private static String seconds(double s) {
    return tenth(s) + "s";
  }

  /** With one digit, and the same one in the JavaScript module. */
  private static String tenth(double v) {
    long t = Math.round(v * 10);
    return t / 10 + "." + t % 10;
  }
}
