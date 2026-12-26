package ai.hlsanalyzer.play;

import static ai.hlsanalyzer.testutil.Ladders.ladder;
import static ai.hlsanalyzer.testutil.Ladders.quality;
import static ai.hlsanalyzer.testutil.Ladders.steady;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.play.Ladder.Piece;
import ai.hlsanalyzer.play.Ladder.Quality;
import ai.hlsanalyzer.play.Playback.Load;
import ai.hlsanalyzer.play.Playback.Stall;
import ai.hlsanalyzer.testutil.Ladders;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.util.List;
import java.util.Random;
import java.util.stream.DoubleStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What must be true for any stream on any connection, and a few plays that can be worked out by hand. */
class PlayerTest {

  private static final double STEP = 0.05;

  private static double shortest(Ladder l) {
    return l.qualities().stream().mapToDouble(Quality::seconds).min().orElseThrow();
  }

  private static double longestSegment(Ladder l) {
    return l.qualities().stream().flatMap(q -> q.pieces().stream()).mapToDouble(Piece::seconds).max().orElseThrow();
  }

  /** Seconds that were played at a time, by what the result says. */
  private static double playedAt(Playback p, double time) {
    if (p.startup() == null || time <= p.startup()) {
      return 0;
    }
    return time - p.startup() - p.stalls().stream().mapToDouble(s -> Math.max(0, Math.min(time - s.at(), s.seconds()))).sum();
  }

  private static double loadedAt(Playback p, double time) {
    return p.loads().stream().filter(l -> !l.abandoned() && l.to() <= time + 0.006).mapToDouble(Load::seconds).sum();
  }

  private static void finite(double... values) {
    assertTrue(DoubleStream.of(values).allMatch(v -> Double.isFinite(v) && v >= 0), () -> DoubleStream.of(values).boxed().toList().toString());
  }

  private static void invariants(Ladder l, Network n, Playback p) {
    double end = shortest(l);
    double longest = l.qualities().stream().mapToDouble(Quality::seconds).max().orElseThrow();
    List<String> names = l.qualities().stream().map(Quality::name).toList();
    double rounding = 0.01 * (p.loads().size() + 2);
    finite(p.seconds(), p.kbps(), p.wastedKb(), p.stalled());
    assertTrue(p.seconds() <= longest + 0.01, "played " + p.seconds() + " of " + longest);

    double before = 0;
    double covered = 0;
    long wasted = 0;
    int switches = 0;
    String last = null;
    for (Load x : p.loads()) {
      finite(x.from(), x.to(), x.at(), x.seconds(), x.bytes());
      assertTrue(names.contains(x.quality()));
      assertTrue(x.from() >= before && x.to() >= x.from(), "loads one after the other: " + x + " after " + before);
      assertTrue(x.to() - x.from() >= n.latency() - 0.02, "not before the latency: " + x);
      assertTrue(x.at() <= covered + rounding, "a gap before " + x);
      before = x.to();
      if (x.abandoned()) {
        wasted += x.bytes();
        continue;
      }
      covered += x.seconds();
      switches += last != null && !last.equals(x.quality()) ? 1 : 0;
      last = x.quality();
    }
    assertEquals(switches, p.switches());
    assertEquals(wasted / 1000.0, p.wastedKb(), 1 + p.loads().size() / 1000.0);
    if (p.finished()) {
      assertTrue(covered >= end - rounding, "loaded " + covered + " of " + end);
      assertEquals(covered, p.seconds(), rounding);
    }

    Load first = p.loads().stream().filter(x -> !x.abandoned()).findFirst().orElse(null);
    assertEquals(first == null ? null : (Double) first.to(), p.startup());
    double stopped = 0;
    double free = p.startup() == null ? 0 : p.startup();
    for (Stall s : p.stalls()) {
      finite(s.at(), s.seconds());
      assertTrue(s.at() >= free - 0.011, "stalls one after the other: " + p.stalls());
      boolean endless = !p.finished() && s == p.stalls().get(p.stalls().size() - 1); // nobody waits any longer
      assertTrue(s.seconds() > 0 || endless, "an empty stall");
      double played = s.at() - p.startup() - stopped;
      assertEquals(loadedAt(p, s.at()), played, rounding + STEP * (p.stalls().size() + 1), "a stall with something in the buffer");
      free = s.at() + s.seconds();
      stopped += s.seconds();
      double ended = free;
      assertTrue(endless || p.loads().stream().anyMatch(x -> !x.abandoned() && Math.abs(x.to() - ended) < 0.021), "a stall ends with a segment: " + s);
    }
    if (!p.finished() && p.startup() != null) {
      double limit = end * 3 + 120;
      double time = p.startup() + p.seconds() + p.stalled();
      assertTrue(time >= limit - rounding - STEP * (p.stalls().size() + 1) && time <= limit + n.latency() + 0.2 + rounding + STEP * p.stalls().size(),
          "start, play and stalls take " + time + " of " + limit);
    }

    for (Load x : p.loads()) {
      double buffer = loadedAt(p, x.from()) - playedAt(p, x.from());
      assertTrue(buffer <= Player.BUFFER + rounding + STEP * (p.stalls().size() + 1), "loads with " + buffer + " s in the buffer");
      assertTrue(loadedAt(p, x.to()) - playedAt(p, x.to()) <= Player.BUFFER + longestSegment(l) + rounding + STEP * (p.stalls().size() + 1));
    }
    assertEquals(p.seconds(), p.watched().stream().mapToDouble(Playback.Watched::seconds).sum(), rounding, "watched " + p.watched());
  }

