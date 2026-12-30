package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.Version;
import ai.hlsanalyzer.analysis.StreamRules.Target;
import ai.hlsanalyzer.drm.DrmRules;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.NotRecordedException;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.IFrameVariant;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.probe.MediaFiles;
import ai.hlsanalyzer.probe.QualityMeter;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.security.Secrets;
import ai.hlsanalyzer.security.SecurityValidator;
import ai.hlsanalyzer.validate.DateRangeRules;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.PlaylistValidator;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fetches a playlist (and, for a master playlist, its media playlists), validates them and probes segments. */
public final class Analyzer {

  private static final Set<String> PLAYLIST_CONTENT_TYPES = Set.of(
      "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl");

  private final Fetcher fetcher;
  private final SegmentChecker segments;
  private final AnalysisOptions options;
  private final Consumer<String> progress;
  private final QualityMeter meter; // null when the pictures aren't compared
  /** Set once per run before media playlists are processed; read-only while workers run. */
  private final Map<URI, Response> playlists = Collections.synchronizedMap(new LinkedHashMap<>());
  private volatile boolean masterIndependent;
  private volatile Map<String, String> masterVariables = Map.of();
  private PictureQuality quality;

  public Analyzer(Fetcher fetcher, SegmentChecker segments, AnalysisOptions options, Consumer<String> progress) {
    this(fetcher, segments, options, progress, null);
  }

  /** @param meter compares the pictures of the variants, whose media {@code segments} must keep, or null */
  public Analyzer(Fetcher fetcher, SegmentChecker segments, AnalysisOptions options, Consumer<String> progress, QualityMeter meter) {
    this.meter = meter;
    this.fetcher = fetcher;
    this.segments = segments;
    this.options = options;
    this.progress = progress == null ? s -> { } : progress;
  }

  /**
   * Analyzes the playlist at {@code uri}.
   *
   * @throws FetchException when the top-level playlist cannot be fetched at all
   */
  public AnalysisReport analyze(URI uri) throws FetchException {
    try (MediaFiles media = segments.kept()) { // closes it, when there is one
      return analyzeAll(uri);
    }
  }

