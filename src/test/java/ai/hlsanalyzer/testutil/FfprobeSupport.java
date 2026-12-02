package ai.hlsanalyzer.testutil;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.hlsanalyzer.probe.Ffprobe;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Skips ffprobe-dependent tests (via JUnit assumptions) when ffprobe is not on PATH. */
public final class FfprobeSupport {

  private static Boolean available;

  private FfprobeSupport() {}

  public static synchronized boolean onPath() {
    if (available == null) {
      boolean found = false;
      String path = System.getenv("PATH");
      if (path != null) {
        for (String dir : path.split(File.pathSeparator)) {
          if (dir.isEmpty()) {
            continue;
          }
          Path p = Path.of(dir, "ffprobe");
          Path exe = Path.of(dir, "ffprobe.exe");
          if (Files.isExecutable(p) || Files.isExecutable(exe)) {
            found = true;
            break;
          }
        }
      }
      available = found && new Ffprobe("ffprobe", Duration.ofSeconds(30)).available();
    }
    return available;
  }

  public static void assumeFfprobe() {
    assumeTrue(onPath(), "ffprobe is not on PATH; skipping media probe test");
  }

  public static Ffprobe ffprobe() {
    return new Ffprobe("ffprobe", Duration.ofSeconds(30));
  }
}
