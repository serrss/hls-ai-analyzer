package ai.hlsanalyzer.probe;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The closed captions of a segment: CEA-608 and CEA-708 inside the pictures (SEI messages, ATSC A/53 part 4) or in a track of
 * their own in the same MP4 file, as Apple's tools write them.
 *
 * @param present  whether there is caption data at all; encoders often send it also when nobody speaks
 * @param channels the channels that show text, named like INSTREAM-ID: CC1 to CC4 and SERVICE1 to SERVICE63
 */
public record Captions(boolean present, List<String> channels) {

  /** T.35 with the country USA and the provider ATSC, then "GA94" and the type of closed captions. */
  private static final byte[] START = {(byte) 0xB5, 0x00, 0x31, 'G', 'A', '9', '4', 0x03};

  /** The bytes of one picture, or of a part of it. */
  record Picture(long time, byte[] data, int from, int to) {}

  /** Looks into the video of an MPEG-TS segment. Null when there is none, or it is scrambled. */
  static Captions ofTs(byte[] ts) {
    List<Picture> pictures = pictures(ts);
    return pictures.isEmpty() ? null : read(pictures);
  }

  /** The pictures of an MPEG-TS segment, without those that are scrambled. */
  static List<Picture> pictures(byte[] ts) {
    Map<Integer, ByteArrayOutputStream> open = new HashMap<>();
    Map<Integer, Long> times = new HashMap<>();
    List<Picture> pictures = new ArrayList<>();
    for (int at = 0; at + 188 <= ts.length && ts[at] == 0x47; at += 188) {
      int pid = (ts[at + 1] & 0x1F) << 8 | ts[at + 2] & 0xFF;
      boolean first = (ts[at + 1] & 0x40) != 0;
      int control = ts[at + 3] & 0xFF;
      int p = at + 4 + ((control & 0x20) != 0 ? 1 + (ts[at + 4] & 0xFF) : 0);
      int end = at + 188;
      if ((control & 0x10) == 0 || (control & 0xC0) != 0 || p >= end) {
        continue;
      }
      if (first) {
        close(pid, open, times, pictures);
        // A packet of a video stream, with its header in one piece as every encoder writes it
        if (end - p >= 14 && ts[p] == 0 && ts[p + 1] == 0 && ts[p + 2] == 1 && (ts[p + 3] & 0xF0) == 0xE0) {
          open.put(pid, new ByteArrayOutputStream(16_384));
          times.put(pid, (ts[p + 7] & 0x80) != 0 ? timestamp(ts, p + 9) : Long.valueOf(pictures.size()));
          p += 9 + (ts[p + 8] & 0xFF);
        }
      }
      ByteArrayOutputStream out = open.get(pid);
      if (out != null && p < end) {
        out.write(ts, p, end - p);
      }
    }
    List.copyOf(open.keySet()).forEach(pid -> close(pid, open, times, pictures));
    return pictures;
  }

  private static void close(int pid, Map<Integer, ByteArrayOutputStream> open, Map<Integer, Long> times, List<Picture> pictures) {
    ByteArrayOutputStream done = open.remove(pid);
    if (done != null) {
      byte[] b = done.toByteArray();
      pictures.add(new Picture(times.get(pid), b, 0, b.length));
    }
  }

  private static long timestamp(byte[] b, int at) {
    return (b[at] & 0x0EL) << 29 | (b[at + 1] & 0xFF) << 22 | (b[at + 2] & 0xFE) << 14 | (b[at + 3] & 0xFF) << 7 | (b[at + 4] & 0xFE) >> 1;
  }

  /** Looks into the video of a fragmented MP4 segment. Null when there is none. */
  static Captions ofMp4(byte[] init, byte[] data) {
    Mp4Samples file = new Mp4Samples(init, data);
    List<Picture> pictures = pictures(file, data);
    if (pictures.isEmpty()) {
      return null;
    }
    Captions inside = read(pictures);
    List<Mp4Samples.Track> own = file.tracks().stream().filter(t -> t.format().equals("c608") || t.format().equals("c708")).toList();
    if (own.isEmpty()) {
      return inside;
    }
    Decoder decoder = new Decoder();
    decoder.found.addAll(inside.channels());
    own.forEach(t -> file.of(t).forEach(s -> decoder.sample(data, s.from(), s.to())));
    return new Captions(true, List.copyOf(decoder.found));
  }

  /** The pictures of a fragmented MP4 segment. */
  static List<Picture> pictures(Mp4Samples file, byte[] data) {
    return file.tracks().stream().filter(t -> t.handler().equals("vide")).flatMap(t -> file.of(t).stream())
        .map(s -> new Picture(s.shown(), data, s.from(), s.to())).toList();
  }

  private static Captions read(List<Picture> pictures) {
    Decoder decoder = new Decoder();
    boolean present = false;
    // Captions are written for the order in which pictures are shown, which is another one than in the file.
    for (Picture p : pictures.stream().sorted(Comparator.comparingLong(Picture::time)).toList()) {
      for (int at = find(p.data(), p.from(), p.to()); at >= 0; at = find(p.data(), at + START.length, p.to())) {
        present |= decoder.picture(p.data(), at + START.length, p.to());
      }
    }
    return new Captions(present, List.copyOf(decoder.found));
  }

  private static int find(byte[] b, int from, int to) {
    next:
    for (int at = from; at <= to - START.length; at++) {
      for (int i = 0; i < START.length; i++) {
        if (b[at + i] != START[i]) {
          continue next;
        }
      }
      return at;
    }
    return -1;
  }

  /** Finds out which channels show text. What it says doesn't matter. */
  private static final class Decoder {

