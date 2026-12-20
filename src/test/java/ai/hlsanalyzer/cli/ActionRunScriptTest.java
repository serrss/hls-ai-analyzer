package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.report.JsonRenderer;
import ai.hlsanalyzer.testutil.Reports;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Runs scripts/action-run.sh with a stub {@code java} that records its arguments, in an empty environment. */
class ActionRunScriptTest {

  private static final Path SCRIPT = Path.of("scripts/action-run.sh").toAbsolutePath();

  @TempDir
  Path dir;

  @BeforeEach
  void stubJava() throws IOException {
    assumeTrue(Files.isExecutable(Path.of("/bin/bash")), "needs bash");
    Path bin = Files.createDirectories(dir.resolve("bin"));
    Path java = Files.writeString(bin.resolve("java"), "#!/bin/bash\nprintf '%s\\n' \"$@\" > \"$ARGS_FILE\"\ncat > \"$ARGS_FILE.stdin\"\n"
        + "while [ $# -gt 0 ]; do [ \"$1\" = --json ] && [ -n \"${REPORT:-}\" ] && cp \"$REPORT\" \"$2\"; shift; done\nexit \"${EXIT:-0}\"\n");
    assertTrue(java.toFile().setExecutable(true));
  }

  /** The arguments the analyzer was started with. */
  private List<String> run(Map<String, String> inputs) throws Exception {
    assertEquals(0, start(inputs), Files.readString(dir.resolve("log.txt")));
    return Files.readAllLines(dir.resolve("args.txt"));
  }

  /** The exit code of the script. */
  private int start(Map<String, String> inputs) throws Exception {
    Path args = dir.resolve("args.txt");
    ProcessBuilder pb = new ProcessBuilder("/bin/bash", SCRIPT.toString()).directory(dir.toFile()).redirectErrorStream(true)
        .redirectOutput(dir.resolve("log.txt").toFile());
    pb.environment().clear();
    pb.environment().putAll(Map.of("PATH", dir.resolve("bin") + ":/usr/bin:/bin", "ARGS_FILE", args.toString(),
        "RUNNER_TEMP", dir.toString(), "ANALYZER_JAR", "analyzer.jar", "INPUT_URL", "out/master.m3u8"));
    pb.environment().putAll(inputs);
    Process p = pb.start();
    try {
      assertTrue(p.waitFor(20, TimeUnit.SECONDS), "the script hangs");
    } finally {
      p.destroyForcibly();
    }
    return p.exitValue();
  }

  @Test
  void noAiWithoutAnyKeyOrProvider() throws Exception {
    assertTrue(run(Map.of()).contains("--no-ai"));
    // What the action passes when its inputs are left empty.
    assertTrue(run(Map.of("OPENAI_API_KEY", "", "ANTHROPIC_API_KEY", "", "GEMINI_API_KEY", "", "HLS_AI_PROVIDER", ""))
        .contains("--no-ai"));
  }

  @ParameterizedTest
  @CsvSource({"OPENAI_API_KEY, test-key-not-real", "ANTHROPIC_API_KEY, test-key-not-real",
      "GEMINI_API_KEY, test-key-not-real", "HLS_AI_PROVIDER, ollama"})
  void anyKeyOrProviderTurnsTheReviewOn(String name, String value) throws Exception {
    List<String> args = run(Map.of(name, value, "INPUT_ARGS", "--model m"));
    assertFalse(args.contains("--no-ai"), args.toString());
    assertFalse(args.contains("test-key-not-real"), "keys stay out of the process list: " + args);
    assertEquals("m", args.get(args.indexOf("--model") + 1));
    assertEquals("out/master.m3u8", args.get(args.size() - 1));
  }

  /** They come after the defaults, so they win, and before the report files, so they can't move those. */
  @Test
  void extraArgumentsStandBetweenTheDefaultsAndTheReports() throws Exception {
    List<String> args = run(Map.of("INPUT_ARGS", "--sample spread --segments 3\n--ignore TAB_CHARACTER\n  -o x.md\n"));
    assertEquals(List.of("--sample", "spread", "--segments", "3", "--ignore", "TAB_CHARACTER", "-o", "x.md", "-f",
        "markdown", "-o"), args.subList(args.indexOf("--sample"), args.indexOf("--json") - 1));
    assertTrue(args.indexOf("--segments") < args.indexOf("--sample"), args.toString());
  }

  @Test
  void everyRunHasItsOwnReports() throws Exception {
    List<String> first = run(Map.of());
    List<String> second = run(Map.of());
    for (String option : List.of("-o", "--json", "--sarif")) {
      assertNotEquals(first.get(first.indexOf(option) + 1), second.get(second.indexOf(option) + 1));
    }
  }

  @Test
  void providerOnALaterLineTurnsTheReviewOn() throws Exception {
    assertFalse(run(Map.of("INPUT_ARGS", "--model m\n--ai-provider ollama")).contains("--no-ai"));
  }

  @Test
  void providerInTheExtraArgumentsTurnsTheReviewOn() throws Exception {
    assertFalse(run(Map.of("INPUT_ARGS", "--ai-provider ollama --model m")).contains("--no-ai"));
    assertFalse(run(Map.of("INPUT_ARGS", "--ai-provider=ollama --model m")).contains("--no-ai"));
  }

