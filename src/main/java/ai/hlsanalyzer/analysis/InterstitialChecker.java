package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.NotRecordedException;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.validate.DateRangeRules;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.PlaylistValidator;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Loads interstitials (ads and other inserted content) the way a player does: the asset list from the ad
 * server, then the playlist of each asset. See RFC 8216bis, Appendix D.
 */
final class InterstitialChecker {

  /** Assets to load per interstitial. An ad break rarely has more. */
  static final int MAX_ASSETS = 10;
  private static final long MAX_LIST_BYTES = 1024 * 1024;
  /** Durations are often rounded to seconds. */
  private static final double TOLERANCE = 1.0;
  private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private final Fetcher fetcher;
  private final Consumer<String> progress;
  private final List<Finding> findings = new ArrayList<>();
  private final List<PlaylistReport> reports = new ArrayList<>();
  /** What each asset turned out to last, or null if that couldn't be found out. The same ad is often used again. */
  private final Map<URI, Double> measured = new HashMap<>();

  InterstitialChecker(Fetcher fetcher, Consumer<String> progress) {
    this.fetcher = fetcher;
    this.progress = progress;
  }

  List<Finding> findings() {
    return findings;
  }

  List<PlaylistReport> reports() {
    return reports;
  }

  /**
   * An interstitial to load.
   *
   * @param source the playlist or the schedule that has it
   * @param line   its line in the playlist, or null when it is from a schedule
   */
  private record Break(DateRange range, URI uri, boolean list, String source, Integer line) {}

  /**
   * Checks up to {@code max} interstitials.
   *
   * @return how many different ones the playlists have
   */
  int check(List<Playlist> playlists, int max) {
    // The same ad may be scheduled several times, and by every variant. It is loaded once.
    Map<URI, Map<String, Break>> byUri = new LinkedHashMap<>();
    boolean live = false;
    ScheduleLoader schedules = new ScheduleLoader(fetcher, progress, max == 0 ? 0 : fetcher.isRecorded() ? Integer.MAX_VALUE : max);
    for (Playlist p : playlists) {
      live |= p.isLive();
      String source = p.uri() == null ? "(input)" : p.uri().toString();
      for (DateRange r : DateRange.of(p)) {
        if (r.isInterstitial()) {
          add(toLoad(r, p.uri(), source, r.line()), byUri);
        } else if (r.isSchedule()) {
          schedules.load(r, p).forEach(s -> add(toLoad(s.range(), s.file(), s.file().toString(), null), byUri));
        }
      }
    }
    findings.addAll(schedules.findings());
    List<Map<String, Break>> all = List.copyOf(byUri.values());
    // The player decided which ones to load. The others in a recording are skipped without a word.
    int n = fetcher.isRecorded() && max > 0 ? all.size() : Math.min(max, all.size());
    // In a live stream, the last ones are still to come. An ad server may have forgotten the first ones.
    (live ? all.subList(all.size() - n, all.size()) : all.subList(0, n)).forEach(m -> load(List.copyOf(m.values())));
    return all.size();
  }

  private static void add(Break b, Map<URI, Map<String, Break>> byUri) {
    if (b != null) {
      byUri.computeIfAbsent(b.uri(), k -> new LinkedHashMap<>()).putIfAbsent(b.range().id() == null ? "line " + b.line() : b.range().id(), b);
    }
  }

  /** @param base what the address of a list is relative to */
  private static Break toLoad(DateRange r, URI base, String source, Integer line) {
    boolean list = r.has("X-ASSET-LIST");
    String raw = r.get(list ? "X-ASSET-LIST" : "X-ASSET-URI");
    if (raw == null || list == r.has("X-ASSET-URI")) {
      return null; // already reported by DateRangeRules
    }
    URI uri = Uris.resolve(list ? base : null, raw);
    return uri == null || !uri.isAbsolute() ? null : new Break(r, uri, list, source, line);
  }

  /** Loads what all these date ranges schedule. */
  private void load(List<Break> breaks) {
    Break first = breaks.get(0);
    Double total = first.list() ? loadList(first) : loadAsset(first.uri(), first.source(), first.line());
    if (total != null) {
      breaks.forEach(b -> compare(b, total));
    }
  }

