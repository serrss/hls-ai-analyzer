package ai.hlsanalyzer.report;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.analysis.StreamComparison;
import ai.hlsanalyzer.analysis.Table;
import ai.hlsanalyzer.packager.Packagers;
import ai.hlsanalyzer.play.Playback;
import ai.hlsanalyzer.analysis.PictureQuality;
import ai.hlsanalyzer.play.Simulation;
import ai.hlsanalyzer.probe.Content;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * One self-contained HTML page to open, attach or archive. It has no scripts and loads nothing, and
 * a Content-Security-Policy enforces that, because most of its text comes from the analyzed stream.
 */
public final class HtmlRenderer implements ReportRenderer {

  private static final String CSS = """
      :root{color-scheme:dark;--bg:#09090b;--tile:#131316;--line:#24242a;--text:#f3f1ec;--muted:#a6a6b0;--accent:#f2502e;\
      --err:#ff6b57;--warn:#f5b83d;--info:#7fb4e6;--ok:#6fd699;--mono:ui-monospace,"SF Mono",Menlo,Consolas,monospace}
      @media (prefers-color-scheme:light){:root{color-scheme:light;--bg:#fafaf8;--tile:#fff;--line:#e2e1dc;--text:#17171a;\
      --muted:#5c5c66;--accent:#c93a1b;--err:#b8280f;--warn:#8a5a00;--info:#1f5f99;--ok:#1c7a45}}
      *{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--text);font:16px/1.55 -apple-system,\
      BlinkMacSystemFont,"Segoe UI",Roboto,Arial,sans-serif}
      .bars{height:4px;background:linear-gradient(90deg,#bfbfbf 0 14.3%,#bfbf00 0 28.6%,#00bfbf 0 42.9%,#00bf00 0 57.2%,\
      #bf00bf 0 71.5%,#bf0000 0 85.8%,#0000bf 0)}
      main{width:min(1080px,100% - 32px);margin:0 auto;padding:40px 0 64px}
      h1{font-size:clamp(28px,5vw,44px);letter-spacing:-.03em;line-height:1.1;margin:0 0 8px}h2{font-size:22px;margin:40px 0 14px}
      code,.mono{font-family:var(--mono);font-size:.86em;overflow-wrap:anywhere}.muted{color:var(--muted)}a{color:inherit}
      .status{display:inline-block;padding:4px 12px;border-radius:999px;border:1px solid currentColor;font:600 13px var(--mono)}
      .FAIL,.ERROR,.error{color:var(--err)}.WARN,.WARNING,.warning{color:var(--warn)}.INFO,.info{color:var(--info)}.OK{color:var(--ok)}
      .card{background:var(--tile);border:1px solid var(--line);border-radius:14px;padding:16px 18px;margin:0 0 12px}
      .card p{margin:8px 0 0}.head{display:flex;flex-wrap:wrap;gap:4px 12px;align-items:baseline}.head b{font:600 13px var(--mono)}
      .scroll{overflow-x:auto}.scroll+.scroll{margin-top:28px}table{width:100%;border-collapse:collapse;font-size:14.5px}
      td,th{text-align:left;vertical-align:top;padding:9px 12px 9px 0;border-top:1px solid var(--line)}th{color:var(--muted);\
      font-weight:500;border-top:0}
      .shows img{display:block;width:200px;height:auto;border-radius:6px;margin-bottom:6px}.shows td:first-child{min-width:130px}
      .sim{margin:22px 0 0}.sim figcaption{color:var(--muted)}.sim b{color:var(--text)}.sim>div{display:flex;gap:14px;\
      margin-top:8px}.sim div div{flex:1;min-width:0}.sim svg{display:block;width:100%}.sim p{position:relative;height:20px;margin:4px 0 0}\
      .sim span{position:absolute;font:11px/1.4 var(--mono);color:var(--muted)}.sim ul{list-style:none;margin:0;padding:0;font:12px/22px var(--mono);color:var(--muted);white-space:nowrap}
      .sim line{stroke:var(--line)}.sim .load{fill:var(--text)}.sim .gone{fill:none;stroke:var(--warn)}\
      .sim .stall{fill:var(--err);opacity:.45}.sim .wait{fill:var(--line)}.sim *{vector-effect:non-scaling-stroke}
      .stream{padding:12px 18px;margin:0 0 8px}summary{cursor:pointer}summary::after{content:"Open";margin-left:auto;color:var(--muted);font-size:14px}\
      [open]>summary::after{content:"Close"}.stream[open]{padding-bottom:24px}\
      .stream .card{background:var(--bg)}.stream h2{font-size:18px;margin:28px 0 12px}.stream b{min-width:3.2em}.stream strong{overflow-wrap:anywhere}.stream summary strong,.stream>strong{min-width:12em}
      footer{margin-top:48px;font-size:14px;color:var(--muted)}@media print{.card{break-inside:avoid}}
      """;

