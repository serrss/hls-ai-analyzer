package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.probe.Mp4File.Part;
import ai.hlsanalyzer.probe.Mp4File.Track;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What a segment is packed in.
 *
 * @param format    {@code fmp4}, {@code mpegts} or {@code packed-audio}
 * @param brands    the brands of the initialization section, the major one first, or null
 * @param cmaf      the brand with which the stream says that it is CMAF, {@code cmfc} or {@code cmf2}, or null
 * @param fragments how many fragments ({@code moof}) the segment has, or null when it isn't fMP4
 * @param times     when the audio and video tracks begin and end, by their number
 * @param emptySdtp whether the initialization section has the box that keeps Apple's player from opening the stream
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Container(String format, List<String> brands, String cmaf, Integer fragments, @JsonIgnore Map<Long, Times> times,
                        @JsonIgnore boolean emptySdtp) {

  public Container(String format, List<String> brands, String cmaf, Integer fragments, Map<Long, Times> times) {
    this(format, brands, cmaf, fragments, times, false);
  }

  /**
   * @param type  {@code video} or {@code audio}
   * @param codec the format of its samples, {@code h264} and {@code hevc} by these names, or null
   * @param start in units of the timescale
   * @param end   the same, or null when it isn't known
   */
  public record Times(String type, String codec, long start, Long end, long timescale) {}

  /** The warning that a track doesn't continue where the segment before it ends. */
  public static Finding gap(double seconds, String type, String uri) {
    return Mp4Rules.gap(seconds, type, "This segment", uri);
  }

  static final Container TS = new Container("mpegts", null, null, null, Map.of());
  static final Container AUDIO = new Container("packed-audio", null, null, null, Map.of());

  static Container ofMp4(Mp4File init, Mp4File segment) {
    Map<Long, Times> times = new LinkedHashMap<>();
    for (Part p : Mp4Rules.parts(segment)) {
      Track t = init == null ? null : init.track(p.trackId);
      if (t == null || p.time == null || t.timescale == 0 || !t.video() && !t.audio()) {
        continue;
      }
      Times before = times.get(p.trackId);
      Long duration = p.duration();
      times.put(p.trackId, new Times(t.video() ? "video" : "audio", codec(Mp4Rules.entry(t, p)), before == null ? p.time : before.start(),
          duration == null ? null : (Long) (p.time + duration), t.timescale));
    }
    return new Container("fmp4", init == null ? null : init.brands, CmafRules.brand(init), segment.fragments.size(), times,
        init != null && Mp4Rules.emptySdtp(init));
  }

  private static String codec(Mp4File.Entry e) {
    return e == null ? null : switch (e.format()) {
      case "avc1", "avc3" -> "h264";
      case "hvc1", "hev1" -> "hevc";
      default -> e.format();
    };
  }

  /** Whether the bytes begin like an MP4 file or a segment of one. */
  static boolean looksLikeMp4(byte[] b) {
    return b.length >= 8 && List.of("ftyp", "styp", "moof", "sidx", "moov", "emsg", "prft").contains(new String(b, 4, 4, StandardCharsets.ISO_8859_1));
  }

  /** A server that answers with a page instead of an error, and similar mistakes. */
  static List<Finding> notMedia(byte[] b, String contentType, String uri) {
    String start = new String(b, 0, Math.min(b.length, 512), StandardCharsets.UTF_8).stripLeading().toLowerCase(Locale.ROOT);
    start = start.startsWith("\uFEFF") ? start.substring(1) : start;
    String what = start.startsWith("<!doctype html") || start.startsWith("<html") ? "a web page" : start.startsWith("#extm3u") ? "a playlist"
        : start.startsWith("{") && contentType != null && contentType.toLowerCase(Locale.ROOT).contains("json") ? "JSON" : start.startsWith("<?xml") && start.contains("<error>")
        ? "an error message of a storage service" : null;
    List<Finding> out = new ArrayList<>();
    if (what != null) {
      out.add(new Finding(Severity.ERROR, "SEGMENT_NOT_MEDIA", "The server answered with " + what + " instead of a segment, although it reported "
          + "success.", uri, null, null));
    }
    return out;
  }
}
