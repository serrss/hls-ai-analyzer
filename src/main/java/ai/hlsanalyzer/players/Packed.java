package ai.hlsanalyzer.players;

import ai.hlsanalyzer.playlist.MediaSegment;
import java.util.Locale;

/** What the files of a stream are packed in. */
enum Packed {
  TS("MPEG-TS"),
  FMP4("fMP4"),
  AAC("packed AAC"),
  MP3("packed MP3"),
  AC3("packed AC-3"),
  EAC3("packed E-AC-3"),
  WEBVTT("WebVTT");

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
    // An initialization section can also belong to MPEG-TS, but that is rare.
    return s.map() != null && named != TS ? FMP4 : named;
  }
}
