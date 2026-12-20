package ai.hlsanalyzer.report;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.analysis.StreamComparison;
import ai.hlsanalyzer.drm.Protection;
import ai.hlsanalyzer.play.Playback;
import ai.hlsanalyzer.play.Simulation;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Fixer;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** Human-readable terminal output. */
public final class TextRenderer implements ReportRenderer {

  private static final String RESET = "\u001B[0m";
  private static final String BOLD = "\u001B[1m";
  private static final String DIM = "\u001B[2m";
  private static final String RED = "\u001B[31m";
  private static final String YELLOW = "\u001B[33m";
  private static final String GREEN = "\u001B[32m";
  private static final String CYAN = "\u001B[36m";

  private final boolean color;

  public TextRenderer(boolean color) {
    this.color = color;
  }

  @Override
  public String render(AnalysisReport r) {
    StringBuilder out = new StringBuilder();
    String nl = System.lineSeparator();
    out.append(c(BOLD, "hls-analyzer " + r.version())).append("  ").append(Sanitize.text(r.url())).append(nl);
    out.append(lines(overview(r), "", null)).append(nl).append(nl);

    if (r.playlists().size() > 1 || hasSegments(r)) {
      out.append(c(BOLD, "Playlists")).append(nl);
      for (PlaylistReport p : r.playlists()) {
        out.append(String.format("  %-9s %s%n", Sanitize.text(p.role()), Sanitize.text(ReportRenderer.shortSource(p.uri(), r.url()))));
        String details = details(p);
        if (!details.isEmpty()) {
          out.append(dimmed(Sanitize.text(details), "            ")).append(nl);
        }
      }
      out.append(nl);
    }

    if (r.findings().isEmpty()) {
      out.append(c(GREEN, "No problems found.")).append(nl);
    } else {
      out.append(c(BOLD, "Findings")).append(nl);
      for (Finding f : r.findings()) {
        String where = ReportRenderer.shortSource(f.source(), r.url()) + (f.line() == null ? "" : ":" + f.line());
        out.append("  ").append(severity(f.severity())).append(' ').append(c(BOLD, f.code()))
            .append("  ").append(c(CYAN, Sanitize.text(where))).append(nl);
        out.append(lines(Sanitize.text(f.message()), "           ", f.reference())).append(nl);
      }
    }
    out.append(nl).append(resultLine(r)).append(nl);
    if (r.fixes() != null) {
      r.fixes().forEach(f -> corrected(f, out));
    }
    if (r.comparison() != null) {
      compared(r.comparison(), out);
    }
    if (r.simulation() != null) {
      simulated(r.simulation(), out);
    }

    AiSummary ai = r.ai();
    if (ai != null) {
      out.append(nl).append(c(BOLD, "AI review")).append(c(DIM, " (" + Sanitize.text(ai.model()) + ")")).append(": ")
          .append(statusWord(Sanitize.text(ai.status()))).append(nl);
      if (!ai.summary().isBlank()) {
        out.append(lines(Sanitize.text(ai.summary()), "  ", null)).append(nl);
      }
      int n = 1;
      for (AiSummary.Issue i : ai.issues()) {
        out.append("  ").append(n++).append(". [").append(Sanitize.text(i.severity())).append("] ").append(c(BOLD, Sanitize.text(i.title()))).append(nl);
        out.append(lines(Sanitize.text(i.explanation()), "     ", null)).append(nl);
        if (!i.recommendation().isBlank()) {
          out.append(lines("Fix: " + Sanitize.text(i.recommendation()), "     ", null)).append(nl);
        }
      }
    }
    if (r.notes() != null && !r.notes().isEmpty()) {
      out.append(nl);
      for (String note : r.notes()) {
        out.append(dimmed("note: " + Sanitize.text(note), "")).append(nl);
      }
    }
    return out.toString();
  }

  /** In JSON, every change is listed. */
  private static final int MAX_CHANGES = 8;

