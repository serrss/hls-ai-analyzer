package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.Version;
import ai.hlsanalyzer.analysis.AnalysisReport.Counts;
import ai.hlsanalyzer.analysis.AnalysisReport.Status;
import ai.hlsanalyzer.security.Secrets;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Many streams that were checked in one run ({@code --streams}). It says which streams need attention, and which mistakes many
 * of them share, because those usually have one cause.
 *
 * @param status  FAIL when one stream fails or can't be loaded, otherwise WARN when one has a warning
 * @param counts  the findings of all streams
 * @param checks  what was found, the worst first, and then what concerns the most streams
 * @param streams in the order of the list
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Overview(String tool, String version, Instant startedAt, long durationMs, Status status, Counts counts, Totals totals,
                       List<Check> checks, List<Stream> streams, List<String> notes) {

  /** How many streams have which status. The last number is those that couldn't be loaded. */
  public record Totals(int streams, int ok, int warn, int fail, int notLoaded) {}

  /**
   * One check that found something.
   *
   * @param findings how often, in all streams
   * @param streams  the names of the streams
   * @param message  of the first finding, as an example
   */
  public record Check(Severity severity, String code, int findings, List<String> streams, String message) {}

  /**
   * One stream of the list.
   *
   * @param error  why there is no report, or null
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Stream(String name, String url, String error, AnalysisReport report) {

    /** Null when the stream couldn't be loaded. */
    public Status status() {
      return report == null ? null : report.status();
    }
  }

  public static Overview of(List<Stream> streams, Instant startedAt, long durationMs, List<String> notes) {
    int[] byStatus = new int[Status.values().length];
    int notLoaded = 0;
    List<Finding> all = new ArrayList<>();
    for (Stream s : streams) {
      if (s.report() == null) {
        notLoaded++;
      } else {
        byStatus[s.status().ordinal()]++;
        all.addAll(s.report().findings());
      }
    }
    int fail = byStatus[Status.FAIL.ordinal()];
    int warn = byStatus[Status.WARN.ordinal()];
    Status status = fail + notLoaded > 0 ? Status.FAIL : warn > 0 ? Status.WARN : Status.OK;
    return new Overview("hls-analyzer", Version.get(), startedAt, durationMs, status, Counts.of(all),
        new Totals(streams.size(), byStatus[Status.OK.ordinal()], warn, fail, notLoaded), checks(streams), List.copyOf(streams),
        List.copyOf(notes));
  }

  private record Key(Severity severity, String code) {}

  private static List<Check> checks(List<Stream> streams) {
    Map<Key, Set<String>> where = new LinkedHashMap<>();
    Map<Key, Integer> count = new LinkedHashMap<>();
    Map<Key, String> example = new LinkedHashMap<>();
    for (Stream s : streams) {
      for (Finding f : s.report() == null ? List.<Finding>of() : s.report().findings()) {
        Key key = new Key(f.severity(), f.code());
        where.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(s.name());
        count.merge(key, 1 + f.alsoIn().size(), Integer::sum);
        example.putIfAbsent(key, f.message());
      }
    }
    return where.entrySet().stream()
        .map(e -> new Check(e.getKey().severity(), e.getKey().code(), count.get(e.getKey()), List.copyOf(e.getValue()), example.get(e.getKey())))
        .sorted(Comparator.comparing(Check::severity).thenComparing(c -> -c.streams().size()).thenComparing(Check::code)).toList();
  }

  /** The streams with those that need attention first. Streams with the same status stay in the order of the list. */
  public List<Stream> byUrgency() {
    return streams.stream().sorted(Comparator.comparing((Stream s) -> s.status() == null ? 0 : s.status() == Status.FAIL ? 1
        : s.status() == Status.WARN ? 2 : 3)).toList();
  }

  /** "2 of 12 streams have errors, 3 have warnings, 1 could not be loaded". */
  public String headline() {
    List<String> parts = new ArrayList<>();
    if (totals.notLoaded() > 0) {
      parts.add(totals.notLoaded() + " could not be loaded");
    }
    if (totals.fail() > 0) {
      parts.add(totals.fail() + (totals.fail() == 1 ? " has errors" : " have errors"));
    }
    if (totals.warn() > 0) {
      parts.add(totals.warn() + (totals.warn() == 1 ? " has warnings" : " have warnings"));
    }
    if (totals.ok() > 0) {
      parts.add(totals.ok() + (totals.ok() == 1 ? " is fine" : " are fine"));
    }
    return totals.streams() + (totals.streams() == 1 ? " stream: " : " streams: ") + String.join(", ", parts);
  }

  /** The same overview with the credentials in its URLs, names and messages hidden. */
  public Overview redacted() {
    return new Overview(tool, version, startedAt, durationMs, status, counts, totals,
        checks.stream().map(c -> new Check(c.severity(), c.code(), c.findings(), c.streams().stream().map(Secrets::redact).toList(),
            Secrets.redact(c.message()))).toList(),
        streams.stream().map(s -> new Stream(Secrets.redact(s.name()), Secrets.redact(s.url()), s.error() == null ? null : Secrets.redact(s.error()),
            s.report() == null ? null : s.report().redacted())).toList(), notes);
  }

  public boolean hasAtLeast(Severity threshold) {
    return streams.stream().anyMatch(s -> s.report() != null && s.report().hasAtLeast(threshold));
  }
}
