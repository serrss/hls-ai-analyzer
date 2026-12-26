package ai.hlsanalyzer.players;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** What the documentation of one player says. What isn't named here isn't in it. */
final class Docs {

  enum Level {
    YES,
    /** It depends on the device, or the documentation doesn't say. */
    MAYBE,
    NO
  }

  /**
   * What the documentation says about one thing that the stream has.
   *
   * @param year the first model year that knows it, or 0 when there are no model years
   * @param what the thing
   * @param why  the reason for another level than YES, as a sentence without its period
   */
  record Answer(Level level, int year, String what, String why) {}

  /** A version of the system of a TV. */
  record Release(String version, int year) {}

  final String id;
  final String name;
  /** The newest version that this is about, or the range of versions, or null when the documentation has none. */
  final String version;
  final List<String> sources;
  /** Runs in a page, where the browser asks each server for its permission (CORS). */
  final boolean web;
  private final List<Release> releases = new ArrayList<>();
  private final Map<Packed, Map<Codec, Answer>> codecs = new EnumMap<>(Packed.class);
  private final Map<Packed, Map<Cipher, Answer>> ciphers = new EnumMap<>(Packed.class);
  private final Map<Feature, Answer> features = new EnumMap<>(Feature.class);
  private final Map<Packed, Answer> containers = new EnumMap<>(Packed.class);
  private final Map<Packed, Answer> subtitles = new EnumMap<>(Packed.class);
  private final TreeMap<Integer, Integer> versions = new TreeMap<>();
  /** What the app has to do, by the feature or the container that it is for. */
  final Map<Object, String> steps = new LinkedHashMap<>();

  Docs(String id, String name, String version, boolean web, String... sources) {
    this.id = id;
    this.name = name;
    this.version = version;
    this.web = web;
    this.sources = List.of(sources);
  }

  // ---------------------------------------------------------------- to fill it in

  Docs release(String number, int year) {
    releases.add(new Release(number, year));
    return this;
  }

  /** Up to this EXT-X-VERSION, from this model year. */
  Docs versions(int highest, int year) {
    versions.put(highest, year);
    return this;
  }

  Docs plays(Packed p, Codec... all) {
    return plays(0, p, all);
  }

  Docs plays(int year, Packed p, Codec... all) {
    for (Codec c : all) {
      codecs(p).put(c, new Answer(Level.YES, year, c.label(), null));
    }
    return this;
  }

  /** @param on what it depends on, such as "the browser" */
  Docs depends(String on, Packed p, Codec... all) {
    return says(Level.MAYBE, "depends on " + on, p, all);
  }

  /** @param why the end of a sentence that begins with the codec */
  Docs says(Level level, String why, Packed p, Codec... all) {
    for (Codec c : all) {
      codecs(p).put(c, new Answer(level, 0, c.label(), c.label() + " " + why));
    }
    return this;
  }

  Docs never(Packed p, Codec... all) {
    for (Codec c : all) {
      codecs(p).put(c, new Answer(Level.NO, 0, c.label(), in(p, c) + " isn't supported"));
    }
    return this;
  }

  private static String in(Packed p, Codec c) {
    return p == Packed.TS || p == Packed.FMP4 ? c.label() + " in " + p.label() : p.label();
  }

  Docs opens(int year, Set<Packed> in, Cipher... all) {
    for (Packed p : in) {
      for (Cipher c : all) {
        ciphers(p).put(c, new Answer(Level.YES, year, c.label(), null));
      }
    }
    return this;
  }

  Docs opens(Level level, String why, Set<Packed> in, Cipher... all) {
    for (Packed p : in) {
      for (Cipher c : all) {
        ciphers(p).put(c, new Answer(level, 0, c.label(), c.label() + " " + why));
      }
    }
    return this;
  }

  Docs neverOpens(Set<Packed> in, Cipher... all) {
    if (in.size() == Packed.values().length) {
      return opens(Level.NO, "isn't supported", in, all);
    }
    for (Packed p : in) {
      opens(Level.NO, "in " + p.label() + " isn't supported", Set.of(p), all);
    }
    return this;
  }

  /** From this model year, or 0 for all of them. */
  Docs container(Packed p, int year) {
    containers.put(p, new Answer(Level.YES, year, p.label(), null));
    return this;
  }

  /** @param p WEBVTT for files of text, FMP4 for IMSC in fMP4 */
  Docs shows(int year, Packed... all) {
    for (Packed p : all) {
      subtitles.put(p, new Answer(Level.YES, year, text(p), null));
    }
    return this;
  }

  Docs knows(Feature... all) {
    return knows(0, all);
  }

