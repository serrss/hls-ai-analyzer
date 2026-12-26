package ai.hlsanalyzer.probe;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Where the samples of a track are in a fragmented MP4 segment, and when they play. Broken files give fewer of them. */
final class Mp4Samples {

  /** More than any segment needs. A made-up count must not fill the memory. */
  private static final int MAX_SAMPLES = 100_000;
  private static final int MAX_DEPTH = 8;
  /** A stream has one or two. */
  private static final int MAX_TRACKS = 16;

  /**
   * A track of the init section.
   *
   * @param handler   "vide", "soun", "subt" and so on
   * @param format    the type of its first sample entry, such as "avc1" or "stpp"
   * @param timescale units in a second
   */
  record Track(long id, String handler, String format, long timescale) {}

  /**
   * One sample.
   *
   * @param decoded  when it is decoded, in units of the track
   * @param duration in the same units
   * @param shown    when it is shown
   * @param from     where its bytes begin in the segment
   * @param to       where they end
   */
  record Sample(long decoded, long duration, long shown, int from, int to) {}

  private static final class Building {
    long id;
    String handler = "";
    String format = "";
    long timescale;
  }

  private interface Visitor {
    /** @return whether to look into the box */
    boolean box(String type, int from, int to);
  }

  private final byte[] init;
  private final byte[] data;
  private final List<Track> tracks = new ArrayList<>();
  /** Duration, size: what a segment may leave out. */
  private final Map<Long, long[]> usual = new HashMap<>();
  /** Bytes in the samples of the track that is read. Samples that lie on top of each other could be more than the file. */
  private long total;

  /** The formats of all tracks in an initialization section, such as "stpp" for IMSC and "wvtt" for WebVTT, which HLS doesn't have in MP4. */
  static Set<String> formats(byte[] init) {
    Set<String> formats = new HashSet<>();
    if (init != null) {
      new Mp4Samples(init, new byte[0]).tracks().forEach(t -> formats.add(t.format()));
    }
    return formats;
  }

  Mp4Samples(byte[] init, byte[] data) {
    this.init = init;
    this.data = data;
    walk(init, 0, init.length, 0, (type, from, to) -> switch (type) {
      case "moov", "mvex" -> true;
      case "trak" -> {
        track(from, to);
        yield false;
      }
      case "trex" -> {
        if (to - from >= 20) {
          usual.put(u32(init, from + 4), new long[] {u32(init, from + 12), u32(init, from + 16)});
        }
        yield false;
      }
      default -> false;
    });
  }

  List<Track> tracks() {
    return tracks;
  }

  private void track(int start, int end) {
    Building t = new Building();
    walk(init, start, end, 1, (type, from, to) -> {
      int length = to - from;
      switch (type) {
        case "tkhd" -> t.id = length >= 24 ? u32(init, from + (init[from] == 1 ? 20 : 12)) : 0;
        case "mdhd" -> t.timescale = length >= 24 ? u32(init, from + (init[from] == 1 ? 20 : 12)) : 0;
        case "hdlr" -> t.handler = length >= 12 ? fourCc(init, from + 8) : "";
        case "stsd" -> t.format = length >= 16 ? fourCc(init, from + 12) : "";
        case "mdia", "minf", "stbl" -> {
          return true;
        }
        default -> {
          // not needed
        }
      }
      return false;
    });
    if (t.timescale > 0 && tracks.size() < MAX_TRACKS) {
      tracks.add(new Track(t.id, t.handler, t.format, t.timescale));
    }
  }

  /** The samples of one track, in the order in which they are decoded. */
  List<Sample> of(Track track) {
    List<Sample> out = new ArrayList<>();
    total = 0;
    walk(data, 0, data.length, 0, (type, from, to) -> {
      if (type.equals("moof")) {
        int start = from - 8; // offsets count from the box itself; one with a 64-bit size would be a gigabyte
        walk(data, from, to, 1, (inner, a, b) -> {
          if (inner.equals("traf")) {
            fragment(track, start, a, b, out);
          }
          return false;
        });
      }
      return false;
    });
    return out;
  }

