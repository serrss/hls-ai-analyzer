package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.ContentRules.Decoded;
import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.probe.Content;
import ai.hlsanalyzer.probe.ContentTestAccess;
import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.ProbeResult.StreamInfo;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.testutil.Pictures;
import ai.hlsanalyzer.testutil.Pictures.Scene;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/** One playlist with decoded segments that were never encoded. Times are those of the content; {@link #clock} maps them. */
final class Quality {

  static final double WRAP = (1L << 33) / 90_000.0;

  private final String name;
  private String format = "mpegts";
  private double clock;
  private Double avOffset;
  private boolean live;
  private Integer channels = 2;
  private Rendition rendition;
  private final List<SegmentReport> segments = new ArrayList<>();
  private final StringBuilder lines = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");

  Quality(String name) {
    this.name = name;
  }

  String url() {
    return "https://example.com/" + name + ".m3u8";
  }

  Quality format(String f) {
    format = f;
    return this;
  }

  /** The timestamp at which the content begins. */
  Quality clock(double at) {
    clock = at;
    return this;
  }

  /** How much later than the picture the sound begins. */
  Quality avOffset(double seconds) {
    avOffset = seconds;
    return this;
  }

  Quality live() {
    live = true;
    return this;
  }

  Quality channels(Integer n) {
    channels = n;
    return this;
  }

  Quality audio(String language, String rendition) {
    this.rendition = new Rendition(AttributeList.parse("TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"" + rendition + "\""
        + (language == null ? "" : ",LANGUAGE=\"" + language + "\"")), 1, URI.create(url()));
    return this;
  }

  Quality discontinuity() {
    lines.append("#EXT-X-DISCONTINUITY\n");
    return this;
  }

  /** A segment with pictures and no sound. */
  Quality show(Scene scene, double start, double seconds) {
    return segment(start, seconds, ContentTestAccess.decoded("", Pictures.pixels(scene, start, seconds), false));
  }

  /** A segment with sound and no pictures. */
  Quality sound(double loudness, double start, double seconds) {
    return segment(start, seconds, ContentTestAccess.decoded(Pictures.summary(loudness), null, true));
  }

  Quality silence(double start, double seconds) {
    return segment(start, seconds, ContentTestAccess.decoded(Pictures.SILENT, null, true));
  }

  /** @param start null when the timestamps aren't known, as in packed audio */
  Quality segment(Double start, double seconds, Content content) {
    int n = segments.size();
    Double timestamp = start == null ? null : format.equals("mpegts") ? (clock + start) % WRAP : clock + start;
    List<StreamInfo> streams = new ArrayList<>();
    if (content == null || content.frames() != null) {
      streams.add(new StreamInfo("video", "h264", null, 640, 360, "25/1", null, null));
    }
    if (content == null || content.silent() != null) {
      streams.add(new StreamInfo("audio", "aac", null, null, null, null, channels, 48000));
    }
    ProbeResult probe = new ProbeResult(start == null ? "aac" : format, seconds, timestamp, streams, seconds, avOffset);
    String uri = "https://example.com/" + name + "/" + n + ".ts";
    segments.add(new SegmentReport(n, uri, 200, 1L, seconds, null, false, probe, null, null, null, null, null, content));
    lines.append("#EXTINF:").append(seconds).append(",\n").append(uri).append('\n');
    return this;
  }

  /** A segment that could not be downloaded. */
  Quality missing() {
    segments.add(new SegmentReport(segments.size(), "https://example.com/" + name + "/missing.ts", 404, null, 6.0, null, false, null,
        "HTTP 404"));
    return this;
  }

  TimestampRules.Checked checked() {
    Playlist p = PlaylistParser.parse(lines + (live ? "" : "#EXT-X-ENDLIST\n"), URI.create(url()));
    return new TimestampRules.Checked(p, segments);
  }

  Decoded decoded() {
    return new Decoded(name, checked(), rendition);
  }
}
