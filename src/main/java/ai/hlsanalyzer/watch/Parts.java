package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.ByteRange;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Part;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The parts of a low-latency playlist by the media sequence number of their segment. Players load a part when it appears and
 * the next one even before that, so neither may turn out to be something else in the next load.
 */
final class Parts {

  /** @param at where its byte range starts, or null when it has none or that isn't known */
  private record Published(Part part, ByteRange range, Long at) {

    boolean is(Published o) {
      return part.uri() == null || o.part.uri() == null || Addresses.same(part.uri(), o.part.uri()) && !otherRange(o) && !otherDuration(o);
    }

    private boolean otherRange(Published o) {
      if (range == null || o.range == null) {
        return range != o.range;
      }
      return range.length() != o.range.length() || at != null && o.at != null && !at.equals(o.at);
    }

    private boolean otherDuration(Published o) {
      return part.duration() != null && o.part.duration() != null && Math.abs(part.duration() - o.part.duration()) > 0.0005;
    }

    String changeTo(Published o) {
      return !Addresses.same(part.uri(), o.part.uri()) ? part.uri() + " -> " + o.part.uri() : otherRange(o) ? "another byte range of "
          + part.uri() : part.duration() + "s -> " + o.part.duration() + "s";
    }
  }

  private final Playlist playlist;
  private final Map<Long, List<Published>> bySegment = new TreeMap<>();
  /** The number that the segment in production gets. */
  private final long producing;

  Parts(Playlist p) {
    playlist = p;
    producing = LiveTrack.Next.lastSequence(p) + 1;
    List<MediaSegment> segments = p.segments();
    for (Part part : p.parts()) {
      List<Published> before = bySegment.computeIfAbsent(part.parentIndex() == null ? producing
          : segments.get(part.parentIndex()).sequence(), s -> new ArrayList<>());
      ByteRange range = ByteRange.parse(part.attributes().getOrNull("BYTERANGE")).orElse(null);
      Long at = null;
      if (range != null) {
        Published last = before.isEmpty() ? null : before.get(before.size() - 1);
        at = range.offset() != null ? range.offset() : last != null && last.at != null && last.part.uri() != null
            && last.part.uri().equals(part.uri()) ? (Long) (last.at + last.range.length()) : null;
      }
      before.add(new Published(part, range, at));
    }
  }

  /**
   * Whether all parts of a segment are there. After a long gap, the first ones of a finished segment can be gone already, and
   * nothing says which ones are left.
   */
  private boolean whole(long sequence) {
    if (sequence == producing) {
      return true; // parts at the live edge stay
    }
    List<Published> parts = bySegment.getOrDefault(sequence, List.of());
    MediaSegment segment = parts.isEmpty() ? null : playlist.segments().get(parts.get(0).part.parentIndex());
    if (segment == null || segment.duration() == null || parts.stream().anyMatch(p -> p.part.duration() == null)) {
      return false;
    }
    double sum = parts.stream().mapToDouble(p -> p.part.duration()).sum();
    return sum > segment.duration() - sum / parts.size() / 2;
  }

  /** What a load may not do to the parts of the load before it. */
  Optional<Finding> changed(Parts next, String source) {
    for (Map.Entry<Long, List<Published>> e : bySegment.entrySet()) {
      long sequence = e.getKey();
      List<Published> was = e.getValue();
      List<Published> is = next.bySegment.getOrDefault(sequence, List.of());
      if (sequence == producing && !next.whole(sequence)) {
        continue;
      }
      // Parts go from the start of the playlist, so the ones that are left of a finished segment are its last ones.
      int gone = sequence == producing ? 0 : was.size() - is.size();
      for (int i = Math.max(0, gone); gone >= 0 && i < was.size() && i - gone < is.size(); i++) {
        if (!was.get(i).is(is.get(i - gone))) {
          return Optional.of(new Finding(Severity.ERROR, "PART_CHANGED", "Part " + i + " of media sequence " + sequence
              + " changed between reloads (" + was.get(i).changeTo(is.get(i - gone)) + "). Players have loaded it by then.", source,
              is.get(i - gone).part.line(), "RFC 8216bis §6.2.1"));
        }
      }
    }
    int was = bySegment.getOrDefault(producing, List.of()).size();
    int is = next.bySegment.getOrDefault(producing, List.of()).size();
    if (next.producing == producing && is < was && !next.playlist.hasEndList()) {
      return Optional.of(new Finding(Severity.ERROR, "PART_REMOVED", "The segment in production, media sequence " + producing + ", had "
          + was + (was == 1 ? " part" : " parts") + " and has " + is + " after a reload. Parts may only be removed from the start of the "
          + "playlist.", source, null, "RFC 8216bis §6.2.2"));
    }
    return Optional.empty();
  }

  /** The URI of the part that this playlist announces, as written, or null. */
  private Tag hint() {
    return playlist.tags("EXT-X-PRELOAD-HINT").stream().filter(t -> "PART".equals(t.attributes().getOrNull("TYPE"))
        && t.attributes().getOrNull("URI") != null).findFirst().orElse(null);
  }

  /** How the announced part of this playlist turned out in the next load. */
  record Outcome(boolean kept, String hinted, String published, int line) {}

  /** Whether a segment was finished since then, so that a hint of before is about the past. */
  boolean isFollowedBy(Parts next) {
    return next.producing > producing;
  }

  /** Empty when there was no hint, or the part that it is about isn't there yet, or not anymore. */
  Optional<Outcome> outcome(Parts next) {
    Tag hint = hint();
    if (hint == null) {
      return Optional.empty();
    }
    int count = bySegment.getOrDefault(producing, List.of()).size();
    List<Published> same = next.bySegment.getOrDefault(producing, List.of());
    Published first = null;
    if (!next.whole(producing)) {
      return Optional.empty();
    }
    if (same.size() > count) {
      first = same.get(count);
    } else if (same.size() == count && next.producing > producing) {
      List<Published> following = next.bySegment.getOrDefault(producing + 1, List.of());
      first = following.isEmpty() || !next.whole(producing + 1) ? null : following.get(0);
    }
    if (first == null || first.part.uri() == null) {
      return Optional.empty();
    }
    AttributeList a = hint.attributes();
    Long start = Playlist.parseLong(a.getOrNull("BYTERANGE-START"));
    String uri = a.getOrNull("URI");
    boolean kept = (Addresses.same(uri, first.part.uri()) || Addresses.same(resolved(uri), first.part.resolvedUri() == null ? first.part.uri() : first.part.resolvedUri().toString()))
        && (start == null || start <= (first.at == null ? start : first.at));
    return Optional.of(new Outcome(kept, uri + (start == null ? "" : " from byte " + start), first.part.uri()
        + (first.at == null ? "" : " from byte " + first.at), first.part.line()));
  }

  private String resolved(String uri) {
    try {
      URI u = Uris.resolve(playlist.uri(), uri);
      return u == null ? uri : u.toString();
    } catch (IllegalArgumentException e) {
      return uri;
    }
  }
}
