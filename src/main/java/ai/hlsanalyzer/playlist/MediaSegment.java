package ai.hlsanalyzer.playlist;

import java.net.URI;
import java.util.List;

/**
 * One media segment of a media playlist.
 *
 * @param sequence        media sequence number (EXT-X-MEDIA-SEQUENCE + index)
 * @param line            line of the segment URI
 * @param uri             URI as written in the playlist
 * @param resolvedUri     absolute URI, or null when {@code uri} is not a valid URI
 * @param duration        EXTINF duration in seconds, or null when EXTINF is missing or malformed
 * @param durationText    raw EXTINF duration text, or null when EXTINF is missing
 * @param extinfLine      line of the EXTINF tag, or null
 * @param title           optional EXTINF title
 * @param byteRange       EXT-X-BYTERANGE in effect for this segment, or null
 * @param discontinuity   preceded by EXT-X-DISCONTINUITY
 * @param gap             marked with EXT-X-GAP
 * @param key             the last EXT-X-KEY in effect, or null (unencrypted)
 * @param map             EXT-X-MAP in effect, or null
 * @param programDateTime EXT-X-PROGRAM-DATE-TIME value applying to this segment, or null
 * @param keys            every EXT-X-KEY in effect: one for each KEYFORMAT, such as those of several DRM systems
 */
public record MediaSegment(
    long sequence,
    int line,
    String uri,
    URI resolvedUri,
    Double duration,
    String durationText,
    Integer extinfLine,
    String title,
    ByteRange byteRange,
    boolean discontinuity,
    boolean gap,
    Key key,
    InitSection map,
    String programDateTime,
    List<Key> keys) {

  public MediaSegment(long sequence, int line, String uri, URI resolvedUri, Double duration, String durationText,
                      Integer extinfLine, String title, ByteRange byteRange, boolean discontinuity, boolean gap, Key key,
                      InitSection map, String programDateTime) {
    this(sequence, line, uri, resolvedUri, duration, durationText, extinfLine, title, byteRange, discontinuity, gap, key, map,
        programDateTime, key == null || "NONE".equals(key.method()) ? List.of() : List.of(key));
  }

  /** True when the segment is encrypted with a method other than NONE. */
  public boolean encrypted() {
    return key != null && !"NONE".equals(key.method());
  }
}
