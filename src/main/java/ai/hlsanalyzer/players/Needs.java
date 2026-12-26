package ai.hlsanalyzer.players;

import ai.hlsanalyzer.players.Players.Refused;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.probe.SegmentReport;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * What a player has to know to play a stream.
 *
 * @param qualities one for each EXT-X-STREAM-INF, or the only media playlist
 * @param sound     the groups with sound that has playlists of its own, by GROUP-ID. The first track is the one that a player starts with.
 * @param subtitles those that viewers can choose
 * @param features  those without which something is missing
 */
record Needs(List<Quality> qualities, Map<String, List<Track>> sound, List<Track> subtitles, Set<Feature> features) {

  /** @param group the GROUP-ID of its sound, or null when all of the sound is in the same files */
  record Quality(Track media, String group) {}

  /**
   * One media playlist.
   *
   * @param packed   what its files are packed in, first what most of them are, or empty when nothing says it
   * @param codecs   those that CODECS names and those that were found, or empty when nobody knows them
   * @param ciphers  how its segments are encrypted. Each set has the keys for one segment, of which a player needs one.
   * @param version  the highest EXT-X-VERSION that a player reads on the way to the segments
   * @param features those without which it can't be played
   * @param usual    how long most segments are, in seconds, or 0 when unknown
   * @param refused  the kinds of files that a web page can't load for it
   * @param standard whether it is the default (DEFAULT=YES)
   */
  record Track(List<Packed> packed, Set<Codec> codecs, Set<Set<Cipher>> ciphers, int version, Set<Feature> features, double usual, Set<String> refused,
               boolean standard) {

    /** Sound in the files of the pictures. What it needs is part of what the quality needs. */
    static final Track INSIDE = new Track(List.of(), Set.of(), Set.of(), 0, Set.of(), 0, Set.of(), false);

    /** What most of the files are packed in, or null. */
    Packed mostly() {
      return packed.isEmpty() ? null : packed.get(0);
    }

    Track with(Feature f) {
      Set<Feature> all = EnumSet.of(f);
      all.addAll(features);
      return new Track(packed, codecs, ciphers, version, all, usual, refused, standard);
    }

    Track of(Rendition r, Set<String> refused) {
      return new Track(packed, codecs, ciphers, version, features, usual, refused, "YES".equals(r.attributes().getOrNull("DEFAULT")));
    }

    Track packed(List<Packed> packed) {
      return new Track(packed, codecs, ciphers, version, features, usual, refused, standard);
    }

    Track on(Set<String> refused) {
      return new Track(packed, codecs, ciphers, version, features, usual, refused, standard);
    }
  }

  /**
   * What the segments of one playlist need, whichever quality uses it.
   *
   * @param packed by the names of the files
   * @param map    whether there is an EXT-X-MAP
   * @param length how long most of them are, in seconds, or 0 when unknown
   */
  private record Files(List<Packed> packed, boolean map, Set<Set<Cipher>> ciphers, Set<Feature> features, double length) {}

  /**
   * What was found in some segments of a playlist. The name of a file and CODECS can be wrong, and a player gets what is in the file.
   *
   * @param webVtt whether there is a track of WebVTT in fMP4
   */
  private record Seen(Set<Packed> packed, Set<Codec> codecs, boolean emptySdtp, boolean webVtt) {

    static final Seen NOTHING = new Seen(Set.of(), Set.of(), false, false);

    /** @param segments or null */
    static Seen in(List<SegmentReport> segments) {
      if (segments == null) {
        return NOTHING;
      }
      Set<Packed> packed = new LinkedHashSet<>();
      Set<Codec> codecs = new LinkedHashSet<>();
      segments.forEach(s -> {
        packed.add(Packed.of(s));
        codecs.addAll(Codec.in(s));
      });
      packed.remove(null);
      return new Seen(packed, codecs, segments.stream().anyMatch(s -> s.container() != null && s.container().emptySdtp()),
          segments.stream().anyMatch(s -> "wvtt".equals(s.textFormat())));
    }