  /** Every quality is cut at the same times, as it should be. */
  @Test
  void anyStreamOnAnyConnection() {
    Random r = new Random(1);
    for (int i = 0; i < 4000; i++) {
      Ladder l = Ladders.random(r, false);
      Network n = Ladders.randomNetwork(r);
      invariants(l, n, Player.play(l, n));
    }
  }

  @Test
  void aStreamWithOneQualityAndWildSizes() {
    Random r = new Random(2);
    for (int i = 0; i < 3000; i++) {
      Ladder l = Ladders.random(r, true);
      Ladder one = ladder(0, l.qualities().get(l.first()));
      Network n = Ladders.randomNetwork(r);
      invariants(one, n, Player.play(one, n));
    }
  }

  /** Segments of other qualities begin at other times, so a part of one may be in the buffer already. */
  @Test
  void qualitiesThatAreCutAtDifferentTimes() {
    Random r = new Random(3);
    for (int i = 0; i < 3000; i++) {
      Ladder l = Ladders.random(r, true);
      Network n = Ladders.randomNetwork(r);
      invariants(l, n, Player.play(l, n));
    }
  }

  @Test
  void theSameEachTime() {
    Random r = new Random(4);
    for (int i = 0; i < 300; i++) {
      Ladder l = Ladders.random(r, true);
      Network n = Ladders.randomNetwork(r);
      assertEquals(Player.play(l, n), Player.play(l, n));
    }
  }

  @Test
  void fasterIsNeverWorse() {
    Random r = new Random(6);
    for (int i = 0; i < 1500; i++) {
      Ladder all = Ladders.random(r, true);
      Ladder one = ladder(0, all.qualities().get(0));
      double latency = r.nextInt(40) / 100.0;
      Playback slower = null;
      for (double kbps = 50; kbps < 100_000; kbps *= 1.1 + r.nextDouble()) {
        Playback p = Player.play(one, steady(kbps, latency));
        if (slower != null && slower.finished()) {
          assertTrue(p.finished());
          // time passes in steps, so each segment may come a step later than it would
          assertTrue(p.stalled() <= slower.stalled() + 0.1, p.stalled() + " s instead of " + slower.stalled() + " with " + kbps);
          assertTrue(p.startup() <= slower.startup());
        }
        slower = p;
      }
    }
  }

  @Test
  void quickEvenForTheLongestPlays() {
    Ladder l = ladder(5, quality("a", 200, 1.8, 180, i -> 1), quality("b", 400, 1.8, 180, i -> 1), quality("c", 800, 1.8, 180, i -> 5),
        quality("d", 1600, 1.8, 180, i -> 1), quality("e", 3200, 1.8, 180, i -> 1), quality("f", 6400, 1.8, 180, i -> 1));
    List<Network.Span> spans = new java.util.ArrayList<>();
    for (int i = 0; i < Network.MAX_SPANS; i++) {
      spans.add(new Network.Span(0.1 + i % 7, i % 3 * 90));
    }
    Network slow = new Network("slow", spans, 0.3);
    Player.play(l, slow); // loads the classes
    long start = System.nanoTime();
    for (int i = 0; i < 10; i++) {
      Player.play(l, slow);
      Player.play(l, steady(0, 10));
    }
    long millis = (System.nanoTime() - start) / 1_000_000;
    assertTrue(millis < TimeLimit.millis(2000), "20 plays took " + millis + " ms");
  }

  // ---------------------------------------------------------------- by hand

