package ai.hlsanalyzer.testutil;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * Shell scripts in place of ffprobe and ffmpeg. Windows can't start them, so there a batch file next to the script starts the
 * shell that comes with Git. Killing that batch file doesn't kill the shell, so tests about killing need another system.
 */
public final class FakeProgram {

  private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
  private static final boolean MAC = System.getProperty("os.name").startsWith("Mac");
  private static final String FIRST_RUN = "--first-run";

  private FakeProgram() {}

  /**
   * @param lines of a POSIX shell script. Paths in them go through {@link #quoted}.
   * @return what to start
   */
  public static Path write(Path dir, String name, String... lines) throws IOException {
    String first = MAC ? "[ \"$1\" = " + FIRST_RUN + " ] && exit 0\n" : "";
    String script = "#!/bin/sh\n" + first + String.join("\n", lines) + "\n";
    if (!WINDOWS) {
      Path program = executable(Files.writeString(dir.resolve(name), script));
      return MAC ? runOnce(program) : program;
    }
    Path sh = shell();
    Files.writeString(dir.resolve(name + ".sh"), script);
    // The shell must neither expand the arguments as file names, nor rewrite those of the programs that it starts.
    return batch(dir, name, "set \"MSYS=noglob\"", "set \"MSYS2_ARG_CONV_EXCL=*\"", "set \"PATH=" + sh.getParent() + ";%PATH%\"",
        "\"" + sh + "\" \"%~dpn0.sh\" %*", "exit %ERRORLEVEL%");
  }

  /** macOS checks a new program when it first runs, sometimes for longer than a test lets it run. So that happens here. */
  private static Path runOnce(Path script) throws IOException {
    try {
      new ProcessBuilder(script.toString(), FIRST_RUN).start().waitFor();
      return script;
    } catch (InterruptedException e) {
      throw new IOException(e);
    }
  }

  /** It never ends by itself (or not soon), and has no child that would survive it. */
  public static Path hanging(Path dir, String name) throws IOException {
    return WINDOWS ? batch(dir, name, "if \"%~1\"==\"-version\" exit 0", ":again", "goto again")
        : write(dir, name, "[ \"$1\" = -version ] && exit 0", "exec sleep 30");
  }

  /** A path as a word of a script. */
  public static String quoted(Path p) {
    String path = p.toString();
    return "'" + (WINDOWS ? path.replace('\\', '/') : path) + "'";
  }

  private static Path batch(Path dir, String name, String... lines) throws IOException {
    return Files.writeString(dir.resolve(name + ".cmd"), "@echo off\r\n" + String.join("\r\n", lines) + "\r\n");
  }

  private static Path executable(Path script) throws IOException {
    if (!script.toFile().setExecutable(true)) {
      throw new IOException("can't make the script executable");
    }
    return script;
  }

  private static Path shell() {
    Path sh = Stream.of("ProgramFiles", "ProgramW6432", "LOCALAPPDATA").map(System::getenv).filter(d -> d != null)
        .flatMap(d -> Stream.of(Path.of(d, "Git"), Path.of(d, "Programs", "Git")))
        // The one in usr\bin is the shell itself. The other one starts it, which takes longer.
        .flatMap(git -> List.of(git.resolve("usr").resolve("bin"), git.resolve("bin")).stream()).map(d -> d.resolve("sh.exe"))
        .filter(Files::exists).findFirst().orElse(null);
    assertFalse(sh == null && System.getenv("CI") != null, "Git for Windows is missing, and most tests of ffprobe and ffmpeg need its shell");
    assumeTrue(sh != null, "needs the shell of Git for Windows");
    return sh;
  }
}