  private void compare(Break b, double total) {
    String name = "DURATION";
    Double declared = DateRangeRules.seconds(b.range().get(name));
    if (declared == null) {
      name = "The time from START-DATE to END-DATE";
      declared = DateRangeRules.startToEnd(b.range());
    }
    if (declared == null) {
      name = "PLANNED-DURATION";
      declared = DateRangeRules.seconds(b.range().get(name));
    }
    Double limit = DateRangeRules.seconds(b.range().get("X-PLAYOUT-LIMIT"));
    boolean limited = limit != null && limit < total && declared != null && Math.abs(declared - limit) <= TOLERANCE;
    if (declared != null && !limited && Math.abs(declared - total) > TOLERANCE) {
      add(Severity.WARNING, "INTERSTITIAL_DURATION_MISMATCH", String.format("%s is %.1fs, but the interstitial lasts "
          + "%.1fs.", name, declared, total), b.source(), b.line());
    }
  }

  /** Loads an asset list and its assets. Returns how long they last together, or null if that isn't known. */
  private Double loadList(Break b) {
    progress.accept("interstitial list " + b.uri());
    Response r = fetch(b.uri(), MAX_LIST_BYTES, "asset list", b.source(), b.line());
    if (r == null) {
      return null;
    }
    String source = r.finalUri().toString();
    if (r.truncated()) {
      add(Severity.INFO, "INTERSTITIAL_LIST_LONG", "The asset list is larger than 1 MB, so it was not checked.", source,
          null);
      return null;
    }
    JsonNode root;
    try {
      root = JSON.readTree(r.body());
    } catch (IOException e) { // not JSON, or not in an encoding that JSON allows
      root = null; // the text of the answer stays out of the report: it may come from some other service
    }
    JsonNode assets = root == null ? null : root.get("ASSETS");
    if (assets == null || !assets.isArray()) {
      invalidList(root == null || !root.isObject() ? "The asset list is not a JSON object."
          : "The asset list has no \"ASSETS\" array. Names in JSON are case-sensitive.", source);
      return null;
    }
    checkSkipControl(root.get("SKIP-CONTROL"), source);
    if (assets.isEmpty()) {
      add(Severity.INFO, "INTERSTITIAL_LIST_EMPTY", "The asset list is empty, so nothing is played. That is normal when "
          + "the ad server has no ad to show.", source, null);
      return null;
    }
    if (assets.size() > MAX_ASSETS) {
      add(Severity.INFO, "INTERSTITIAL_LIST_LONG", "The asset list has " + assets.size() + " assets. Only the first "
          + MAX_ASSETS + " were loaded.", source, null);
    }
    double total = 0;
    boolean known = true;
    for (int i = 0; i < assets.size(); i++) {
      Double seconds = checkAsset(assets.get(i), i, b, source);
      known &= seconds != null;
      total += seconds == null ? 0 : seconds;
    }
    return known ? total : null;
  }

  /** Returns how long the asset lasts, or null if that isn't known. */
  private Double checkAsset(JsonNode asset, int index, Break b, String source) {
    String which = "Asset " + (index + 1) + " in the asset list ";
    JsonNode duration = asset.get("DURATION");
    Double declared = duration != null && duration.isNumber() && duration.asDouble() >= 0
        && Double.isFinite(duration.asDouble()) ? duration.asDouble() : null;
    if (index >= MAX_ASSETS) { // not even its mistakes: a hostile list could have a million
      return declared;
    }
    if (declared == null) {
      invalidList(which + (duration == null ? "has no \"DURATION\"." : "has a \"DURATION\" that isn't a non-negative "
          + "number."), source);
    }
    JsonNode value = asset.get("URI");
    URI uri = value != null && value.isTextual() ? Uris.resolve(null, value.asText()) : null;
    if (uri == null || !uri.isAbsolute()) {
      invalidList(which + (value == null ? "has no \"URI\"." : "has a \"URI\" that isn't an absolute URI."), source);
      return declared;
    }
    if ("https".equalsIgnoreCase(b.uri().getScheme()) && "http".equalsIgnoreCase(uri.getScheme())) {
      findings.add(new Finding(Severity.WARNING, "SEC_MIXED_CONTENT", which + "uses plain http, although the list itself "
          + "comes over https. Browsers block it as mixed content.", source, null, null));
    }
    Double actual = loadAsset(uri, source, null);
    if (declared != null && actual != null && Math.abs(declared - actual) > TOLERANCE) {
      add(Severity.WARNING, "INTERSTITIAL_DURATION_MISMATCH", which + String.format("has a DURATION of %.1fs, but its "
          + "playlist lasts %.1fs.", declared, actual), source, null);
    }
    return actual == null ? declared : actual;
  }

