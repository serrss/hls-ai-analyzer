package ai.hlsanalyzer.probe;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Maps RFC 6381 CODECS strings (as used in EXT-X-STREAM-INF) to ffprobe codec names. */
public final class CodecFamilies {

  private CodecFamilies() {}

  private static final Map<String, List<String>> PREFIXES_BY_FFPROBE_NAME = Map.of(
      "h264", List.of("avc1", "avc3"),
      "hevc", List.of("hvc1", "hev1", "dvh1", "dvhe"),
      "av1", List.of("av01"),
      "vp9", List.of("vp09"),
      "vp8", List.of("vp08"),
      "aac", List.of("mp4a.40.2", "mp4a.40.5", "mp4a.40.29", "mp4a.40.1", "mp4a.40.42", "mp4a.67", "mp4a.66"),
      "mp3", List.of("mp4a.40.34", "mp4a.6b", "mp4a.69"),
      "ac3", List.of("ac-3"),
      "eac3", List.of("ec-3"),
      "opus", List.of("opus"));

  /** True when ffprobe's codec name is one this class knows how to compare. */
  public static boolean known(String ffprobeCodec) {
    return ffprobeCodec != null && PREFIXES_BY_FFPROBE_NAME.containsKey(ffprobeCodec.toLowerCase(Locale.ROOT));
  }

  /** True when one of the declared CODECS entries describes {@code ffprobeCodec}. */
  public static boolean declared(String ffprobeCodec, List<String> declaredCodecs) {
    List<String> prefixes = PREFIXES_BY_FFPROBE_NAME.get(ffprobeCodec.toLowerCase(Locale.ROOT));
    if (prefixes == null) {
      return true; // can't tell; don't complain
    }
    for (String declared : declaredCodecs) {
      String d = declared.toLowerCase(Locale.ROOT);
      for (String prefix : prefixes) {
        if (d.equals(prefix) || d.startsWith(prefix + ".") || (prefix.contains(".") && d.startsWith(prefix))) {
          return true;
        }
      }
    }
    return false;
  }
}
