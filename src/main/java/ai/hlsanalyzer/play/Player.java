package ai.hlsanalyzer.play;

import ai.hlsanalyzer.play.Ladder.Piece;
import ai.hlsanalyzer.play.Ladder.Quality;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A model of a player that changes the quality with the connection. It starts with the first variant, keeps 30 seconds in the
 * buffer, measures how fast segments arrive, and picks the highest quality that fits. It gives up on a segment that would come
 * too late and takes a smaller one. Real players do the same in their own ways, so the numbers are an estimate. The same stream
 * and connection always give the same result.
 */
public final class Player {

  private static final double STEP = 0.05;
  static final double BUFFER = 30;
  /** The measured speed isn't used up to the last bit, and less of it when the quality goes up. */
  static final double KEEP = 0.95;
  static final double RAISE = 0.7;
  private static final double FAST = 3;
  private static final double SLOW = 9;
  /** Nobody waits for longer than this, and a single segment may claim to last for years. */
  private static final double MAX_TIME = 3600;

  private final Ladder ladder;
  private final Network network;

  private double now;
  private double loadedTo;
  private double played;
  private boolean playing;
  private Double startup;
  private double stoppedAt;
  private final Average fast = new Average(FAST);
  private final Average slow = new Average(SLOW);
  private final List<Playback.Stall> stalls = new ArrayList<>();
  private final List<Playback.Load> loads = new ArrayList<>();
  private final List<Double> kbps = new ArrayList<>(); // of each load
  private double wasted;

  private Player(Ladder ladder, Network network) {
    this.ladder = ladder;
    this.network = network;
  }

  /** @param first with which quality to start */
  public static Playback play(Ladder ladder, int first, Network network) {
    return new Player(ladder, network).run(first);
  }

  public static Playback play(Ladder ladder, Network network) {
    return play(ladder, ladder.first(), network);
  }

  private Playback run(int first) {
    double end = ladder.qualities().stream().mapToDouble(Quality::seconds).min().orElse(0);
    double limit = Math.min(end * 3 + 120, MAX_TIME);
    int quality = first;
    Piece next = end <= 0 ? null : piece(quality);
    while (next != null && now < limit) {
      if (loadedTo - played >= BUFFER) {
        tick();
        continue;
      }
      double from = now;
      int instead = load(quality, next, limit);
      boolean complete = instead < 0;
      double fresh = Math.max(0, next.end() - loadedTo);
      if (now >= limit && !complete) {
        break;
      }
      loads.add(new Playback.Load(name(quality), round(from), round(now), round(Math.max(next.at(), loadedTo)), round(fresh),
          Math.round(complete ? next.bytes() : got), !complete));
      kbps.add(next.bytes() * 8 / 1000 / next.seconds());
      if (complete) {
        loadedTo = next.end();
        start();
        quality = choose(quality);
      } else {
        wasted += got;
        quality = instead;
      }
      next = loadedTo >= end - 1e-6 ? null : piece(quality);
    }
    boolean finished = next == null && end > 0;
    if (finished) {
      played = loadedTo;
    } else if (startup != null && !playing && now - stoppedAt > STEP / 2) {
      stalls.add(new Playback.Stall(round(stoppedAt), round(now - stoppedAt)));
    }
    return result(finished);
  }

  private String name(int quality) {
    return ladder.qualities().get(quality).name();
  }

  /** The segment that has what comes after the buffer. Qualities may be cut at different times. */
  private Piece piece(int quality) {
    for (Piece p : ladder.qualities().get(quality).pieces()) {
      if (p.end() > loadedTo + 1e-6) {
        return p;
      }
    }
    return null;
  }

  // ---------------------------------------------------------------- time

  private void tick() {
    if (playing) {
      played += STEP;
      if (played >= loadedTo - 1e-9) {
        played = loadedTo;
        playing = false;
        stoppedAt = now + STEP;
      }
    }
    now += STEP;
  }

  private void start() {
    if (playing) {
      return;
    }
    if (startup == null) {
      startup = now;
    } else if (now - stoppedAt > STEP / 2) {
      stalls.add(new Playback.Stall(round(stoppedAt), round(now - stoppedAt)));
    }
    playing = true;
  }

  // ---------------------------------------------------------------- loading

  private double got;

