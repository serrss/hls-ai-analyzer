package ai.hlsanalyzer.probe;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The structure of an fMP4 initialization section or segment (ISO/IEC 14496-12), as it is and not as it should be. Reading never
 * fails: what is cut off or makes no sense is left out, and {@link #broken()} tells where the boxes end.
 */
final class Mp4File {

  /** More than any segment needs. A made-up count must not fill the memory. */
  static final int MAX_SAMPLES = 100_000;
  private static final int MAX_BOXES = 60_000;
  private static final int MAX_DEPTH = 8;
  /** The position of samples in a file that isn't here as a whole. */
  static final long ELSEWHERE = Long.MIN_VALUE;
  private static final int MAX_TRACKS = 64;

  /**
   * @param start where the box begins
   * @param from  where its content begins
   * @param to    where it ends, at most the end of what it is in
   * @param size  what it says about its size, header included
   */
  record Box(String type, int start, int from, int to, long size) {

    int length() {
      return to - from;
    }
  }

  /**
   * A sample description.
   *
   * @param format        what is in it, also when it is encrypted
   * @param scheme        how it is encrypted, or null
   * @param ivSize        bytes of the initialization vector of each sample. 0 when all have the same one or there is no {@code tenc}
   * @param isProtected   what its {@code tenc} says, false without one
   * @param nalLength     bytes before each NAL unit, or 0 when it isn't H.264 or HEVC
   * @param parameterSets whether it has the parameter sets that a decoder needs to start
   * @param width         of the pictures, or 0 when it isn't video
   * @param height        the same
   */
  record Entry(String format, String scheme, int ivSize, boolean isProtected, int nalLength, boolean parameterSets, int width, int height) {}

  /** One line of an edit list. */
  record Edit(long duration, long mediaTime, int rate) {}

  /** A track of the initialization section. */
  static final class Track {
    long id;
    long duration;
    String handler = "";
    long timescale;
    int editLists;
    final List<Edit> edits = new ArrayList<>();
    final List<Entry> entries = new ArrayList<>();
    /** Sample tables that have entries, although a fragmented file has its samples elsewhere. */
    final List<String> filled = new ArrayList<>();
    boolean externalData;
    boolean keyGroups;
    /** An {@code sdtp} box that has no entries. */
    boolean emptySdtp;
    /** The usual sample description, duration, size and flags, or null without {@code trex}. */
    long[] defaults;

    boolean video() {
      return handler.equals("vide");
    }

    boolean audio() {
      return handler.equals("soun");
    }
  }

  /** @param at where its bytes begin in the segment, or -1 when that can't be told */
  record Sample(long duration, long size, long flags, long offset, long at) {

    boolean sync() {
      return (flags & 0x10000) == 0;
    }
  }

  /** {@code trun}: samples that lie behind each other. */
  static final class Run {
    int version;
    boolean dataOffset;
    /** Where its samples begin, or -1 when that is a position in another file. */
    long at;
    long bytes;
    long count;
    final List<Sample> samples = new ArrayList<>();
  }

  /** The part of a fragment that belongs to one track. */
  static final class Part {
    long trackId;
    int flags;
    long description;
    Long time;
    boolean header;
    boolean senc;
    boolean saiz;
    boolean saio;
    boolean keyGroups;
    final List<Run> runs = new ArrayList<>();

    /** Null when a sample has no duration, or not all of them could be read. */
    Long duration() {
      long sum = 0;
      for (Run r : runs) {
        if (r.samples.size() < r.count) {
          return null;
        }
        for (Sample s : r.samples) {
          if (s.duration() == 0) {
            return null;
          }
          sum += s.duration();
        }
      }
      return runs.isEmpty() ? null : (Long) sum;
    }

    Sample first() {
      return runs.stream().flatMap(r -> r.samples.stream()).findFirst().orElse(null);
    }
  }

  /** {@code moof} with the media data up to the next one. */
  static final class Fragment {
    Box box;
    int dataBoxes;
    final List<Part> parts = new ArrayList<>();
  }

  /** {@code emsg}. */
  record Event(int version, long timescale) {}

  final byte[] data;
  final List<Box> top;
  final List<Track> tracks = new ArrayList<>();
  final List<Fragment> fragments = new ArrayList<>();
  final List<Event> events = new ArrayList<>();
  /** The brands of {@code ftyp}, the major one first; null without that box. */
  List<String> brands;
  /** The same of the first {@code styp}. */
  int movies;
  boolean movieHeaderFirst;
  boolean fragmented;
  long movieDuration;
  private Box broken;
  private int seen;
  private boolean limited;
  private int samples;
  private final Map<Long, long[]> extended = new HashMap<>();

  /** @param init what the fragments of {@code data} belong to, or null when {@code data} is the initialization section */
  Mp4File(byte[] data, Mp4File init) {
    this.data = data;
    top = boxes(0, data.length);
    Fragment fragment = null;
    for (Box b : top) {
      switch (b.type()) {
        case "ftyp" -> brands = brands == null ? brands(b) : brands;
        case "moov" -> {
          if (++movies == 1) {
            movie(b);
          }
        }
        case "moof" -> {
          fragment = new Fragment();
          fragment.box = b;
          fragments.add(fragment);
          fragment(fragment, init == null ? this : init);
        }
        case "mdat" -> {
          if (fragment != null) {
            fragment.dataBoxes++;
          }
        }
        case "emsg" -> event(b);
        default -> {
          // nothing to learn from it
        }
      }
    }
  }

  static Mp4File init(byte[] data) {
    return new Mp4File(data, null);
  }

  /** The box at which the file breaks off, or null. A box without a readable header has an empty type. */
  Box broken() {
    return broken;
  }

  /** Whether it has more boxes than are read, so that what seems to be missing may be there. */
  boolean limited() {
    return limited;
  }

  /**
   * How many seconds of sound or pictures this segment has, by its boxes alone: the longest track from its first sample to
   * the end of its last one. Null when they don't say it.
   */
  Double seconds(Mp4File init) {
    if (broken != null || limited) {
      return null;
    }
    double longest = 0;
    for (Track t : init.tracks) {
      if (!t.audio() && !t.video() || t.timescale <= 0) {
        continue;
      }
      Long start = null;
      long end = 0;
      boolean untimed = false; // then a time that comes later doesn't say how long it was until there
      for (Part p : fragments.stream().flatMap(f -> f.parts.stream()).filter(p -> p.trackId == t.id).toList()) {
        Long duration = p.duration();
        if (duration == null || untimed && p.time != null) {
          return null;
        }
        untimed |= p.time == null;
        long time = p.time == null ? end : p.time;
        start = start == null ? (Long) time : (Long) Math.min(start, time);
        end = Math.max(end, time + duration);
      }
      longest = start == null ? longest : Math.max(longest, (end - start) / (double) t.timescale);
    }
    return longest > 0 ? longest : null;
  }

  Track track(long id) {
    return tracks.stream().filter(t -> t.id == id).findFirst().orElse(null);
  }

  boolean has(String type) {
    return top.stream().anyMatch(b -> b.type().equals(type));
  }

  // ---------------------------------------------------------------- boxes

  private List<Box> boxes(int from, int to) {
    List<Box> out = new ArrayList<>();
    int at = from;
    while (at < to) {
      if (seen++ >= MAX_BOXES) {
        limited = true;
        break;
      }
      if (to - at < 8) {
        breaks(new Box("", at, to, to, 8));
        break;
      }
      long size = u32(at);
      int header = 8;
      if (size == 1 && to - at >= 16) {
        size = u64(at + 8);
        header = 16;
      } else if (size == 0) {
        size = to - at;
      }
      String type = fourCc(at + 4);
      if (size < header || !type.chars().allMatch(c -> c >= 0x20 && c < 0x7F || c == 0xA9)) {
        breaks(new Box("", at, to, to, size));
        break;
      }
      int end = size > to - at ? to : at + (int) size;
      Box b = new Box(type, at, at + header, end, size);
      out.add(b);
      if (size > to - at) {
        breaks(b);
      }
      at = end;
    }
    return out;
  }

  private void breaks(Box b) {
    broken = broken == null ? b : broken;
  }

  private List<String> brands(Box b) {
    List<String> out = new ArrayList<>();
    for (int at = b.from(); at + 4 <= b.to() && out.size() < 64; at += at == b.from() ? 8 : 4) {
      String brand = fourCc(at);
      if (!out.contains(brand)) {
        out.add(brand);
      }
    }
    return List.copyOf(out);
  }

  // ---------------------------------------------------------------- moov

  private void movie(Box moov) {
    List<Box> inner = boxes(moov.from(), moov.to());
    movieHeaderFirst = !inner.isEmpty() && inner.get(0).type().equals("mvhd");
    for (Box b : inner) {
      switch (b.type()) {
        case "mvhd" -> movieDuration = duration(b, 12);
        case "trak" -> {
          if (tracks.size() < MAX_TRACKS) {
            Track t = new Track();
            tracks.add(t);
            track(b, t, 0);
          }
        }
        case "mvex" -> {
          fragmented = true;
          for (Box x : boxes(b.from(), b.to())) {
            if (x.type().equals("trex") && x.length() >= 24) {
              extended.put(u32(x.from() + 4), new long[] {u32(x.from() + 8), u32(x.from() + 12), u32(x.from() + 16), u32(x.from() + 20)});
            }
          }
        }
        default -> {
          // not about the structure
        }
      }
    }
    tracks.forEach(t -> t.defaults = extended.get(t.id));
  }

  /** The duration in a header box, which comes after {@code before} bytes of version 0. */
  private long duration(Box b, int before) {
    boolean wide = b.length() > 0 && data[b.from()] == 1;
    int at = b.from() + 4 + before + (wide ? 8 : 0);
    if (at + (wide ? 8 : 4) > b.to()) {
      return 0;
    }
    long v = wide ? u64(at) : u32(at);
    return v == (wide ? Long.MAX_VALUE : 0xFFFFFFFFL) ? 0 : v; // all bits set: unknown
  }

  private void track(Box box, Track t, int depth) {
    if (depth > MAX_DEPTH) {
      return;
    }
    for (Box b : boxes(box.from(), box.to())) {
      int from = b.from();
      switch (b.type()) {
        case "mdia", "minf", "stbl", "dinf" -> track(b, t, depth + 1);
        case "tkhd" -> {
          int id = from + (b.length() > 0 && data[from] == 1 ? 20 : 12);
          t.id = id + 4 <= b.to() ? u32(id) : 0;
          t.duration = duration(b, 16);
        }
        case "mdhd" -> {
          int scale = from + (b.length() > 0 && data[from] == 1 ? 20 : 12);
          t.timescale = scale + 4 <= b.to() ? u32(scale) : 0;
        }
        case "hdlr" -> t.handler = b.length() >= 12 ? fourCc(from + 8) : "";
        case "edts" -> track(b, t, depth + 1);
        case "elst" -> {
          t.editLists++;
          edits(b, t);
        }
        case "dref" -> {
          for (Box url : b.length() < 8 ? List.<Box>of() : boxes(from + 8, b.to())) {
            t.externalData |= url.length() >= 4 && (data[url.from() + 3] & 1) == 0;
          }
        }
        case "stts", "stsc", "stco", "co64", "stss" -> {
          if (b.length() >= 8 && u32(from + 4) != 0) {
            t.filled.add(b.type());
          }
        }
        case "stsz", "stz2" -> {
          if (b.length() >= 12 && u32(from + 8) != 0) {
            t.filled.add(b.type());
          }
        }
        case "sdtp" -> t.emptySdtp |= b.length() <= 4; // only its version and flags
        case "sgpd" -> t.keyGroups |= b.length() >= 8 && fourCc(from + 4).equals("seig");
        case "stsd" -> {
          if (b.length() >= 8) {
            for (Box e : boxes(from + 8, b.to())) {
              t.entries.add(entry(e, t));
            }
          }
        }
        default -> {
          // not about the structure
        }
      }
    }
  }

  private void edits(Box b, Track t) {
    boolean wide = b.length() > 0 && data[b.from()] == 1;
    int size = wide ? 20 : 12;
    for (int at = b.from() + 8; at + size <= b.to() && t.edits.size() < 100; at += size) {
      t.edits.add(wide ? new Edit(u64(at), u64(at + 8), (int) u32(at + 16)) : new Edit(u32(at), (int) u32(at + 4), (int) u32(at + 8)));
    }
  }

  private Entry entry(Box e, Track t) {
    int fields = t.video() ? 78 : t.audio() ? 28 : 8;
    if (t.audio() && e.length() >= 10) {
      int version = u16(e.from() + 8); // QuickTime has longer ones
      fields += version == 1 ? 16 : version == 2 ? 36 : 0;
    }
    String format = e.type();
    String scheme = null;
    int iv = 0;
    boolean isProtected = false;
    int nal = 0;
    boolean sets = false;
    int from = Math.min(e.to(), e.from() + fields);
    // The rest of some entries is text or has padding, which must not count as broken boxes.
    Box before = broken;
    for (Box b : t.video() || t.audio() ? boxes(from, e.to()) : List.<Box>of()) {
      switch (b.type()) {
        case "avcC" -> {
          nal = b.length() >= 7 ? (data[b.from() + 4] & 3) + 1 : 0;
          sets = b.length() >= 7 && (data[b.from() + 5] & 0x1F) > 0;
        }
        case "hvcC" -> {
          nal = b.length() >= 23 ? (data[b.from() + 21] & 3) + 1 : 0;
          sets = b.length() >= 23 && hevcSequence(b);
        }
        case "sinf" -> {
          for (Box s : boxes(b.from(), b.to())) {
            switch (s.type()) {
              case "frma" -> format = s.length() >= 4 ? fourCc(s.from()) : format;
              case "schm" -> scheme = s.length() >= 8 ? fourCc(s.from() + 4) : scheme;
              case "schi" -> {
                for (Box k : boxes(s.from(), s.to())) {
                  if (k.type().equals("tenc") && k.length() >= 24) {
                    isProtected = data[k.from() + 6] != 0;
                    iv = data[k.from() + 7] & 0xFF;
                  }
                }
              }
              default -> {
                // not about encryption
              }
            }
          }
        }
        default -> {
          // colors, bitrates and so on
        }
      }
    }
    broken = before;
    boolean sized = t.video() && e.length() >= 28;
    return new Entry(format, scheme, iv, isProtected, nal, sets, sized ? u16(e.from() + 24) : 0, sized ? u16(e.from() + 26) : 0);
  }

  /** Whether an HEVC configuration has a sequence parameter set (NAL unit type 33). */
  private boolean hevcSequence(Box b) {
    int at = b.from() + 23;
    for (int arrays = data[b.from() + 22] & 0xFF; arrays > 0 && at + 3 <= b.to(); arrays--) {
      int type = data[at] & 0x3F;
      int count = u16(at + 1);
      if (type == 33 && count > 0) {
        return true;
      }
      at += 3;
      for (; count > 0 && at + 2 <= b.to(); count--) {
        at += 2 + u16(at);
      }
    }
    return false;
  }

  // ---------------------------------------------------------------- moof

  private void fragment(Fragment f, Mp4File init) {
    long next = f.box.start(); // where a part begins when nothing says it: behind the one before it
    for (Box traf : boxes(f.box.from(), f.box.to())) {
      if (!traf.type().equals("traf")) {
        continue;
      }
      Part p = new Part();
      f.parts.add(p);
      long[] defaults = {1, 0, 0, 0};
      for (Box b : boxes(traf.from(), traf.to())) {
        int at = b.from();
        int flags = b.length() >= 4 ? (int) u32(at) & 0xFFFFFF : 0;
        switch (b.type()) {
          case "tfhd" -> {
            if (b.length() < 8) {
              break;
            }
            p.header = true;
            p.flags = flags;
            p.trackId = u32(at + 4);
            Track t = init.track(p.trackId);
            defaults = t == null || t.defaults == null ? defaults : t.defaults.clone();
            if ((flags & 1) != 0) {
              next = ELSEWHERE;
            } else if ((flags & 0x20000) != 0) {
              next = f.box.start();
            }
            at += 8 + ((flags & 1) != 0 ? 8 : 0);
            int[] bits = {2, 8, 0x10, 0x20};
            for (int i = 0; i < bits.length; i++) {
              if ((flags & bits[i]) != 0 && at + 4 <= b.to()) {
                defaults[i] = u32(at);
                at += 4;
              }
            }
            p.description = defaults[0];
          }
          case "tfdt" -> p.time = b.length() >= 12 && data[at] == 1 ? (Long) u64(at + 4) : b.length() >= 8 ? (Long) u32(at + 4) : null;
          case "trun" -> {
            if (b.length() >= 8) {
              Run r = run(b, flags, f.box.start(), next, defaults);
              p.runs.add(r);
              next = r.at == ELSEWHERE ? ELSEWHERE : r.at + r.bytes;
            }
          }
          case "senc" -> p.senc = true;
          case "uuid" -> p.senc |= b.length() >= 16 && u32(at) == 0xA2394F52L; // the older form, by Microsoft
          case "saiz" -> p.saiz = true;
          case "saio" -> p.saio = true;
          case "sbgp", "sgpd" -> p.keyGroups |= b.length() >= 8 && fourCc(at + 4).equals("seig");
          default -> {
            // not about the samples
          }
        }
      }
    }
  }

  private Run run(Box b, int flags, int moof, long next, long[] defaults) {
    Run r = new Run();
    r.version = data[b.from()];
    r.count = u32(b.from() + 4);
    r.at = next;
    int at = b.from() + 8;
    if ((flags & 1) != 0 && at + 4 <= b.to()) {
      r.dataOffset = true;
      r.at = next == ELSEWHERE ? ELSEWHERE : (long) moof + (int) u32(at);
      at += 4;
    }
    Long firstFlags = null;
    if ((flags & 4) != 0 && at + 4 <= b.to()) {
      firstFlags = u32(at);
      at += 4;
    }
    int fields = Integer.bitCount(flags & 0xF00) * 4;
    for (long i = 0; i < r.count && samples < MAX_SAMPLES && b.to() - at >= fields; i++, samples++) {
      long duration = defaults[1];
      long size = defaults[2];
      long sampleFlags = i == 0 && firstFlags != null ? firstFlags : defaults[3];
      long offset = 0;
      if ((flags & 0x100) != 0) {
        duration = u32(at);
        at += 4;
      }
      if ((flags & 0x200) != 0) {
        size = u32(at);
        at += 4;
      }
      if ((flags & 0x400) != 0) {
        sampleFlags = i == 0 && firstFlags != null ? firstFlags : u32(at);
        at += 4;
      }
      if ((flags & 0x800) != 0) {
        offset = (int) u32(at); // version 0 has no sign, but nothing is shown days later
        at += 4;
      }
      r.samples.add(new Sample(duration, size, sampleFlags, offset, r.at == ELSEWHERE ? ELSEWHERE : r.at + r.bytes));
      r.bytes += size;
    }
    return r;
  }

  private void event(Box b) {
    if (events.size() >= 1000 || b.length() < 20) {
      return;
    }
    int version = data[b.from()];
    int at = b.from() + 4;
    if (version == 0) { // the timescale comes after two texts
      for (int texts = 0; texts < 2 && at < b.to(); at++) {
        texts += data[at] == 0 ? 1 : 0;
      }
    }
    if (at + 4 <= b.to()) {
      events.add(new Event(version, u32(at)));
    }
  }

  // ---------------------------------------------------------------- numbers

  int u16(int at) {
    return (data[at] & 0xFF) << 8 | data[at + 1] & 0xFF;
  }

  long u32(int at) {
    return (long) u16(at) << 16 | u16(at + 2);
  }

  private long u64(int at) {
    long v = u32(at) << 32 | u32(at + 4);
    return v < 0 ? Long.MAX_VALUE : v;
  }

  private String fourCc(int at) {
    return new String(data, at, 4, StandardCharsets.ISO_8859_1);
  }
}
