package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Parts and preload hints from load to load. Valid streams first: a false alarm is worse than a missed mistake. */
class PartsTest {

  private static final URI URL = URI.create("https://example.com/live/index.m3u8");
  /** Of one second, in segments of four. */
  private static final int PARTS = 4;
  /** Three target durations, for which players must find the parts. */
  private static final int KEPT = 3 * PARTS;

  private final LiveTrack track = new LiveTrack(URL.toString(), 0);
  private double seconds;

  enum Style {
    FILES, RANGES, IMPLICIT_RANGES, ONE_FILE, VARIABLES, ABSOLUTE, QUERY;

    private String file(long s, int part) {
      return switch (this) {
        case FILES -> s + "." + part + ".m4s";
        case RANGES, IMPLICIT_RANGES -> s + ".m4s";
        case ONE_FILE -> "all.m4s";
        case VARIABLES -> "{$path}/" + s + "." + part + ".m4s";
        case ABSOLUTE -> "https://example.com/live/" + s + "." + part + ".m4s";
        case QUERY -> "part?s=" + s + "&n=" + part;
      };
    }

    private long offset(long s, int part) {
      return (this == ONE_FILE ? s * PARTS + part : part) * 1000L;
    }

    private boolean ranges() {
      return this == RANGES || this == IMPLICIT_RANGES || this == ONE_FILE;
    }

    String part(long s, int part, boolean first) {
      return "#EXT-X-PART:DURATION=1.0,INDEPENDENT=YES,URI=\"" + file(s, part) + "\"" + (!ranges() ? ""
          : ",BYTERANGE=\"1000" + (this == IMPLICIT_RANGES && !first ? "" : "@" + offset(s, part)) + "\"") + "\n";
    }

    String hint(long s, int part) {
      return "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"" + file(s, part) + "\"" + (ranges() ? ",BYTERANGE-START=" + offset(s, part) : "") + "\n";
    }

    String segment(long s) {
      return "#EXTINF:4.0,\n" + (this == ONE_FILE ? "#EXT-X-BYTERANGE:4000@" + offset(s, 0) + "\nall.m4s" : s + ".m4s") + "\n";
    }
  }

  private static String head(long sequence) {
    return "#EXTM3U\n#EXT-X-VERSION:9\n#EXT-X-TARGETDURATION:4\n#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,HOLD-BACK=12\n"
        + "#EXT-X-PART-INF:PART-TARGET=1.0\n#EXT-X-DEFINE:NAME=\"path\",VALUE=\"a/b\"\n#EXT-X-MEDIA-SEQUENCE:" + sequence
        + "\n#EXT-X-MAP:URI=\"init.mp4\"\n";
  }

  /** The playlist {@code total} parts after the start: ten segments, the {@code kept} last parts and a hint. */
  private static String at(long total, long kept, Style style) {
    long producing = total / PARTS;
    StringBuilder p = new StringBuilder(head(producing - 10));
    for (long s = producing - 10; s <= producing; s++) {
      boolean first = true;
      for (int i = 0; i < (s == producing ? total % PARTS : PARTS); i++) {
        if (s * PARTS + i >= total - kept) {
          p.append(style.part(s, i, first));
          first = false;
        }
      }
      p.append(s == producing ? "" : style.segment(s));
    }
    return p.append(style.hint(producing, (int) (total % PARTS))).toString();
  }

  private static String at(long total) {
    return at(total, KEPT, Style.FILES);
  }

  /** Loads a playlist one second after the last one. */
  private void load(String playlist) {
    load(playlist, 1, URL);
  }

  private void load(String playlist, double after, URI from) {
    seconds += after;
    track.load(PlaylistParser.parse(playlist, from), Math.round(seconds * 1000));
  }

  private void loads(String... playlists) {
    List.of(playlists).forEach(this::load);
  }

  private void nothingFound() {
    assertEquals(List.of(), track.findings(), describe(track.findings()));
  }

  @Nested
  class ValidStreams {

