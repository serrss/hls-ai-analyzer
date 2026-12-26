package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.fetch.CrossOrigin;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.players.Players;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.IFrameVariant;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * {@code --origin}: whether a player on a web page may load the stream. The browser asks each server for its permission (CORS), so
 * this is about the answers of the servers and not about the playlists. One file of each kind is requested from each host.
 */
public final class CorsChecker {

  /** More than the hosts and kinds of files that a real stream has. */
  static final int MAX_FILES = 100;
  private static final String CHECK = "Fetch standard, CORS check";
  private static final String CACHES = "Fetch standard, CORS protocol and HTTP caches";
  private static final String MIXED = "W3C Mixed Content";
  private static final int MAX_HEADER = 120;
  /** The kinds of files that belong to the stream, and not to one of its playlists. */
  private static final Set<String> OTHERS = Set.of(Players.Refused.STEERING, "lists of ads", "ads");

  /**
   * @param line where {@code source} lists it, or null
   * @param list the playlist that needs it, by its address in the master playlist. Null is the one that a player opens first.
   */
  private record File(String kind, URI uri, String source, Integer line, URI list) {

    /** All files with the same one get the same answer. */
    String asked() {
      return kind + " " + CrossOrigin.originOf(uri);
    }
  }

  /** @param plain what the server answers when no page asks, or null when that wasn't tried */
  private record Answer(File file, CrossOrigin page, CrossOrigin plain) {}

  private final Fetcher fetcher;
  private final int jobs;
  private final Consumer<String> progress;
  private final Set<String> refused = new HashSet<>();
  private List<File> all = List.of();

  public CorsChecker(Fetcher fetcher, int jobs, Consumer<String> progress) {
    this.fetcher = fetcher;
    this.jobs = jobs;
    this.progress = progress == null ? s -> { } : progress;
  }

  /**
   * @param playlists those of the analysis, the one that a player opens first
   * @param origin    of the page, such as {@code https://www.example.com}
   */
  public AnalysisReport check(AnalysisReport report, List<Document> playlists, String origin) {
    all = files(playlists);
    Set<String> seen = new HashSet<>();
    List<File> files = all.stream().filter(f -> seen.add(f.asked())).limit(MAX_FILES).toList();
    Set<String> hosts = new LinkedHashSet<>();
    files.forEach(f -> hosts.add(CrossOrigin.originOf(f.uri())));
    if (files.isEmpty()) {
      return report.withExtra(List.of(), List.of("--origin: nothing here is loaded from a web server, so there is no server to ask."), null);
    }
    progress.accept("Asking " + hosts.size() + " server(s) whether a page on " + origin + " may load the stream");
    List<Answer> answers = Parallel.map(files, jobs, f -> ask(f, origin)).stream().filter(a -> a != null).toList();
    List<Finding> findings = new ArrayList<>();
    blocked(answers, origin, findings);
    cached(answers, findings);
    int failed = files.size() - answers.size();
    return report.withExtra(findings, List.of("--origin: requested " + files.size() + " file(s) from " + String.join(", ", hosts.stream().limit(5).toList())
        + (hosts.size() > 5 ? " and " + (hosts.size() - 5) + " more" : "") + " the way a browser does for a page on " + origin + "."
        + (failed > 0 ? " " + failed + " of them can't be loaded at all, so nothing is known about their servers." : "")), null);
  }

  /** What {@link #check} has found to be blocked. */
  Players.Refused refused() {
    Set<String> top = new LinkedHashSet<>();
    Map<URI, Set<String>> lists = new HashMap<>();
    Set<String> others = new LinkedHashSet<>();
    for (File f : all) {
      if (refused.contains(f.asked())) {
        (OTHERS.contains(f.kind()) ? others : f.list() == null ? top : lists.computeIfAbsent(f.list(), u -> new LinkedHashSet<>())).add(f.kind());
      }
    }
    return new Players.Refused(top, lists, others);
  }

