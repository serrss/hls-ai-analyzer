package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.junit.jupiter.params.provider.ValueSource;

/** Runs scripts/action-jar.sh with stubs for curl, gh and mvn that record how they were called. */
class ActionJarScriptTest {

  private static final Path SCRIPT = Path.of("scripts/action-jar.sh").toAbsolutePath();
  private static final String DOWNLOAD = "https://github.com/me/analyzer/releases/download/v1.2.3/hls-analyzer.jar";

  @TempDir
  Path dir;

  @BeforeEach
  void stubs() throws IOException {
    assumeTrue(Files.isExecutable(Path.of("/bin/bash")), "needs bash");
    Files.createDirectories(dir.resolve("bin"));
    stub("curl", "while [ $# -gt 1 ]; do [ \"$1\" = -o ] && out=$2; shift; done; echo \"curl $1\" >> \"$CALLS\"\n"
        + "[ \"${NO_RELEASE:-}\" ] && exit 22\n"
        + "case $1 in *.sha256) if command -v sha256sum > /dev/null; then sha256sum hls-analyzer.jar; "
        + "else shasum -a 256 hls-analyzer.jar; fi > \"$out\"; [ \"${TAMPERED:-}\" ] && echo x >> hls-analyzer.jar;; "
        + "*) echo released > \"$out\";; esac; exit 0");
    stub("gh", "echo \"gh $*\" >> \"$CALLS\"; exit \"${GH_EXIT:-0}\"");
    stub("mvn", "echo \"mvn $*\" >> \"$CALLS\"; echo built > \"$ACTION_PATH/target/hls-analyzer.jar\"");
    Files.createDirectories(dir.resolve("action/target"));
  }

  private void stub(String name, String body) throws IOException {
    assertTrue(Files.writeString(dir.resolve("bin").resolve(name), "#!/bin/bash\n" + body + "\n").toFile()
        .setExecutable(true));
  }

  /** Runs the script; returns the calls it made. */
  private List<String> run(String ref, Map<String, String> env) throws Exception {
    Path calls = Files.writeString(dir.resolve("calls.txt"), "");
    ProcessBuilder pb = new ProcessBuilder("/bin/bash", SCRIPT.toString()).redirectErrorStream(true)
        .redirectOutput(dir.resolve("log.txt").toFile());
    pb.environment().clear();
    pb.environment().putAll(Map.of("PATH", dir.resolve("bin") + ":/usr/bin:/bin", "CALLS", calls.toString(), "ACTION_PATH",
        dir.resolve("action").toString(), "ACTION_REF", ref, "ACTION_REPOSITORY", "me/analyzer"));
    pb.environment().putAll(env);
    Process p = pb.start();
    try {
      assertTrue(p.waitFor(20, TimeUnit.SECONDS), "the script hangs");
    } finally {
      p.destroyForcibly();
    }
    assertEquals(0, p.exitValue(), log());
    return Files.readAllLines(calls);
  }

  private String log() throws IOException {
    return Files.readString(dir.resolve("log.txt"));
  }

  private String jar() throws IOException {
    return Files.readString(dir.resolve("action/target/hls-analyzer.jar")).strip();
  }

  @Test
  void aReleaseTagUsesTheReleasedJar() throws Exception {
    List<String> calls = run("v1.2.3", Map.of());
    assertEquals(List.of("curl " + DOWNLOAD, "curl " + DOWNLOAD + ".sha256", "gh attestation verify hls-analyzer.jar "
        + "--repo me/analyzer --cert-identity "
        + "https://github.com/me/analyzer/.github/workflows/release.yml@refs/tags/v1.2.3"), calls);
    assertEquals("released", jar());
    assertEquals(List.of(), run("v1.2.3", Map.of()), "the second use in a job has it already");
  }

  @ParameterizedTest
  @ValueSource(strings = {"NO_RELEASE", "TAMPERED", "GH_EXIT"})
  void whatCantBeVerifiedIsBuilt(String problem) throws Exception {
    List<String> calls = run("v1.2.3", Map.of(problem, "1"));
    assertTrue(calls.get(calls.size() - 1).startsWith("mvn "), calls.toString());
    assertEquals("built", jar());
    assertTrue(log().contains("::notice::"), log());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "main", "v1", "0123456789abcdef0123456789abcdef01234567", "v1.2.3/../../evil", "v1.2.3-rc1"})
  void everythingElseIsBuiltFromItsSource(String ref) throws Exception {
    List<String> calls = run(ref, Map.of());
    assertEquals(1, calls.size(), calls.toString());
    assertTrue(calls.get(0).startsWith("mvn "), calls.toString());
    assertFalse(log().contains("::notice::"), log());
  }
}
