package ai.hlsanalyzer.players;

import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.probe.SegmentReport;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/** What the files of a stream are packed in. */
enum Packed {
  TS("MPEG-TS"),
  FMP4("fMP4"),
  AAC("packed AAC"),
  MP3("packed MP3"),
  AC3("packed AC-3"),
  EAC3("packed E-AC-3"),
  WEBVTT("WebVTT"),
  /** As DASH has it. In HLS, WebVTT is a file of text. */
  WEBVTT_IN_FMP4("WebVTT in fMP4");

  private final String label;

  Packed(String label) {
    this.label = label;
  }

  String label() {
    return label;
  }

  /** As far as the playlist and the name of the file tell it, or null. */
  static Packed of(MediaSegment s) {
    String path = s.resolvedUri() == null || s.resolvedUri().getPath() == null ? "" : s.resolvedUri().getPath();
    String file = path.substring(path.lastIndexOf('/') + 1);
    Packed named = switch (file.substring(file.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
      case "ts", "m2ts", "mts", "tsv", "tsa" -> TS;
      case "mp4", "m4s", "m4v", "m4a", "m4f", "cmfv", "cmfa", "cmft" -> FMP4;
      case "aac", "adts" -> AAC;
      case "mp3" -> MP3;
      case "ac3" -> AC3;
      case "ec3", "eac3" -> EAC3;
      case "vtt", "webvtt" -> WEBVTT;
      default -> null;
    };
    // An initialization section can also belong to MPEG-TS, and it can have the header of WebVTT, but both are rare.
    return s.map() != null && named != TS && named != WEBVTT ? FMP4 : named;
  }

  /** What a segment really is, or null when nobody could tell it. */
  static Packed of(SegmentReport s) {
    if (s.container() == null) {
      return s.cues() == null ? null : WEBVTT;
    }
    return switch (s.container().format()) {
      case "mpegts" -> TS;
      case "fmp4" -> FMP4;
      default -> {
        Set<Codec> sound = Codec.in(s);
        yield Stream.of(AAC, MP3, AC3, EAC3).filter(p -> sound.contains(p.codec())).findFirst().orElse(null);
      }
    };
  }

  /** Of packed audio, or null when there can be any in it. */
  Codec codec() {
    return switch (this) {
      case AAC -> Codec.AAC;
      case MP3 -> Codec.MP3;
      case AC3 -> Codec.AC3;
      case EAC3 -> Codec.EAC3;
      default -> null;
    };
  }
}
