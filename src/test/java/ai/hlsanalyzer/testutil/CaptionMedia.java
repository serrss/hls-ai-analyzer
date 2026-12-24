package ai.hlsanalyzer.testutil;

import static ai.hlsanalyzer.testutil.DrmMedia.ascii;
import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u16;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Builds segments with closed captions or IMSC subtitles. The pictures can't be decoded, only their messages are real. */
public final class CaptionMedia {

  /** Units in a second, in MPEG-TS and in all tracks. */
  public static final int TIMESCALE = 90_000;
  /** Shows what follows as soon as it is complete, which is how most programs are captioned. */
  public static final int POP_ON = 0x20;
  /** Text pages, which aren't captions. */
  public static final int TEXT_MODE = 0x2A;

  /** @param shown when, in units of the timescale */
  public record Sample(long decoded, long shown, long duration, byte[] data) {}

  private CaptionMedia() {}

  // ---------------------------------------------------------------- captions

  /** Two characters of CEA-608 in field 1 or 2. */
  public static byte[] analog(int field, int a, int b) {
    return new byte[] {(byte) (0xFC + field - 1), (byte) a, (byte) b};
  }

  /** A command for CC1 to CC4. */
  public static byte[] command(int channel, int command) {
    return analog(channel < 3 ? 1 : 2, (channel < 3 ? 0x14 : 0x15) + (channel % 2 == 0 ? 8 : 0), command);
  }

  /** What encoders send when nobody speaks. */
  public static byte[] silence() {
    return hex("FC 80 80 FD 80 80 FA 00 00");
  }

  /** Text for one of CC1 to CC4, with its command. */
  public static byte[] analogText(int channel) {
    return join(command(channel, POP_ON), analog(channel < 3 ? 1 : 2, 'H', 'I'));
  }

  /** A packet of CEA-708 for one service. */
  public static byte[] digital(int service, byte[] block) {
    byte[] head = service < 7 ? new byte[] {(byte) (service << 5 | block.length)} : new byte[] {(byte) (7 << 5 | block.length), (byte) service};
    byte[] body = join(head, block);
    int size = (body.length + 2) / 2;
    byte[] packet = Arrays.copyOf(join(new byte[] {(byte) size}, body), size * 2);
    byte[] out = new byte[0];
    for (int i = 0; i < packet.length; i += 2) {
      out = join(out, new byte[] {(byte) (i == 0 ? 0xFF : 0xFE), packet[i], packet[i + 1]});
    }
    return out;
  }

  /** A picture with captions in front of it, as H.264 or HEVC. */
  public static byte[] picture(boolean hevc, byte[]... captions) {
    byte[] cc = join(captions);
    byte[] payload = join(hex("B5 0031 47413934 03"), new byte[] {(byte) (0x40 | cc.length / 3), (byte) 0xFF}, cc, hex("FF"));
    byte[] message = escape(join(new byte[] {4, (byte) payload.length}, payload, hex("80")));
    return join(hex("00000001"), hex(hevc ? "4E 01" : "06"), message, plain(hevc));
  }

  /** A picture without captions. */
  public static byte[] plain(boolean hevc) {
    byte[] slice = new byte[300];
    Arrays.fill(slice, (byte) 0x5A);
    return join(hex("00000001"), hex(hevc ? "26 01" : "65"), slice);
  }

