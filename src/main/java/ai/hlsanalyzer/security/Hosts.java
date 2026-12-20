package ai.hlsanalyzer.security;

import java.util.List;
import java.util.Locale;

/** Tells private hosts from public ones by their name or address. Never looks anything up. */
public final class Hosts {

  /** Names that never resolve on the public internet (RFC 6761, RFC 6762, RFC 8375, ICANN's .internal). */
  private static final List<String> INTERNAL_SUFFIXES =
      List.of(".localhost", ".local", ".internal", ".home.arpa", ".lan", ".intranet", ".corp");

  private Hosts() {}

  /** True when {@code host} is clearly not on the public internet, judged by the name or literal address alone. */
  public static boolean isInternal(String host) {
    if (host == null || host.isEmpty()) {
      return false;
    }
    String h = host.toLowerCase(Locale.ROOT).replace("[", "").replace("]", "");
    if (h.endsWith(".")) {
      h = h.substring(0, h.length() - 1); // "localhost." is the same name, written as fully qualified
    }
    if (h.matches("[0-9.]+") || h.contains(":")) {
      byte[] address = h.contains(":") ? v6(h) : v4(h);
      return address != null && isPrivate(address);
    }
    return !h.contains(".") || INTERNAL_SUFFIXES.stream().anyMatch(h::endsWith);
  }

  /** True for private, loopback, link-local, multicast and reserved addresses of 4 or 16 bytes. */
  public static boolean isPrivate(byte[] b) {
    if (b.length == 4) {
      return isNonPublicV4(b, 0);
    }
    int first = b[0] & 0xFF;
    if (first == 0xFF || (first & 0xFE) == 0xFC || first == 0xFE && (b[1] & 0x80) != 0) {
      return true; // multicast ff00::/8, unique local fc00::/7, link-local fe80::/10 and the old site-local fec0::/10
    }
    int v4 = embeddedV4(b); // also ::1 and ::
    if (v4 >= 0) {
      return isNonPublicV4(b, v4);
    }
    return first == 0x20 && b[1] == 0x01 && b[2] == 0 && b[3] == 0; // Teredo 2001::/32 (the address in it is obfuscated)
  }

  /** Where an IPv6 address has an IPv4 address in it, or -1. */
  public static int embeddedV4(byte[] b) {
    if (zero(b, 0, 10) && (b[10] == (byte) 0xFF && b[11] == (byte) 0xFF || b[10] == 0 && b[11] == 0)) {
      return 12; // IPv4-mapped ::ffff:a.b.c.d and IPv4-compatible ::a.b.c.d
    }
    if (b[0] == 0x00 && b[1] == 0x64 && b[2] == (byte) 0xFF && b[3] == (byte) 0x9B && zero(b, 4, 12)) {
      return 12; // NAT64 64:ff9b::/96
    }
    return b[0] == 0x20 && b[1] == 0x02 ? 2 : -1; // 6to4 2002::/16
  }

  /** True when the bytes from {@code from} up to {@code to} are all zero. */
  public static boolean zero(byte[] b, int from, int to) {
    for (int i = from; i < to; i++) {
      if (b[i] != 0) {
        return false;
      }
    }
    return true;
  }

  /** IPv4 ranges that are not ordinary public unicast (RFC 6890 special-purpose registry). */
  private static boolean isNonPublicV4(byte[] b, int o) {
    int a0 = b[o] & 0xFF;
    int a1 = b[o + 1] & 0xFF;
    int a2 = b[o + 2] & 0xFF;
    return a0 == 0                                   // 0.0.0.0/8 "this network"
        || a0 == 10                                  // 10/8 private
        || a0 == 127                                 // loopback
        || (a0 == 100 && a1 >= 64 && a1 <= 127)      // 100.64/10 CGNAT
        || (a0 == 169 && a1 == 254)                  // link-local, cloud metadata
        || (a0 == 172 && a1 >= 16 && a1 <= 31)       // 172.16/12 private
        || (a0 == 192 && a1 == 0 && (a2 == 0 || a2 == 2)) // 192.0.0/24 IETF, 192.0.2/24 TEST-NET-1
        || (a0 == 192 && a1 == 168)                  // 192.168/16 private
        || (a0 == 198 && (a1 == 18 || a1 == 19))     // 198.18/15 benchmarking
        || (a0 == 198 && a1 == 51 && a2 == 100)      // TEST-NET-2
        || (a0 == 203 && a1 == 0 && a2 == 113)       // TEST-NET-3
        || a0 >= 224;                                // multicast, reserved, broadcast
  }

  /** Up to four numbers, of which the last one fills the rest: 127.1 is 127.0.0.1. Null when it isn't an address. */
  static byte[] v4(String text) {
    String[] parts = text.split("\\.", -1);
    if (parts.length > 4) {
      return null;
    }
    byte[] out = new byte[4];
    for (int i = 0; i < parts.length; i++) {
      int bytes = i == parts.length - 1 ? 4 - i : 1;
      if (!parts[i].matches("[0-9]{1,10}") || Long.parseLong(parts[i]) >= 1L << 8 * bytes) {
        return null;
      }
      long n = Long.parseLong(parts[i]);
      for (int k = 0; k < bytes; k++) {
        out[i + k] = (byte) (n >> 8 * (bytes - 1 - k));
      }
    }
    return out;
  }

  /** Null when it isn't an address. A zone (%eth0) is ignored. */
  static byte[] v6(String text) {
    String address = text.contains("%") ? text.substring(0, text.indexOf('%')) : text;
    int gap = address.indexOf("::");
    byte[] head = groups(gap < 0 ? address : address.substring(0, gap));
    byte[] tail = groups(gap < 0 ? "" : address.substring(gap + 2));
    if (head == null || tail == null || (gap < 0 ? head.length != 16 : head.length + tail.length > 14)) {
      return null;
    }
    byte[] out = new byte[16];
    System.arraycopy(head, 0, out, 0, head.length);
    System.arraycopy(tail, 0, out, 16 - tail.length, tail.length);
    return out;
  }

  private static byte[] groups(String text) {
    if (text.isEmpty()) {
      return new byte[0];
    }
    String[] parts = text.split(":", -1);
    boolean dotted = parts[parts.length - 1].contains(".");
    if (parts.length > 8) {
      return null;
    }
    byte[] out = new byte[2 * parts.length + (dotted ? 2 : 0)];
    for (int i = 0; i < parts.length; i++) {
      if (dotted && i == parts.length - 1) {
        byte[] v4 = parts[i].matches("[0-9]+(\\.[0-9]+){3}") ? v4(parts[i]) : null;
        if (v4 == null) {
          return null;
        }
        System.arraycopy(v4, 0, out, 2 * i, 4);
      } else if (parts[i].matches("[0-9a-f]{1,4}")) {
        int n = Integer.parseInt(parts[i], 16);
        out[2 * i] = (byte) (n >> 8);
        out[2 * i + 1] = (byte) n;
      } else {
        return null;
      }
    }
    return out;
  }
}
