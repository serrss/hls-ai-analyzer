package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.Pictures.BLACK;
import static ai.hlsanalyzer.testutil.Pictures.flat;
import static ai.hlsanalyzer.testutil.Pictures.frames;
import static ai.hlsanalyzer.testutil.Pictures.moving;
import static ai.hlsanalyzer.testutil.Pictures.pixels;
import static ai.hlsanalyzer.testutil.Pictures.still;
import static ai.hlsanalyzer.testutil.Pictures.summary;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.probe.Content.Frames;
import ai.hlsanalyzer.testutil.Pictures.Scene;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Black and frozen pictures. */
class ContentTest {

  private static Content content(Scene scene, double seconds) {
    return ContentTestAccess.decoded("", pixels(scene, 0, seconds), false);
  }

  @Test
  void blackAndFrozenSeconds() {
    Scene film = moving(1).with(BLACK, 1, 2).with(still(2), 3, 5.5);
    assertEquals(1.0, Content.black(frames(film, 0, 6)));
    assertEquals(2.5, Content.frozen(frames(film, 0, 6)));
    assertEquals(0.0, Content.black(frames(moving(1), 0, 6)));
    assertEquals(0.0, Content.frozen(frames(moving(1), 0, 6)));
  }

  @Test
  void withoutPictures() {
    for (Frames none : new Frames[] {null, new Frames(new byte[0]), new Frames(new byte[Frames.SIZE - 1])}) {
      assertNull(Content.black(none));
      assertNull(Content.frozen(none));
    }
    Content c = ContentTestAccess.decoded(summary(-20), null, true);
    assertFalse(c.allBlack());
    assertFalse(c.allFrozen());
    assertNull(c.frames());
  }

  @Test
  void allBlack() {
    Content c = content(BLACK, 6);
    assertTrue(c.allBlack());
    assertFalse(c.allFrozen(), "black is not called frozen too");
    assertEquals(6.0, c.seconds());
    assertFalse(content(BLACK.with(moving(1), 3, 3.1), 6).allBlack());
  }

  @ParameterizedTest
  @CsvSource({"0, true", "16, true", "24, true", "25, false", "128, false", "255, false"})
  void howDarkBlackIs(int brightness, boolean black) {
    assertEquals(black, content(flat(brightness), 2).allBlack());
  }

  @Test
  void noiseInBlack() {
    assertTrue(content(BLACK.noisy(1, 1), 4).allBlack());
  }

  /** The logo of a channel: 6x4 of 64x36 pixels. */
  @Test
  void aSmallLogoIsAPicture() {
    Scene logo = (x, y, t) -> x >= 55 && x < 61 && y >= 2 && y < 6 ? 200 : 16;
    assertFalse(content(logo, 4).allBlack());
    assertEquals(0.0, content(logo, 4).black());
    assertTrue(content(logo, 4).allFrozen());
  }

  @Test
  void allFrozen() {
    assertTrue(content(still(1), 6).allFrozen());
    assertTrue(content(still(1).noisy(1, 0.3), 6).allFrozen(), "an encoder changes it a little");
    assertFalse(content(still(1).with(still(2), 5, 6), 6).allFrozen());
    assertFalse(content(moving(1), 6).allFrozen());
  }

  /** Each picture is like the one before, but not like the first one. */
  @Test
  void aSlowFadeIsNotFrozen() {
    Content c = content((x, y, t) -> 60 + 8 * t, 6);
    assertFalse(c.allFrozen());
    assertTrue(c.frozen() < 1, "frozen for " + c.frozen());
  }

  /** One second or less says nothing about movement. */
  @ParameterizedTest
  @CsvSource({"1, false", "3, false", "8, false", "9, true"})
  void fewPictures(int count, boolean frozen) {
    assertEquals(frozen, content(still(1), count / 8.0).allFrozen());
    assertTrue(content(BLACK, count / 8.0).allBlack());
    assertEquals(count / 8.0, content(BLACK, count / 8.0).seconds());
  }

  @Test
  void aPictureThatIsCutOffDoesNotCount() {
    byte[] all = pixels(still(1), 0, 2);
    Frames f = new Frames(Arrays.copyOf(all, all.length - 1));
    assertEquals(15, f.count());
    assertEquals(15 / 8.0, Content.frozen(f));
  }

  @Test
  void theJsonHasNoPictures() throws Exception {
    Content c = Ffmpeg.content(summary(-20) + "[error] broken\n", pixels(BLACK, 0, 2), new byte[] {1, 2, 3}, true, false);
    assertEquals("{\"seconds\":2.0,\"black\":2.0,\"frozen\":2.0,\"loudness\":-20.0,\"peak\":-1.0,\"silent\":false,\"damage\":1,"
        + "\"firstError\":\"broken\"}", new ObjectMapper().writeValueAsString(c));
  }
}
