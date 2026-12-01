package ai.hlsanalyzer.playlist;

import java.net.URI;
import java.net.URISyntaxException;

/** URI helpers. */
public final class Uris {

  private Uris() {}

  /**
   * Resolves {@code ref} against {@code base} per RFC 3986, keeping the reference's own query
   * string. Returns null when {@code ref} is not a valid URI.
   */
  public static URI resolve(URI base, String ref) {
    if (ref == null) {
      return null;
    }
    URI target;
    try {
      target = new URI(ref.trim());
    } catch (URISyntaxException e) {
      return null;
    }
    if (base == null || target.isAbsolute()) {
      return target;
    }
    URI b = base;
    // java.net.URI drops the '/' when the base has an empty path ("http://host" + "a" -> "http://hosta").
    if (b.getRawPath() == null || b.getRawPath().isEmpty()) {
      b = b.resolve("/");
    }
    return b.resolve(target);
  }

  /** The last path element of a URI, for compact display. */
  public static String shortName(URI uri) {
    if (uri == null) {
      return "?";
    }
    String path = uri.getPath();
    if (path == null || path.isEmpty()) {
      return uri.toString();
    }
    int slash = path.lastIndexOf('/', path.length() - 2);
    return slash >= 0 ? path.substring(slash + 1) : path;
  }
}
