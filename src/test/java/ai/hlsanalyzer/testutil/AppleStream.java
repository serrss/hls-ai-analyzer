package ai.hlsanalyzer.testutil;

import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Analyzer;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A recording that follows Apple's authoring specification in every point that can be checked. A test breaks it in one place.
 * Its segments are byte ranges with a constant bitrate.
 */
public final class AppleStream {

  public static final String BASE = "https://example.com/v/";
  public static final String DEAF = "public.accessibility.transcribes-spoken-dialog,public.accessibility.describes-music-and-sound";

  public static final String AUDIO = "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,"
      + "AUTOSELECT=YES,CHANNELS=\"2\",URI=\"audio.m3u8\"";
  public static final String SUBTITLES = "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\",LANGUAGE=\"en\","
      + "DEFAULT=YES,AUTOSELECT=YES,FORCED=NO,CHARACTERISTICS=\"" + DEAF + "\",URI=\"subs.m3u8\"";
  public static final String V540 = variant(2_028_000, "avc1.64001f,mp4a.40.2", "960x540", "540.m3u8");
  public static final String V234 = variant(180_000, "avc1.64000d,mp4a.40.2", "416x234", "234.m3u8");
  public static final String V1080 = variant(4_128_000, "avc1.640028,mp4a.40.2", "1920x1080", "1080.m3u8");
  public static final String V1080_HIGH = variant(6_128_000, "avc1.640028,mp4a.40.2", "1920x1080", "1080-high.m3u8");
  public static final String PICTURES = iFrames(250_000, "avc1.64001f", "960x540", "pictures-540.m3u8");
  public static final String PICTURES_HIGH = iFrames(580_000, "avc1.640028", "1920x1080", "pictures-1080.m3u8");

  private static final int AUDIO_RATE = 128_000;

  private final Map<String, String> files = new LinkedHashMap<>();

  public AppleStream() {
    files.put("master.m3u8", master(AUDIO, SUBTITLES, V540, V234, V1080, V1080_HIGH, PICTURES, PICTURES_HIGH));
    files.put("audio.m3u8", vod(AUDIO_RATE));
    files.put("subs.m3u8", "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:24\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:24,\nsubs.vtt\n"
        + "#EXT-X-ENDLIST\n");
    files.put("540.m3u8", vod(2_028_000 - AUDIO_RATE));
    files.put("234.m3u8", vod(180_000 - AUDIO_RATE));
    files.put("1080.m3u8", vod(4_128_000 - AUDIO_RATE));
    files.put("1080-high.m3u8", vod(6_128_000 - AUDIO_RATE));
    files.put("pictures-540.m3u8", pictures());
    files.put("pictures-1080.m3u8", pictures());
  }

  // ---------------------------------------------------------------- lines of a playlist

  public static String variant(long rate, String codecs, String resolution, String uri) {
    return "#EXT-X-STREAM-INF:BANDWIDTH=" + rate + ",AVERAGE-BANDWIDTH=" + rate + ",CODECS=\"" + codecs + "\",RESOLUTION=" + resolution
        + ",FRAME-RATE=30.000,AUDIO=\"aac\",SUBTITLES=\"subs\"\n" + uri;
  }

  public static String iFrames(long rate, String codecs, String resolution, String uri) {
    return "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=" + rate + ",AVERAGE-BANDWIDTH=" + rate + ",CODECS=\"" + codecs + "\",RESOLUTION="
        + resolution + ",URI=\"" + uri + "\"";
  }

  public static String master(String... lines) {
    return "#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-INDEPENDENT-SEGMENTS\n" + String.join("\n", lines) + "\n";
  }

  /** Four segments of six seconds. Each one has {@code rate} bits per second. */
  public static String vod(long rate) {
    return ranges(6, rate * 6 / 8, rate * 6 / 8, rate * 6 / 8, rate * 6 / 8);
  }

  /** A recording with one segment for each of {@code sizes}, in bytes. */
  public static String ranges(double seconds, long... sizes) {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n");
    long at = 0;
    for (long size : sizes) {
      s.append("#EXTINF:").append(seconds).append(",\n#EXT-X-BYTERANGE:").append(size).append('@').append(at).append("\nmain.ts\n");
      at += size;
    }
    return s.append("#EXT-X-ENDLIST\n").toString();
  }

  private static String pictures() {
    return ranges(6, 9_000, 9_000, 9_000, 9_000).replace("#EXT-X-PLAYLIST-TYPE:VOD\n", "#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-I-FRAMES-ONLY\n");
  }

  // ---------------------------------------------------------------- changes

  public AppleStream file(String name, String text) {
    files.put(name, text);
    return this;
  }

  /** Replaces a part of one file, which must be there. */
  public AppleStream change(String name, String from, String to) {
    assertTrue(files.get(name).contains(from), name + " has no " + from);
    files.put(name, files.get(name).replace(from, to));
    return this;
  }

  /** Replaces a part of every media playlist that has it. */
  public AppleStream changeMedia(String from, String to) {
    files.replaceAll((name, text) -> name.equals("master.m3u8") ? text : text.replace(from, to));
    return this;
  }

  public String text(String name) {
    return files.get(name);
  }

  public Map<String, String> files() {
    return files;
  }

  public MapFetcher net() {
    MapFetcher net = new MapFetcher();
    files.forEach((name, text) -> net.ok(BASE + name, text));
    return net;
  }

  public Path writeTo(Path dir) throws IOException {
    for (Map.Entry<String, String> f : files.entrySet()) {
      Files.writeString(dir.resolve(f.getKey()), f.getValue());
    }
    return dir.resolve("master.m3u8");
  }

  // ---------------------------------------------------------------- results

  public static AnalysisOptions options(int segments) {
    return new AnalysisOptions(AnalysisOptions.VariantMode.ALL, segments, AnalysisOptions.DEFAULT_JOBS, 0, AnalysisOptions.Profile.APPLE);
  }

  public AnalysisReport analyze(AnalysisOptions options) throws Exception {
    MapFetcher net = net();
    return new Analyzer(net, new SegmentChecker(net, null), options, null).analyze(URI.create(BASE + "master.m3u8"));
  }

  /** What is wrong according to Apple, as "SEVERITY CODE". */
  public List<String> problems() throws Exception {
    return problems(analyze(options(0)).findings());
  }

  public static List<String> problems(List<Finding> all) {
    return apple(all).stream().map(f -> f.severity() + " " + f.code()).toList();
  }

  /** Only what Apple's rules say. Each finding must be as docs/CHECKS.md describes it. */
  public static List<Finding> apple(List<Finding> all) {
    List<Finding> out = all.stream().filter(f -> f.code().startsWith("APPLE_")).toList();
    for (Finding f : out) {
      CheckCatalog.Check c = CheckCatalog.get().find(f.code()).orElseThrow(() -> new AssertionError(f.code() + " isn't documented"));
      assertTrue(c.severity().contains(f.severity().name()), f.code() + " is " + f.severity() + ", documented: " + c.severity());
      assertTrue(f.reference().startsWith("Apple HLS authoring specification "), f.reference());
      Matcher rule = Pattern.compile("\\d+\\.\\d+").matcher(f.reference());
      while (rule.find()) {
        assertTrue((c.reference() + ",").matches(".*[ ]" + Pattern.quote(rule.group()) + "[ ,].*"), f.code() + " cites " + rule.group()
            + ", documented: " + c.reference());
      }
    }
    return out;
  }
}
