package ai.hlsanalyzer.probe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Runs ffprobe on a local file and parses its JSON output. */
public final class Ffprobe {

  /** ffprobe failed: not installed, timed out, non-zero exit, or unreadable output. */
  public static final class ProbeException extends Exception {
    public ProbeException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  private static final ObjectMapper JSON = new ObjectMapper();

  /**
   * Packets read per segment for timing. Real segments have a few thousand; a crafted one made of
   * tiny packets could have millions, and ffprobe would print a line for each.
   */
  static final int MAX_PACKETS = 50_000;
  /** ffprobe output above this size is not parsed (about 10x what MAX_PACKETS produces). */
  static final long MAX_OUTPUT_BYTES = 64L * 1024 * 1024;

  /**
   * A segment is whatever a server sent. Without this, FFmpeg could take it for a playlist or a script of its own and
   * open the files and addresses in it.
   */
  static final List<String> ONLY_MEDIA = List.of("-protocol_whitelist", "file", "-format_whitelist",
      "mpegts,mov,aac,mp3,ac3,eac3,ac4,flac,loas,webvtt,h264,hevc,matroska");

  private final String executable;
  private final Duration timeout;
  private final long maxOutputBytes;

  public Ffprobe(String executable, Duration timeout) {
    this(executable, timeout, MAX_OUTPUT_BYTES);
  }

  Ffprobe(String executable, Duration timeout, long maxOutputBytes) {
    this.executable = executable;
    this.timeout = timeout;
    this.maxOutputBytes = maxOutputBytes;
  }

