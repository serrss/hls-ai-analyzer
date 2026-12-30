package ai.hlsanalyzer.report;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.analysis.Table;
import ai.hlsanalyzer.packager.Packagers;
import ai.hlsanalyzer.players.Players;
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

  String PLAYERS = "What the makers of the players write about them, compared with the stream. Nothing was played. \"Maybe\" depends on the device, or "
      + "nothing says it. For TVs, this is about their own player: an app can bring another one, such as hls.js. Players on a web page "
      + "also need the permission of the servers (--origin).";

  enum Format { TEXT, JSON, MARKDOWN, HTML, SARIF, JUNIT }

  /** The parts of a report that are a table. */
  static List<Table> tables(AnalysisReport r) {
    return Stream.concat(Packagers.tables(r).stream(), Stream.of(r.loudness() == null ? null : r.loudness().table(), r.subtitles() == null ? null : r.subtitles().table(),
        r.players() == null ? null : new Table("Where it plays", PLAYERS, List.of("Player", "Plays", "What to know"), Players.rows(r.players()))))
        .filter(Objects::nonNull).toList();
  }

  /** The lines of a cell. Only the program decides where one ends, and not a character in a name. */
  static List<String> lines(String cell) {
    return List.of(cell.split("\n", -1));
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
