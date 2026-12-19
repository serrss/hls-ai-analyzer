package ai.hlsanalyzer.testutil;

import ai.hlsanalyzer.analysis.AnalysisOptions;
import ai.hlsanalyzer.analysis.Analyzer;
import ai.hlsanalyzer.probe.Ffprobe;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.validate.Finding;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * Segments with any timestamps, without real media: each one contains what ffprobe says about it, and the ffprobe used
 * here only repeats that. Needs a POSIX shell.
 */
public final class ProbedMedia {

  public static final String TS = "mpegts";
  public static final String MP4 = "mov,mp4,m4a,3gp,3g2,mj2";
  private static final String BASE = "https://example.com/v/";

  private final MapFetcher net = new MapFetcher();
  private final Ffprobe ffprobe;

  public ProbedMedia(Path dir) throws IOException {
    Path script = Files.writeString(dir.resolve("ffprobe"), "#!/bin/sh\nfor last; do :; done\ncat \"$last\"\n");
    if (!script.toFile().setExecutable(true)) {
      throw new IOException("can't make the script executable");
    }
    ffprobe = new Ffprobe(script.toString(), Duration.ofSeconds(20));
  }

  /** What ffprobe prints about a segment with one video stream. */
  public static String media(String format, double start, double lasts) {
    return String.format(Locale.ROOT, "{\"format\":{\"format_name\":\"%s\",\"start_time\":\"%f\",\"duration\":\"%f\"},"
        + "\"streams\":[{\"index\":0,\"codec_type\":\"video\",\"codec_name\":\"h264\"}],\"packets\":[", format, start, lasts)
        + packet(0, start, lasts) + "]}";
  }

  public ProbedMedia segment(String name, String format, double start, double lasts) {
    net.ok(BASE + name, media(format, start, lasts).getBytes(StandardCharsets.UTF_8), null);
    return this;
  }

  /** A segment with video and audio. */
  public ProbedMedia segment(String name, String format, double video, double videoLasts, double audio, double audioLasts) {
    String json = media(format, Math.min(video, audio), videoLasts).replace("}],\"packets\":[", "},{\"index\":1,\"codec_type\":"
        + "\"audio\",\"codec_name\":\"aac\"}],\"packets\":[" + packet(0, video, videoLasts) + "," + packet(1, audio, audioLasts) + ",");
    net.ok(BASE + name, json.substring(0, json.lastIndexOf(",{\"stream_index\"")).concat("]}").getBytes(StandardCharsets.UTF_8), null);
    return this;
  }

  private static String packet(int stream, double start, double lasts) {
    return String.format(Locale.ROOT, "{\"stream_index\":%d,\"pts_time\":\"%f\",\"dts_time\":\"%f\",\"duration_time\":\"%f\"}", stream,
        start, start, lasts);
  }

  public ProbedMedia playlist(String name, String... lines) {
    net.ok(BASE + name, "#EXTM3U\n#EXT-X-TARGETDURATION:6\n" + String.join("\n", lines) + "\n");
    return this;
  }

  /** A master playlist. Each variant has its own resolution. */
  public ProbedMedia master(String name, String... uris) {
    StringBuilder s = new StringBuilder("#EXTM3U\n");
    for (int i = 0; i < uris.length; i++) {
      s.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(i + 1).append("000000,RESOLUTION=640x").append(360 + i).append('\n')
          .append(uris[i]).append('\n');
    }
    net.ok(BASE + name, s.toString());
    return this;
  }

  public MapFetcher net() {
    return net;
  }

  public static String url(String name) {
    return BASE + name;
  }

  /** The findings about timestamps when the first {@code segments} segments of each playlist are probed. */
  public List<Finding> findings(String name, int segments, SegmentChecker.Sample sample) throws Exception {
    return new Analyzer(net, new SegmentChecker(net, ffprobe, sample), new AnalysisOptions(
        AnalysisOptions.VariantMode.ALL, segments), null).analyze(URI.create(BASE + name)).findings().stream()
        .filter(f -> f.code().contains("TIMESTAMPS_")).toList();
  }

  public List<Finding> findings(String name, int segments) throws Exception {
    return findings(name, segments, SegmentChecker.Sample.FIRST);
  }
}