  private void corrected(AnalysisReport.Corrected f, StringBuilder out) {
    String nl = System.lineSeparator();
    out.append(nl).append(c(BOLD, "Corrected")).append("  ").append(c(CYAN, Sanitize.text(f.file()))).append(nl);
    for (Fixer.Change x : f.changes().subList(0, Math.min(MAX_CHANGES, f.changes().size()))) {
      out.append("  ").append(x.line() != null ? "line " + x.line() : "new line " + x.newLine()).append("  ")
          .append(c(DIM, String.join(", ", x.codes()))).append(nl);
      boolean moved = x.before() != null && x.before().equals(x.after());
      if (moved) {
        out.append("    ").append(Sanitize.text(x.after())).append("  ").append(c(DIM, "(moved to line " + x.newLine() + ")"))
            .append(nl);
        continue;
      }
      if (x.before() != null) {
        out.append(c(RED, "    - " + visible(x.before()))).append(nl);
      }
      if (x.after() != null) {
        out.append(c(GREEN, "    + " + Sanitize.text(x.after()))).append(nl);
      }
    }
    if (f.changes().size() > MAX_CHANGES) {
      out.append("  and ").append(f.changes().size() - MAX_CHANGES).append(" more lines").append(nl);
    }
  }

  private void simulated(Simulation s, StringBuilder out) {
    String nl = System.lineSeparator();
    out.append(nl).append(c(BOLD, "Playback, simulated")).append(nl).append("  ").append(PlaybackChart.headline(s)).append(nl);
    int width = s.connections().stream().mapToInt(p -> PlaybackChart.name(p).length()).max().orElse(0);
    for (Playback p : s.connections()) {
      String name = PlaybackChart.name(p);
      out.append("  ").append(c(BOLD, name)).append(" ".repeat(width - name.length() + 2)).append(PlaybackChart.summary(p)).append(nl);
      if (s.qualities().size() > 1 && !p.watched().isEmpty()) {
        out.append(" ".repeat(width + 4)).append(c(DIM, PlaybackChart.shares(p))).append(nl);
      }
    }
  }

  private void compared(StreamComparison.Result r, StringBuilder out) {
    String nl = System.lineSeparator();
    out.append(nl).append(c(BOLD, "Compared with")).append("  ").append(c(CYAN, Sanitize.text(r.reference()))).append(nl);
    out.append(lines(r.headline() + ".", "  ", null)).append(nl);
    for (StreamComparison.Difference d : r.differences()) {
      String sign = switch (d.change()) {
        case ADDED -> c(GREEN, "+");
        case REMOVED -> c(RED, "-");
        case CHANGED -> c(YELLOW, "~");
      };
      out.append("  ").append(sign).append(' ').append(c(BOLD, Sanitize.text(d.subject()))).append("  ")
          .append(Sanitize.text(d.text())).append(nl);
      if (d.effect() != null) {
        out.append(dimmed(Sanitize.text(d.effect()), "    ")).append(nl);
      }
    }
    for (StreamComparison.Mistake m : r.mistakes()) {
      out.append("  ").append(m.after() > m.before() ? c(RED, "+") : c(GREEN, "-")).append(' ').append(severity(m.severity())).append(' ')
          .append(c(BOLD, m.code())).append("  ").append(m.text()).append(nl);
    }
    for (String note : r.notes()) {
      out.append(dimmed("note: " + Sanitize.text(note), "  ")).append(nl);
    }
  }

  /** A line where it shows what was wrong with it, even if that was only a space. */
  private static String visible(String line) {
    String text = Sanitize.text(line.startsWith("\uFEFF") ? "[BOM]" + line.substring(1) : line);
    return text.isEmpty() ? "(empty line)" : text.equals(text.strip()) ? text : '"' + text + '"';
  }

  static String overview(AnalysisReport r) {
    long playlists = r.playlists().size();
    long segments = r.playlists().stream().filter(p -> p.segments() != null).mapToLong(p -> p.segments().size()).sum();
    String kind;
    PlaylistReport first = r.playlists().isEmpty() ? null : r.playlists().get(0);
    if (first != null && "master".equals(first.role())) {
      kind = String.format("Master playlist with %d variant(s) and %d rendition(s).",
          first.variantCount() == null ? 0 : first.variantCount(),
          first.renditionCount() == null ? 0 : first.renditionCount());
    } else if (first != null && "media".equals(first.type())) {
      kind = "Media playlist (" + (Boolean.TRUE.equals(first.live()) ? "live" : "VOD") + ").";
    } else {
      kind = "Playlist type: " + r.playlistType() + ".";
    }
    return String.format("%s Checked %d playlist(s) and %d segment(s) in %.1fs.", kind, playlists, segments,
        r.durationMs() / 1000.0);
  }

