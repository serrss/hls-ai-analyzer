package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.watch.LiveWatcherTest.parse;
import static ai.hlsanalyzer.watch.LiveWatcherTest.window;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import ai.hlsanalyzer.watch.Pace.Progress;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class PaceTest {

  private final Pace pace = new Pace();

  private Finding loaded(String name, Integer target, double seconds, double at) {
    return pace.loaded(new Progress("https://example.com/" + name, name, target == null ? null : (long) target, seconds, (long) (at * 1000), false));
  }

  private void start(String... names) {
    for (String name : names) {
      assertNull(loaded(name, 6, 0, 0));
    }
  }

  @Test
  void oneThatFallsBehind() {
    start("a", "b", "c");
    assertNull(loaded("a", 6, 30, 30));
    assertNull(loaded("b", 6, 12, 31), "it may get the rest in a moment");
    assertNull(loaded("a", 6, 36, 36));
    Finding f = loaded("b", 6, 12, 37);
    assertEquals(Severity.ERROR, f.severity());
    assertEquals("PLAYLIST_FALLS_BEHIND", f.code());
    assertEquals("https://example.com/b", f.source());
    assertTrue(f.message().startsWith("This playlist got 12 s of new media while a got 36 s."), f.message());
    assertTrue(CheckCatalog.get().find(f.code()).isPresent());
    assertNull(loaded("b", 6, 12, 40), "said before");
    assertNull(loaded("a", 6, 42, 42), "the other one is fine");
    assertNull(loaded("c", 6, 6, 43));
    assertNotNull(loaded("c", 6, 6, 49), "another one is news");
  }

  @Test
  void oneThatCatchesUp() {
    start("a", "b");
    loaded("a", 6, 18, 18);
    assertNull(loaded("b", 6, 0, 19));
    assertNull(loaded("b", 6, 18, 22));
    loaded("a", 6, 36, 36);
    assertNull(loaded("b", 6, 18, 37), "it starts anew");
    assertNull(loaded("b", 6, 36, 40));
  }

  @Test
  void twoAndAHalfSegmentsAreAllowed() {
    start("a", "b");
    loaded("a", 6, 15, 15);
    assertNull(loaded("b", 6, 0, 15));
    assertNull(loaded("b", 6, 0, 21));
    loaded("a", 6, 15.01, 22);
    assertNull(loaded("b", 6, 0, 22));
    assertNotNull(loaded("b", 6, 0, 28));
  }

  @Test
  void theLongerTargetDurationCounts() {
    loaded("video", 2, 0, 0);
    loaded("audio", 6, 0, 0);
    loaded("video", 2, 14, 14);
    assertNull(loaded("audio", 6, 0, 14));
    assertNull(loaded("audio", 6, 0, 20));
    loaded("audio", 6, 20, 20);
    assertNull(loaded("video", 2, 5, 20));
    assertNull(loaded("video", 2, 5, 26), "15 seconds are fine next to segments of 6 seconds");
    loaded("audio", 6, 26, 27);
    assertNull(loaded("video", 2, 5, 27));
    assertNotNull(loaded("video", 2, 5, 33));
  }

  @Test
  void whatNobodyKnows() {
    assertNull(loaded("a", 6, 0, 0), "there is only one");
    for (double at : new double[] {0, 100, 110}) {
      loaded("a", 6, at, at);
      assertNull(loaded("b", null, 0, at), "it has no target duration");
      assertNull(loaded("c", 6, 0, at / 2), "its last load is old");
      assertNull(pace.loaded(new Progress("d", "d", 6L, 0, (long) (at * 1000), true)), "it ended");
    }
  }

  /** What another one got before this one was loaded for the first time doesn't count. */
  @Test
  void onlyTheTimeThatBothWereLoaded() {
    loaded("a", 6, 0, 0);
    loaded("a", 6, 60, 60);
    assertNull(loaded("b", 6, 0, 61));
    loaded("a", 6, 66, 66);
    for (int t = 67; t <= 85; t += 6) {
      assertNull(loaded("b", 6, t - 67, t));
      loaded("a", 6, t + 5, t + 5);
    }
    assertNull(loaded("b", 6, 18, 91));
    loaded("a", 6, 96, 96);
    Finding f = null;
    for (int t = 97; f == null && t < 130; t += 6) {
      f = loaded("b", 6, 18, t);
      loaded("a", 6, t + 5, t + 5);
    }
    assertNotNull(f, "it stopped at 18");
    assertTrue(f.message().startsWith("This playlist got 18 s of new media while a got "), f.message());
  }

  /** Many threads tell it about the same playlists. Each is named once. */
  @Test
  void severalThreads() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Future<Integer>> all = new ArrayList<>();
      loaded("first", 6, 0, 0);
      for (int i = 0; i < 100; i++) {
        loaded("p" + i, 6, 0, 0);
      }
      loaded("first", 6, 0, 0);
      loaded("first", 6, 1e6, 1e6);
      for (int i = 0; i < 100; i++) {
        assertNull(loaded("p" + i, 6, i % 7, 1e6));
      }
      for (int t = 0; t < 8; t++) {
        all.add(pool.submit(() -> {
          int found = 0;
          for (int i = 0; i < 4000; i++) {
            found += loaded("p" + i % 100, 6, i % 7, 1e6 + 6) == null ? 0 : 1;
          }
          return found;
        }));
      }
      int sum = 0;
      for (Future<Integer> f : all) {
        sum += f.get();
      }
      assertEquals(100, sum);
    } finally {
      pool.shutdownNow();
    }
  }

  // ---------------------------------------------------------------- whole streams

  /** A playlist on a server and a player that follows it. */
  private static class Channel {
    final String name;
    final int target;
    final double duration;
    /** When it publishes, in seconds after the others. */
    double late;
    /** So many segments at a time. */
    int burst = 1;
    /** When the player loads it for the first time. */
    double from;
    /** From when to when the server answers with errors, or the same playlist. */
    double[] fails = {0, 0};
    double[] stands = {0, 0};
    long loaded;

    Channel(String name, int target, double duration) {
      this.name = name;
      this.target = target;
      this.duration = duration;
    }

    Channel late(double seconds) {
      late = seconds;
      return this;
    }

    Channel burst(int segments) {
      burst = segments;
      return this;
    }

    Channel from(double seconds) {
      from = seconds;
      return this;
    }

    Channel fails(double start, double end) {
      fails = new double[] {start, end};
      return this;
    }

    Channel stands(double start, double end) {
      stands = new double[] {start, end};
      return this;
    }

    /** The playlist at a moment, or null when it can't be loaded. */
    String at(double t) {
      if (t >= fails[0] && t < fails[1]) {
        return null;
      }
      double then = t >= stands[0] && t < stands[1] ? stands[0] : t;
      long bursts = (long) Math.floor((then + 1000 - late) / (duration * burst));
      return window(bursts * burst, 6, target, duration);
    }
  }

  /** Follows them all for {@code seconds}, as a player would, and returns what is said about their pace. */
  private static List<Finding> follow(double seconds, Channel... channels) {
    Pace pace = new Pace();
    List<Finding> found = new ArrayList<>();
    double[] next = new double[channels.length];
    LiveTrack[] tracks = new LiveTrack[channels.length];
    for (int i = 0; i < channels.length; i++) {
      next[i] = channels[i].from;
      tracks[i] = new LiveTrack("https://example.com/" + channels[i].name, Math.round(next[i] * 1000));
    }
    while (true) {
      int i = 0;
      for (int k = 1; k < next.length; k++) {
        i = next[k] < next[i] ? k : i;
      }
      double t = next[i];
      if (t > seconds) {
        return found;
      }
      String p = channels[i].at(t);
      if (p != null) {
        channels[i].loaded++;
        tracks[i].load(parse(p), Math.round(t * 1000));
        Finding f = pace.loaded(tracks[i].progress(channels[i].name));
        if (f != null) {
          found.add(f);
        }
      }
      next[i] = t + tracks[i].pause(p == null) / 1000.0;
    }
  }

  private static void healthy(double seconds, Channel... channels) {
    List<Finding> f = follow(seconds, channels);
    assertEquals(List.of(), f, describe(f));
    for (Channel c : channels) {
      assertTrue(c.loaded > 3, c.name + " was loaded " + c.loaded + " times");
    }
  }

  @Nested
  class HealthyStreams {

    @Test
    void playlistsThatDoNotPublishTogether() {
      Random random = new Random(5);
      for (int run = 0; run < 300; run++) {
        int target = List.of(1, 2, 4, 6, 10).get(random.nextInt(5));
        double duration = random.nextInt(3) == 0 ? target * 0.96 : target;
        Channel[] all = new Channel[2 + random.nextInt(4)];
        for (int i = 0; i < all.length; i++) {
          all[i] = new Channel("p" + i, target, duration).late(random.nextDouble() * target);
        }
        healthy(90, all);
      }
    }

    @Test
    void soundWithLongerSegments() {
      for (double late = 0; late < 6; late += 0.5) {
        healthy(180, new Channel("video", 2, 2).late(late / 3), new Channel("audio", 6, 6).late(late), new Channel("subtitles", 30, 30).late(late));
      }
    }

    @Test
    void onlyOnePlaylist() {
      healthy(90, new Channel("a", 6, 6).fails(20, 50));
    }

    @Test
    void twoSegmentsAtATime() {
      for (double late = 0; late < 12; late += 0.7) {
        healthy(180, new Channel("a", 6, 6).burst(2), new Channel("b", 6, 6).burst(2).late(late));
      }
    }

    /** Both get 18 seconds of media every 18 seconds, and no player runs out. One server is some seconds later than the other. */
    @Test
    void threeSegmentsAtATime() {
      for (double late = 0; late < 6; late++) {
        healthy(180, new Channel("a", 6, 6).burst(3), new Channel("b", 6, 6).burst(3).late(late));
      }
    }

    /** More segments came in that time than the playlist has. */
    @Test
    void oneThatCannotBeLoadedForAWhile() {
      healthy(200, new Channel("a", 6, 6), new Channel("b", 6, 6).fails(20, 80), new Channel("c", 6, 6).fails(100, 103));
    }

    /** The first answers are errors, or the player adds it later. It has the same newest segment as the others from then on. */
    @Test
    void oneThatIsLoadedLater() {
      healthy(120, new Channel("a", 6, 6), new Channel("b", 6, 6).from(24));
    }

    /** The first answer is three segments old, from a cache, and all later ones are fresh. The other playlist is not behind. */
    @Test
    void oneThatStartsWithAnOldCopy() {
      healthy(120, new Channel("a", 6, 6).stands(-18, 1), new Channel("b", 6, 6));
    }

    /** One server of the CDN answers with a copy that has none of the segments of the others anymore. */
    @Test
    void anOldCopyInBetween() {
      Channel a = new Channel("a", 6, 6) {
        @Override
        String at(double t) {
          return window((long) Math.floor((t + 1000) / 6) - (t >= 30 && t < 34 ? 5 : 0), 3, 6, 6);
        }
      };
      healthy(120, a, new Channel("b", 6, 6));
    }

    /** One encoder was replaced and its numbers go on somewhere else. The other playlist still gets a segment every 6 seconds. */
    @Test
    void numbersThatJump() {
      Channel a = new Channel("a", 6, 6) {
        @Override
        String at(double t) {
          return window((t >= 30 ? 1_797_780_000L : 0) + (long) Math.floor(t / 6), 6, 6, 6);
        }
      };
      healthy(120, a, new Channel("b", 6, 6));
    }

    /** The computer slept for an hour, or its clock was corrected. */
    @Test
    void aClockThatJumps() {
      for (double jump : new double[] {3600, -3600}) {
        Pace pace = new Pace();
        LiveTrack[] tracks = {new LiveTrack("a", 0), new LiveTrack("b", 0)};
        for (int n = 0; n < 40; n++) {
          double clock = n * 6 + (n < 10 ? 0 : jump);
          long first = n + (n >= 10 && jump > 0 ? (long) (jump / 6) : 0);
          for (LiveTrack t : tracks) {
            t.load(parse(window(first, 6, 6, 6.0)), (long) (clock * 1000) + 10_000_000);
            assertNull(pace.loaded(t.progress("x")), "load " + n + " after a jump of " + jump);
          }
        }
      }
    }

    @Test
    void oneThatEnded() {
      LiveTrack a = new LiveTrack("a", 0);
      LiveTrack b = new LiveTrack("b", 0);
      a.load(parse(window(0, 6, 6, 6.0)), 0);
      b.load(parse(window(0, 6, 6, 6.0)), 0);
      a.load(parse(window(1, 6, 6, 6.0) + "#EXT-X-ENDLIST\n"), 6000);
      assertNull(pace.loaded(a.progress("a")));
      for (int n = 1; n < 20; n++) {
        b.load(parse(window(n, 6, 6, 6.0)), n * 6000L);
        assertNull(pace.loaded(b.progress("b")), "a is over, so b is the only one");
        assertNull(pace.loaded(a.progress("a")));
      }
    }
  }

  @Test
  void aPlaylistThatStops() {
    Channel[] all = {new Channel("a", 2, 2), new Channel("b", 2, 2).stands(20, 999), new Channel("audio", 6, 6)};
    List<Finding> f = follow(80, all);
    assertEquals(1, f.size(), describe(f));
    assertEquals("https://example.com/b", f.get(0).source());
  }

  /** It gets a segment of 6 seconds every 8 seconds. Viewers see the spinner more and more often. */
  @Test
  void aPlaylistThatIsTooSlow() {
    Channel slow = new Channel("slow", 6, 6) {
      @Override
      String at(double t) {
        return window((long) Math.floor(t / 8), 6, 6, 6);
      }
    };
    List<Finding> f = follow(160, new Channel("a", 6, 6), slow);
    assertEquals(1, f.size(), describe(f));
    assertEquals("https://example.com/slow", f.get(0).source());
  }
}
