package ai.hlsanalyzer.players;

import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.probe.SegmentReport;
import java.net.URI;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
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
 * @param sound     the sound that has playlists of its own, by GROUP-ID
 * @param subtitles those that viewers can choose
 * @param features  those without which something is missing
 */
record Needs(List<Quality> qualities, Map<String, List<Track>> sound, List<Track> subtitles, Set<Feature> features) {

  /** @param group the GROUP-ID of its sound, or null when the sound is in the same files */
  record Quality(Track media, String group) {}

  /**
   * One media playlist.
   *
   * @param packed   what its files are packed in, first what most of them are, or empty when nothing says it
   * @param codecs   as far as they are known
   * @param ciphers  how its segments are encrypted. Each set has the keys for one segment, of which a player needs one.
   * @param version  the highest EXT-X-VERSION that a player reads on the way to the segments
   * @param features those without which it can't be played
   * @param usual    how long most segments are, in seconds, or 0 when unknown
   */
  record Track(List<Packed> packed, Set<Codec> codecs, Set<Set<Cipher>> ciphers, int version, Set<Feature> features, double usual) {

    /** What most of the files are packed in, or null. */
    Packed mostly() {
      return packed.isEmpty() ? null : packed.get(0);
    }

    Track with(Feature f) {
      Set<Feature> all = EnumSet.of(f);
      all.addAll(features);
      return new Track(packed, codecs, ciphers, version, all, usual);
    }
  }

  /**
   * What the segments of one playlist need, whichever quality uses it.
   *
   * @param length how long most of them are, in seconds, or 0 when unknown
   */
  private record Files(List<Packed> packed, Set<Set<Cipher>> ciphers, Set<Feature> features, double length) {}

  /** Real playlists have less than ten codecs and kinds of keys. */
  private static final int MAX_KINDS = 20;
  /** Segments of the sound that differ less from those of the video end at almost the same time. */
  private static final double SAME_LENGTH = 0.5;
  private static final double TINY = 0.1;

