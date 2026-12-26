package ai.hlsanalyzer.playlist;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;

/** URI helpers. */
public final class Uris {

  private Uris() {}

  /**
   * Resolves {@code ref} against {@code base} with the RFC 3986 §5.2 algorithm. java.net.URI#resolve
   * follows the older RFC 2396 and gets query-only references ({@code ?token=...}), empty references
   * and excess {@code ..} segments wrong, so it isn't used. Returns null when either side isn't a
   * valid URI.
   */
  public static URI resolve(URI base, String ref) {
    if (ref == null) {
      return null;
    }
    URI r;
    try {
      r = parse(Text.trim(ref));
    } catch (URISyntaxException e) {
      return null;
    }
    if (base == null || base.isOpaque() || r.isOpaque()) {
      return r.isAbsolute() || base == null ? r : null;
    }

    String scheme;
    String authority;
    String path;
    String query;
    if (r.getScheme() != null) {
      scheme = r.getScheme();
      authority = r.getRawAuthority();
      path = removeDotSegments(nullToEmpty(r.getRawPath()));
      query = r.getRawQuery();
    } else {
      scheme = base.getScheme();
      if (r.getRawAuthority() != null) {
        authority = r.getRawAuthority();
        path = removeDotSegments(nullToEmpty(r.getRawPath()));
        query = r.getRawQuery();
      } else {
        authority = base.getRawAuthority();
        String rPath = nullToEmpty(r.getRawPath());
        if (rPath.isEmpty()) {
          path = nullToEmpty(base.getRawPath());
          query = r.getRawQuery() != null ? r.getRawQuery() : base.getRawQuery();
        } else {
          path = rPath.startsWith("/") ? removeDotSegments(rPath) : removeDotSegments(merge(base, rPath));
          query = r.getRawQuery();
        }
      }
    }

    StringBuilder out = new StringBuilder();
    if (scheme != null) {
      out.append(scheme).append(':');
    }
    if (authority != null) {
      out.append("//").append(authority);
    }
    out.append(path);
    if (query != null) {
      out.append('?').append(query);
    }
    if (r.getRawFragment() != null) {
      out.append('#').append(r.getRawFragment());
    }
    try {
      return parse(out.toString());
    } catch (URISyntaxException e) {
      return null;
    }
  }

  /**
   * {@code new URI(s)}, with the same result in Java and when it is compiled to JavaScript. The class there accepts
   * non-breaking and other special spaces, and fails on a host name that starts or ends with a dot. None can start with one, so such an
   * address isn't valid here.
   */
  public static URI parse(String s) throws URISyntaxException {
    for (int i = 0; i < s.length(); i++) {
      if (s.charAt(i) > 127 && Character.isSpaceChar(s.charAt(i))) {
        throw new URISyntaxException(s, "Illegal character", i);
      }
    }
    int host = host(s);
    if (host >= 0 && s.startsWith(".", host)) {
      throw new URISyntaxException(s, "The host name starts with a dot", host);
    }
    try {
      return new URI(s);
    } catch (IndexOutOfBoundsException e) {
      return new URI(s.replaceFirst("^((?:[^:/?#]+:)?//[^/?#]*?)\\.(?=:|[/?#]|$)", "$1"));
    }
  }

  /** Where the host name begins, or -1 when there is none. */
  private static int host(String s) {
    int slashes = s.indexOf("//");
    if (slashes < 0 || slashes > 0 && s.indexOf(':') != slashes - 1) {
      return -1;
    }
    for (int i = 0; i < slashes; i++) {
      if (s.charAt(i) == '?' || s.charAt(i) == '#' || s.charAt(i) == '/') {
        return -1;
      }
    }
    int host = slashes + 2;
    for (int i = host; i < s.length() && "/?#".indexOf(s.charAt(i)) < 0; i++) {
      if (s.charAt(i) == '@') {
        host = i + 1;
      }
    }
    return host;
  }

  /** Whether {@link #parse} accepts it. */
  public static boolean isValid(String s) {
    try {
      parse(s);
      return true;
    } catch (URISyntaxException e) {
      return false;
    }
  }

  /** RFC 3986 §5.2.3. */
  private static String merge(URI base, String refPath) {
    String basePath = nullToEmpty(base.getRawPath());
    if (base.getRawAuthority() != null && basePath.isEmpty()) {
      return "/" + refPath;
    }
    int slash = basePath.lastIndexOf('/');
    return slash < 0 ? refPath : basePath.substring(0, slash + 1) + refPath;
  }

  /**
   * RFC 3986 §5.2.4, reading the input from {@code i} on instead of cutting off its beginning at each
   * step: that takes quadratic time, and a hostile playlist can have a path with a million slashes.
   */
  static String removeDotSegments(String input) {
    StringBuilder out = new StringBuilder();
    int n = input.length();
    int i = 0;
    while (i < n) {
      int left = n - i;
      if (input.startsWith("../", i)) {
        i += 3;
      } else if (input.startsWith("./", i) || input.startsWith("/./", i)) {
        i += 2;
      } else if (left == 2 && input.startsWith("/.", i)) {
        out.append('/');
        i = n;
      } else if (input.startsWith("/../", i)) {
        i += 3;
        removeLastSegment(out);
      } else if (left == 3 && input.startsWith("/..", i)) {
        removeLastSegment(out);
        out.append('/');
        i = n;
      } else if ((left == 1 && input.charAt(i) == '.') || (left == 2 && input.startsWith("..", i))) {
        i = n;
      } else {
        int next = input.indexOf('/', input.charAt(i) == '/' ? i + 1 : i);
        int end = next < 0 ? n : next;
        out.append(input, i, end);
        i = end;
      }
    }
    return out.toString();
  }

  private static void removeLastSegment(StringBuilder out) {
    int slash = out.lastIndexOf("/");
    out.setLength(Math.max(slash, 0));
  }

  private static String nullToEmpty(String s) {
    return s == null ? "" : s;
  }

  /** What somebody typed: a URL, or a path that may be relative. */
  public static URI ofInput(String input, Path workingDir) {
    if (input.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*") || input.startsWith("file:")) {
      URI u = URI.create(input);
      if (u.getScheme() == null) {
        throw new IllegalArgumentException(input);
      }
      return u;
    }
    return workingDir.resolve(input).toAbsolutePath().normalize().toUri();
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
