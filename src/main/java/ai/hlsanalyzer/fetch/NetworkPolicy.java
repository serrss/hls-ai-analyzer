package ai.hlsanalyzer.fetch;

import ai.hlsanalyzer.security.Hosts;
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
        if (Hosts.isPrivate(a.getAddress())) {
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
          if (blockPrivate && Hosts.isPrivate(a.getAddress()) || blockMetadata && isMetadataService(a)) {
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
    int v4 = b.length == 4 ? 0 : Hosts.embeddedV4(b);
    if (v4 >= 0) {
      int first = b[v4] & 0xFF;
      int second = b[v4 + 1] & 0xFF;
      if (first == 169 && second == 254 || first == 100 && second == 100 && b[v4 + 2] == 100 && (b[v4 + 3] & 0xFF) == 200) {
        return true;
      }
    }
    return a.isLinkLocalAddress() || b.length == 16 && (b[0] & 0xFF) == 0xFD && b[1] == 0 && b[2] == 0x0E && (b[3] & 0xFF) == 0xC2
        && Hosts.zero(b, 4, 14) && b[14] == 0x02 && b[15] == 0x54;
  }
}