  private void checkSkipControl(JsonNode skip, String source) {
    if (skip == null) {
      return;
    }
    if (!skip.isObject()) {
      invalidList("\"SKIP-CONTROL\" is not a JSON object.", source);
      return;
    }
    for (String name : List.of("OFFSET", "DURATION")) {
      JsonNode n = skip.get(name);
      if (n != null && !(n.isIntegralNumber() && n.asDouble() >= 0)) {
        invalidList("\"" + name + "\" in \"SKIP-CONTROL\" must be a whole number of seconds.", source);
      }
    }
    JsonNode label = skip.get("LABEL-ID");
    if (label != null && !(label.isTextual() && DateRangeRules.isLabel(label.asText()))) {
      invalidList("\"LABEL-ID\" in \"SKIP-CONTROL\" must consist of letters, '-' and '_'.", source);
    }
  }

  /** Loads the playlist of an asset and checks it. Returns its duration, or null when it can't be told. */
  private Double loadAsset(URI uri, String source, Integer line) {
    if (measured.containsKey(uri)) {
      return measured.get(uri);
    }
    Double seconds = null;
    Playlist p = loadPlaylist(uri, source, line);
    if (p != null && p.isMaster() && !p.variants().isEmpty() && p.variants().get(0).resolvedUri() != null) {
      Playlist master = p;
      Variant v = master.variants().get(0);
      p = loadPlaylist(v.resolvedUri(), master.uri().toString(), v.uriLine(), master.variables());
      if (p != null && !p.isMedia()) {
        findings.add(new Finding(Severity.ERROR, "VARIANT_NOT_MEDIA_PLAYLIST", "The variant URI must point to a media "
            + "playlist, but " + v.resolvedUri() + " is not one.", master.uri().toString(), v.uriLine(),
            "RFC 8216 §4.3.4.2"));
      }
    }
    if (p != null && p.isMedia()) {
      String at = p.uri().toString();
      if (p.isLive()) {
        add(Severity.ERROR, "INTERSTITIAL_NOT_VOD", "The playlist of an interstitial must be complete, but this one has "
            + "no EXT-X-ENDLIST. A player would wait for more and not return to the content.", at, null);
      } else {
        seconds = p.totalDuration();
      }
      if (DateRange.of(p).stream().anyMatch(DateRange::isInterstitial)) {
        add(Severity.WARNING, "INTERSTITIAL_NESTED", "An interstitial schedules interstitials of its own. Players ignore "
            + "them.", at, null);
      }
    }
    measured.put(uri, seconds);
    return seconds;
  }

  private Playlist loadPlaylist(URI uri, String source, Integer line) {
    return loadPlaylist(uri, source, line, Map.of());
  }

  private Playlist loadPlaylist(URI uri, String source, Integer line, Map<String, String> variables) {
    progress.accept("interstitial " + uri);
    Response r = fetch(uri, 16 * MAX_LIST_BYTES, "playlist", source, line);
    if (r == null) {
      return null;
    }
    Playlist p = PlaylistParser.parse(r.text(), r.finalUri(), variables);
    if (!p.startsWithExtM3u()) {
      add(Severity.ERROR, "INTERSTITIAL_NOT_A_PLAYLIST", "The interstitial " + uri + " is not an HLS playlist (no #EXTM3U "
          + "on the first line).", source, line);
      return null;
    }
    findings.addAll(PlaylistValidator.validate(p));
    reports.add(Analyzer.summary("interstitial", p, null, List.of(), null));
    return p;
  }

  /** Returns null, after reporting it, when there's no usable answer. */
  private Response fetch(URI uri, long maxBytes, String what, String source, Integer line) {
    String problem;
    try {
      Response r = fetcher.get(uri, null, maxBytes);
      if (r.ok()) {
        return r;
      }
      problem = "HTTP " + r.status();
    } catch (NotRecordedException e) {
      return null;
    } catch (FetchException e) {
      problem = e.getMessage();
    }
    add(Severity.ERROR, "INTERSTITIAL_UNREACHABLE", "Could not fetch the " + what + " of an interstitial, " + uri + ": "
        + problem + ".", source, line);
    return null;
  }

  private void invalidList(String message, String source) {
    add(Severity.ERROR, "INTERSTITIAL_LIST_INVALID", message, source, null);
  }

  private void add(Severity severity, String code, String message, String source, Integer line) {
    findings.add(new Finding(severity, code, message, source, line, DateRangeRules.APPENDIX));
  }
}
