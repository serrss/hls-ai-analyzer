package ai.hlsanalyzer.playlist;

import java.net.URI;
import java.net.URISyntaxException;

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
      r = new URI(ref.trim());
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
      return new URI(out.toString());
    } catch (URISyntaxException e) {
      return null;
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

  /** RFC 3986 §5.2.4. */
  static String removeDotSegments(String input) {
    StringBuilder in = new StringBuilder(input);
    StringBuilder out = new StringBuilder();
    while (in.length() > 0) {
      if (startsWith(in, "../")) {
        in.delete(0, 3);
      } else if (startsWith(in, "./")) {
        in.delete(0, 2);
      } else if (startsWith(in, "/./")) {
        in.delete(0, 2);
      } else if (in.toString().equals("/.")) {
        in.replace(0, 2, "/");
      } else if (startsWith(in, "/../")) {
        in.delete(0, 3);
        removeLastSegment(out);
      } else if (in.toString().equals("/..")) {
        in.replace(0, 3, "/");
        removeLastSegment(out);
      } else if (in.toString().equals(".") || in.toString().equals("..")) {
        in.setLength(0);
      } else {
        int start = in.charAt(0) == '/' ? 1 : 0;
        int next = in.indexOf("/", start);
        int end = next < 0 ? in.length() : next;
        out.append(in, 0, end);
        in.delete(0, end);
      }
    }
    return out.toString();
  }

  private static void removeLastSegment(StringBuilder out) {
    int slash = out.lastIndexOf("/");
    out.setLength(Math.max(slash, 0));
  }

  private static boolean startsWith(StringBuilder sb, String prefix) {
    return sb.length() >= prefix.length() && sb.substring(0, prefix.length()).equals(prefix);
  }

  private static String nullToEmpty(String s) {
    return s == null ? "" : s;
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
