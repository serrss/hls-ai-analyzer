package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Splices;
import ai.hlsanalyzer.validate.CheckCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Problems with SCTE-35 messages through the command line: reports, {@code --redact} and the options that take a code. */
class SpliceCliTest {

  private static final List<String> FOUND = List.of("SCTE35_END_WITHOUT_DURATION", "SCTE35_DURATION_MISMATCH",
      "SCTE35_PAIR_SPLIT");

  @TempDir
  Path work;

  private record Run(int code, String out, String err) {}

  private Run run(String... args) {
    Main main = new Main();
    main.env = Map.of();
    main.workingDir = work;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    int code = cl.execute(args);
    return new Run(code, out.toString(), err.toString());
  }

  private Run check(String... more) throws IOException {
    List<String> args = new ArrayList<>(List.of("--no-ai", "-q", "--segments", "0", "--ignore", "SEC_*"));
    args.addAll(List.of(more));
    args.add(work.resolve("ads.m3u8").toString());
    return run(args.toArray(String[]::new));
  }

  /** A break on lines 5 and 6, after any other lines, whose IDs hold a credential and markup. */
  private void write(String... before) throws IOException {
    String start = ",START-DATE=\"2026-01-01T00:00:04Z\"";
    Files.writeString(work.resolve("ads.m3u8"), "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:10\n"
        + "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n" + String.join("", before)
        + "#EXT-X-DATERANGE:ID=\"https://example.com/ad?token=canary\"" + start + ",PLANNED-DURATION=60,SCTE35-OUT="
        + Splices.insert(7, true, 30.0) + "\n#EXT-X-DATERANGE:ID=\"<i>|](x)\"" + start + ",SCTE35-IN="
        + Splices.insert(7, false, null) + "\n#EXTINF:10,\na.ts\n#EXT-X-ENDLIST\n");
  }

  @ParameterizedTest
  @ValueSource(strings = {"text", "json", "markdown", "html", "sarif", "junit"})
  void everyFormatShowsTheFindingsWithoutTheCredential(String format) throws Exception {
    write();
    Run r = check("--redact", "-f", format);
    assertEquals(1, r.code(), r.err());
    FOUND.forEach(code -> assertTrue(r.out().contains(code), code + " in " + r.out()));
    assertTrue(r.out().contains("token=REDACTED"), r.out());
    assertFalse(r.out().contains("canary"), r.out());
    if (format.equals("html") || format.equals("junit")) {
      assertFalse(r.out().contains("<i>"), r.out());
    }
    if (format.equals("junit")) {
      DocumentBuilderFactory.newInstance().newDocumentBuilder()
          .parse(new ByteArrayInputStream(r.out().getBytes(StandardCharsets.UTF_8)));
    }
  }

  @Test
  void jsonAndSarifPointAtTheLine() throws Exception {
    write();
    Path sarif = work.resolve("report.sarif");
    JsonNode findings = new ObjectMapper().readTree(check("-f", "json", "--sarif", sarif.toString()).out()).path("findings");
    assertEquals(FOUND, findings.findValuesAsText("code"));
    assertEquals(List.of("6", "5", "6"), findings.findValuesAsText("line"));
    assertEquals(List.of("ERROR", "WARNING", "WARNING"), findings.findValuesAsText("severity"));

    JsonNode run = new ObjectMapper().readTree(Files.readString(sarif)).path("runs").path(0);
    assertEquals(List.of("6", "5", "6"), run.path("results").findValuesAsText("startLine"));
    JsonNode rules = run.path("tool").path("driver").path("rules");
    assertEquals(FOUND, rules.findValuesAsText("id"));
    assertEquals("https://hls-ai-analyzer.com/checks#SCTE35_PAIR_SPLIT", rules.path(2).path("helpUri").asText());
  }

  @Test
  void everyCodeIsExplained() {
    List<CheckCatalog.Check> checks = CheckCatalog.get().all().stream().filter(c -> c.code().startsWith("SCTE35_")).toList();
    assertEquals(7, checks.size());
    for (CheckCatalog.Check c : checks) {
      Run r = run("--explain", c.code().toLowerCase());
      assertEquals(0, r.code(), r.err());
      assertEquals(List.of(c.code() + "  " + c.severity() + "  " + c.reference(), c.description(),
          "https://hls-ai-analyzer.com/checks#" + c.code()), r.out().lines().toList());
    }
  }

  @Test
  void allOfThemCanBeIgnored() throws Exception {
    write();
    Run r = check("--ignore", "SCTE35_*", "--fail-on", "info");
    assertEquals(0, r.code(), r.out() + r.err());
  }

  @Test
  void aKnownBreakThatMovedIsNotNew() throws Exception {
    write();
    Path baseline = work.resolve("baseline.json");
    check("--json", baseline.toString());
    write("# a comment\n", "# another one\n");
    Run r = check("--baseline", baseline.toString(), "--fail-on", "info");
    assertEquals(0, r.code(), r.out() + r.err());
  }
}