  /** Video never has two zeros and a number below 4 in it. */
  private static byte[] escape(byte[] b) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int zeros = 0;
    for (byte v : b) {
      if (zeros >= 2 && v >= 0 && v <= 3) {
        out.write(3);
        zeros = 0;
      }
      zeros = v == 0 ? zeros + 1 : 0;
      out.write(v);
    }
    return out.toByteArray();
  }

  /** Pictures that are shown in the order of the file. */
  public static Sample[] inOrder(byte[]... pictures) {
    Sample[] out = new Sample[pictures.length];
    for (int i = 0; i < out.length; i++) {
      out[i] = new Sample(i * 3000L, i * 3000L, 3000, pictures[i]);
    }
    return out;
  }

  // ---------------------------------------------------------------- MPEG-TS

  public static byte[] ts(boolean hevc, byte[]... pictures) {
    return ts(hevc, inOrder(pictures));
  }

  public static byte[] ts(boolean hevc, Sample... pictures) {
    byte[] clock = new byte[188];
    Arrays.fill(clock, (byte) 0xFF);
    byte[] start = hex("47 0101 20 B7 10 000000007E00"); // no payload, so it doesn't count
    System.arraycopy(start, 0, clock, 0, start.length);
    byte[] out = join(DrmMedia.tables(hevc ? 0x24 : 0x1B), clock);
    int counter = 0;
    for (Sample s : pictures) {
      byte[] packet = s.shown() == s.decoded() ? join(hex("000001 E0 0000 80 80 05"), time(2, s.shown()), s.data())
          : join(hex("000001 E0 0000 80 C0 0A"), time(3, s.shown()), time(1, s.decoded()), s.data());
      for (int at = 0; at < packet.length; counter++) {
        int size = Math.min(184, packet.length - at);
        if (size == 183) {
          size = 182; // one byte is too little for a field with flags
        }
        byte[] fill = new byte[184 - size];
        if (fill.length > 0) {
          Arrays.fill(fill, (byte) 0xFF);
          fill[0] = (byte) (fill.length - 1);
          fill[1] = 0;
        }
        out = join(out, new byte[] {0x47}, u16((at == 0 ? 0x4000 : 0) | 0x101), new byte[] {(byte) ((fill.length > 0 ? 0x30 : 0x10) | counter & 15)}, fill,
            Arrays.copyOfRange(packet, at, at + size));
        at += size;
      }
    }
    return out;
  }

  /** A timestamp of 33 bits. @param mark says which one it is */
  public static byte[] time(int mark, long t) {
    return new byte[] {(byte) (mark << 4 | t >> 29 & 0x0E | 1), (byte) (t >> 22), (byte) (t >> 14 | 1), (byte) (t >> 7), (byte) (t << 1 | 1)};
  }

  // ---------------------------------------------------------------- fMP4

  /** @param handler such as vide, @param format such as avc1 */
  public static byte[] track(int id, String handler, String format) {
    return box("trak", box("tkhd", u32(0), u32(0), u32(0), u32(id), new byte[68]), box("mdia", box("mdhd", u32(0), u32(0), u32(0), u32(TIMESCALE), u32(0), u32(0)),
        box("hdlr", u32(0), u32(0), ascii(handler), new byte[13]),
        box("minf", box("stbl", box("stsd", u32(0), u32(1), DrmMedia.entry(handler, format))))));
  }

  /** A segment in which each track has its samples: the first for track 1 and so on. */
  public static byte[] segment(Sample[]... tracks) {
    byte[] moof = moof(0, tracks);
    byte[] media = new byte[0];
    for (Sample[] t : tracks) {
      for (Sample s : t) {
        media = join(media, s.data());
      }
    }
    return join(moof(moof.length + 8, tracks), box("mdat", media));
  }

  private static byte[] moof(int media, Sample[]... tracks) {
    byte[] trafs = new byte[0];
    int at = media;
    for (int i = 0; i < tracks.length; i++) {
      byte[] run = join(u32(0x01000B01), u32(tracks[i].length), u32(at));
      for (Sample s : tracks[i]) {
        run = join(run, u32(s.duration()), u32(s.data().length), u32(s.shown() - s.decoded()));
        at += s.data().length;
      }
      trafs = join(trafs, box("traf", box("tfhd", u32(0x020000), u32(i + 1)), box("tfdt", u32(0x01000000), u32(tracks[i][0].decoded() >> 32),
          u32(tracks[i][0].decoded())), box("trun", run)));
    }
    return box("moof", box("mfhd", u32(0), u32(1)), trafs);
  }

  // ---------------------------------------------------------------- IMSC

  public static byte[] imscInit() {
    return DrmMedia.init(track(1, "subt", "stpp"));
  }

  /** One document that plays from {@code from} for {@code seconds}. */
  public static byte[] imsc(double from, double seconds, String document) {
    return imsc(from, seconds, document.getBytes(StandardCharsets.UTF_8));
  }

  public static byte[] imsc(double from, double seconds, byte[] document) {
    long start = Math.round(from * TIMESCALE);
    return segment(new Sample[] {new Sample(start, start, Math.round(seconds * TIMESCALE), document)});
  }

  /** A TTML document. @param attributes of the root element, @param body what is in its body */
  public static String ttml(String attributes, String body) {
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:ttp=\"http://www.w3.org/ns/ttml#parameter\" "
        + "xmlns:tts=\"http://www.w3.org/ns/ttml#styling\" xml:lang=\"en\" " + attributes + "><head><styling><style xml:id=\"s1\" tts:color=\"white\"/></styling>"
        + "<layout><region xml:id=\"r1\" tts:origin=\"10% 80%\"/></layout></head><body><div>" + body + "</div></body></tt>";
  }
}