  @Override
  public String render(AnalysisReport r) {
    StringBuilder h = new StringBuilder(16_384);
    start(h, r.status());
    h.append("<h1>HLS analysis</h1>\n");
    contents(h, r);
    end(h, r.version(), r.startedAt());
    return h.toString();
  }

  @Override
  public String render(Overview o) {
    StringBuilder h = new StringBuilder(65_536);
    start(h, o.status());
    h.append("<h1>HLS analysis</h1>\n<p>").append(esc(o.headline())).append(".</p>\n<p class=\"muted\">").append(o.counts().errors())
        .append(" error(s), ").append(o.counts().warnings()).append(" warning(s), ").append(o.counts().info()).append(" info in ")
        .append(String.format(Locale.ROOT, "%.1fs", o.durationMs() / 1000.0)).append(".</p>\n<h2>Streams</h2>\n");
    for (Overview.Stream s : o.byUrgency()) {
      String status = s.status() == null ? "GONE" : s.status().name();
      String row = "<b class=\"" + (s.status() == null ? "FAIL" : status) + "\">" + status + "</b><strong>" + esc(s.name()) + "</strong><span class=\"muted\">"
          + esc(TextRenderer.brief(s)) + "</span>";
      if (s.report() == null) {
        h.append("<div class=\"card stream head\">").append(row).append("</div>\n");
        continue;
      }
      h.append("<details class=\"card stream\"><summary class=\"head\">").append(row).append("</summary>\n");
      contents(h, s.report());
      h.append("</details>\n");
    }
    if (!o.checks().isEmpty()) {
      h.append("<h2>Findings in all streams</h2>\n");
    }
    for (Overview.Check k : o.checks()) {
      h.append("<div class=\"card\"><div class=\"head\"><b class=\"").append(k.severity()).append("\">").append(k.severity()).append("</b>")
          .append(check(k.code())).append("<span class=\"muted\">").append(esc(TextRenderer.where(k, o))).append("</span></div><p>")
          .append(esc(k.message())).append("</p></div>\n");
    }
    o.notes().forEach(n -> h.append("<p class=\"muted\">").append(esc(n)).append("</p>\n"));
    end(h, o.version(), o.startedAt());
    return h.toString();
  }

