package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.fetch.Recording;
import ai.hlsanalyzer.fetch.Recording.Exchange;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.IFrameVariant;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;

/**
 * Checks that only a recording allows: what the player got over time. How a live playlist changed between its
 * reloads, which requests failed, and whether the segments arrived in time.
 */
public final class RecordingChecker {

  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
  /** Switches of quality to list in a note. */
  private static final int MAX_STEPS = 12;

  /** What a request of the player was for. */
  private record Use(URI uri, String kind, Double duration, String quality) {}

  /** A stream in the recording: a master playlist, or a media playlist that belongs to none. */
  public record Stream(URI uri, int requests) {}

  private final Recording recording;
  private final URI root;
  /** The media playlists of the stream with their quality, which is null for audio and subtitles. */
  private final Map<URI, String> playlists = new LinkedHashMap<>();
  /** By {@link Recording#key}. */
  private final Map<String, Use> uses = new LinkedHashMap<>();
  /** The variables of the master playlist, which the others may import. */
  private final Map<String, String> variables = new HashMap<>();
  /** The live playlists whose failed reloads are already reported. */
  private final Set<URI> replayed = new HashSet<>();
  private final List<Finding> findings = new ArrayList<>();
  private final List<String> notes = new ArrayList<>();

  private RecordingChecker(Recording recording, URI root) {
    this.recording = recording;
    this.root = root;
    // A page that is reloaded loads the master playlist again, often with new addresses in it.
    for (Playlist top : versions(recording, root)) {
      if (!top.isMaster()) {
        playlists.put(root, null);
        break;
      }
      variables.putAll(top.variables());
      for (Variant v : top.variants()) {
        if (v.resolvedUri() != null) {
          playlists.putIfAbsent(v.resolvedUri(), v.label().isEmpty() ? null : v.label());
        }
      }
      others(top).forEach(u -> playlists.putIfAbsent(u, null));
    }
    playlists.forEach((uri, quality) -> {
      String previous = null;
      for (Exchange e : loads(recording, uri)) {
        String text = e.response().text();
        if (!text.equals(previous)) { // players often get the same live playlist twice
          addUses(PlaylistParser.parse(text, e.response().finalUri(), variables), quality);
        }
        previous = text;
      }
    });
  }

  /** The different contents that a playlist had. */
  private static List<Playlist> versions(Recording recording, URI uri) {
    List<Playlist> out = new ArrayList<>();
    String previous = null;
    for (Exchange e : loads(recording, uri)) {
      String text = e.response().text();
      if (!text.equals(previous)) {
        out.add(parse(e));
        if (!out.get(0).isMaster()) {
          break; // a media playlist, and all others will be, too
        }
      }
      previous = text;
    }
    return out;
  }

  private static List<URI> children(Playlist master) {
    List<URI> out = new ArrayList<>(master.variants().stream().map(Variant::resolvedUri).filter(Objects::nonNull).toList());
    out.addAll(others(master));
    return out.stream().filter(u -> u.getHost() != null).toList();
  }

  private static List<URI> others(Playlist master) {
    List<URI> out = new ArrayList<>(master.renditions().stream().map(Rendition::resolvedUri).toList());
    out.addAll(master.iFrameVariants().stream().map(IFrameVariant::resolvedUri).toList());
    return out.stream().filter(Objects::nonNull).toList();
  }

  private void addUses(Playlist media, String quality) {
    for (MediaSegment s : media.segments()) {
      use(s.resolvedUri(), "segment", s.byteRange() == null ? s.duration() : null, quality);
      if (s.byteRange() != null && s.byteRange().resolvedOffset() != null && s.resolvedUri() != null
          && s.resolvedUri().getHost() != null) {
        long from = s.byteRange().resolvedOffset();
        uses.putIfAbsent(Recording.key(s.resolvedUri()) + "|bytes=" + from + "-" + (from + s.byteRange().length() - 1),
            new Use(s.resolvedUri(), "segment", s.duration(), quality));
      }
      if (s.map() != null) {
        use(s.map().resolvedUri(), "init section", null, quality);
      }
      if (s.encrypted() && s.key().uri() != null) {
        use(Uris.resolve(media.uri(), s.key().uri()), "key", null, null);
      }
    }
    media.parts().forEach(p -> use(p.resolvedUri(), "part", null, quality));
  }

