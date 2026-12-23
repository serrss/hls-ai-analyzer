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
 * @param later      attributes that a later tag added, with the line of that tag
 * @param conflicts  attributes that have another value in a later tag, with the line of that tag
 */
public record DateRange(String id, Map<String, Value> attributes, int line, Map<String, Integer> later,
                        Map<String, Integer> conflicts) {

  public static final String INTERSTITIAL_CLASS = "com.apple.hls.interstitial";
  /** A list of more date ranges, in a file of its own (draft of June 2026, Appendix H). */
  public static final String SCHEDULE_CLASS = "com.apple.hls.daterange-schedule";
  /** Announces what another date range needs (RFC 8216bis, Appendix F). */
  public static final String PRELOAD_CLASS = "com.apple.hls.preload";

  /** The date ranges in the order of their first tags. */
  public static List<DateRange> of(Playlist p) {
    Map<String, DateRange> byId = new LinkedHashMap<>();
    List<DateRange> out = new ArrayList<>();
    for (Tag t : p.tags("EXT-X-DATERANGE")) {
      AttributeList a = t.attributes();
      String id = a.getOrNull("ID");
      DateRange first = id == null ? null : byId.get(id);
      if (first == null) {
        DateRange r = new DateRange(id, new LinkedHashMap<>(a.asMap()), t.line(), new LinkedHashMap<>(),
            new LinkedHashMap<>());
        out.add(r);
        if (id != null) {
          byId.put(id, r);
        }
        continue;
      }
      a.asMap().forEach((name, value) -> {
        Value earlier = first.attributes().putIfAbsent(name, value);
        if (earlier == null) {
          first.later().put(name, t.line());
        } else if (!same(earlier.raw(), value.raw())) {
          first.conflicts().putIfAbsent(name, t.line());
        }
      });
    }
    return out;
  }

  /** Hexadecimal numbers may be written with upper-case or lower-case digits. */
  public static boolean same(String a, String b) {
    return a.equals(b) || a.equalsIgnoreCase(b) && AttributeList.isHexSequence(a) && AttributeList.isHexSequence(b);
  }

  public boolean has(String name) {
    return attributes.containsKey(name);
  }

  /** The value of an attribute, or null. */
  public String get(String name) {
    Value v = attributes.get(name);
    return v == null ? null : v.raw();
  }

  /** The line of the tag that has the attribute. */
  public int line(String name) {
    return later.getOrDefault(name, line);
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

  public boolean isSchedule() {
    return SCHEDULE_CLASS.equals(get("CLASS"));
  }

  public boolean isPreload() {
    return PRELOAD_CLASS.equals(get("CLASS"));
  }
}