  private void fragment(Track track, int moof, int start, int end, List<Sample> out) {
    long[] defaults = usual.getOrDefault(track.id(), new long[] {0, 0}).clone();
    long[] state = {-1, 0, moof}; // the track, the time, where the next run begins
    walk(data, start, end, 2, (type, from, to) -> {
      int length = to - from;
      if (length < 8) {
        return false;
      }
      int flags = (int) u32(data, from) & 0xFFFFFF;
      switch (type) {
        case "tfhd" -> {
          state[0] = u32(data, from + 4);
          int at = from + 8;
          if ((flags & 1) != 0) {
            state[2] = -1; // an absolute position in a file that isn't here as a whole
            at += 8;
          }
          at += (flags & 2) != 0 ? 4 : 0;
          for (int i = 0; i < 2; i++) {
            if ((flags & 8 << i) != 0 && to - at >= 4) {
              defaults[i] = u32(data, at);
              at += 4;
            }
          }
        }
        case "tfdt" -> state[1] = data[from] == 1 && length >= 12 ? u32(data, from + 4) << 32 | u32(data, from + 8) : u32(data, from + 4);
        case "trun" -> {
          if (state[0] == track.id() && state[2] >= 0) {
            run(flags, moof, from, to, defaults, state, out);
          }
        }
        default -> {
          // not needed
        }
      }
      return false;
    });
  }

  private void run(int flags, int moof, int from, int to, long[] defaults, long[] state, List<Sample> out) {
    long count = u32(data, from + 4);
    boolean signed = data[from] != 0;
    int at = from + 8;
    if ((flags & 1) != 0 && to - at >= 4) {
      state[2] = moof + (int) u32(data, at);
      at += 4;
    }
    at += (flags & 4) != 0 ? 4 : 0;
    int fields = Integer.bitCount(flags & 0xF00) * 4;
    for (long i = 0; i < count && out.size() < MAX_SAMPLES && to - at >= fields; i++) {
      long duration = defaults[0];
      long size = defaults[1];
      long offset = 0;
      if ((flags & 0x100) != 0) {
        duration = u32(data, at);
        at += 4;
      }
      if ((flags & 0x200) != 0) {
        size = u32(data, at);
        at += 4;
      }
      at += (flags & 0x400) != 0 ? 4 : 0;
      if ((flags & 0x800) != 0) {
        offset = signed ? (int) u32(data, at) : u32(data, at);
        at += 4;
      }
      long begin = state[2];
      total += size;
      if (begin < 0 || begin + size > data.length || total > data.length) {
        return; // cut off, or not a position in this segment
      }
      out.add(new Sample(state[1], duration, state[1] + offset, (int) begin, (int) (begin + size)));
      state[1] += duration;
      state[2] = begin + size;
    }
  }

  private static void walk(byte[] b, int from, int end, int depth, Visitor v) {
    int at = from;
    while (depth < MAX_DEPTH && end - at >= 8) {
      long size = u32(b, at);
      int header = 8;
      if (size == 1 && end - at >= 16) {
        size = u32(b, at + 8) << 32 | u32(b, at + 12);
        header = 16;
      } else if (size == 0) {
        size = end - at;
      }
      if (size < header) {
        return;
      }
      int to = size > end - at ? end : at + (int) size;
      if (v.box(fourCc(b, at + 4), at + header, to)) {
        walk(b, at + header, to, depth + 1, v);
      }
      at = to;
    }
  }

  private static long u32(byte[] b, int at) {
    return (b[at] & 0xFFL) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | b[at + 3] & 0xFF;
  }

  private static String fourCc(byte[] b, int at) {
    return new String(b, at, 4, StandardCharsets.ISO_8859_1);
  }
}
