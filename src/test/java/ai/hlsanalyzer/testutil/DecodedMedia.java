package ai.hlsanalyzer.testutil;

import ai.hlsanalyzer.testutil.Pictures.Scene;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Streams in a folder whose segments hold no media, but the name of what they show. The ffprobe and the ffmpeg used here look
 * that up, so tests need neither. Needs a POSIX shell.
 */
public final class DecodedMedia {

  /** Seconds per segment. */
  public static final int SECONDS = 4;

  private final Path dir;
  private final Path shows;

  public DecodedMedia(Path dir) throws IOException {
    this.dir = dir;
    shows = Files.createDirectories(dir.resolve("shows"));
    script("ffprobe", "for last; do :; done", "[ \"$last\" = -version ] || cat \"$last\"");
    script("ffmpeg", "[ \"$1\" = -version ] && exit 0", "for a; do", "  [ \"$before\" = -i ] && in=$a", "  before=$a", "done",
        "name=$(sed 's/.*\"shows\":\"\\([^\"]*\\)\".*/\\1/' \"$in\")", "echo \"$name\" >> '" + shows.resolve("decoded") + "'",
        "for a; do", "  case \"$a\" in", "    */gray) cp '" + shows + "'/\"$name.gray\" \"$a\";;",
        "    */jpeg) printf 'picture of %s' \"$name\" > \"$a\";;", "  esac", "done", "cat '" + shows + "'/\"$name.log\" >&2");
  }

  private void script(String name, String... lines) throws IOException {
    Path p = Files.writeString(dir.resolve(name), "#!/bin/sh\n" + String.join("\n", lines) + "\n");
    if (!p.toFile().setExecutable(true)) {
      throw new IOException("can't make the script executable");
    }
  }

  public String ffprobe() {
    return dir.resolve("ffprobe").toString();
  }

  public String ffmpeg() {
    return dir.resolve("ffmpeg").toString();
  }

  /** The segments that were decoded, in alphabetical order. */
  public List<String> decoded() throws IOException {
    Path p = shows.resolve("decoded");
    return Files.exists(p) ? Files.readAllLines(p).stream().sorted().toList() : List.of();
  }

  /** Writes {@code <name>.m3u8} and its segments, which are called {@code <name>0.seg} and so on: as .ts they would be read as MPEG-TS. */
  public DecodedMedia quality(String name, Scene scene, double loudness, int segments) throws IOException {
    StringBuilder list = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-PLAYLIST-TYPE:VOD\n");
    for (int i = 0; i < segments; i++) {
      String segment = name + i;
      list.append("#EXTINF:").append(SECONDS).append(",\n").append(segment).append(".seg\n");
      Files.writeString(dir.resolve(segment + ".seg"), json(segment, i * SECONDS));
      Files.write(shows.resolve(segment + ".gray"), Pictures.pixels(scene, i * SECONDS, SECONDS));
      Files.writeString(shows.resolve(segment + ".log"), Pictures.summary(loudness));
    }
    Files.writeString(dir.resolve(name + ".m3u8"), list + "#EXT-X-ENDLIST\n");
    return this;
  }

  public DecodedMedia master(String name, String... qualities) throws IOException {
    StringBuilder s = new StringBuilder("#EXTM3U\n");
    for (int i = 0; i < qualities.length; i++) {
      s.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(i + 1).append("000000,CODECS=\"avc1.64001e,mp4a.40.2\",RESOLUTION=640x")
          .append(360 + 2 * i).append('\n').append(qualities[i]).append(".m3u8\n");
    }
    Files.writeString(dir.resolve(name), s);
    return this;
  }

  /** What ffprobe prints about a segment with picture and sound. */
  private static String json(String shows, double start) {
    StringBuilder packets = new StringBuilder();
    for (int stream = 0; stream < 2; stream++) {
      packets.append(String.format(Locale.ROOT, "%s{\"stream_index\":%d,\"pts_time\":\"%f\",\"dts_time\":\"%f\",\"duration_time\":\"%d\","
          + "\"flags\":\"K__\"}", stream == 0 ? "" : ",", stream, start, start, SECONDS));
    }
    return String.format(Locale.ROOT, "{\"shows\":\"%s\",\"format\":{\"format_name\":\"mpegts\",\"start_time\":\"%f\","
        + "\"duration\":\"%d\"},\"streams\":[{\"index\":0,\"codec_type\":\"video\",\"codec_name\":\"h264\"},{\"index\":1,"
        + "\"codec_type\":\"audio\",\"codec_name\":\"aac\",\"channels\":2}],\"packets\":[%s]}", shows, start, SECONDS, packets);
  }
}
