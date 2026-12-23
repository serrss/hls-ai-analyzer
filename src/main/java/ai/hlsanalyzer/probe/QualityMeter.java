package ai.hlsanalyzer.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Says how much a picture differs from a better one of the same moment, with a metric of ffmpeg. */
public final class QualityMeter {

  /** How it is measured. */
  public enum Metric {
    /** Netflix's estimate of what viewers think, from 0 to 100. */
    VMAF("libvmaf", Pattern.compile("VMAF score: (\\d+(?:\\.\\d+)?)")),
    /** How alike the structures are, from 0 to 1. Says less about what people see, but every ffmpeg has it. */
    SSIM("ssim", Pattern.compile("SSIM Y:(\\d+(?:\\.\\d+)?)"));

    private final String filter;
    private final Pattern result;

    Metric(String filter, Pattern result) {
      this.filter = filter;
      this.result = result;
    }
  }

  /** Enough to see a difference, and quick enough for a ladder with many steps. */
  private static final int MAX_SECONDS = 10;
  /** The usual model of VMAF is about a TV with 1080 lines. */
  static final int MAX_HEIGHT = 1080;
  private static final int PICTURES = 40;
  private static final long MAX_PIXELS = 8192L * 4320;

  private final String executable;
  private final Duration timeout;
  private final Metric metric;

  private QualityMeter(String executable, Duration timeout, Metric metric) {
    this.executable = executable;
    this.timeout = timeout;
    this.metric = metric;
  }

  /** Null when there is no ffmpeg, or one without any of the metrics. */
  public static QualityMeter of(String executable, Duration timeout) {
    String filters;
    try {
      filters = run(List.of(executable, "-nostdin", "-hide_banner", "-filters"), timeout);
    } catch (Ffprobe.ProbeException e) {
      return null;
    }
    for (Metric m : Metric.values()) {
      if (Pattern.compile("(?m)^ *[A-Z.|]{2,3} +" + m.filter + " ").matcher(filters).find()) {
        return new QualityMeter(executable, timeout, m);
      }
    }
    return null;
  }

  public Metric metric() {
    return metric;
  }

  /**
   * @param best            the segment to compare with
   * @param width           of the pictures in {@code best}
   * @param picturesPerSecond the lower rate of both
   * @return the average of all compared pictures
   */
  public double measure(Path file, Path best, int width, int height, double picturesPerSecond) throws Ffprobe.ProbeException {
    Matcher m = metric.result.matcher(run(command(file, best, width, height, picturesPerSecond), timeout));
    String last = null;
    while (m.find()) {
      last = m.group(1);
    }
    if (last == null) {
      throw new Ffprobe.ProbeException("ffmpeg could not compare the pictures", null);
    }
    return Double.parseDouble(last);
  }

  List<String> command(Path file, Path best, int width, int height, double picturesPerSecond) {
    int h = Math.min(height, MAX_HEIGHT) / 2 * 2;
    int w = (int) Math.round(width * (double) h / height / 2) * 2;
    double rate = picturesPerSecond > 0 && picturesPerSecond <= 240 ? picturesPerSecond : 25;
    // Each one starts at zero. Both begin with the key frame of the same moment.
    String same = String.format(Locale.ROOT, "setpts=PTS-STARTPTS,trim=end=%d,fps=%.5f,scale=%d:%d:flags=bicubic,format=yuv420p", MAX_SECONDS, rate, w, h);
    String filter = metric.filter;
    if (metric == Metric.VMAF) {
      filter += "=n_threads=2:shortest=1:n_subsample=" + Math.max(1, (int) (rate * MAX_SECONDS / PICTURES / 2));
    } else {
      filter += "=shortest=1";
    }
    List<String> c = new ArrayList<>(List.of(executable, "-nostdin", "-hide_banner", "-nostats", "-v", "info"));
    for (Path p : List.of(file, best)) {
      c.addAll(List.of("-threads", "2", "-max_pixels", String.valueOf(MAX_PIXELS)));
      c.addAll(Ffprobe.ONLY_MEDIA);
      c.addAll(List.of("-i", p.toAbsolutePath().toString()));
    }
    c.addAll(List.of("-lavfi", "[0:v:0]" + same + "[a];[1:v:0]" + same + "[b];[a][b]" + filter, "-f", "null", "-"));
    return c;
  }

  private static final int MAX_OUTPUT = 4 * 1024 * 1024;

  /** What the program says, on both channels. */
  private static String run(List<String> command, Duration timeout) throws Ffprobe.ProbeException {
    Path out = null;
    Process p = null;
    try {
      out = Files.createTempFile("hls-analyzer-quality", ".log");
      out.toFile().deleteOnExit(); // when the user cancels
      p = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile()).start();
      p.getOutputStream().close();
      if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new Ffprobe.ProbeException("ffmpeg timed out after " + timeout.toSeconds() + "s", null);
      }
      long size = Files.size(out);
      try (var in = Files.newByteChannel(out)) {
        in.position(Math.max(0, size - MAX_OUTPUT)); // the result comes last
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate((int) Math.min(size, MAX_OUTPUT));
        while (b.hasRemaining() && in.read(b) >= 0) {
          // until it is full
        }
        return new String(b.array(), 0, b.position(), StandardCharsets.ISO_8859_1);
      }
    } catch (IOException e) {
      throw new Ffprobe.ProbeException("could not run ffmpeg: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Ffprobe.ProbeException("interrupted", e);
    } finally {
      if (p != null) {
        p.destroyForcibly();
      }
      if (out != null) {
        try {
          Files.deleteIfExists(out);
        } catch (IOException ignored) {
          // best effort
        }
      }
    }
  }
}
