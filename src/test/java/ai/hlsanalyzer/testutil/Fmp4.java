package ai.hlsanalyzer.testutil;

import static ai.hlsanalyzer.testutil.DrmMedia.ascii;
import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u16;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Builds fMP4 that follows all rules, so that a test can break exactly one of them. The pictures only have the bytes that say what they are. */
public final class Fmp4 {

  /** Units in a second, in all video tracks. */
  public static final int VIDEO = 90_000;
  public static final int AUDIO = 48_000;
  /** Sample flags of a key frame, and of a picture that needs others. */
  public static final long KEY = 0x02000000L;
  public static final long DELTA = 0x01010000L;

  private Fmp4() {}

  // ---------------------------------------------------------------- the initialization section

  public static byte[] ftyp(String... brands) {
    return box("ftyp", ascii(brands[0]), u32(0), ascii(String.join("", brands)));
  }

  public static byte[] init(byte[]... tracks) {
    return join(ftyp("iso6"), moov(tracks));
  }

  public static byte[] cmaf(String brand, byte[]... tracks) {
    return join(ftyp("iso6", brand), moov(tracks));
  }

  /** Its tracks must be numbered from 1. */
  public static byte[] moov(byte[]... tracks) {
    byte[] defaults = new byte[0];
    for (int i = 1; i <= tracks.length; i++) {
      defaults = join(defaults, DrmMedia.trex(i, 1));
    }
    return box("moov", mvhd(0), join(tracks), box("mvex", defaults));
  }

  public static byte[] mvhd(long duration) {
    return box("mvhd", u32(0), u32(0), u32(0), u32(1000), u32(duration), new byte[80]);
  }

  public static byte[] video(int id) {
    return video(id, avc("avc1", true));
  }

  public static byte[] video(int id, byte[] entry, byte[]... more) {
    return track(id, "vide", VIDEO, 0, entry, more);
  }

  public static byte[] audio(int id) {
    return track(id, "soun", AUDIO, 0, DrmMedia.clearAudio());
  }

  /** @param more boxes between {@code tkhd} and {@code mdia}, such as an edit list */
  public static byte[] track(int id, String handler, long timescale, long duration, byte[] entry, byte[]... more) {
    return box("trak", box("tkhd", u32(3), u32(0), u32(0), u32(id), u32(0), u32(duration), new byte[60]), join(more),
        box("mdia", box("mdhd", u32(0), u32(0), u32(0), u32(timescale), u32(0), u32(0)), box("hdlr", u32(0), u32(0), ascii(handler), new byte[13]),
            box("minf", box("dinf", box("dref", u32(0), u32(1), box("url ", u32(1)))), box("stbl", box("stsd", u32(0), u32(1), entry),
                box("stts", u32(0), u32(0)), box("stsc", u32(0), u32(0)), box("stsz", u32(0), u32(0), u32(0)), box("stco", u32(0), u32(0))))));
  }

  /** @param entries duration, media time and rate of each */
  public static byte[] edits(long[]... entries) {
    byte[] list = new byte[0];
    for (long[] e : entries) {
      list = join(list, u32(e[0]), u32(e[1]), u32(e[2]));
    }
    return box("edts", box("elst", u32(0), u32(entries.length), list));
  }

  /** A sample entry for H.264. @param sets whether it has the parameter sets */
  public static byte[] avc(String format, boolean sets) {
    return DrmMedia.entry("vide", format, avcC(sets));
  }

  public static byte[] avcC(boolean sets) {
    return box("avcC", hex("01 42C00D FF"), sets ? hex("E1 0004 6742C00D 01 0002 68CE") : hex("E0 00"));
  }

  public static byte[] hevc(String format, boolean sets) {
    byte[] fixed = new byte[23];
    fixed[0] = 1;
    fixed[21] = 3;
    fixed[22] = (byte) (sets ? 2 : 0);
    return DrmMedia.entry("vide", format, box("hvcC", fixed, sets ? hex("A0 0001 0002 4001  A1 0001 0003 420101") : new byte[0]));
  }