    /** Only the pictures, or only the sound, for somebody who plays nothing else of these files. */
    Seen only(boolean sound) {
      return new Seen(packed, new LinkedHashSet<>(codecs.stream().filter(c -> c.sound() == sound).toList()), emptySdtp, webVtt);
    }
  }

  /** Real playlists have less than ten codecs and kinds of keys. */
  private static final int MAX_KINDS = 20;
  /** Segments of the sound that differ less from those of the video end at almost the same time. */
  private static final double SAME_LENGTH = 0.5;
  private static final double TINY = 0.1;

  /**
   * @param top      the playlist that a player opens
   * @param media    the playlists by the address in the master playlist, null for one that isn't known
   * @param segments what is known about segments of the same playlists, null for nothing
   * @param refused  what a web page can't load
   */
  static Needs of(Playlist top, Function<URI, Playlist> media, Function<URI, List<SegmentReport>> segments, Refused refused) {
    Set<Feature> features = EnumSet.noneOf(Feature.class);
    Map<Playlist, Files> read = new IdentityHashMap<>(); // often many qualities have the same playlist
    around(top, features);
    if (!top.isMaster()) {
      captions(segments.apply(top.uri()), features);
      return new Needs(List.of(new Quality(track(top, top, List.of(), Seen.in(segments.apply(top.uri())), read).on(refused.of(null)), null)), Map.of(), List.of(),
          features);
    }
    if (!top.iFrameVariants().isEmpty()) {
      features.add(Feature.I_FRAMES);
    }
    boolean live = false;
    Map<URI, Playlist> known = new HashMap<>();
    List<URI> all = new ArrayList<>();
    top.variants().forEach(v -> all.add(v.resolvedUri()));
    top.renditions().forEach(r -> all.add(r.resolvedUri()));
    for (URI u : new LinkedHashSet<>(all)) {
      Playlist p = u == null ? null : media.apply(u);
      if (p != null) {
        known.put(u, p);
        around(p, features);
        captions(segments.apply(u), features);
        live |= p.isLive();
      }
    }
    Map<String, Set<Codec>> declaredSound = new HashMap<>(); // by group
    Set<String> declaredWebVtt = new HashSet<>();
    for (Variant v : top.variants()) {
      List<String> codecs = v.codecs();
      declaredSound.computeIfAbsent(group(v, "AUDIO"), g -> new LinkedHashSet<>()).addAll(codecs.stream().map(Codec::of).filter(c -> c != null && c.sound()).toList());
      if (codecs.stream().anyMatch(c -> c.startsWith("wvtt")) && codecs.stream().noneMatch(c -> c.startsWith("stpp"))) {
        declaredWebVtt.add(group(v, "SUBTITLES"));
      }
    }
    Map<String, List<Track>> sound = new LinkedHashMap<>();
    Set<String> withDefault = new HashSet<>();
    List<Track> subtitles = new ArrayList<>();
    for (Rendition r : top.renditions()) {
      String type = String.valueOf(r.type());
      Playlist p = r.resolvedUri() == null ? null : known.get(r.resolvedUri());
      Seen seen = r.resolvedUri() == null ? Seen.NOTHING : Seen.in(segments.apply(r.resolvedUri()));
      if (type.equals("CLOSED-CAPTIONS")) {
        features.add(Feature.CAPTIONS);
      } else if (type.equals("AUDIO") && r.groupId() != null && (r.resolvedUri() != null || !r.attributes().has("URI"))) {
        // One of several codecs can't be told apart here.
        Set<Codec> declared = declaredSound.getOrDefault(r.groupId(), Set.of());
        Track t = r.resolvedUri() == null ? Track.INSIDE : track(top, p, declared.size() == 1 ? declared : Set.of(), seen.only(true), read)
            .with(Feature.SOUND_APART).of(r, refused.of(r.resolvedUri()));
        List<Track> group = sound.computeIfAbsent(r.groupId(), g -> new ArrayList<>());
        group.add("YES".equals(r.attributes().getOrNull("DEFAULT")) && withDefault.add(r.groupId()) ? 0 : group.size(), t);
      } else if (type.equals("SUBTITLES") && r.resolvedUri() != null) {
        subtitles.add(track(top, p, List.of(), Seen.NOTHING, read).packed(text(p, seen, declaredWebVtt.contains(r.groupId()))).of(r, refused.of(r.resolvedUri())));
      }
    }
    sound.values().removeIf(tracks -> tracks.stream().allMatch(t -> t == Track.INSIDE));
    Set<String> inside = new HashSet<>(); // the groups with a track that is in the files of the pictures
    sound.forEach((group, tracks) -> {
      if (tracks.stream().anyMatch(t -> t == Track.INSIDE)) {
        inside.add(group);
      }
    });
    if (live && subtitles.size() > 1) {
      features.add(Feature.LIVE_SUBTITLES);
    }
    Map<String, Set<Double>> lengths = new HashMap<>(); // often thousands of qualities have the same group
    sound.forEach((group, tracks) -> lengths.put(group, new HashSet<>(tracks.stream().map(Track::usual).toList())));
    List<Quality> qualities = new ArrayList<>();
    for (Variant v : top.variants()) {
      String group = sound.containsKey(group(v, "AUDIO")) ? group(v, "AUDIO") : null;
      Seen seen = v.resolvedUri() == null ? Seen.NOTHING : Seen.in(segments.apply(v.resolvedUri()));
      List<Codec> declared = v.codecs().stream().map(Codec::of).filter(Objects::nonNull).toList();
      boolean pictures = declared.isEmpty() && seen.codecs().isEmpty() ? v.attributes().has("RESOLUTION")
          : declared.stream().anyMatch(c -> !c.sound()) || seen.codecs().stream().anyMatch(c -> !c.sound());
      // CODECS also lists the sound of the group. A variant without pictures can be that sound.
      if (pictures && group != null) {
        if (!inside.contains(group) || !seen.codecs().isEmpty() || declaredSound.get(group).size() != 1) {
          declared = declared.stream().filter(c -> !c.sound()).toList();
        }
        seen = inside.contains(group) ? seen : seen.only(false);
      }
      Track t = track(top, v.resolvedUri() == null ? null : known.get(v.resolvedUri()), declared, seen, read).on(refused.of(v.resolvedUri()));
      boolean cutInAnotherWay = pictures && group != null && t.usual() > 0 && lengths.get(group).stream().allMatch(l -> l > 0 && Math.abs(l - t.usual()) > SAME_LENGTH);
      qualities.add(new Quality(cutInAnotherWay ? t.with(Feature.OTHER_LENGTHS) : t, group));
    }
    return new Needs(qualities, sound, subtitles, features);
  }

