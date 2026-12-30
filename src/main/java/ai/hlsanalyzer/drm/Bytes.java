package ai.hlsanalyzer.drm;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Reads numbers, identifiers and text from bytes, with the limits of a {@code byte[]}. */
final class Bytes {

  private static final String HEX = "0123456789abcdef";
  private static final String BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

  private Bytes() {}

  static long u32(byte[] b, int at) {
    return (b[at] & 0xFFL) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | b[at + 3] & 0xFF;
  }

  static int u16le(byte[] b, int at) {
    return b[at] & 0xFF | (b[at + 1] & 0xFF) << 8;
  }

  static long u32le(byte[] b, int at) {
    return u16le(b, at) | (long) u16le(b, at + 2) << 16;
  }

  /** Four letters, such as the type of a box. A question mark stands for a byte that is no letter. */
  static String fourCc(byte[] b, int at) {
    String s = new String(b, at, 4, StandardCharsets.ISO_8859_1); // a file can have millions of them
    for (int i = 0; i < 4; i++) {
      if (s.charAt(i) < 0x20 || s.charAt(i) >= 0x7F) {
        s = s.replace(s.charAt(i), '?');
      }
    }
    return s;
  }

  static String hex(byte[] b, int from, int to) {
    StringBuilder s = new StringBuilder();
    for (int i = from; i < to; i++) {
      s.append(HEX.charAt((b[i] & 0xFF) >> 4)).append(HEX.charAt(b[i] & 0xF));
    }
    return s.toString();
  }

  /** 16 bytes as they are written in an identifier: 302f80dd-411e-4886-bca5-bb1f8018a024. */
  static String uuid(byte[] b, int at) {
    return dashes(hex(b, at, at + 16));
  }

  /** The same for a Windows GUID, whose first three fields have their lowest byte first. */
  static String guid(byte[] b) {
    byte[] r = Arrays.copyOf(b, 16);
    int[] order = {3, 2, 1, 0, 5, 4, 7, 6};
    for (int i = 0; i < order.length; i++) {
      r[i] = b[order[i]];
    }
    return uuid(r, 0);
  }

  static String dashes(String hex) {
    return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-"
        + hex.substring(20);
  }

  /** The bytes of a Base64 text, with or without line breaks and the {@code =} at its end; null when it isn't one. */
  static byte[] base64(String text) {
    byte[] out = new byte[text.length() * 3 / 4 + 3];
    int n = 0;
    int bits = 0;
    int have = 0;
    boolean ended = false;
    int digits = 0;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
        continue;
      }
      if (c == '=') {
        ended = true;
        continue;
      }
      int v = BASE64.indexOf(c == '-' ? '+' : c == '_' ? '/' : c);
      if (v < 0 || ended) {
        return null;
      }
      digits++;
      bits = bits << 6 | v;
      have += 6;
      if (have >= 8) {
        have -= 8;
        out[n++] = (byte) (bits >> have);
        bits &= (1 << have) - 1;
      }
    }
    return digits % 4 == 1 ? null : Arrays.copyOf(out, n);
  }

  static byte[] hex(String text) {
    if (text.length() % 2 != 0) {
      return null;
    }
    byte[] out = new byte[text.length() / 2];
    for (int i = 0; i < out.length; i++) {
      int high = digit(text.charAt(2 * i));
      int low = digit(text.charAt(2 * i + 1));
      if (high < 0 || low < 0) {
        return null;
      }
      out[i] = (byte) (high << 4 | low);
    }
    return out;
  }

  private static int digit(char c) {
    return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
  }

  /** Text in UTF-8, or null when it has bytes that no text has, such as an identifier in binary. */
  static String text(byte[] b, int from, int to) {
    StringBuilder s = new StringBuilder();
    for (int i = from; i < to; i++) {
      int c = b[i] & 0xFF;
      int more = c < 0x80 ? 0 : c >= 0xC2 && c < 0xE0 ? 1 : c >= 0xE0 && c < 0xF0 ? 2 : c >= 0xF0 && c < 0xF5 ? 3 : -1;
      if (more < 0 || c < 0x20 || c == 0x7F || i + more >= to && more > 0) {
        return null;
      }
      int point = more == 0 ? c : c & 0x3F >> more;
      for (int k = 0; k < more; k++) {
        int next = b[++i] & 0xFF;
        if ((next & 0xC0) != 0x80) {
          return null;
        }
        point = point << 6 | next & 0x3F;
      }
      boolean tooLong = more == 2 && point < 0x800 || more == 3 && point < 0x10000;
      if (tooLong || point >= 0xD800 && point < 0xE000 || point > 0x10FFFF) {
        return null;
      }
      if (point >= 0x10000) {
        s.append((char) (0xD800 + (point - 0x10000 >> 10))).append((char) (0xDC00 + (point - 0x10000 & 0x3FF)));
      } else {
        s.append((char) point);
      }
    }
    return s.toString();
  }
}
