package ai.hlsanalyzer.play;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Ladders.ladder;
import static ai.hlsanalyzer.testutil.Ladders.quality;
import static ai.hlsanalyzer.testutil.Ladders.steady;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.play.Ladder.Piece;
import ai.hlsanalyzer.play.Ladder.Quality;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** PLAYBACK_STALLS blames the stream, so it must not come up for a stream that keeps what it declares. */
class PlayRulesTest {

  private static final double[] SEGMENTS = {2, 3, 4, 5, 6, 8, 10};
  private static final double[] FASTER = {1.0001, 1.02, 1.1, 1.3, 2, 4, 20};

  private static List<Finding> check(Ladder l, Network n) {
    return PlayRules.check(l, n, Player.play(l, n), "https://cdn.example.com/m.m3u8");
  }

  private static Quality healthy(Random r, String name, double kbps, double segment) {
    double most = 0.5 + r.nextDouble() * 0.49;
    return quality(name, kbps, segment, 150, i -> most * (0.6 + 0.4 * r.nextDouble()));
  }

  private static void noFalseAlarm(Ladder l, double latency, String what) {
    for (double faster : FASTER) {
      Network n = steady(l.qualities().get(0).kbps() / Player.KEEP * faster, latency);
      List<Finding> found = check(l, n);
      assertTrue(!codes(found).contains("PLAYBACK_STALLS"), () -> what + ", " + latency + " s latency, " + n.spans() + ": " + found);
    }
  }

  @ParameterizedTest
  @ValueSource(doubles = {0, 0.02, 0.05, 0.1, 0.2, 0.3})
  void aHealthyStreamWithOneQuality(double latency) {
    Random r = new Random(11);
    for (double segment : SEGMENTS) {
      for (int i = 0; i < 10; i++) {
        noFalseAlarm(ladder(0, healthy(r, "a", 300 + r.nextInt(3000), segment)), latency, "segments of " + segment + " s");
      }
      noFalseAlarm(ladder(0, quality("a", 1000, segment, 150, i -> 0.99)), latency, "full segments of " + segment + " s");
    }
  }

  @ParameterizedTest
  @ValueSource(doubles = {0, 0.02, 0.05, 0.1, 0.2, 0.3})
  void aHealthyStreamWithSeveralQualities(double latency) {
    Random r = new Random(12);
    for (double segment : SEGMENTS) {
      for (int i = 0; i < 12; i++) {
        double lowest = 200 + r.nextInt(800);
        Ladder l = ladder(r.nextInt(3), healthy(r, "a", lowest, segment), healthy(r, "b", lowest * (1.3 + r.nextDouble()), segment),
            healthy(r, "c", lowest * (3 + r.nextDouble() * 5), segment));
        noFalseAlarm(l, latency, "segments of " + segment + " s");
      }
    }
  }

  /** Whoever changes the quality then loads a part of the stream twice. */
  @ParameterizedTest
  @ValueSource(doubles = {0.05, 0.1})
  void aHealthyStreamWithQualitiesThatAreCutAtDifferentTimes(double latency) {
    Random r = new Random(13);
    for (int i = 0; i < 150; i++) {
      double lowest = 200 + r.nextInt(800);
      double[] segment = {4 + r.nextInt(7), 4 + r.nextInt(7), 4 + r.nextInt(7)};
      Ladder l = ladder(r.nextInt(3), healthy(r, "a", lowest, segment[0]), healthy(r, "b", lowest * (1.3 + r.nextDouble()), segment[1]),
          healthy(r, "c", lowest * (3 + r.nextDouble() * 5), segment[2]));
      noFalseAlarm(l, latency, "segments of " + segment[0] + ", " + segment[1] + " and " + segment[2] + " s");
    }
  }