  private void use(URI uri, String kind, Double duration, String quality) {
    if (uri != null && uri.getHost() != null) {
      uses.putIfAbsent(Recording.key(uri), new Use(uri, kind, duration, quality));
    }
  }

  private Use use(Exchange e) {
    return uses.get(Recording.key(e.uri()));
  }

  /** The same for how long it plays, which depends on the range. */
  private Use timed(Exchange e) {
    Use ranged = e.range() == null ? null : uses.get(Recording.key(e.uri()) + "|" + e.range());
    return ranged != null ? ranged : e.range() == null || e.range().startsWith("bytes=0-") ? use(e) : null;
  }

  private static Playlist parse(Exchange e) {
    return PlaylistParser.parse(e.response().text(), e.response().finalUri());
  }

  private static List<Exchange> loads(Recording recording, URI uri) {
    return recording.exchanges(uri).stream().filter(Exchange::isPlaylist).toList();
  }

  // ---------------------------------------------------------------- which stream

  /**
   * The streams of a recording. The one that the player requested the most from comes first. The interstitials that the others
   * schedule, such as ads, come last: a player can load more of an ad than of what it interrupts.
   */
  public static List<Stream> streams(Recording recording) {
    Map<URI, List<Playlist>> found = new LinkedHashMap<>();
    Set<String> seen = new HashSet<>();
    for (Exchange e : recording.exchanges()) {
      if (e.isPlaylist() && seen.add(Recording.key(e.uri()))) {
        found.put(e.uri(), versions(recording, e.uri()));
      }
    }
    Map<String, Map<String, String>> children = new HashMap<>(); // with the variables of their master playlist
    found.values().stream().flatMap(List::stream).filter(Playlist::isMaster).forEach(m -> children(m).stream()
        .flatMap(u -> finalKeys(recording, u).stream())
        .forEach(k -> children.computeIfAbsent(k, x -> new HashMap<>()).putAll(m.variables())));
    Set<String> interstitials = interstitials(recording, found.keySet(), children);
    List<Stream> out = new ArrayList<>();
    found.forEach((uri, versions) -> {
      if (versions.get(0).isMaster() || !children.containsKey(Recording.key(uri))) {
        out.add(new Stream(uri, new RecordingChecker(recording, uri).requests().size()));
      }
    });
    return out.stream().sorted(Comparator.comparing((Stream s) -> interstitials.contains(Recording.key(s.uri())))
        .thenComparing(Comparator.comparingInt(Stream::requests).reversed())).toList();
  }

  /**
   * What the playlists schedule in any of their versions, by {@link Recording#key}.
   *
   * @param variables for each media playlist, the ones that it may import
   */
  private static Set<String> interstitials(Recording recording, Set<URI> playlists, Map<String, Map<String, String>> variables) {
    RecordedInterstitials all = new RecordedInterstitials(recording);
    for (URI uri : playlists) {
      String previous = null;
      for (Exchange e : loads(recording, uri)) {
        String text = e.response().text();
        if (!text.equals(previous) && (text.contains(DateRange.INTERSTITIAL_CLASS) || text.contains(DateRange.SCHEDULE_CLASS))) {
          all.add(PlaylistParser.parse(text, e.response().finalUri(), variables.getOrDefault(Recording.key(uri), Map.of())));
        }
        previous = text;
      }
    }
    Set<String> out = new HashSet<>();
    all.playlists().forEach(u -> out.addAll(finalKeys(recording, u)));
    return out;
  }

