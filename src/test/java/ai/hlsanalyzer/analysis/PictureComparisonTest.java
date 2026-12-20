package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Pictures.BLACK;
import static ai.hlsanalyzer.testutil.Pictures.flat;
import static ai.hlsanalyzer.testutil.Pictures.moving;
import static ai.hlsanalyzer.testutil.Pictures.still;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.probe.ContentTestAccess;
import ai.hlsanalyzer.testutil.Pictures;
import ai.hlsanalyzer.testutil.Pictures.Scene;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Whether all qualities show the same picture at the same time. */
class PictureComparisonTest {

  private static final String SHIFTED = "VARIANT_PICTURE_SHIFTED";
  private static final String DIFFERS = "VARIANT_PICTURE_DIFFERS";
  private static final Scene FILM = moving(1);

  private static List<Finding> compare(Quality... qualities) {
    return ContentRules.across(Stream.of(qualities).map(Quality::decoded).toList(), List.of());
  }

  private static void nothing(Quality... qualities) {
    List<Finding> f = compare(qualities);
    assertTrue(f.isEmpty(), describe(f));
  }

  /** The only finding, which must be about {@code odd}. */
  private static Finding found(String code, Quality odd, Quality... all) {
    List<Finding> f = compare(all);
    assertEquals(List.of(code + " " + odd.url()), f.stream().map(x -> x.code() + " " + x.source()).toList(), describe(f));
    assertEquals(Severity.ERROR, f.get(0).severity());
    assertEquals("RFC 8216 §6.2.4", f.get(0).reference());
    return f.get(0);
  }

  /** Two segments of six seconds. */
  private static Quality film(String name, Scene scene) {
    return new Quality(name).show(scene, 0, 6).show(scene, 6, 6);
  }

  // ---------------------------------------------------------------- earlier and later

  @Nested
  class Shifted {

    @Test
    void qualitiesInStep() {
      nothing(film("a", FILM), film("b", FILM), film("c", FILM));
    }

    @ParameterizedTest
    @CsvSource({"0.5, 0.5s later", "1, 1.0s later", "1.5, 1.5s later", "3, 3.0s later", "4, 4.0s later", "-0.5, 0.5s earlier",
        "-1, 1.0s earlier", "-1.5, 1.5s earlier", "-3, 3.0s earlier", "-4, 4.0s earlier"})
    void theOddOneOutIsReported(double seconds, String expected) {
      for (int odd = 0; odd < 3; odd++) {
        Quality[] all = new Quality[3];
        for (int i = 0; i < all.length; i++) {
          all[i] = film("q" + i, i == odd ? FILM.later(seconds) : FILM);
        }
        assertEquals("This quality shows the same picture " + expected + " than " + (odd == 0 ? "q1" : "q0") + ", although the "
            + "timestamps are the same. Viewers see a part twice, or miss one, when the player changes the quality.",
            found(SHIFTED, all[odd], all).message());
      }
    }

    @Test
    void ofTwoTheSecondIsReported() {
      Quality b = film("b", FILM.later(1));
      assertTrue(found(SHIFTED, b, film("a", FILM), b).message().contains(" 1.0s later than a,"));
      Quality c = film("c", FILM);
      assertTrue(found(SHIFTED, c, film("b", FILM.later(1)), c).message().contains(" 1.0s earlier than b,"));
    }

    @Test
    void severalOfThem() {
      List<Finding> f = compare(film("late", FILM.later(2)), film("a", FILM), film("early", FILM.later(-1)), film("b", FILM),
          film("c", FILM));
      assertEquals(List.of("https://example.com/late.m3u8", "https://example.com/early.m3u8"), f.stream().map(Finding::source).toList());
      assertTrue(f.get(0).message().contains("2.0s later than a,") && f.get(1).message().contains("1.0s earlier than a,"), describe(f));
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.125, 0.25, 0.375, -0.125, -0.25, -0.375})
    void lessThanHalfASecondIsNoticedByNobody(double seconds) {
      nothing(film("a", FILM), film("b", FILM.later(seconds)), film("c", FILM));
    }

    /** One segment of six seconds is enough. */
    @ParameterizedTest
    @ValueSource(doubles = {0.5, 3, -3})
    void oneSegment(double seconds) {
      Quality b = new Quality("b").show(FILM.later(seconds), 0, 6);
      found(SHIFTED, b, new Quality("a").show(FILM, 0, 6), b);
    }

    /** A still scene looks the same at any time, so it doesn't tell. */
    @Test
    void stillScenes() {
      Scene slide = still(3);
      nothing(film("a", slide), film("b", slide.later(1)));
      nothing(film("a", slide.noisy(1, 2)), film("b", slide.noisy(2, 2)));
    }