  /** 6 s with 1 Mbps on 2 Mbps: 3 s for each segment, after 0.1 s of latency. */
  @Test
  void aSteadyStart() {
    Ladder l = ladder(0, quality("a", 1000, 6, 60, i -> 1));
    Playback p = Player.play(l, steady(2000, 0.1));
    assertEquals(3.1, p.startup(), 0.06);
    assertEquals(List.of(), p.stalls());
    assertEquals(60, p.seconds());
    assertEquals(1000, p.kbps());
    assertEquals(0, p.switches());
    assertEquals(0, p.wastedKb());
    assertEquals(List.of(new Playback.Watched("a", 60)), p.watched());
    assertEquals(10, p.loads().size());
    assertEquals(new Load("a", 0, p.startup(), 0, 6, 750_000, false), p.loads().get(0));
    assertTrue(p.finished());
  }

  /** Each segment of 6 s takes 12 s, so playback waits 6 s after each one. */
  @Test
  void halfTheSpeedThatItNeeds() {
    Playback p = Player.play(ladder(0, quality("a", 1000, 6, 60, i -> 1)), steady(500, 0));
    assertEquals(12, p.startup(), 0.06);
    assertEquals(9, p.stalls().size());
    assertEquals(54, p.stalled(), 0.5);
    assertEquals(18, p.stalls().get(0).at(), 0.11);
    assertTrue(p.finished());
  }

  @ParameterizedTest
  @ValueSource(doubles = {0, 0.001, 1})
  void almostNothingNeverStartsAndEnds(double kbps) {
    Playback p = Player.play(ladder(1, quality("a", 1000, 6, 180, i -> 1), quality("b", 3000, 6, 180, i -> 1)), steady(kbps, 0.1));
    assertNull(p.startup());
    assertEquals(0, p.seconds());
    assertEquals(0, p.kbps());
    assertEquals(List.of(), p.stalls());
    assertEquals(List.of(), p.watched());
    assertEquals(false, p.finished());
  }

  @Test
  void aConnectionThatEndsIsAStallThatDoesntEnd() {
    Network n = new Network("gone", List.of(new Network.Span(10, 10_000), new Network.Span(3600, 0)), 0.05);
    Playback p = Player.play(ladder(0, quality("a", 1000, 6, 180, i -> 1)), n);
    assertNotNull(p.startup());
    assertEquals(false, p.finished());
    assertEquals(1, p.stalls().size());
    assertEquals(180 * 3 + 120, p.stalls().get(0).at() + p.stalls().get(0).seconds(), 0.2);
  }

  @Test
  void goesUpWhenItFitsAndStaysThere() {
    Ladder l = ladder(0, quality("a", 500, 4, 120, i -> 0.9), quality("b", 2000, 4, 120, i -> 0.9), quality("c", 8000, 4, 120, i -> 0.9));
    Playback p = Player.play(l, steady(5000, 0.05));
    assertEquals(List.of(), p.stalls());
    assertEquals(1, p.switches());
    assertEquals(List.of(new Playback.Watched("b", 116), new Playback.Watched("a", 4)), p.watched(), "the highest first");
  }

  /** The first segment of the highest quality would take a minute, so the player doesn't wait for it. */
  @Test
  void givesUpOnASegmentThatWouldBeLate() {
    Ladder l = ladder(1, quality("a", 500, 6, 60, i -> 0.9), quality("b", 10_000, 6, 60, i -> 1));
    Playback p = Player.play(l, steady(1000, 0.05));
    assertTrue(p.loads().get(0).abandoned());
    assertEquals("b", p.loads().get(0).quality());
    assertEquals(3, p.loads().get(0).to(), 0.11);
    assertEquals(p.loads().get(0).bytes() / 1000.0, p.wastedKb(), 1);
    assertEquals(List.of("a"), p.watched().stream().map(Playback.Watched::quality).toList());
    assertEquals(0, p.switches(), "nobody saw the other quality");
  }

  @Test
  void firstIsWhereItStarts() {
    Ladder l = ladder(2, quality("a", 500, 6, 60, i -> 1), quality("b", 1000, 6, 60, i -> 1), quality("c", 2000, 6, 60, i -> 1));
    assertEquals("c", Player.play(l, steady(50_000, 0)).loads().get(0).quality());
    assertEquals("a", Player.play(l, 0, steady(50_000, 0)).loads().get(0).quality());
  }

  /** A fast connection must not look slow only because a small segment arrives within one step of the simulation. */
  @Test
  void smallSegmentsDontHideAFastConnection() {
    Ladder l = ladder(0, quality("144p", 100, 2, 120, i -> 1), quality("1080p", 5000, 2, 120, i -> 1));
    Playback p = Player.play(l, steady(1_000_000, 0.02));
    assertEquals("1080p", p.watched().get(0).quality(), "on 1 Gbps: " + p.watched());
  }
}
