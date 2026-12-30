package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.packager.PackagerReport;
import ai.hlsanalyzer.play.Simulation;
import ai.hlsanalyzer.players.PlayerReport;
import ai.hlsanalyzer.security.Secrets;
import ai.hlsanalyzer.validate.Baseline;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Fixer;
import ai.hlsanalyzer.validate.IgnoreRules;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Everything the analyzer found. Serialized as-is for {@code --format json}. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AnalysisReport(
    String tool,
    String version,
    String url,
    String playlistType,
    Instant startedAt,
    long durationMs,
    Status status,
    Counts counts,
    List<PlaylistReport> playlists,
    List<Finding> findings,
    WatchSummary watch,
    AiSummary ai,
    List<Corrected> fixes,
    StreamComparison.Result comparison,
    Simulation simulation,
    Accessibility accessibility,
    PictureQuality quality,
    Loudness loudness,
    Subtitles subtitles,
    List<PlayerReport> players,
    List<PackagerReport> packagers,
    List<String> notes,
    @JsonIgnore Map<String, String> excerpts) {

  /**
   * A playlist that {@code --fix} corrected.
   *
   * @param file where the corrected copy is
   */
  public record Corrected(String source, String file, List<Fixer.Change> changes) {}

  public AnalysisReport(String tool, String version, String url, String playlistType, Instant startedAt, long durationMs,
                        Status status, Counts counts, List<PlaylistReport> playlists, List<Finding> findings,
                        WatchSummary watch, AiSummary ai, List<String> notes, Map<String, String> excerpts) {
    this(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists, findings, watch, ai, null,
        null, null, null, null, null, null, null, null, notes, excerpts);
  }

  public AnalysisReport withFixes(List<Corrected> corrected, String note) {
    List<String> n = new java.util.ArrayList<>(notes);
    n.add(note);
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings, watch, ai, corrected, comparison, simulation, accessibility, quality, loudness, subtitles, players, packagers, List.copyOf(n), excerpts);
  }

  public AnalysisReport withComparison(StreamComparison.Result result) {
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings, watch, ai, fixes, result, simulation, accessibility, quality, loudness, subtitles, players, packagers, notes, excerpts);
  }

  AnalysisReport withAccessibility(Accessibility found) {
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings, watch, ai, fixes, comparison, simulation, found, quality, loudness, subtitles, players, packagers, notes, excerpts);
  }

  AnalysisReport withQuality(PictureQuality measured) {
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings, watch, ai, fixes, comparison, simulation, accessibility, measured, loudness, subtitles, players, packagers, notes, excerpts);
  }

  AnalysisReport withLoudness(Loudness measured) {
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings, watch, ai, fixes, comparison, simulation, accessibility, quality, measured, subtitles, players, packagers, notes, excerpts);
  }

  AnalysisReport withSubtitles(Subtitles read) {
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings, watch, ai, fixes, comparison, simulation, accessibility, quality, loudness, read, players, packagers, notes, excerpts);
  }

  AnalysisReport withPlayers(List<PlayerReport> judged) {
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings, watch, ai, fixes, comparison, simulation, accessibility, quality, loudness, subtitles, judged, packagers, notes, excerpts);
  }

  public AnalysisReport withPackagers(List<PackagerReport> found) {
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings, watch, ai, fixes, comparison, simulation, accessibility, quality, loudness, subtitles, players, found, notes, excerpts);
  }

  public AnalysisReport withSimulation(Simulation result) {
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings, watch, ai, fixes, comparison, result, accessibility, quality, loudness, subtitles, players, packagers, notes, excerpts);
  }

  /**
   * Result of {@code --watch}: how a live playlist behaved over time.
   *
   * @param newSeconds how much media was published in that time
   * @param others     the other playlists of the stream, followed at the same time, or null
   * @param events     what happened, in all playlists, in that order, or null when nothing did
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record WatchSummary(String uri, double seconds, int reloads, int failedReloads, int newSegments,
                             Long firstMediaSequence, Long lastMediaSequence, Double averageUpdateSeconds,
                             boolean ended, Double newSeconds, List<WatchSummary> others, List<WatchEvent> events) {

    public WatchSummary(String uri, double seconds, int reloads, int failedReloads, int newSegments, Long firstMediaSequence,
                        Long lastMediaSequence, Double averageUpdateSeconds, boolean ended, Double newSeconds,
                        List<WatchSummary> others) {
      this(uri, seconds, reloads, failedReloads, newSegments, firstMediaSequence, lastMediaSequence, averageUpdateSeconds, ended,
          newSeconds, others, null);
    }

    public WatchSummary(String uri, double seconds, int reloads, int failedReloads, int newSegments, Long firstMediaSequence,
                        Long lastMediaSequence, Double averageUpdateSeconds, boolean ended) {
      this(uri, seconds, reloads, failedReloads, newSegments, firstMediaSequence, lastMediaSequence, averageUpdateSeconds, ended,
          null, null, null);
    }

    public WatchSummary with(List<WatchSummary> all, List<WatchEvent> happened) {
      return new WatchSummary(uri, seconds, reloads, failedReloads, newSegments, firstMediaSequence, lastMediaSequence,
          averageUpdateSeconds, ended, newSeconds, all.isEmpty() ? null : List.copyOf(all),
          happened.isEmpty() ? null : List.copyOf(happened));
    }

    WatchSummary redacted() {
      return new WatchSummary(Secrets.redact(uri), seconds, reloads, failedReloads, newSegments, firstMediaSequence,
          lastMediaSequence, averageUpdateSeconds, ended, newSeconds,
          others == null ? null : others.stream().map(WatchSummary::redacted).toList(),
          events == null ? null : events.stream().map(WatchEvent::redacted).toList());
    }

    WatchSummary without(IgnoreRules rules) {
      return events == null ? this : new WatchSummary(uri, seconds, reloads, failedReloads, newSegments, firstMediaSequence,
          lastMediaSequence, averageUpdateSeconds, ended, newSeconds, others, null).with(others == null ? List.of() : others,
          events.stream().filter(e -> !rules.ignores(e.finding())).toList());
    }
  }

  /**
   * Something that happened to a live playlist while it was watched.
   *
   * @param playlist its name, such as the resolution
   * @param over     whether this is the end of a problem that began before
   * @param seconds  how long the problem has lasted, or null when it is about one moment
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record WatchEvent(Instant time, Severity severity, String code, String playlist, String uri, String message, boolean over,
                           Double seconds) {

    public WatchEvent redacted() {
      return new WatchEvent(time, severity, code, Secrets.redact(playlist), Secrets.redact(uri), Secrets.redact(message), over, seconds);
    }

    /** What {@code --ignore} looks at. */
    public Finding finding() {
      return new Finding(severity, code, message, uri, null, null);
    }
  }

  /** Adds findings and notes, re-sorting findings and recomputing counts and status. */
  public AnalysisReport withExtra(List<Finding> extraFindings, List<String> extraNotes, WatchSummary watchSummary) {
    List<Finding> all = new java.util.ArrayList<>(findings);
    all.addAll(extraFindings);
    List<Finding> sorted = all.stream().distinct().sorted(ORDER).toList();
    List<String> n = new java.util.ArrayList<>(notes);
    n.addAll(extraNotes);
    Counts c = Counts.of(sorted);
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, statusOf(c), c, playlists,
        sorted, watchSummary == null ? watch : watchSummary, ai, fixes, comparison, simulation, accessibility, quality, loudness, subtitles, players, packagers, List.copyOf(n), excerpts);
  }

  /** Keeps the first {@code max} findings, which are the most severe. The counts still say how many there are. */
  public AnalysisReport limitedTo(int max) {
    if (findings.size() <= max) {
      return this;
    }
    List<String> n = new java.util.ArrayList<>(notes);
    n.add("Only the first " + max + " of " + findings.size() + " findings are listed.");
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings.subList(0, max), watch, ai, fixes, comparison, simulation, accessibility, quality, loudness, subtitles, players, packagers, List.copyOf(n), excerpts);
  }

  /** Drops the findings {@code rules} ignore, with a note that says how many, so nothing vanishes unseen. */
  public AnalysisReport without(IgnoreRules rules) {
    Map<String, Integer> dropped = new java.util.TreeMap<>();
    List<Finding> kept = new java.util.ArrayList<>();
    for (Finding f : findings) {
      if (rules.ignores(f)) {
        dropped.merge(f.code(), 1, Integer::sum);
      } else {
        kept.add(f);
      }
    }
    return dropped.isEmpty() ? this : keeping(kept, watch == null ? null : watch.without(rules), "Ignored by --ignore: " + dropped.entrySet().stream()
        .map(e -> e.getKey() + " (" + e.getValue() + ")").collect(java.util.stream.Collectors.joining(", ")) + ".");
  }

  /** Drops what {@code baseline} already has, with a note that says how many findings that concerns. */
  public AnalysisReport without(Baseline baseline) {
    List<Finding> kept = baseline.newOnes(findings, url);
    java.util.Set<Finding> unchanged = new java.util.HashSet<>(kept);
    long known = findings.stream().filter(f -> !unchanged.contains(f)).count();
    return known == 0 ? this : keeping(kept, watch, "Left out by --baseline: " + known + " known finding(s).");
  }

  private AnalysisReport keeping(List<Finding> kept, WatchSummary watched, String note) {
    List<String> n = new java.util.ArrayList<>(notes);
    n.add(note);
    Counts c = Counts.of(kept);
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, statusOf(c), c, playlists,
        List.copyOf(kept), watched, ai, fixes, comparison, simulation, accessibility, quality, loudness, subtitles, players, packagers, List.copyOf(n), excerpts);
  }

  /**
   * The same report with the credentials in its URLs and messages hidden. This happens before
   * rendering: in finished JSON or HTML, escaping would hide where a value ends.
   */
  public AnalysisReport redacted() {
    Map<String, String> cleanExcerpts = new java.util.LinkedHashMap<>();
    excerpts.forEach((source, text) -> cleanExcerpts.put(Secrets.redact(source), Secrets.redact(text)));
    return new AnalysisReport(tool, version, Secrets.redact(url), playlistType, startedAt, durationMs, status, counts,
        playlists.stream().map(PlaylistReport::redacted).toList(),
        findings.stream().map(f -> new Finding(f.severity(), f.code(), Secrets.redact(f.message()),
            Secrets.redact(f.source()), f.line(), f.reference(), f.alsoIn().stream().map(Secrets::redact).toList()))
            .toList(),
        watch == null ? null : watch.redacted(),
        ai == null ? null : ai.redacted(), fixes == null ? null : fixes.stream().map(AnalysisReport::redacted).toList(),
        comparison == null ? null : comparison.redacted(), simulation,
        accessibility == null ? null : accessibility.redacted(), quality == null ? null : quality.redacted(),
        loudness == null ? null : loudness.redacted(), subtitles == null ? null : subtitles.redacted(),
        players == null ? null : players.stream().map(PlayerReport::redacted).toList(), packagers, notes.stream().map(Secrets::redact).toList(), cleanExcerpts);
  }

  private static Corrected redacted(Corrected c) {
    return new Corrected(Secrets.redact(c.source()), Secrets.redact(c.file()), c.changes().stream().map(x -> new Fixer.Change(x.codes(),
        x.line(), x.newLine(), x.before() == null ? null : Secrets.redact(x.before()),
        x.after() == null ? null : Secrets.redact(x.after()))).toList());
  }

  /** Most severe first, then by source and line. */
  public static final java.util.Comparator<Finding> ORDER = java.util.Comparator.comparing(Finding::severity)
      .thenComparing(f -> f.source() == null ? "" : f.source())
      .thenComparing(f -> f.line() == null ? 0 : f.line());

  public enum Status { OK, WARN, FAIL }

  public record Counts(int errors, int warnings, int info) {
    public static Counts of(List<Finding> findings) {
      int e = 0;
      int w = 0;
      int i = 0;
      for (Finding f : findings) {
        switch (f.severity()) {
          case ERROR -> e++;
          case WARNING -> w++;
          case INFO -> i++;
        }
      }
      return new Counts(e, w, i);
    }
  }

  public static Status statusOf(Counts c) {
    return c.errors() > 0 ? Status.FAIL : c.warnings() > 0 ? Status.WARN : Status.OK;
  }

  /** True when any finding is at least as severe as {@code threshold}. */
  public boolean hasAtLeast(Severity threshold) {
    return findings.stream().anyMatch(f -> f.severity().atLeast(threshold));
  }

  public AnalysisReport withAi(AiSummary summary, List<String> newNotes) {
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, status, counts, playlists,
        findings, watch, summary, fixes, comparison, simulation, accessibility, quality, loudness, subtitles, players, packagers, newNotes, excerpts);
  }
}