  /** The sample entry of a video track, with the size of its pictures. */
  public static byte[] sized(byte[] entry, int width, int height) {
    return put(entry, 32, join(u16(width), u16(height)));
  }

  // ---------------------------------------------------------------- pictures

  /** A NAL unit with its length before it. */
  public static byte[] nal(String start, int length) {
    byte[] b = new byte[length];
    Arrays.fill(b, (byte) 0x5A);
    byte[] head = hex(start);
    System.arraycopy(head, 0, b, 0, head.length);
    return join(u32(length), b);
  }

  /** H.264 pictures: IDR, one with an I slice, one with a P slice, and a sequence parameter set. */
  public static byte[] idr() {
    return nal("65 88", 60);
  }

  public static byte[] intra() {
    return nal("41 88", 50);
  }

  public static byte[] predicted() {
    return nal("41 9A", 30);
  }

  public static byte[] sps() {
    return nal("67 42C00D", 4);
  }

  // ---------------------------------------------------------------- segments

  /** @param offset from when it is decoded to when it is shown */
  public record Sample(long duration, long flags, long offset, byte[] data) {}

  public static Sample key(byte[] data) {
    return new Sample(3000, KEY, 0, data);
  }

  public static Sample delta(byte[] data) {
    return new Sample(3000, DELTA, 0, data);
  }

  /** A key frame and two pictures that need it. */
  public static Sample[] pictures() {
    return new Sample[] {key(idr()), delta(predicted()), delta(predicted())};
  }

  /** Sound that lasts as long as {@link #pictures()}: 4800 of 48000 units. */
  public static Sample[] sound() {
    return new Sample[] {new Sample(1600, KEY, 0, new byte[40]), new Sample(1600, KEY, 0, new byte[41]), new Sample(1600, KEY, 0, new byte[42])};
  }

  /** What a fragment says about one track. */
  public static final class Traf {
    private final int id;
    private final Long time;
    private final List<Sample[]> runs = new ArrayList<>();
    private final List<Boolean> offsets = new ArrayList<>();
    private byte[] more = new byte[0];
    private int flags = 0x020000;
    private int version = 1;
    private int shift;
    private boolean wide = true;

    private Traf(int id, Long time) {
      this.id = id;
      this.time = time;
    }

    /** Samples behind those before them. @param offset whether it says where they begin */
    public Traf run(boolean offset, Sample... samples) {
      runs.add(samples);
      offsets.add(offset);
      return this;
    }

    public Traf flags(int tfhd) {
      flags = tfhd;
      return this;
    }

    public Traf version(int trun) {
      version = trun;
      return this;
    }

    /** Says that the samples begin that many bytes later than they do. */
    public Traf shift(int bytes) {
      shift = bytes;
      return this;
    }

    /** {@code tfdt} with 32 bits. */
    public Traf narrow() {
      wide = false;
      return this;
    }

    public Traf with(byte[]... boxes) {
      more = join(more, join(boxes));
      return this;
    }
  }

  /** @param time when it begins, or null without {@code tfdt} */
  public static Traf traf(int id, Long time, Sample... samples) {
    Traf t = new Traf(id, time);
    return samples.length == 0 ? t : t.run(true, samples);
  }

  /** {@code moof} and {@code mdat}. */
  public static byte[] fragment(Traf... trafs) {
    return join(moof(trafs), box("mdat", media(trafs)));
  }

  public static byte[] media(Traf... trafs) {
    byte[] media = new byte[0];
    for (Traf t : trafs) {
      for (Sample[] run : t.runs) {
        for (Sample s : run) {
          media = join(media, s.data());
        }
      }
    }
    return media;
  }

  /** The samples are expected in {@code mdat} right behind it. */
  public static byte[] moof(Traf... trafs) {
    return moof(moof(0, trafs).length + 8, trafs);
  }

