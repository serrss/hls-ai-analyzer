package ai.hlsanalyzer.playlist;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * An RFC 8216 §4.2 attribute list: {@code NAME=VALUE,NAME="quoted value",...}.
 *
 * <p>Parsing is lenient: it never throws. Problems (malformed pairs, duplicate names,
 * unterminated quotes) are collected in {@link #problems()} so the validator can report them.
 */
public final class AttributeList {

  private static final Pattern NAME = Pattern.compile("[A-Z0-9-]+");
  private static final Pattern DECIMAL_INTEGER = Pattern.compile("\\d{1,20}");
  private static final Pattern RESOLUTION = Pattern.compile("(\\d+)x(\\d+)");
  private static final Pattern HEX = Pattern.compile("0[xX][0-9a-fA-F]+");
  private static final Pattern DECIMAL_FLOAT = Pattern.compile("\\d{1,20}(\\.\\d{1,20})?");

  /** Enough to fix a tag by hand; a hostile line could have a million. */
  private static final int MAX_PROBLEMS = 20;

  /** A single attribute value and whether it was written as a quoted-string. */
  public record Value(String raw, boolean quoted) {}

  private final Map<String, Value> values;
  private final List<String> problems;

  private AttributeList(Map<String, Value> values, List<String> problems) {
    this.values = Collections.unmodifiableMap(values);
    this.problems = Collections.unmodifiableList(problems);
  }

  public static AttributeList empty() {
    return new AttributeList(new LinkedHashMap<>(), new ArrayList<>());
  }

  public static AttributeList parse(String text) {
    Map<String, Value> values = new LinkedHashMap<>();
    List<String> problems = new ArrayList<>();
    if (text == null || text.isBlank()) {
      return new AttributeList(values, problems);
    }
    int i = 0;
    int n = text.length();
    int eq = -1;
    while (i < n) {
      while (i < n && text.charAt(i) == ' ') {
        i++; // tolerate stray spaces between pairs; strictly they are not allowed
      }
      if (eq < i) { // only look again once the last one is used up, or a line of commas takes forever
        eq = text.indexOf('=', i);
        eq = eq < 0 ? n : eq;
      }
      int comma = text.indexOf(',', i);
      if (eq == n || (comma >= 0 && comma < eq)) {
        int end = comma < 0 ? n : comma;
        String junk = Text.trim(text.substring(i, end));
        if (!junk.isEmpty()) {
          problems.add("attribute without a value: '" + junk + "'");
        }
        i = end + 1;
        continue;
      }
      String name = Text.trim(text.substring(i, eq));
      if (!NAME.matcher(name).matches()) {
        problems.add("invalid attribute name '" + name + "' (only A-Z, 0-9 and '-' are allowed)");
      }
      i = eq + 1;
      String raw;
      boolean quoted = false;
      if (i < n && text.charAt(i) == '"') {
        int close = text.indexOf('"', i + 1);
        if (close < 0) {
          problems.add("unterminated quoted-string for attribute " + name);
          raw = text.substring(i + 1);
          i = n;
        } else {
          raw = text.substring(i + 1, close);
          quoted = true;
          i = close + 1;
          if (i < n && text.charAt(i) != ',') {
            int next = text.indexOf(',', i);
            problems.add("unexpected characters after quoted value of " + name);
            i = next < 0 ? n : next;
          }
        }
      } else {
        int end = text.indexOf(',', i);
        if (end < 0) {
          end = n;
        }
        raw = text.substring(i, end);
        i = end;
      }
      if (values.containsKey(name)) {
        problems.add("attribute " + name + " appears more than once");
      } else {
        values.put(name, new Value(raw, quoted));
      }
      if (i < n && text.charAt(i) == ',') {
        i++;
      }
    }
    if (problems.size() > MAX_PROBLEMS) {
      int more = problems.size() - MAX_PROBLEMS;
      problems = new ArrayList<>(problems.subList(0, MAX_PROBLEMS));
      problems.add(more + " more problem(s) like these");
    }
    return new AttributeList(values, problems);
  }

  public boolean has(String name) {
    return values.containsKey(name);
  }

  public Optional<String> get(String name) {
    Value v = values.get(name);
    return v == null ? Optional.empty() : Optional.of(v.raw());
  }

  public String getOrNull(String name) {
    return get(name).orElse(null);
  }

  public Optional<Value> value(String name) {
    return Optional.ofNullable(values.get(name));
  }

  /** True when the attribute is present and was written as a quoted-string. */
  public boolean isQuoted(String name) {
    Value v = values.get(name);
    return v != null && v.quoted();
  }

  /** Parses a decimal-integer attribute; empty when absent or malformed. */
  public Optional<Long> integer(String name) {
    return get(name).filter(s -> DECIMAL_INTEGER.matcher(s).matches()).map(s -> {
      try {
        return Long.parseLong(s);
      } catch (NumberFormatException e) {
        return null;
      }
    });
  }

  /**
   * Parses a decimal-floating-point attribute (RFC 8216 §4.2: digits with an optional fraction).
   * Empty when absent or malformed; Java-only syntax such as NaN, Infinity, -1, 1e3 or 1.0f is
   * rejected rather than silently accepted.
   */
  public Optional<Double> decimal(String name) {
    return get(name).filter(s -> DECIMAL_FLOAT.matcher(s).matches()).flatMap(s -> {
      try {
        return Optional.of(Double.parseDouble(s));
      } catch (NumberFormatException e) {
        return Optional.empty();
      }
    });
  }

  /** Parses a decimal-resolution ({@code 1280x720}) into {width, height}. */
  public Optional<int[]> resolution(String name) {
    return get(name).map(RESOLUTION::matcher).filter(m -> m.matches()).map(m -> {
      try {
        return new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
      } catch (NumberFormatException e) {
        return null;
      }
    });
  }

  public static boolean isDecimalInteger(String s) {
    return s != null && DECIMAL_INTEGER.matcher(s).matches();
  }

  public static boolean isHexSequence(String s) {
    return s != null && HEX.matcher(s).matches();
  }

  public static boolean isResolution(String s) {
    return s != null && RESOLUTION.matcher(s).matches();
  }

  public Map<String, Value> asMap() {
    return values;
  }

  public List<String> problems() {
    return problems;
  }

  @Override
  public String toString() {
    return values.toString();
  }
}
