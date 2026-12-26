package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * How loud the program is, and how loud its ads are, for {@code --loudness}. All values are integrated loudness in LUFS.
 *
 * @param playlist        whose sound was measured
 * @param program         everything that isn't an ad, or null when it is silent
 * @param measuredSeconds how much of the program was measured
 * @param breaks          the ad breaks, or an empty list when none were found
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Loudness(String playlist, Double program, double measuredSeconds, List<Break> breaks) {

  /**
   * An ad break.
   *
   * @param start    seconds from the beginning of the playlist, or null for an interstitial without a known place
   * @param time     when it was on air, in a live stream with dates
   * @param foundBy  how the playlist says that it is one
   * @param loudness of all its ads together, or null when it is silent or couldn't be measured
   * @param louderBy how much louder than the program it is, in LU. Negative when it is quieter.
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Break(Double start, String time, double seconds, String foundBy, Double loudness, Double louderBy, List<Ad> ads) {

    /** Such as "at 12:30". */
    String at() {
      return time != null ? "at " + time.substring(11, 19) + " UTC" : start != null ? "at " + clock(start) : "from an interstitial";
    }
  }

  /** One ad: a part between two discontinuities, or a file of an interstitial. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Ad(String uri, double seconds, Double loudness, Double louderBy) {}

  /** For the reports. */
  @JsonIgnore
  public Table table() {
    List<List<String>> rows = new ArrayList<>();
    rows.add(List.of("Program", clock(measuredSeconds) + " measured", lufs(program), ""));
    for (Break b : breaks) {
      rows.add(List.of("Break " + b.at() + (b.time() == null && b.start() == null ? "" : ", " + b.foundBy()), clock(b.seconds()), lufs(b.loudness()), lu(b.louderBy())));
      for (int i = 0; i < b.ads().size() && b.ads().size() > 1; i++) {
        Ad ad = b.ads().get(i);
        rows.add(List.of("  Ad " + (i + 1), clock(ad.seconds()), lufs(ad.loudness()), lu(ad.louderBy())));
      }
    }
    return new Table("Loudness", "Integrated loudness, as ITU-R BS.1770 and EBU R 128 define it. A difference of 1 LU is 1 dB.",
        List.of("What", "Length", "Loudness", "Compared with the program"), rows);
  }

  private static String lufs(Double value) {
    return value == null ? "unknown" : String.format(Locale.ROOT, "%.1f LUFS", value);
  }

  private static String lu(Double value) {
    return value == null ? "" : String.format(Locale.ROOT, "%+.1f LU", value);
  }

  static String clock(double seconds) {
    long s = Math.round(seconds);
    return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
  }

  Loudness redacted() {
    return new Loudness(Secrets.redact(playlist), program, measuredSeconds, breaks.stream().map(b -> new Break(b.start(), b.time(), b.seconds(), b.foundBy(),
        b.loudness(), b.louderBy(), b.ads().stream().map(a -> new Ad(Secrets.redact(a.uri()), a.seconds(), a.loudness(), a.louderBy())).toList())).toList());
  }
}
