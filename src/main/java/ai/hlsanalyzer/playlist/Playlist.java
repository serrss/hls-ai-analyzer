package ai.hlsanalyzer.playlist;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** A parsed HLS playlist (master or media). Built by {@link PlaylistParser}; read-only afterwards. */
public final class Playlist {

  public enum Type { MASTER, MEDIA, UNKNOWN }

  /** Tags that only belong in media playlists (RFC 8216 §4.3.2, §4.3.3). */
  public static final Set<String> MEDIA_TAGS = Set.of(
      "EXTINF", "EXT-X-BYTERANGE", "EXT-X-DISCONTINUITY", "EXT-X-KEY", "EXT-X-MAP",
      "EXT-X-PROGRAM-DATE-TIME", "EXT-X-DATERANGE", "EXT-X-TARGETDURATION", "EXT-X-MEDIA-SEQUENCE",
      "EXT-X-DISCONTINUITY-SEQUENCE", "EXT-X-ENDLIST", "EXT-X-PLAYLIST-TYPE", "EXT-X-I-FRAMES-ONLY",
      "EXT-X-GAP", "EXT-X-BITRATE", "EXT-X-PART", "EXT-X-PART-INF", "EXT-X-SERVER-CONTROL",
      "EXT-X-PRELOAD-HINT", "EXT-X-RENDITION-REPORT", "EXT-X-SKIP");

  /** Tags that only belong in master playlists (RFC 8216 §4.3.4). */
  public static final Set<String> MASTER_TAGS = Set.of(
      "EXT-X-MEDIA", "EXT-X-STREAM-INF", "EXT-X-I-FRAME-STREAM-INF", "EXT-X-SESSION-DATA",
      "EXT-X-SESSION-KEY", "EXT-X-CONTENT-STEERING");

  /** Tags allowed in either kind (RFC 8216 §4.3.1, §4.3.5), plus EXT-X-DEFINE from the RFC 8216bis draft. */
  public static final Set<String> COMMON_TAGS = Set.of(
      "EXTM3U", "EXT-X-VERSION", "EXT-X-INDEPENDENT-SEGMENTS", "EXT-X-START", "EXT-X-DEFINE");

  final URI uri;
  final List<String> lines;
  boolean bom;
  boolean startsWithExtM3u;
  Type type = Type.UNKNOWN;
  boolean mixed;
  final List<Integer> controlCharLines = new ArrayList<>();
  final List<Integer> tabLines = new ArrayList<>();
  final List<Integer> whitespaceLines = new ArrayList<>();
  final List<Integer> invalidUriLines = new ArrayList<>();
  final List<Integer> strayUriLines = new ArrayList<>();
  final List<Integer> danglingStreamInfLines = new ArrayList<>();
  final List<Integer> danglingExtinfLines = new ArrayList<>();
  final List<Tag> tags = new ArrayList<>();
  final List<MediaSegment> segments = new ArrayList<>();
  final List<Variant> variants = new ArrayList<>();
  final List<IFrameVariant> iFrameVariants = new ArrayList<>();
  final List<Rendition> renditions = new ArrayList<>();
  final List<Key> sessionKeys = new ArrayList<>();
  final List<Part> parts = new ArrayList<>();
  long skippedSegments;
  Integer firstSegmentLine;

  Playlist(URI uri, List<String> lines) {
    this.uri = uri;
    this.lines = Collections.unmodifiableList(lines);
  }

