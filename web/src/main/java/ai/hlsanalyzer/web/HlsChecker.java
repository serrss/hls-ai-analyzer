package ai.hlsanalyzer.web;

import ai.hlsanalyzer.analysis.AnalysisOptions.Profile;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.analysis.TextAnalysis;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.analysis.TextAnalysis.Link;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Fixer;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSExport;
import org.teavm.jso.JSObject;
import org.teavm.jso.core.JSArrayReader;

/**
 * What {@code hls-checker.js} exports. The same classes as on the command line do the checks, so both always say the same.
 * See web/README.md for how to use it.
 */
public final class HlsChecker {

  static final String VERSION = "0.11.0";
  /** For a playlist that was pasted, so nobody knows where it is from. */
  private static final String NO_URL = "file:///playlist.m3u8";

  private HlsChecker() {}

  /** {@code links({url, text})}: the media playlists that a master playlist lists, as {@code [{role, label, url}]}. */
  @JSExport
  public static JSObject links(JSObject playlist) {
    Json json = new Json().open('[');
    for (Link l : TextAnalysis.links(get(playlist, "text", ""), finalUri(playlist))) {
      json.open('{').put("role", l.role()).put("label", l.label()).put("url", l.uri().toString()).close('}');
    }
    return parse(json.close(']').toString());
  }

  /**
   * {@code check([top, ...others], {profile, now})}: the report, in the format of {@code --format json}.
   *
   * <p>A playlist is {@code {url, text}}: where the master playlist says it is, and its content. {@code finalUrl} is where it came
   * from when the server redirected. One that couldn't be loaded has a {@code problem} such as {@code "HTTP 404"} instead of a
   * text. {@code now}, in milliseconds since 1970, is for the checks that compare with the present.
   */
  @JSExport
  public static JSObject check(JSArrayReader<JSObject> playlists, JSObject options) {
    List<Document> all = new ArrayList<>();
    for (int i = 0; i < playlists.getLength(); i++) {
      JSObject p = playlists.get(i);
      all.add(new Document(uri(get(p, "url", NO_URL)), finalUri(p), get(p, "text", i == 0 ? "" : null),
          get(p, "problem", "nothing")));
    }
    if (all.isEmpty()) {
      throw new IllegalArgumentException("check() needs a list with at least one playlist");
    }
    String profile = get(options, "profile", "none");
    if (!profile.equals("none") && !profile.equals("apple")) {
      throw new IllegalArgumentException("Unknown profile " + profile + ": there are none and apple");
    }
    String now = get(options, "now", null);
    return parse(json(TextAnalysis.check(all.get(0), all.subList(1, all.size()), Profile.valueOf(profile.toUpperCase(Locale.ROOT)),
        now == null ? Instant.now() : Instant.ofEpochMilli((long) Double.parseDouble(now)), VERSION)));
  }

  /**
   * {@code fix([playlist, ...])}: those that have mistakes with only one sensible correction, corrected, as
   * {@code [{url, text, changes: [{codes, line, newLine, before, after}]}]}.
   */
  @JSExport
  public static JSObject fix(JSArrayReader<JSObject> playlists) {
    Json json = new Json().open('[');
    for (int i = 0; i < playlists.getLength(); i++) {
      JSObject p = playlists.get(i);
      Fixer.Result fixed = Fixer.fix(get(p, "text", ""), finalUri(p));
      if (fixed.changes().isEmpty()) {
        continue;
      }
      json.open('{').put("url", get(p, "url", NO_URL)).put("text", fixed.text()).name("changes").open('[');
      for (Fixer.Change c : fixed.changes()) {
        json.open('{').name("codes").strings(c.codes()).put("line", c.line()).put("newLine", c.newLine())
            .put("before", c.before()).put("after", c.after()).close('}');
      }
      json.close(']').close('}');
    }
    return parse(json.close(']').toString());
  }

  @JSExport
  public static String version() {
    return VERSION;
  }

  private static URI finalUri(JSObject playlist) {
    return uri(get(playlist, "finalUrl", get(playlist, "url", NO_URL)));
  }

  private static URI uri(String url) {
    try {
      return Uris.parse(url);
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("Not a valid URL: " + url);
    }
  }

  private static String get(JSObject o, String name, String otherwise) {
    String value = property(o, name);
    return value == null ? otherwise : value;
  }

  @JSBody(params = {"o", "name"}, script = "var v = o ? o[name] : null; return v === undefined || v === null ? null : String(v);")
  private static native String property(JSObject o, String name);

  private static String json(AnalysisReport r) {
    Json json = new Json().open('{').put("tool", r.tool()).put("version", r.version()).put("url", r.url())
        .put("playlistType", r.playlistType()).put("startedAt", r.startedAt().toString()).put("status", r.status().name());
    json.name("counts").open('{').put("errors", r.counts().errors()).put("warnings", r.counts().warnings())
        .put("info", r.counts().info()).close('}');
    json.name("playlists").open('[');
    for (PlaylistReport p : r.playlists()) {
      json.open('{').put("role", p.role()).put("uri", p.uri()).put("label", p.label()).put("type", p.type())
          .put("version", p.version()).put("targetDuration", p.targetDuration()).put("segmentCount", p.segmentCount())
          .put("totalDuration", p.totalDuration()).put("live", p.live()).put("playlistType", p.playlistType())
          .put("variantCount", p.variantCount()).put("renditionCount", p.renditionCount()).put("error", p.error())
          .put("partTarget", p.partTarget()).close('}');
    }
    json.close(']').name("findings").open('[');
    for (Finding f : r.findings()) {
      json.open('{').put("severity", f.severity().name()).put("code", f.code()).put("message", f.message())
          .put("source", f.source()).put("line", f.line()).put("reference", f.reference());
      if (!f.alsoIn().isEmpty()) {
        json.name("alsoIn").strings(f.alsoIn());
      }
      json.close('}');
    }
    return json.close(']').name("notes").strings(r.notes()).close('}').toString();
  }

  @JSBody(params = "json", script = "return JSON.parse(json);")
  private static native JSObject parse(String json);
}
