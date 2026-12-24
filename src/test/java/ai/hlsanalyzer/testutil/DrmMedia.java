package ai.hlsanalyzer.testutil;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/**
 * Builds what says how media is encrypted: boxes of fMP4, tables of MPEG-TS, and the data of DRM systems. Nothing in it can be
 * decoded, and all identifiers are made up.
 */
public final class DrmMedia {

  public static final String WIDEVINE = "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed";
  public static final String PLAYREADY = "9a04f079-9840-4286-ab92-e65be0885f95";
  public static final String FAIRPLAY = "94ce86fb-07ff-4f43-adb8-93d2fa968ca2";
  public static final String COMMON = "1077efec-c0b2-4d02-ace3-3c1e52e2fb4b";

  public static final String KEY_A = "a0a1a2a3-b0b1-c0c1-d0d1-e0e1e2e3e4e5";
  public static final String KEY_B = "0b1b2b3b-4b5b-6b7b-8b9b-abbbcbdbebfb";
  public static final String KEY_C = "0c1c2c3c-4c5c-6c7c-8c9c-acbcccdcecfc";

  private DrmMedia() {}

  // ---------------------------------------------------------------- bytes

  public static byte[] join(byte[]... parts) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (byte[] p : parts) {
      out.writeBytes(p);
    }
    return out.toByteArray();
  }

  /** Hexadecimal digits; spaces and dashes are only for the reader. */
  public static byte[] hex(String digits) {
    String s = digits.replace(" ", "").replace("-", "");
    byte[] b = new byte[s.length() / 2];
    for (int i = 0; i < b.length; i++) {
      b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
    }
    return b;
  }

  public static byte[] u16(int v) {
    return new byte[] {(byte) (v >> 8), (byte) v};
  }

  public static byte[] u32(long v) {
    return new byte[] {(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v};
  }

  public static byte[] ascii(String s) {
    return s.getBytes(StandardCharsets.US_ASCII);
  }

  public static byte[] cut(byte[] b, int length) {
    return Arrays.copyOf(b, length);
  }

  public static String base64(byte[] b) {
    return Base64.getEncoder().encodeToString(b);
  }

  // ---------------------------------------------------------------- data of DRM systems

  public static byte[] box(String type, byte[]... parts) {
    byte[] body = join(parts);
    return join(u32(body.length + 8), ascii(type), body);
  }

  public static byte[] pssh(String system, byte[] data) {
    return box("pssh", u32(0), hex(system), u32(data.length), data);
  }

  /** Version 1, which lists the keys itself. */
  public static byte[] pssh(String system, byte[] data, String... keyIds) {
    return box("pssh", u32(0x01000000), hex(system), u32(keyIds.length), hex(String.join("", keyIds)), u32(data.length), data);
  }

  /** A number in a protocol buffer. */
  public static byte[] field(int number, long value) {
    return join(varint(number << 3), varint(value));
  }

  /** Bytes or text in a protocol buffer. */
  public static byte[] field(int number, byte[] value) {
    return join(varint(number << 3 | 2), varint(value.length), value);
  }

  public static byte[] varint(long value) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    long v = value;
    while ((v & ~0x7FL) != 0) {
      out.write((int) (v & 0x7F | 0x80));
      v >>>= 7;
    }
    out.write((int) v);
    return out.toByteArray();
  }

  public static byte[] scheme(String fourCc) {
    byte[] b = ascii(fourCc);
    return field(9, (b[0] & 0xFFL) << 24 | (b[1] & 0xFF) << 16 | (b[2] & 0xFF) << 8 | b[3] & 0xFF);
  }

  /** A Widevine box. @param scheme the encryption it names, or null */
  public static byte[] widevine(String scheme, String... keyIds) {
    byte[] data = new byte[0];
    for (String id : keyIds) {
      data = join(data, field(2, hex(id)));
    }
    return pssh(WIDEVINE, scheme == null ? data : join(data, scheme(scheme)));
  }

  /** A PlayReady Object with one record. */
  public static byte[] playReadyObject(String xml) {
    return playReadyObject(record(1, xml.getBytes(StandardCharsets.UTF_16LE)));
  }

  public static byte[] playReadyObject(byte[]... records) {
    byte[] body = join(records);
    return join(le(body.length + 6, 4), le(records.length, 2), body);
  }

  public static byte[] record(int type, byte[] value) {
    return join(le(type, 2), le(value.length, 2), value);
  }

  private static byte[] le(long v, int bytes) {
    byte[] b = new byte[bytes];
    for (int i = 0; i < bytes; i++) {
      b[i] = (byte) (v >> 8 * i);
    }
    return b;
  }

  public static String header(String version, String data) {
    return "<WRMHEADER xmlns=\"http://schemas.microsoft.com/DRM/2007/03/PlayReadyHeader\" version=\"" + version + "\"><DATA>" + data
        + "</DATA></WRMHEADER>";
  }

  /** A KID as PlayReady writes it: the first three fields of the identifier have their lowest byte first. */
  public static String kid(String keyId) {
    byte[] b = hex(keyId);
    return base64(new byte[] {b[3], b[2], b[1], b[0], b[5], b[4], b[7], b[6], b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15]});
  }

  /** A PlayReady Object with a header of version 4.3. @param algorithm AESCTR or AESCBC */
  public static byte[] playReady(String algorithm, String... keyIds) {
    StringBuilder kids = new StringBuilder();
    for (String id : keyIds) {
      kids.append("<KID ALGID=\"").append(algorithm).append("\" VALUE=\"").append(kid(id)).append("\"></KID>");
    }
    return playReadyObject(header("4.3.0.0", "<PROTECTINFO><KIDS>" + kids + "</KIDS></PROTECTINFO>"));
  }

  // ---------------------------------------------------------------- EXT-X-KEY

  public static String data(byte[] b) {
    return "data:text/plain;base64," + base64(b);
  }

  /** The attributes of a key. @param more further attributes, or an empty text */
  public static String key(String method, String keyFormat, String uri, String more) {
    return "METHOD=" + method + ",URI=\"" + uri + "\",KEYFORMAT=\"" + keyFormat + "\",KEYFORMATVERSIONS=\"1\""
        + (more.isEmpty() ? "" : "," + more);
  }

  public static String widevineKey(String method, byte[] pssh) {
    return "#EXT-X-KEY:" + key(method, "urn:uuid:" + WIDEVINE, data(pssh), "");
  }

  public static String playReadyKey(String method, byte[] object) {
    return "#EXT-X-KEY:" + key(method, "com.microsoft.playready", data(object), "");
  }

  public static String fairPlayKey(String method) {
    return "#EXT-X-KEY:" + key(method, "com.apple.streamingkeydelivery", "skd://key", "");
  }

  public static String keyIdAttribute(String keyId) {
    return "KEYID=0x" + keyId.replace("-", "").toUpperCase(java.util.Locale.ROOT);
  }

  // ---------------------------------------------------------------- fMP4

  /** A sample entry of a track that isn't encrypted. @param handler vide, soun or text */
  public static byte[] entry(String handler, String type, byte[]... boxes) {
    int fields = handler.equals("vide") ? 78 : handler.equals("soun") ? 28 : 8;
    byte[] fixed = new byte[fields];
    fixed[7] = 1; // data reference index
    return box(type, fixed, join(boxes));
  }

  /** {@code sinf}: what the samples are encrypted with. */
  public static byte[] sinf(String format, String scheme, byte[] tenc) {
    return box("sinf", box("frma", ascii(format)), box("schm", u32(0), ascii(scheme), u32(0x10000)), box("schi", tenc));
  }

  public static byte[] tenc(String keyId) {
    return box("tenc", u32(0), hex("0000 01 08"), hex(keyId));
  }

  /** Version 1 with a pattern: {@code 0x19} leaves 9 blocks out after each encrypted one. */
  public static byte[] tenc(String keyId, int pattern) {
    return box("tenc", u32(0x01000000), new byte[] {0, (byte) pattern, 1, 0}, hex(keyId), hex("10"), new byte[16]);
  }

  public static byte[] encryptedVideo(String scheme, String keyId) {
    return entry("vide", "encv", sinf("avc1", scheme, scheme.equals("cbcs") ? tenc(keyId, 0x19) : tenc(keyId)));
  }

  public static byte[] encryptedAudio(String scheme, String keyId) {
    return entry("soun", "enca", sinf("mp4a", scheme, scheme.equals("cbcs") ? tenc(keyId, 0) : tenc(keyId)));
  }

  public static byte[] clearVideo() {
    return entry("vide", "avc1", box("avcC", new byte[4]));
  }

  public static byte[] clearAudio() {
    return entry("soun", "mp4a", box("esds", new byte[4]));
  }

  public static byte[] track(int id, String handler, byte[]... entries) {
    return track(id, handler, new byte[0], entries);
  }

  /** @param groups boxes that follow the sample entries in {@code stbl} */
  public static byte[] track(int id, String handler, byte[] groups, byte[][] entries) {
    return box("trak", box("tkhd", u32(0), u32(0), u32(0), u32(id), new byte[68]), box("mdia", box("mdhd", new byte[24]),
        box("hdlr", u32(0), u32(0), ascii(handler), new byte[13]),
        box("minf", box("stbl", box("stsd", u32(0), u32(entries.length), join(entries)), groups))));
  }

  /** The sample entry that a track uses when its fragments don't say it. */
  public static byte[] trex(int id, int description) {
    return box("trex", u32(0), u32(id), u32(description), new byte[12]);
  }

  /** An initialization section with the usual order of boxes. Its tracks are numbered from 1 and use their first sample entry. */
  public static byte[] init(byte[]... tracks) {
    byte[] defaults = new byte[0];
    for (int i = 1; i <= tracks.length; i++) {
      defaults = join(defaults, trex(i, 1));
    }
    return join(box("ftyp", ascii("iso6"), u32(0)), box("moov", box("mvhd", new byte[100]), join(tracks), box("mvex", defaults)));
  }

  /** The samples of a track, which begin at 0. @param description the sample entry they use, or 0 for the usual one */
  public static byte[] traf(int id, int description, byte[]... more) {
    return box("traf", description == 0 ? box("tfhd", u32(0x020000), u32(id)) : box("tfhd", u32(0x020002), u32(id), u32(description)),
        box("tfdt", u32(0x01000000), new byte[8]), join(more));
  }

  public static byte[] segment(byte[]... trafs) {
    return join(box("moof", box("mfhd", u32(0), u32(1)), join(trafs)), box("mdat", new byte[16]));
  }

  /** Sample groups with their own keys. */
  public static byte[] keyGroups(String keyId) {
    return box("sgpd", u32(0x01000000), ascii("seig"), u32(20), u32(1), hex("0000 01 08"), hex(keyId));
  }

  /** A real initialization section with H.264 and AAC, but its sample entries say that the samples are encrypted. */
  public static byte[] encrypt(byte[] init, String scheme, String keyId) {
    byte[] out = new byte[0];
    for (int at = 0; at < init.length;) {
      int size = (init[at] & 0xFF) << 24 | (init[at + 1] & 0xFF) << 16 | (init[at + 2] & 0xFF) << 8 | init[at + 3] & 0xFF;
      String type = new String(init, at + 4, 4, StandardCharsets.US_ASCII);
      byte[] body = Arrays.copyOfRange(init, at + 8, at + size);
      out = join(out, switch (type) {
        case "moov", "trak", "mdia", "minf", "stbl" -> box(type, encrypt(body, scheme, keyId));
        case "stsd" -> box(type, cut(body, 8), encrypt(Arrays.copyOfRange(body, 8, body.length), scheme, keyId));
        case "avc1" -> box("encv", body, sinf(type, scheme, tenc(keyId)));
        case "mp4a" -> box("enca", body, sinf(type, scheme, tenc(keyId)));
        default -> box(type, body);
      });
      at += size;
    }
    return out;
  }

  /** A real segment whose samples get initialization vectors, as if they were encrypted. The samples stay as they are. */
  public static byte[] seal(byte[] segment) {
    byte[] out = new byte[0];
    for (int at = 0; at < segment.length;) {
      int size = ByteBuffer.wrap(segment).getInt(at);
      byte[] whole = Arrays.copyOfRange(segment, at, at + size);
      boolean moof = new String(whole, 4, 4, StandardCharsets.US_ASCII).equals("moof");
      out = join(out, moof ? moof(whole, moof(whole, 0).length - size) : whole);
      at += size;
    }
    return out;
  }

  /** @param longer by how much the box grows, which moves the samples behind it */
  private static byte[] moof(byte[] box, int longer) {
    byte[] out = new byte[0];
    ByteBuffer b = ByteBuffer.wrap(box);
    int samples = 0;
    for (int at = 8; at < box.length;) {
      int size = b.getInt(at);
      byte[] inner = Arrays.copyOfRange(box, at, at + size);
      switch (new String(inner, 4, 4, StandardCharsets.US_ASCII)) {
        case "traf" -> inner = moof(inner, longer);
        case "trun" -> {
          samples += b.getInt(at + 12);
          ByteBuffer.wrap(inner).putInt(16, b.getInt(at + 16) + longer); // both files have a data offset
        }
        default -> {
          // stays as it is
        }
      }
      out = join(out, inner);
      at += size;
    }
    String type = new String(box, 4, 4, StandardCharsets.US_ASCII);
    return type.equals("traf") ? box(type, out, box("senc", u32(0), u32(samples), new byte[8 * samples])) : box(type, out);
  }

  // ---------------------------------------------------------------- MPEG-TS

  /** The tables of a program with streams of these types, and a packet for each stream. The first one has the clock. */
  public static byte[] ts(int... types) {
    byte[] out = tables(types);
    for (int i = 0; i < types.length; i++) {
      boolean clock = i == 0;
      byte[] field = clock ? hex("07 10 000000007E00") : hex("01 00");
      byte[] media = new byte[184 - field.length];
      Arrays.fill(media, (byte) 0x5A);
      boolean video = types[i] == 0x1B || types[i] == 0x24 || types[i] == 0xDB;
      byte[] start = hex("000001" + (video ? "E0" : "C0") + "0000 80 80 05 21 00 01 00 01");
      System.arraycopy(start, 0, media, 0, start.length);
      out = join(out, new byte[] {0x47}, u16(0x4000 | 0x101 + i), hex("30"), field, media);
    }
    return out;
  }

  /** A program association table, and a program map table with streams of these types. */
  public static byte[] tables(int... types) {
    byte[] streams = new byte[0];
    for (int i = 0; i < types.length; i++) {
      streams = join(streams, stream(types[i], 0x101 + i, new byte[0]));
    }
    return join(pat(0x100), packet(0x100, pmt(new byte[0], streams)));
  }

  public static byte[] stream(int type, int pid, byte[] descriptors) {
    return join(new byte[] {(byte) type}, u16(0xE000 | pid), u16(0xF000 | descriptors.length), descriptors);
  }

  public static byte[] pat(int map) {
    byte[] programs = join(u16(1), u16(0xE000 | map));
    return packet(0, checked(new byte[] {0}, u16(0xB000 | programs.length + 9), hex("0001 C1 00 00"), programs));
  }

  /** @param descriptors what is said about the whole program */
  public static byte[] pmt(byte[] descriptors, byte[] streams) {
    return checked(new byte[] {2}, u16(0xB000 | descriptors.length + streams.length + 13), hex("0001 C1 00 00 E101"),
        u16(0xF000 | descriptors.length), descriptors, streams);
  }

  /** A table with its checksum, CRC-32/MPEG-2, behind it. */
  public static byte[] checked(byte[]... parts) {
    byte[] table = join(parts);
    int crc = -1;
    for (byte v : table) {
      for (int bit = 7; bit >= 0; bit--) {
        boolean odd = (crc < 0) != ((v >> bit & 1) != 0);
        crc = crc << 1 ^ (odd ? 0x04C11DB7 : 0);
      }
    }
    return join(table, u32(crc));
  }

  /** One packet that starts with a section. */
  public static byte[] packet(int pid, byte[] section) {
    byte[] b = new byte[188];
    Arrays.fill(b, (byte) 0xFF);
    byte[] start = join(new byte[] {0x47}, u16(0x4000 | pid), hex("10 00"), section);
    System.arraycopy(start, 0, b, 0, start.length);
    return b;
  }
}