  /** Where a playlist was finally found, after redirects. Each load may have ended somewhere else. */
  private static Set<String> finalKeys(Recording recording, URI uri) {
    Set<String> out = new HashSet<>(Set.of(Recording.key(uri)));
    loads(recording, uri).forEach(e -> out.add(Recording.key(e.response().finalUri())));
    return out;
  }

  /** The load of a master playlist whose media playlists the player went on to request. */
  static Optional<Exchange> usedLoad(Recording recording, URI master) {
    Map<String, Long> used = new HashMap<>(); // the same content is often loaded several times
    Exchange best = null;
    long most = -1;
    for (Exchange e : loads(recording, master)) {
      if (!parse(e).isMaster()) {
        return Optional.empty();
      }
      long n = used.computeIfAbsent(e.response().text(), t -> children(parse(e)).stream()
          .filter(u -> !recording.exchanges(u).isEmpty()).count());
      if (n > most) {
        best = e;
        most = n;
      }
    }
    return Optional.ofNullable(best);
  }

  /** Every request for this stream, by time. */
  private List<Exchange> requests() {
    Set<URI> all = new LinkedHashSet<>();
    all.add(root);
    all.addAll(playlists.keySet());
    uses.values().forEach(u -> all.add(u.uri()));
    Set<String> seen = new HashSet<>();
    return all.stream().filter(u -> u.getHost() != null && seen.add(Recording.key(u)))
        .flatMap(u -> recording.exchanges(u).stream()).sorted(Comparator.comparing(Exchange::at)).toList();
  }

  // ---------------------------------------------------------------- checks

  /** Adds what the recording shows about {@code root} to its report. */
  public static AnalysisReport check(Recording recording, URI root, AnalysisReport report) {
    RecordingChecker c = new RecordingChecker(recording, root);
    List<Exchange> requests = c.requests();
    if (!requests.isEmpty()) {
      Instant from = requests.get(0).at();
      Instant to = requests.get(requests.size() - 1).at();
      c.notes.add("Checked from a recording: " + requests.size() + " requests for this stream"
          + (from.equals(Instant.EPOCH) ? "" : " from " + TIME.format(from) + " to " + TIME.format(to) + " UTC")
          + ". Nothing was requested from the network.");
    }
    AnalysisReport.WatchSummary summary = c.checkReloads();
    c.checkFailures(requests);
    c.checkSpeed(requests);
    c.describeQuality(requests);
    return report.withExtra(c.findings, c.notes, summary);
  }

  /** Returns the summary of the playlist with the most reloads, or null when none was reloaded. */
  private AnalysisReport.WatchSummary checkReloads() {
    AnalysisReport.WatchSummary most = null;
    for (URI uri : playlists.keySet()) {
      List<Exchange> loads = recording.exchanges(uri).stream().filter(e -> e.isPlaylist() || e.failed())
          .sorted(Comparator.comparing(Exchange::answered)).toList();
      Optional<Exchange> first = loads.stream().filter(e -> e.isPlaylist() && !e.isDelta()).findFirst();
      if (loads.size() < 2 || first.isEmpty() || !parse(first.get()).isLive()) {
        continue;
      }
      replayed.add(uri);
      LiveWatcher.Result r = LiveWatcher.replay(first.get().response().finalUri(), loads);
      findings.addAll(r.findings());
      if (most == null || r.summary().reloads() > most.reloads()) {
        most = r.summary();
      }
    }
    return most;
  }

