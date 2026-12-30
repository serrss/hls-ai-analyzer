package ai.hlsanalyzer.report;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.analysis.StreamComparison;
import ai.hlsanalyzer.analysis.Table;
import ai.hlsanalyzer.drm.Protection;
import ai.hlsanalyzer.packager.Packagers;
import ai.hlsanalyzer.play.Playback;
import ai.hlsanalyzer.analysis.PictureQuality;
import ai.hlsanalyzer.play.Simulation;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Fixer;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

  /** Of a line in a terminal. */
  private static final int WIDTH = 96;

  private final boolean color;

  public TextRenderer(boolean color) {
    this.color = color;
  }

  @Override
  public String render(AnalysisReport r) {
    StringBuilder out = new StringBuilder();
    String nl = System.lineSeparator();
    out.append(c(BOLD, "hls-analyzer " + r.version())).append("  ").append(Sanitize.text(r.url())).append(nl);
    out.append(lines(overview(r), "", null)).append(nl);
    String program = Packagers.madeWith(r);
    out.append(program == null ? "" : lines(Sanitize.text(program), "", null) + nl).append(nl);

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
    if (r.accessibility() != null) {
      out.append(nl).append(c(BOLD, "Accessibility")).append(nl);
      r.accessibility().lines().forEach(l -> out.append("  ").append(String.format("%-19s", l.title())).append(Sanitize.text(l.text())).append(nl));
    }
    List<AnalysisReport.WatchEvent> events = History.of(r);
    if (!events.isEmpty()) {
      out.append(nl).append(c(BOLD, History.TITLE)).append(nl);
      for (AnalysisReport.WatchEvent e : events) {
        out.append("  ").append(History.time(e, events)).append("  ")
            .append(e.over() ? c(GREEN, String.format("%-8s", "OVER")) : severity(e.severity())).append(' ')
            .append(c(BOLD, e.code())).append("  ").append(c(CYAN, Sanitize.text(e.playlist()))).append(nl);
        out.append(lines(Sanitize.text(e.message()), "           ", null)).append(nl);
      }
    }
    out.append(nl).append(resultLine(r)).append(nl);
    if (r.fixes() != null) {
      r.fixes().forEach(f -> corrected(f, out));
    }
    if (r.comparison() != null) {
      compared(r.comparison(), out);
    }
    if (r.quality() != null) {
      qualities(r.quality(), out);
    }
    ReportRenderer.tables(r).forEach(t -> table(t, out));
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
        out.append(dimmed(Sanitize.text(i.basis()), "     ")).append(nl);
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

  @Override
  public String render(Overview o) {
    StringBuilder out = new StringBuilder();
    String nl = System.lineSeparator();
    out.append(c(BOLD, "hls-analyzer " + o.version())).append("  ").append(o.headline()).append(nl).append(nl);
    out.append(c(BOLD, "Streams")).append(nl);
    int width = Math.min(MAX_NAME, o.streams().stream().mapToInt(s -> Sanitize.text(s.name()).length()).max().orElse(0));
    for (Overview.Stream s : o.byUrgency()) {
      String name = Sanitize.text(s.name());
      out.append("  ").append(s.status() == null ? c(RED + BOLD, "GONE") : statusWord(String.format("%-4s", s.status()))).append("  ")
          .append(c(BOLD, name)).append(" ".repeat(Math.max(0, width - name.length()) + 2)).append(c(DIM, Sanitize.text(brief(s)))).append(nl);
    }
    if (!o.checks().isEmpty()) {
      out.append(nl).append(c(BOLD, "Findings in all streams")).append(nl);
    }
    for (Overview.Check k : o.checks()) {
      out.append("  ").append(severity(k.severity())).append(' ').append(c(BOLD, k.code())).append("  ").append(Sanitize.text(where(k, o))).append(nl);
      out.append(dimmed("e.g. " + Sanitize.text(k.message()), "           ")).append(nl);
    }
    var n = o.counts();
    out.append(nl).append(c(BOLD, "Result: ")).append(statusWord(o.status().name())).append(" — ").append(n.errors()).append(" error(s), ")
        .append(n.warnings()).append(" warning(s), ").append(n.info()).append(" info in ")
        .append(String.format(Locale.ROOT, "%.1fs", o.durationMs() / 1000.0)).append(nl);
    if (!o.notes().isEmpty()) {
      out.append(nl);
    }
    o.notes().forEach(note -> out.append(dimmed("note: " + Sanitize.text(note), "")).append(nl));
    return out.toString();
  }

  /** Longer names are rare and don't move the column for all the others. */
  private static final int MAX_NAME = 44;

  /** What is wrong with one stream, on one line. */
  static String brief(Overview.Stream s) {
    if (s.report() == null) {
      return "not loaded: " + s.error();
    }
    List<Finding> findings = s.report().findings();
    if (findings.isEmpty()) {
      return "no problems found";
    }
    // Hints aren't worth a place here when there is something more serious.
    Severity worst = findings.get(0).severity();
    List<String> codes = findings.stream().filter(f -> worst == Severity.INFO || f.severity() != Severity.INFO).map(Finding::code).distinct().toList();
    String more = codes.size() > MAX_CODES ? " and " + (codes.size() - MAX_CODES) + " more" : "";
    return String.join(", ", codes.subList(0, Math.min(MAX_CODES, codes.size()))) + more;
  }

  private static final int MAX_CODES = 3;

  /** "in 3 streams: News, Sports, Movies". */
  static String where(Overview.Check k, Overview o) {
    int all = o.totals().streams() - o.totals().notLoaded();
    if (k.streams().size() == all && all > 1) {
      return "in all " + all + " streams";
    }
    int shown = Math.min(MAX_STREAMS, k.streams().size());
    return "in " + k.streams().size() + (k.streams().size() == 1 ? " stream: " : " streams: ") + String.join(", ",
        k.streams().subList(0, shown).stream().map(n -> n.contains(",") ? '"' + n + '"' : n).toList())
        + (shown < k.streams().size() ? " and " + (k.streams().size() - shown) + " more" : "");
  }

  private static final int MAX_STREAMS = 6;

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

  private void qualities(PictureQuality q, StringBuilder out) {
    String nl = System.lineSeparator();
    out.append(nl).append(c(BOLD, PictureQuality.TITLE)).append(nl).append(lines(q.explained(), "  ", null)).append(nl);
    int width = q.variants().stream().mapToInt(s -> Sanitize.text(s.name()).length()).max().orElse(0);
    for (PictureQuality.Step s : q.variants()) {
      String name = Sanitize.text(s.name());
      out.append("  ").append(c(BOLD, name)).append(" ".repeat(width - name.length() + 2)).append(String.format(java.util.Locale.ROOT, "%-5s %7.0f kbps  %7s  %s",
          Sanitize.text(s.codec()), s.bitrateKbps(), q.score(s), c(DIM, q.gain(s)))).append(nl);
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
      if (s.container() != null && s.container().cmaf() != null) {
        parts.add("CMAF (" + s.container().cmaf() + ")");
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

  /** How many columns of a terminal a text takes. Chinese, Japanese and Korean characters take two. */
  private static int width(String text) {
    return text.codePoints().map(c -> Character.getType(c) == Character.NON_SPACING_MARK ? 0 : c >= 0x1100 && c <= 0x115F || c >= 0x2E80 && c <= 0xA4CF
        || c >= 0xAC00 && c <= 0xD7A3 || c >= 0xF900 && c <= 0xFAFF || c >= 0xFE30 && c <= 0xFE6F || c >= 0xFF00 && c <= 0xFF60 || c >= 0x20000 && c <= 0x3FFFD ? 2 : 1).sum();
  }

  private void table(Table t, StringBuilder out) {
    String nl = System.lineSeparator();
    out.append(nl).append(c(BOLD, t.title())).append(nl);
    List<List<List<String>>> rows = t.rows().stream().map(r -> r.stream().map(cell -> t.marked() ? cell.replace("`", "") : cell).map(ReportRenderer::lines)
        .map(cell -> cell.stream().map(Sanitize::text).toList()).toList()).toList();
    List<Integer> widths = new ArrayList<>();
    for (int i = 0; i < t.header().size(); i++) {
      int column = i;
      widths.add(rows.stream().flatMap(r -> r.get(column).stream()).mapToInt(TextRenderer::width).max().orElse(0));
    }
    // In a terminal, the last column is wrapped like all other text.
    int last = widths.size() - 1;
    int room = WIDTH - 2 - widths.subList(0, last).stream().mapToInt(w -> w + 3).sum();
    boolean wrapped = color && widths.get(last) > room && room > WIDTH / 3;
    for (List<List<String>> row : rows) {
      List<List<String>> cells = new ArrayList<>(row);
      if (wrapped) {
        // The first line of a text is further left, so that it is clear where the next one begins.
        cells.set(last, row.get(last).stream().flatMap(l -> wrap(l, "  ", room).substring(2).lines()).toList());
      }
      int height = cells.stream().mapToInt(List::size).max().orElse(1);
      for (int n = 0; n < height; n++) {
        StringBuilder line = new StringBuilder("  ");
        for (int i = 0; i < row.size(); i++) {
          String cell = n < cells.get(i).size() ? cells.get(i).get(n) : "";
          line.append(cell).append(" ".repeat(widths.get(i) - width(cell) + 3));
        }
        out.append(line.toString().stripTrailing()).append(nl);
      }
    }
    out.append(dimmed(t.explained(), "  ")).append(nl);
  }

  private String statusWord(String status) {
    return switch (status.strip()) {
      case "FAIL" -> c(RED + BOLD, status);
      case "WARN" -> c(YELLOW + BOLD, status);
      case "OK" -> c(GREEN + BOLD, status);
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
    return wrap(text, indent, WIDTH);
  }

  private static String wrap(String text, String indent, int width) {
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