  /** @return null when the file can't be loaded, whoever asks. Other checks are about that. */
  private Answer ask(File f, String origin) {
    String range = f.kind().endsWith("segments") || f.kind().endsWith("sections") ? "bytes=0-0" : null;
    try {
      CrossOrigin page = fetcher.crossOrigin(f.uri(), range, origin);
      if (page == null) {
        return null;
      }
      boolean own = !page.mixed() && CrossOrigin.originOf(page.uri()).equals(page.sent());
      boolean compare = !page.mixed() && (!page.ok() || !own && page.allows() && !page.varies() && !page.allowed().get(0).equals("*"));
      CrossOrigin plain = compare ? fetcher.crossOrigin(f.uri(), range, null) : null;
      return plain != null && !page.ok() && !plain.ok() ? null : new Answer(f, page, plain);
    } catch (FetchException e) {
      return null;
    }
  }

  private void blocked(List<Answer> answers, String origin, List<Finding> findings) {
    Map<String, List<Answer>> reasons = new LinkedHashMap<>();
    for (Answer a : answers) {
      if (!a.page().allows() || !a.page().ok()) {
        refused.add(a.file().asked());
        reasons.computeIfAbsent(CrossOrigin.originOf(a.page().uri()) + " " + reason(a, origin), k -> new ArrayList<>()).add(a);
      }
    }
    for (List<Answer> same : reasons.values()) {
      Answer first = same.get(0);
      String what = "the " + kinds(same) + " from " + CrossOrigin.originOf(first.page().uri());
      if (first.page().mixed()) {
        findings.add(new Finding(Severity.ERROR, "MIXED_CONTENT_BLOCKED", "A page on " + origin + " can't load " + what
            + ": it is encrypted, and browsers don't let it use plain http.", first.file().source(), first.file().line(), MIXED));
      } else {
        findings.add(new Finding(Severity.ERROR, "CORS_BLOCKED", "Browsers don't let a page on " + origin + " load " + what + ": "
            + reason(first, origin) + ".", first.file().source(), first.file().line(), CHECK));
      }
    }
  }

  private static String reason(Answer a, String origin) {
    CrossOrigin page = a.page();
    if (page.mixed()) {
      return "mixed";
    }
    boolean anonymous = "null".equals(page.sent()) && !page.allows();
    String redirected = anonymous ? "a redirect from another server leads there, so the browser no longer says which page asks, and " : "";
    boolean redirect = page.status() >= 300 && page.status() < 400;
    if (!page.ok() && !redirect && a.plain() != null) {
      return redirected + "the server answers HTTP " + page.status() + " when a page asks, and HTTP " + a.plain().status() + " otherwise";
    }
    String answer = redirect ? "the redirect" : "the answer";
    if (page.allowed().isEmpty()) {
      return redirected + answer + " has no Access-Control-Allow-Origin";
    }
    if (page.allowed().size() > 1) {
      return answer + " has Access-Control-Allow-Origin " + page.allowed().size() + " times, and browsers accept it once";
    }
    String only = page.allowed().get(0);
    String value = only.length() > MAX_HEADER ? only.substring(0, MAX_HEADER) + "…" : only;
    if (only.contains(",")) {
      return "Access-Control-Allow-Origin of " + answer + " has several values (" + value + "), and browsers accept one";
    }
    return redirected + answer + " allows " + (value.isEmpty() ? "nobody" : value) + (anonymous ? ", but would have to allow *" : " instead");
  }

  private static void cached(List<Answer> answers, List<Finding> findings) {
    Map<String, List<Answer>> hosts = new LinkedHashMap<>();
    for (Answer a : answers) {
      if (a.page().allows() && a.page().ok() && a.plain() != null && a.plain().ok() && !a.plain().varies() && !a.plain().allowed().equals(a.page().allowed())) {
        hosts.computeIfAbsent(CrossOrigin.originOf(a.page().uri()), k -> new ArrayList<>()).add(a);
      }
    }
    hosts.forEach((host, same) -> findings.add(new Finding(Severity.INFO, "CORS_VARY_MISSING", "The answer for the " + kinds(same) + " from "
        + host + " depends on the page that asks, but it has no Vary: Origin. A cache may give a page the answer for another one, and then "
        + "browsers block the stream for as long as that answer is kept.", same.get(0).file().source(), same.get(0).file().line(), CACHES)));
  }

