package ai.hlsanalyzer.cli;

import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import ai.hlsanalyzer.report.JsonRenderer;
import ai.hlsanalyzer.security.Secrets;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.function.Consumer;

/**
 * The file of {@code --events}: one JSON object per line, written the moment something happens. New lines go to the end of a
 * file that is there already, so that a watch that is started again goes on with it.
 */
final class EventLog implements AutoCloseable {

  private final OutputStream out;
  private final boolean redact;
  private final Consumer<String> problem;
  private boolean broken;

  /** @param problem gets told once when nothing can be written anymore */
  EventLog(Path file, boolean redact, Consumer<String> problem) throws IOException {
    this.out = Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    this.redact = redact;
    this.problem = problem;
  }

  /** @param stream the name in a list, or null when there is one stream */
  Consumer<WatchEvent> of(String stream) {
    return e -> write(stream, redact ? e.redacted() : e);
  }

  private synchronized void write(String stream, WatchEvent e) {
    if (broken) {
      return;
    }
    try {
      // In one piece, so that somebody who reads along sees whole lines.
      out.write((JsonRenderer.line(redact && stream != null ? Secrets.redact(stream) : stream, e) + "\n").getBytes(StandardCharsets.UTF_8));
    } catch (IOException x) {
      broken = true; // a full disk is no reason to stop watching
      problem.accept("--events: " + x.getMessage());
    }
  }

  @Override
  public void close() throws IOException {
    out.close();
  }
}