    /** A still scene with a cut tells it. */
    @Test
    void aCutBetweenStillScenes() {
      Scene slides = still(3).with(still(4), 5, 99);
      Quality b = film("b", slides.later(1));
      assertTrue(found(SHIFTED, b, film("a", slides), b).message().contains(" 1.0s later than a,"));
    }
  }

  // ---------------------------------------------------------------- other encoders

  @Nested
  class OtherEncoders {

    @ParameterizedTest
    @CsvSource({"1, 0, 4", "0.6, 0, 1", "0.5, -40, 2", "1, 30, 0", "1.4, 0, 0"})
    void noiseBrightnessAndContrast(double contrast, double brightness, double noise) {
      Scene other = FILM.graded(contrast, brightness).noisy(7, noise);
      nothing(film("a", FILM), film("b", other));
      Quality late = film("late", other.later(1));
      assertTrue(found(SHIFTED, late, film("a", FILM), late).message().contains(" 1.0s later than a,"));
    }

    /** HDR has another transfer curve, which no factor undoes. */
    @Test
    void anotherCurve() {
      nothing(film("sdr", FILM), film("hdr", (x, y, t) -> 255 * Math.pow(Math.max(0, FILM.at(x, y, t)) / 255, 1.6)));
    }
  }

  // ---------------------------------------------------------------- another picture

  @Nested
  class Differs {

    @Test
    void anotherFilm() {
      Quality ad = film("ad", moving(2));
      assertEquals("This quality shows something else than a at the same time. Viewers land in another picture when the player "
          + "changes the quality.", found(DIFFERS, ad, film("a", FILM), ad, film("b", FILM)).message());
      Quality first = film("first", moving(2));
      assertTrue(found(DIFFERS, first, first, film("a", FILM), film("b", FILM)).message().contains("something else than a at"));
    }

    @Test
    void blackInOne() {
      Quality black = film("black", BLACK);
      assertEquals("This quality is black for 12.0s in which a shows a picture.",
          found(DIFFERS, black, film("a", FILM), black).message());
      assertEquals("This quality is black for 12.0s in which a shows a picture.",
          found(DIFFERS, black, film("a", FILM), film("b", FILM), black).message());
    }

    /** Nothing says that the first quality is the right one. */
    @Test
    void blackInTheFirstOfSeveral() {
      Quality black = film("black", BLACK);
      assertEquals("This quality is black for 12.0s in which a shows a picture.",
          found(DIFFERS, black, black, film("a", FILM), film("b", FILM)).message());
    }

    @Test
    void blackInTheFirstOfTwo() {
      Quality black = film("black", BLACK);
      found(DIFFERS, black, black, film("a", FILM));
    }

    @Test
    void blackForAWhile() {
      Quality gap = film("gap", FILM.with(BLACK, 4, 7));
      assertEquals("This quality is black for 3.0s in which a shows a picture.",
          found(DIFFERS, gap, film("a", FILM), film("b", FILM), gap).message());
    }

    @Test
    void blackForAWhileInTheFirstOfSeveral() {
      Quality gap = film("gap", FILM.with(BLACK, 4, 7));
      found(DIFFERS, gap, gap, film("a", FILM), film("b", FILM));
    }

    @ParameterizedTest
    @CsvSource({"0.875, false", "1, true"})
    void blackForAMoment(double seconds, boolean reported) {
      List<Finding> f = compare(film("a", FILM), film("b", FILM.with(BLACK, 2, 2 + seconds)));
      assertEquals(reported ? List.of(DIFFERS) : List.of(), f.stream().map(Finding::code).toList(), describe(f));
    }

    @Test
    void blackInAll() {
      nothing(film("a", BLACK), film("b", BLACK), film("c", BLACK));
      Scene fades = FILM.with(BLACK, 0, 3);
      nothing(film("a", fades), film("b", fades));
    }

    /** One color everywhere isn't black, and there is nothing in it to compare. */
    @Test
    void aFlatPicture() {
      nothing(film("a", FILM), film("b", flat(120)));
    }
  }

  // ---------------------------------------------------------------- which pictures belong together

  @Nested
  class Times {

    /** Six seconds here, four there. */
    private Quality[] differentLengths(Scene second, double clock) {
      return new Quality[] {new Quality("a").clock(clock).show(FILM, 0, 6).show(FILM, 6, 6).show(FILM, 12, 6),
          new Quality("b").clock(clock).show(second, 0, 4).show(second, 4, 4).show(second, 8, 4).show(second, 12, 4)};
    }

    @Test
    void segmentsOfDifferentLengths() {
      nothing(differentLengths(FILM, 10));
      Quality[] late = differentLengths(FILM.later(1.5), 10);
      assertTrue(found(SHIFTED, late[1], late).message().contains(" 1.5s later than a,"));
      Quality[] black = differentLengths(FILM.with(BLACK, 5, 7), 10);
      assertTrue(found(DIFFERS, black[1], black).message().contains("black for 2.0s"));
    }

    /** They begin at other times, and the pictures of one don't fall on those of the other. */
    @Test
    void segmentsThatStartAtDifferentTimes() {
      nothing(new Quality("a").show(FILM, 0, 6), new Quality("b").show(FILM, 2.04, 6));
      nothing(new Quality("a").show(FILM, 2.04, 6), new Quality("b").show(FILM, 0, 6));
      Quality late = new Quality("late").show(FILM.later(1), 2.04, 6);
      assertTrue(found(SHIFTED, late, new Quality("a").show(FILM, 0, 6), late).message().contains(" 1.0s later than a,"));
    }

    /** The timestamps start again between the segments, or within one. */
    @ParameterizedTest
    @ValueSource(doubles = {6, 3, 0.02, 11, 17})
    void theTimestampsStartAgain(double after) {
      nothing(differentLengths(FILM, Quality.WRAP - after));
      Quality[] late = differentLengths(FILM.later(-1), Quality.WRAP - after);
      assertTrue(found(SHIFTED, late[1], late).message().contains(" 1.0s earlier than a,"));
    }

    @Test
    void oneSideOfTheWrapEach() {
      Quality a = new Quality("a").clock(Quality.WRAP - 0.04).show(FILM, 0, 6);
      Quality b = new Quality("b").show(FILM, 0, 6);
      nothing(a, b);
      nothing(b, a);
    }

    /** Timestamps of fMP4 have 64 bits. */
    @Test
    void mp4DoesNotStartAgain() {
      String mp4 = "mov,mp4,m4a,3gp,3g2,mj2";
      nothing(new Quality("a").format(mp4).show(FILM, 0, 6), new Quality("b").format(mp4).clock(Quality.WRAP).show(moving(2), 0, 6));
      Quality b = new Quality("b").format(mp4).clock(Quality.WRAP).show(moving(2), 0, 6);
      found(DIFFERS, b, new Quality("a").format(mp4).clock(Quality.WRAP).show(FILM, 0, 6), b);
    }

    @Test
    void noCommonTime() {
      nothing(new Quality("a").show(FILM, 0, 6), new Quality("b").show(moving(2), 6, 6));
      nothing(new Quality("a").show(FILM, 0, 6), new Quality("b").show(BLACK, 600, 6));
      nothing(new Quality("a").show(FILM, 0, 6), new Quality("b").show(moving(2), 50_000, 6));
    }

    @ParameterizedTest
    @CsvSource({"1.875, false", "2, true"})
    void tooLittleInCommon(double seconds, boolean reported) {
      List<Finding> f = compare(new Quality("a").show(FILM, 0, 6), new Quality("b").show(moving(2), 6 - seconds, 6));
      assertEquals(reported ? List.of(DIFFERS) : List.of(), f.stream().map(Finding::code).toList(), describe(f));
    }

    /** The start of such a segment is that of the sound, so it doesn't say when the picture begins. */
    @Test
    void soundThatStartsLongBeforeThePicture() {
      nothing(new Quality("a").show(FILM, 0, 6), new Quality("b").avOffset(-0.5).show(FILM.later(-0.5), 0, 6));
      nothing(new Quality("a").show(FILM, 0, 6), new Quality("b").avOffset(-0.02).show(FILM, 0, 6));
    }

    /** Many encoders start the timestamps again for each ad, so the same time comes several times. */
    @Test
    void theSameTimestampsAfterADiscontinuity() {
      List<Quality> all = new ArrayList<>();
      for (String name : List.of("a", "b")) {
        Quality q = new Quality(name);
        for (int part = 0; part < 3; part++) {
          q.show(moving(10 + part), 0, 6).discontinuity();
        }
        all.add(q);
      }
      nothing(all.toArray(Quality[]::new));
    }

    @Test
    void blackAfterADiscontinuity() {
      nothing(new Quality("a").show(FILM, 0, 6).discontinuity().show(BLACK, 0, 6),
          new Quality("b").show(FILM, 0, 6).discontinuity().show(BLACK, 0, 6));
    }
  }

  // ---------------------------------------------------------------- nothing to compare

  @Nested
  class NothingToCompare {

    @Test
    void oneQualityOrNone() {
      nothing();
      nothing(film("a", FILM));
      nothing(new Quality("a"), new Quality("b"));
      nothing(film("a", FILM), new Quality("b"));
    }

    @Test
    void soundOnly() {
      nothing(film("a", FILM), new Quality("sound").sound(-20, 0, 6).sound(-20, 6, 6), film("b", FILM));
    }

    @Test
    void segmentsThatAreNotDecoded() {
      nothing(film("a", FILM), new Quality("b").missing().segment(0.0, 6, null));
      Quality late = new Quality("late").missing().show(FILM.later(1), 6, 6);
      found(SHIFTED, late, film("a", FILM), late);
    }

    @Test
    void withoutTimestamps() {
      Quality none = new Quality("none").segment(null, 6,
          ContentTestAccess.decoded("", Pictures.pixels(moving(2), 0, 6), false));
      nothing(film("a", FILM), none);
    }
  }
}