  /** The group that a variant uses, or an empty text. */
  private static String group(Variant v, String attribute) {
    String group = v.attributes().getOrNull(attribute);
    return group == null ? "" : group;
  }

  /**
   * What subtitles are packed in.
   *
   * @param p      or null when it isn't known
   * @param webVtt whether CODECS says that they are WebVTT
   */
  private static List<Packed> text(Playlist p, Seen seen, boolean webVtt) {
    if (p == null || p.segments().isEmpty()) {
      return List.of();
    }
    Packed named = Packed.of(p.segments().get(0));
    Packed packed = seen.packed().isEmpty() ? named : seen.packed().iterator().next();
    // Without EXT-X-MAP it can only be text, whatever its name is.
    return List.of(packed != Packed.FMP4 ? Packed.WEBVTT : webVtt || seen.webVtt() ? Packed.WEBVTT_IN_FMP4 : packed);
  }

  private static void around(Playlist p, Set<Feature> features) {
    if (p.isLowLatency()) {
      features.add(Feature.LOW_LATENCY);
    }
    if (p.has("EXT-X-CONTENT-STEERING")) {
      features.add(Feature.STEERING);
    }
    if (p.has("EXT-X-START")) {
      features.add(Feature.START);
    }
    if (p.segments().stream().anyMatch(MediaSegment::gap)) {
      features.add(Feature.GAPS);
    }
    if (p.has("EXT-X-DATERANGE") && DateRange.of(p).stream().anyMatch(DateRange::isInterstitial)) {
      features.add(Feature.INTERSTITIALS);
    }
  }

