package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.Version;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.NotRecordedException;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.IFrameVariant;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.security.Secrets;
import ai.hlsanalyzer.security.SecurityValidator;
import ai.hlsanalyzer.validate.DateRangeRules;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.PlaylistValidator;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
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
  /** Set once per run before media playlists are processed; read-only while workers run. */
  private volatile boolean masterIndependent;
  private volatile Map<String, String> masterVariables = Map.of();

  public Analyzer(Fetcher fetcher, SegmentChecker segments, AnalysisOptions options, Consumer<String> progress) {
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
      SegmentChecker.Result seg = probe(root, null);
      findings.addAll(seg.findings());
      findings.addAll(TimestampRules.continuity(new TimestampRules.Checked(root, seg.segments())));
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
      notes.add("ffprobe was not found, so segments were downloaded but not probed (install FFmpeg to enable "
          + "duration, codec and resolution checks).");
    }

    if (options.profile() == AnalysisOptions.Profile.APPLE && root.startsWithExtM3u()) {
      notes.add("Also checked against Apple's HLS authoring specification (--profile apple).");
    }

    List<Finding> sorted = mergeRepeats(findings).stream().sorted(AnalysisReport.ORDER).toList();
    AnalysisReport.Counts counts = AnalysisReport.Counts.of(sorted);
    long durationMs = (System.nanoTime() - t0) / 1_000_000;
    return new AnalysisReport("hls-analyzer", Version.get(), top.finalUri().toString(),
        root.type().name().toLowerCase(Locale.ROOT), started, durationMs, AnalysisReport.statusOf(counts), counts,
        List.copyOf(reports), sorted, null, null, List.copyOf(notes), Map.copyOf(excerpts));
  }

  /**
   * Collapses findings that say exactly the same thing about different sources (typically the same
   * segment problem in every variant) into one finding that notes how many places are affected.
   * Line-specific findings are kept apart because each points somewhere different.
   */
  static List<Finding> mergeRepeats(List<Finding> findings) {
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
    return fetcher.versions(uri).stream().filter(r -> r.text().contains("com.apple.hls.interstitial"))
        .map(r -> PlaylistParser.parse(r.text(), r.finalUri(), variables)).toList();
  }

  /** Returns the variants' media playlists, in all versions. */
  private List<Playlist> analyzeMaster(Playlist master, Response top, List<Finding> findings, List<PlaylistReport> reports,
                                       Map<String, String> excerpts, List<String> notes) {
    // Collect the media playlists to visit, de-duplicated by URI, keeping the first role/label seen.
    Map<URI, Target> targets = new LinkedHashMap<>();
    List<Variant> variants = master.variants();
    if (options.variants() != AnalysisOptions.VariantMode.NONE) {
      List<Variant> chosen = options.variants() == AnalysisOptions.VariantMode.FIRST && !variants.isEmpty()
          ? List.of(variants.get(0)) : variants;
      for (Variant v : chosen) {
        if (v.resolvedUri() != null) {
          targets.putIfAbsent(v.resolvedUri(), new Target("variant", v.label(), v.resolvedUri(), v, null, v.uriLine()));
        }
      }
    }
    if (options.variants() == AnalysisOptions.VariantMode.ALL) {
      for (Rendition r : master.renditions()) {
        if (r.resolvedUri() != null) {
          String role = roleOf(r);
          String label = (r.name() == null ? "" : r.name()) + (r.groupId() == null ? "" : " (" + r.groupId() + ")");
          targets.putIfAbsent(r.resolvedUri(), new Target(role, label.trim(), r.resolvedUri(), null, r, r.line()));
        }
      }
      for (IFrameVariant iv : master.iFrameVariants()) {
        if (iv.resolvedUri() != null) {
          String label = iv.attributes().get("RESOLUTION").orElse("I-frames");
          targets.putIfAbsent(iv.resolvedUri(), new Target("iframe", label, iv.resolvedUri(), null, null, iv.line()));
        }
      }
    }

    String masterSource = master.uri() == null ? "(input)" : master.uri().toString();
    List<Target> list = targets.values().stream().limit(MAX_PLAYLISTS).toList();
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
    crossCheckVariants(fetchedVariants, masterSource, findings, fetcher.isRecorded());
    findings.addAll(TimestampRules.alignment(checked));
    findings.addAll(RenditionRules.check(checked, loaded.stream().filter(l -> l.rendition() != null)
        .map(l -> new RenditionRules.Rendered(l.role(), new TimestampRules.Checked(l.playlist(), l.segments()))).toList()));
    if (options.profile() == AnalysisOptions.Profile.APPLE) {
      findings.addAll(new AppleChecker(fetcher, master, top, loaded).check());
    }
    if (options.variants() != AnalysisOptions.VariantMode.NONE) {
      findings.addAll(new SteeringChecker(fetcher, progress, master).check());
    }
    if (fetcher.isRecorded()) {
      list.stream().filter(t -> t.role().equals("variant")).forEach(t -> fetchedVariants.addAll(versions(t.uri(), masterVariables)));
    }
    return fetchedVariants;
  }

  /** A media playlist referenced by the master playlist. */
  private record Target(String role, String label, URI uri, Variant variant, Rendition rendition, Integer masterLine) {}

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
    Playlist media = PlaylistParser.parse(resp.text(), resp.finalUri(), masterVariables);
    if (!media.startsWithExtM3u()) {
      // Something other than a playlist (an error page, or a URI aimed at some other service).
      // Report that, and keep everything derived from its body out of the report and the AI prompt.
      findings.add(new Finding(Severity.ERROR, "NOT_A_PLAYLIST_RESPONSE", "The " + t.role() + " URI " + t.uri()
          + " did not return an HLS playlist (no #EXTM3U on the first line).", masterSource, t.masterLine(),
          "RFC 8216 §4.3.1.1"));
      return TargetResult.failed(findings, errorSummary(t.role(), t.uri(), t.label(), "not an HLS playlist (no #EXTM3U)"));
    }
    checkContentType(resp, findings);
    checkCaching(resp, media, findings);
    findings.addAll(PlaylistValidator.validate(media));
    checkSecurity(resp, media, findings);
    if (!media.isMedia()) {
      findings.add(new Finding(Severity.ERROR, "VARIANT_NOT_MEDIA_PLAYLIST", "The " + t.role() + " URI must point "
          + "to a media playlist, but " + t.uri() + " is a " + media.type().name().toLowerCase(Locale.ROOT)
          + " playlist.", masterSource, t.masterLine(), "RFC 8216 §4.3.4.2"));
    }
    if (t.role().equals("iframe") && media.isMedia() && !media.iFramesOnly()) {
      findings.add(new Finding(Severity.ERROR, "IFRAME_PLAYLIST_NOT_IFRAMES_ONLY", "EXT-X-I-FRAME-STREAM-INF points "
          + "to a playlist without EXT-X-I-FRAMES-ONLY.", masterSource, t.masterLine(), "RFC 8216 §4.3.4.3"));
    }
    List<ai.hlsanalyzer.probe.SegmentReport> segs = List.of();
    if (media.isMedia() && !t.role().equals("iframe")) {
      SegmentChecker.Result r = probe(media, t.variant());
      findings.addAll(r.findings());
      segs = r.segments();
      findings.addAll(TimestampRules.continuity(new TimestampRules.Checked(media, segs)));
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
  }

  /** A fixed role name for a rendition; never echoes the playlist's own TYPE text. */
  private static String roleOf(Rendition r) {
    String type = r.type();
    if (type == null) {
      return "rendition";
    }
    return switch (type) {
      case "AUDIO" -> "audio";
      case "VIDEO" -> "video";
      case "SUBTITLES" -> "subtitles";
      case "CLOSED-CAPTIONS" -> "captions";
      default -> "rendition";
    };
  }

  /** Checks that need all variant playlists together. */
  private static void crossCheckVariants(List<Playlist> variants, String masterSource, List<Finding> findings,
                                         boolean recorded) {
    if (variants.size() < 2) {
      return;
    }
    long live = variants.stream().filter(Playlist::isLive).count();
    // A player loads another variant when it switches. A live stream may have changed a lot by then.
    boolean comparable = live == 0 || !recorded;
    if (comparable) {
      findings.addAll(SecurityValidator.variants(variants, masterSource));
      findings.addAll(DateRangeRules.variants(variants, masterSource));
    }
    if (comparable && live > 0 && live < variants.size()) {
      findings.add(new Finding(Severity.WARNING, "VARIANTS_LIVE_MISMATCH", live + " of " + variants.size()
          + " variant playlists are live (no EXT-X-ENDLIST) while the others are not.", masterSource, null,
          "RFC 8216 §4.3.4.2"));
    }
    if (live == 0) {
      double min = variants.stream().mapToDouble(Playlist::totalDuration).min().orElse(0);
      double max = variants.stream().mapToDouble(Playlist::totalDuration).max().orElse(0);
      long target = variants.stream().map(Playlist::targetDuration).filter(java.util.Objects::nonNull)
          .mapToLong(Long::longValue).max().orElse(10);
      if (max - min > Math.max(target, 1)) {
        findings.add(new Finding(Severity.WARNING, "VARIANT_DURATION_MISMATCH", String.format(
            "Variant durations differ by %.1fs (%.1fs to %.1fs); every variant must present the same content.",
            max - min, min, max), masterSource, null, "RFC 8216 §4.3.4.2"));
      }
    }
    if (live == 0) {
      Map<Long, Long> byCount = new LinkedHashMap<>();
      for (Playlist v : variants) {
        long n = v.discontinuitySequence() + v.segments().stream().filter(MediaSegment::discontinuity).count();
        byCount.merge(n, 1L, Long::sum);
      }
      if (byCount.size() > 1) {
        findings.add(new Finding(Severity.WARNING, "VARIANT_DISCONTINUITIES_DIFFER", "Variant playlists have different "
            + "numbers of discontinuities " + byCount.keySet() + "; matching content in every variant must have "
            + "matching discontinuity sequence numbers.", masterSource, null, "RFC 8216 §6.2.4"));
      }
    }
    Set<Long> targets = new LinkedHashSet<>();
    variants.forEach(v -> {
      if (v.targetDuration() != null) {
        targets.add(v.targetDuration());
      }
    });
    if (targets.size() > 1) {
      findings.add(new Finding(Severity.INFO, "VARIANT_TARGET_DURATIONS_DIFFER", "Variant playlists use different "
          + "target durations " + targets + "; matching segment boundaries make switching smoother.", masterSource,
          null, null));
    }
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
        media && p.isLowLatency() ? p.partTarget() : null);
  }

  private static PlaylistReport errorSummary(String role, URI uri, String label, String error) {
    return new PlaylistReport(role, uri.toString(), label, null, null, null, null, null, null, null, null, null, null,
        error);
  }

  private static double round(double d) {
    return Math.round(d * 1000.0) / 1000.0;
  }
}