  /** After a cancel, the last downloads must not keep a file when the others are already deleted. */
  private static void awaitEnd(ExecutorService pool) {
    boolean interrupted = Thread.interrupted();
    try {
      pool.awaitTermination(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      interrupted = true;
    }
    if (interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private AnalysisReport analyzeAll(URI uri) throws FetchException {
    quality = null;
    segments.requireCmaf(options.profile() == AnalysisOptions.Profile.CMAF);
    Instant started = Instant.now();
    long t0 = System.nanoTime();
    List<Finding> findings = new ArrayList<>();
    List<PlaylistReport> reports = new ArrayList<>();
    List<String> notes = new ArrayList<>();

    progress.accept("Fetching " + uri);
    Response top = fetcher.get(uri);
    if (!top.ok()) {
      throw new FetchException(uri, "HTTP " + top.status(), top.status(), null);
    }
    playlists.clear();
    playlists.put(top.requested(), top);
    checkContentType(top, findings);
    Playlist root = PlaylistParser.parse(top.text(), top.finalUri());
    findings.addAll(PlaylistValidator.validate(root));
    if (root.startsWithExtM3u()) {
      checkSecurity(top, root, findings);
    }
    Map<String, String> excerpts = new LinkedHashMap<>();
    if (root.startsWithExtM3u()) {
      excerpts.put(top.finalUri().toString(), excerpt(root, MASTER_EXCERPT_LINES));
    }

    if (!root.startsWithExtM3u()) {
      // Not an HLS playlist: don't follow anything listed in it.
      reports.add(errorSummary("input", top.finalUri(), null, "not an HLS playlist (no #EXTM3U)"));
    } else if (root.isMaster()) {
      masterIndependent = root.has("EXT-X-INDEPENDENT-SEGMENTS");
      masterVariables = root.variables();
      reports.add(summary("master", root, null, List.of(), null));
      checkInterstitials(analyzeMaster(root, top, findings, reports, excerpts, notes), findings, reports, notes);
    } else {
      masterIndependent = false;
      if (meter != null) {
        notes.add("--quality: this is a playlist of one quality. Its master playlist has the others to compare it with.");
      }
      SegmentChecker.Result seg = probe(root, null);
      findings.addAll(seg.findings());
      findings.addAll(TimestampRules.continuity(new TimestampRules.Checked(root, seg.segments())));
      findings.addAll(ContainerRules.continuity(new TimestampRules.Checked(root, seg.segments())));
      findings.addAll(ContentRules.playlist(new TimestampRules.Checked(root, seg.segments())));
      checkCaching(top, root, findings);
      if (options.profile() == AnalysisOptions.Profile.APPLE && root.isMedia()) {
        findings.addAll(new AppleChecker(fetcher, null, null, List.of(new AppleChecker.Loaded("media", root, top, seg.segments(),
            null, null))).check());
      }
      reports.add(summary("media", root, null, seg.segments(), null));
      List<Playlist> all = new ArrayList<>(List.of(root));
      all.addAll(versions(uri, Map.of()));
      checkInterstitials(all, findings, reports, notes);
    }

    if (options.segmentsPerPlaylist() > 0 && !segments.canProbe()) {
      notes.add("ffprobe was not found or didn't start, so segments were downloaded but not probed (install FFmpeg to enable "
          + "duration, codec and resolution checks).");
    }

    if (options.segmentsPerPlaylist() > 0 && segments.canDecode()) {
      notes.add("Picture and sound of the checked segments were decoded, too (--content).");
    }

    if (options.profile() == AnalysisOptions.Profile.APPLE && root.startsWithExtM3u()) {
      notes.add("Also checked against Apple's HLS authoring specification (--profile apple).");
    }

    if (options.profile() == AnalysisOptions.Profile.CMAF && root.startsWithExtM3u()) {
      notes.add(options.segmentsPerPlaylist() > 0 ? "Fragmented MP4 was also checked against CMAF, ISO/IEC 23000-19 (--profile cmaf)."
          : TextAnalysis.NO_CMAF);
    }

    List<Finding> sorted = mergeRepeats(findings).stream().sorted(AnalysisReport.ORDER).toList();
    AnalysisReport.Counts counts = AnalysisReport.Counts.of(sorted);
    long durationMs = (System.nanoTime() - t0) / 1_000_000;
    return new AnalysisReport("hls-analyzer", Version.get(), top.finalUri().toString(),
        root.type().name().toLowerCase(Locale.ROOT), started, durationMs, AnalysisReport.statusOf(counts), counts,
        List.copyOf(reports), sorted, null, null, List.copyOf(notes), Map.copyOf(excerpts))
        .withAccessibility(root.isMaster() ? Accessibility.of(root) : null).withQuality(quality);
  }

  /** The playlists of the last analysis, as they were loaded, each once. The first is the one that a player opens. */
  public List<Response> playlists() {
    Set<URI> seen = new HashSet<>();
    return loaded().stream().filter(r -> seen.add(r.finalUri())).toList();
  }

  private List<Response> loaded() {
    synchronized (playlists) {
      List<Response> all = new ArrayList<>(playlists.values());
      all.subList(Math.min(1, all.size()), all.size()).sort(Comparator.comparing(r -> r.finalUri().toString()));
      return all;
    }
  }

  /** The same for what needs only their text, by the address that the master playlist gives. */
  public List<TextAnalysis.Document> documents() {
    return loaded().stream().map(r -> new TextAnalysis.Document(r.requested(), r.finalUri(), r.text(), null)).toList();
  }

  /**
   * Collapses findings that say exactly the same thing about different sources (typically the same
   * segment problem in every variant) into one finding that notes how many places are affected.
   * Line-specific findings are kept apart because each points somewhere different.
   */
  public static List<Finding> mergeRepeats(List<Finding> findings) {
    Map<String, List<Finding>> groups = new LinkedHashMap<>();
    for (Finding f : findings) {
      String key = f.line() != null ? "line|" + f.source() + "|" + f.line() + "|" + f.code() + "|" + f.message()
          : f.severity() + "|" + f.code() + "|" + f.message();
      groups.computeIfAbsent(key, k -> new ArrayList<>()).add(f);
    }
    List<Finding> out = new ArrayList<>();
    for (List<Finding> group : groups.values()) {
      Finding first = group.get(0);
      List<String> sources = group.stream().map(Finding::source).filter(Objects::nonNull).distinct().toList();
      out.add(sources.size() <= 1 ? first : first.mergedFor(sources));
    }
    return out;
  }

  private static final int MASTER_EXCERPT_LINES = 80;
  private static final int MEDIA_EXCERPT_LINES = 40;

  /** Long enough for any real tag or signed URL; a longer line would only fill up the prompt. */
  private static final int EXCERPT_LINE_LENGTH = 2_000;

  private static String shorten(String line) {
    if (line.length() <= EXCERPT_LINE_LENGTH) {
      return line;
    }
    String hidden = Secrets.redact(line); // before the cut: without its end, a credential isn't recognized
    return hidden.substring(0, Math.min(hidden.length(), EXCERPT_LINE_LENGTH));
  }

  private static String excerpt(Playlist p, int maxLines) {
    List<String> lines = p.excerpt(maxLines).stream()
        .map(Analyzer::shorten).toList();
    String text = String.join("\n", lines);
    return p.lines().size() > maxLines ? text + "\n# ... " + (p.lines().size() - maxLines) + " more lines" : text;
  }

  /** Far more than real streams have. Without a limit, a playlist could make the analyzer flood a server. */
  static final int MAX_PLAYLISTS = 500;

  private void checkInterstitials(List<Playlist> playlists, List<Finding> findings, List<PlaylistReport> reports,
                                  List<String> notes) {
    if (options.interstitials() == 0) {
      return;
    }
    InterstitialChecker checker = new InterstitialChecker(fetcher, progress);
    int found = checker.check(playlists, options.interstitials());
    findings.addAll(checker.findings());
    reports.addAll(checker.reports());
    if (found > options.interstitials() && !fetcher.isRecorded()) {
      notes.add(found + " different interstitials are scheduled. " + options.interstitials() + " of them were loaded "
          + "(--interstitials N loads more).");
    }
  }

  /** The other versions of a playlist that a recording has. An ad is often scheduled only after the first load. */
  private List<Playlist> versions(URI uri, Map<String, String> variables) {
    return fetcher.versions(uri).stream().filter(r -> r.text().contains(DateRange.INTERSTITIAL_CLASS)
        || r.text().contains(DateRange.SCHEDULE_CLASS))
        .map(r -> PlaylistParser.parse(r.text(), r.finalUri(), variables)).toList();
  }

  /** Returns the variants' media playlists, in all versions. */
  private List<Playlist> analyzeMaster(Playlist master, Response top, List<Finding> findings, List<PlaylistReport> reports,
                                       Map<String, String> excerpts, List<String> notes) {
    String masterSource = master.uri() == null ? "(input)" : master.uri().toString();
    List<Target> targets = StreamRules.targets(master, options.variants());
    List<Target> list = targets.stream().limit(MAX_PLAYLISTS).toList();
    if (list.size() < targets.size()) {
      notes.add("The master playlist lists " + targets.size() + " media playlists. Only the first " + MAX_PLAYLISTS
          + " were checked.");
    }
    List<TargetResult> results = new ArrayList<>();
    int jobs = Math.max(1, Math.min(options.jobs(), list.size()));
    if (jobs == 1) {
      for (int i = 0; i < list.size(); i++) {
        results.add(process(list.get(i), i + 1, list.size(), masterSource));
      }
    } else {
      ExecutorService pool = Executors.newFixedThreadPool(jobs);
      try {
        List<Future<TargetResult>> futures = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
          Target t = list.get(i);
          int n = i + 1;
          futures.add(pool.submit(() -> process(t, n, list.size(), masterSource)));
        }
        for (Future<TargetResult> f : futures) {
          results.add(f.get());
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("interrupted", e);
      } catch (ExecutionException e) {
        throw new IllegalStateException(e.getCause());
      } finally {
        pool.shutdownNow();
        if (segments.kept() != null) {
          awaitEnd(pool);
        }
      }
    }

    // Merge in the original order so output doesn't depend on thread timing.
    List<Playlist> fetchedVariants = new ArrayList<>();
    List<TimestampRules.Checked> checked = new ArrayList<>();
    List<AppleChecker.Loaded> loaded = new ArrayList<>();
    long missing = results.stream().filter(Objects::isNull).count();
    if (missing > 0) {
      notes.add(missing + " of " + results.size() + " media playlists are not in the recording, because the player didn't "
          + "load them. They were not checked.");
      results.removeIf(Objects::isNull);
    }
    for (TargetResult r : results) {
      findings.addAll(r.findings());
      reports.add(r.report());
      if (r.loaded() != null) {
        loaded.add(r.loaded());
      }
      if (r.variantPlaylist() != null) {
        if (fetchedVariants.isEmpty() && r.excerptKey() != null) {
          excerpts.put(r.excerptKey(), excerpt(r.variantPlaylist(), MEDIA_EXCERPT_LINES));
        }
        fetchedVariants.add(r.variantPlaylist());
        checked.add(new TimestampRules.Checked(r.variantPlaylist(), r.report().segments()));
      }
    }
    StreamRules.compare(fetchedVariants, masterSource, findings, fetcher.isRecorded());
    findings.addAll(TimestampRules.alignment(checked));
    findings.addAll(ContainerRules.alignment(checked, options.profile() == AnalysisOptions.Profile.CMAF));
    findings.addAll(RenditionRules.check(checked, loaded.stream().filter(l -> l.rendition() != null)
        .map(l -> new RenditionRules.Rendered(l.role(), new TimestampRules.Checked(l.playlist(), l.segments()))).toList()));
    findings.addAll(DeclaredRules.check(master, loaded));
    findings.addAll(ContentRules.across(decoded(results, "variant"), decoded(results, "audio")));
    Map<Rendition, List<SegmentReport>> subtitles = new HashMap<>();
    loaded.stream().filter(l -> l.rendition() != null && l.segments() != null && l.role().equals("subtitles")).forEach(l -> subtitles.put(l.rendition(), l.segments()));
    findings.addAll(CaptionRules.check(master, results.stream().filter(r -> r.loaded() != null && r.loaded().variant() != null && r.loaded().segments() != null)
        .map(r -> new CaptionRules.Quality(r.report().label() == null ? "one variant" : r.report().label(), r.loaded().variant(), r.loaded().segments()))
        .toList(), subtitles));
    if (meter != null && segments.kept() != null) {
      compareQualities(results, findings, notes);
    }
    if (options.profile() == AnalysisOptions.Profile.APPLE) {
      findings.addAll(new AppleChecker(fetcher, master, top, loaded).check());
    }
    if (options.variants() != AnalysisOptions.VariantMode.NONE) {
      findings.addAll(new SteeringChecker(fetcher, progress, master).check());
      findings.addAll(new SessionDataChecker(fetcher, progress, master).check());
    }
    if (fetcher.isRecorded()) {
      list.stream().filter(t -> t.role().equals("variant")).forEach(t -> fetchedVariants.addAll(versions(t.uri(), masterVariables)));
    }
    return fetchedVariants;
  }

  private void compareQualities(List<TargetResult> results, List<Finding> findings, List<String> notes) {
    List<QualityRules.Quality> all = results.stream().filter(r -> r.loaded() != null && r.loaded().role().equals("variant"))
        .map(r -> new QualityRules.Quality(r.report().label() == null ? "the other one" : r.report().label(), r.loaded().variant(),
            new TimestampRules.Checked(r.loaded().playlist(), r.loaded().segments()))).toList();
    // Each comparison keeps about four processors busy.
    int jobs = Math.max(1, Math.min(options.jobs(), Runtime.getRuntime().availableProcessors() / 4));
    quality = QualityRules.measure(all, segments.kept(), meter, jobs, progress, notes);
    if (quality != null) {
      Map<String, Double> rates = new HashMap<>();
      all.stream().filter(q -> QualityRules.video(q) != null).forEach(q -> rates.put(q.checked().playlist().uri().toString(), QualityRules.rate(QualityRules.video(q))));
      findings.addAll(QualityRules.check(quality, rates, notes));
    }
  }

  private static List<ContentRules.Decoded> decoded(List<TargetResult> results, String role) {
    return results.stream().filter(r -> r.loaded() != null && r.loaded().role().equals(role))
        .map(r -> new ContentRules.Decoded(r.report().label() == null ? "the other one" : r.report().label(),
            new TimestampRules.Checked(r.loaded().playlist(), r.loaded().segments()), r.loaded().rendition())).toList();
  }

  /**
   * What one target contributed.
   *
   * @param variantPlaylist the parsed playlist when it is a variant media playlist (for cross-checks), else null
   * @param excerptKey      final URI to use for the AI excerpt, or null when it must not be excerpted
   * @param loaded          the playlist with everything known about it, or null when it isn't a media playlist
   */
  private record TargetResult(List<Finding> findings, PlaylistReport report, Playlist variantPlaylist,
                              String excerptKey, AppleChecker.Loaded loaded) {

    static TargetResult failed(List<Finding> findings, PlaylistReport report) {
      return new TargetResult(findings, report, null, null, null);
    }
  }

  /** Returns null when a recording doesn't have the playlist. */
  private TargetResult process(Target t, int n, int total, String masterSource) {
    List<Finding> findings = new ArrayList<>();
    progress.accept("[" + n + "/" + total + "] " + t.role() + " " + t.uri());
    Response resp;
    try {
      resp = fetcher.get(t.uri());
    } catch (NotRecordedException e) {
      return null;
    } catch (FetchException e) {
      findings.add(new Finding(Severity.ERROR, "PLAYLIST_UNREACHABLE", "Could not fetch " + t.role() + " playlist "
          + t.uri() + ": " + e.getMessage() + ".", masterSource, t.masterLine(), null));
      return TargetResult.failed(findings, errorSummary(t.role(), t.uri(), t.label(), e.getMessage()));
    }
    if (!resp.ok()) {
      findings.add(new Finding(Severity.ERROR, "PLAYLIST_UNREACHABLE", "The " + t.role() + " playlist "
          + t.uri() + " returned HTTP " + resp.status() + ".", masterSource, t.masterLine(), null));
      return TargetResult.failed(findings, errorSummary(t.role(), t.uri(), t.label(), "HTTP " + resp.status()));
    }
    playlists.putIfAbsent(resp.requested(), resp);
    Playlist media = PlaylistParser.parse(resp.text(), resp.finalUri(), masterVariables);
    if (!media.startsWithExtM3u()) {
      // Something other than a playlist (an error page, or a URI aimed at some other service).
      // Report that, and keep everything derived from its body out of the report and the AI prompt.
      findings.add(StreamRules.notAPlaylist(t, masterSource));
      return TargetResult.failed(findings, errorSummary(t.role(), t.uri(), t.label(), "not an HLS playlist (no #EXTM3U)"));
    }
    checkContentType(resp, findings);
    checkCaching(resp, media, findings);
    findings.addAll(PlaylistValidator.validate(media));
    checkSecurity(resp, media, findings);
    StreamRules.checkType(t, media, masterSource, findings);
    List<ai.hlsanalyzer.probe.SegmentReport> segs = List.of();
    if (media.isMedia() && !t.role().equals("iframe")) {
      SegmentChecker.Result r = probe(media, t.variant());
      findings.addAll(r.findings());
      segs = r.segments();
      findings.addAll(TimestampRules.continuity(new TimestampRules.Checked(media, segs)));
      findings.addAll(ContainerRules.continuity(new TimestampRules.Checked(media, segs)));
      findings.addAll(ContentRules.playlist(new TimestampRules.Checked(media, segs)));
    }
    boolean variant = t.role().equals("variant") && media.isMedia();
    return new TargetResult(findings, summary(t.role(), media, t.label(), segs, null), variant ? media : null,
        variant ? resp.finalUri().toString() : null, !media.isMedia() ? null
            : new AppleChecker.Loaded(t.role(), media, resp, segs, t.variant(), t.rendition()));
  }

  private void checkSecurity(Response r, Playlist p, List<Finding> findings) {
    Instant now = fetcher.now();
    findings.addAll(SecurityValidator.response(r, now, fetcher.sentOwnHeaders(r)));
    findings.addAll(SecurityValidator.playlist(p, now));
    findings.addAll(DrmRules.playlist(p));
  }

  private SegmentChecker.Result probe(Playlist media, Variant variant) {
    if (!media.isMedia()) {
      return new SegmentChecker.Result(List.of(), List.of());
    }
    return segments.check(media, variant, options.segmentsPerPlaylist(), masterIndependent);
  }

  /** RFC 8216 §4: playlists are identified by a .m3u8/.m3u path or by Content-Type. */
  private static void checkContentType(Response r, List<Finding> findings) {
    String path = r.finalUri().getPath() == null ? "" : r.finalUri().getPath().toLowerCase(Locale.ROOT);
    if (path.endsWith(".m3u8") || path.endsWith(".m3u")) {
      return;
    }
    String type = r.contentType() == null ? "" : r.contentType().split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    if (!PLAYLIST_CONTENT_TYPES.contains(type)) {
      findings.add(new Finding(Severity.WARNING, "PLAYLIST_CONTENT_TYPE", "Playlist URI does not end in .m3u8 and the "
          + "Content-Type is '" + (type.isEmpty() ? "none" : type) + "'; use application/vnd.apple.mpegurl.",
          r.finalUri().toString(), null, "RFC 8216 §4"));
    }
  }

  private static final Pattern MAX_AGE = Pattern.compile("(?:^|[,\\s])(s-maxage|max-age)\\s*=\\s*\"?(\\d{1,9})");

  /** A live playlist that caches keep too long reaches the players when it is already out of date. */
  static void checkCaching(Response r, Playlist p, List<Finding> findings) {
    String query = r.requested().getRawQuery();
    if (!p.isMedia() || !p.isLive() || p.targetDuration() == null || p.targetDuration() <= 0
        || query != null && query.contains("_HLS_msn=")) { // the answer to a blocking reload never changes
      return;
    }
    long target = p.targetDuration();
    String cache = String.join(",", r.headers("cache-control")).toLowerCase(Locale.ROOT);
    Long keep = null;
    Matcher m = MAX_AGE.matcher(cache);
    while (m.find()) {
      if (keep == null || m.group(1).equals("s-maxage")) { // it overrides max-age for shared caches
        keep = Long.valueOf(m.group(2));
      }
    }
    if (cache.contains("no-store") || cache.replaceAll("no-cache\\s*=\\s*\"[^\"]*\"", "").contains("no-cache")) {
      keep = null;
    }
    String age = r.header("age") == null ? "" : r.header("age").strip();
    long old = age.matches("\\d{1,9}") ? Long.parseLong(age) : 0;
    String problem = keep != null && keep > target ? "may be cached for " + keep + "s" : old > 1.5 * target
        ? "was already " + old + "s old when it came out of a cache" : null;
    if (problem != null) {
      findings.add(new Finding(Severity.WARNING, "LIVE_PLAYLIST_CACHED", "This live playlist " + problem + ", but a new "
          + "segment appears about every " + target + "s. Players get old copies and stall. Half the target duration is "
          + "recommended.", r.finalUri().toString(), null, "RFC 8216bis, Appendix B.1"));
    }
  }

  static PlaylistReport summary(String role, Playlist p, String label,
                                        List<ai.hlsanalyzer.probe.SegmentReport> segs, String error) {
    boolean media = p.isMedia();
    return new PlaylistReport(role, p.uri() == null ? null : p.uri().toString(), label,
        p.type().name().toLowerCase(Locale.ROOT), p.version(),
        media ? p.targetDuration() : null,
        media ? p.segments().size() : null,
        media ? round(p.totalDuration()) : null,
        media ? p.isLive() : null,
        media ? p.playlistType() : null,
        p.isMaster() ? p.variants().size() : null,
        p.isMaster() ? p.renditions().size() : null,
        segs.isEmpty() ? null : segs, error,
        media && p.isLowLatency() ? p.partTarget() : null, DrmRules.systems(p));
  }

  static PlaylistReport errorSummary(String role, URI uri, String label, String error) {
    return new PlaylistReport(role, uri.toString(), label, null, null, null, null, null, null, null, null, null, null,
        error);
  }

  private static double round(double d) {
    return Math.round(d * 1000.0) / 1000.0;
  }
}