    @ParameterizedTest
    @EnumSource
    void partByPart(Style style) {
      for (int total = 200; total < 240; total++) {
        load(at(total, KEPT, style));
      }
      nothingFound();
    }

    /** Up to nine parts, so that all that a load had in production are still there. */
    @ParameterizedTest
    @EnumSource
    void anyNumberOfPartsAndSegmentsAtOnce(Style style) {
      Random random = new Random(7);
      for (int total = 200, i = 0; i < 300; i++) {
        int step = random.nextInt(10);
        total += step;
        load(at(total, KEPT, style), step, URL);
      }
      nothingFound();
    }

    /** The parts of the oldest segments go one by one. */
    @ParameterizedTest
    @ValueSource(ints = {KEPT, KEPT + 1, KEPT + 2, KEPT + 3})
    void partlyRemovedParents(int kept) {
      for (int total = 200; total < 230; total++) {
        load(at(total, kept, Style.IMPLICIT_RANGES));
      }
      nothingFound();
    }

    /**
     * between two complete loads that are more than three target durations apart (failed reloads, a paused player, a
     * recording with delta updates), the first parts of the segment that was in production are gone. {@code Parts.changed} then
     * compares from its first part and not from its last one.
     */
    @ParameterizedTest
    @EnumSource(names = {"FILES", "IMPLICIT_RANGES", "ONE_FILE"})
    void aLongGapAfterWhichTheSegmentInProductionLostItsFirstParts(Style style) {
      load(at(203, KEPT, style)); // segment 50 has parts 0, 1 and 2
      load(at(214, KEPT, style), 11, URL); // and now only parts 2 and 3
      nothingFound();
    }

    /** the same gap, three times: the hint is compared with a later part. */
    @Test
    void hintsBeforeLongGaps() {
      for (int i = 0; i < 6; i++) {
        load(at(202 + 12 * i, KEPT, Style.FILES), 12, URL);
      }
      assertEquals(List.of(), codes(track.findings()).stream().filter("PRELOAD_HINT_WRONG"::equals).toList(), describe(track.findings()));
    }

    /** all parts of the announced segment are gone, so the first part of the one after it is no replacement. */
    @Test
    void hintsForSegmentsWhosePartsAreAllGone() {
      for (int i = 0; i < 5; i++) {
        load(at(200 + 32 * i, KEPT, Style.FILES), 1, URL); // nothing in production: the hint is for part 0
        load(at(200 + 32 * i + 17, KEPT, Style.FILES), 17, URL);
      }
      nothingFound();
    }

    @Test
    void finishedSegmentsWithoutTheirParts() {
      for (int total = 200; total < 240; total++) {
        load(at(total, total % PARTS, Style.FILES));
      }
      nothingFound();
    }

    /** One server writes the addresses in this way and the next one in another. The segments stay the same. */
    @Test
    void aHintThatIsWrittenInAnotherWayThanThePart() {
      for (int total = 200; total < 212; total++) {
        load(at(total).replaceAll("(HINT:TYPE=PART,URI=\")", "$1https://example.com/live/"));
      }
      nothingFound();
    }

    /** a load balancer sends each reload to another host. The hint is as good on both. */
    @Test
    void aRedirectToAnotherHostForEachLoad() {
      for (int total = 200; total < 212; total++) {
        load(at(total), 1, URI.create("https://edge" + total % 3 + ".example.com/live/index.m3u8"));
      }
      nothingFound();
    }

    /** Only the token differs, and players get the same file. */
    @Test
    void anotherTokenInEachLoad() {
      for (int total = 200; total < 212; total++) {
        load(at(total).replace(".m4s", ".m4s?token=" + total));
      }
      nothingFound();
    }

    @Test
    void hintsWithoutAStartOrWithoutAPart() {
      for (int total = 200; total < 212; total++) {
        String p = at(total, KEPT, Style.RANGES);
        load(total % 2 == 0 ? p.replaceAll(",BYTERANGE-START=0\n", "\n")
            : p.replaceAll("#EXT-X-PRELOAD-HINT.*\n", "#EXT-X-PRELOAD-HINT:TYPE=MAP,URI=\"next.mp4\"\n"));
      }
      nothingFound();
    }

