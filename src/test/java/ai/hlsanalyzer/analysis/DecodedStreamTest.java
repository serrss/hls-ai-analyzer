package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.FfmpegSupport.assumeFfmpeg;
import static ai.hlsanalyzer.testutil.FfmpegSupport.clip;
import static ai.hlsanalyzer.testutil.FfmpegSupport.ffmpeg;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.probe.Content;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.report.JsonRenderer;
import ai.hlsanalyzer.testutil.FfmpegSupport;
import ai.hlsanalyzer.testutil.FfprobeSupport;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code --content} on real segments, which ffmpeg makes for this test, from the playlist to the report. */
@Timeout(120)
class DecodedStreamTest {

  private static final String BASE = "https://example.com/v/";
  private static final String FILM = "testsrc2=size=%s:rate=10";
  private static final int SECONDS = 4;

  @TempDir
  static Path dir;

  @BeforeAll
  static void makeSegments() throws Exception {
    assumeFfmpeg();
    clip(dir.resolve("a.ts"), SECONDS, FILM.formatted("160x90"), "sine");
    clip(dir.resolve("b.ts"), SECONDS, FILM.formatted("160x90") + ",scale=96:54", "sine", "-crf", "35");
    clip(dir.resolve("ahead.ts"), SECONDS, FILM.formatted("160x90") + ",trim=start=1.5,setpts=PTS-STARTPTS", "sine");
    clip(dir.resolve("other.ts"), SECONDS, "mandelbrot=size=160x90:rate=10:start_scale=0.1", "sine");
    clip(dir.resolve("quiet.ts"), SECONDS, FILM.formatted("160x90"), "sine,volume=-8dB");
    clip(dir.resolve("black.ts"), SECONDS, "color=black:size=160x90:rate=10", "anullsrc");
    clip(dir.resolve("bars.ts"), SECONDS, "smptebars=size=640x360:rate=10", "sine");
  }

  private static byte[] bytes(String name) throws Exception {
    return Files.readAllBytes(dir.resolve(name));
  }

  private static String playlist(String before, double seconds, String... segments) {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:4\n#EXT-X-PLAYLIST-TYPE:VOD\n" + before);
    for (String name : segments) {
      s.append("#EXTINF:").append(seconds).append(",\n").append(name).append('\n');
    }
    return s + "#EXT-X-ENDLIST\n";
  }