  private void checkFailures(List<Exchange> requests) {
    Map<String, List<Exchange>> failed = new TreeMap<>();
    Map<String, Integer> all = new HashMap<>();
    BiConsumer<String, Exchange> count = (kind, e) -> {
      all.merge(kind, 1, Integer::sum);
      if (e.failed()) {
        failed.computeIfAbsent(kind + "|" + (e.error() != null ? e.error() : e.response().status()), k -> new ArrayList<>())
            .add(e);
      }
    };
    requests.stream().filter(e -> use(e) != null).forEach(e -> count.accept(use(e).kind(), e));
    Set<URI> lists = new LinkedHashSet<>(List.of(root));
    lists.addAll(playlists.keySet());
    for (URI uri : lists) {
      List<Exchange> loads = recording.exchanges(uri);
      // One that never worked is unreachable, which the analysis has found.
      if (!replayed.contains(uri) && loads.stream().anyMatch(Exchange::isPlaylist)) {
        loads.forEach(e -> count.accept("playlist", e));
      }
    }
    failed.forEach((key, list) -> {
      String kind = key.substring(0, key.indexOf('|'));
      Exchange first = list.get(0);
      findings.add(new Finding(Severity.ERROR, "RECORDED_REQUEST_FAILED", list.size() + " of " + all.get(kind) + " " + kind
          + " request(s) of the player " + (first.error() == null ? "failed with HTTP " + first.response().status()
          : "got no usable answer (" + first.error() + ")") + (first.at().equals(Instant.EPOCH) ? "" : ", the first at "
          + TIME.format(first.at()) + " UTC") + "." + ("net::ERR_FAILED".equals(first.error()) ? " A browser also reports "
          + "this when the server doesn't send the CORS headers." : ""), first.uri().toString(), null, null));
    });
  }

  /** A player can only keep playing when segments arrive faster than it plays them. */
  private void checkSpeed(List<Exchange> requests) {
    Map<String, Exchange> measured = new LinkedHashMap<>(); // a service worker doubles every request
    for (Exchange e : requests) {
      Use use = timed(e);
      if (use != null && use.duration() != null && use.duration() > 0 && !e.failed() && e.response().ok()) {
        measured.merge(Recording.key(e.uri()) + "|" + e.range(), e, (a, b) -> a.response().elapsedMs() >= b.response().elapsedMs() ? a : b);
      }
    }
    int slow = 0;
    Exchange worst = null;
    double worstRatio = 0;
    for (Exchange e : measured.values()) {
      double ratio = e.response().elapsedMs() / 1000.0 / timed(e).duration();
      if (ratio > 1) {
        slow++;
        if (ratio > worstRatio) {
          worst = e;
          worstRatio = ratio;
        }
      }
    }
    if (slow > 1) { // one slow segment is what the buffer is for
      findings.add(new Finding(Severity.WARNING, "RECORDED_SEGMENTS_SLOW", String.format("%d of %d segments took longer to "
          + "download than to play, which empties the player's buffer. The slowest took %.1fs for %.1fs of media.", slow,
          measured.size(), worst.response().elapsedMs() / 1000.0, timed(worst).duration()), worst.uri().toString(), null,
          null));
    }
  }

  /** Which quality the player loaded over time, and whether the recording has the media itself. */
  private void describeQuality(List<Exchange> requests) {
    List<String> steps = new ArrayList<>();
    String current = null;
    int count = 0;
    int segments = 0;
    int withContent = 0;
    for (Exchange e : requests) {
      Use use = use(e);
      if (use == null || !use.kind().equals("segment") || e.failed() || !e.response().ok()) {
        continue;
      }
      segments++;
      withContent += e.hasContent() ? 1 : 0;
      if (use.quality() == null) {
        continue;
      }
      if (!use.quality().equals(current)) {
        if (current != null) {
          steps.add(current + " x" + count);
        }
        current = use.quality();
        count = 0;
      }
      count++;
    }
    if (current != null) {
      steps.add(current + " x" + count);
      notes.add("Segments that the player loaded, by quality: " + String.join(", then ", steps.subList(0,
          Math.min(MAX_STEPS, steps.size()))) + (steps.size() > MAX_STEPS ? ", and " + (steps.size() - MAX_STEPS)
          + " more change(s)" : "") + ".");
    }
    if (segments > 0 && withContent == 0) {
      notes.add("The recording doesn't contain the media of the segments, only that they were loaded, so they were not "
          + "probed.");
    }
  }
}
