package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.probe.LoudnessMeter;
import java.util.List;
import java.util.function.Consumer;

/**
 * The checks that somebody has to ask for, because they load more than the usual few files. They run after the analysis.
 *
 * @param origin        the page for {@code --origin}, such as {@code https://www.example.com}, or null
 * @param loudness      for {@code --loudness}, or null
 * @param subtitles     whether to read all subtitles, for {@code --subtitles}
 * @param interstitials how many of them to load at most
 * @param jobs          how many files to load at the same time
 */
public record MoreChecks(String origin, LoudnessMeter loudness, boolean subtitles, int interstitials, int jobs) {

  /** @param playlists those of the analysis, the one that a player opens first */
  public AnalysisReport run(AnalysisReport report, List<Document> playlists, Fetcher fetcher, Consumer<String> progress) {
    AnalysisReport r = report;
    if (origin != null) {
      r = new CorsChecker(fetcher, jobs, progress).check(r, playlists, origin);
    }
    if (loudness != null) {
      r = new LoudnessChecker(fetcher, loudness, jobs, progress).check(r, playlists, interstitials);
    }
    if (subtitles) {
      r = new SubtitleChecker(fetcher, jobs, progress).check(r, playlists);
    }
    return r;
  }
}