  Docs knows(int year, Feature... all) {
    for (Feature f : all) {
      features.put(f, new Answer(Level.YES, year, f.label(), null));
    }
    return this;
  }

  /** The documentation says that it isn't supported. */
  Docs lacks(Feature... all) {
    for (Feature f : all) {
      features.put(f, new Answer(Level.NO, 0, f.label(), f.label() + " isn't supported"));
    }
    return this;
  }

  Docs says(Level level, int year, Feature f, String why) {
    features.put(f, new Answer(level, year, f.label(), why));
    return this;
  }

  Docs step(Object when, String what) {
    steps.put(when, what);
    return this;
  }

  private Map<Codec, Answer> codecs(Packed p) {
    return codecs.computeIfAbsent(p, x -> new HashMap<>());
  }

  /** In the order in which a player that knows several of them chooses. */
  private Map<Cipher, Answer> ciphers(Packed p) {
    return ciphers.computeIfAbsent(p, x -> new LinkedHashMap<>());
  }

  // ---------------------------------------------------------------- to ask

  boolean tv() {
    return !releases.isEmpty();
  }

  int oldest() {
    return releases.get(0).year();
  }

  int newest() {
    return tv() ? releases.get(releases.size() - 1).year() : 0;
  }

  /** The first version of a model year or a later one, such as "Tizen 5.0 (2019)". */
  Release release(int year) {
    return releases.stream().filter(r -> r.year() >= year).findFirst().orElse(releases.get(releases.size() - 1));
  }

  /** @param p null when nobody knows what it is packed in, so it can be what suits the player */
  Answer codec(Packed p, Codec c) {
    Answer best = null;
    for (Packed each : p == null ? Packed.values() : new Packed[] {p}) {
      Answer a = codecs.getOrDefault(each, Map.of()).get(c);
      best = a != null && (best == null || a.level().compareTo(best.level()) < 0) ? a : best;
    }
    return best != null ? best : unknown(p == null || p == Packed.FMP4 ? c.label() : in(p, c));
  }

  /** The easiest of the keys for a segment. */
  Answer cipher(Packed p, Set<Cipher> keys) {
    Map<Cipher, Answer> known = ciphers.getOrDefault(p == null ? Packed.FMP4 : p, Map.of());
    if (web && keys.contains(Cipher.WIDEVINE) && keys.contains(Cipher.FAIRPLAY) && known.containsKey(Cipher.WIDEVINE)
        && known.get(Cipher.WIDEVINE).level() == Level.MAYBE) {
      return new Answer(Level.YES, 0, "DRM", null); // each browser has one of the two
    }
    Answer best = null;
    for (Map.Entry<Cipher, Answer> e : known.entrySet()) {
      if (keys.contains(e.getKey()) && (best == null || e.getValue().level().compareTo(best.level()) < 0)) {
        best = e.getValue();
      }
    }
    if (best == null) {
      return unknown(String.join(" or ", keys.stream().map(Cipher::label).toList()) + (p == null ? "" : " in " + p.label()));
    }
    return best.level() != Level.NO || keys.size() == 1 ? best
        : new Answer(Level.NO, 0, best.what(), "none of the key systems is supported (" + String.join(", ", keys.stream().map(Cipher::label).toList()) + ")");
  }

  Answer container(Packed p) {
    return containers.getOrDefault(p, new Answer(Level.YES, 0, p.label(), null));
  }

  Answer subtitles(Packed p) {
    Packed kind = p == Packed.FMP4 ? p : Packed.WEBVTT;
    return subtitles.getOrDefault(kind, unknown(text(kind)));
  }

  private static String text(Packed p) {
    return p == Packed.FMP4 ? "IMSC (TTML in fMP4)" : "WebVTT";
  }

  Answer feature(Feature f) {
    Answer a = features.get(f);
    return a != null ? a : f.usual() ? new Answer(Level.YES, 0, f.label(), null) : unknown(f.label());
  }

  /** The standard says that a player must not play a stream with a version that it doesn't know. */
  Answer version(int declared, boolean lowLatency) {
    String what = "HLS version " + declared;
    if (versions.isEmpty()) {
      return new Answer(Level.YES, 0, what, null);
    }
    Map.Entry<Integer, Integer> e = versions.ceilingEntry(declared);
    Answer parts = features.get(Feature.LOW_LATENCY);
    // TVs that know the tags for low latency also know the version that these need.
    return e != null ? new Answer(Level.YES, lowLatency && parts != null ? Math.min(parts.year(), e.getValue()) : e.getValue(), what, null)
        : new Answer(Level.NO, 0, what, what + " isn't supported, only versions up to " + versions.lastKey());
  }

  private static Answer unknown(String what) {
    return new Answer(Level.MAYBE, 0, what, null);
  }
}
