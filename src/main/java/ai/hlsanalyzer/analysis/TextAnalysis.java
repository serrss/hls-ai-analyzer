package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.StreamRules.Target;
import ai.hlsanalyzer.drm.DrmRules;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.play.Ladder;
import ai.hlsanalyzer.players.PlayerReport;
import ai.hlsanalyzer.players.Players;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.security.SecurityValidator;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.PlaylistValidator;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Checks a stream by the text of its playlists alone: no network, no files, no threads. The caller loads the playlists.
 * This is the part of the analyzer that also runs in a browser.
 */
public final class TextAnalysis {

  /**
   * A playlist that was loaded, or that could not be.
   *
   * @param requested where the master playlist says it is
   * @param uri       where it came from after redirects: the base for the URIs in it
   * @param text      its content, or null
   * @param problem   why there is no content, such as {@code HTTP 404}, or null
   */
  public record Document(URI requested, URI uri, String text, String problem) {

    public Document(URI uri, String text) {
      this(uri, uri, text, null);
    }
  }

  /**
   * The qualities of a stream with the size of each segment.
   *
   * @param all   the playlist to play first, then those it lists
   * @param sizes bytes of a segment, or null when unknown
   */
  public static Ladder ladder(List<Document> all, Function<URI, Long> sizes) {
    Document top = all.get(0);
    Playlist first = PlaylistParser.parse(top.text() == null ? "" : top.text(), top.uri());
    Map<URI, Playlist> media = new HashMap<>();
    for (Document d : all.subList(1, all.size())) {
      if (d.text() != null && d.requested() != null) {
        media.putIfAbsent(d.requested(), PlaylistParser.parse(d.text(), d.uri(), first.variables()));
      }
    }
    return Ladder.of(first, media::get, sizes);
  }

  /**
   * Where a stream plays, by what the makers of the players write about them.
   *
   * @param all     the playlist that a player opens first, then those it lists
   * @param checked what is known about their segments
   * @param refused the kinds of files that a web page can't load, see {@link CorsChecker#refused()}
   * @return null when there is nothing to play
   */
  public static List<PlayerReport> players(List<Document> all, List<PlaylistReport> checked, List<Players.Wanted> wanted, Set<String> refused) {
    Document top = all.get(0);
    Playlist first = PlaylistParser.parse(top.text() == null ? "" : top.text(), top.uri());
    if (!first.startsWithExtM3u() || first.segments().isEmpty() && first.variants().isEmpty()) {
      return null;
    }
    Map<URI, Playlist> media = new HashMap<>();
    for (Document d : all.subList(1, all.size())) {
      if (d.text() != null && d.requested() != null) {
        media.putIfAbsent(d.requested(), PlaylistParser.parse(d.text(), d.uri(), first.variables()));
      }
    }
    Map<String, List<SegmentReport>> segments = new HashMap<>();
    for (PlaylistReport p : checked) {
      if (p.uri() != null && p.segments() != null) {
        segments.put(p.uri(), p.segments());
      }
    }
    return Players.check(first, media::get, u -> segments.get(String.valueOf(media.containsKey(u) ? media.get(u).uri() : u)), wanted, refused);
  }

  /** A playlist that a master playlist lists. */
  public record Link(String role, String label, URI uri) {}

  private TextAnalysis() {}

  /** The media playlists to load, when {@code text} is a master playlist. */
  public static List<Link> links(String text, URI uri) {
    Playlist p = PlaylistParser.parse(text, uri);
    return !p.startsWithExtM3u() || !p.isMaster() ? List.of() : StreamRules.targets(p, AnalysisOptions.VariantMode.ALL)
        .stream().limit(Analyzer.MAX_PLAYLISTS).map(t -> new Link(t.role(), t.label(), t.uri())).toList();
  }

  static final String NO_CMAF = "--profile cmaf: CMAF is about what is in the segments, and none were checked.";

