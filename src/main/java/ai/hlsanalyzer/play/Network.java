package ai.hlsanalyzer.play;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A connection to simulate: how fast it is, and for how long. After the last span it begins again with the first one.
 *
 * @param latency seconds between a request and the first byte of the answer
 */
public record Network(String name, List<Span> spans, double latency) {

  /** @param kbps 0 when nothing gets through */
  public record Span(double seconds, double kbps) {}

  public static final int MAX_SPANS = 200;
  private static final double MAX_KBPS = 10_000_000;
  private static final double MAX_SECONDS = 3600;
  private static final double MAX_LATENCY = 10;
  private static final double DEFAULT_LATENCY = 0.05;

  /** Round numbers for what people often have, not measurements. */
  private static final Map<String, Network> KNOWN = new LinkedHashMap<>();

  static {
    known("3g", 0.3, 60, 1600);
    known("4g", 0.1, 60, 9000);
    known("wifi", 0.02, 60, 30_000);
    // In and out of reach of the next mast, with a short tunnel.
    known("train", 0.1, 12, 9000, 8, 3000, 8, 1200, 6, 400, 8, 0, 6, 1500, 12, 6000);
    known("elevator", 0.05, 40, 10_000, 25, 0, 55, 10_000);
  }

  private static void known(String name, double latency, double... spans) {
    List<Span> all = new ArrayList<>();
    for (int i = 0; i < spans.length; i += 2) {
      all.add(new Span(spans[i], spans[i + 1]));
    }
    KNOWN.put(name, new Network(name, List.copyOf(all), latency));
  }

  public static List<Network> known() {
    return List.copyOf(KNOWN.values());
  }

  public Network {
    if (spans.isEmpty() || spans.size() > MAX_SPANS) {
      throw new IllegalArgumentException("a connection needs 1 to " + MAX_SPANS + " spans");
    }
    for (Span s : spans) {
      if (!(s.seconds() >= 0.1 && s.seconds() <= MAX_SECONDS) || !(s.kbps() >= 0 && s.kbps() <= MAX_KBPS)) {
        throw new IllegalArgumentException("a span has 0.1 to 3600 seconds and at most 10 Gbps");
      }
    }
    if (!(latency >= 0 && latency <= MAX_LATENCY)) {
      throw new IllegalArgumentException("the latency is at most 10 seconds");
    }
    spans = List.copyOf(spans);
  }

  /** Whether the speed never changes. */
  public boolean steady() {
    return spans.stream().allMatch(s -> s.kbps() == spans.get(0).kbps());
  }

  private static final Pattern SPEED = Pattern.compile("(\\d{1,8}(?:\\.\\d{1,3})?)\\s*(kbps|mbps|gbps)?");
  private static final Pattern TIME = Pattern.compile("(\\d{1,5}(?:\\.\\d{1,3})?)\\s*(ms|s)?");

  /**
   * Reads {@code train}, {@code 5mbps}, {@code 5mbps/100ms} or {@code 5mbps*30s+0*10s+800kbps*20s/100ms}.
   *
   * @throws IllegalArgumentException saying what is wrong
   */
  public static Network parse(String text) {
    String t = text.strip().toLowerCase(Locale.ROOT);
    Network known = KNOWN.get(t);
    if (known != null) {
      return known;
    }
    int slash = t.indexOf('/');
    Double latency = slash < 0 ? (Double) DEFAULT_LATENCY : seconds(t.substring(slash + 1), "ms");
    List<Span> spans = new ArrayList<>();
    for (String part : (slash < 0 ? t : t.substring(0, slash)).split("\\+", -1)) {
      int star = part.indexOf('*');
      Double kbps = kbps(star < 0 ? part : part.substring(0, star));
      Double seconds = star < 0 ? (Double) 60.0 : seconds(part.substring(star + 1), "s");
      if (kbps == null || seconds == null) {
        latency = null;
        break;
      }
      spans.add(new Span(seconds, kbps));
    }
    if (latency == null) {
      throw new IllegalArgumentException("'" + (text.length() > 60 ? text.substring(0, 60) + "…" : text) + "' is not a connection. Examples: "
          + String.join(", ", KNOWN.keySet()) + ", 5mbps, 5mbps/100ms, 5mbps*30s+0*10s");
    }
    return new Network(t, spans, latency);
  }

  private static Double kbps(String s) {
    Matcher m = SPEED.matcher(s.strip());
    if (!m.matches()) {
      return null;
    }
    double value = Double.parseDouble(m.group(1));
    if (m.group(2) == null) {
      return value == 0 ? (Double) 0.0 : null; // "5" could be anything
    }
    return value * switch (m.group(2)) {
      case "gbps" -> 1_000_000;
      case "mbps" -> 1000;
      default -> 1;
    };
  }

  private static Double seconds(String s, String unit) {
    Matcher m = TIME.matcher(s.strip());
    if (!m.matches()) {
      return null;
    }
    return Double.parseDouble(m.group(1)) / ((m.group(2) == null ? unit : m.group(2)).equals("ms") ? 1000 : 1);
  }
}
