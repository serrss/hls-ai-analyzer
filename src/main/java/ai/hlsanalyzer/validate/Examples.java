package ai.hlsanalyzer.validate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** For a check, a playlist with the mistake and how it is right, read from the copy of {@code docs/EXAMPLES.md} in the jar. */
public final class Examples {

  /** A line of the playlist: {@code -} when it is wrong, {@code +} when it belongs there instead, and a space in both. */
  public record Line(char mark, String text) {
  }

  public record Example(String code, List<Line> lines) {

    public Example {
      lines = List.copyOf(lines);
    }

    /** The playlist in which the check finds the mistake. */
    public String wrong() {
      return without('+');
    }

    /** The same playlist without the mistake. */
    public String right() {
      return without('-');
    }

    private String without(char mark) {
      return lines.stream().filter(l -> l.mark() != mark).map(l -> l.text() + "\n").collect(Collectors.joining());
    }

    @Override
    public String toString() {
      return lines.stream().map(l -> l.mark() + " " + l.text()).collect(Collectors.joining("\n"));
    }
  }

  private static final Map<String, Example> ALL = load();

  private Examples() {
  }

  /** The examples by the code of their check, in the order of the list of checks. */
  public static Map<String, Example> all() {
    return ALL;
  }

  /** The example for a check, which not all have: a playlist alone doesn't show what is wrong in a segment. */
  public static Optional<Example> of(String code) {
    return Optional.ofNullable(ALL.get(code));
  }

  private static Map<String, Example> load() {
    try (InputStream in = Examples.class.getResourceAsStream("EXAMPLES.md")) {
      if (in == null) {
        throw new IllegalStateException("EXAMPLES.md is missing from the jar");
      }
      return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Reads the Markdown: a heading with the code, and a {@code diff} block below it. */
  static Map<String, Example> parse(String markdown) {
    Map<String, Example> out = new LinkedHashMap<>();
    String code = null;
    List<Line> lines = null;
    for (String line : markdown.lines().toList()) {
      if (lines != null) {
        if (line.equals("```")) {
          out.put(code, new Example(code, lines));
          code = null;
          lines = null;
        } else {
          lines.add(line.isEmpty() ? new Line(' ', "") : new Line(line.charAt(0), line.substring(1)));
        }
      } else if (line.startsWith("### `")) {
        code = line.substring(5, line.indexOf('`', 5));
      } else if (line.equals("```diff") && code != null) {
        lines = new ArrayList<>();
      }
    }
    return Collections.unmodifiableMap(out);
  }
}
