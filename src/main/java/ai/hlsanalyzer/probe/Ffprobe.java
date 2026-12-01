package ai.hlsanalyzer.probe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Runs ffprobe on a local file and parses its JSON output. */
public final class Ffprobe {

  /** ffprobe failed: not installed, timed out, non-zero exit, or unreadable output. */
  public static final class ProbeException extends Exception {
    public ProbeException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  private static final ObjectMapper JSON = new ObjectMapper();

  private final String executable;
  private final Duration timeout;

  public Ffprobe(String executable, Duration timeout) {
    this.executable = executable;
    this.timeout = timeout;
  }

  /** True when {@code executable -version} runs successfully. */
  public boolean available() {
    try {
      Process p = new ProcessBuilder(executable, "-version").redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
      if (!p.waitFor(10, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        return false;
      }
      return p.exitValue() == 0;
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  public ProbeResult probe(Path file) throws ProbeException {
    Path out = null;
    Path err = null;
    try {
      out = Files.createTempFile("hls-analyzer-ffprobe", ".json");
      err = Files.createTempFile("hls-analyzer-ffprobe", ".err");
      Process p = new ProcessBuilder(executable, "-v", "error", "-show_format", "-show_streams",
          "-print_format", "json", file.toAbsolutePath().toString())
          .redirectOutput(out.toFile())
          .redirectError(err.toFile())
          .start();
      if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        p.destroyForcibly();
        throw new ProbeException("ffprobe timed out after " + timeout.toSeconds() + "s", null);
      }
      String stderr = Files.readString(err, StandardCharsets.UTF_8).strip();
      if (p.exitValue() != 0) {
        throw new ProbeException("ffprobe exited with " + p.exitValue()
            + (stderr.isEmpty() ? "" : ": " + firstLine(stderr)), null);
      }
      return parse(Files.readString(out, StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new ProbeException("could not run ffprobe: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ProbeException("interrupted", e);
    } finally {
      deleteQuietly(out);
      deleteQuietly(err);
    }
  }

  /**
   * Whether the first video frame in {@code file} is a key frame. Returns false when no frame can
   * be decoded from the file alone (e.g. it starts mid-GOP without SPS/PPS), and null when ffprobe
   * fails outright. Call it only for files that contain a video stream.
   */
  public Boolean firstVideoFrameIsKey(Path file) throws ProbeException {
    Path out = null;
    Path err = null;
    try {
      out = Files.createTempFile("hls-analyzer-frames", ".json");
      err = Files.createTempFile("hls-analyzer-frames", ".err");
      Process p = new ProcessBuilder(executable, "-v", "error", "-select_streams", "v:0", "-read_intervals", "%+#1",
          "-show_entries", "frame=key_frame,pict_type", "-print_format", "json", file.toAbsolutePath().toString())
          .redirectOutput(out.toFile())
          .redirectError(err.toFile())
          .start();
      if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        p.destroyForcibly();
        throw new ProbeException("ffprobe timed out after " + timeout.toSeconds() + "s", null);
      }
      if (p.exitValue() != 0) {
        return null;
      }
      JsonNode frames = JSON.readTree(Files.readString(out, StandardCharsets.UTF_8)).path("frames");
      if (!frames.isArray() || frames.isEmpty()) {
        return false; // the video stream exists but nothing decodes from this file on its own
      }
      JsonNode key = frames.get(0).get("key_frame");
      return key == null ? null : key.asInt() == 1;
    } catch (IOException e) {
      throw new ProbeException("could not run ffprobe: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ProbeException("interrupted", e);
    } finally {
      deleteQuietly(out);
      deleteQuietly(err);
    }
  }

  static ProbeResult parse(String json) throws ProbeException {
    try {
      JsonNode root = JSON.readTree(json);
      JsonNode format = root.path("format");
      List<ProbeResult.StreamInfo> streams = new ArrayList<>();
      for (JsonNode s : root.path("streams")) {
        streams.add(new ProbeResult.StreamInfo(
            text(s, "codec_type"), text(s, "codec_name"), text(s, "profile"),
            integer(s, "width"), integer(s, "height"), text(s, "avg_frame_rate"),
            integer(s, "channels"), integer(s, "sample_rate")));
      }
      return new ProbeResult(text(format, "format_name"), decimal(format, "duration"),
          decimal(format, "start_time"), List.copyOf(streams));
    } catch (IOException e) {
      throw new ProbeException("unreadable ffprobe output: " + e.getMessage(), e);
    }
  }

  private static String text(JsonNode n, String field) {
    JsonNode v = n.get(field);
    return v == null || v.isNull() ? null : v.asText();
  }

  private static Integer integer(JsonNode n, String field) {
    JsonNode v = n.get(field);
    if (v == null || v.isNull()) {
      return null;
    }
    try {
      return Integer.parseInt(v.asText());
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static Double decimal(JsonNode n, String field) {
    JsonNode v = n.get(field);
    if (v == null || v.isNull()) {
      return null;
    }
    try {
      return Double.parseDouble(v.asText());
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static String firstLine(String s) {
    int nl = s.indexOf('\n');
    return nl < 0 ? s : s.substring(0, nl);
  }

  private static void deleteQuietly(Path p) {
    if (p != null) {
      try {
        Files.deleteIfExists(p);
      } catch (IOException ignored) {
        // best effort
      }
    }
  }
}
