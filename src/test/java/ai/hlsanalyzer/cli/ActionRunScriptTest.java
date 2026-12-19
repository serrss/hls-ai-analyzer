package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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
    Path java = Files.writeString(bin.resolve("java"), "#!/bin/bash\nprintf '%s\\n' \"$@\" > \"$ARGS_FILE\"\n");
    assertTrue(java.toFile().setExecutable(true));
  }

  /** The arguments the analyzer was started with. */
  private List<String> run(Map<String, String> inputs) throws Exception {
    Path args = dir.resolve("args.txt");
    ProcessBuilder pb = new ProcessBuilder("/bin/bash", SCRIPT.toString()).redirectErrorStream(true)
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
    assertEquals(0, p.exitValue(), Files.readString(dir.resolve("log.txt")));
    return Files.readAllLines(args);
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
}
