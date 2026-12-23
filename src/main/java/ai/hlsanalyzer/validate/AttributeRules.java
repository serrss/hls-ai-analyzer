package ai.hlsanalyzer.validate;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Tag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Which attributes each tag has and how their values are written: in quotes or not, and never empty. Players ignore an
 * attribute that they don't know, so a misspelled one has no effect and nothing says why.
 */
final class AttributeRules {

  /** How a value is written. EITHER is for attributes with their own check. */
  private enum Form { TEXT, WORD, NUMBER, EITHER }

  /** RFC 8216bis, section 4.4. It has all attributes of RFC 8216 except PROGRAM-ID, which version 6 removed. */
  private static final Map<String, Map<String, Form>> KNOWN = known();

  /** Without a value in these, the tag means nothing. */
  private static final Set<String> NEEDED = Set.of("URI", "GROUP-ID", "ID", "DATA-ID", "IMPORT", "QUERYPARAM", "AUDIO", "VIDEO",
      "SUBTITLES", "CLOSED-CAPTIONS");
  private static final Set<String> MAY_BE_EMPTY = Set.of("EXT-X-DEFINE VALUE", "EXT-X-SKIP RECENTLY-REMOVED-DATERANGES");
  /** Other checks say what is wrong with any value that doesn't fit, also with none. */
  private static final Set<String> OWN_CHECK = Set.of("START-DATE", "END-DATE", "DATE-OF-FIRST-USE", "BYTERANGE", "INSTREAM-ID", "SERVER-URI");
  private static final Set<String> INTERSTITIAL = Set.of("X-ASSET-URI", "X-ASSET-LIST", "X-RESUME-OFFSET", "X-PLAYOUT-LIMIT", "X-SNAP",
      "X-RESTRICT", "X-CONTENT-MAY-VARY", "X-TIMELINE-OCCUPIES", "X-TIMELINE-STYLE");

  /** A file that isn't a playlist of anyone can have thousands. */
  private static final int MAX_UNKNOWN = 20;

  private AttributeRules() {}

  private static Map<String, Map<String, Form>> known() {
    Map<String, Map<String, Form>> m = new HashMap<>();
    String video = "CODECS SUPPLEMENTAL-CODECS ALLOWED-CPC REQ-VIDEO-LAYOUT STABLE-VARIANT-ID VIDEO PATHWAY-ID";
    String bits = "BANDWIDTH AVERAGE-BANDWIDTH SCORE RESOLUTION PROGRAM-ID";
    m.put("EXT-X-STREAM-INF", of(video + " AUDIO SUBTITLES", "HDCP-LEVEL VIDEO-RANGE", bits + " FRAME-RATE", "CLOSED-CAPTIONS"));
    m.put("EXT-X-I-FRAME-STREAM-INF", of(video + " URI", "HDCP-LEVEL VIDEO-RANGE", bits, ""));
    m.put("EXT-X-MEDIA", of("URI GROUP-ID LANGUAGE ASSOC-LANGUAGE NAME STABLE-RENDITION-ID INSTREAM-ID CHARACTERISTICS CHANNELS",
        "TYPE DEFAULT AUTOSELECT FORCED", "BIT-DEPTH SAMPLE-RATE", ""));
    m.put("EXT-X-KEY", of("URI KEYFORMAT KEYFORMATVERSIONS", "METHOD", "IV", ""));
    m.put("EXT-X-SESSION-KEY", m.get("EXT-X-KEY"));
    m.put("EXT-X-SESSION-DATA", of("DATA-ID VALUE URI LANGUAGE", "FORMAT", "", ""));
    m.put("EXT-X-MAP", of("URI BYTERANGE", "", "", ""));
    m.put("EXT-X-START", of("", "PRECISE", "TIME-OFFSET", ""));
    m.put("EXT-X-DEFINE", of("NAME VALUE IMPORT QUERYPARAM", "", "", ""));
    m.put("EXT-X-CONTENT-STEERING", of("SERVER-URI PATHWAY-ID", "", "", ""));
    m.put("EXT-X-DATERANGE", of("ID CLASS START-DATE END-DATE", "END-ON-NEXT", "DURATION PLANNED-DURATION",
        "CUE SCTE35-CMD SCTE35-OUT SCTE35-IN"));
    m.put("EXT-X-SERVER-CONTROL", of("", "CAN-BLOCK-RELOAD CAN-SKIP-DATERANGES", "CAN-SKIP-UNTIL HOLD-BACK PART-HOLD-BACK", ""));
    m.put("EXT-X-PART-INF", of("", "", "PART-TARGET", ""));
    m.put("EXT-X-PART", of("URI BYTERANGE", "INDEPENDENT GAP", "DURATION", ""));
    m.put("EXT-X-PRELOAD-HINT", of("URI KEYFORMAT KEYFORMATVERSIONS DATE-OF-FIRST-USE", "TYPE METHOD", "BYTERANGE-START BYTERANGE-LENGTH", ""));
    m.put("EXT-X-RENDITION-REPORT", of("URI", "", "LAST-MSN LAST-PART", ""));
    m.put("EXT-X-SKIP", of("RECENTLY-REMOVED-DATERANGES", "", "SKIPPED-SEGMENTS", ""));
    return Map.copyOf(m);
  }

