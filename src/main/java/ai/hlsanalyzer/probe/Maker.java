package ai.hlsanalyzer.probe;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The name that a program left in the media it wrote. Only names count that are long and in the place where that program puts them: a few letters
 * are found in every video by chance.
 *
 * @param program  its name in lower case, such as {@code ffmpeg}
 * @param version  as the program writes it, or null
 * @param segments true when it was in an MPEG-TS segment, false when it was in the initialization section
 */
public record Maker(String program, String version, boolean segments) {

  /** The parts of an initialization section that are read. A picture of the film can follow, which takes megabytes. */
  private static final int MAX_LENGTH = 1 << 20;
  /** The first packets of a segment. The name comes every half a second. */
  private static final int MAX_PACKETS = 2_000;
  private static final int PACKET = 188;
  private static final int NAMES = 0x11;

  // The most exact one first: a packager can keep what the encoder before it wrote.
  private static final Pattern SHAKA = Pattern.compile("https://github\\.com/(?:shaka-project|google)/shaka-packager\0([\\w.+-]{1,60})");
  private static final Pattern APPLE = Pattern.compile("swre[\\s\\S]{4,8}?mediafilesegmenter: Version ([\\w.+-]{1,40})");
  private static final Pattern BENTO4 = Pattern.compile("hdlr\0{8}\\w{4}\0{12}Bento4 (?:Video|Sound|Text|Hint) Handler");
  private static final Pattern FFMPEG = Pattern.compile("\u00A9too[\\s\\S]{4}data[\\s\\S]{8}Lavf(\\d{2,3}\\.\\d{1,3}\\.\\d{1,3})");
  /** The compressor of a video track: its length in one byte, and the name. */
  private static final Pattern ELEMENTAL = Pattern.compile("(?:avc[13]|hvc1|hev1|encv)[\\s\\S]{42}[\\x0E-\\x1F]Elemental [HA][.\\w]");

  /** Who wrote this initialization section, or null when it doesn't say it. */
  static Maker ofMp4(byte[] init) {
    String text = new String(init, 0, Math.min(init.length, MAX_LENGTH), StandardCharsets.ISO_8859_1);
    Matcher m = SHAKA.matcher(text);
    if (m.find()) {
      return new Maker("shaka-packager", m.group(1), false);
    }
    m = APPLE.matcher(text);
    if (m.find()) {
      return new Maker("mediafilesegmenter", m.group(1), false);
    }
    if (BENTO4.matcher(text).find()) {
      return new Maker("bento4", null, false);
    }
    m = FFMPEG.matcher(text);
    if (m.find()) {
      return new Maker("ffmpeg", m.group(1), false);
    }
    return ELEMENTAL.matcher(text).find() ? new Maker("elemental", null, false) : null;
  }

  /** Who wrote this MPEG-TS segment, by the names of its services, or null when it has none that is known. */
  static Maker ofTs(byte[] data) {
    for (int at = 0, n = 0; at + PACKET <= data.length && n < MAX_PACKETS; at += PACKET, n++) {
      if (data[at] != 0x47 || (data[at + 1] & 0x40) == 0 || ((data[at + 1] & 0x1F) << 8 | data[at + 2] & 0xFF) != NAMES) {
        continue;
      }
      int from = at + 4;
      if ((data[at + 3] & 0x20) != 0) {
        from += 1 + (data[from] & 0xFF);
      }
      if ((data[at + 3] & 0x10) != 0 && from < at + PACKET && provider(data, from + 1 + (data[from] & 0xFF), at + PACKET).equals("FFmpeg")) {
        return new Maker("ffmpeg", null, true);
      }
    }
    return null;
  }

  /** Who offers the first service of a service description table (ETSI EN 300 468 §5.2.3), or an empty text. */
  private static String provider(byte[] data, int table, int end) {
    int service = table + 11; // behind the header of the table
    int descriptor = service + 5;
    if (descriptor + 4 > end || (data[table] & 0xFF) != 0x42 || (data[descriptor] & 0xFF) != 0x48) {
      return "";
    }
    int length = data[descriptor + 3] & 0xFF;
    return descriptor + 4 + length > end ? "" : new String(data, descriptor + 4, length, StandardCharsets.ISO_8859_1);
  }
}
