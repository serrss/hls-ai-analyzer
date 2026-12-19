package ai.hlsanalyzer.playlist;

import ai.hlsanalyzer.playlist.AttributeList.Value;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A date range of a media playlist. Several EXT-X-DATERANGE tags with the same ID describe one range together.
 *
 * @param id         the ID, or null when the tag has none
 * @param attributes the attributes of all its tags; for one that appears in several, the first value
 * @param line       line of the first tag
 * @param conflicts  attributes that have another value in a later tag, with the line of that tag
 */
public record DateRange(String id, Map<String, Value> attributes, int line, Map<String, Integer> conflicts) {

  public static final String INTERSTITIAL_CLASS = "com.apple.hls.interstitial";

  /** The date ranges in the order of their first tags. */
  public static List<DateRange> of(Playlist p) {
    Map<String, DateRange> byId = new LinkedHashMap<>();
    List<DateRange> out = new ArrayList<>();
    for (Tag t : p.tags("EXT-X-DATERANGE")) {
      AttributeList a = t.attributes();
      String id = a.getOrNull("ID");
      DateRange first = id == null ? null : byId.get(id);
      if (first == null) {
        DateRange r = new DateRange(id, new LinkedHashMap<>(a.asMap()), t.line(), new LinkedHashMap<>());
        out.add(r);
        if (id != null) {
          byId.put(id, r);
        }
        continue;
      }
      a.asMap().forEach((name, value) -> {
        Value earlier = first.attributes().putIfAbsent(name, value);
        if (earlier != null && !earlier.raw().equals(value.raw())) {
          first.conflicts().putIfAbsent(name, t.line());
        }
      });
    }
    return out;
  }

  public boolean has(String name) {
    return attributes.containsKey(name);
  }

  /** The value of an attribute, or null. */
  public String get(String name) {
    Value v = attributes.get(name);
    return v == null ? null : v.raw();
  }

  public boolean isQuoted(String name) {
    Value v = attributes.get(name);
    return v != null && v.quoted();
  }

  /** The items of an enumerated-string-list such as {@code CUE="PRE,ONCE"}; empty when it's missing. */
  public List<String> list(String name) {
    String v = get(name);
    return v == null || v.isBlank() ? List.of() : java.util.Arrays.stream(v.split(",")).map(String::strip).toList();
  }

  /** Other content, such as an ad, that is played at this point (RFC 8216bis, Appendix D). */
  public boolean isInterstitial() {
    return INTERSTITIAL_CLASS.equals(get("CLASS"));
  }
}
