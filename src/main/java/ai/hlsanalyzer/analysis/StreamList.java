package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.security.Secrets;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The streams to check in one run ({@code --streams}): a text with one URL or path per line, and a name behind it if you
 * like. Lines that start with {@code #} are comments. A channel list as players use it (M3U, with {@code #EXTINF:-1,Name}
 * before each URL) works as it is.
 */
public record StreamList(List<Entry> streams, int repeated) {

  /** A report of everything stays in memory until the end. */
  public static final int MAX = 1000;

  private static final int MAX_NAME = 80;
  private static final int SHORT_NAME = 44;

  /** One stream. The name is unique in the list. */
  public record Entry(String name, URI uri) {}

  /**
   * @param folder where relative paths start
   * @throws IllegalArgumentException with the number of the line that can't be used
   */
  public static StreamList parse(String text, Path folder) {
    Map<URI, String> names = new LinkedHashMap<>();
    int repeated = 0;
    String title = "";
    int number = 0;
    for (String raw : text.split("\\R", -1)) {
      number++;
      String line = (number == 1 && raw.startsWith("\uFEFF") ? raw.substring(1) : raw).strip();
      if (line.startsWith("#EXT-X-")) {
        throw new IllegalArgumentException("this is an HLS playlist, not a list of streams. Without --streams, it is checked itself");
      }
      if (line.startsWith("#EXTINF:")) {
        title = title(line);
      }
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      int space = end(line, folder);
      String address = line.substring(0, space);
      String name = space < line.length() ? line.substring(space).strip() : title;
      title = "";
      URI uri;
      try {
        uri = Uris.ofInput(address, folder);
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException("line " + number + " is not a valid URL or path");
      }
      if (names.putIfAbsent(uri, name.isBlank() ? shortened(address) : cut(name)) != null) {
        repeated++;
      } else if (names.size() > MAX) {
        throw new IllegalArgumentException("more than " + MAX + " streams");
      }
    }
    if (names.isEmpty()) {
      throw new IllegalArgumentException("no streams in it");
    }
    return new StreamList(unique(names), repeated);
  }

  /** Where the address ends. A path may have spaces in it, if there is such a file. */
  private static int end(String line, Path folder) {
    int space = 0;
    while (space < line.length() && !Character.isWhitespace(line.charAt(space))) {
      space++;
    }
    if (space < line.length() && !line.substring(0, space).contains("://")) {
      try {
        if (Files.isRegularFile(folder.resolve(line))) {
          return line.length();
        }
      } catch (InvalidPathException e) {
        // not a path, so there is a name behind it
      }
    }
    return space;
  }

  /** What follows the first comma that isn't in quotes: {@code #EXTINF:-1 group-title="News, local",Channel 1}. */
  private static String title(String line) {
    boolean quoted = false;
    for (int i = 0; i < line.length(); i++) {
      char c = line.charAt(i);
      if (c == '"') {
        quoted = !quoted;
      } else if (c == ',' && !quoted) {
        return line.substring(i + 1).strip();
      }
    }
    return "";
  }

  /** Without the query and without tokens in the path. Of a long address, the host and the end say the most. */
  private static String shortened(String address) {
    String s = address.replaceFirst("^[A-Za-z][A-Za-z0-9+.-]*://(?:[^/?#]*@)?", "");
    boolean url = s.length() < address.length();
    if (url) {
      s = s.replaceFirst("[?#].*$", "");
    }
    s = Secrets.redact(s); // before it is cut, because half a token isn't recognized any more
    String[] parts = s.split("[/\\\\]");
    if (s.length() <= SHORT_NAME || parts.length <= 4) {
      return cut(s);
    }
    int last = parts.length - 1;
    return cut((url ? parts[0] + "/" : "") + "…/" + parts[last - 1] + "/" + parts[last]);
  }

  private static String cut(String name) {
    return name.codePointCount(0, name.length()) <= MAX_NAME ? name : name.substring(0, name.offsetByCodePoints(0, MAX_NAME - 1)) + "…";
  }

  private static List<Entry> unique(Map<URI, String> names) {
    Set<String> taken = new HashSet<>(names.values());
    Set<String> used = new HashSet<>();
    List<Entry> out = new ArrayList<>();
    names.forEach((uri, name) -> {
      String unique = name;
      for (int n = 2; !used.add(unique); n++) {
        String next = name + " (" + n + ")";
        unique = taken.contains(next) ? unique : next;
      }
      out.add(new Entry(unique, uri));
    });
    return List.copyOf(out);
  }
}
