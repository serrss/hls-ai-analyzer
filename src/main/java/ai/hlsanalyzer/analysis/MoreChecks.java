package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.players.PlayerReport;
import ai.hlsanalyzer.players.Players;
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
 * @param players       those for {@code --players}, or null
 * @param jobs          how many files to load at the same time
 */
public record MoreChecks(String origin, LoudnessMeter loudness, boolean subtitles, int interstitials, List<Players.Wanted> players, int jobs) {

  /**
   * @param playlists those of the analysis, the one that a player opens first
   * @param recorded  whether everything comes from a recording. Then there is no server to ask, and most of the sound isn't there.
   */
  public AnalysisReport run(AnalysisReport report, List<Document> playlists, Fetcher fetcher, Consumer<String> progress, boolean recorded) {
    AnalysisReport r = report;
    CorsChecker cors = new CorsChecker(fetcher, jobs, progress);
    if (recorded && (origin != null || loudness != null)) {
      r = r.withExtra(List.of(), List.of((origin == null ? "--loudness" : loudness == null ? "--origin" : "--origin and --loudness")
          + ": left out, because this is a recording and nothing is requested from the network."), null);
    }
    if (origin != null && !recorded) {
      r = cors.check(r, playlists, origin);
    }
    if (loudness != null && !recorded) {
      r = new LoudnessChecker(fetcher, loudness, jobs, progress).check(r, playlists, interstitials);
    }
    if (subtitles) {
      r = new SubtitleChecker(fetcher, jobs, progress).check(r, playlists);
    }
    if (players != null) {
      List<PlayerReport> judged = TextAnalysis.players(playlists, r.playlists(), players, cors.refused());
      r = judged == null ? r.withExtra(List.of(), List.of("--players: there is nothing to play here."), null)
          : r.withPlayers(judged).withExtra(Players.findings(judged, players, playlists.get(0).uri().toString()), List.of(), null);
    }
    return r;
  }
}
