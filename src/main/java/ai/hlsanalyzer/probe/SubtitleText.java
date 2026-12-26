package ai.hlsanalyzer.probe;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The text of one subtitle segment, WebVTT or IMSC, with its times on the timeline of the media. What is wrong with the file is up to
 * {@link SegmentChecker}: what can't be read is left out here.
 *
 * @param zero where a time of 0 in the file is on that timeline, or null when a WebVTT file doesn't say
 * @param cues in the order of the file
 */
public record SubtitleText(Double zero, List<Cue> cues) {

  /** @param text what viewers read, in lines, without formatting */
  public record Cue(double start, double end, String text) {

    public double seconds() {
      return end - start;
    }
  }

  private static final Pattern TAG = Pattern.compile("</?[a-zA-Z0-9][^<>]*>|</?>");

  /** @param init what comes before the segment, which may be empty */
  public static SubtitleText of(byte[] segment, byte[] init) {
    if (Imsc.track(init) != null) {
      return new SubtitleText(0.0, Imsc.cues(init, segment));
    }
    WebVtt v = WebVtt.parse(segment, init.length > 0 && !WebVtt.startsWithHeader(segment) ? init : null);
    return v.hasHeader() ? new SubtitleText(v.hasMap() && v.mapProblem() == null ? v.offset() : null, webVtt(segment, v.offset())) : new SubtitleText(null, List.of());
  }

  private static List<Cue> webVtt(byte[] segment, double offset) {
    String[] lines = WebVtt.lines(segment);
    List<Cue> cues = new ArrayList<>();
    for (int i = 0; i < lines.length; i++) {
      double[] times = WebVtt.times(lines[i]);
      if (times == null) {
        continue;
      }
      List<String> text = new ArrayList<>();
      while (i + 1 < lines.length && !lines[i + 1].isEmpty() && !lines[i + 1].contains("-->")) {
        text.add(plain(lines[++i]));
      }
      String all = String.join("\n", text).strip();
      if (!all.isEmpty()) {
        cues.add(new Cue(times[0] + offset, times[1] + offset, all));
      }
    }
    return cues;
  }

  /** The tags of WebVTT aren't shown, and neither are tags that a player doesn't know. */
  private static String plain(String line) {
    return TAG.matcher(line).replaceAll("").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&lrm;", "").replace("&rlm;", "")
        .replace("&amp;", "&").strip();
  }
}
