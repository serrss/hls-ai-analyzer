package ai.hlsanalyzer.playlist;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** The variables of one playlist (EXT-X-DEFINE, RFC 8216bis §4.3) while it is being parsed. */
final class Variables {

  private static final Pattern REFERENCE = Pattern.compile("\\{\\$([A-Za-z0-9_\\-]+)}");
  /** A short reference can stand for a long value, so a small playlist could ask for gigabytes of text. */
  private static final long MAX_ADDED_CHARS = 8_000_000;

  private final URI uri;
  /** Variables of the master playlist, or null when the playlist was read on its own. */
  private final Map<String, String> imported;
  private final Map<String, String> values = new HashMap<>();
  private final Map<String, Integer> unavailable = new LinkedHashMap<>();
  private final Map<Integer, String> problems = new LinkedHashMap<>();
  private final Map<String, List<Integer>> undefined = new LinkedHashMap<>();
  private final Set<Integer> unresolvedLines = new HashSet<>();
  private long added;

  Variables(URI uri, Map<String, String> imported) {
    this.uri = uri;
    this.imported = imported;
  }

  /** Reads one EXT-X-DEFINE tag. */
  void define(AttributeList a, int line) {
    long kinds = Stream.of("NAME", "IMPORT", "QUERYPARAM").filter(a::has).count();
    if (kinds != 1) {
      problems.put(line, "EXT-X-DEFINE has " + (kinds == 0 ? "none" : "more than one") + " of NAME, IMPORT and QUERYPARAM.");
    }
    String name = a.getOrNull("NAME");
    if (name != null) {
      values.putIfAbsent(name, a.get("VALUE").orElse(""));
      if (!a.has("VALUE")) {
        problems.put(line, "EXT-X-DEFINE gives the variable " + name + " no VALUE.");
      }
      return;
    }
    name = a.getOrNull("IMPORT");
    if (name != null) {
      if (imported == null) {
        unavailable.putIfAbsent(name, line);
      } else if (imported.containsKey(name)) {
        values.putIfAbsent(name, imported.get(name));
      } else {
        unavailable.putIfAbsent(name, line);
        problems.put(line, "EXT-X-DEFINE imports the variable " + name + ", which the master playlist doesn't define.");
      }
      return;
    }
    name = a.getOrNull("QUERYPARAM");
    if (name != null) {
      String value = queryParameter(name);
      if (value != null) {
        values.putIfAbsent(name, value);
        return;
      }
      unavailable.putIfAbsent(name, line);
      if (uri != null && !"file".equalsIgnoreCase(uri.getScheme())) {
        problems.put(line, "EXT-X-DEFINE takes the variable " + name + " from the playlist's URL, which has no query "
            + "parameter with that name and a value.");
      }
    }
  }

  private String queryParameter(String name) {
    String query = uri == null ? null : uri.getRawQuery();
    if (query == null) {
      return null;
    }
    for (String pair : query.split("&")) {
      int eq = pair.indexOf('=');
      if (eq > 0 && eq < pair.length() - 1 && pair.substring(0, eq).equals(name)) {
        // URLDecoder is for forms, where + is a space. In a URL it is a plus sign.
        return URLDecoder.decode(pair.substring(eq + 1).replace("+", "%2B"), StandardCharsets.UTF_8);
      }
    }
    return null;
  }

  /** {@code text} with the variables defined so far filled in. Their values are not searched again. */
  String substitute(String text, int line) {
    if (!text.contains("{$")) {
      return text;
    }
    Matcher m = REFERENCE.matcher(text);
    StringBuilder out = new StringBuilder();
    int done = 0;
    while (m.find()) {
      String name = m.group(1);
      String value = values.get(name);
      if (value == null && !unavailable.containsKey(name)) {
        undefined.computeIfAbsent(name, k -> new ArrayList<>()).add(line);
      }
      if (value == null || added + value.length() > MAX_ADDED_CHARS) {
        unresolvedLines.add(line);
        value = m.group();
      }
      added += value.length();
      out.append(text, done, m.start()).append(value);
      done = m.end();
    }
    return out.append(text, done, text.length()).toString();
  }

  Map<String, String> values() {
    return Map.copyOf(values);
  }

  /** Variables that exist but whose value this analysis can't know, with the line that declares them. */
  Map<String, Integer> unavailable() {
    return unavailable;
  }

  /** Faulty definitions by line. */
  Map<Integer, String> problems() {
    return problems;
  }

  /** Variables without any definition before them, with the lines that use them. */
  Map<String, List<Integer>> undefined() {
    return undefined;
  }

  /** Lines that still contain a reference. */
  Set<Integer> unresolvedLines() {
    return unresolvedLines;
  }
}
