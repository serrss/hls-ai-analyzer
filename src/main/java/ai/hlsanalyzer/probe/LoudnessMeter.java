package ai.hlsanalyzer.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Measures loudness with ffmpeg, as ITU-R BS.1770 and EBU R 128 define it. ffmpeg says how loud each 400 ms are, ten times a second.
 * Those are the blocks that the loudness of a program is made of, so parts of a stream can be put together before the average.
 */
public final class LoudnessMeter {

  /** Blocks per second. */
  public static final int PER_SECOND = 10;
  /** Quieter blocks don't count: silence is not a part of the program. */
  private static final double SILENCE = -70;
  /** Nor do those that are this much quieter than the average, such as the pauses between words. */
  private static final double QUIET = -10;
  private static final long MAX_LOG = 32L * 1024 * 1024;

  /** Each line begins with the name of the filter. Texts from the file are printed as well, and can't look like this. */
  private static final Pattern BLOCK = Pattern.compile("^\\[Parsed_ebur128_\\d+ @ [^\\]\\s]+\\] t: *[-\\d.]+ .*?\\bM: *(-?\\d+(?:\\.\\d+)?) ",
      Pattern.MULTILINE | Pattern.UNIX_LINES);
  private static final Pattern DOLBY = Pattern.compile("^ *Stream #0:\\d+[^ ]*: Audio: e?ac3\\b", Pattern.MULTILINE | Pattern.UNIX_LINES);

  private final String executable;
  private final Duration timeout;

  public LoudnessMeter(String executable, Duration timeout) {
    this.executable = executable;
    this.timeout = timeout;
  }

  /** Whether ffmpeg is there and can measure. */
  public boolean available() {
    try {
      Process p = new ProcessBuilder(executable, "-hide_banner", "-filters").redirectError(ProcessBuilder.Redirect.DISCARD).start();
      String filters = new String(p.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
      return p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS) && filters.contains(" ebur128 ");
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** How loud each block of the first sound track of {@code file} is, in LUFS. */
  public double[] blocks(Path file) throws Ffprobe.ProbeException {
    String log = run(file, false);
    // Dolby Digital says how loud it is, and receivers turn it down by that. Without it, the numbers aren't what viewers hear.
    return parse(DOLBY.matcher(log).find() ? run(file, true) : log);
  }

  static double[] parse(String log) {
    return BLOCK.matcher(log).results().mapToDouble(m -> Double.parseDouble(m.group(1))).toArray();
  }

  private String run(Path file, boolean dolby) throws Ffprobe.ProbeException {
    Path log = null;
    Process p = null;
    try {
      log = Files.createTempFile("hls-analyzer-loudness", ".log");
      p = new ProcessBuilder(command(file, dolby)).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(log.toFile()).start();
      if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new Ffprobe.ProbeException("ffmpeg timed out after " + timeout.toSeconds() + "s", null);
      }
      if (Files.size(log) > MAX_LOG) {
        throw new Ffprobe.ProbeException("ffmpeg can't read the sound", null);
      }
      return Files.readString(log, StandardCharsets.ISO_8859_1);
    } catch (IOException e) {
      throw new Ffprobe.ProbeException("could not run ffmpeg: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Ffprobe.ProbeException("interrupted", e);
    } finally {
      if (p != null) {
        p.destroyForcibly();
      }
      if (log != null) {
        log.toFile().delete();
      }
    }
  }

  List<String> command(Path file, boolean dolby) {
    List<String> c = new ArrayList<>(List.of(executable, "-nostdin", "-hide_banner", "-nostats", "-v", "info", "-threads", "2"));
    if (dolby) {
      c.addAll(List.of("-drc_scale", "0", "-target_level", "-24"));
    }
    c.addAll(Ffprobe.ONLY_MEDIA);
    // One channel comes out of two speakers, which is louder than the measurement of a single one says.
    c.addAll(List.of("-i", file.toAbsolutePath().toString(), "-map", "0:a:0", "-af", "ebur128=dualmono=true", "-f", "null", "-"));
    return c;
  }

  /** How loud all these blocks are together (integrated loudness, in LUFS), or null when they are silent. */
  public static Double integrated(Stream<double[]> parts) {
    double[] all = parts.flatMapToDouble(java.util.Arrays::stream).filter(l -> l >= SILENCE).toArray();
    if (all.length == 0) {
      return null;
    }
    double limit = average(all) + QUIET;
    return average(java.util.Arrays.stream(all).filter(l -> l > limit).toArray());
  }

  /** The loudness of the average power, not the average of the loudness. */
  private static double average(double[] blocks) {
    double power = 0;
    for (double l : blocks) {
      power += Math.pow(10, l / 10);
    }
    return 10 * Math.log10(power / blocks.length);
  }
}