  /** True when {@code executable -version} runs successfully. The first time can take long: macOS checks a program before it runs. */
  public boolean available() {
    try {
      Process p = new ProcessBuilder(executable, "-version").redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
      if (!p.waitFor(30, TimeUnit.SECONDS)) {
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

  private List<String> command(String... arguments) {
    List<String> c = new ArrayList<>(List.of(executable));
    c.addAll(ONLY_MEDIA);
    c.addAll(List.of(arguments));
    return c;
  }

  public ProbeResult probe(Path file) throws ProbeException {
    Path out = null;
    Path err = null;
    Process p = null;
    try {
      out = Files.createTempFile("hls-analyzer-ffprobe", ".json");
      err = Files.createTempFile("hls-analyzer-ffprobe", ".err");
      // Packet timing gives the real media duration: the container duration is a bitrate estimate
      // for raw audio and, in MPEG-TS, also spans data streams such as timed ID3.
      p = new ProcessBuilder(command("-v", "error", "-show_format", "-show_streams",
          "-read_intervals", "%+#" + MAX_PACKETS,
          "-show_entries", "packet=stream_index,pts_time,dts_time,duration_time,flags",
          "-print_format", "json", file.toAbsolutePath().toString()))
          .redirectOutput(out.toFile())
          .redirectError(err.toFile())
          .start();
      if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new ProbeException("ffprobe timed out after " + timeout.toSeconds() + "s", null);
      }
      String stderr = Files.readString(err, StandardCharsets.UTF_8).strip();
      if (p.exitValue() != 0) {
        throw new ProbeException("ffprobe exited with " + p.exitValue()
            + (stderr.isEmpty() ? "" : ": " + firstLine(stderr)), null);
      }
      if (Files.size(out) > maxOutputBytes) {
        throw new ProbeException("ffprobe output is larger than " + maxOutputBytes / (1024 * 1024) + " MB", null);
      }
      return parse(Files.readString(out, StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new ProbeException("could not run ffprobe: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ProbeException("interrupted", e);
    } finally {
      stop(p);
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
    Process p = null;
    try {
      out = Files.createTempFile("hls-analyzer-frames", ".json");
      err = Files.createTempFile("hls-analyzer-frames", ".err");
      p = new ProcessBuilder(command("-v", "error", "-select_streams", "v:0", "-read_intervals", "%+#1",
          "-show_entries", "frame=key_frame,pict_type", "-print_format", "json", file.toAbsolutePath().toString()))
          .redirectOutput(out.toFile())
          .redirectError(err.toFile())
          .start();
      if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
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
      stop(p);
      deleteQuietly(out);
      deleteQuietly(err);
    }
  }

  /** It may still run after a timeout, or when the user has canceled. */
  private static void stop(Process p) {
    if (p != null) {
      p.destroyForcibly();
    }
  }

  static ProbeResult parse(String json) throws ProbeException {
    return parse(json, MAX_PACKETS);
  }

  /**
   * @param maxPackets the packet cap ffprobe was run with; reaching it means the packets stop
   *                   part-way through the segment, so they can't give its duration
   */
  static ProbeResult parse(String json, int maxPackets) throws ProbeException {
    try {
      JsonNode root = JSON.readTree(json);
      JsonNode format = root.path("format");
      Map<Integer, String> typeByIndex = new HashMap<>();
      for (JsonNode s : root.path("streams")) {
        Integer index = integer(s, "index");
        if (index != null && text(s, "codec_type") != null) {
          typeByIndex.put(index, text(s, "codec_type"));
        }
      }
      Map<Integer, Span> spans = spans(root.path("packets"), typeByIndex);
      List<ProbeResult.StreamInfo> streams = new ArrayList<>();
      for (JsonNode s : root.path("streams")) {
        Span span = spans.get(integer(s, "index"));
        streams.add(new ProbeResult.StreamInfo(
            text(s, "codec_type"), text(s, "codec_name"), text(s, "profile"),
            integer(s, "width"), integer(s, "height"), text(s, "avg_frame_rate"),
            integer(s, "channels"), integer(s, "sample_rate"),
            span == null || !span.type.equals("video") ? null : span.rate(), known(s, "color_transfer"), known(s, "field_order")));
      }
      boolean truncated = root.path("packets").size() >= maxPackets;
      // A span of zero (one packet without a duration) says nothing about the length.
      Double mediaDuration = truncated ? null : spans.values().stream().map(Span::length).filter(l -> l > 0)
          .max(Double::compare).orElse(null);
      return new ProbeResult(text(format, "format_name"), decimal(format, "duration"),
          decimal(format, "start_time"), List.copyOf(streams), mediaDuration, avOffset(spans.values()),
          keyFrames(spans.values(), truncated));
    } catch (IOException e) {
      throw new ProbeException("unreadable ffprobe output: " + e.getMessage(), e);
    }
  }

  /** MPEG-TS timestamps are 33-bit at 90 kHz, so they wrap after about 26.5 hours. */
  static final double TS_WRAP = (1L << 33) / 90000.0;

  /** The time one audio or video stream's packets cover, on the decode timeline. */
  private static final class Span {
    final String type;
    int count;
    double first;
    double end;
    double previous;
    double unwrap;
    boolean keyAtStart;
    double lastKey = Double.NaN;
    double keyGap;
    final List<Double> times = new ArrayList<>();

    Span(String type) {
      this.type = type;
    }

    void add(double time, double duration, boolean key) {
      double t = time + unwrap;
      if (count > 0 && t < previous - TS_WRAP / 2) {
        unwrap += TS_WRAP; // timestamps wrapped inside the segment
        t += TS_WRAP;
      } else if (count > 0 && t > previous + TS_WRAP / 2) {
        t -= TS_WRAP; // a reordered packet from before the wrap
      }
      first = count == 0 ? t : Math.min(first, t);
      end = count == 0 ? t + duration : Math.max(end, t + duration);
      previous = t;
      if (key) {
        keyGap = Double.isNaN(lastKey) ? t - first : Math.max(keyGap, t - lastKey);
        lastKey = t;
        keyAtStart |= count == 0;
      }
      count++;
      times.add(t);
    }

    double length() {
      return end - first;
    }

    /** Pictures per second, by the usual distance between two of them. A part that is missing doesn't change it. */
    Double rate() {
      if (count < MIN_PICTURES) {
        return null;
      }
      double[] times = this.times.stream().mapToDouble(Double::doubleValue).sorted().toArray();
      double[] distances = IntStream.range(1, times.length).mapToDouble(i -> times[i] - times[i - 1]).toArray();
      double usual = Arrays.stream(distances).sorted().toArray()[distances.length / 2];
      // Many files round their times, for example to 33 and 34 milliseconds.
      double average = Arrays.stream(distances).filter(d -> d > usual / 2 && d < usual * 1.5).average().orElse(0);
      return average <= 0 ? null : Math.round(1000 / average) / 1000.0;
    }
  }

  private static final int MIN_PICTURES = 10;

  /** Audio and video packets grouped by stream; DTS when present (it is monotonic), else PTS. */
  private static Map<Integer, Span> spans(JsonNode packets, Map<Integer, String> typeByIndex) {
    Map<Integer, Span> spans = new LinkedHashMap<>();
    for (JsonNode pk : packets) {
      Integer index = integer(pk, "stream_index");
      String type = index == null ? null : typeByIndex.get(index);
      if (!"audio".equals(type) && !"video".equals(type)) {
        continue;
      }
      Double t = decimal(pk, "dts_time");
      if (t == null) {
        t = decimal(pk, "pts_time");
      }
      if (t == null) {
        continue;
      }
      Double d = decimal(pk, "duration_time");
      spans.computeIfAbsent(index, i -> new Span(type)).add(t, d == null || d < 0 ? 0 : d,
          text(pk, "flags") != null && text(pk, "flags").startsWith("K"));
    }
    return spans;
  }

  /** Where the first video stream has its key frames, or null without one. */
  private static ProbeResult.KeyFrames keyFrames(Collection<Span> spans, boolean truncated) {
    Span video = spans.stream().filter(s -> s.type.equals("video")).findFirst().orElse(null);
    if (video == null) {
      return null;
    }
    boolean none = Double.isNaN(video.lastKey);
    Double gap = truncated || none ? null : Math.max(video.keyGap, video.end - video.lastKey);
    return new ProbeResult.KeyFrames(video.keyAtStart, gap);
  }

  /** Seconds from the earliest video packet to the earliest audio packet, or null without both. */
  private static Double avOffset(Collection<Span> spans) {
    Double audio = null;
    Double video = null;
    for (Span s : spans) {
      if (s.type.equals("audio")) {
        audio = audio == null ? s.first : Math.min(audio, s.first);
      } else {
        video = video == null ? s.first : Math.min(video, s.first);
      }
    }
    if (audio == null || video == null) {
      return null;
    }
    double offset = audio - video;
    if (offset > TS_WRAP / 2) {
      offset -= TS_WRAP;
    } else if (offset < -TS_WRAP / 2) {
      offset += TS_WRAP;
    }
    return offset;
  }

  private static String text(JsonNode n, String field) {
    JsonNode v = n.get(field);
    return v == null || v.isNull() ? null : v.asText();
  }

  /** Null also when ffprobe says that it doesn't know. */
  private static String known(JsonNode n, String field) {
    String v = text(n, field);
    return v == null || v.equals("unknown") || v.equals("reserved") || v.equals("unspecified") ? null : v;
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

  /** Where a part of FFmpeg is in memory, as in "[mov @ 0x7f8]". It is different each time, and the same problem must read the same. */
  private static final Pattern ADDRESS = Pattern.compile(" @ (?:0x)?[0-9A-Fa-f]+(?=])");

  static String firstLine(String s) {
    int nl = s.indexOf('\n');
    return ADDRESS.matcher(nl < 0 ? s : s.substring(0, nl)).replaceAll("");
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