  private static String kinds(List<Answer> answers) {
    List<String> kinds = answers.stream().map(a -> a.file().kind()).distinct().toList();
    return kinds.size() == 1 ? kinds.get(0) : String.join(", ", kinds.subList(0, kinds.size() - 1)) + " and " + kinds.get(kinds.size() - 1);
  }

  // ---------------------------------------------------------------- what a player loads

  /** Of each playlist one file of each kind from each host, in the order in which a player needs them. */
  private static List<File> files(List<Document> playlists) {
    List<File> all = new ArrayList<>();
    Document top = playlists.get(0);
    Playlist first = PlaylistParser.parse(top.text() == null ? "" : top.text(), top.uri());
    String source = top.uri().toString();
    all.add(new File("playlists", top.requested(), source, null, null));
    Set<URI> subtitles = new HashSet<>();
    for (Variant v : first.variants()) {
      all.add(new File("playlists", v.resolvedUri(), source, v.uriLine(), v.resolvedUri()));
    }
    for (Rendition r : first.renditions()) {
      all.add(new File("playlists", r.resolvedUri(), source, r.line(), r.resolvedUri()));
      if ("SUBTITLES".equals(r.type())) {
        subtitles.add(r.resolvedUri());
      }
    }
    for (IFrameVariant i : first.iFrameVariants()) {
      all.add(new File("playlists", i.resolvedUri(), source, i.line(), i.resolvedUri()));
    }
    for (Tag t : first.tags("EXT-X-CONTENT-STEERING")) {
      all.add(new File(Players.Refused.STEERING, Uris.resolve(first.uri(), t.attributes().getOrNull("SERVER-URI")), source, t.line(), null));
    }
    // A player loads these early, to be faster later. The playlists that need them list them again.
    first.sessionKeys().forEach(k -> key(k, first, source, Uris.resolve(first.uri(), k.uri()), all));
    if (first.isMedia()) {
      media(first, false, null, all);
    }
    for (Document d : playlists.subList(1, playlists.size())) {
      if (d.text() != null) {
        media(PlaylistParser.parse(d.text(), d.uri(), first.variables()), subtitles.contains(d.requested()), d.requested(), all);
      }
    }
    return all.stream().filter(f -> f.uri() != null && CrossOrigin.isHttp(f.uri()) && f.uri().getHost() != null).toList();
  }

  private static void media(Playlist p, boolean subtitles, URI list, List<File> all) {
    String source = p.uri().toString();
    List<MediaSegment> segments = p.segments().stream().filter(s -> !s.gap() && s.resolvedUri() != null).toList();
    // The first ones of a live stream may be gone when this runs, and the parts of an ad come from other servers.
    Map<String, MediaSegment> hosts = new LinkedHashMap<>();
    boolean live = p.isLive();
    for (MediaSegment s : segments) {
      if (CrossOrigin.isHttp(s.resolvedUri())) {
        String host = CrossOrigin.originOf(s.resolvedUri());
        if (live || !hosts.containsKey(host)) {
          hosts.put(host, s);
        }
      }
    }
    for (MediaSegment s : hosts.values()) {
      if (s.map() != null) {
        all.add(new File("initialization sections", s.map().resolvedUri(), source, s.map().line(), list));
      }
      s.keys().forEach(k -> key(k, p, source, list, all));
      all.add(new File(subtitles ? "subtitle segments" : "segments", s.resolvedUri(), source, s.line(), list));
    }
    for (DateRange r : DateRange.of(p)) {
      if (r.isInterstitial() && r.has("X-ASSET-LIST")) {
        all.add(new File("lists of ads", Uris.resolve(p.uri(), r.get("X-ASSET-LIST")), source, r.line(), list));
      } else if (r.isInterstitial() && r.has("X-ASSET-URI")) {
        all.add(new File("ads", Uris.resolve(p.uri(), r.get("X-ASSET-URI")), source, r.line(), list));
      }
    }
  }

  /** Only keys that the player loads itself. A DRM system gets its keys with another kind of request. */
  private static void key(Key k, Playlist p, String source, URI list, List<File> all) {
    String format = k.attributes().getOrNull("KEYFORMAT");
    if (k.uri() != null && !"NONE".equals(k.method()) && (format == null || format.equals("identity"))) {
      all.add(new File("keys", Uris.resolve(p.uri(), k.uri()), source, k.line(), list));
    }
  }
}
