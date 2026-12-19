package ai.hlsanalyzer.validate;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.playlist.Variant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** EXT-X-CONTENT-STEERING and the pathways (CDNs) of a master playlist: RFC 8216bis §4.4.6.6 and §7. */
public final class SteeringRules {

  public static final String TAG = "EXT-X-CONTENT-STEERING";
  public static final String REFERENCE = "RFC 8216bis §7";
  /** The pathway of variants that don't name one. */
  private static final String DEFAULT = ".";
  private static final String TAG_REFERENCE = "RFC 8216bis §4.4.6.6";

  private SteeringRules() {}

  /** The variants of each pathway. */
  public static Map<String, List<Variant>> pathways(Playlist master) {
    return master.variants().stream().collect(Collectors.groupingBy(v -> v.attributes().get("PATHWAY-ID").orElse(DEFAULT),
        LinkedHashMap::new, Collectors.toList()));
  }

  /** The same rule as for other identifiers in a steering manifest. */
  public static boolean isPathwayId(String id) {
    return id != null && id.matches("[A-Za-z0-9._-]+");
  }

  static List<Finding> check(Playlist p) {
    List<Finding> out = new ArrayList<>();
    String source = p.uri() == null ? "(input)" : p.uri().toString();
    List<Tag> tags = p.tags(TAG);
    Map<String, List<Variant>> pathways = pathways(p);
    if (tags.size() > 1) {
      out.add(new Finding(Severity.ERROR, "STEERING_INVALID", TAG + " must not appear more than once.", source,
          tags.get(1).line(), TAG_REFERENCE));
    }
    if (!tags.isEmpty()) {
      checkTag(p, tags.get(0), pathways, source, out);
    }
    if (pathways.size() > 1) {
      comparePathways(pathways, source, out);
    }
    return out;
  }

  private static void checkTag(Playlist p, Tag tag, Map<String, List<Variant>> pathways, String source, List<Finding> out) {
    AttributeList a = tag.attributes();
    String uri = a.getOrNull("SERVER-URI");
    if (uri == null || uri.isBlank()) {
      out.add(new Finding(Severity.ERROR, "STEERING_INVALID", TAG + " requires SERVER-URI.", source, tag.line(),
          TAG_REFERENCE));
    } else if (!uri.contains("{$") && Uris.resolve(p.uri(), uri) == null) {
      out.add(new Finding(Severity.ERROR, "STEERING_INVALID", "SERVER-URI is not a valid URI.", source, tag.line(),
          TAG_REFERENCE));
    }
    String first = a.getOrNull("PATHWAY-ID");
    if (first != null && !first.contains("{$") && !pathways.containsKey(first)) {
      out.add(new Finding(Severity.ERROR, "STEERING_PATHWAY_UNKNOWN", "PATHWAY-ID is \"" + shorten(first) + "\", but no "
          + "variant belongs to that pathway. The variants are in " + quoted(pathways.keySet()) + ".", source, tag.line(),
          TAG_REFERENCE));
    }
    if (pathways.size() == 1) {
      out.add(new Finding(Severity.INFO, "STEERING_ONE_PATHWAY", "All variants are in the same pathway, "
          + quoted(pathways.keySet()) + ". Unless the steering manifest adds others, there is nothing to switch to.", source,
          tag.line(), REFERENCE));
    }
  }

  /** When a CDN fails, players continue on another one. They can only keep the quality if it has the same variants. */
  private static void comparePathways(Map<String, List<Variant>> pathways, String source, List<Finding> out) {
    Map.Entry<String, List<Variant>> most = pathways.entrySet().stream()
        .max((a, b) -> Integer.compare(ladder(a.getValue()).size(), ladder(b.getValue()).size())).orElseThrow();
    Set<String> expected = ladder(most.getValue());
    pathways.forEach((id, variants) -> {
      Set<String> missing = new LinkedHashSet<>(expected);
      missing.removeAll(ladder(variants));
      if (!missing.isEmpty()) {
        out.add(new Finding(Severity.WARNING, "STEERING_PATHWAYS_DIFFER", "The pathway \"" + shorten(id) + "\" lacks "
            + missing.size() + " of the " + expected.size() + " variants of \"" + shorten(most.getKey()) + "\" ("
            + missing.stream().limit(3).collect(Collectors.joining(", ")) + (missing.size() > 3 ? ", …" : "")
            + "). Players that are moved there change the quality.", source, variants.get(0).line(), REFERENCE));
      }
    });
  }

  /** What viewers see. The bandwidth may differ a little from CDN to CDN. */
  private static Set<String> ladder(List<Variant> variants) {
    return variants.stream().map(v -> {
      int[] r = v.resolution();
      String codecs = v.codecs().stream().map(c -> c.split("\\.", 2)[0]).sorted().collect(Collectors.joining("+"));
      return (r == null ? "audio or unknown size" : r[0] + "x" + r[1])
          + v.attributes().get("FRAME-RATE").map(f -> " " + shorten(rate(f)) + " fps").orElse("")
          + (codecs.isEmpty() ? "" : " " + shorten(codecs))
          + v.attributes().get("VIDEO-RANGE").filter(f -> !f.equals("SDR")).map(f -> " " + shorten(f)).orElse("");
    }).collect(Collectors.toCollection(LinkedHashSet::new));
  }

  /** 25.000 is the same as 25. */
  private static String rate(String text) {
    return text.matches("\\d{1,9}\\.\\d{1,9}") ? text.replaceAll("\\.?0+$", "") : text;
  }

  public static String quoted(Iterable<String> ids) {
    List<String> out = new ArrayList<>();
    for (String id : ids) {
      if (out.size() == 5) {
        out.add("…");
        break;
      }
      out.add("\"" + shorten(id) + "\"");
    }
    return String.join(", ", out);
  }

  public static String shorten(String s) {
    return s.length() <= 60 ? s : s.substring(0, 57) + "...";
  }
}
