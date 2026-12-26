package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.FfprobeSupport;
import ai.hlsanalyzer.validate.CheckCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * What docs/COMPATIBILITY.md promises. src/test/resources/compat has what 1.0.0 had, one name per line. Lines are added there with
 * a release and never removed before 2.0. {@code -DargLine=-Dcompat.write=1} writes the schema and adds the new names.
 */
class CompatibilityTest {

  private static final Path COMPAT = Path.of("src/test/resources/compat");
  private static final Path SCHEMA = Path.of("docs/report.schema.json");
  private static final ObjectMapper JSON = new ObjectMapper();

  private static Set<String> now(String what) {
    Set<String> names = new TreeSet<>();
    CommandLine cli = Main.commandLine(new Main());
    switch (what) {
      case "checks" -> CheckCatalog.get().all().forEach(c -> names.add(c.code()));
      case "options" -> cli.getCommandSpec().options().forEach(o -> names.addAll(List.of(o.names())));
      case "exit-codes" -> cli.getCommandSpec().usageMessage().exitCodeList().keySet().forEach(k -> names.add(k.trim()));
      case "report-fields" -> {
        JsonNode defs = ReportSchema.create().path("$defs");
        defs.fields().forEachRemaining(d -> d.getValue().path("properties").fields().forEachRemaining(f ->
            names.add(d.getKey() + "." + f.getKey() + " " + shape(f.getValue()))));
      }
      default -> throw new IllegalArgumentException(what);
    }
    return names;
  }

  /** The type of a field in one line. New values of an enum are allowed, so they are left out. */
  private static String shape(JsonNode n) {
    if (n.has("$ref")) {
      return n.path("$ref").asText().replaceAll(".*/", "");
    }
    if (n.has("anyOf")) {
      return shape(n.path("anyOf").get(0)) + "?";
    }
    JsonNode t = n.path("type");
    String type = t.isArray() ? t.get(0).asText() + "?" : t.asText("any");
    return n.has("items") ? type + " of " + shape(n.path("items"))
        : n.path("additionalProperties").isObject() ? type + " of " + shape(n.path("additionalProperties")) : type;
  }

  @ParameterizedTest
  @ValueSource(strings = {"checks", "options", "exit-codes", "report-fields"})
  void nothingThatWasPromisedIsGone(String what) throws IOException {
    Set<String> now = now(what);
    assertTrue(now.size() >= 5, now::toString);
    Path file = COMPAT.resolve(what + ".txt");
    if (System.getProperty("compat.write") != null) {
      Set<String> all = new TreeSet<>(now);
      if (Files.exists(file)) {
        all.addAll(Files.readAllLines(file));
      }
      Files.write(file, all);
    }
    List<String> gone = new ArrayList<>(Files.readAllLines(file));
    gone.removeAll(now);
    assertEquals(List.of(), gone, "removed or changed before 2.0");
  }

  /** Checks {@code value} against the part of JSON Schema that the schema uses, and that it has no field the schema leaves out. */
  private static void check(JsonNode schema, JsonNode value, JsonNode defs, String at, List<String> wrong) {
    if (schema.has("$ref")) {
      check(defs.path(schema.path("$ref").asText().replaceAll(".*/", "")), value, defs, at, wrong);
      return;
    }
    if (schema.has("anyOf")) {
      if (!value.isNull()) {
        check(schema.path("anyOf").get(0), value, defs, at, wrong);
      }
      return;
    }
    if (schema.has("enum")) {
      boolean known = false;
      for (JsonNode v : schema.path("enum")) {
        known |= v.equals(value);
      }
      if (!known) {
        wrong.add(at + ": " + value + " is none of " + schema.path("enum"));
      }
      return;
    }
    if (!schema.has("type")) {
      return;
    }
    String type = value.isNull() ? "null" : value.isTextual() ? "string" : value.isIntegralNumber() ? "integer"
        : value.isNumber() ? "number" : value.isBoolean() ? "boolean" : value.isArray() ? "array" : "object";
    Set<String> allowed = new TreeSet<>();
    if (schema.path("type").isArray()) {
      schema.path("type").forEach(t -> allowed.add(t.asText()));
    } else {
      allowed.add(schema.path("type").asText());
    }
    if (!allowed.contains(type) && !(type.equals("integer") && allowed.contains("number"))) {
      wrong.add(at + " is " + type + " and not " + allowed);
      return;
    }
    schema.path("required").forEach(r -> {
      if (!value.has(r.asText())) {
        wrong.add(at + "." + r.asText() + " is missing");
      }
    });
    for (int i = 0; value.isArray() && i < value.size(); i++) {
      check(schema.path("items"), value.get(i), defs, at + "[" + i + "]", wrong);
    }
    value.fields().forEachRemaining(f -> {
      JsonNode field = schema.path("properties").has(f.getKey()) ? schema.path("properties").path(f.getKey())
          : schema.path("additionalProperties");
      if (field.isMissingNode()) {
        wrong.add(at + "." + f.getKey() + " isn't in the schema");
      } else {
        check(field, f.getValue(), defs, at + "." + f.getKey(), wrong);
      }
    });
  }

  /** What is wrong with a report that the program wrote. */
  static List<String> problems(String json) throws IOException {
    JsonNode report = JSON.readTree(json);
    JsonNode schema = JSON.readTree(SCHEMA.toFile());
    List<String> wrong = new ArrayList<>();
    if (report.path("schemaVersion").asInt() != 1) {
      wrong.add("schemaVersion is " + report.path("schemaVersion"));
    }
    ((com.fasterxml.jackson.databind.node.ObjectNode) report).remove("schemaVersion");
    check(schema.path("$defs").path(report.has("streams") ? "Overview" : "AnalysisReport"), report, schema.path("$defs"), "report", wrong);
    return wrong;
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "src/test/resources/media/valid-master.m3u8",
      "src/test/resources/media/valid-master.m3u8 --content --simulate 4g --compare src/test/resources/playlists/media-broken.m3u8",
      "src/test/resources/playlists/media-broken.m3u8 --fix target/compat-fix",
      "--streams src/test/resources/compat/streams.txt"})
  void whatTheProgramWritesFitsTheSchema(String args) throws IOException {
    if (args.contains("--content")) {
      FfprobeSupport.assumeFfprobe();
    }
    Path out = Files.createTempFile("report", ".json");
    try {
      List<String> all = new ArrayList<>(List.of(args.split(" ")));
      all.addAll(List.of("--no-ai", "-q", "-f", "json", "-o", out.toString()));
      int exit = Main.commandLine(new Main()).execute(all.toArray(String[]::new));
      assertTrue(exit == 0 || exit == 1, "exit code " + exit);
      assertEquals(List.of(), problems(Files.readString(out)));
    } finally {
      Files.delete(out);
    }
  }

  @Test
  void theSchemaIsTheOneInTheDocs() throws IOException {
    JsonNode schema = ReportSchema.create();
    if (System.getProperty("compat.write") != null) {
      Files.writeString(SCHEMA, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(schema) + "\n");
    }
    assertEquals(schema, JSON.readTree(SCHEMA.toFile()), "run mvn test -Dtest=CompatibilityTest -DargLine=-Dcompat.write=1");
  }
}