  /** Returns -1 when the segment is complete, else the quality to load in its place. */
  private int load(int quality, Piece p, double limit) {
    got = 0;
    for (double waited = 0; waited < network.latency(); waited += STEP) {
      tick();
    }
    double busy = 0;
    while (got < p.bytes()) {
      if (now >= limit) {
        return 0;
      }
      double arrives = kbps() * 125 * STEP;
      // The last bytes don't need the whole step. A fast connection would look slow otherwise.
      busy += STEP * Math.min(1, arrives <= 0 ? 1 : (p.bytes() - got) / arrives);
      got += arrives;
      tick();
      if (got < p.bytes() && quality > 0 && busy >= p.seconds() / 2) {
        double rate = Math.max(got / busy, 1);
        double left = (p.bytes() - got) / rate;
        if (left > loadedTo - played) {
          int smaller = smaller(quality, rate, left);
          if (smaller >= 0) {
            measure(busy, got);
            return smaller;
          }
        }
      }
    }
    measure(busy, p.bytes());
    return -1;
  }

  /** The highest one that would still be in time, or the lowest when it would at least be sooner than waiting. */
  private int smaller(int quality, double rate, double left) {
    for (int q = quality - 1; q >= 0; q--) {
      Piece p = piece(q);
      double time = p == null ? Double.MAX_VALUE : p.bytes() / rate + network.latency();
      if (time < loadedTo - played || q == 0 && time < left) {
        return q;
      }
    }
    return -1;
  }

  private double kbps() {
    double all = network.spans().stream().mapToDouble(Network.Span::seconds).sum();
    double t = now % all;
    for (Network.Span s : network.spans()) {
      if (t < s.seconds()) {
        return s.kbps();
      }
      t -= s.seconds();
    }
    return network.spans().get(0).kbps();
  }

  // ---------------------------------------------------------------- choosing

  private void measure(double seconds, double bytes) {
    double kbps = bytes * 8 / 1000 / Math.max(seconds, 1e-6);
    fast.add(Math.max(seconds, STEP), kbps);
    slow.add(Math.max(seconds, STEP), kbps);
  }

  private int choose(int quality) {
    double speed = Math.min(fast.value(), slow.value());
    int best = 0;
    for (int q = 0; q < ladder.qualities().size(); q++) {
      Quality other = ladder.qualities().get(q);
      if (other.kbps() <= usable(speed, network.latency(), other) * (q > quality ? RAISE : KEEP) && (q <= quality || inTime(q, speed))) {
        best = q;
      }
    }
    return best;
  }

  /** What is left of the speed when each segment first waits for an answer. */
  static double usable(double kbps, double latency, Quality q) {
    return kbps * Math.max(0, 1 - latency * q.pieces().size() / q.seconds());
  }

  /** When qualities are cut at different times, the first segment of another one has much that is in the buffer already. */
  private boolean inTime(int quality, double speed) {
    Piece p = piece(quality);
    return p == null || p.at() >= loadedTo - 0.1 || p.bytes() / (speed * 125) + network.latency() <= (loadedTo - played) / 2;
  }

  /** An average in which a measurement counts half after a while. */
  private static final class Average {
    private final double half;
    private double sum;
    private double weight;

    Average(double half) {
      this.half = half;
    }

    void add(double seconds, double value) {
      double old = Math.pow(0.5, seconds / half);
      sum = old * sum + (1 - old) * value;
      weight = old * weight + 1 - old;
    }

    double value() {
      return weight == 0 ? 0 : sum / weight;
    }
  }

  // ---------------------------------------------------------------- result

  private Playback result(boolean finished) {
    Map<String, Double> seconds = new LinkedHashMap<>();
    for (int q = ladder.qualities().size() - 1; q >= 0; q--) {
      seconds.put(name(q), 0.0);
    }
    double bits = 0;
    int switches = 0;
    String last = null;
    for (int i = 0; i < loads.size(); i++) {
      Playback.Load l = loads.get(i);
      if (l.abandoned()) {
        continue;
      }
      double shown = Math.min(l.seconds(), Math.max(0, played - l.at()));
      seconds.merge(l.quality(), shown, Double::sum);
      bits += kbps.get(i) * 1000 * shown;
      switches += last != null && !last.equals(l.quality()) ? 1 : 0;
      last = l.quality();
    }
    List<Playback.Watched> watched = seconds.entrySet().stream().filter(e -> e.getValue() > 0)
        .map(e -> new Playback.Watched(e.getKey(), round(e.getValue()))).toList();
    return new Playback(network.name(), startup == null ? null : (Double) round(startup), List.copyOf(stalls), round(played),
        played <= 0 ? 0 : Math.round(bits / played / 1000), switches, watched, Math.round(wasted / 1000), List.copyOf(loads), finished);
  }

  private static double round(double v) {
    return Math.round(v * 100) / 100.0;
  }
}
