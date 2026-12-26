package ai.hlsanalyzer.probe;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The text of one subtitle segment, WebVTT or IMSC, with its times on the timeline of the media. What is wrong with the file is up to
 * {@link SegmentChecker}: what can't be read is left out here.
 *
 * @param zero where a time of 0 in the file is on that timeline, or null when a WebVTT file doesn't say
 * @param cues in the order of the file
 * @param problem why there can be more than these, as the second half of a sentence, or null
 */
public record SubtitleText(Double zero, List<Cue> cues, String problem) {

  /** @param text what viewers read, in lines, without formatting */
  public record Cue(double start, double end, String text) {

    public double seconds() {
      return end - start;
    }
  }

  private static final Pattern TAG = Pattern.compile("</?[a-zA-Z0-9][^<>]*>|</?>");
  private static final Pattern REFERENCE = Pattern.compile("&(?:#(\\d{1,9})|#[xX]([0-9a-fA-F]{1,7})|([a-zA-Z]{2,8}[1-4]{0,2}));");

  /** The names that HTML has for the characters from 160 to 255. */
  private static final String LATIN = "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot cedil "
      + "sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH "
      + "Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig ccedil "
      + "egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml";
  /** Others that are in subtitles. HTML has 2,000 more, for formulas and other alphabets. */
  private static final Map<String, String> NAMES = new HashMap<>(Map.ofEntries(Map.entry("lt", "<"), Map.entry("gt", ">"), Map.entry("amp", "&"), Map.entry("quot", "\""),
      Map.entry("apos", "'"), Map.entry("OElig", "Œ"), Map.entry("oelig", "œ"), Map.entry("Scaron", "Š"), Map.entry("scaron", "š"), Map.entry("Yuml", "Ÿ"),
      Map.entry("ensp", " "), Map.entry("emsp", " "), Map.entry("thinsp", " "), Map.entry("zwnj", "\u200C"), Map.entry("zwj", "\u200D"), Map.entry("ndash", "–"),
      Map.entry("mdash", "—"), Map.entry("lsquo", "‘"), Map.entry("rsquo", "’"), Map.entry("sbquo", "‚"), Map.entry("ldquo", "“"), Map.entry("rdquo", "”"),
      Map.entry("bdquo", "„"), Map.entry("lsaquo", "‹"), Map.entry("rsaquo", "›"), Map.entry("bull", "•"), Map.entry("hellip", "…"), Map.entry("euro", "€"),
      Map.entry("trade", "™"), Map.entry("sung", "♪"), Map.entry("hearts", "♥")));
  /** What browsers show for 128 to 159: those of Windows-1252. */
  private static final String WINDOWS = "€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008DŽ\u008F\u0090‘’“”•–—˜™š›œ\u009DžŸ";

  static {
    String[] names = LATIN.split(" ");
    for (int i = 0; i < names.length; i++) {
      NAMES.put(names[i], Character.toString(160 + i));
    }
    NAMES.put("nbsp", " ");
    // These have no width: they are about the direction of the text, and about where a word can be divided.
    List.of("lrm", "rlm", "shy").forEach(n -> NAMES.put(n, ""));
  }

  /** The {@code problem} of a file that isn't about text at all. */
  public static final String SOMETHING_ELSE = "they are neither WebVTT nor IMSC";

  /** @param init what comes before the segment, which may be empty */
  public static SubtitleText of(byte[] segment, byte[] init) {
    if (Imsc.track(init) != null) {
      return Imsc.text(init, segment);
    }
    WebVtt v = WebVtt.parse(segment, init.length > 0 && !WebVtt.startsWithHeader(segment) ? init : null);
    if (v.hasHeader()) {
      return new SubtitleText(v.hasMap() && v.mapProblem() == null ? v.offset() : null, webVtt(segment, v.offset()), null);
    }
    return new SubtitleText(null, List.of(), segment.length == 0 ? null : Mp4Samples.formats(init).contains("wvtt") ? "they are WebVTT inside of MP4" : SOMETHING_ELSE);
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

  /** The tags of WebVTT aren't shown, and neither are tags that a player doesn't know. Characters can be written as in HTML. */
  private static String plain(String line) {
    return REFERENCE.matcher(TAG.matcher(line).replaceAll("")).replaceAll(m -> Matcher.quoteReplacement(m.group(3) != null ? NAMES.getOrDefault(m.group(3), m.group())
        : character(m.group(1) != null ? Integer.parseInt(m.group(1)) : Integer.parseInt(m.group(2), 16)))).strip();
  }

  /** As in a browser, which shows U+FFFD for a number that no character has. */
  private static String character(int code) {
    if (code == 0 || !Character.isValidCodePoint(code) || code >= Character.MIN_SURROGATE && code <= Character.MAX_SURROGATE) {
      return "\uFFFD";
    }
    return code >= 128 && code < 160 ? WINDOWS.substring(code - 128, code - 127) : code >= ' ' ? Character.toString(code) : "";
  }
}
