package ai.hlsanalyzer.analysis;

/**
 * What to analyze.
 *
 * @param variants            which media playlists of a master playlist to fetch and validate
 * @param segmentsPerPlaylist how many segments to download and probe per media playlist (0 = none)
 * @param jobs                how many media playlists to fetch and check at the same time
 * @param interstitials       how many interstitials (scheduled ads) to load (0 = none)
 */
public record AnalysisOptions(VariantMode variants, int segmentsPerPlaylist, int jobs, int interstitials) {

  public static final int DEFAULT_JOBS = 4;
  public static final int DEFAULT_INTERSTITIALS = 3;

  public AnalysisOptions(VariantMode variants, int segmentsPerPlaylist, int jobs) {
    this(variants, segmentsPerPlaylist, jobs, DEFAULT_INTERSTITIALS);
  }

  public AnalysisOptions(VariantMode variants, int segmentsPerPlaylist) {
    this(variants, segmentsPerPlaylist, DEFAULT_JOBS);
  }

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