  /**
   * @param top      the playlist that a player opens
   * @param media    the playlists by the address in the master playlist, null for one that isn't known
   * @param segments what is known about segments of the same playlists, null for nothing
   */
  static Needs of(Playlist top, Function<URI, Playlist> media, Function<URI, List<SegmentReport>> segments) {
    Set<Feature> features = EnumSet.noneOf(Feature.class);
    Map<Playlist, Files> read = new IdentityHashMap<>(); // often many qualities have the same playlist
    around(top, features);
    if (!top.isMaster()) {
      captions(segments.apply(top.uri()), features);
      return new Needs(List.of(new Quality(track(top, top, List.of(), segments.apply(top.uri()), read), null)), Map.of(), List.of(), features);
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
    Map<String, List<Track>> sound = new LinkedHashMap<>();
    List<Track> subtitles = new ArrayList<>();
    for (Rendition r : top.renditions()) {
      String type = String.valueOf(r.type());
      Playlist p = r.resolvedUri() == null ? null : known.get(r.resolvedUri());
      if (type.equals("CLOSED-CAPTIONS")) {
        features.add(Feature.CAPTIONS);
      } else if (type.equals("AUDIO") && r.resolvedUri() != null && r.groupId() != null) {
        sound.computeIfAbsent(r.groupId(), g -> new ArrayList<>())
            .add(track(top, p, declaredSound(top, r.groupId()), segments.apply(r.resolvedUri()), read).with(Feature.SOUND_APART));
      } else if (type.equals("SUBTITLES") && r.resolvedUri() != null) {
        subtitles.add(track(top, p, List.of(), segments.apply(r.resolvedUri()), read));
      }
    }
    if (live && subtitles.size() > 1) {
      features.add(Feature.LIVE_SUBTITLES);
    }
    List<Quality> qualities = new ArrayList<>();
    for (Variant v : top.variants()) {
      String group = v.attributes().getOrNull("AUDIO");
      List<Track> tracks = sound.getOrDefault(group == null ? "" : group, List.of());
      List<Codec> declared = v.codecs().stream().map(Codec::of).filter(Objects::nonNull).toList();
      boolean pictures = declared.stream().anyMatch(c -> !c.sound());
      // CODECS also lists the sound of the group. A variant without pictures can be that sound.
      Track t = track(top, v.resolvedUri() == null ? null : known.get(v.resolvedUri()),
          tracks.isEmpty() || !pictures ? declared : declared.stream().filter(c -> !c.sound()).toList(),
          v.resolvedUri() == null ? null : segments.apply(v.resolvedUri()), read);
      if (pictures && !tracks.isEmpty() && t.usual() > 0 && tracks.stream().allMatch(s -> s.usual() > 0 && Math.abs(s.usual() - t.usual()) > SAME_LENGTH)) {
        qualities.add(new Quality(t.with(Feature.OTHER_LENGTHS), group));
      } else {
        qualities.add(new Quality(t, tracks.isEmpty() ? null : group));
      }
    }
    return new Needs(qualities, sound, subtitles, features);
  }

  /** The codec of a sound group, when the variants that use it all declare the same one. */
  private static List<Codec> declaredSound(Playlist top, String group) {
    Set<Codec> found = new LinkedHashSet<>();
    for (Variant v : top.variants()) {
      if (group.equals(v.attributes().getOrNull("AUDIO"))) {
        v.codecs().stream().map(Codec::of).filter(c -> c != null && c.sound()).forEach(found::add);
      }
    }
    return found.size() == 1 ? List.copyOf(found) : List.of();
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
  private static Track track(Playlist top, Playlist p, List<Codec> declared, List<SegmentReport> segments, Map<Playlist, Files> read) {
    Set<Codec> codecs = new LinkedHashSet<>(declared.subList(0, Math.min(MAX_KINDS, declared.size())));
    if (p == null) {
      return new Track(List.of(), codecs, Set.of(), top.effectiveVersion(), EnumSet.noneOf(Feature.class), 0);
    }
    Files files = read.get(p);
    if (files == null) {
      files = files(top, p);
      read.put(p, files);
    }
    Packed most = files.packed().isEmpty() ? null : files.packed().get(0);
    Set<Feature> features = files.features();
    if (segments != null) {
      if (segments.stream().anyMatch(s -> s.container() != null && s.container().emptySdtp())) {
        features = EnumSet.of(Feature.EMPTY_SDTP);
        features.addAll(files.features());
      }
      Set<Codec> found = new LinkedHashSet<>();
      for (SegmentReport s : segments) {
        if (s.probe() != null) {
          s.probe().streams().stream().map(Codec::of).filter(Objects::nonNull).forEach(found::add);
        }
        most = most != null || s.container() == null ? most : switch (s.container().format()) {
          case "mpegts" -> Packed.TS;
          case "fmp4" -> Packed.FMP4;
          default -> found.contains(Codec.AAC) ? Packed.AAC : found.contains(Codec.MP3) ? Packed.MP3 : null;
        };
      }
      // CODECS says more about a codec than ffprobe does, such as hev1, but can be missing.
      if (codecs.isEmpty()) {
        codecs.addAll(found);
      }
    }
    if (codecs.isEmpty()) {
      codecs.addAll(most == Packed.AAC ? Set.of(Codec.AAC) : most == Packed.MP3 ? Set.of(Codec.MP3) : most == Packed.AC3 ? Set.of(Codec.AC3)
          : most == Packed.EAC3 ? Set.of(Codec.EAC3) : Set.of());
    }
    return new Track(files.packed().isEmpty() && most != null ? List.of(most) : files.packed(), codecs, files.ciphers(),
        Math.max(top.effectiveVersion(), p.effectiveVersion()), features, files.length());
  }

  private static Files files(Playlist top, Playlist p) {
    Set<Set<Cipher>> ciphers = new LinkedHashSet<>();
    Set<Feature> features = EnumSet.noneOf(Feature.class);
    Map<Packed, Integer> count = new LinkedHashMap<>();
    List<Double> lengths = new ArrayList<>();
    List<Key> before = null;
    for (MediaSegment s : p.segments()) {
      if (s.gap()) {
        continue;
      }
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
    return new Files(count.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).map(Map.Entry::getKey).toList(), ciphers, features,
        lengths.isEmpty() ? 0 : lengths.get(lengths.size() / 2));
  }

  /** Whether the playlist has variables in it, and not only defines them. */
  private static boolean uses(Playlist p) {
    return p.has("EXT-X-DEFINE") && p.lines().stream().anyMatch(l -> l.contains("{$"));
  }
}
