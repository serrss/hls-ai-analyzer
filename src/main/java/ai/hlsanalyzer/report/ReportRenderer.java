package ai.hlsanalyzer.report;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.analysis.Table;
import ai.hlsanalyzer.validate.Severity;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** Renders a report in one output format. */
public interface ReportRenderer {

  String render(AnalysisReport report);

  /** The report of a list of streams. */
  String render(Overview overview);

  /**
   * @param color      use terminal colors in the text format
   * @param workingDir directory that SARIF file paths are relative to
   */
  static ReportRenderer of(Format format, boolean color, Path workingDir) {
    return of(format, color, workingDir, Severity.ERROR);
  }

  /** As above, with the severity from which a finding is a failed test in the JUnit format. */
  static ReportRenderer of(Format format, boolean color, Path workingDir, Severity failOn) {
    return switch (format) {
      case TEXT -> new TextRenderer(color);
      case JSON -> new JsonRenderer();
      case MARKDOWN -> new MarkdownRenderer();
      case HTML -> new HtmlRenderer();
      case SARIF -> new SarifRenderer(workingDir);
      case JUNIT -> new JunitRenderer(failOn);
    };
  }

  enum Format { TEXT, JSON, MARKDOWN, HTML, SARIF, JUNIT }

  /** The parts of a report that are a table. */
  static List<Table> tables(AnalysisReport r) {
    return Stream.of(r.loudness() == null ? null : r.loudness().table(), r.subtitles() == null ? null : r.subtitles().table()).filter(Objects::nonNull).toList();
  }

  /** Shows {@code source} relative to the directory of {@code base} when it is under it. */
  static String shortSource(String source, String base) {
    if (source == null) {
      return "";
    }
    // Path.toUri() writes file:///x while URI.resolve() yields file:/x; compare them the same way.
    source = source.replace("file:///", "file:/");
    if (base != null) {
      base = base.replace("file:///", "file:/");
      int slash = base.lastIndexOf('/');
      String dir = slash >= 0 ? base.substring(0, slash + 1) : base;
      if (source.equals(base)) {
        return source.substring(dir.length());
      }
      if (source.startsWith(dir)) {
        return source.substring(dir.length());
      }
    }
    return source;
  }
}
