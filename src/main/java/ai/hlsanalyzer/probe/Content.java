package ai.hlsanalyzer.probe;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What a segment shows and sounds like once it is decoded.
 *
 * @param seconds    how much of it was looked at
 * @param black      how many of these seconds are black, or null without a picture
 * @param frozen     the longest time in seconds in which the picture doesn't change, or null without a picture
 * @param loudness   in LUFS (ITU-R BS.1770), or null when it is silent or has no sound
 * @param peak       the highest true peak in dBFS, or null when it is silent or has no sound
 * @param silent     whether the sound is silent all the time, or null without sound
 * @param damage     how many times the decoder found broken data
 * @param firstError what it said the first time, or null
 * @param frames     small gray pictures to compare qualities with, or null
 * @param picture    a JPEG picture from the middle of the segment, or null
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties({"frames", "picture"})
public record Content(double seconds, Double black, Double frozen, Double loudness, Double peak, Boolean silent, int damage,
                      String firstError, Frames frames, byte[] picture) {

  /** Small gray pictures, {@link #PER_SECOND} for each second, from the first one on. */
  public record Frames(byte[] pixels) {

    public static final int WIDTH = 64;
    public static final int HEIGHT = 36;
    public static final int SIZE = WIDTH * HEIGHT;
    public static final int PER_SECOND = 8;

    public int count() {
      return pixels.length / SIZE;
    }

    int pixel(int frame, int i) {
      return pixels[frame * SIZE + i] & 0xFF;
    }

    /** No pixel is brighter than dark gray. A channel logo alone is enough for a picture that isn't black. */
    public boolean black(int frame) {
      for (int i = 0; i < SIZE; i++) {
        if (pixel(frame, i) > BLACK) {
          return false;
        }
      }
      return true;
    }

    /** An encoder never repeats a still picture exactly, so a step of brightness more or less is no change. */
    boolean same(int a, int b) {
      for (int i = 0; i < SIZE; i++) {
        if (Math.abs(pixel(a, i) - pixel(b, i)) > STILL) {
          return false;
        }
      }
      return true;
    }
  }

  static final int BLACK = 24;
  static final int STILL = 2;

  /** Measures the pictures. Null without any. */
  static Double black(Frames f) {
    if (f == null || f.count() == 0) {
      return null;
    }
    int n = 0;
    for (int i = 0; i < f.count(); i++) {
      n += f.black(i) ? 1 : 0;
    }
    return n / (double) Frames.PER_SECOND;
  }

  /** The longest run of pictures like the first one of the run. Null without any. */
  static Double frozen(Frames f) {
    if (f == null || f.count() == 0) {
      return null;
    }
    int longest = 1;
    int from = 0;
    for (int i = 1; i < f.count(); i++) {
      if (!f.same(from, i)) {
        from = i;
      }
      longest = Math.max(longest, i - from + 1);
    }
    return longest == 1 ? 0 : longest / (double) Frames.PER_SECOND;
  }

  /** Black from beginning to end. */
  public boolean allBlack() {
    return black != null && black > 0 && black >= frames.count() / (double) Frames.PER_SECOND;
  }

  /** One still picture from beginning to end, and not black. */
  public boolean allFrozen() {
    return frozen != null && !allBlack() && frames.count() > Frames.PER_SECOND && frozen >= frames.count() / (double) Frames.PER_SECOND;
  }
}
