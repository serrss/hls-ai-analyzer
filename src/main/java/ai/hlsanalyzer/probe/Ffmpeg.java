package ai.hlsanalyzer.probe;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Decodes a segment with ffmpeg to see what it shows and how loud it is. */
public final class Ffmpeg {

  /** More than any usual segment. A crafted one could keep a decoder busy for hours. */
  static final int MAX_SECONDS = 30;
  /** 8K. */
  private static final long MAX_PIXELS = 8192L * 4320;
  private static final int PICTURE_WIDTH = 240;

  private final String executable;
  private final Duration timeout;

  public Ffmpeg(String executable, Duration timeout) {
    this.executable = executable;
    this.timeout = timeout;
  }

  /** True when {@code executable -version} runs successfully. */
  public boolean available() {
    return new Ffprobe(executable, timeout).available();
  }

  /**
   * Decodes the first video and the first audio stream of {@code file}.
   *
   * @param probe what ffprobe said about the same file
   * @return what it shows, or null when there is nothing to decode
   */
  public Content look(Path file, ProbeResult probe) throws Ffprobe.ProbeException {
    boolean video = !probe.ofType("video").isEmpty();
    boolean audio = !probe.ofType("audio").isEmpty();
    if (!video && !audio) {
      return null;
    }
    Path dir = null;
    Process p = null;
    try {
      dir = Files.createTempDirectory("hls-analyzer-content");
      Path log = dir.resolve("log");
      Path gray = dir.resolve("gray");
      Path jpeg = dir.resolve("jpeg");
      p = new ProcessBuilder(command(file, video, audio, middle(probe), gray, jpeg))
          .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(log.toFile()).start();
      if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new Ffprobe.ProbeException("ffmpeg timed out after " + timeout.toSeconds() + "s", null);
      }
      String said = read(log);
      byte[] pixels = video && Files.exists(gray) ? Files.readAllBytes(gray) : new byte[0];
      byte[] picture = video && Files.exists(jpeg) ? Files.readAllBytes(jpeg) : new byte[0];
      boolean cut = video && probe.keyFrames() != null && !probe.keyFrames().atStart();
      return content(said, pixels, picture, audio, cut);
    } catch (IOException e) {
      throw new Ffprobe.ProbeException("could not run ffmpeg: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Ffprobe.ProbeException("interrupted", e);
    } finally {
      if (p != null) {
        p.destroyForcibly(); // it may still run after a timeout, or when the user has canceled
      }
      delete(dir);
    }
  }

  private static final int MAX_LOG = 8 * 1024 * 1024;
  private static final int LOG_END = 64 * 1024;

  /** Broken media can make a decoder talk without end. Its first complaints are enough, and the loudness comes last. */
  private static String read(Path log) throws IOException {
    try (RandomAccessFile f = new RandomAccessFile(log.toFile(), "r")) {
      byte[] start = new byte[(int) Math.min(f.length(), MAX_LOG)];
      f.readFully(start);
      byte[] end = new byte[(int) Math.min(f.length() - start.length, LOG_END)];
      f.seek(f.length() - end.length);
      f.readFully(end);
      return new String(start, StandardCharsets.ISO_8859_1) + "\n" + new String(end, StandardCharsets.ISO_8859_1);
    }
  }

  private static double middle(ProbeResult probe) {
    Double d = probe.mediaDuration() != null ? probe.mediaDuration() : probe.duration();
    return d == null || d <= 0 || d.isNaN() ? 0 : Math.min(d, MAX_SECONDS) / 2;
  }