  @Test
  void aSceneFarAboveTheBandwidth() {
    for (double segment : SEGMENTS) {
      Quality a = quality("360p", 800, segment, 150, i -> i * segment >= 60 && i * segment < 100 ? 4 : 0.8);
      Ladder l = ladder(0, a, quality("720p", 3000, segment, 150, i -> i * segment >= 60 && i * segment < 100 ? 4 : 0.8));
      Finding f = single(check(l, steady(1000, 0.05)), "PLAYBACK_STALLS");
      assertEquals(Severity.WARNING, f.severity());
      assertEquals("https://cdn.example.com/m.m3u8", f.source());
      assertTrue(f.message().startsWith("On a steady connection with 1.0 Mbps, playback stops "), f.message());
      assertTrue(f.message().contains("although the lowest quality is declared with 800 kbps."), f.message());
      assertEquals(List.of(), check(l, steady(30_000, 0.05)), "fast enough for that scene too");
    }
  }

  @Test
  void aSlowConnectionIsNotTheStreamsFault() {
    Ladder l = ladder(0, quality("360p", 800, 6, 150, i -> 0.9), quality("720p", 3000, 6, 150, i -> 0.9));
    Finding f = single(check(l, steady(500, 0.05)), "CONNECTION_TOO_SLOW");
    assertEquals(Severity.INFO, f.severity());
    assertTrue(f.message().startsWith("With 500 kbps, playback stops ") && f.message().endsWith("The lowest quality needs 800 kbps."), f.message());
    assertEquals("With 0 kbps, playback never starts. The lowest quality needs 800 kbps.", single(check(l, steady(0, 0.05)), "CONNECTION_TOO_SLOW").message());
  }

  @Test
  void onlySteadyConnections() {
    Ladder l = ladder(1, quality("360p", 800, 6, 150, i -> 5), quality("720p", 30_000, 6, 150, i -> 5));
    for (String n : List.of("train", "elevator", "900kbps*30s+0*30s", "0*60s+1mbps*1s")) {
      assertEquals(List.of(), check(l, Network.parse(n)), n);
    }
    assertEquals(List.of("PLAYBACK_STALLS"), codes(check(l, Network.parse("900kbps*30s+0.9mbps*10s"))).stream().limit(1).toList());
  }

  @Test
  void aStartThatTakesLong() {
    Quality low = quality("360p", 600, 6, 150, i -> 0.9);
    Quality middle = quality("540p", 1000, 6, 150, i -> 0.9);
    Quality high = quality("1080p", 6000, 6, 150, i -> 0.9);
    Finding f = single(check(ladder(2, low, middle, high), steady(4000, 0.1)), "STARTUP_SLOW");
    assertEquals(Severity.INFO, f.severity());
    assertTrue(f.message().contains("the first variant in the playlist needs 6.0 Mbps. If 540p (1.0 Mbps) came first"), f.message());
    for (int first = 0; first < 2; first++) {
      assertEquals(List.of(), check(ladder(first, low, middle, high), steady(4000, 0.1)));
    }
    assertEquals(List.of(), check(ladder(2, low, middle, high), steady(40_000, 0.1)));
    assertEquals(List.of("CONNECTION_TOO_SLOW"), codes(check(ladder(2, low, middle, high), steady(0, 0.1))), "nothing helps there");
  }

  @Test
  void theChecksAreDocumented() {
    for (String code : List.of("PLAYBACK_STALLS", "CONNECTION_TOO_SLOW", "STARTUP_SLOW")) {
      assertTrue(CheckCatalog.get().find(code).isPresent(), code);
    }
  }

  /** The sound adds to each segment and is part of BANDWIDTH. */
  @Test
  void separateSoundWithinTheBandwidth() {
    for (double segment : SEGMENTS) {
      List<Piece> pieces = new ArrayList<>();
      for (Piece p : quality("a", 872, segment, 150, i -> 0.95).pieces()) {
        pieces.add(new Piece(p.at(), p.seconds(), p.bytes() + 128 * 125 * p.seconds() * 0.95));
      }
      noFalseAlarm(ladder(0, new Quality("a", 1000, pieces)), 0.05, "segments of " + segment + " s with sound");
    }
  }
}