  private static Map<String, Form> of(String texts, String words, String numbers, String either) {
    Map<String, Form> m = new LinkedHashMap<>();
    put(m, texts, Form.TEXT);
    put(m, words, Form.WORD);
    put(m, numbers, Form.NUMBER);
    put(m, either, Form.EITHER);
    return m;
  }

  private static void put(Map<String, Form> m, String names, Form form) {
    for (String name : names.split(" ")) {
      if (!name.isEmpty()) {
        m.put(name, form);
      }
    }
  }

  static boolean hasAttributes(String tag) {
    return KNOWN.containsKey(tag);
  }

  /** Whether an attribute without quotes needs them. */
  static boolean mustBeQuoted(String tag, String name, String value) {
    Form form = KNOWN.getOrDefault(tag, Map.of()).get(name);
    return form == Form.TEXT || name.equals("CLOSED-CAPTIONS") && form == Form.EITHER && !value.equals("NONE");
  }

  static boolean mustNotBeQuoted(String tag, String name) {
    Form form = KNOWN.getOrDefault(tag, Map.of()).get(name);
    return form == Form.WORD || form == Form.NUMBER;
  }

  static List<Finding> check(Playlist p, String source) {
    List<Finding> out = new ArrayList<>();
    Map<String, Unknown> unknown = new LinkedHashMap<>();
    for (Tag t : p.tags()) {
      Map<String, Form> known = KNOWN.get(t.name());
      if (known == null) {
        continue;
      }
      AttributeList a = t.attributes();
      for (String problem : a.problems()) {
        out.add(new Finding(Severity.ERROR, "ATTRIBUTE_LIST_MALFORMED", t.name() + ": " + problem + ".", source, t.line(), "RFC 8216 §4.2"));
      }
      a.asMap().forEach((name, value) -> {
        if (!known.containsKey(name)) {
          // Others are malformed, or up to who uses them, except for those that Apple defined for interstitials.
          if (name.matches("[A-Z0-9-]+") && (!name.startsWith("X-") || meant(t.name(), a, name) != null)) {
            unknown.merge(t.name() + " " + name, new Unknown(t.name(), name, a, t.line(), 1), (x, y) -> x.again());
          }
        } else if (!value.quoted() && mustBeQuoted(t.name(), name, value.raw()) && !name.equals("CLOSED-CAPTIONS")) {
          out.add(new Finding(Severity.ERROR, "ATTRIBUTE_NOT_QUOTED", t.name() + ": " + name + " must be a quoted-string.", source,
              t.line(), "RFC 8216 §4.2"));
        } else if (value.quoted() && mustNotBeQuoted(t.name(), name)) {
          out.add(new Finding(Severity.ERROR, "ATTRIBUTE_QUOTED", t.name() + ": " + name + (known.get(name) == Form.WORD
              ? " is an enumerated-string and" : "") + " must not be quoted.", source, t.line(), "RFC 8216 §4.2"));
        } else if (value.quoted() && value.raw().isEmpty() && !OWN_CHECK.contains(name)
            && !MAY_BE_EMPTY.contains(t.name() + " " + name) && !mustNotBeThere(t, name)) {
          out.add(empty(t, name, source));
        }
      });
    }
    unknown.values().stream().limit(MAX_UNKNOWN).forEach(u -> out.add(unknown(u, source)));
    if (unknown.size() > MAX_UNKNOWN) {
      Unknown next = unknown.values().stream().skip(MAX_UNKNOWN).findFirst().orElseThrow();
      out.add(new Finding(Severity.INFO, "ATTRIBUTE_UNKNOWN", (unknown.size() - MAX_UNKNOWN) + " more attribute names are not in the "
          + "specification; players ignore them.", source, next.line(), "RFC 8216 §6.3.1"));
    }
    return out;
  }

