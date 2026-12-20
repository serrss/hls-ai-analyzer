package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Pictures.BLACK;
import static ai.hlsanalyzer.testutil.Pictures.SILENT;
import static ai.hlsanalyzer.testutil.Pictures.moving;
import static ai.hlsanalyzer.testutil.Pictures.pixels;
import static ai.hlsanalyzer.testutil.Pictures.still;
import static ai.hlsanalyzer.testutil.Pictures.summary;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.probe.Content;
import ai.hlsanalyzer.probe.ContentTestAccess;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What is said about one decoded playlist, and about the loudness of several. */
class ContentRulesTest {

  // ---------------------------------------------------------------- one playlist

  @Nested
  class OnePlaylist {

    private static final String MORE = " To look at more of them, use --segments 5 --sample spread.";

    /** Segments of two seconds: "b" is black, "f" frozen, "s" silent, "-" fine, "x" not decoded. */
    private List<Finding> playlist(String segments) {
      Quality q = new Quality("v");
      for (int i = 0; i < segments.length(); i++) {
        char c = segments.charAt(i);
        byte[] shows = pixels(c == 'b' ? BLACK : c == 'f' ? still(1) : moving(1), 2 * i, 2);
        q.segment(2.0 * i, 2, c == 'x' ? null : ContentTestAccess.decoded(c == 's' ? SILENT : summary(-20), shows, true));
      }
      return ContentRules.playlist(q.checked());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "b   | INFO    | PICTURE_BLACK  | The picture is black from beginning to end in the checked segment.+",
        "f   | INFO    | PICTURE_FROZEN | The picture doesn't move from beginning to end in the checked segment.+",
        "s   | INFO    | SOUND_SILENT   | The sound is silent from beginning to end in the checked segment.+",
        "b-  | INFO    | PICTURE_BLACK  | The picture is black from beginning to end in 1 of 2 checked segments.",
        "-ff | INFO    | PICTURE_FROZEN | The picture doesn't move from beginning to end in 2 of 3 checked segments.",
        "s-- | INFO    | SOUND_SILENT   | The sound is silent from beginning to end in 1 of 3 checked segments.",
        "bb  | WARNING | PICTURE_BLACK  | The picture is black from beginning to end in all 2 checked segments.",
        "fff | WARNING | PICTURE_FROZEN | The picture doesn't move from beginning to end in all 3 checked segments.",
        "ss  | WARNING | SOUND_SILENT   | The sound is silent from beginning to end in all 2 checked segments.",
        "xbb | WARNING | PICTURE_BLACK  | The picture is black from beginning to end in all 2 checked segments.",
        "xb  | INFO    | PICTURE_BLACK  | The picture is black from beginning to end in the checked segment.+"})
    void oneSomeAndAll(String segments, Severity severity, String code, String message) {
      assertEquals(List.of(new Finding(severity, code, message.replace("+", MORE), "https://example.com/v.m3u8", null, null)),
          playlist(segments));
    }

    @Test
    void nothingWrong() {
      assertEquals(List.of(), playlist("---"));
      assertEquals(List.of(), playlist("x"));
      assertEquals(List.of(), playlist(""));
    }

    /** Black is black, not frozen too. */
    @Test
    void eachSegmentIsCalledOneThing() {
      assertEquals(List.of("PICTURE_BLACK 1 of 2", "PICTURE_FROZEN 1 of 2"), playlist("bf").stream()
          .map(f -> f.code() + f.message().replaceAll(".* in (\\d of \\d) .*", " $1")).toList());
    }

    @Test
    void soundWithoutAPicture() {
      List<Finding> f = ContentRules.playlist(new Quality("a").silence(0, 6).silence(6, 6).checked());
      assertEquals(List.of("SOUND_SILENT"), f.stream().map(Finding::code).toList());
      assertEquals(List.of(), ContentRules.playlist(new Quality("a").sound(-20, 0, 6).checked()));
    }

    @Test
    void aPictureWithoutSoundIsNotSilent() {
      assertEquals(List.of(), ContentRules.playlist(new Quality("a").show(moving(1), 0, 6).checked()));
    }

    @Test
    void aPlaylistWithoutAnAddress() {
      TimestampRules.Checked c = new Quality("a").show(BLACK, 0, 6).checked();
      TimestampRules.Checked pasted = new TimestampRules.Checked(PlaylistParser.parse("#EXTM3U\n#EXTINF:6,\na.ts\n", null), c.segments());
      assertEquals("(input)", ContentRules.playlist(pasted).get(0).source());
    }

