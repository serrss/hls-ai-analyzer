package ai.hlsanalyzer.playlist;

import java.net.URI;

/**
 * A Low-Latency HLS partial segment ({@code EXT-X-PART}, RFC 8216bis).
 *
 * @param uri          URI attribute as written, or null when missing
 * @param resolvedUri  absolute URI, or null when missing or invalid
 * @param duration     DURATION in seconds, or null when missing or malformed
 * @param independent  INDEPENDENT=YES
 * @param gap          GAP=YES
 * @param parentIndex  index into {@link Playlist#segments()} of the parent segment the part belongs
 *                     to, or null when it belongs to the segment still being produced (parts after
 *                     the last segment URI)
 */
public record Part(AttributeList attributes, int line, String uri, URI resolvedUri, Double duration,
                   boolean independent, boolean gap, Integer parentIndex) {

  Part withParent(int index) {
    return new Part(attributes, line, uri, resolvedUri, duration, independent, gap, index);
  }
}
