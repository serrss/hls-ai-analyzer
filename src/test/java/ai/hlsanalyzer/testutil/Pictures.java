package ai.hlsanalyzer.testutil;

import ai.hlsanalyzer.probe.Content.Frames;
import java.util.Locale;
import java.util.Random;

/** Small gray pictures like those that ffmpeg makes of a segment, and what it says about the sound, without any media. */
public final class Pictures {

  private Pictures() {}

  /** What a film shows: the brightness from 0 to 255 at a place of the picture and a time in seconds. */
  @FunctionalInterface
  public interface Scene {
    double at(int x, int y, double time);

    /** The same film, but everything happens later. */
    default Scene later(double seconds) {
      return (x, y, t) -> at(x, y, t - seconds);
    }

    /** Shows {@code other} from one time to another. */
    default Scene with(Scene other, double from, double to) {
      return (x, y, t) -> t >= from && t < to ? other.at(x, y, t) : at(x, y, t);
    }

    /** As another encoder or HDR makes it. */
    default Scene graded(double contrast, double brightness) {
      return (x, y, t) -> 128 + contrast * (at(x, y, t) - 128) + brightness;
    }

    default Scene noisy(long seed, double strength) {
      Random random = new Random(seed);
      return (x, y, t) -> at(x, y, t) + strength * random.nextGaussian();
    }
  }

  public static final Scene BLACK = flat(16);

  public static Scene flat(int brightness) {
    return (x, y, t) -> brightness;
  }

  /** A smooth random pattern with much contrast. Each wave moves at its own speed, so it never looks the same again. */
  public static Scene moving(long seed) {
    Random random = new Random(seed);
    double[][] waves = new double[8][];
    for (int i = 0; i < waves.length; i++) {
      waves[i] = new double[] {random.nextDouble() * 0.5 - 0.25, random.nextDouble() * 0.5 - 0.25, 0.5 + random.nextDouble() * 1.5,
          random.nextDouble() * 2 * Math.PI};
    }
    return (x, y, t) -> {
      double sum = 0;
      for (double[] w : waves) {
        sum += Math.sin(w[0] * x + w[1] * y + w[2] * t + w[3]);
      }
      return 128 + 25 * sum;
    };
  }

  /** One picture of {@link #moving} that stays. */
  public static Scene still(long seed) {
    Scene moving = moving(seed);
    return (x, y, t) -> moving.at(x, y, 0);
  }

  /** The pictures from {@code start} on. */
  public static byte[] pixels(Scene scene, double start, double seconds) {
    byte[] out = new byte[(int) Math.round(seconds * Frames.PER_SECOND) * Frames.SIZE];
    for (int i = 0; i < out.length; i++) {
      int at = i % Frames.SIZE;
      double brightness = scene.at(at % Frames.WIDTH, at / Frames.WIDTH, start + i / Frames.SIZE / (double) Frames.PER_SECOND);
      out[i] = (byte) Math.round(Math.max(0, Math.min(255, brightness)));
    }
    return out;
  }

  public static Frames frames(Scene scene, double start, double seconds) {
    return new Frames(pixels(scene, start, seconds));
  }

  /** What ffmpeg prints after it has measured the sound. */
  public static String summary(String loudness, String peak) {
    return "[Parsed_ebur128_2 @ 0x7fdb42f311c0] [info] Summary:\n\n  Integrated loudness:\n    I:         " + loudness + " LUFS\n"
        + "    Threshold: -31.8 LUFS\n\n  Loudness range:\n    LRA:         0.0 LU\n    Threshold: -41.8 LUFS\n"
        + "    LRA low:   -21.8 LUFS\n    LRA high:  -21.8 LUFS\n\n  True peak:\n    Peak:      " + peak + " dBFS\n";
  }

  public static String summary(double loudness) {
    return summary(String.format(Locale.ROOT, "%.1f", loudness), "-1.0");
  }

  public static final String SILENT = summary("-70.0", "-inf");
}