  // ------------------------------------------------------------------ streams

  private static Map<String, String> streams(String value) {
    return Map.of("INPUT_URL", "", "INPUT_STREAMS", value);
  }

  private String stdin() throws IOException {
    return Files.readString(dir.resolve("args.txt.stdin"));
  }

  @Test
  void aFileWithAListIsGivenByItsName() throws Exception {
    Files.writeString(dir.resolve("my channels.txt"), "https://example.com/a.m3u8 A\n");
    List<String> args = run(streams("my channels.txt"));
    assertEquals(List.of("--streams", "my channels.txt"), args.subList(args.size() - 2, args.size()));
    assertFalse(args.contains("out/master.m3u8"), args.toString());
    assertFalse(args.contains(""), "an empty URL would be one more argument: " + args);
  }

  /** Lines that look like options or shell code are text. */
  @Test
  void aListInTheWorkflowGoesThroughStdinAsItIs() throws Exception {
    String list = "https://example.com/a.m3u8?x=1&y=$(touch pwned)  A `touch pwned`\n-o x.md\n# 'a \"comment\n*\n\\n ${HOME}\n";
    List<String> args = run(streams(list));
    assertEquals(List.of("--streams", "-"), args.subList(args.size() - 2, args.size()));
    assertEquals(list.strip(), stdin().strip());
    assertFalse(args.contains("x.md"), args.toString());
    assertFalse(Files.exists(dir.resolve("pwned")));
  }

  @Test
  void aSingleLineThatIsNoFileIsAListToo() throws Exception {
    assertTrue(run(streams("https://example.com/a.m3u8 A")).contains("-"));
    assertEquals("https://example.com/a.m3u8 A", stdin().strip());
  }

  @Test
  void aListUsesTheOtherInputsLikeAUrlDoes() throws Exception {
    Map<String, String> inputs = new java.util.HashMap<>(streams("https://example.com/a.m3u8"));
    inputs.putAll(Map.of("INPUT_FAIL_ON", "warning", "INPUT_SEGMENTS", "0", "INPUT_PROFILE", "apple", "INPUT_ARGS", "--jobs 8"));
    List<String> args = run(inputs);
    for (String option : List.of("--fail-on warning", "--segments 0", "--profile apple", "--jobs 8", "-f markdown")) {
      assertEquals(option.split(" ")[1], args.get(args.indexOf(option.split(" ")[0]) + 1), args.toString());
    }
    assertTrue(args.contains("--redact") && args.contains("--no-ai"), args.toString());
  }

  @Test
  void quotesKeepTheSpacesInAnArgument() throws Exception {
    List<String> args = run(Map.of("INPUT_ARGS", "--compare \"my folder/a.m3u8\"\n--ignore 'A B'C  --baseline \"\" --sample spread"));
    assertEquals(List.of("--compare", "my folder/a.m3u8", "--ignore", "A BC", "--baseline", "", "--sample", "spread"),
        args.subList(args.indexOf("--compare"), args.indexOf("--compare") + 8));
    args = run(Map.of("INPUT_ARGS", "--compare it's/a.m3u8 --sample spread"));
    assertEquals(List.of("--compare", "it's/a.m3u8", "--sample", "spread"), args.subList(args.indexOf("--compare"), args.indexOf("--compare") + 4));
  }

  @Test
  void aUrlIsStillTheLastArgumentAndNothingIsAList() throws Exception {
    List<String> args = run(Map.of("INPUT_STREAMS", ""));
    assertEquals("out/master.m3u8", args.get(args.size() - 1));
    assertFalse(args.contains("--streams"), args.toString());
  }

  @Test
  void eitherAUrlOrAListIsNeeded() throws Exception {
    assertEquals(2, start(Map.of("INPUT_STREAMS", "channels.txt")));
    assertTrue(Files.readString(dir.resolve("log.txt")).contains("::error::Use 'url' for one stream or 'streams' for a list, not both."));
    assertEquals(2, start(streams("")));
    assertTrue(Files.readString(dir.resolve("log.txt")).contains("::error::Either the 'url' or the 'streams' input is required."));
    assertFalse(Files.exists(dir.resolve("args.txt")), "the analyzer was started");
  }

  /** The reports of the streams in it have a status of their own. */
  @Test
  void theStatusIsThatOfTheWholeList() throws Exception {
    AnalysisReport fine = Reports.report();
    Overview all = Overview.of(List.of(new Overview.Stream("Fine", Reports.URL, null, fine),
        new Overview.Stream("\"status\" : \"OK\"", "https://example.com/a.m3u8", "HTTP 404", null)), Reports.STARTED, 1, List.of());
    Path report = Files.writeString(dir.resolve("report.json"), new JsonRenderer().render(all));
    Map<String, String> inputs = new java.util.HashMap<>(streams("https://example.com/a.m3u8"));
    inputs.putAll(Map.of("REPORT", report.toString(), "EXIT", "3", "GITHUB_OUTPUT", dir.resolve("outputs.txt").toString()));
    assertEquals(3, start(inputs), "the exit code of the analyzer");
    assertEquals("status=FAIL", Files.readAllLines(dir.resolve("outputs.txt")).get(0));
  }
}
