package ai.hlsanalyzer.web;

import ai.hlsanalyzer.analysis.AnalysisOptions.Profile;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.analysis.StreamComparison;
import ai.hlsanalyzer.analysis.TextAnalysis;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.analysis.TextAnalysis.Link;
import ai.hlsanalyzer.drm.DrmData;
import ai.hlsanalyzer.drm.DrmInspector;
import ai.hlsanalyzer.drm.Protection;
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
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
import org.teavm.jso.core.JSArrayReader;
import org.teavm.jso.typedarrays.Int8Array;

/**
 * What {@code hls-checker.js} exports. The same classes as on the command line do the checks, so both always say the same.
 * See web/README.md for how to use it.
 */
public final class HlsChecker {

  static final String VERSION = "0.15.0";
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
    return parse(json(report(documents(playlists, "check() needs a list"), options)));
  }

  /**
   * {@code compare([top, ...others], [top, ...others], {profile, now})}: what is different in the second stream, in the format of
   * {@code comparison} in the JSON report. Both lists and the options are those of {@code check}.
   */
  @JSExport
  public static JSObject compare(JSArrayReader<JSObject> reference, JSArrayReader<JSObject> stream, JSObject options) {
    List<Document> a = documents(reference, "compare() needs two lists");
    List<Document> b = documents(stream, "compare() needs two lists");
    StreamComparison.Result r = StreamComparison.compare(a, report(a, options).findings(), b, report(b, options).findings());
    Json json = new Json().open('{').put("reference", r.reference()).put("playlists", r.playlists()).name("differences").open('[');
    for (StreamComparison.Difference d : r.differences()) {
      json.open('{').put("change", d.change().name()).put("area", d.area()).name("where").strings(d.where())
          .put("everywhere", d.everywhere()).put("what", d.what()).put("before", d.before()).put("after", d.after())
          .put("effect", d.effect()).close('}');
    }
    json.close(']').name("mistakes").open('[');
    for (StreamComparison.Mistake m : r.mistakes()) {
      json.open('{').put("severity", m.severity().name()).put("code", m.code()).put("before", m.before()).put("after", m.after())
          .put("message", m.message()).close('}');
    }
    return parse(json.close(']').name("notes").strings(r.notes()).close('}').toString());
  }

  private static List<Document> documents(JSArrayReader<JSObject> playlists, String otherwise) {
    List<Document> all = new ArrayList<>();
    for (int i = 0; !missing(playlists) && i < playlists.getLength(); i++) {
      JSObject p = playlists.get(i);
      all.add(new Document(uri(get(p, "url", NO_URL)), finalUri(p), get(p, "text", i == 0 ? "" : null),
          get(p, "problem", "nothing")));
    }
    if (all.isEmpty()) {
      throw new IllegalArgumentException(otherwise + " with at least one playlist");
    }
    return all;
  }

  private static AnalysisReport report(List<Document> all, JSObject options) {
    String profile = get(options, "profile", "none");
    if (!profile.equals("none") && !profile.equals("apple")) {
      throw new IllegalArgumentException("Unknown profile " + profile + ": there are none and apple");
    }
    String now = get(options, "now", null);
    return TextAnalysis.check(all.get(0), all.subList(1, all.size()), Profile.valueOf(profile.toUpperCase(Locale.ROOT)),
        now == null ? Instant.now() : Instant.ofEpochMilli((long) Double.parseDouble(now)), VERSION);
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

  /**
   * {@code drm(text, bytes)}: what DRM data says, and whether it fits. The text is a playlist, key tags from one, or a pssh box or
   * PlayReady Object in Base64. The bytes, or null, are an fMP4 initialization section or an MPEG-TS segment.
   */
  @JSExport
  public static JSObject drm(JSObject text, Int8Array bytes) {
    byte[] file = missing(bytes) ? null : new byte[bytes.getLength()];
    for (int i = 0; file != null && i < file.length; i++) {
      file[i] = bytes.get(i);
    }
    DrmInspector.Inspection r = DrmInspector.inspect(missing(text) ? "" : string(text), file);
    Json json = new Json().open('{').name("keys").open('[');
    for (DrmInspector.KeyTag k : r.keys()) {
      json.open('{').put("line", k.line()).put("tag", k.tag()).put("method", k.method()).put("scheme", k.scheme())
          .put("system", k.system()).put("keyFormat", k.keyFormat()).put("uri", k.uri()).put("keyId", k.keyId());
      if (k.data() != null) {
        data(json.name("data"), k.data());
      }
      json.put("problem", k.problem()).close('}');
    }
    json.close(']').name("drm").open('[');
    r.drm().forEach(d -> data(json, d));
    json.close(']').name("tracks").open('[');
    for (Protection.Track t : r.tracks()) {
      json.open('{').put("type", t.type()).put("format", t.format()).put("scheme", t.scheme()).put("keyId", t.keyId())
          .put("pattern", t.pattern()).put("encrypted", t.encrypted()).close('}');
    }
    json.close(']').name("findings").open('[');
    r.findings().forEach(f -> finding(json, f));
    return parse(json.close(']').put("problem", r.problem()).close('}').toString());
  }

  /**
   * {@code watch()}: follows a live stream. Its only function, {@code load(playlist, now)}, takes each load of each media playlist,
   * whenever it arrives, and says what is new in it.
   */
  @JSExport
  public static JSObject watch() {
    Watch w = new Watch();
    return watcher((playlist, now) -> parse(w.load(uri(get(playlist, "url", NO_URL)).toString(), finalUri(playlist),
        get(playlist, "text", null), get(playlist, "problem", "nothing"), get(playlist, "name", null), (long) now)));
  }

  @JSFunctor
  private interface Load extends JSObject {
    JSObject load(JSObject playlist, double now);
  }

  @JSBody(params = "load", script = "return { load: load };")
  private static native JSObject watcher(Load load);

  static void data(Json json, DrmData d) {
    json.open('{').put("system", d.system()).put("systemId", d.systemId()).put("format", d.format()).name("keyIds").strings(d.keyIds())
        .put("scheme", d.scheme()).put("provider", d.provider()).put("contentId", d.contentId()).put("licenseUrl", d.licenseUrl())
        .close('}');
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

  @JSBody(params = "o", script = "return o === undefined || o === null;")
  private static native boolean missing(JSObject o);

  @JSBody(params = "o", script = "return String(o);")
  private static native String string(JSObject o);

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
          .put("partTarget", p.partTarget());
      if (p.drm() != null) {
        json.name("drm").strings(p.drm());
      }
      json.close('}');
    }
    json.close(']').name("findings").open('[');
    r.findings().forEach(f -> finding(json, f));
    return json.close(']').name("notes").strings(r.notes()).close('}').toString();
  }

  static void finding(Json json, Finding f) {
    json.open('{').put("severity", f.severity().name()).put("code", f.code()).put("message", f.message())
        .put("source", f.source()).put("line", f.line()).put("reference", f.reference());
    if (!f.alsoIn().isEmpty()) {
      json.name("alsoIn").strings(f.alsoIn());
    }
    json.close('}');
  }

  @JSBody(params = "json", script = "return JSON.parse(json);")
  private static native JSObject parse(String json);
}