  static String details(PlaylistReport p) {
    List<String> parts = new ArrayList<>();
    if (p.error() != null) {
      return "not fetched: " + p.error();
    }
    if (p.label() != null && !p.label().isBlank()) {
      parts.add(p.label());
    }
    if (p.version() != null) {
      parts.add("v" + p.version());
    }
    if ("media".equals(p.type())) {
      parts.add(Boolean.TRUE.equals(p.live()) ? "live" : (p.playlistType() == null ? "VOD" : p.playlistType()));
      parts.add(p.segmentCount() + " segments");
      if (p.totalDuration() != null) {
        parts.add(String.format("%.1fs", p.totalDuration()));
      }
      if (p.targetDuration() != null) {
        parts.add("target " + p.targetDuration() + "s");
      }
      if (p.partTarget() != null) {
        parts.add(String.format("LL-HLS part %.3fs", p.partTarget()));
      }
    }
    if (p.drm() != null) {
      parts.add(String.join("+", p.drm()));
    }
    if (p.segments() != null && !p.segments().isEmpty()) {
      var s = p.segments().get(0);
      if (s.probe() != null) {
        List<String> codecs = s.probe().streams().stream().map(st -> st.codec()).filter(c -> c != null).toList();
        parts.add("probed: " + String.join("+", codecs));
      }
      if (s.protection() != null && s.protection().encrypted()) {
        parts.add(s.protection().tracks().stream().map(Protection.Track::scheme).filter(Objects::nonNull).distinct()
            .collect(Collectors.joining("+")) + " encryption");
      }
      if (s.bitrateKbps() != null) {
        parts.add(String.format("%.0f kbit/s", s.bitrateKbps()));
      }
      if (s.content() != null && s.content().loudness() != null) {
        parts.add(String.format("%.1f LUFS", s.content().loudness()));
      }
    }
    return String.join(" · ", parts);
  }

  private String resultLine(AnalysisReport r) {
    var c = r.counts();
    String counts = c.errors() + " error(s), " + c.warnings() + " warning(s), " + c.info() + " info";
    return c(BOLD, "Result: ") + statusWord(r.status().name()) + " — " + counts;
  }

  private String statusWord(String status) {
    return switch (status) {
      case "FAIL" -> c(RED + BOLD, "FAIL");
      case "WARN" -> c(YELLOW + BOLD, "WARN");
      case "OK" -> c(GREEN + BOLD, "OK");
      default -> status;
    };
  }

  private String severity(Severity s) {
    String label = String.format("%-8s", s.name());
    return switch (s) {
      case ERROR -> c(RED, label);
      case WARNING -> c(YELLOW, label);
      case INFO -> c(DIM, label);
    };
  }

  private static boolean hasSegments(AnalysisReport r) {
    return r.playlists().stream().anyMatch(p -> p.segments() != null && !p.segments().isEmpty());
  }

  private String c(String code, String text) {
    return color ? code + text + RESET : text;
  }

  private String dimmed(String text, String indent) {
    return lines(text, indent, null).lines().map(l -> c(DIM, l)).collect(Collectors.joining(System.lineSeparator()));
  }

  /**
   * Text, followed by a dimmed reference if there is one. In a terminal, long lines are wrapped. Everywhere else
   * they stay whole, so that other programs can search them.
   */
  private String lines(String text, String indent, String reference) {
    if (!color) {
      return indent + text + (reference == null ? "" : " (" + reference + ")");
    }
    if (reference == null) {
      return wrap(text, indent);
    }
    String end = "(" + reference.replace(' ', '\u00A0') + ")"; // in one piece
    String wrapped = wrap(text + " " + end, indent);
    return wrapped.substring(0, wrapped.length() - end.length()) + c(DIM, "(" + reference + ")");
  }

  static String wrap(String text, String indent) {
    int width = 96;
    StringBuilder out = new StringBuilder();
    StringBuilder line = new StringBuilder(indent);
    for (String word : text.split("\\s+")) {
      if (line.length() + word.length() + 1 > width && line.length() > indent.length()) {
        out.append(line).append(System.lineSeparator());
        line = new StringBuilder(indent);
      }
      if (line.length() > indent.length()) {
        line.append(' ');
      }
      line.append(word);
    }
    out.append(line);
    return out.toString();
  }
}
