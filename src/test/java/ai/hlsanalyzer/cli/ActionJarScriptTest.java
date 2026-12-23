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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Runs scripts/action-jar.sh with stubs for curl, gh and mvn that record how they were called. */
class ActionJarScriptTest {

  private static final Path SCRIPT = Path.of("scripts/action-jar.sh").toAbsolutePath();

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

  private static String download(String tag) {
    return "https://github.com/me/analyzer/releases/download/" + tag + "/hls-analyzer.jar";
  }

  /** What it takes to use the jar of a release: both files, and the attestation for its tag. */
  private static List<String> released(String tag) {
    return List.of("curl " + download(tag), "curl " + download(tag) + ".sha256", "gh attestation verify hls-analyzer.jar "
        + "--repo me/analyzer --cert-identity https://github.com/me/analyzer/.github/workflows/release.yml@refs/tags/" + tag);
  }

  private void pom(String version) throws IOException {
    Files.writeString(dir.resolve("action/pom.xml"), "<project>\n  <artifactId>a</artifactId>\n  <version>" + version
        + "</version>\n  <dependencies>\n    <dependency>\n      <version>1.9.9</version>\n    </dependency>\n  </dependencies>\n</project>\n");
  }

  private void assertBuilt(List<String> calls) throws IOException {
    assertEquals(1, calls.size(), calls.toString());
    assertTrue(calls.get(0).startsWith("mvn "), calls.toString());
    assertEquals("built", jar());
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
    assertEquals(released("v1.2.3"), calls);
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

  @Test
  void aReleaseCandidateIsARelease() throws Exception {
    assertEquals(released("v1.2.3-rc.1"), run("v1.2.3-rc.1", Map.of()));
    assertEquals("released", jar());
  }

  @ParameterizedTest
  @CsvSource({"v1, 1.2.3, v1.2.3", "v1, 1.2.3-rc.1, v1.2.3-rc.1", "v12, 12.0.1, v12.0.1"})
  void aMajorVersionIsTheReleaseInThePom(String ref, String version, String tag) throws Exception {
    pom(version);
    assertEquals(released(tag), run(ref, Map.of()));
    assertEquals("released", jar());
    assertTrue(log().contains("Using the released jar " + tag), log());
  }

  @ParameterizedTest
  @CsvSource({"v1, 2.0.0", "v1, 10.2.3", "v1, 1.3.0-SNAPSHOT", "v1, 1.2.3/../../evil", "v1, ''", "v2, 1.2.3", "main, 1.2.3", "v1.2, 1.2.3"})
  void aPomOfSomethingElseIsBuilt(String ref, String version) throws Exception {
    pom(version);
    assertBuilt(run(ref, Map.of()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"NO_RELEASE", "TAMPERED", "GH_EXIT"})
  void aMajorVersionThatCantBeVerifiedIsBuilt(String problem) throws Exception {
    pom("1.2.3");
    List<String> calls = run("v1", Map.of(problem, "1"));
    assertTrue(calls.get(calls.size() - 1).startsWith("mvn "), calls.toString());
    assertEquals("built", jar());
    assertTrue(log().contains("::notice::The released jar v1.2.3 "), log());
  }

  /** The first version in the real pom.xml is that of the project. */
  @Test
  void theVersionIsFoundInTheRealPom() throws Exception {
    String pom = Files.readString(Path.of("pom.xml"));
    String version = pom.replaceFirst("(?s).*?<artifactId>hls-analyzer</artifactId>\\s*<version>([^<]+)</version>.*", "$1");
    assumeTrue(version.matches("\\d+\\.\\d+\\.\\d+(-rc\\.\\d+)?"), version + " is no release");
    Files.writeString(dir.resolve("action/pom.xml"), pom);
    assertEquals(released("v" + version), run("v" + version.replaceFirst("\\..*", ""), Map.of()));
  }
}
