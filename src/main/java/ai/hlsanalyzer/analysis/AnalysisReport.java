package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.validate.Finding;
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
    List<String> notes,
    @JsonIgnore Map<String, String> excerpts) {

  /** Result of {@code --watch}: how a live playlist behaved over time. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record WatchSummary(String uri, double seconds, int reloads, int failedReloads, int newSegments,
                             Long firstMediaSequence, Long lastMediaSequence, Double averageUpdateSeconds,
                             boolean ended) {}

  /** Adds findings and notes, re-sorting findings and recomputing counts and status. */
  public AnalysisReport withExtra(List<Finding> extraFindings, List<String> extraNotes, WatchSummary watchSummary) {
    List<Finding> all = new java.util.ArrayList<>(findings);
    all.addAll(extraFindings);
    List<Finding> sorted = all.stream().distinct().sorted(ORDER).toList();
    List<String> n = new java.util.ArrayList<>(notes);
    n.addAll(extraNotes);
    Counts c = Counts.of(sorted);
    return new AnalysisReport(tool, version, url, playlistType, startedAt, durationMs, statusOf(c), c, playlists,
        sorted, watchSummary == null ? watch : watchSummary, ai, List.copyOf(n), excerpts);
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
        findings, watch, summary, newNotes, excerpts);
  }
}