    @Test
    void aHintForTheMapBeforeTheOneForThePart() {
      for (int total = 200; total < 212; total++) {
        load(at(total).replace("#EXT-X-PRELOAD-HINT", "#EXT-X-PRELOAD-HINT:TYPE=MAP,URI=\"next.mp4\"\n#EXT-X-PRELOAD-HINT"));
      }
      nothingFound();
    }

    /** An ad ends early now and then. Hints in between are right, so these aren't in a row. */
    @Test
    void singleHintsThatWereDropped() {
      for (int total = 200; total < 240; total++) {
        load(total % 5 == 0 ? at(total).replaceAll("(HINT.*URI=\")", "$1ad-") : at(total));
      }
      nothingFound();
    }

    @Test
    void gapsAndSegmentsWithoutParts() {
      for (int total = 200; total < 230; total++) {
        load(at(total).replaceAll("(#EXT-X-PART:.*\\.2\\.m4s\")", "$1,GAP=YES").replaceAll("#EXT-X-PART:.*URI=\"51\\..*\n", ""));
      }
      nothingFound();
    }

    /** The parts of the last segment may be dropped when it isn't finished. */
    @Test
    void theEndOfTheStream() {
      loads(at(202), at(202).replaceAll("#EXT-X-PART:.*\"50\\..*\n|#EXT-X-PRELOAD.*\n", "") + "#EXT-X-ENDLIST\n");
      assertEquals(List.of("STREAM_ENDED"), codes(track.findings()));
    }

    /** What is wrong has its own finding, and the parts add nothing to it. */
    @Test
    void numbersThatStartAgain() {
      loads(at(202), at(203), at(41), at(42), at(43), at(44), at(45));
      assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED"), codes(track.findings()));
    }

    @Test
    void anOldCopyFromACache() {
      loads(at(202), at(205), at(202), at(206), at(207), at(208));
      assertTrue(codes(track.findings()).stream().noneMatch(c -> c.startsWith("PART_") || c.startsWith("PRELOAD_")), describe(track.findings()));
    }

    @Test
    void roundedDurations() {
      loads(at(202), at(203).replace("DURATION=1.0,", "DURATION=1.0004,"));
      nothingFound();
    }
  }

