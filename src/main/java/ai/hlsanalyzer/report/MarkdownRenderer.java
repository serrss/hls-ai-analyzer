package ai.hlsanalyzer.report;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.analysis.StreamComparison;
import ai.hlsanalyzer.play.Playback;
import ai.hlsanalyzer.play.Simulation;
import ai.hlsanalyzer.validate.Finding;
import java.util.Locale;

/** Markdown report, e.g. for a CI job summary or a pull request comment. */
public final class MarkdownRenderer implements ReportRenderer {

  @Override
  public String render(AnalysisReport r) {
    StringBuilder md = new StringBuilder();
    md.append("# HLS analysis: ").append(r.status()).append("\n\n");
    md.append("`").append(code(r.url())).append("`\n\n");
    var c = r.counts();
    md.append(TextRenderer.overview(r)).append(" **").append(c.errors()).append("** error(s), **")
        .append(c.warnings()).append("** warning(s), ").append(c.info()).append(" info.\n\n");

    if (r.playlists().size() > 1) {
      md.append("## Playlists\n\n| Role | Playlist | Details |\n|---|---|---|\n");
      for (PlaylistReport p : r.playlists()) {
        md.append("| ").append(cell(p.role())).append(" | `").append(code(ReportRenderer.shortSource(p.uri(), r.url())))
            .append("` | ").append(cell(TextRenderer.details(p))).append(" |\n");
      }
      md.append('\n');
    }

    md.append("## Findings\n\n");
    if (r.findings().isEmpty()) {
      md.append("No problems found.\n");
    } else {
      md.append("| Severity | Code | Where | Message |\n|---|---|---|---|\n");
      for (Finding f : r.findings()) {
        String where = ReportRenderer.shortSource(f.source(), r.url()) + (f.line() == null ? "" : ":" + f.line());
        String msg = f.message() + (f.reference() == null ? "" : " (" + f.reference() + ")");
        md.append("| ").append(f.severity()).append(" | `").append(f.code()).append("` | `").append(code(where))
            .append("` | ").append(cell(msg)).append(" |\n");
      }
    }

    if (r.comparison() != null) {
      compared(md, r.comparison());
    }
    if (r.simulation() != null) {
      simulated(md, r.simulation());
    }

    AiSummary ai = r.ai();
    if (ai != null) {
      md.append("\n## AI review (").append(inline(ai.model())).append("): ").append(inline(ai.status())).append("\n\n");
      md.append(inline(ai.summary())).append("\n\n");
      int n = 1;
      for (AiSummary.Issue i : ai.issues()) {
        md.append(n++).append(". **").append(inline(i.title())).append("** _(").append(inline(i.severity())).append(")_  \n   ")
            .append(inline(i.explanation()));
        if (!i.recommendation().isBlank()) {
          md.append("  \n   Fix: ").append(inline(i.recommendation()));
        }
        md.append('\n');
      }
    }
    if (r.notes() != null && !r.notes().isEmpty()) {
      md.append('\n');
      for (String note : r.notes()) {
        md.append("> ").append(inline(note)).append('\n');
      }
    }
    return md.toString();
  }

  private static void simulated(StringBuilder md, Simulation s) {
    md.append("\n## Playback, simulated\n\n").append(inline(PlaybackChart.headline(s))).append("\n\n| Connection | First picture | Stalls | Average "
        + "| On screen |\n|---|---|---|---|---|\n");
    for (Playback p : s.connections()) {
      md.append("| ").append(cell(PlaybackChart.name(p))).append(" | ").append(p.startup() == null ? "never"
          : String.format(Locale.ROOT, "%.1fs", p.startup())).append(" | ").append(p.startup() == null ? "" : PlaybackChart.stalls(p)).append(" | ")
          .append(PlaybackChart.rate(p.kbps())).append(" | ").append(cell(PlaybackChart.shares(p))).append(" |\n");
    }
  }

  private static void compared(StringBuilder md, StreamComparison.Result r) {
    md.append("\n## Compared with `").append(code(r.reference())).append("`\n\n").append(r.headline()).append(".\n");
    if (!r.differences().isEmpty()) {
      md.append("\n| Where | What changed | Effect |\n|---|---|---|\n");
      for (StreamComparison.Difference d : r.differences()) {
        md.append("| ").append(cell(d.subject())).append(" | ").append(cell(d.text())).append(" | ")
            .append(cell(d.effect() == null ? "" : d.effect())).append(" |\n");
      }
    }
    if (!r.mistakes().isEmpty()) {
      md.append("\n| Severity | Check | Before | Now | Message |\n|---|---|---|---|---|\n");
      for (StreamComparison.Mistake m : r.mistakes()) {
        md.append("| ").append(m.severity()).append(" | `").append(m.code()).append("` | ").append(m.before()).append(" | ")
            .append(m.after()).append(" | ").append(cell(m.message())).append(" |\n");
      }
    }
    for (String note : r.notes()) {
      md.append("\n> ").append(inline(note)).append('\n');
    }
  }

  /** Text as it is: a playlist or a model must not put links, images or HTML of its own into the report. */
  private static String inline(String s) {
    return Sanitize.text(s).replace("](", "]\\(").replaceAll("<(?=[A-Za-z/!?])", "&lt;").replace("\n", " ");
  }

  private static String cell(String s) {
    return inline(s).replace("\\|", "\\&#124;").replace("|", "\\|");
  }

  /** Text between backticks, where only the pipe of a table can be escaped. */
  private static String code(String s) {
    return Sanitize.text(s).replace("`", "%60").replace("\\|", "%5C%7C").replace("|", "\\|").replace("\n", " ");
  }
}
