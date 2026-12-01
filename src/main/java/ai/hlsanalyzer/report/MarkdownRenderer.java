package ai.hlsanalyzer.report;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.validate.Finding;

/** Markdown report, e.g. for a CI job summary or a pull request comment. */
public final class MarkdownRenderer implements ReportRenderer {

  @Override
  public String render(AnalysisReport r) {
    StringBuilder md = new StringBuilder();
    md.append("# HLS analysis: ").append(r.status()).append("\n\n");
    md.append("`").append(Sanitize.text(r.url())).append("`\n\n");
    var c = r.counts();
    md.append(TextRenderer.overview(r)).append(" **").append(c.errors()).append("** error(s), **")
        .append(c.warnings()).append("** warning(s), ").append(c.info()).append(" info.\n\n");

    if (r.playlists().size() > 1) {
      md.append("## Playlists\n\n| Role | Playlist | Details |\n|---|---|---|\n");
      for (PlaylistReport p : r.playlists()) {
        md.append("| ").append(cell(p.role())).append(" | `").append(cell(ReportRenderer.shortSource(p.uri(), r.url())))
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
        md.append("| ").append(f.severity()).append(" | `").append(f.code()).append("` | `").append(cell(where))
            .append("` | ").append(cell(msg)).append(" |\n");
      }
    }

    AiSummary ai = r.ai();
    if (ai != null) {
      md.append("\n## AI review (").append(Sanitize.text(ai.model())).append("): ").append(Sanitize.text(ai.status())).append("\n\n");
      md.append(Sanitize.text(ai.summary())).append("\n\n");
      int n = 1;
      for (AiSummary.Issue i : ai.issues()) {
        md.append(n++).append(". **").append(Sanitize.text(i.title())).append("** _(").append(Sanitize.text(i.severity())).append(")_  \n   ")
            .append(Sanitize.text(i.explanation()));
        if (!i.recommendation().isBlank()) {
          md.append("  \n   Fix: ").append(Sanitize.text(i.recommendation()));
        }
        md.append('\n');
      }
    }
    if (r.notes() != null && !r.notes().isEmpty()) {
      md.append('\n');
      for (String note : r.notes()) {
        md.append("> ").append(Sanitize.text(note)).append('\n');
      }
    }
    return md.toString();
  }

  private static String cell(String s) {
    return Sanitize.text(s).replace("|", "\\|").replace("\n", " ");
  }
}
