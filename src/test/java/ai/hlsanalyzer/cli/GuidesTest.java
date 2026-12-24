package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.mcp.AnalyzerTools;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.security.SecurityValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import picocli.CommandLine.Model.OptionSpec;

/** The tables in the guides have everything that the program, its report, its GitHub Action, its MCP server and its metrics have. */
class GuidesTest {

  private static final Pattern ROW = Pattern.compile("^\\| (`[^|]*`) \\| (.*) \\|$", Pattern.MULTILINE);
  private static final Pattern CODE = Pattern.compile("`([^`]+)`");
  private static final Pattern OPTION = Pattern.compile("(?<![\\w-])--?[a-zA-Z][a-z-]*");
  private static final Pattern DEFAULT = Pattern.compile("default `([^`]+)`");

  private static final List<OptionSpec> OPTIONS = Main.commandLine(new Main()).getCommandSpec().options();

  private static String read(String file) throws IOException {
    return Files.readString(Path.of(file));
  }

  private static Set<String> all(Pattern pattern, String text) {
    Set<String> found = new TreeSet<>();
    Matcher m = pattern.matcher(text);
    while (m.find()) {
      found.add(m.group(m.groupCount()));
    }
    return found;
  }

  /** What stands in code in the first cells of the tables between two headings. */
  private static Set<String> firstCells(String text, String heading) {
    int from = text.indexOf("\n" + heading + "\n");
    assertTrue(from >= 0, "no heading " + heading);
    int to = text.indexOf("\n#", from + heading.length());
    Set<String> cells = new TreeSet<>();
    Matcher row = ROW.matcher(text.substring(from, to < 0 ? text.length() : to));
    while (row.find()) {
      cells.addAll(all(CODE, row.group(1)));
    }
    return cells;
  }

  /** The rows of docs/options.md by the long name of the option: its names, and what the row says. */
  private static Map<String, List<String>> options() throws IOException {
    Map<String, List<String>> rows = new TreeMap<>();
    // a value can have an escaped | in it: --format text\|json
    Matcher row = ROW.matcher(read("docs/options.md").replace("\\|", "/"));
    while (row.find()) {
      // the value comes after the name, and can look like an option itself
      Set<String> names = all(OPTION, row.group(1).replaceAll("(--[a-z-]+) .*", "$1"));
      names.stream().filter(n -> n.startsWith("--")).findFirst()
          .ifPresent(name -> rows.put(name, List.of(String.join(" ", names), row.group(2))));
    }
    return rows;
  }

  @Test
  void theOptions() throws IOException {
    Map<String, String> program = new TreeMap<>();
    OPTIONS.forEach(o -> program.put(o.longestName(), String.join(" ", new TreeSet<>(List.of(o.names())))));
    Map<String, String> guide = new TreeMap<>();
    options().forEach((name, row) -> guide.put(name, row.get(0)));
    assertTrue(program.size() > 40, program::toString);
    assertEquals(program, guide);
  }

  @Test
  void theDefaultsOfTheOptions() throws IOException {
    Map<String, List<String>> rows = options();
    int compared = 0;
    for (OptionSpec o : OPTIONS) {
      Matcher said = DEFAULT.matcher(rows.getOrDefault(o.longestName(), List.of("", "")).get(1));
      if (said.find()) {
        assertEquals(o.defaultValue().toLowerCase(Locale.ROOT), said.group(1), o.longestName());
        compared++;
      }
    }
    assertTrue(compared > 8, "only " + compared + " defaults in the table");
  }

  @Test
  void theInputsAndOutputsOfTheAction() throws IOException {
    String action = read("action.yml");
    int outputs = action.indexOf("\noutputs:\n");
    Pattern key = Pattern.compile("^  ([a-z][a-z-]*):$", Pattern.MULTILINE);
    String guide = read("docs/ci.md");
    assertEquals(all(key, action.substring(action.indexOf("\ninputs:\n"), outputs)), firstCells(guide, "### Inputs and outputs"));
    Set<String> named = all(CODE, guide.substring(guide.indexOf("\nThe outputs are ")).split("\n", 3)[1]);
    Set<String> missing = all(key, action.substring(outputs, action.indexOf("\nruns:\n")));
    assertTrue(missing.size() > 3, missing::toString);
    missing.removeAll(named);
    assertEquals(Set.of(), missing);
  }

  @Test
  void theToolsForAssistants() throws IOException {
    String guide = read("docs/assistants.md");
    for (JsonNode tool : new AnalyzerTools(Path.of("."), "ffprobe", Duration.ofSeconds(1)).list()) {
      Set<String> arguments = new TreeSet<>();
      tool.path("inputSchema").path("properties").fieldNames().forEachRemaining(arguments::add);
      String name = tool.path("name").asText();
      if (name.equals("analyze_stream")) {
        assertEquals(arguments, firstCells(guide, "## The tools"));
      } else {
        String line = guide.lines().filter(l -> l.startsWith("- `" + name + "` ")).findFirst().orElse("");
        assertTrue(all(CODE, line).containsAll(arguments), name + " takes " + arguments + ", and the guide says: " + line);
      }
    }
  }

  @Test
  void theFieldsOfTheReport() throws IOException {
    JsonNode schema = new ObjectMapper().readTree(read("docs/report.schema.json"));
    Set<String> fields = new TreeSet<>();
    schema.path("properties").fieldNames().forEachRemaining(fields::add);
    schema.path("$defs").path("AnalysisReport").path("properties").fieldNames().forEachRemaining(fields::add);
    assertTrue(fields.size() > 15, fields::toString);
    assertEquals(fields, firstCells(read("docs/reports.md"), "### What is in it"));
  }

  @Test
  void theMetrics() throws IOException {
    Set<String> written = all(Pattern.compile("\"(hls_[a-z_]+)[\"{]"), read("src/main/java/ai/hlsanalyzer/cli/MetricsFile.java"));
    assertTrue(written.size() > 12, written::toString);
    assertEquals(written, firstCells(read("docs/live.md"), "## Prometheus and Grafana"));
  }

  @Test
  void theSecurityChecks() throws IOException {
    Pattern code = Pattern.compile("^\\| `(SEC_[A-Z_]+)` \\|", Pattern.MULTILINE);
    String guide = read("docs/security.md");
    Set<String> checks = all(code, read("docs/CHECKS.md"));
    assertTrue(checks.size() > 15, checks::toString);
    assertEquals(checks, all(code, guide));

    // the playlist at the beginning, and what the guide says about it
    String[] blocks = guide.split("```(?:text)?\n");
    int playlist = 1;
    while (!blocks[playlist].startsWith("#EXTM3U")) {
      playlist++;
    }
    List<String> found = SecurityValidator.playlist(PlaylistParser.parse(blocks[playlist], URI.create("https://example.com/movie/720p.m3u8")),
        Instant.parse("2026-12-24T15:00:00Z")).stream().map(f -> f.severity() + " " + f.code() + " line " + f.line()).sorted().toList();
    assertEquals(found, blocks[playlist + 2].lines().map(l -> l.replaceAll(" +", " ")).sorted().toList());
  }
}
