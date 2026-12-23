package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Playlist delta updates (RFC 8216bis §6.2.5.1): with {@code _HLS_skip=YES}, the server leaves out the segments that a player
 * already has and says how many. A player puts the two together, so a wrong number moves every segment.
 */
final class DeltaUpdate {

  private static final String REFERENCE = "RFC 8216bis §6.2.5.1";

  private DeltaUpdate() {}

  static URI request(URI uri) {
    return LiveTrack.Next.with(uri, "_HLS_skip=YES");
  }

  /** Whether the server has to leave something out: it offers it, and the playlist is long enough. */
  static boolean expected(Playlist full) {
    Double until = full.first("EXT-X-SERVER-CONTROL").flatMap(t -> t.attributes().decimal("CAN-SKIP-UNTIL")).orElse(null);
    if (until == null || full.targetDuration() == null || full.hasEndList() || full.skippedSegments() > 0
        || full.segments().size() < 2) {
      return false;
    }
    // The end of the first two segments must be older than that, because the server may round differently.
    double rest = full.totalDuration() - full.segments().stream().limit(2).filter(s -> s.duration() != null)
        .mapToDouble(MediaSegment::duration).sum();
    return rest > until + full.targetDuration();
  }

  static Finding failed(int status, String source) {
    return missing("the server answered HTTP " + status, source);
  }

  private static Finding missing(String what, String source) {
    return new Finding(Severity.WARNING, "DELTA_UPDATE_MISSING", "The playlist has CAN-SKIP-UNTIL, but for a request with "
        + "_HLS_skip=YES " + what + ". A server or CDN that ignores the parameter makes players load the whole playlist each time.",
        source, null, REFERENCE);
  }

  /**
   * @param full  the whole playlist, loaded right before
   * @param delta the answer to {@link #request}
   * @return what is wrong with it, or null
   */
  static Finding check(Playlist full, Playlist delta, String source) {
    if (!delta.startsWithExtM3u() || !delta.isMedia()) {
      return missing("the answer is not a media playlist", source);
    }
    if (delta.hasEndList()) {
      return null; // it ended in between
    }
    if (delta.skippedSegments() == 0) {
      return missing("the answer has no EXT-X-SKIP", source);
    }
    Map<Long, MediaSegment> known = new HashMap<>();
    full.segments().forEach(s -> known.put(s.sequence(), s));
    for (MediaSegment s : delta.segments()) {
      MediaSegment same = known.get(s.sequence());
      if (same == null) {
        continue;
      }
      if (!Addresses.same(same.uri(), s.uri()) && !Addresses.same(String.valueOf(same.resolvedUri()), String.valueOf(s.resolvedUri())) || LiveTrack.otherRange(same.byteRange(), s.byteRange())) {
        return wrong("the segment after " + delta.skippedSegments() + " skipped ones, media sequence " + s.sequence() + ", is "
            + s.uri() + " in the delta update and " + same.uri() + " in the full playlist", s.line(), source);
      }
      if (same.duration() != null && s.duration() != null && Math.abs(same.duration() - s.duration()) > 0.0005) {
        return wrong("media sequence " + s.sequence() + " takes " + s.duration() + "s in the delta update and " + same.duration()
            + "s in the full playlist", s.line(), source);
      }
    }
    if (delta.mediaSequence() == full.mediaSequence() && LiveTrack.Next.lastSequence(delta) == LiveTrack.Next.lastSequence(full)) {
      Set<String> there = new HashSet<>(ids(delta));
      String lost = ids(full).stream().filter(id -> !there.contains(id)).findFirst().orElse(null);
      if (lost != null) {
        return wrong("the date range " + lost + " is missing. Only an answer to _HLS_skip=v2 may leave out date ranges", null, source);
      }
    }
    return null;
  }

  private static List<String> ids(Playlist p) {
    return DateRange.of(p).stream().map(DateRange::id).filter(Objects::nonNull).toList();
  }

  private static Finding wrong(String what, Integer line, String source) {
    return new Finding(Severity.ERROR, "DELTA_UPDATE_WRONG", "The delta update doesn't fit the full playlist: " + what + ". Players put "
        + "both together.", source, line, REFERENCE);
  }
}