  private static byte[] moof(int media, Traf... trafs) {
    byte[] all = new byte[0];
    int at = media;
    for (Traf t : trafs) {
      byte[] tfhd = box("tfhd", u32(t.flags), u32(t.id), (t.flags & 1) != 0 ? new byte[8] : new byte[0]);
      byte[] tfdt = t.time == null ? new byte[0] : t.wide ? box("tfdt", u32(0x01000000), u32(t.time >> 32), u32(t.time)) : box("tfdt", u32(0), u32(t.time));
      byte[] runs = new byte[0];
      for (int i = 0; i < t.runs.size(); i++) {
        Sample[] samples = t.runs.get(i);
        boolean offset = t.offsets.get(i);
        byte[] run = join(u32((long) t.version << 24 | 0xF00 | (offset ? 1 : 0)), u32(samples.length), offset ? u32(at + t.shift) : new byte[0]);
        for (Sample s : samples) {
          run = join(run, u32(s.duration()), u32(s.data().length), u32(s.flags()), u32(s.offset()));
          at += s.data().length;
        }
        runs = join(runs, box("trun", run));
      }
      all = join(all, box("traf", tfhd, tfdt, runs, t.more));
    }
    return box("moof", box("mfhd", u32(0), u32(1)), all);
  }

  /** An event message. */
  public static byte[] emsg(int version, long timescale) {
    byte[] names = ascii("urn:example:event\0" + "1\0");
    return version == 0 ? box("emsg", u32(0), names, u32(timescale), new byte[12]) : box("emsg", u32(0x01000000), u32(timescale), new byte[16], names);
  }

  /** The same box with a size of 64 bits. */
  public static byte[] wide(byte[] box) {
    return join(u32(1), Arrays.copyOfRange(box, 4, 8), u32(0), u32(box.length + 8), Arrays.copyOfRange(box, 8, box.length));
  }

  /** The same box, which says that it goes on to the end of the file. */
  public static byte[] endless(byte[] box) {
    return join(u32(0), Arrays.copyOfRange(box, 4, box.length));
  }

  // ---------------------------------------------------------------- existing files

  /** Where a box begins. @param path such as {@code moof/traf/tfdt}, always the first one of that name */
  public static int at(byte[] file, String path) {
    int from = 0;
    int to = file.length;
    int found = -1;
    for (String type : path.split("/")) {
      found = -1;
      for (int at = from; at + 8 <= to; at += size(file, at)) {
        if (type(file, at).equals(type)) {
          found = at;
          break;
        }
      }
      if (found < 0) {
        throw new AssertionError("no " + path);
      }
      from = found + 8;
      to = found + size(file, found);
    }
    return found;
  }

  private static int size(byte[] file, int at) {
    return ByteBuffer.wrap(file).getInt(at);
  }

  private static String type(byte[] file, int at) {
    return new String(file, at + 4, 4, StandardCharsets.US_ASCII);
  }

  /** The initialization section of a fragmented file, and each of its fragments. */
  public static List<byte[]> split(byte[] file) {
    List<byte[]> out = new ArrayList<>();
    byte[] now = new byte[0];
    boolean media = false; // the segment has its media data
    for (int at = 0; at < file.length; at += size(file, at)) {
      String type = type(file, at);
      byte[] box = Arrays.copyOfRange(file, at, at + size(file, at));
      if (type.equals("mfra") || type.equals("sidx")) {
        continue; // about the file as a whole
      }
      boolean first = out.isEmpty() && (type.equals("moof") || type.equals("styp"));
      if (first || media) {
        out.add(now);
        now = new byte[0];
      }
      media = type.equals("mdat");
      now = join(now, box);
    }
    out.add(now);
    return out;
  }

  /** A copy with other bytes at {@code at}. */
  public static byte[] put(byte[] file, int at, byte[] bytes) {
    byte[] out = file.clone();
    System.arraycopy(bytes, 0, out, at, bytes.length);
    return out;
  }

  /** A copy in which some bytes are replaced by others, which may be more or fewer. */
  public static byte[] replace(byte[] file, int from, int to, byte[]... by) {
    return join(Arrays.copyOf(file, from), join(by), Arrays.copyOfRange(file, to, file.length));
  }

  /** {@code sgpd} without keys, which tells how far a decoder has to go back. */
  public static byte[] roll() {
    return box("sgpd", u32(0x01000000), ascii("roll"), u32(2), u32(1), u16(1));
  }
}
