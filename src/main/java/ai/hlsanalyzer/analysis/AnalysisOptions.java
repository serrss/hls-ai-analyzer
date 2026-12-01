package ai.hlsanalyzer.analysis;

/**
 * What to analyze.
 *
 * @param variants            which media playlists of a master playlist to fetch and validate
 * @param segmentsPerPlaylist how many segments to download and probe per media playlist (0 = none)
 */
public record AnalysisOptions(VariantMode variants, int segmentsPerPlaylist) {

  public enum VariantMode {
    /** Every variant, alternative rendition and I-frame playlist. */
    ALL,
    /** Only the first variant. */
    FIRST,
    /** Only the playlist given on the command line. */
    NONE
  }

  public static AnalysisOptions defaults() {
    return new AnalysisOptions(VariantMode.ALL, 1);
  }
}
