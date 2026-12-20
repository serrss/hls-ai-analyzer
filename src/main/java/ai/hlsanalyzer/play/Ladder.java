package ai.hlsanalyzer.play;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Variant;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The qualities among which a player chooses, with the size of every segment.
 *
 * @param qualities from the lowest bandwidth to the highest
 * @param first     the one that the master playlist lists first, where players start
 * @param unknown   segments whose size has to be asked for
 * @param estimated how many segments got their size from the declared bandwidth, because nothing better is known
 * @param cut       whether the stream is longer than what is looked at
 * @param live      whether more segments are still to come
 */
public record Ladder(List<Quality> qualities, int first, List<MediaSegment> unknown, int estimated, boolean cut, boolean live) {

  /** @param kbps the declared BANDWIDTH, or what its largest segment needs when there is no master playlist */
  public record Quality(String name, double kbps, List<Piece> pieces) {

    public double seconds() {
      return pieces.isEmpty() ? 0 : pieces.get(pieces.size() - 1).end();
    }
  }

  /**
   * One segment, with the sound that belongs to it when that is in another playlist.
   *
   * @param at when it begins, in seconds after the first one
   */
  public record Piece(double at, double seconds, double bytes) {

    public double end() {
      return at + seconds;
    }
  }

  /** Longer than any buffer, and short enough to ask for the size of each segment. */
  public static final double MAX_SECONDS = 180;
  static final int MAX_SEGMENTS = 100;
  /** Nobody sees or hears a shorter segment. */
  private static final double MIN_SECONDS = 0.001;
  private static final long SOUND = 128_000;

  /**
   * @param top   the master playlist, or the only media playlist
   * @param media the media playlists by the address in the master playlist, null for one that couldn't be loaded
   * @param sizes bytes of a segment without EXT-X-BYTERANGE, or null when unknown
   */
  public static Ladder of(Playlist top, Function<URI, Playlist> media, Function<URI, Long> sizes) {
    Builder b = new Builder(sizes);
    if (!top.isMaster()) {
      List<Piece> pieces = b.pieces(top, SOUND);
      double most = pieces.stream().mapToDouble(p -> p.bytes() * 8 / 1000 / p.seconds()).max().orElse(0);
      return b.ladder(pieces.isEmpty() ? List.of() : List.of(new Quality("the only quality", most, pieces)), 0);
    }
    List<Variant> variants = choice(top);
    long lowest = variants.stream().mapToLong(Variant::bandwidth).min().orElse(0);
    Map<String, List<Piece>> sounds = new LinkedHashMap<>();
    List<Quality> all = new ArrayList<>();
    for (Variant v : variants) {
      Playlist p = v.resolvedUri() == null ? null : media.apply(v.resolvedUri());
      if (p == null || !p.isMedia()) {
        continue;
      }
      long declared = v.averageBandwidth() != null && v.averageBandwidth() > 0 ? v.averageBandwidth() : v.bandwidth();
      Playlist sound = sound(top, v, media);
      List<Piece> heard = sound == null ? List.of()
          : sounds.computeIfAbsent(v.attributes().getOrNull("AUDIO"), k -> b.pieces(sound, Math.min(SOUND, lowest / 2)));
      // The bandwidth of a variant includes its sound.
      List<Piece> pieces = together(b.pieces(p, Math.max(declared / 4, declared - bitrate(heard))), heard);
      if (!pieces.isEmpty()) {
        all.add(new Quality(name(v), v.bandwidth() / 1000.0, pieces));
      }
    }
    if (all.isEmpty()) {
      return b.ladder(List.of(), 0);
    }
    for (int i = 0; i < all.size(); i++) { // two bitrates of the same size
      Quality q = all.get(i);
      if (all.stream().filter(x -> x.name().split(", ", 2)[0].equals(q.name())).count() > 1) {
        all.set(i, new Quality(q.name() + ", " + Math.round(q.kbps()) + " kbps", q.kbps(), q.pieces()));
      }
    }
    Set<String> names = new HashSet<>();
    for (int i = 0; i < all.size(); i++) { // even that may be the same
      Quality q = all.get(i);
      String name = q.name();
      for (int n = 2; !names.add(name); n++) {
        name = q.name() + " (" + n + ")";
      }
      all.set(i, new Quality(name, q.kbps(), q.pieces()));
    }
    Quality first = all.get(0);
    all.sort(Comparator.comparingDouble(Quality::kbps));
    return b.ladder(all, all.indexOf(first));
  }

