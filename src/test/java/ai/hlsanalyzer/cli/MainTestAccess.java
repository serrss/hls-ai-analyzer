package ai.hlsanalyzer.cli;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Runs the package-private {@link Main} for tests in other packages. */
public final class MainTestAccess {

  private MainTestAccess() {}

  /**
   * What the program prints, such as the report.
   *
   * @throws AssertionError with its complaint when it can't check the stream
   */
  public static String output(Path dir, List<String> arguments) {
    Main main = new Main();
    main.env = Map.of();
    main.workingDir = dir;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    int code = cl.execute(arguments.toArray(String[]::new));
    if (code > 1) { // 1 only says that there are errors in the stream
      throw new AssertionError("exit code " + code + " for " + arguments + ": " + err);
    }
    return out.toString();
  }
}