  private static void start(StringBuilder h, AnalysisReport.Status status) {
    h.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"UTF-8\">\n")
        .append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'; "
            + "img-src data:\">\n")
        .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
        .append("<meta name=\"robots\" content=\"noindex\">\n<title>HLS analysis: ").append(status)
        .append("</title>\n<style>\n").append(CSS).append("</style>\n</head>\n<body>\n<div class=\"bars\"></div>\n<main>\n");
    h.append("<p><span class=\"status ").append(status).append("\">").append(status).append("</span></p>\n");
  }

  private static void end(StringBuilder h, String version, Instant startedAt) {
    h.append("<footer>HLS AI Analyzer ").append(esc(version)).append(", ")
        .append(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.ROOT).withZone(ZoneOffset.UTC).format(startedAt))
        .append(". <a href=\"https://hls-ai-analyzer.com\">hls-ai-analyzer.com</a></footer>\n</main>\n</body>\n</html>\n");
  }

  /** Everything about one stream. */
  private static void contents(StringBuilder h, AnalysisReport r) {
    String program = Packagers.madeWith(r);
    h.append("<p><code>").append(esc(r.url())).append("</code></p>\n<p class=\"muted\">")
        .append(esc(TextRenderer.overview(r))).append(' ').append(r.counts().errors()).append(" error(s), ")
        .append(r.counts().warnings()).append(" warning(s), ").append(r.counts().info()).append(" info.").append(program == null ? "" : " " + esc(program)).append("</p>\n");

    if (r.ai() != null) {
      review(h, r.ai());
    }
    h.append("<h2>Findings</h2>\n");
    if (r.findings().isEmpty()) {
      h.append("<p class=\"OK\">No problems found.</p>\n");
    }
    for (Finding f : r.findings()) {
      finding(h, f, r.url());
    }
    if (r.accessibility() != null) {
      h.append("<h2>Accessibility</h2>\n<div class=\"scroll\"><table>\n<tr><th>What</th><th>Languages</th></tr>\n");
      r.accessibility().lines().forEach(l -> h.append("<tr><td>").append(l.title()).append("</td><td>").append(esc(l.text())).append("</td></tr>\n"));
      h.append("</table></div>\n");
    }
    if (r.comparison() != null) {
      compared(h, r.comparison());
    }
    List<AnalysisReport.WatchEvent> events = History.of(r);
    if (!events.isEmpty()) {
      h.append("<h2>").append(History.TITLE).append("</h2>\n<div class=\"scroll\"><table>\n<tr><th>Time</th><th>Severity</th><th>Check</th>"
          + "<th>Playlist</th><th>What happened</th></tr>\n");
      for (AnalysisReport.WatchEvent e : events) {
        h.append("<tr><td>").append(History.time(e, events)).append("</td><td>").append(e.over() ? "over" : "<b class=\""
            + cssClass(e.severity().name()) + "\">" + e.severity() + "</b>").append("</td><td><code>").append(e.code()).append("</code></td><td>")
            .append(esc(e.playlist())).append("</td><td>").append(esc(e.message())).append("</td></tr>\n");
      }
      h.append("</table></div>\n");
    }
    if (r.quality() != null) {
      qualities(h, r.quality());
    }
    for (Table t : ReportRenderer.tables(r)) {
      h.append("<h2>").append(esc(t.title())).append("</h2>\n<p class=\"muted\">").append(esc(t.explained())).append("</p>\n<div class=\"scroll\"><table>\n<tr>");
      t.header().forEach(c -> h.append("<th>").append(esc(c)).append("</th>"));
      h.append("</tr>\n");
      for (List<String> row : t.rows()) {
        h.append("<tr>");
        row.forEach(c -> h.append("<td>").append(c.startsWith("  ") ? "&emsp;" : "").append(ReportRenderer.lines(c.strip()).stream()
            .map(line -> t.marked() ? marked(line) : esc(line)).collect(Collectors.joining("<br>")))
            .append("</td>"));
        h.append("</tr>\n");
      }
      h.append("</table></div>\n");
    }
    if (r.simulation() != null) {
      simulated(h, r.simulation());
    }
    pictures(h, r);
    playlists(h, r);
    if (r.notes() != null && !r.notes().isEmpty()) {
      h.append("<h2>Notes</h2>\n<ul>\n");
      r.notes().forEach(n -> h.append("<li>").append(esc(n)).append("</li>\n"));
      h.append("</ul>\n");
    }
  }

  /** A text of the program, with what is between backticks as code. */
  private static String marked(String text) {
    String[] parts = text.split("`", -1);
    StringBuilder out = new StringBuilder(esc(parts[0]));
    for (int i = 1; i < parts.length; i++) {
      out.append(i % 2 == 0 ? esc(parts[i]) : "<code>" + esc(parts[i]) + "</code>");
    }
    return out.toString();
  }

  private static void review(StringBuilder h, AiSummary ai) {
    h.append("<h2>AI review <span class=\"muted mono\">").append(esc(ai.model())).append("</span></h2>\n<p>")
        .append(esc(ai.summary())).append("</p>\n");
    for (AiSummary.Issue i : ai.issues()) {
      h.append("<div class=\"card\"><div class=\"head\"><b class=\"").append(cssClass(i.severity())).append("\">")
          .append(esc(i.severity())).append("</b><strong>").append(esc(i.title())).append("</strong></div><p>")
          .append(esc(i.explanation())).append("</p>");
      if (!i.recommendation().isBlank()) {
        h.append("<p><strong>Fix:</strong> ").append(esc(i.recommendation())).append("</p>");
      }
      h.append("<p>").append(esc(i.basis())).append("</p>");
      h.append("</div>\n");
    }
    h.append("<p class=\"muted\">Written by a model from the findings below, which are what counts.</p>\n");
  }

  private static void finding(StringBuilder h, Finding f, String base) {
    String where = ReportRenderer.shortSource(f.source(), base) + (f.line() == null ? "" : ":" + f.line());
    h.append("<div class=\"card\"><div class=\"head\"><b class=\"").append(f.severity()).append("\">").append(f.severity())
        .append("</b>").append(check(f.code()));
    h.append("<code class=\"muted\">").append(esc(where)).append("</code></div><p>").append(esc(f.message()));
    if (f.reference() != null) {
      h.append(" <span class=\"muted\">").append(esc(f.reference())).append("</span>");
    }
    h.append("</p></div>\n");
  }

  /** The code of a check, with a link to what it means. */
  private static String check(String code) {
    return CheckCatalog.get().find(code).map(c -> "<b><a href=\"" + esc(c.url()) + "\">" + esc(code) + "</a></b>").orElse("<b>" + esc(code) + "</b>");
  }

  private static void qualities(StringBuilder h, PictureQuality q) {
    h.append("<h2>").append(PictureQuality.TITLE).append("</h2>\n<p class=\"muted\">").append(esc(q.explained())).append("</p>\n<div class=\"scroll\"><table>\n"
        + "<tr><th>Quality</th><th>Codec</th><th>Bitrate</th><th>").append(q.metric()).append("</th><th>Gain</th><th></th></tr>\n");
    double full = q.metric().equals("VMAF") ? 100 : 1;
    for (PictureQuality.Step s : q.variants()) {
      h.append("<tr><td>").append(esc(s.name())).append("</td><td>").append(esc(s.codec())).append("</td><td>").append(Math.round(s.bitrateKbps()))
          .append(" kbps</td><td>").append(q.score(s)).append("</td><td>").append(q.gain(s)).append("</td><td><svg width=\"160\" height=\"10\" "
              + "aria-hidden=\"true\"><rect width=\"160\" height=\"10\" fill=\"currentColor\" opacity=\".15\"/><rect width=\"")
          .append(Math.round(Math.max(0, Math.min(1, s.score() / full)) * 160)).append("\" height=\"10\" fill=\"currentColor\"/></svg></td></tr>\n");
    }
    h.append("</table></div>\n");
  }

  private static void simulated(StringBuilder h, Simulation s) {
    h.append("<h2>Playback, simulated</h2>\n<p class=\"muted\">").append(esc(PlaybackChart.headline(s))).append(" Each block is one segment "
        + "while it loads, in the row of its quality. An empty one was given up.</p>\n");
    for (Playback p : s.connections()) {
      h.append("<figure class=\"sim\"><figcaption><b>").append(esc(PlaybackChart.name(p))).append("</b> ").append(esc(PlaybackChart.summary(p)))
          .append("</figcaption><div><ul>");
      for (int i = s.qualities().size() - 1; i >= 0; i--) {
        h.append("<li>").append(esc(s.qualities().get(i).name())).append("</li>");
      }
      h.append("</ul><div>").append(PlaybackChart.html(s, p)).append("</div></div></figure>\n");
    }
  }

  private static void compared(StringBuilder h, StreamComparison.Result r) {
    h.append("<h2>Compared with another stream</h2>\n<p><code>").append(esc(r.reference())).append("</code></p>\n<p class=\"muted\">")
        .append(esc(r.headline())).append(".</p>\n");
    if (!r.differences().isEmpty()) {
      h.append("<div class=\"scroll\"><table>\n<tr><th>Where</th><th>What</th><th>Before</th><th>Now</th></tr>\n");
      for (StreamComparison.Difference d : r.differences()) {
        boolean changed = d.change() == StreamComparison.Change.CHANGED;
        h.append("<tr><td>").append(esc(d.subject())).append("</td><td>").append(esc(changed ? d.what() : d.text()));
        if (d.effect() != null) {
          h.append("<br><span class=\"muted\">").append(esc(d.effect())).append("</span>");
        }
        h.append("</td><td>").append(changed ? esc(d.before()) : "").append("</td><td>").append(changed ? esc(d.after()) : "")
            .append("</td></tr>\n");
      }
      h.append("</table></div>\n");
    }
    if (!r.mistakes().isEmpty()) {
      h.append("<div class=\"scroll\"><table>\n<tr><th>Severity</th><th>Check</th><th>Before</th><th>Now</th></tr>\n");
      for (StreamComparison.Mistake m : r.mistakes()) {
        h.append("<tr><td class=\"").append(m.severity()).append("\">").append(m.severity()).append("</td><td><code>").append(esc(m.code()))
            .append("</code><br><span class=\"muted\">").append(esc(m.message())).append("</span></td><td>").append(m.before())
            .append("</td><td>").append(m.after()).append("</td></tr>\n");
      }
      h.append("</table></div>\n");
    }
    r.notes().forEach(n -> h.append("<p class=\"muted\">").append(esc(n)).append("</p>\n"));
  }

  /** Enough to see what is wrong, and small enough to send the report by mail. */
  private static final int MAX_PICTURES = 120;

  /** What each quality shows, with the same time in the same column. */
  private static void pictures(StringBuilder h, AnalysisReport r) {
    List<PlaylistReport> decoded = r.playlists().stream().filter(p -> p.segments() != null
        && p.segments().stream().anyMatch(s -> s.content() != null)).toList();
    if (decoded.isEmpty()) {
      return;
    }
    h.append("<h2>What it shows</h2>\n<div class=\"scroll\"><table class=\"shows\">\n");
    int left = MAX_PICTURES;
    for (PlaylistReport p : decoded) {
      h.append("<tr><td>").append(esc(p.label() == null ? p.role() : p.label())).append("</td>");
      for (SegmentReport s : p.segments()) {
        Content c = s.content();
        h.append("<td>");
        if (c != null && c.picture() != null && left-- > 0) {
          h.append("<img alt=\"\" src=\"data:image/jpeg;base64,").append(Base64.getEncoder().encodeToString(c.picture())).append("\">");
        }
        h.append("<span class=\"muted\">").append(esc(c == null ? "not decoded" : shows(c))).append("</span></td>");
      }
      h.append("</tr>\n");
    }
    h.append("</table></div>\n");
  }

  private static String shows(Content c) {
    List<String> parts = new ArrayList<>();
    if (c.allBlack()) {
      parts.add("black");
    } else if (c.allFrozen()) {
      parts.add("frozen");
    }
    if (c.silent() != null) {
      parts.add(c.silent() ? "silent" : c.loudness() == null ? "very quiet" : String.format("%.1f LUFS", c.loudness()));
    }
    if (c.damage() > 0) {
      parts.add("broken data");
    }
    return String.join(", ", parts);
  }

  private static void playlists(StringBuilder h, AnalysisReport r) {
    h.append("<h2>Playlists</h2>\n<div class=\"scroll\"><table>\n<tr><th>Role</th><th>Playlist</th><th>Details</th></tr>\n");
    for (PlaylistReport p : r.playlists()) {
      h.append("<tr><td>").append(esc(p.role())).append("</td><td><code>")
          .append(esc(ReportRenderer.shortSource(p.uri(), r.url()))).append("</code></td><td>")
          .append(esc(TextRenderer.details(p))).append("</td></tr>\n");
    }
    h.append("</table></div>\n");
  }

  /** The model chooses the severity text, so only known values become a class name. */
  private static String cssClass(String severity) {
    String s = severity == null ? "" : severity.toLowerCase(Locale.ROOT);
    return s.equals("error") || s.equals("warning") ? s : "info";
  }

  static String esc(String s) {
    return Sanitize.text(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .replace("'", "&#39;");
  }
}