  private static AnalysisReport analyze(MapFetcher net, String name) throws Exception {
    return new Analyzer(net, new SegmentChecker(net, FfprobeSupport.ffprobe(), SegmentChecker.Sample.FIRST, ffmpeg()),
        new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 5), null).analyze(URI.create(BASE + name));
  }

  /** One media playlist with these segments. */
  private static AnalysisReport media(String... segments) throws Exception {
    MapFetcher net = new MapFetcher().ok(BASE + "index.m3u8", playlist("", SECONDS, segments));
    for (String s : segments) {
      net.ok(BASE + s, bytes(s), "video/mp2t");
    }
    return analyze(net, "index.m3u8");
  }

  /** A master playlist with one segment per variant. */
  private static AnalysisReport variants(String... segments) throws Exception {
    MapFetcher net = new MapFetcher();
    StringBuilder master = new StringBuilder("#EXTM3U\n");
    for (int i = 0; i < segments.length; i++) {
      master.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(i + 1).append("000000,CODECS=\"avc1.42c00b,mp4a.40.2\"\n").append(segments[i])
          .append(".m3u8\n");
      net.ok(BASE + segments[i] + ".m3u8", playlist("", SECONDS, segments[i])).ok(BASE + segments[i], bytes(segments[i]), "video/mp2t");
    }
    return analyze(net.ok(BASE + "master.m3u8", master.toString()), "master.m3u8");
  }

  private static final Set<String> CODES = Set.of("PICTURE_BLACK", "PICTURE_FROZEN", "SOUND_SILENT", "MEDIA_DAMAGED",
      "SEGMENT_NOT_DECODED", "VARIANT_PICTURE_SHIFTED", "VARIANT_PICTURE_DIFFERS", "LOUDNESS_DIFFERS");

  /** The findings about the content, as code and file name. */
  private static List<String> found(AnalysisReport r) {
    return r.findings().stream().filter(f -> CODES.contains(f.code())).map(f -> f.code() + " " + f.source().replace(BASE, "")).sorted()
        .toList();
  }

  private static String message(AnalysisReport r, String code) {
    return Fixtures.single(r.findings(), code).message();
  }

  private static SegmentReport first(AnalysisReport r) {
    return r.playlists().get(0).segments().get(0);
  }

  // ---------------------------------------------------------------- what viewers get

  @Test
  void twoEncodersInStep() throws Exception {
    AnalysisReport r = variants("a.ts", "b.ts");
    assertEquals(List.of(), found(r), describe(r.findings()));
    assertTrue(r.notes().contains("Picture and sound of the checked segments were decoded, too (--content)."), r.notes().toString());
  }

  @Test
  void aQualityThatIsAhead() throws Exception {
    AnalysisReport r = variants("ahead.ts", "a.ts", "b.ts");
    assertEquals(List.of("VARIANT_PICTURE_SHIFTED ahead.ts.m3u8"), found(r), describe(r.findings()));
    assertTrue(message(r, "VARIANT_PICTURE_SHIFTED").contains(" 1.5s earlier than "), describe(r.findings()));
  }

  @Test
  void aQualityThatShowsSomethingElse() throws Exception {
    AnalysisReport r = variants("a.ts", "other.ts", "b.ts");
    assertEquals(List.of("VARIANT_PICTURE_DIFFERS other.ts.m3u8"), found(r), describe(r.findings()));
  }

  @Test
  void aQualityThatIsBlackAndSilent() throws Exception {
    AnalysisReport r = variants("a.ts", "black.ts", "b.ts");
    assertEquals(List.of("PICTURE_BLACK black.ts.m3u8", "SOUND_SILENT black.ts.m3u8", "VARIANT_PICTURE_DIFFERS black.ts.m3u8"), found(r),
        describe(r.findings()));
  }

  @Test
  void aQualityThatIsQuieter() throws Exception {
    AnalysisReport r = variants("a.ts", "quiet.ts");
    assertEquals(List.of("LOUDNESS_DIFFERS quiet.ts.m3u8"), found(r), describe(r.findings()));
    assertTrue(message(r, "LOUDNESS_DIFFERS").startsWith("The sound is 8.0 LU quieter than in "), describe(r.findings()));
  }

  @Test
  void onePlaylist() throws Exception {
    assertEquals(List.of("PICTURE_FROZEN index.m3u8"), found(media("bars.ts")));
    assertEquals(List.of("PICTURE_BLACK index.m3u8", "SOUND_SILENT index.m3u8"), found(media("black.ts")));
    assertEquals(List.of(), found(media("a.ts")));
  }

  @Test
  void brokenData() throws Exception {
    byte[] broken = bytes("a.ts");
    for (int i = broken.length / 3; i < broken.length; i += 3011) {
      if (i % 188 > 30) { // the packets stay whole, what is in them doesn't
        broken[i] ^= (byte) 0xFF;
      }
    }
    Files.write(dir.resolve("broken.ts"), broken);
    AnalysisReport r = media("a.ts", "broken.ts");
    assertEquals(List.of("MEDIA_DAMAGED broken.ts"), found(r), describe(r.findings()));
    assertTrue(message(r, "MEDIA_DAMAGED").startsWith("Parts of the media are broken in 1 of 2 checked segments."), describe(r.findings()));
  }

  /** One quality has a key frame at the start of the segment, the other a second later. Both show the same. */
  @Test
  void keyFramesAtOtherTimes() throws Exception {
    List<String> options = new ArrayList<>(FfmpegSupport.H264);
    options.set(options.indexOf("-g") + 1, "20");
    for (String name : List.of("cut%d.ts", "whole%d.ts")) {
      List<String> all = new ArrayList<>(options);
      all.addAll(List.of("-c:a", "aac", "-t", "7", "-f", "segment", "-segment_times", "3", "-break_non_keyframes", "1", "-segment_format",
          "mpegts"));
      if (name.startsWith("whole")) {
        all.addAll(List.of("-force_key_frames", "3"));
      }
      clip(dir.resolve(name), List.of(FILM.formatted("160x90"), "sine"), all.toArray(String[]::new));
    }
    AnalysisReport r = variants("whole1.ts", "cut1.ts");
    List<SegmentReport> segments = r.playlists().stream().filter(p -> p.segments() != null).flatMap(p -> p.segments().stream()).toList();
    assertEquals(List.of(true, false), segments.stream().map(s -> s.probe().keyFrames().atStart()).toList(), "what this test needs");
    assertEquals(List.of(), found(r), describe(r.findings()));
  }

  // ---------------------------------------------------------------- containers and encryption

  @Test
  void fragmentedMp4() throws Exception {
    MapFetcher net = new MapFetcher().ok(BASE + "index.m3u8", playlist("#EXT-X-MAP:URI=\"init.mp4\"\n", 2, "seg0.m4s"))
        .ok(BASE + "init.mp4", Fixtures.bytes("fmp4/init.mp4"), "video/mp4").ok(BASE + "seg0.m4s", Fixtures.bytes("fmp4/seg0.m4s"), "video/mp4");
    AnalysisReport r = analyze(net, "index.m3u8");
    Content c = first(r).content();
    assertNotNull(c, describe(r.findings()));
    assertEquals(2.0, c.seconds(), 0.13);
    assertEquals(0, c.damage(), c.firstError());
  }

  @Test
  void aes128IsDecodedAfterDecryption() throws Exception {
    byte[] key = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
    cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
    MapFetcher net = new MapFetcher().ok(BASE + "index.m3u8", playlist("#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\",IV=0x" + "0".repeat(32)
        + "\n", SECONDS, "a.ts")).ok(BASE + "a.ts", cipher.doFinal(bytes("a.ts")), "video/mp2t").ok(BASE + "k.bin", key, null);
    AnalysisReport r = analyze(net, "index.m3u8");
    assertEquals(List.of(), found(r), describe(r.findings()));
    SegmentReport s = first(r);
    assertTrue(s.encrypted());
    assertEquals(SECONDS, s.content().seconds(), 0.2);
    assertEquals(0, s.content().damage(), s.content().firstError());
    assertEquals(false, s.content().silent());
  }

  /** MPEG-2 video isn't among the streams that can be encrypted, so nothing says that it is clear. */
  @Test
  void anotherCodecIsDecodedOrReported() throws Exception {
    clip(dir.resolve("mpeg2.ts"), List.of("color=black:size=160x90:rate=25"), "-c:v", "mpeg2video", "-t", "2", "-f", "mpegts");
    AnalysisReport r = media("mpeg2.ts");
    assertEquals("mpeg2video", first(r).probe().streams().get(0).codec());
    assertTrue(first(r).content() != null || found(r).contains("SEGMENT_NOT_DECODED mpeg2.ts"), "the report says that it was decoded: "
        + r.notes() + describe(r.findings()));
  }

  // ---------------------------------------------------------------- segments that are something else

  /** Scripts and playlists with the path of a file on this computer, as a server could send them. */
  @Test
  void anotherFileOnThisComputerIsNotRead() throws Exception {
    Path other = clip(dir.resolve("private.ts"), SECONDS, "smptebars=size=144x80:rate=10", "sine");
    String path = other.toAbsolutePath().toString();
    String list = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\n" + path + "\n#EXT-X-ENDLIST\n";
    String[][] segments = {{"a.m3u8", list}, {"b.ts", list}, {"c.ts", "ffconcat version 1.0\nfile '" + path + "'\n"},
        {"d.mp4", "ffconcat version 1.0\nfile 'file:" + path + "'\n"}, {"e.m3u8", list.replace(path, other.toUri().toString())}};
    MapFetcher net = new MapFetcher().ok(BASE + "index.m3u8", playlist("", SECONDS, Arrays.stream(segments).map(s -> s[0])
        .toArray(String[]::new)));
    for (String[] s : segments) {
      net.ok(BASE + s[0], s[1].getBytes(StandardCharsets.UTF_8), "video/mp2t");
    }
    AnalysisReport r = analyze(net, "index.m3u8");
    assertEquals(segments.length, r.playlists().get(0).segments().size());
    for (SegmentReport s : r.playlists().get(0).segments()) {
      assertNull(s.probe(), s.uri());
      assertNull(s.content(), s.uri());
    }
    String json = new JsonRenderer().render(r);
    assertFalse(json.contains("private.ts") || json.contains("\"probe\"") || json.contains("\"content\""), json);
    assertEquals(List.of(), found(r), describe(r.findings()));
  }

  /** Names in a segment are up to the server. ffmpeg prints them next to what it measures. */
  @Test
  void aNameWithSomethingLikeANumber() throws Exception {
    clip(dir.resolve("named.ts"), SECONDS, FILM.formatted("160x90"), "sine", "-metadata", "service_name=I: 1.2.3 LUFS");
    AnalysisReport r = media("named.ts");
    assertEquals(List.of(), found(r), describe(r.findings()));
    assertNotNull(first(r).content().loudness());
  }

  /** In UTF-8, its second byte is a line break in other encodings. */
  @Test
  void aNameWithANordicLetter() throws Exception {
    clip(dir.resolve("nordic.ts"), SECONDS, FILM.formatted("160x90"), "sine", "-metadata", "service_name=\u00c5[error] name");
    AnalysisReport r = media("nordic.ts");
    assertEquals(List.of(), found(r), describe(r.findings()));
  }
}
