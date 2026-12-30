package ai.hlsanalyzer.drm;

import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Whether the keys of a stream fit together: what each DRM system is told, what the playlist says, and what the media is
 * encrypted with. None of it needs a license.
 */
public final class DrmRules {

  private static final String KEY = "RFC 8216bis, EXT-X-KEY";
  private static final String SAMPLE_AES = "SAMPLE-AES";
  private static final String SAMPLE_AES_CTR = "SAMPLE-AES-CTR";

  private DrmRules() {}

  /** True when the method encrypts samples and leaves the container readable. */
  public static boolean sampleEncryption(String method) {
    return SAMPLE_AES.equals(method) || SAMPLE_AES_CTR.equals(method);
  }

  // ---------------------------------------------------------------- the text of a playlist

  /** The names of the DRM systems that can play the media, or null when there are none. */
  public static List<String> systems(Playlist p) {
    Stream<Key> keys = Stream.concat(p.sessionKeys().stream(), p.tags("EXT-X-KEY").stream().map(t -> new Key(t.attributes(), t.line())));
    List<String> names = keys.map(k -> DrmSystem.byKeyFormat(k.attributes().getOrNull("KEYFORMAT"))).filter(Objects::nonNull)
        .map(DrmSystem::label).distinct().sorted().toList();
    return names.isEmpty() ? null : names;
  }

  public static List<Finding> playlist(Playlist p) {
    List<Finding> out = new ArrayList<>();
    String source = p.uri() == null ? null : p.uri().toString();
    Map<Key, DrmKey> keys = new HashMap<>();
    if (p.isMaster()) {
      for (Key k : p.sessionKeys()) {
        one(read(keys, k), source, out);
      }
      return out;
    }
    List<Key> last = null;
    Map<String, Integer> tags = new HashMap<>(); // many playlists repeat the same tags before each segment
    Set<List<Integer>> seen = new HashSet<>();
    Integer withoutMap = null;
    for (MediaSegment s : p.segments()) {
      if (withoutMap == null && s.map() == null) {
        withoutMap = s.keys().stream().filter(k -> SAMPLE_AES_CTR.equals(k.method())).map(Key::line).findFirst().orElse(null);
      }
      if (s.keys() == last) {
        continue;
      }
      last = s.keys();
      List<Integer> numbers = new ArrayList<>();
      for (Key k : last) {
        if (!keys.containsKey(k)) {
          DrmKey key = read(keys, k);
          if (tags.putIfAbsent(k.attributes().asMap().toString(), tags.size()) == null) {
            one(key, source, out);
          }
        }
        numbers.add(tags.get(k.attributes().asMap().toString()));
      }
      if (!seen.add(numbers)) {
        continue;
      }
      together(last.stream().map(keys::get).toList(), source, out);
    }
    if (withoutMap != null) {
      out.add(new Finding(Severity.ERROR, "DRM_CTR_NEEDS_FMP4", "SAMPLE-AES-CTR is only defined for fMP4 segments, but these "
          + "have no EXT-X-MAP, which fMP4 needs. Use SAMPLE-AES for MPEG-TS.", source, withoutMap, KEY));
    }
    return out;
  }

  private static DrmKey read(Map<Key, DrmKey> keys, Key k) {
    DrmKey d = DrmKey.of(k);
    keys.put(k, d);
    return d;
  }

  /** What one tag says about itself. */
  private static void one(DrmKey k, String source, List<Finding> out) {
    if (k.problem() != null) {
      out.add(new Finding(Severity.ERROR, "DRM_DATA_INVALID", "Players that use " + k.system().label() + " can't read the data in "
          + "this key's URI: it " + k.problem() + ".", source, k.key().line(), reference(k.system())));
    }
    if (k.data() == null) {
      return;
    }
    String scheme = scheme(k.key().method());
    if (scheme != null && k.data().scheme() != null && !scheme.equals(k.data().scheme())) {
      out.add(new Finding(Severity.WARNING, "DRM_DATA_SCHEME_MISMATCH", "METHOD=" + k.key().method() + " means the encryption "
          + "scheme " + scheme + ", but the " + k.system().label() + " data in this key is for " + k.data().scheme() + ".", source,
          k.key().line(), reference(k.system())));
    }
    if (k.keyId() != null && !k.data().keyIds().isEmpty() && !k.data().rotates() && !k.data().keyIds().contains(k.keyId())) {
      out.add(new Finding(Severity.ERROR, "DRM_KEY_IDS_DIFFER", "KEYID is " + k.keyId() + ", but the " + k.system().label()
          + " data in the same tag asks for " + list(k.data().keyIds()) + ".", source, k.key().line(), KEY));
    }
  }

