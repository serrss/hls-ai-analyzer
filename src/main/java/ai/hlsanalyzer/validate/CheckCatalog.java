package ai.hlsanalyzer.validate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** Every check the analyzer can report, read from the copy of {@code docs/CHECKS.md} in the jar. */
public final class CheckCatalog {

  /**
   * One check.
   *
   * @param severity  the severity or severities it is reported with, e.g. {@code ERROR}
   * @param reference spec section, or null
   * @param section   the group it belongs to, e.g. {@code Segments}
   */
  public record Check(String code, String severity, String reference, String description, String section) {

    /** Where the check is described on the web. */
    public String url() {
      return SITE + "#" + code;
    }
  }

  static final String SITE = "https://hls-ai-analyzer.com/checks";

  private static final CheckCatalog INSTANCE = new CheckCatalog(load());

  private final List<Check> checks;
  private final Map<String, Check> byCode = new TreeMap<>();

  private CheckCatalog(List<Check> checks) {
    this.checks = List.copyOf(checks);
    checks.forEach(c -> byCode.putIfAbsent(c.code(), c));
  }

  public static CheckCatalog get() {
    return INSTANCE;
  }

  public List<Check> all() {
    return checks;
  }

  public Optional<Check> find(String code) {
    return Optional.ofNullable(byCode.get(code));
  }

  private static List<Check> load() {
    try (InputStream in = CheckCatalog.class.getResourceAsStream("CHECKS.md")) {
      if (in == null) {
        throw new IllegalStateException("CHECKS.md is missing from the jar");
      }
      return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Reads the Markdown tables: {@code | `CODE` | SEVERITY | reference | message |}. */
  static List<Check> parse(String markdown) {
    List<Check> out = new ArrayList<>();
    String section = "";
    for (String line : markdown.lines().toList()) {
      if (line.startsWith("## ")) {
        section = line.substring(3).replaceAll("\\s*\\(.*", "").strip();
      } else if (line.startsWith("| `")) {
        String[] cells = line.split("(?<!\\\\)\\|", -1);
        if (cells.length >= 6) {
          String reference = cells[3].strip();
          out.add(new Check(cells[1].replace("`", "").strip(), cells[2].strip(), reference.isEmpty() ? null : reference,
              cells[4].replace("\\|", "|").replace("`", "").strip(), section));
        }
      }
    }
    return out;
  }
}
