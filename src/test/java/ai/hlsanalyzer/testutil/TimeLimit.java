package ai.hlsanalyzer.testutil;

import java.time.Duration;

/**
 * How long a test may take that would take minutes if the program did some work again and again. The limits are strict, because
 * a fast machine hides such a mistake. A machine that is known to be slow says so: with {@code HLS_TEST_SLOWER=3} in its
 * environment, everything may take three times as long.
 */
public final class TimeLimit {

  private static final int SLOWER = Integer.parseInt(System.getenv().getOrDefault("HLS_TEST_SLOWER", "1"));

  private TimeLimit() {}

  public static Duration seconds(int s) {
    return Duration.ofSeconds((long) s * SLOWER);
  }

  /** For a time that the test measures itself. */
  public static long millis(int ms) {
    return (long) ms * SLOWER;
  }
}