  @Nested
  class Mistakes {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "FILES  | 50\\.1\\.m4s | other.m4s    | 50.1.m4s -> other.m4s",
        "RANGES | 1000@1000    | 900@1000     | another byte range of 50.m4s",
        "RANGES | 1000@1000    | 1000@1001    | another byte range of 50.m4s"})
    void aPartThatChanged(Style style, String from, String to, String expected) {
      load(at(202, 2, style));
      load(at(203, 3, style).replaceFirst(from, to));
      Finding f = single(track.findings(), "PART_CHANGED");
      assertTrue(f.message().startsWith("Part 1 of media sequence 50 changed") && f.message().contains(expected), f.message());
      assertTrue(at(203, 3, style).lines().toList().get(f.line() - 1).startsWith("#EXT-X-PART:"), "line " + f.line());
    }

    @Test
    void aPartOfAFinishedSegmentWithAnotherDuration() {
      loads(at(204), at(205).replace("DURATION=1.0,INDEPENDENT=YES,URI=\"49.2", "DURATION=0.5,INDEPENDENT=YES,URI=\"49.2"));
      assertTrue(single(track.findings(), "PART_CHANGED").message().contains("1.0s -> 0.5s"), describe(track.findings()));
    }

    @Test
    void aPartThatChangedWhileItsSegmentWasFinished() {
      loads(at(203), at(204).replace("50.1.m4s", "other.m4s"));
      assertEquals(List.of("PART_CHANGED"), codes(track.findings()));
    }

    @Test
    void partsInProductionThatDisappear() {
      loads(at(203), at(201));
      Finding f = single(track.findings(), "PART_REMOVED");
      assertTrue(f.message().contains("media sequence 50, had 3 parts and has 1 after"), f.message());
      assertEquals(1, track.findings().size(), describe(track.findings()));
    }

    @Test
    void aChangedSegmentIsToldOnce() {
      loads(at(203), at(204).replaceAll("49\\.", "x."));
      assertEquals(List.of("SEGMENT_CHANGED"), codes(track.findings()));
    }

    @Test
    void hintsThatAreAlwaysWrong() {
      loads(at(200), at(201).replaceAll("(HINT.*URI=\")", "$1x"), at(202).replaceAll("(HINT.*URI=\")", "$1x"),
          at(203).replaceAll("(HINT.*URI=\")", "$1x"));
      nothingFound();
      load(at(204)); // the hint was for the last part of the segment
      Finding f = single(track.findings(), "PRELOAD_HINT_WRONG");
      assertTrue(f.message().contains("(x50.3.m4s, then 50.3.m4s)"), f.message());
    }

    @Test
    void hintsThatStartTooLate() {
      for (int total = 200; total < 206; total++) {
        load(at(total, KEPT, Style.RANGES).replaceAll("BYTERANGE-START=(\\d+)", "BYTERANGE-START=1$1"));
      }
      assertEquals(List.of("LL_PRELOAD_HINT_INVALID_BYTERANGE", "PRELOAD_HINT_WRONG"), codes(track.findings()).stream().sorted().toList());
    }
  }

  @Nested
  class HostileInput {

    @ParameterizedTest
    @ValueSource(strings = {
        "#EXT-X-PART:\n#EXT-X-PRELOAD-HINT:\n", "#EXT-X-PART\n#EXT-X-PRELOAD-HINT\n", "#EXT-X-PRELOAD-HINT:TYPE=PART\n",
        "#EXT-X-PART:DURATION=1,URI=\"\"\n#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"\"\n",
        "#EXT-X-PART:DURATION=x,URI=\"a b%\"\n#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"http://[\",BYTERANGE-START=99999999999999999999\n",
        "#EXT-X-PART:DURATION=1,URI=\"a\",BYTERANGE=\"9223372036854775807@9223372036854775807\"\n"
            + "#EXT-X-PART:DURATION=1,URI=\"a\",BYTERANGE=\"9223372036854775807\"\n#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"{$no}\",BYTERANGE-START=-1\n",
        "#EXT-X-PART:DURATION=1,URI=\"a\",BYTERANGE=\"x\"\n#EXT-X-PART:DURATION=1,BYTERANGE=\"5\"\n#EXT-X-PART:DURATION=1,URI=\"a\",BYTERANGE=\"5\"\n"})
    void brokenTags(String tags) {
      for (long sequence : new long[] {0, 1, Long.MAX_VALUE - 2, Long.MAX_VALUE}) {
        LiveTrack t = new LiveTrack(URL.toString(), 0);
        for (String more : List.of("", tags, tags + tags, "", tags + "#EXTINF:4,\nb.m4s\n" + tags, tags)) {
          Playlist p = PlaylistParser.parse(head(sequence) + "#EXTINF:4,\na.m4s\n" + more, URL);
          assertDoesNotThrow(() -> t.load(p, 1000), more);
        }
      }
    }

    @Test
    void manyPartsTakeLinearTime() {
      StringBuilder parts = new StringBuilder(head(0));
      for (int s = 0; s < 2000; s++) {
        for (int i = 0; i < 20; i++) {
          parts.append(Style.IMPLICIT_RANGES.part(s, i, i == 0));
        }
        parts.append(Style.IMPLICIT_RANGES.segment(s));
      }
      for (int i = 0; i < 40000; i++) {
        parts.append(Style.IMPLICIT_RANGES.part(2000, i, i == 0));
      }
      Playlist a = PlaylistParser.parse(parts.toString(), URL);
      Playlist b = PlaylistParser.parse(parts + Style.IMPLICIT_RANGES.part(2000, 40000, false), URL);
      assertTimeout(TimeLimit.seconds(5), () -> {
        new Parts(a).changed(new Parts(b), "x");
        new Parts(a).outcome(new Parts(b));
      });
    }
  }
}