  /**
   * The findings of {@link Analyzer} that don't depend on segments or on how a server answers.
   *
   * @param top    the playlist that a player opens
   * @param others those that it lists, as far as they are known
   */
  public static AnalysisReport check(Document top, List<Document> others, AnalysisOptions.Profile profile, Instant now,
                                     String version) {
    List<Finding> findings = new ArrayList<>();
    List<PlaylistReport> reports = new ArrayList<>();
    List<String> notes = new ArrayList<>();
    boolean apple = profile == AnalysisOptions.Profile.APPLE;

    Playlist root = PlaylistParser.parse(top.text(), top.uri());
    findings.addAll(PlaylistValidator.validate(root));
    if (!root.startsWithExtM3u()) {
      reports.add(Analyzer.errorSummary("input", top.uri(), null, "not an HLS playlist (no #EXTM3U)"));
    } else {
      findings.addAll(SecurityValidator.playlist(root, now));
      findings.addAll(DrmRules.playlist(root));
      if (root.isMaster()) {
        reports.add(Analyzer.summary("master", root, null, List.of(), null));
        checkMaster(root, others, apple, now, findings, reports, notes);
      } else {
        reports.add(Analyzer.summary("media", root, null, List.of(), null));
        if (apple && root.isMedia()) {
          findings.addAll(new AppleChecker(null, null, null, List.of(new AppleChecker.Loaded("media", root, response(top),
              List.of(), null, null))).check());
        }
      }
    }
    if (apple && root.startsWithExtM3u()) {
      notes.add("Also checked against Apple's HLS authoring specification.");
    }
    if (profile == AnalysisOptions.Profile.CMAF && root.startsWithExtM3u()) {
      notes.add(NO_CMAF);
    }
    List<Finding> sorted = Analyzer.mergeRepeats(findings).stream().sorted(AnalysisReport.ORDER).toList();
    AnalysisReport.Counts counts = AnalysisReport.Counts.of(sorted);
    return new AnalysisReport("hls-analyzer", version, top.uri().toString(), root.type().name().toLowerCase(Locale.ROOT), now,
        0, AnalysisReport.statusOf(counts), counts, List.copyOf(reports), sorted, null, null, List.copyOf(notes), Map.of());
  }

  private static void checkMaster(Playlist master, List<Document> others, boolean apple, Instant now, List<Finding> findings,
                                  List<PlaylistReport> reports, List<String> notes) {
    Map<URI, Document> known = new HashMap<>();
    others.forEach(d -> known.putIfAbsent(d.requested(), d));
    String source = master.uri().toString();
    List<Target> targets = StreamRules.targets(master, AnalysisOptions.VariantMode.ALL);
    List<Playlist> variants = new ArrayList<>();
    List<TimestampRules.Checked> videos = new ArrayList<>();
    List<RenditionRules.Rendered> renditions = new ArrayList<>();
    List<AppleChecker.Loaded> loaded = new ArrayList<>();
    int missing = 0;
    for (Target t : targets) {
      Document d = known.get(t.uri());
      if (d == null) {
        missing++;
        continue;
      }
      if (d.text() == null) {
        findings.add(new Finding(Severity.ERROR, "PLAYLIST_UNREACHABLE", "The " + t.role() + " playlist " + t.uri()
            + " returned " + d.problem() + ".", source, t.masterLine(), null));
        reports.add(Analyzer.errorSummary(t.role(), t.uri(), t.label(), d.problem()));
        continue;
      }
      Playlist media = PlaylistParser.parse(d.text(), d.uri(), master.variables());
      if (!media.startsWithExtM3u()) {
        findings.add(StreamRules.notAPlaylist(t, source));
        reports.add(Analyzer.errorSummary(t.role(), t.uri(), t.label(), "not an HLS playlist (no #EXTM3U)"));
        continue;
      }
      findings.addAll(PlaylistValidator.validate(media));
      findings.addAll(SecurityValidator.playlist(media, now));
      findings.addAll(DrmRules.playlist(media));
      StreamRules.checkType(t, media, source, findings);
      reports.add(Analyzer.summary(t.role(), media, t.label(), List.of(), null));
      if (!media.isMedia()) {
        continue;
      }
      TimestampRules.Checked checked = new TimestampRules.Checked(media, List.of());
      if (t.role().equals("variant")) {
        variants.add(media);
        videos.add(checked);
      }
      if (t.rendition() != null) {
        renditions.add(new RenditionRules.Rendered(t.role(), checked));
      }
      loaded.add(new AppleChecker.Loaded(t.role(), media, response(d), List.of(), t.variant(), t.rendition()));
    }
    if (missing > 0) {
      notes.add(missing + " of " + targets.size() + " media playlists were not loaded, so they were not checked.");
    }
    StreamRules.compare(variants, source, findings, false);
    findings.addAll(RenditionRules.check(videos, renditions));
    if (apple) {
      findings.addAll(new AppleChecker(null, master, null, loaded).check());
    }
  }

  private static Response response(Document d) {
    return new Response(d.requested(), d.uri(), 200, d.text().getBytes(StandardCharsets.UTF_8), null, 0, false);
  }
}
