package ai.hlsanalyzer.testutil;

import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u16;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Writes MPEG-TS packet by packet and counts them, so that a test can break exactly one rule. */
public final class Transport {

  public static final int MAP = 0x1000;
  public static final int VIDEO = 0x100;
  public static final int AUDIO = 0x101;
  /** Flags of the adaptation field. */
  public static final int CLOCK = 0x10;
  public static final int DISCONTINUITY = 0x80;

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final Map<Integer, Integer> counters = new HashMap<>();

  /** The tables of a program with H.264 and AAC. */
  public static Transport program() {
    return new Transport().pat(MAP).pmt(MAP, VIDEO, stream(0x1B, VIDEO), stream(0x0F, AUDIO));
  }

  /** The same with a picture, sound, and another picture. */
  public static Transport valid() {
    return program().media(VIDEO, 9000, CLOCK, 3).media(AUDIO, 9000, 0, 1).media(VIDEO, 12000, 0, 2);
  }

  public static byte[] stream(int type, int pid) {
    return DrmMedia.stream(type, pid, new byte[0]);
  }

  /** @param maps where the tables of the programs are, which are numbered from 1 */
  public static byte[] association(int... maps) {
    byte[] programs = new byte[0];
    for (int i = 0; i < maps.length; i++) {
      programs = join(programs, u16(i + 1), u16(0xE000 | maps[i]));
    }
    return DrmMedia.checked(new byte[] {0}, u16(0xB000 | programs.length + 9), hex("0001 C1 00 00"), programs);
  }

  /** @param descriptors about the whole program */
  public static byte[] map(int clock, byte[] descriptors, byte[]... streams) {
    byte[] all = join(streams);
    return DrmMedia.checked(new byte[] {2}, u16(0xB000 | descriptors.length + all.length + 13), hex("0001 C1 00 00"), u16(0xE000 | clock),
        u16(0xF000 | descriptors.length), descriptors, all);
  }

  public Transport pat(int... maps) {
    return section(0, association(maps));
  }

  public Transport pmt(int pid, int clock, byte[]... streams) {
    return section(pid, map(clock, new byte[0], streams));
  }

  /** A table in as many packets as it needs. */
  public Transport section(int pid, byte[] table) {
    byte[] all = join(new byte[1], table);
    for (int at = 0; at < all.length; at += 184) {
      byte[] payload = new byte[184];
      Arrays.fill(payload, (byte) 0xFF);
      System.arraycopy(all, at, payload, 0, Math.min(184, all.length - at));
      packet(pid, at == 0, payload);
    }
    return this;
  }

  /** A frame. @param flags of the adaptation field of the first packet, or 0 without one */
  public Transport media(int pid, long time, int flags, int packets) {
    return frame(pid, pid == AUDIO ? 0xC0 : 0xE0, CaptionMedia.time(2, time), flags, packets);
  }

  /** A frame that is shown later than it is decoded. */
  public Transport reordered(int pid, long shown, long decoded, int packets) {
    return frame(pid, 0xE0, join(CaptionMedia.time(3, shown), CaptionMedia.time(1, decoded)), 0, packets);
  }

  /** @param id says what is in it: 0xC0 is audio, 0xE0 video and 0xBD something private */
  public Transport frame(int pid, int id, byte[] times, int flags, int packets) {
    byte[] field = flags == 0 ? new byte[0] : join(new byte[] {(byte) (flags == CLOCK ? 7 : 1), (byte) flags}, flags == CLOCK ? hex("000000007E00") : new byte[0]);
    byte[] head = join(hex("000001"), new byte[] {(byte) id, 0, 0, (byte) 0x80, (byte) (times.length > 5 ? 0xC0 : times.length > 0 ? 0x80 : 0),
        (byte) times.length}, times);
    for (int i = 0; i < packets; i++) {
      byte[] payload = new byte[184 - (i == 0 ? field.length : 0)];
      Arrays.fill(payload, (byte) 0x5A);
      if (i == 0) {
        System.arraycopy(head, 0, payload, 0, head.length);
      }
      packet(pid, i == 0, i == 0 ? field : new byte[0], payload);
    }
    return this;
  }

  /** A packet with nothing but an adaptation field. Its number is that of the packet before it. */
  public Transport idle(int pid, int flags) {
    byte[] field = new byte[184];
    Arrays.fill(field, (byte) 0xFF);
    System.arraycopy(hex("B7 00 000000007E00"), 0, field, 0, 8);
    field[1] = (byte) flags;
    return raw(join(hex("47"), u16(pid), new byte[] {(byte) (0x20 | next(pid) + 15 & 15)}, field));
  }

  public Transport nothing() {
    return raw(Arrays.copyOf(hex("47 1FFF 10"), 188));
  }

  /** As if packets had been lost. */
  public Transport lose(int pid, int packets) {
    counters.put(pid, next(pid) + packets & 15);
    return this;
  }

  /** The last packet once more. */
  public Transport again() {
    byte[] b = out.toByteArray();
    return raw(Arrays.copyOfRange(b, b.length - 188, b.length));
  }

  public Transport raw(byte[] packet) {
    out.writeBytes(packet);
    return this;
  }

  public Transport packet(int pid, boolean start, byte[] payload) {
    return packet(pid, start, new byte[0], payload);
  }

  private Transport packet(int pid, boolean start, byte[] field, byte[] payload) {
    int counter = next(pid);
    counters.put(pid, counter + 1 & 15);
    return raw(join(hex("47"), u16((start ? 0x4000 : 0) | pid), new byte[] {(byte) ((field.length > 0 ? 0x30 : 0x10) | counter)}, field, payload));
  }

  private int next(int pid) {
    return counters.getOrDefault(pid, 0);
  }

  public byte[] bytes() {
    return out.toByteArray();
  }
}