  public URI uri() { return uri; }
  public List<String> lines() { return lines; }
  public boolean hasBom() { return bom; }
  public boolean startsWithExtM3u() { return startsWithExtM3u; }
  public Type type() { return type; }
  public boolean isMaster() { return type == Type.MASTER; }
  public boolean isMedia() { return type == Type.MEDIA; }
  public boolean isMixed() { return mixed; }
  /** Lines with control characters other than TAB, CR and LF. */
  public List<Integer> controlCharLines() { return Collections.unmodifiableList(controlCharLines); }
  /** Lines containing TAB (U+0009), reported separately because common segmenters emit it. */
  public List<Integer> tabLines() { return Collections.unmodifiableList(tabLines); }
  public List<Integer> whitespaceLines() { return Collections.unmodifiableList(whitespaceLines); }
  public List<Integer> invalidUriLines() { return Collections.unmodifiableList(invalidUriLines); }
  public List<Integer> strayUriLines() { return Collections.unmodifiableList(strayUriLines); }
  public List<Integer> danglingStreamInfLines() { return Collections.unmodifiableList(danglingStreamInfLines); }
  public List<Integer> danglingExtinfLines() { return Collections.unmodifiableList(danglingExtinfLines); }
  public List<Tag> tags() { return Collections.unmodifiableList(tags); }
  public List<MediaSegment> segments() { return Collections.unmodifiableList(segments); }
  public List<Variant> variants() { return Collections.unmodifiableList(variants); }
  public List<IFrameVariant> iFrameVariants() { return Collections.unmodifiableList(iFrameVariants); }
  public List<Rendition> renditions() { return Collections.unmodifiableList(renditions); }
  public List<Key> sessionKeys() { return Collections.unmodifiableList(sessionKeys); }
  /** Low-Latency HLS partial segments, in playlist order. */
  public List<Part> parts() { return Collections.unmodifiableList(parts); }
  /** SKIPPED-SEGMENTS of an EXT-X-SKIP tag (a playlist delta update), or 0. */
  public long skippedSegments() { return skippedSegments; }
  public Optional<Integer> firstSegmentLine() { return Optional.ofNullable(firstSegmentLine); }

  public List<Tag> tags(String name) {
    return tags.stream().filter(t -> t.name().equals(name)).toList();
  }

  public Optional<Tag> first(String name) {
    return tags.stream().filter(t -> t.name().equals(name)).findFirst();
  }

  public int count(String name) {
    return (int) tags.stream().filter(t -> t.name().equals(name)).count();
  }

  public boolean has(String name) {
    return tags.stream().anyMatch(t -> t.name().equals(name));
  }

  /** The declared EXT-X-VERSION, or null when absent or malformed (absent means version 1). */
  public Integer version() {
    return first("EXT-X-VERSION").map(Tag::value).filter(AttributeList::isDecimalInteger).map(v -> {
      try {
        return Integer.parseInt(v);
      } catch (NumberFormatException e) {
        return null;
      }
    }).orElse(null);
  }

  /** The version clients will assume: the declared one, or 1. */
  public int effectiveVersion() {
    Integer v = version();
    return v == null ? 1 : v;
  }

  public Long targetDuration() {
    return first("EXT-X-TARGETDURATION").map(Tag::value).map(Playlist::parseLong).orElse(null);
  }

  public long mediaSequence() {
    return first("EXT-X-MEDIA-SEQUENCE").map(Tag::value).map(Playlist::parseLong).orElse(0L);
  }

  public long discontinuitySequence() {
    return first("EXT-X-DISCONTINUITY-SEQUENCE").map(Tag::value).map(Playlist::parseLong).orElse(0L);
  }

  /** A decimal-integer value, or null when malformed or too large for a long (never throws). */
  public static Long parseLong(String value) {
    if (!AttributeList.isDecimalInteger(value)) {
      return null;
    }
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  /** PART-TARGET of EXT-X-PART-INF, or null when absent or malformed. */
  public Double partTarget() {
    return first("EXT-X-PART-INF").flatMap(t -> t.attributes().decimal("PART-TARGET")).orElse(null);
  }

  /** True when the playlist uses Low-Latency HLS (partial segments or EXT-X-PART-INF). */
  public boolean isLowLatency() {
    return !parts.isEmpty() || has("EXT-X-PART-INF");
  }

  public boolean hasEndList() {
    return has("EXT-X-ENDLIST");
  }

  public String playlistType() {
    return first("EXT-X-PLAYLIST-TYPE").map(Tag::value).orElse(null);
  }

  public boolean iFramesOnly() {
    return has("EXT-X-I-FRAMES-ONLY");
  }

  /** True for a media playlist without EXT-X-ENDLIST (a live or event stream). */
  public boolean isLive() {
    return isMedia() && !hasEndList();
  }

  public double totalDuration() {
    return segments.stream().filter(s -> s.duration() != null).mapToDouble(MediaSegment::duration).sum();
  }

  /** Lines {@code from..to} (1-based, inclusive), clamped, for excerpts. */
  public List<String> excerpt(int maxLines) {
    return lines.subList(0, Math.min(maxLines, lines.size()));
  }
}