  /** What the tags for the same segments say about each other. */
  private static void together(List<DrmKey> keys, String source, List<Finding> out) {
    for (int i = 1; i < keys.size(); i++) {
      String first = keys.get(0).key().method();
      String other = keys.get(i).key().method();
      if (first != null && other != null && !first.equals(other)) {
        out.add(new Finding(Severity.ERROR, "DRM_METHODS_DIFFER", "The keys for the same segments have different methods, "
            + first + " (line " + keys.get(0).key().line() + ") and " + other + ". A segment is encrypted in one way only, so some "
            + "players can't play it.", source, keys.get(i).key().line(), KEY));
        break;
      }
    }
    DrmKey first = null;
    for (DrmKey k : keys) {
      List<String> ids = ids(k);
      if (ids.isEmpty()) {
        continue;
      }
      if (first == null) {
        first = k;
      } else if (ids.stream().noneMatch(ids(first)::contains)) {
        out.add(new Finding(Severity.ERROR, "DRM_KEY_IDS_DIFFER", "For the same segments, " + first.system().label() + " (line "
            + first.key().line() + ") asks for the key " + list(ids(first)) + " and " + k.system().label() + " for " + list(ids)
            + ". Every system has to get the same key.", source, k.key().line(), KEY));
        return;
      }
    }
  }

  /** The keys that a tag names for certain. */
  private static List<String> ids(DrmKey k) {
    if (k.system() == null || k.data() != null && k.data().rotates()) {
      return List.of();
    }
    Set<String> out = new LinkedHashSet<>(k.data() == null ? List.of() : k.data().keyIds());
    if (k.keyId() != null) {
      out.add(k.keyId());
    }
    return List.copyOf(out);
  }

  // ---------------------------------------------------------------- the media

  /** Packagers write this when they leave the key to the playlist, and players then take the one from there. */
  private static final String NO_KEY_ID = "00000000-0000-0000-0000-000000000000";

  /** Compares how a segment is encrypted with what its playlist says. */
  public static List<Finding> media(MediaSegment s, Protection media, String uri) {
    List<Finding> out = new ArrayList<>();
    List<DrmKey> keys = s.keys().stream().map(DrmKey::of).toList();
    String method = s.encrypted() ? s.key().method() : null;
    boolean fmp4 = s.map() != null;
    if (method == null) {
      if (media.encrypted()) {
        Protection.Track t = media.tracks().stream().filter(x -> Boolean.TRUE.equals(x.encrypted())).findFirst().orElseThrow();
        out.add(new Finding(Severity.ERROR, "DRM_KEY_MISSING", "The " + t.type() + " is encrypted" + (t.scheme() == null ? "" : " (" + t.scheme() + ")") + ", but the "
            + "playlist has no EXT-X-KEY for it, so players can't ask for the key.", uri, null, KEY));
      }
      return out;
    }
    if (!sampleEncryption(method)) {
      return out;
    }
    if (media.clear() && media.clearPart()) {
      return out; // a beginning that plays before the license is there
    }
    if (media.clear()) {
      out.add(new Finding(Severity.WARNING, "DRM_MEDIA_NOT_ENCRYPTED", "The playlist announces " + method + ", but the "
          + String.join(" and ", media.tracks().stream().map(Protection.Track::type).distinct().toList())
          + " isn't encrypted. Anybody can play it without a license.", uri, null, KEY));
      return out;
    }
    if (!fmp4) {
      return out;
    }
    Map<String, List<String>> wrong = new LinkedHashMap<>();
    for (Protection.Track t : media.tracks()) {
      if (t.scheme() != null && !t.scheme().equals(scheme(method)) && !Boolean.FALSE.equals(t.encrypted())) {
        wrong.computeIfAbsent(t.scheme(), k -> new ArrayList<>()).add(t.type());
      }
    }
    wrong.forEach((scheme, types) -> out.add(new Finding(Severity.ERROR, "DRM_SCHEME_MISMATCH", "METHOD=" + method + " means the "
        + "encryption scheme " + scheme(method) + ", but the " + String.join(" and ", types) + " is encrypted with " + scheme + ".",
        uri, null, KEY)));
    Set<String> known = new LinkedHashSet<>();
    keys.forEach(k -> known.addAll(ids(k)));
    boolean rotates = keys.stream().anyMatch(k -> k.data() != null && k.data().rotates());
    for (Protection.Track t : media.tracks()) {
      if (!Boolean.FALSE.equals(t.encrypted()) && t.keyId() != null && !t.keyId().equals(NO_KEY_ID) && !known.isEmpty() && !rotates && !known.contains(t.keyId())) {
        out.add(new Finding(Severity.ERROR, "DRM_KEY_ID_MISMATCH", "The " + t.type() + " needs the key " + t.keyId() + ", but the "
            + "playlist names " + list(List.copyOf(known)) + ". Players ask for a key that doesn't fit.", uri, null, KEY));
      }
    }
    return out;
  }

  /** RFC 8216bis: fMP4 segments are encrypted with the cbcs scheme for SAMPLE-AES and with cenc for SAMPLE-AES-CTR. */
  static String scheme(String method) {
    return SAMPLE_AES.equals(method) ? "cbcs" : SAMPLE_AES_CTR.equals(method) ? "cenc" : null;
  }

  private static String reference(DrmSystem s) {
    return s == DrmSystem.PLAYREADY ? "PlayReady Header Specification" : KEY;
  }

  private static String list(List<String> ids) {
    return ids.size() <= 3 ? String.join(", ", ids) : String.join(", ", ids.subList(0, 3)) + " and " + (ids.size() - 3) + " more";
  }
}
