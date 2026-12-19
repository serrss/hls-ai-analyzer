package ai.hlsanalyzer.fetch;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decides which hosts may be fetched. When the input playlist is on the public internet, URIs it
 * references (variants, segments, init sections, redirects) must not reach private, loopback or
 * link-local addresses: a hostile playlist could otherwise make the tool probe internal services
 * such as cloud metadata endpoints.
 *
 * <p>This resolves host names before each request. It doesn't defend against DNS rebinding between
 * the check and the connection; it closes the straightforward cases.
 */
public final class NetworkPolicy {

  private final boolean blockPrivate;
  private final boolean blockMetadata;
  private final Map<String, Boolean> cache = new ConcurrentHashMap<>();

  private NetworkPolicy(boolean blockPrivate, boolean blockMetadata) {
    this.blockPrivate = blockPrivate;
    this.blockMetadata = blockMetadata;
  }

  /** The same policy, but never to an address where cloud servers hand out credentials. No stream is there. */
  public NetworkPolicy withoutMetadataServices() {
    return new NetworkPolicy(blockPrivate, true);
  }

  /** Allows everything (local input, or the input itself is on a private network). */
  public static NetworkPolicy permissive() {
    return new NetworkPolicy(false, false);
  }

  /** Blocks private, loopback and link-local destinations. */
  public static NetworkPolicy publicOnly() {
    return new NetworkPolicy(true, false);
  }

  /** Public-only when {@code input} is an http(s) URL whose host is public; permissive otherwise. */
  public static NetworkPolicy forInput(URI input) {
    String scheme = input.getScheme() == null ? "" : input.getScheme().toLowerCase();
    if (!(scheme.equals("http") || scheme.equals("https")) || input.getHost() == null) {
      return permissive();
    }
    try {
      for (InetAddress a : InetAddress.getAllByName(input.getHost())) {
        if (isPrivate(a)) {
          return permissive(); // testing a local or internal origin on purpose
        }
      }
      return publicOnly();
    } catch (UnknownHostException e) {
      return publicOnly(); // the fetch will fail anyway; be strict
    }
  }

  public boolean blocksPrivate() {
    return blockPrivate;
  }

  /** Throws when {@code uri} may not be fetched under this policy. */
  public void check(URI uri) throws FetchException {
    if (!blockPrivate && !blockMetadata || uri.getHost() == null) {
      return;
    }
    String host = uri.getHost().toLowerCase();
    Boolean ok = cache.get(host);
    if (ok == null) {
      ok = true;
      try {
        for (InetAddress a : InetAddress.getAllByName(host.replace("[", "").replace("]", ""))) {
          if (blockPrivate && isPrivate(a) || blockMetadata && isMetadataService(a)) {
            ok = false;
            break;
          }
        }
      } catch (UnknownHostException e) {
        // Fail closed, and don't cache: a later lookup might succeed.
        throw new FetchException(uri, "cannot resolve host " + host, null, e);
      }
      cache.put(host, ok);
    }
    if (!ok) {
      throw new FetchException(uri, "refusing to fetch " + host + (blockPrivate ? ": it resolves to a private, loopback or "
          + "link-local address, and the input playlist is public" : ": it resolves to an address where cloud servers keep "
          + "credentials"), null, null);
    }
  }

  /** Link-local addresses in every notation, and two others that clouds use for the same purpose. */
  public static boolean isMetadataService(InetAddress a) {
    byte[] b = a.getAddress();
    int v4 = b.length == 4 ? 0 : embeddedV4(b);
    if (v4 >= 0) {
      int first = b[v4] & 0xFF;
      int second = b[v4 + 1] & 0xFF;
      if (first == 169 && second == 254 || first == 100 && second == 100 && b[v4 + 2] == 100 && (b[v4 + 3] & 0xFF) == 200) {
        return true;
      }
    }
    return a.isLinkLocalAddress() || b.length == 16 && (b[0] & 0xFF) == 0xFD && b[1] == 0 && b[2] == 0x0E && (b[3] & 0xFF) == 0xC2
        && zero(b, 4, 14) && b[14] == 0x02 && b[15] == 0x54;
  }

  /** Where an IPv6 address has an IPv4 address in it, or -1. */
  private static int embeddedV4(byte[] b) {
    if (zero(b, 0, 10) && (b[10] == (byte) 0xFF && b[11] == (byte) 0xFF || b[10] == 0 && b[11] == 0)) {
      return 12; // IPv4-mapped ::ffff:a.b.c.d and IPv4-compatible ::a.b.c.d
    }
    if (b[0] == 0x00 && b[1] == 0x64 && b[2] == (byte) 0xFF && b[3] == (byte) 0x9B && zero(b, 4, 12)) {
      return 12; // NAT64 64:ff9b::/96
    }
    return b[0] == 0x20 && b[1] == 0x02 ? 2 : -1; // 6to4 2002::/16
  }

  /**
   * True when {@code host} is clearly not on the public internet, judged by the name or literal
   * address alone. Never resolves names, so it can be used on every URI of a playlist.
   */
  public static boolean isInternalHost(String host) {
    if (host == null || host.isEmpty()) {
      return false;
    }
    String h = host.toLowerCase(Locale.ROOT).replace("[", "").replace("]", "");
    if (h.endsWith(".")) {
      h = h.substring(0, h.length() - 1); // "localhost." is the same name, written as fully qualified
    }
    if (h.matches("[0-9.]+") || h.contains(":")) {
      try {
        return isPrivate(InetAddress.getByName(h)); // a literal address: no lookup
      } catch (UnknownHostException e) {
        return false;
      }
    }
    return !h.contains(".") || INTERNAL_SUFFIXES.stream().anyMatch(h::endsWith);
  }

  /** Names that never resolve on the public internet (RFC 6761, RFC 6762, RFC 8375, ICANN's .internal). */
  private static final List<String> INTERNAL_SUFFIXES =
      List.of(".localhost", ".local", ".internal", ".home.arpa", ".lan", ".intranet", ".corp");

  static boolean isPrivate(InetAddress a) {
    if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
        || a.isMulticastAddress()) {
      return true;
    }
    byte[] b = a.getAddress();
    if (a instanceof Inet4Address) {
      return isNonPublicV4(b, 0);
    }
    if (a instanceof Inet6Address) {
      if ((b[0] & 0xFE) == 0xFC) {
        return true; // unique local fc00::/7
      }
      int v4 = embeddedV4(b);
      if (v4 >= 0) {
        return isNonPublicV4(b, v4);
      }
      if (b[0] == 0x20 && b[1] == 0x01 && b[2] == 0 && b[3] == 0) {
        return true; // Teredo 2001::/32 (embedded address is obfuscated; block outright)
      }
    }
    return false;
  }

  /** IPv4 ranges that are not ordinary public unicast (RFC 6890 special-purpose registry). */
  static boolean isNonPublicV4(byte[] b, int o) {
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

  private static boolean zero(byte[] b, int from, int to) {
    for (int i = from; i < to; i++) {
      if (b[i] != 0) {
        return false;
      }
    }
    return true;
  }
}
