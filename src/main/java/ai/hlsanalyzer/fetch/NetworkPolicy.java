package ai.hlsanalyzer.fetch;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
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
  private final Map<String, Boolean> cache = new ConcurrentHashMap<>();

  private NetworkPolicy(boolean blockPrivate) {
    this.blockPrivate = blockPrivate;
  }

  /** Allows everything (local input, or the input itself is on a private network). */
  public static NetworkPolicy permissive() {
    return new NetworkPolicy(false);
  }

  /** Blocks private, loopback and link-local destinations. */
  public static NetworkPolicy publicOnly() {
    return new NetworkPolicy(true);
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
    if (!blockPrivate || uri.getHost() == null) {
      return;
    }
    String host = uri.getHost().toLowerCase();
    Boolean ok = cache.get(host);
    if (ok == null) {
      ok = true;
      try {
        for (InetAddress a : InetAddress.getAllByName(host.replace("[", "").replace("]", ""))) {
          if (isPrivate(a)) {
            ok = false;
            break;
          }
        }
      } catch (UnknownHostException e) {
        ok = true; // let the request fail with a normal DNS error
      }
      cache.put(host, ok);
    }
    if (!ok) {
      throw new FetchException(uri, "refusing to fetch " + host + ": it resolves to a private, loopback or "
          + "link-local address, and the input playlist is public", null, null);
    }
  }

  static boolean isPrivate(InetAddress a) {
    if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
        || a.isMulticastAddress()) {
      return true;
    }
    byte[] b = a.getAddress();
    if (a instanceof Inet4Address) {
      int first = b[0] & 0xFF;
      int second = b[1] & 0xFF;
      return first == 0 || (first == 100 && second >= 64 && second <= 127); // 0/8, CGNAT 100.64/10
    }
    if (a instanceof Inet6Address) {
      return (b[0] & 0xFE) == 0xFC; // unique local fc00::/7
    }
    return false;
  }
}
