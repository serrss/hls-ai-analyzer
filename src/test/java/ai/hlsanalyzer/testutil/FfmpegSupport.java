package ai.hlsanalyzer.testutil;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.hlsanalyzer.probe.Ffmpeg;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Skips tests that need ffmpeg and ffprobe when they are not on PATH, and makes short clips for the others. */
public final class FfmpegSupport {

  private static Boolean available;

  private FfmpegSupport() {}

  public static synchronized void assumeFfmpeg() {
    FfprobeSupport.assumeFfprobe();
    if (available == null) {
      available = ffmpeg().available();
    }
    assumeTrue(available, "ffmpeg is not on PATH; skipping test with decoded media");
  }

  public static Ffmpeg ffmpeg() {
    return new Ffmpeg("ffmpeg", Duration.ofSeconds(30));
  }

  /** H.264 that is fast to encode, with a key frame every second at ten pictures per second. */
  public static final List<String> H264 = List.of("-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-bf", "0", "-g",
      "10", "-keyint_min", "10", "-sc_threshold", "0");

  /**
   * Makes a clip. The test is skipped when this ffmpeg can't.
   *
   * @param sources what to show and to play, as filters such as {@code sine}
   */
  public static Path clip(Path file, List<String> sources, String... options) throws Exception {
    List<String> command = new ArrayList<>(List.of("ffmpeg", "-v", "error", "-nostdin", "-y"));
    for (String s : sources) {
      command.addAll(List.of("-f", "lavfi", "-i", s));
    }
    command.addAll(List.of(options));
    command.add(file.toString());
    Path log = Files.createTempFile(file.getParent(), "ffmpeg", ".log");
    Process p = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    try {
      assertTrue(p.waitFor(60, TimeUnit.SECONDS), "ffmpeg hangs");
    } finally {
      p.destroyForcibly();
    }
    assumeTrue(p.exitValue() == 0, () -> "ffmpeg can't make " + file.getFileName());
    return file;
  }

  /** An MPEG-TS clip of that many seconds with picture and sound. */
  public static Path clip(Path file, double seconds, String picture, String sound, String... options) throws Exception {
    List<String> all = new ArrayList<>(H264);
    all.addAll(List.of("-c:a", "aac", "-ac", "2", "-t", String.valueOf(seconds)));
    all.addAll(List.of(options));
    all.addAll(List.of("-f", "mpegts"));
    return clip(file, List.of(picture, sound), all.toArray(String[]::new));
  }
}