    final TreeSet<String> found = new TreeSet<>();
    /** The channel of each field that text goes to now, or null before the first command and in other data. */
    private final String[] current = new String[2];
    private byte[] packet = new byte[0];
    private int length;

    /** Reads cc_data(), which starts after the type. */
    boolean picture(byte[] b, int from, int to) {
      if (from + 2 > to) {
        return false;
      }
      int count = b[from] & 0x1F;
      if ((b[from] & 0x40) == 0 || count == 0) {
        return false;
      }
      byte[] cc = clean(b, from + 2, to, count * 3);
      if (cc == null) {
        return false;
      }
      for (int i = 0; i < cc.length; i += 3) {
        triplet(cc[i], cc[i + 1], cc[i + 2]);
      }
      return true;
    }

    /** Reads a sample of a caption track: small boxes with the characters of field 1, of field 2, or packets of CEA-708. */
    void sample(byte[] b, int from, int to) {
      int at = from;
      while (to - at >= 8) {
        int size = (b[at] & 0xFF) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | b[at + 3] & 0xFF;
        if (size < 8 || size > to - at) {
          return;
        }
        String type = new String(b, at + 4, 4, StandardCharsets.ISO_8859_1);
        int end = at + size;
        if (type.equals("cdat") || type.equals("cdt2")) {
          for (int i = at + 8; i + 2 <= end; i += 2) {
            field(type.equals("cdat") ? 0 : 1, b[i] & 0x7F, b[i + 1] & 0x7F);
          }
        } else if (type.equals("ccdp") && size >= 8 + 7) {
          // SMPTE 334-2: a header of 7 bytes, a time code of 5 when a flag says so, then the captions
          int p = at + 8 + 7 + ((b[at + 8 + 4] & 0x80) != 0 ? 5 : 0);
          if (p + 2 <= end && (b[p] & 0xFF) == 0x72) {
            for (int i = p + 2, n = b[p + 1] & 0x1F; n > 0 && i + 3 <= end; i += 3, n--) {
              triplet(b[i], b[i + 1], b[i + 2]);
            }
          }
        }
        at = end;
      }
    }

    private void triplet(byte head, byte a, byte b) {
      int type = head & 3;
      boolean valid = (head & 4) != 0;
      if (type < 2 && valid) {
        field(type, a & 0x7F, b & 0x7F); // without the parity bits
      } else if (type >= 2) {
        digital(type == 3, valid, a, b);
      }
    }

    /** Without the bytes that video streams put between two zeros and a small number, or null when it is cut off. */
    private static byte[] clean(byte[] b, int from, int to, int length) {
      byte[] out = new byte[length];
      int zeros = 0;
      int n = 0;
      for (int at = from; at < to && n < length; at++) {
        if (zeros >= 2 && b[at] == 3) {
          zeros = 0;
          continue;
        }
        zeros = b[at] == 0 ? zeros + 1 : 0;
        out[n++] = b[at];
      }
      return n < length ? null : out;
    }

    /** CEA-608: two characters or one command for each field of a picture. */
    private void field(int field, int a, int b) {
      if (a >= 0x10 && a <= 0x1F) {
        boolean second = (a & 8) != 0;
        boolean command = (a & 0xF6) == 0x14 && b >= 0x20 && b <= 0x2F;
        if (command && (b == 0x2A || b == 0x2B)) {
          current[field] = null; // text pages, which aren't captions
        } else if (command && (b == 0x20 || b >= 0x25 && b <= 0x27 || b == 0x29 || b == 0x2F)) {
          current[field] = "CC" + (field * 2 + (second ? 2 : 1));
        } else if ((a & 7) == 1 && b >= 0x30 && b <= 0x3F && current[field] != null) {
          found.add(current[field]); // a special character, such as a note
        }
      } else if (a > 0 && a < 0x10) {
        current[field] = null; // data about the program
      } else if (a > 0x20 && current[field] != null) {
        found.add(current[field]);
      }
    }

    /** CEA-708: packets that are spread over several pictures. */
    private void digital(boolean start, boolean valid, byte a, byte b) {
      if (start) {
        packet();
        packet = valid ? new byte[(a & 0x3F) == 0 ? 128 : (a & 0x3F) * 2] : new byte[0];
        length = 0;
      }
      if (valid && length + 2 <= packet.length) {
        packet[length++] = a;
        packet[length++] = b;
        if (length == packet.length) {
          packet();
        }
      }
    }

    private void packet() {
      int at = 1;
      while (at < length) {
        int service = (packet[at] & 0xFF) >> 5;
        int size = packet[at++] & 0x1F;
        if (service == 7 && size > 0 && at < length) {
          service = packet[at++] & 0x3F;
        }
        if (service == 0 || size == 0 || at + size > length) {
          break;
        }
        if (hasText(packet, at, at + size)) {
          found.add("SERVICE" + service);
        }
        at += size;
      }
      length = 0;
      packet = new byte[0];
    }

    private static boolean hasText(byte[] b, int from, int to) {
      for (int at = from; at < to; at++) {
        int c = b[at] & 0xFF;
        if (c > 0x20 && c < 0x80 || c > 0xA0) {
          return true;
        }
        at += c == 0x10 ? 1 : c < 0x10 ? 0 : c < 0x18 ? 1 : c < 0x20 ? 2 : c >= 0x98 && c <= 0x9F ? 6 : switch (c) {
          case 0x88, 0x89, 0x8A, 0x8B, 0x8C, 0x8D -> 1;
          case 0x90, 0x92 -> 2;
          case 0x91 -> 3;
          case 0x97 -> 4;
          default -> 0;
        };
      }
      return false;
    }
  }
}