    private Finding damaged(String... logs) {
      Quality q = new Quality("v");
      for (int i = 0; i < logs.length; i++) {
        q.segment(2.0 * i, 2, ContentTestAccess.decoded(logs[i], pixels(moving(1), 2 * i, 2), false));
      }
      List<Finding> f = ContentRules.playlist(q.checked());
      assertEquals(List.of("MEDIA_DAMAGED"), f.stream().map(Finding::code).toList(), describe(f));
      assertEquals(Severity.ERROR, f.get(0).severity());
      return f.get(0);
    }

    @Test
    void damagedMedia() {
      Finding f = damaged("", "[error] one\n[error] two\n", "[error] three\n");
      assertEquals("Parts of the media are broken in 2 of 3 checked segments. In this one, the decoder complains 2 times, first with "
          + "\"one\". Viewers see blocks or hear clicks.", f.message());
      assertEquals("https://example.com/v/1.ts", f.source());
      assertTrue(damaged("[error] one\n").message().startsWith("Parts of the media are broken in the checked segment. In this one, the "
          + "decoder complains once, first with \"one\"."));
      assertTrue(damaged("[error] a\n", "[error] b\n").message().contains("in all 2 checked segments"));
    }

    @Test
    void aLongComplaintIsCut() {
      assertTrue(damaged("[error] " + "x".repeat(5000) + "\n").message().contains("\"" + "x".repeat(120) + "\"."));
    }

