package ai.hlsanalyzer.players;

import ai.hlsanalyzer.probe.ProbeResult.StreamInfo;
import java.util.Locale;
import java.util.Set;

/** What pictures or sound are compressed with. Two are the same when their names are. */
record Codec(String label) {

  static final Codec H264 = new Codec("H.264");
  static final Codec HEVC = new Codec("HEVC");
  /** With the parameters in the pictures, which Apple's players don't look for. */
  static final Codec HEV1 = new Codec("HEVC as hev1");
  static final Codec DOLBY_VISION = new Codec("Dolby Vision");
  static final Codec AV1 = new Codec("AV1");
  static final Codec VP9 = new Codec("VP9");
  static final Codec AAC = new Codec("AAC");
  static final Codec XHE_AAC = new Codec("xHE-AAC");
  static final Codec MP3 = new Codec("MP3");
  static final Codec AC3 = new Codec("AC-3");
  static final Codec EAC3 = new Codec("E-AC-3");
  static final Codec AC4 = new Codec("AC-4");
  static final Codec DTS = new Codec("DTS");
  static final Codec FLAC = new Codec("FLAC");
  static final Codec OPUS = new Codec("Opus");
  static final Codec ALAC = new Codec("ALAC");

  private static final Set<Codec> SOUND = Set.of(AAC, XHE_AAC, MP3, AC3, EAC3, AC4, DTS, FLAC, OPUS, ALAC);
  /** Text in a track of its own, which CODECS lists as well. */
  private static final Set<String> TEXT = Set.of("stpp", "wvtt", "tx3g", "c608", "c708");

  boolean sound() {
    return SOUND.contains(this);
  }

  /** What an item of CODECS stands for, or null when that isn't pictures or sound. */
  static Codec of(String declared) {
    String c = declared.toLowerCase(Locale.ROOT);
    String type = c.indexOf('.') < 0 ? c : c.substring(0, c.indexOf('.'));
    return switch (type) {
      case "avc1", "avc3" -> H264;
      case "hvc1" -> HEVC;
      case "hev1" -> HEV1;
      case "dvh1", "dvhe", "dva1", "dvav", "dav1" -> DOLBY_VISION;
      case "av01" -> AV1;
      case "vp09", "vp9" -> VP9;
      case "ac-3" -> AC3;
      case "ec-3" -> EAC3;
      case "ac-4" -> AC4;
      case "dtsc", "dtse", "dtsh", "dtsl", "dtsx" -> DTS;
      case "flac" -> FLAC;
      case "opus" -> OPUS;
      case "alac" -> ALAC;
      case "mp4a" -> switch (c) {
        case "mp4a.40.34", "mp4a.6b", "mp4a.69" -> MP3;
        case "mp4a.40.42" -> XHE_AAC;
        case "mp4a.a5" -> AC3;
        case "mp4a.a6" -> EAC3;
        default -> AAC;
      };
      default -> TEXT.contains(type) || type.isBlank() ? null : new Codec(type.length() > 10 ? type.substring(0, 10) + "…" : type);
    };
  }

  /** What ffprobe found, or null when it is neither pictures nor sound, or not known. */
  static Codec of(StreamInfo s) {
    if (s.codec() == null || !"video".equals(s.type()) && !"audio".equals(s.type())) {
      return null;
    }
    return switch (s.codec()) {
      case "h264" -> H264;
      case "hevc" -> HEVC;
      case "av1" -> AV1;
      case "vp9" -> VP9;
      case "aac" -> AAC;
      case "mp3" -> MP3;
      case "ac3" -> AC3;
      case "eac3" -> EAC3;
      case "ac4" -> AC4;
      case "dts" -> DTS;
      case "flac" -> FLAC;
      case "opus" -> OPUS;
      case "alac" -> ALAC;
      default -> null;
    };
  }
}
