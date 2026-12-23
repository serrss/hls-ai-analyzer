package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;
import java.util.Locale;

/**
 * How the qualities of a stream look, for {@code --quality}.
 *
 * @param metric   VMAF or SSIM
 * @param variants by codec, each from the lowest bitrate to the highest
 */
public record PictureQuality(String metric, List<Step> variants) {

  /**
   * One quality.
   *
   * @param name        such as its resolution
   * @param codec       only qualities with the same one are compared
   * @param bitrateKbps measured in the compared segments
   * @param score       how close its picture comes to the best one with this codec
   * @param best        whether it is the one that the others are compared with
   * @param segments    how many were compared
   */
  public record Step(String name, String uri, String codec, int width, int height, double bitrateKbps, double score, boolean best,
                     int segments) {}

  public static final String TITLE = "Picture quality";

  /** One line about what the numbers are. */
  @JsonIgnore
  public String explained() {
    boolean vmaf = metric.equals("VMAF");
    return metric + ", compared with the best quality of the same codec. " + (vmaf ? "100 looks the same. Depending on the study, viewers notice a difference of 2 to 6 points."
        : "1 is the same picture.") + " It says what is lost on the way down, not how good the best one is.";
  }

  /** The score with as many digits as it means something. */
  public String score(Step s) {
    return String.format(Locale.ROOT, metric.equals("VMAF") ? "%.1f" : "%.4f", s.score());
  }

  /** What it gains over the step below, and whether it is the best one. Empty for the lowest one. */
  public String gain(Step s) {
    int i = variants.indexOf(s);
    String gain = i < 1 || !variants.get(i - 1).codec().equals(s.codec()) ? ""
        : String.format(Locale.ROOT, metric.equals("VMAF") ? "%+.1f" : "%+.4f", s.score() - variants.get(i - 1).score());
    return !s.best() ? gain : gain.isEmpty() ? "best" : gain + ", best";
  }

  PictureQuality redacted() {
    return new PictureQuality(metric, variants.stream().map(s -> new Step(Secrets.redact(s.name()), Secrets.redact(s.uri()), s.codec(), s.width(),
        s.height(), s.bitrateKbps(), s.score(), s.best(), s.segments())).toList());
  }
}
