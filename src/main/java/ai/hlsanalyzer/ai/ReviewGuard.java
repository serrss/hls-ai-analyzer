package ai.hlsanalyzer.ai;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Holds a model's review to what the checks found. The severity of an issue is that of the findings it is about, an issue without
 * a finding is only an observation, and the status is the one of the report. The words are still the model's.
 */
public final class ReviewGuard {

  /**
   * @param review the review as it may be shown
   * @param silent codes of errors that the review isn't about
   */
  public record Held(AiSummary review, List<String> silent) {}

  private ReviewGuard() {}

  public static Held hold(AiSummary review, AnalysisReport report) {
    Map<String, Severity> found = new TreeMap<>();
    for (Finding f : report.findings()) {
      found.merge(f.code(), f.severity(), (a, b) -> a.atLeast(b) ? a : b);
    }
    Set<String> mentioned = new TreeSet<>();
    Map<Severity, List<AiSummary.Issue>> issues = new TreeMap<>(); // the model's order stays within a severity
    for (AiSummary.Issue i : review.issues()) {
      List<String> codes = i.codes().stream().map(c -> c.strip().toUpperCase(Locale.ROOT)).filter(found::containsKey).distinct()
          .toList();
      mentioned.addAll(codes);
      Severity worst = codes.stream().map(found::get).min(Comparator.naturalOrder()).orElse(Severity.INFO);
      issues.computeIfAbsent(worst, s -> new ArrayList<>()).add(new AiSummary.Issue(worst.name().toLowerCase(Locale.ROOT), i.title(),
          i.explanation(), i.recommendation(), codes));
    }
    List<String> silent = found.entrySet().stream()
        .filter(e -> e.getValue() == Severity.ERROR && !mentioned.contains(e.getKey())).map(Map.Entry::getKey).toList();
    return new Held(new AiSummary(review.model(), report.status().name(), review.summary(),
        issues.values().stream().flatMap(List::stream).toList(), review.totalTokens()), silent);
  }
}