  /**
   * Those a player changes between: a player picks one codec, one kind of sound and one CDN at the start, and then stays with them.
   * Here it is what the first variant has.
   */
  private static List<Variant> choice(Playlist master) {
    List<Variant> usable = master.variants().stream().filter(v -> v.bandwidth() != null && v.bandwidth() > 0 && v.uri() != null).toList();
    boolean pictures = usable.stream().anyMatch(v -> v.resolution() != null);
    Variant first = usable.stream().filter(v -> !pictures || v.resolution() != null).findFirst().orElse(null);
    List<Variant> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (Variant v : usable) {
      if ((!pictures || v.resolution() != null) && alike(first, v, "AUDIO") && alike(first, v, "PATHWAY-ID") && alike(first, v, "VIDEO-RANGE")
          && codec(first, VIDEO).equals(codec(v, VIDEO)) && codec(first, AUDIO).equals(codec(v, AUDIO)) && seen.add(v.bandwidth() + "|" + name(v))) {
        out.add(v);
      }
    }
    return out;
  }

  private static boolean alike(Variant a, Variant b, String attribute) {
    String x = a.attributes().getOrNull(attribute);
    return attribute.equals("AUDIO") ? (x == null) == (b.attributes().getOrNull(attribute) == null)
        : x == null ? b.attributes().getOrNull(attribute) == null : x.equals(b.attributes().getOrNull(attribute));
  }

  private static final Set<String> VIDEO = Set.of("avc1", "avc3", "hvc1", "hev1", "dvh1", "dvhe", "av01", "vp09");
  private static final Set<String> AUDIO = Set.of("mp4a", "ac-3", "ec-3", "ac-4", "fLaC", "Opus", "opus", "alac");

  private static String codec(Variant v, Set<String> kind) {
    return v.codecs().stream().map(c -> c.split("\\.", 2)[0]).filter(kind::contains).findFirst().orElse("");
  }

  private static String name(Variant v) {
    int[] r = v.resolution();
    return r == null ? Math.round(v.bandwidth() / 1000.0) + " kbps" : r[0] + "x" + r[1];
  }

  /** The playlist with the sound of a variant, or null when the sound is in the same segments as the picture. */
  private static Playlist sound(Playlist master, Variant v, Function<URI, Playlist> media) {
    String group = v.attributes().getOrNull("AUDIO");
    if (group == null) {
      return null;
    }
    List<Rendition> all = master.renditions().stream().filter(r -> "AUDIO".equals(r.type()) && group.equals(r.attributes().getOrNull("GROUP-ID")))
        .toList();
    Rendition r = all.stream().filter(x -> is(x.attributes(), "DEFAULT")).findFirst().orElse(all.isEmpty() ? null : all.get(0));
    Playlist p = r == null || r.resolvedUri() == null || r.resolvedUri().equals(v.resolvedUri()) ? null : media.apply(r.resolvedUri());
    return p == null || !p.isMedia() ? null : p;
  }

  private static boolean is(AttributeList a, String name) {
    return "YES".equals(a.getOrNull(name));
  }

  /** In bits per second. */
  private static long bitrate(List<Piece> pieces) {
    double seconds = pieces.stream().mapToDouble(Piece::seconds).sum();
    return seconds <= 0 ? 0 : Math.round(pieces.stream().mapToDouble(Piece::bytes).sum() * 8 / seconds);
  }

  /** Adds to each piece what the sound needs at the same time. */
  private static List<Piece> together(List<Piece> picture, List<Piece> sound) {
    List<Piece> out = new ArrayList<>();
    for (Piece p : picture) {
      double bytes = p.bytes();
      for (Piece s : sound) {
        double both = Math.min(p.end(), s.end()) - Math.max(p.at(), s.at());
        bytes += both > 0 ? s.bytes() * both / s.seconds() : 0;
      }
      out.add(new Piece(p.at(), p.seconds(), bytes));
    }
    return out;
  }

  private static final class Builder {
    private final Function<URI, Long> sizes;
    private final List<MediaSegment> unknown = new ArrayList<>();
    private int estimated;
    private boolean cut;
    private boolean live;

    Builder(Function<URI, Long> sizes) {
      this.sizes = sizes;
    }

    Ladder ladder(List<Quality> qualities, int first) {
      return new Ladder(List.copyOf(qualities), first, List.copyOf(unknown), estimated, cut, live);
    }

    /** @param bandwidth in bits per second, for segments of unknown size */
    List<Piece> pieces(Playlist p, long bandwidth) {
      List<Piece> out = new ArrayList<>();
      double at = 0;
      live |= p.isLive();
      for (MediaSegment s : p.segments()) {
        if (s.duration() == null || s.duration() < MIN_SECONDS || s.gap()) {
          continue;
        }
        if (at >= MAX_SECONDS || out.size() >= MAX_SEGMENTS) {
          cut = true;
          break;
        }
        Long bytes = s.byteRange() != null ? (Long) s.byteRange().length() : s.resolvedUri() == null ? null : sizes.apply(s.resolvedUri());
        if (bytes == null && s.resolvedUri() != null) {
          unknown.add(s);
        }
        if (bytes == null) {
          estimated++;
        }
        out.add(new Piece(at, s.duration(), bytes != null ? bytes : bandwidth * s.duration() / 8));
        at += s.duration();
      }
      return out;
    }
  }
}