  private static void captions(List<SegmentReport> segments, Set<Feature> features) {
    if (segments != null && segments.stream().anyMatch(s -> s.captions() != null && s.captions().present())) {
      features.add(Feature.CAPTIONS);
    }
  }

  /** @param p null when the playlist isn't known, so only the master playlist tells something about it */
  private static Track track(Playlist top, Playlist p, Collection<Codec> declared, Seen seen, Map<Playlist, Files> read) {
    Set<Codec> codecs = new LinkedHashSet<>(declared.stream().limit(MAX_KINDS).toList());
    // A player chooses by CODECS, and then it gets what is in the files.
    codecs.addAll(seen.codecs().stream().filter(found -> declared.stream().noneMatch(d -> Codec.same(d, found))).limit(MAX_KINDS).toList());
    if (p == null) {
      return new Track(List.of(), codecs, Set.of(), top.effectiveVersion(), EnumSet.noneOf(Feature.class), 0, Set.of(), false);
    }
    Files files = read.get(p);
    if (files == null) {
      files = files(top, p);
      read.put(p, files);
    }
    List<Packed> packed = files.packed();
    Set<Feature> features = EnumSet.noneOf(Feature.class);
    features.addAll(files.features());
    if (seen.emptySdtp()) {
      features.add(Feature.EMPTY_SDTP);
    }
    if (!seen.packed().isEmpty() && packed.size() < 2) {
      packed = List.copyOf(seen.packed());
      features.remove(Feature.TS_WITH_MAP);
      if (files.map() && packed.contains(Packed.TS)) {
        features.add(Feature.TS_WITH_MAP);
      }
      if (packed.size() > 1) {
        features.add(Feature.CONTAINER_CHANGES);
      }
    }
    if (codecs.isEmpty() && !packed.isEmpty() && packed.get(0).codec() != null) {
      codecs.add(packed.get(0).codec());
    }
    return new Track(packed, codecs, files.ciphers(), Math.max(top.effectiveVersion(), p.effectiveVersion()), features, files.length(), Set.of(), false);
  }

  private static Files files(Playlist top, Playlist p) {
    Set<Set<Cipher>> ciphers = new LinkedHashSet<>();
    Set<Feature> features = EnumSet.noneOf(Feature.class);
    Map<Packed, Integer> count = new LinkedHashMap<>();
    List<Double> lengths = new ArrayList<>();
    List<Key> before = null;
    boolean map = false;
    for (MediaSegment s : p.segments()) {
      if (s.gap()) {
        continue;
      }
      map |= s.map() != null;
      Packed packed = Packed.of(s);
      if (packed != null) {
        count.merge(packed, 1, Integer::sum);
      }
      if (packed == Packed.TS && s.map() != null) {
        features.add(Feature.TS_WITH_MAP);
      }
      if (s.byteRange() != null) {
        features.add(Feature.BYTE_RANGES);
      }
      if (s.discontinuity() && s != p.segments().get(0)) {
        features.add(Feature.DISCONTINUITY);
      }
      if (s.duration() != null && s.duration() > 0) {
        lengths.add(s.duration());
        if (s.duration() < TINY) {
          features.add(Feature.TINY_SEGMENTS);
        }
      }
      // Usually thousands of segments have the same keys.
      if (!s.keys().isEmpty() && ciphers.size() < MAX_KINDS && !s.keys().equals(before)) {
        before = s.keys();
        ciphers.add(Cipher.of(s.keys()));
      }
    }
    if (count.size() > 1) {
      features.add(Feature.CONTAINER_CHANGES);
    }
    if (uses(top) || uses(p)) {
      features.add(Feature.VARIABLES);
    }
    lengths.sort(null);
    return new Files(count.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).map(Map.Entry::getKey).toList(), map, ciphers, features,
        lengths.isEmpty() ? 0 : lengths.get(lengths.size() / 2));
  }

  /** Whether the playlist has variables in it, and not only defines them. */
  private static boolean uses(Playlist p) {
    return p.has("EXT-X-DEFINE") && p.lines().stream().anyMatch(l -> l.contains("{$"));
  }
}