    @Test
    void theCatalogHasTheSeverities() {
      List<Finding> all = new ArrayList<>(playlist("bb"));
      Stream.of("f", "ff", "s", "ss", "b").forEach(s -> all.addAll(playlist(s)));
      all.add(damaged("[error] x\n"));
      for (Finding f : all) {
        assertTrue(CheckCatalog.get().find(f.code()).orElseThrow().severity().contains(f.severity().name()), f.toString());
      }
    }
  }

  // ---------------------------------------------------------------- loudness

  @Nested
  class Loudness {

    private static List<Finding> variants(Quality... all) {
      return ContentRules.across(Stream.of(all).map(Quality::decoded).toList(), List.of());
    }

    private static List<Finding> renditions(Quality... all) {
      return ContentRules.across(List.of(), Stream.of(all).map(Quality::decoded).toList());
    }

    private static void nothing(List<Finding> f) {
      assertTrue(f.isEmpty(), describe(f));
    }

    private static Quality loud(String name, double loudness) {
      return new Quality(name).sound(loudness, 0, 6);
    }

    @Test
    void aStepOfThreeUnits() {
      nothing(variants(loud("a", -20), loud("b", -20), loud("c", -22.9), loud("d", -17.1)));
      List<Finding> f = variants(loud("a", -20), loud("b", -23), loud("c", -17));
      assertEquals(List.of("LOUDNESS_DIFFERS", "LOUDNESS_DIFFERS"), f.stream().map(Finding::code).toList(), describe(f));
      assertEquals(Severity.WARNING, f.get(0).severity());
      assertEquals("https://example.com/b.m3u8", f.get(0).source());
      assertNull(f.get(0).reference());
      assertEquals("The sound is 3.0 LU quieter than in a (-23.0 instead of -20.0 LUFS). It changes suddenly when the player changes "
          + "the quality.", f.get(0).message());
      assertTrue(f.get(1).message().startsWith("The sound is 3.0 LU louder than in a (-17.0 instead of -20.0 LUFS)."), describe(f));
    }

    /** ffmpeg prints one digit after the point, so exactly 3.0 is common. */
    @Test
    void exactlyThreeAtAnyLevel() {
      List<String> missed = new ArrayList<>();
      for (int tenths = -400; tenths <= -80; tenths++) {
        if (variants(loud("a", tenths / 10.0), loud("b", (tenths - 30) / 10.0)).isEmpty()) {
          missed.add(String.format(Locale.ROOT, "%.1f and %.1f", tenths / 10.0, (tenths - 30) / 10.0));
        }
      }
      assertEquals(List.of(), missed, "3.0 LU apart, but not reported");
    }

    /** The mean of the power: half of it at -20 and the rest nearly silent is 3 LU less. */
    @Test
    void severalSegmentsTogether() {
      Quality even = new Quality("a").sound(-20, 0, 6).sound(-20, 6, 6);
      Quality uneven = new Quality("b").sound(-20, 0, 6).sound(-60, 6, 6);
      nothing(variants(even, new Quality("b").sound(-18, 0, 6).sound(-24, 6, 6)));
      List<Finding> f = variants(even, uneven);
      assertEquals(1, f.size(), describe(f));
      assertTrue(f.get(0).message().contains("3.0 LU quieter than in a (-23.0 instead of -20.0 LUFS)"), describe(f));
    }

    @Test
    void silentParts() {
      nothing(variants(loud("a", -20), new Quality("b").silence(0, 6)));
      nothing(variants(new Quality("b").silence(0, 6), loud("a", -20)));
      nothing(variants(new Quality("a").sound(-20, 0, 6).sound(-20, 6, 6), new Quality("b").sound(-10, 0, 6).silence(6, 6)));
    }

    @Test
    void segmentsThatAreNotDecoded() {
      nothing(variants(loud("a", -20), new Quality("b").missing()));
      nothing(variants(loud("a", -20).missing(), loud("b", -10).missing()));
      nothing(variants(loud("a", -20), new Quality("b").show(moving(1), 0, 6)));
    }

    /** A downmix may be quieter than the surround sound. */
    @Test
    void differentChannels() {
      nothing(variants(loud("a", -20), new Quality("b").channels(6).sound(-27, 0, 6)));
      List<Finding> f = variants(loud("a", -20), new Quality("b").channels(6).sound(-27, 0, 6), loud("c", -27));
      assertEquals(List.of("https://example.com/c.m3u8"), f.stream().map(Finding::source).toList());
    }

    @Test
    void renditions() {
      List<Finding> f = renditions(loud("low", -20).audio("en", "English"), loud("high", -25).audio("en", "English"),
          loud("de", -30).audio("de", "Deutsch"), loud("comments", -30).audio("en", "Comments"));
      assertEquals(List.of("https://example.com/high.m3u8"), f.stream().map(Finding::source).toList(), describe(f));
      nothing(renditions(loud("a", -20).audio("en", "Main"), loud("b", -30).audio("de", "Main")));
      nothing(renditions(new Quality("a").channels(6).sound(-20, 0, 6).audio("en", "Main"), loud("b", -30).audio("en", "Main")));
      assertEquals(1, renditions(loud("a", -20).audio(null, "Main"), loud("b", -30).audio(null, "Main")).size());
      nothing(renditions(loud("a", -20), loud("b", -30)));
    }

    @Test
    void variantsAndRenditionsAreNotMixed() {
      nothing(ContentRules.across(List.of(loud("a", -20).decoded()), List.of(loud("b", -30).audio("en", "Main").decoded())));
    }

    @Test
    void playlistsWithOtherParts() {
      nothing(variants(new Quality("a").live().sound(-20, 0, 6), new Quality("b").live().sound(-30, 6, 6)));
      nothing(variants(new Quality("a").sound(-20, 0, 6), new Quality("b").sound(-30, 0, 6).sound(-30, 6, 6)));
      assertEquals(1, variants(new Quality("a").live().sound(-20, 0, 6), new Quality("b").live().sound(-30, 0.5, 6)).size());
    }

    /** Both start at zero, but one goes on for twelve seconds more, in which it gets loud. */
    @Test
    void partsOfOtherLengths() {
      nothing(variants(new Quality("a").sound(-30, 0, 2), new Quality("b").sound(-20, 0, 14)));
    }

    @Test
    void packedAudioWithoutTimestamps() {
      Content quiet = ContentTestAccess.decoded(summary(-30), null, true);
      Content loud = ContentTestAccess.decoded(summary(-20), null, true);
      assertEquals(1, variants(new Quality("a").segment(null, 6, quiet), new Quality("b").segment(null, 6, loud)).size());
      nothing(variants(new Quality("a").live().segment(null, 6, quiet), new Quality("b").live().segment(null, 6, loud)));
    }

    @Test
    void theTimestampsStartAgain() {
      assertEquals(1, variants(new Quality("a").clock(Quality.WRAP - 0.1).sound(-20, 0, 6), loud("b", -30)).size());
    }

    @Test
    void noPlaylists() {
      nothing(ContentRules.across(List.of(), List.of()));
      nothing(variants(loud("a", -20)));
    }
  }

  /** Every segment is measured once, whatever else is known about it. */
  @Test
  void theContentStaysWithItsSegment() {
    SegmentReport s = new Quality("a").show(BLACK, 0, 6).checked().segments().get(0);
    assertEquals(s.content(), s.redacted().content());
  }
}
