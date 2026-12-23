package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The next key that a live playlist announces with EXT-X-PRELOAD-HINT:TYPE=KEY, so that not all players ask for it at the same
 * moment (draft of June 2026, §4.4.5.3).
 */
final class KeyHints {

  private final Playlist playlist;

  KeyHints(Playlist playlist) {
    this.playlist = playlist;
  }

  /** What is wrong when the first new key after this load isn't the announced one, by address, method and format. */
  Optional<Finding> broken(Playlist next, String source) {
    Map<String, Tag> hints = new HashMap<>();
    for (Tag t : playlist.tags("EXT-X-PRELOAD-HINT")) {
      if ("KEY".equals(t.attributes().getOrNull("TYPE")) && t.attributes().has("URI")) {
        hints.putIfAbsent(format(t.attributes()), t); // players ignore a second one
      }
    }
    if (hints.isEmpty() || next.segments().isEmpty()) {
      return Optional.empty();
    }
    long last = LiveTrack.Next.lastSequence(playlist);
    MediaSegment oldest = next.segments().get(0);
    if (oldest.sequence() > last + 1) {
      return Optional.empty(); // the announced key may have come and gone
    }
    Set<String> known = new HashSet<>();
    playlist.tags("EXT-X-KEY").forEach(t -> known.add(format(t.attributes()) + " " + address(playlist, t.attributes())));
    int from = next.segments().stream().filter(s -> s.sequence() <= last ).mapToInt(MediaSegment::line).max().orElse(0);
    Set<String> seen = new HashSet<>();
    for (Tag t : next.tags("EXT-X-KEY")) {
      AttributeList key = t.attributes();
      Tag hint = hints.get(format(key));
      if (hint == null || t.line() < from || "NONE".equals(key.getOrNull("METHOD")) || known.contains(format(key) + " " + address(next, key))
          || !seen.add(format(key))) {
        continue;
      }
      AttributeList announced = hint.attributes();
      boolean other = !Addresses.same(address(playlist, announced), address(next, key));
      String method = announced.getOrNull("METHOD");
      if (other || method != null && !method.equals(key.getOrNull("METHOD"))) {
        return Optional.of(new Finding(Severity.WARNING, "KEY_HINT_WRONG", "EXT-X-PRELOAD-HINT announced "
            + (other ? "another key than the one that came (" + announced.getOrNull("URI") + ", then " + key.getOrNull("URI") + ")"
                : "a key with METHOD=" + method + ", and it came with METHOD=" + key.getOrNull("METHOD"))
            + ". All players ask for the right one at the same moment, which the hint is meant to prevent.", source, t.line(),
            "RFC 8216bis, June 2026 preview, EXT-X-PRELOAD-HINT"));
      }
    }
    return Optional.empty();
  }

  private static String format(AttributeList a) {
    return a.get("KEYFORMAT").orElse("identity");
  }

  private static String address(Playlist p, AttributeList a) {
    String raw = String.valueOf(a.getOrNull("URI"));
    URI u = Uris.resolve(p.uri(), raw);
    return u == null ? raw : u.toString();
  }
}
