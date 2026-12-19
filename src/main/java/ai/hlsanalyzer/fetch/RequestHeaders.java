package ai.hlsanalyzer.fetch;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Headers the user adds to requests ({@code --header}), usually a credential. They go to the host of
 * the input URL only: a playlist decides which other hosts are asked for variants, segments and keys,
 * and must not be able to collect a credential that way.
 */
public final class RequestHeaders {

  private static final Pattern NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");

  private record Header(String name, String value) {}

  private final URI origin;
  private final List<Header> headers;

  private RequestHeaders(URI origin, List<Header> headers) {
    this.origin = origin;
    this.headers = headers;
  }

  public static RequestHeaders none() {
    return new RequestHeaders(null, List.of());
  }

  /**
   * @param lines {@code Name: value}, as for curl's {@code -H}
   * @param input the URL the analysis starts with
   * @throws IllegalArgumentException for a header that can't be sent; the message never has its value
   */
  public static RequestHeaders parse(List<String> lines, URI input) {
    List<Header> headers = new ArrayList<>();
    for (String line : lines) {
      if (line.isBlank()) {
        continue;
      }
      int colon = line.indexOf(':');
      String name = colon < 0 ? "" : line.substring(0, colon).strip();
      if (!NAME.matcher(name).matches()) {
        throw new IllegalArgumentException("write headers as 'Name: value'");
      }
      String value = line.substring(colon + 1).strip();
      if (name.equalsIgnoreCase("Range")) {
        throw new IllegalArgumentException("the analyzer sets Range itself");
      }
      // Java would send anything beyond ASCII as a question mark.
      if (value.chars().anyMatch(c -> c > '~' || (c < ' ' && c != '\t'))) {
        throw new IllegalArgumentException("the header " + name + " can't be set: its value has characters that "
            + "aren't allowed in a header");
      }
      try {
        HttpRequest.newBuilder(URI.create("https://example.com/")).header(name, value);
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException("the header " + name + " can't be set");
      }
      headers.add(new Header(name, value));
    }
    if (headers.isEmpty()) {
      return none();
    }
    String scheme = String.valueOf(input.getScheme()).toLowerCase(Locale.ROOT);
    if (input.getHost() == null || !(scheme.equals("http") || scheme.equals("https"))) {
      throw new IllegalArgumentException("headers need an http or https URL to send them to");
    }
    return new RequestHeaders(input, List.copyOf(headers));
  }

  public boolean isEmpty() {
    return headers.isEmpty();
  }

  /** The names, for messages; values are never shown. */
  public List<String> names() {
    return headers.stream().map(Header::name).distinct().toList();
  }

  /** The host the headers go to, or null without headers. */
  public String host() {
    return origin == null ? null : origin.getHost();
  }

  /** Same scheme, host and port as the input, or the same host after an upgrade from http to https. */
  boolean appliesTo(URI uri) {
    if (headers.isEmpty() || uri.getHost() == null || !uri.getHost().equalsIgnoreCase(origin.getHost())) {
      return false;
    }
    boolean same = origin.getScheme().equalsIgnoreCase(uri.getScheme()) && port(origin) == port(uri);
    boolean upgraded = "http".equalsIgnoreCase(origin.getScheme()) && port(origin) == 80
        && "https".equalsIgnoreCase(uri.getScheme()) && port(uri) == 443;
    return same || upgraded;
  }

  void addTo(HttpRequest.Builder request) {
    List<String> set = new ArrayList<>();
    for (Header h : headers) {
      String name = h.name().toLowerCase(Locale.ROOT);
      if (set.contains(name)) {
        request.header(h.name(), h.value());
      } else {
        request.setHeader(h.name(), h.value()); // replaces the default User-Agent
        set.add(name);
      }
    }
  }

  private static int port(URI uri) {
    return uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
  }
}
