package ai.hlsanalyzer.probe;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a WebVTT segment says about its cues (WebVTT, RFC 8216bis §3.1.4).
 *
 * @param hasHeader   whether it starts with WEBVTT
 * @param utf8        whether it is valid UTF-8
 * @param hasMap      whether the header has an X-TIMESTAMP-MAP
 * @param mapProblem  what is wrong with X-TIMESTAMP-MAP, or null
 * @param cueProblem  what is wrong with the first wrong cue, or null
 * @param wrongCues   how many cues players drop
 * @param cues        the other cues, or null when there are none or their media time is unknown
 * @param offset      from the times in the file to those of the media, in seconds, or 0 without X-TIMESTAMP-MAP
 */
public record WebVtt(boolean hasHeader, boolean utf8, boolean hasMap, String mapProblem, String cueProblem, int wrongCues, Cues cues, double offset) {

  /**
   * The subtitle cues of a segment on the timeline of audio and video, in seconds.
   *
   * @param start when the first one appears
   * @param end   when the last one disappears
   * @param format "imsc", or null for WebVTT
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Cues(int count, double start, double end, String format) {

    public Cues(int count, double start, double end) {
      this(count, start, end, null);
    }
  }

  private static final String TIME = "(?:(\\d{2,9}):)?([0-5]\\d):([0-5]\\d)\\.(\\d{3})";
  private static final Pattern TIMING = Pattern.compile("[ \\t]*" + TIME + "[ \\t]*-->[ \\t]*" + TIME + "(?:[ \\t].*)?");
  private static final Pattern LOCAL = Pattern.compile("LOCAL:" + TIME);
  private static final Pattern MPEGTS = Pattern.compile("MPEGTS:(\\d{1,15})");
  private static final String MAP = "X-TIMESTAMP-MAP";

  /** @param header the init section with the header, or null when the segment has its own */
  static WebVtt parse(byte[] segment, byte[] header) {
    String[] body = lines(segment);
    String[] head = header == null ? body : lines(header);
    boolean hasHeader = head[0].equals("WEBVTT") || head[0].startsWith("WEBVTT ") || head[0].startsWith("WEBVTT\t");
    String map = null;
    int blank = 1;
    for (; blank < head.length && !head[blank].isEmpty() && !head[blank].contains("-->"); blank++) {
      if (head[blank].startsWith(MAP)) {
        map = head[blank];
      }
    }
    boolean late = false;
    for (int i = blank; map == null && i < head.length && i < blank + 5 && !head[i].contains("-->"); i++) {
      late |= head[i].startsWith(MAP + "="); // before the first cue, so it isn't the text of one
    }
    Matcher local = LOCAL.matcher(map == null ? "" : map);
    Matcher mpegts = MPEGTS.matcher(map == null ? "" : map);
    boolean mapped = map != null && local.find() && mpegts.find();
    String mapProblem = late ? "it comes after an empty line, where players don't look for it"
        : map != null && !mapped ? "it needs LOCAL:hh:mm:ss.ttt and MPEGTS:n" : null;
    double offset = mapped ? Long.parseLong(mpegts.group(1)) / 90_000.0 - seconds(local, 1) : 0;

    int count = 0;
    int wrong = 0;
    double start = Double.MAX_VALUE;
    double end = 0;
    String problem = null;
    for (int i = 0; i < body.length; i++) {
      if (!body[i].contains("-->")) {
        continue;
      }
      Matcher m = TIMING.matcher(body[i]);
      String why = !m.matches() ? body[i].matches(".*\\d,\\d{3}.*") ? "has a comma in its times, like SubRip (.srt) files"
          : "has times that aren't hh:mm:ss.ttt" : seconds(m, 5) <= seconds(m, 1) ? "ends before it starts" : null;
      if (why != null) {
        wrong++;
        problem = problem == null ? "The cue in line " + (i + 1) + " " + why : problem;
        continue;
      }
      count++;
      start = Math.min(start, seconds(m, 1));
      end = Math.max(end, seconds(m, 5));
    }
    return new WebVtt(hasHeader, isUtf8(segment), map != null || late, mapProblem, problem, wrong,
        count == 0 || mapProblem != null ? null : new Cues(count, start + offset, end + offset), offset);
  }

  /** When the cue of this line begins and ends, or null when players drop it or it isn't the first line of one. */
  static double[] times(String line) {
    Matcher m = line.contains("-->") ? TIMING.matcher(line) : null;
    return m == null || !m.matches() || seconds(m, 5) <= seconds(m, 1) ? null : new double[] {seconds(m, 1), seconds(m, 5)};
  }

  static boolean startsWithHeader(byte[] data) {
    String head = new String(data, 0, Math.min(data.length, 16), StandardCharsets.UTF_8);
    return head.startsWith("WEBVTT") || head.startsWith("\uFEFFWEBVTT");
  }

  static String[] lines(byte[] data) {
    String text = new String(data, StandardCharsets.UTF_8);
    return (text.startsWith("\uFEFF") ? text.substring(1) : text).split("\r\n|\n|\r", -1);
  }

  private static double seconds(Matcher m, int group) {
    long hours = m.group(group) == null ? 0 : Long.parseLong(m.group(group));
    return hours * 3600 + Integer.parseInt(m.group(group + 1)) * 60 + Integer.parseInt(m.group(group + 2))
        + Integer.parseInt(m.group(group + 3)) / 1000.0;
  }

  private static boolean isUtf8(byte[] data) {
    try {
      StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)); // reports malformed input instead of replacing it
      return true;
    } catch (CharacterCodingException e) {
      return false;
    }
  }
}
