package ai.hlsanalyzer.players;

import ai.hlsanalyzer.probe.Container;
import ai.hlsanalyzer.probe.ProbeResult.StreamInfo;
import ai.hlsanalyzer.probe.SegmentReport;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** What pictures or sound are compressed with. */
record Codec(String label, boolean sound) {

  static final Codec H264 = new Codec("H.264", false);
  static final Codec HEVC = new Codec("HEVC", false);
  /** With the parameters in the pictures, which Apple's players don't look for. */
  static final Codec HEV1 = new Codec("HEVC as hev1", false);
  static final Codec DOLBY_VISION = new Codec("Dolby Vision", false);
  static final Codec AV1 = new Codec("AV1", false);
  static final Codec VP9 = new Codec("VP9", false);
  static final Codec AAC = new Codec("AAC", true);
  static final Codec XHE_AAC = new Codec("xHE-AAC", true);
  static final Codec MP3 = new Codec("MP3", true);
  static final Codec AC3 = new Codec("AC-3", true);
  static final Codec EAC3 = new Codec("E-AC-3", true);
  static final Codec AC4 = new Codec("AC-4", true);
  static final Codec DTS = new Codec("DTS", true);
  static final Codec FLAC = new Codec("FLAC", true);
  static final Codec OPUS = new Codec("Opus", true);
  static final Codec ALAC = new Codec("ALAC", true);

  private static final Set<Codec> KNOWN = Set.of(H264, HEVC, HEV1, DOLBY_VISION, AV1, VP9, AAC, XHE_AAC, MP3, AC3, EAC3, AC4, DTS, FLAC, OPUS, ALAC);
  /** MPEG-H and what phones record, by their names in CODECS. */
  private static final Set<String> OTHER_SOUND = Set.of("mha1", "mha2", "mhm1", "mhm2", "samr", "sawb");
  /** Text in a track of its own, which CODECS lists as well. */
  private static final Set<String> TEXT = Set.of("stpp", "wvtt", "tx3g", "c608", "c708");
  /** The cover of a song, which ffprobe calls video. */
  private static final Set<String> IMAGES = Set.of("mjpeg", "png", "bmp", "gif", "tiff", "webp");

  private static Codec other(String name, boolean sound) {
    return new Codec(name.length() > 10 ? name.substring(0, 10) + "…" : name, sound);
  }

  /**
   * Whether CODECS and ffprobe can mean the same with these two. ffprobe only tells the family, while CODECS has names for what a player needs to know.
   * What neither of them has a name for here has two names.
   */
  static boolean same(Codec declared, Codec found) {
    return declared.equals(found) || declared.equals(HEV1) && found.equals(HEVC) || declared.equals(XHE_AAC) && found.equals(AAC)
        || declared.equals(DOLBY_VISION) && (found.equals(HEVC) || found.equals(H264) || found.equals(AV1))
        || !KNOWN.contains(declared) && !KNOWN.contains(found) && declared.sound() == found.sound();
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
      default -> TEXT.contains(type) || type.isBlank() ? null : other(type, OTHER_SOUND.contains(type));
    };
  }

  /** What ffprobe found, or null when nobody plays it. */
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
      default -> IMAGES.contains(s.codec()) ? null : other(s.codec(), "audio".equals(s.type()));
    };
  }

  /** What is in a segment. Without ffprobe, the header of fMP4 says it. */
  static Set<Codec> in(SegmentReport s) {
    Set<Codec> all = new LinkedHashSet<>();
    if (s.probe() != null) {
      s.probe().streams().forEach(i -> all.add(of(i)));
    } else if (s.container() != null && s.container().times() != null) {
      s.container().times().values().stream().map(Container.Times::codec).filter(Objects::nonNull).forEach(c -> all.add(switch (c) {
        case "h264" -> H264;
        case "hevc" -> HEVC;
        default -> of(c);
      }));
    }
    all.remove(null);
    return all;
  }
}
