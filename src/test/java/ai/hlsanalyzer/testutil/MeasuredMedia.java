package ai.hlsanalyzer.testutil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Qualities in a folder whose segments hold no media, but what ffprobe says about them and how good they look. The ffprobe and
 * the ffmpeg used here only repeat that. Spaces at the end give each segment its bitrate.
 */
public final class MeasuredMedia {

  /** Seconds per segment. */
  public static final int SECONDS = 2;

  /** What one quality is like. Its score may also be {@code fails}, {@code garbage}, or anything else that ffmpeg then prints. */
  public record Quality(String name, int width, int height, int kbps, String score, String codec, String rate, String range, double start,
                        boolean key) {

    public Quality(String name, int height, int kbps, Object score) {
      this(name, height * 16 / 9, height, kbps, String.valueOf(score), "h264", "25/1", null, 0, true);
    }

    public Quality codec(String other) {
      return new Quality(name, width, height, kbps, score, other, rate, range, start, key);
    }

    public Quality rate(String other) {
      return new Quality(name, width, height, kbps, score, codec, other, range, start, key);
    }

    /** VIDEO-RANGE */
    public Quality range(String other) {
      return new Quality(name, width, height, kbps, score, codec, rate, other, start, key);
    }

    /** When its first segment starts. */
    public Quality start(double other) {
      return new Quality(name, width, height, kbps, score, codec, rate, range, other, key);
    }

    /** Its segments start between two key frames. */
    public Quality withoutKeyFrame() {
      return new Quality(name, width, height, kbps, score, codec, rate, range, start, false);
    }
  }

  private final Path dir;
  private final Path asked;
  private final Path ffprobe;
  private final Path ffmpeg;

  public MeasuredMedia(Path dir) throws IOException {
    this(dir, "libvmaf", "ssim");
  }

  /** @param filters that this ffmpeg has */
  public MeasuredMedia(Path dir, String... filters) throws IOException {
    this.dir = dir;
    asked = dir.resolve("asked");
    ffprobe = FakeProgram.write(dir, "ffprobe", "for last; do :; done", "[ \"$last\" = -version ] || cat \"$last\"");
    List<String> lines = new ArrayList<>(List.of("[ \"$1\" = -version ] && exit 0", "in=", "for a; do"));
    for (String f : filters) {
      lines.add("  [ \"$a\" = -filters ] && echo ' ... " + f + "              VV->V      Compares two video streams.'");
    }
    lines.addAll(List.of("  [ \"$before\" = -i ] && [ -z \"$in\" ] && in=$a", "  [ \"$before\" = -i ] && best=$a", "  before=$a", "done",
        "[ -z \"$in\" ] && exit 0", "printf '%s\\n%s\\n' \"$in\" \"$best\" >> " + FakeProgram.quoted(asked),
        "score=$(sed 's/.*\"score\":\"\\([^\"]*\\)\".*/\\1/' \"$in\")", "case \"$score\" in", "  fails) echo 'Error while decoding' >&2; exit 1;;",
        "  garbage) head -c 100000 \"$0\"; echo 'VMAF score: nan'; echo 'SSIM Y:nan (nan)';;",
        "  *) echo \"[Parsed_libvmaf_10 @ 0x1] VMAF score: $score\" >&2; echo \"[Parsed_ssim_10 @ 0x1] SSIM Y:$score (9.9) U:0.1 (1) V:0.1 (1) All:0.1 (1)\" >&2;;",
        "esac"));
    ffmpeg = FakeProgram.write(dir, "ffmpeg", lines.toArray(String[]::new));
  }

  public String ffprobe() {
    return ffprobe.toString();
  }

  public String ffmpeg() {
    return ffmpeg.toString();
  }

  /** The files that ffmpeg compared, two per call. */
  public List<Path> asked() throws IOException {
    return Files.exists(asked) ? Files.readAllLines(asked).stream().map(Path::of).toList() : List.of();
  }

  /** What is in one segment. */
  public static byte[] segment(Quality q, int number) {
    double start = q.start() + number * SECONDS;
    byte[] json = String.format(Locale.ROOT, "{\"score\":\"%s\",\"format\":{\"format_name\":\"mpegts\",\"start_time\":\"%f\",\"duration\":\"%d\"},\"streams\":[{"
        + "\"index\":0,\"codec_type\":\"video\",\"codec_name\":\"%s\",\"width\":%d,\"height\":%d,\"r_frame_rate\":\"%s\",\"avg_frame_rate\":\"%s\"}],"
        + "\"packets\":[{\"stream_index\":0,\"pts_time\":\"%f\",\"dts_time\":\"%f\",\"duration_time\":\"%d\",\"flags\":\"%s\"}]}", q.score(), start, SECONDS,
        q.codec(), q.width(), q.height(), q.rate(), q.rate(), start, start, SECONDS, q.key() ? "K__" : "___").getBytes(StandardCharsets.UTF_8);
    byte[] all = Arrays.copyOf(json, Math.max(json.length, q.kbps() * 125 * SECONDS));
    Arrays.fill(all, json.length, all.length, (byte) ' ');
    return all;
  }

  public static List<String> playlist(Quality q, int segments) {
    List<String> list = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-TARGETDURATION:" + SECONDS, "#EXT-X-PLAYLIST-TYPE:VOD"));
    for (int i = 0; i < segments; i++) {
      list.addAll(List.of("#EXTINF:" + SECONDS + ",", q.name() + i + ".seg"));
    }
    list.add("#EXT-X-ENDLIST");
    return list;
  }

  public static List<String> master(Quality... qualities) {
    List<String> list = new ArrayList<>(List.of("#EXTM3U"));
    for (Quality q : qualities) {
      list.add("#EXT-X-STREAM-INF:BANDWIDTH=" + q.kbps() * 1050 + ",RESOLUTION=" + q.width() + "x" + q.height()
          + (q.range() == null ? "" : ",VIDEO-RANGE=" + q.range()));
      list.add(q.name() + ".m3u8");
    }
    return list;
  }

  /** With the same line ends on every system, so that tests can replace whole lines. */
  private static String text(List<String> lines) {
    return String.join("\n", lines) + "\n";
  }

  /** Writes a master playlist, the playlists of its qualities, and their segments. */
  public MeasuredMedia stream(String name, int segments, Quality... qualities) throws IOException {
    for (Quality q : qualities) {
      for (int i = 0; i < segments; i++) {
        Files.write(dir.resolve(q.name() + i + ".seg"), segment(q, i));
      }
      Files.writeString(dir.resolve(q.name() + ".m3u8"), text(playlist(q, segments)));
    }
    Files.writeString(dir.resolve(name), text(master(qualities)));
    return this;
  }
}
