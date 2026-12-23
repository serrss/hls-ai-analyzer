package ai.hlsanalyzer.report;

import ai.hlsanalyzer.analysis.AnalysisReport.Corrected;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.validate.Fixer;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Writes corrected copies of playlists to a folder, for {@code --fix}. The originals are never touched. Playlists from one
 * server keep their places relative to each other, so that the relative URIs in them still work.
 */
public final class CorrectedPlaylists {

  /** In bytes. Most systems allow 255, and a number may follow. */
  private static final int MAX_NAME = 200;

  private final Path shown;
  private final Path folder;

  /** @param folder where to write to; a relative path starts at {@code workingDir}, and reports show it as it is */
  public CorrectedPlaylists(Path workingDir, Path folder) {
    this.shown = folder;
    this.folder = workingDir.resolve(folder).toAbsolutePath().normalize();
  }

  /**
   * @param loaded the playlists as they were loaded, first the one that a player opens
   * @return those with something to correct, which are in the folder now
   * @throws IOException when a file can't be written, or when it would replace one of the originals
   */
  public List<Corrected> write(List<Response> loaded) throws IOException {
    List<Corrected> out = new ArrayList<>();
    List<Response> wrong = new ArrayList<>();
    List<Fixer.Result> fixes = new ArrayList<>();
    List<Path> files = new ArrayList<>();
    Set<String> taken = new HashSet<>();
    List<String> root = commonFolder(loaded);
    for (Response r : loaded) {
      // Text in another encoding would be damaged, not corrected.
      if (r.truncated() || !Arrays.equals(r.text().getBytes(StandardCharsets.UTF_8), r.body())) {
        continue;
      }
      Fixer.Result fixed = Fixer.fix(r.text(), r.finalUri());
      if (!fixed.changes().isEmpty()) {
        wrong.add(r);
        fixes.add(fixed);
        Path file = place(r.finalUri(), loaded.get(0).finalUri(), root);
        files.add(file);
        for (Path p = file.getParent(); !p.equals(folder); p = p.getParent()) {
          taken.add(key(p)); // on a server, "show" can be a playlist and a folder, but not on a disk
        }
      }
    }
    for (int i = 0; i < files.size(); i++) {
      Path file = unique(files.get(i), taken);
      files.set(i, file);
      for (Response original : loaded) {
        if (isSame(file, original.finalUri())) {
          throw new IOException(shown(file) + " is one of the playlists that were checked. Give --fix another folder");
        }
      }
      out.add(new Corrected(wrong.get(i).finalUri().toString(), shown(file),
          fixes.get(i).changes()));
    }
    for (int i = 0; i < files.size(); i++) {
      Files.createDirectories(files.get(i).getParent());
      Files.writeString(files.get(i), fixes.get(i).text());
    }
    return List.copyOf(out);
  }

  private static boolean isSame(Path file, URI original) throws IOException {
    return "file".equalsIgnoreCase(original.getScheme()) && Files.exists(file) && Files.isSameFile(file, Path.of(original));
  }

  /** The folders that every playlist from the same server as the first one is in. */
  private static List<String> commonFolder(List<Response> loaded) {
    List<String> common = null;
    for (Response r : loaded) {
      if (sameServer(r.finalUri(), loaded.get(0).finalUri())) {
        List<String> path = path(r.finalUri());
        List<String> parents = path.subList(0, path.size() - 1);
        int n = 0;
        while (common != null && n < Math.min(common.size(), parents.size()) && common.get(n).equals(parents.get(n))) {
          n++;
        }
        common = common == null ? parents : common.subList(0, n);
      }
    }
    return common == null ? List.of() : common;
  }

  private static boolean sameServer(URI a, URI b) {
    return Objects.equals(a.getScheme(), b.getScheme()) && Objects.equals(a.getRawAuthority(), b.getRawAuthority());
  }

  private Path place(URI uri, URI first, List<String> root) {
    List<String> path = path(uri);
    Path file = folder;
    if (sameServer(uri, first)) {
      path = path.subList(root.size(), path.size());
    } else {
      file = file.resolve(name(String.valueOf(uri.getRawAuthority())));
    }
    for (String part : path) {
      file = file.resolve(part);
    }
    return file;
  }

  /** The path as names of folders and a file that are safe on every system, whatever the server calls them. */
  private static List<String> path(URI uri) {
    List<String> out = new ArrayList<>();
    String path = uri.getRawPath() == null ? "" : uri.getRawPath();
    String[] parts = path.split("/", -1);
    for (int i = 0; i < parts.length; i++) {
      if (!parts[i].isEmpty()) {
        out.add(name(URLDecoder.decode(parts[i].replace("+", "%2B"), StandardCharsets.UTF_8)));
      } else if (i == parts.length - 1) {
        out.add("index.m3u8");
      }
    }
    return out;
  }

  private static String name(String text) {
    String safe = text.replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]", "_");
    int start = safe.length(); // what is too long loses its beginning, because the end has the extension
    for (int bytes = 0; start > 0; ) {
      int c = safe.codePointBefore(start);
      bytes += c < 0x80 ? 1 : c < 0x800 ? 2 : c < 0x10000 ? 3 : 4;
      if (bytes > MAX_NAME) {
        break;
      }
      start -= Character.charCount(c);
    }
    safe = safe.substring(start);
    return safe.matches("\\.*") ? "_" : safe;
  }

  /** Some systems don't distinguish upper and lower case. */
  private static String key(Path file) {
    return file.toString().toLowerCase(Locale.ROOT);
  }

  /** Playlists can differ only in their query, which isn't part of the name. */
  private static Path unique(Path file, Set<String> taken) {
    Path candidate = file;
    String name = file.getFileName().toString();
    int dot = name.lastIndexOf('.');
    for (int n = 2; !taken.add(key(candidate)); n++) {
      candidate = file.resolveSibling(dot < 1 ? name + "-" + n : name.substring(0, dot) + "-" + n + name.substring(dot));
    }
    return candidate;
  }

  /** With slashes on Windows, too: it accepts them, and tokens in a path are recognized by them. */
  private String shown(Path file) {
    return shown.resolve(folder.relativize(file)).toString().replace(File.separatorChar, '/');
  }
}