  List<String> command(Path file, boolean video, boolean audio, double middle, Path gray, Path jpeg) {
    List<String> c = new ArrayList<>(List.of(executable, "-nostdin", "-hide_banner", "-nostats", "-v", "level+info", "-y",
        "-threads", "2", "-max_pixels", String.valueOf(MAX_PIXELS)));
    c.addAll(Ffprobe.ONLY_MEDIA);
    c.addAll(List.of("-i", file.toAbsolutePath().toString()));
    // The times start again at zero in each stream, because a data stream in the same file may begin hours before.
    if (video) {
      c.addAll(List.of("-map", "0:v:0", "-vf", "setpts=PTS-STARTPTS,trim=end=" + MAX_SECONDS + ",fps=" + Content.Frames.PER_SECOND + ",scale=" + Content.Frames.WIDTH + ":"
          + Content.Frames.HEIGHT + ":flags=area,format=gray", "-f", "rawvideo", gray.toString()));
      c.addAll(List.of("-map", "0:v:0", "-vf", String.format(Locale.ROOT, "setpts=PTS-STARTPTS,select=gte(t\\,%.3f),scale=%d:-2,format=yuvj420p", middle, PICTURE_WIDTH),
          "-frames:v", "1", "-q:v", "5", "-f", "mjpeg", jpeg.toString()));
    }
    if (audio) {
      c.addAll(List.of("-map", "0:a:0", "-af", "asetpts=PTS-STARTPTS,atrim=end=" + MAX_SECONDS
          + ",ebur128=peak=true:framelog=quiet", "-f", "null", "-"));
    }
    return c;
  }

  /** Lines end with a line feed only. Names in the file are printed as well, and may contain anything else. */
  private static final int LINES = Pattern.MULTILINE | Pattern.UNIX_LINES;
  private static final Pattern LOUDNESS = Pattern.compile("^ +I: +(-?\\d+(?:\\.\\d+)?) LUFS\\s*$", LINES);
  private static final Pattern PEAK = Pattern.compile("^ +Peak: +(-?\\d+(?:\\.\\d+)?|-inf) dBFS\\s*$", LINES);
  /** After who said it, such as "[h264 @ 0x7f8]". Each part ends where the next begins, so a long line takes no longer to read. */
  private static final Pattern ERROR = Pattern.compile("^(?:\\[[^\\]@]*+@[^\\]]*+\\] )*+\\[(?:error|fatal)\\] (.*)$", LINES);
  /**
   * What a decoder says when a picture refers to one in an earlier segment, or to settings that came there. Nothing is
   * broken then: in a player, the decoder has the segment before.
   */
  private static final Pattern EARLIER = Pattern.compile("(?i)non-existing [SP]PS|[SVP]PS id out of range|[sp]ps_id|no frame!"
      + "|decode_slice_header|co located POCs|reference picture missing|missing reference picture|could not find ref with POC"
      + "|frame RPS|mmco|number of reference frames|illegal (?:short|long)|undecodable NALU|first slice in a frame missing");
  /** Quieter than this is silence. 16-bit sound has nothing below -96 dBFS. */
  private static final double SILENCE = -70;

  /** @param cut the video starts between two key frames, so the decoder must complain until the next one */
  static Content content(String log, byte[] pixels, byte[] picture, boolean audio, boolean cut) {
    Content.Frames frames = pixels.length < Content.Frames.SIZE ? null : new Content.Frames(pixels);
    Double loudness = last(LOUDNESS, log);
    Double peak = last(PEAK, log);
    boolean measured = audio && peak != null;
    boolean silent = measured && peak < SILENCE;
    List<String> errors = new ArrayList<>();
    Matcher m = ERROR.matcher(log);
    while (m.find()) {
      String said = m.group(1).strip();
      if (!cut && !EARLIER.matcher(said).find()) {
        errors.add(said);
      }
    }
    return new Content(frames == null ? 0 : frames.count() / (double) Content.Frames.PER_SECOND, Content.black(frames),
        Content.frozen(frames), !measured || silent || loudness == null || loudness <= SILENCE ? null : loudness,
        !measured || silent ? null : peak, measured ? silent : null, errors.size(), errors.isEmpty() ? null : errors.get(0), frames,
        picture.length == 0 ? null : picture);
  }

  private static Double last(Pattern pattern, String log) {
    Double value = null;
    Matcher m = pattern.matcher(log);
    while (m.find()) {
      value = m.group(1).equals("-inf") ? Double.NEGATIVE_INFINITY : Double.valueOf(m.group(1));
    }
    return value;
  }

  private static void delete(Path dir) {
    if (dir == null) {
      return;
    }
    try (Stream<Path> all = Files.walk(dir)) {
      for (Path p : all.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(p);
      }
    } catch (IOException ignored) {
      // best effort
    }
  }
}
