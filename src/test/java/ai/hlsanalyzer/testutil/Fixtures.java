package ai.hlsanalyzer.testutil;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.validate.Finding;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/** Access to files under src/test/resources and small helpers shared by tests. */
public final class Fixtures {

  public static final URI BASE = URI.create("http://example.com/live/index.m3u8");

  private Fixtures() {}

  public static Path path(String resource) {
    URL url = Fixtures.class.getClassLoader().getResource(resource);
    if (url == null) {
      throw new IllegalArgumentException("missing test resource " + resource);
    }
    try {
      return Path.of(url.toURI());
    } catch (URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }

  public static URI uri(String resource) {
    return path(resource).toUri();
  }

  public static String text(String resource) {
    try {
      return Files.readString(path(resource), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public static byte[] bytes(String resource) {
    try {
      return Files.readAllBytes(path(resource));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Joins lines with LF and a trailing newline. */
  public static String lines(String... lines) {
    return String.join("\n", lines) + "\n";
  }

  public static Playlist parse(String... lines) {
    return PlaylistParser.parse(lines(lines), BASE);
  }

  public static List<String> codes(List<Finding> findings) {
    return findings.stream().map(Finding::code).toList();
  }

  public static List<Finding> withCode(List<Finding> findings, String code) {
    return findings.stream().filter(f -> f.code().equals(code)).toList();
  }

  /** The single finding with {@code code}; fails when there are none or several. */
  public static Finding single(List<Finding> findings, String code) {
    List<Finding> matches = withCode(findings, code);
    if (matches.size() != 1) {
      throw new AssertionError("expected exactly one " + code + " but found " + matches.size() + " in "
          + describe(findings));
    }
    return matches.get(0);
  }

  public static String describe(List<Finding> findings) {
    return findings.stream().map(f -> f.severity() + " " + f.code() + (f.line() == null ? "" : "@" + f.line())
        + ": " + f.message()).collect(Collectors.joining("\n  ", "[\n  ", "\n]"));
  }
}