  /** Another check says that the attribute doesn't belong there, with or without a value. */
  private static boolean mustNotBeThere(Tag t, String name) {
    return t.name().equals("EXT-X-KEY") && "NONE".equals(t.attributes().getOrNull("METHOD"))
        || t.name().equals("EXT-X-MEDIA") && name.equals("URI") && "CLOSED-CAPTIONS".equals(t.attributes().getOrNull("TYPE"));
  }

  private static Finding empty(Tag t, String name, String source) {
    boolean needed = NEEDED.contains(name) || name.equals("NAME");
    return new Finding(needed ? Severity.ERROR : Severity.WARNING, "ATTRIBUTE_EMPTY", t.name() + ": " + name + " is empty. "
        + (name.equals("URI") ? "That is the address of this playlist itself." : needed || name.equals("VALUE") ? "It needs a value."
            : "Without a value, it has to be left out."), source, t.line(), "RFC 8216bis §4.2");
  }

  /** An attribute that the specification doesn't have, where it is first and how often. */
  private record Unknown(String tag, String name, AttributeList attributes, int line, int times) {
    Unknown again() {
      return new Unknown(tag, name, attributes, line, times + 1);
    }
  }

  private static Finding unknown(Unknown u, String source) {
    String tag = u.tag();
    String name = u.name();
    String meant = meant(tag, u.attributes(), name);
    String times = u.times() == 1 ? "" : " (" + u.times() + "x)";
    if (meant != null) {
      return new Finding(Severity.WARNING, "ATTRIBUTE_MISSPELLED", tag + " has no attribute " + name + times + ". Is it " + meant
          + "? Players ignore what they don't know.", source, u.line(), "RFC 8216 §4.2");
    }
    return new Finding(Severity.INFO, "ATTRIBUTE_UNKNOWN", tag + " has no attribute " + name + " in the specification" + times + "; "
        + (name.startsWith("REQ-") ? "players that don't know it must ignore the whole tag." : "players ignore it."), source,
        u.line(), name.startsWith("REQ-") ? "RFC 8216bis §6.3.1" : "RFC 8216 §6.3.1");
  }

  /** The attribute that this one could be, when it isn't there itself. Null when no name is similar. */
  private static String meant(String tag, AttributeList attributes, String name) {
    if (INTERSTITIAL.contains(name) || KNOWN.values().stream().anyMatch(m -> m.containsKey(name))) {
      return null;
    }
    Map<String, AttributeList.Value> there = attributes.asMap();
    boolean custom = name.startsWith("X-");
    if (custom && !DateRange.INTERSTITIAL_CLASS.equals(attributes.getOrNull("CLASS"))) {
      return null;
    }
    return (custom ? INTERSTITIAL : KNOWN.get(tag).keySet()).stream().filter(k -> !there.containsKey(k) && (custom ? similar(name.substring(2), k.substring(2)) : similar(name, k)))
        .sorted().findFirst().orElse(null);
  }

  /** One wrong, missing, additional or swapped letter, or two in a longer name. */
  static boolean similar(String a, String b) {
    int most = Math.min(a.length(), b.length()) > 5 ? 2 : 1;
    return Math.abs(a.length() - b.length()) <= most && distance(a, b) <= most;
  }

  private static int distance(String a, String b) {
    int[][] d = new int[a.length() + 1][b.length() + 1];
    for (int i = 0; i <= a.length(); i++) {
      for (int j = 0; j <= b.length(); j++) {
        if (i == 0 || j == 0) {
          d[i][j] = i + j;
          continue;
        }
        int same = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
        d[i][j] = Math.min(Math.min(d[i - 1][j], d[i][j - 1]) + 1, d[i - 1][j - 1] + same);
        if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
          d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
        }
      }
    }
    return d[a.length()][b.length()];
  }

  /** For tests: each tag with its attributes. */
  static Map<String, Set<String>> all() {
    return KNOWN.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().keySet()));
  }
}
