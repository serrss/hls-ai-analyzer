package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.AppleStream.BASE;
import static ai.hlsanalyzer.testutil.AppleStream.options;
import static ai.hlsanalyzer.testutil.AppleStream.problems;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.AppleStream;
import ai.hlsanalyzer.testutil.FfprobeSupport;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Key frames, audio tracks and channels, measured in real segments that ffmpeg makes for this test. */
class AppleSegmentsTest {

  @TempDir
  static Path dir;

  @BeforeAll
  static void makeSegments() throws Exception {
    FfprobeSupport.assumeFfprobe();
    video("every2.ts", 20, "-t", "6", "-f", "mpegts");
    video("every4.ts", 40, "-t", "6", "-f", "mpegts");
    // Cut every 3 s although there is a key frame only every 4 s: the second segment starts in between.
    video("cut%d.ts", 40, "-t", "6", "-f", "segment", "-segment_time", "3", "-break_non_keyframes", "1", "-segment_format", "mpegts");
    String[] tone = {"-f", "lavfi", "-i", "sine=frequency=440"};
    video("stereo.ts", 20, tone, "-ac", "2", "-c:a", "aac", "-t", "6", "-f", "mpegts");
    video("two-tracks.ts", 20, tone, "-map", "0", "-map", "1", "-map", "1", "-ac", "2", "-c:a", "aac", "-t", "6", "-f", "mpegts");
    video("surround.ts", 20, tone, "-ac", "6", "-c:a", "aac", "-t", "6", "-f", "mpegts");
    ffmpeg("surround.aac", tone, "-ac", "6", "-c:a", "aac", "-t", "6", "-f", "adts");
  }

  private static void video(String name, int framesPerKey, String... options) throws Exception {
    video(name, framesPerKey, new String[0], options);
  }

  private static void video(String name, int framesPerKey, String[] input, String... options) throws Exception {
    List<String> all = new ArrayList<>(List.of("-f", "lavfi", "-i", "testsrc=size=160x90:rate=10"));
    all.addAll(List.of(input));
    all.addAll(List.of("-c:v", "libx264", "-bf", "0", "-g", "" + framesPerKey, "-keyint_min", "" + framesPerKey, "-sc_threshold", "0"));
    ffmpeg(name, all.toArray(String[]::new), options);
  }

  private static void ffmpeg(String name, String[] input, String... options) throws Exception {
    List<String> command = new ArrayList<>(List.of("ffmpeg", "-v", "error", "-nostdin", "-y"));
    command.addAll(List.of(input));
    command.addAll(List.of(options));
    command.add(dir.resolve(name).toString());
    Path log = dir.resolve("ffmpeg.log");
    Process p;
    try {
      p = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    } catch (IOException e) {
      assumeTrue(false, "ffmpeg is not on PATH");
      return;
    }
    try {
      assertTrue(p.waitFor(60, TimeUnit.SECONDS), "ffmpeg hangs");
    } finally {
      p.destroyForcibly();
    }
    assumeTrue(p.exitValue() == 0, "ffmpeg can't make " + name + ": " + Files.readString(log));
  }

  private static AnalysisReport analyze(String segment, double seconds) throws Exception {
    MapFetcher net = new MapFetcher().ok(BASE + "index.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:" + seconds + ",\n"
        + segment + "\n#EXT-X-ENDLIST\n").ok(BASE + segment, Files.readAllBytes(dir.resolve(segment)), "video/mp2t");
    return new Analyzer(net, new SegmentChecker(net, FfprobeSupport.ffprobe()), options(1), null).analyze(URI.create(BASE + "index.m3u8"));
  }

  private static ProbeResult.KeyFrames keyFrames(AnalysisReport r) {
    return r.playlists().get(0).segments().get(0).probe().keyFrames();
  }

  @ParameterizedTest
  @CsvSource({"every2.ts, 6, ''", "every4.ts, 6, WARNING APPLE_KEY_FRAMES_RARE", "cut0.ts, 3, WARNING APPLE_KEY_FRAMES_RARE",
      "cut1.ts, 3, ERROR APPLE_SEGMENT_START", "stereo.ts, 6, ''", "two-tracks.ts, 6, ERROR APPLE_AUDIO_TRACKS",
      "surround.ts, 6, ERROR APPLE_SURROUND_WITH_VIDEO", "surround.aac, 6, ''"})
  void segments(String name, double seconds, String expected) throws Exception {
    assertEquals(expected == null || expected.isEmpty() ? List.of() : List.of(expected), problems(analyze(name, seconds).findings()));
  }

  @Test
  void whatIsMeasured() throws Exception {
    assertEquals(new ProbeResult.KeyFrames(true, 2.0), rounded(keyFrames(analyze("every2.ts", 6))));
    assertEquals(new ProbeResult.KeyFrames(true, 4.0), rounded(keyFrames(analyze("every4.ts", 6))));
    assertEquals(new ProbeResult.KeyFrames(false, 2.0), rounded(keyFrames(analyze("cut1.ts", 3))), "one second, the key frame, two seconds");
    assertEquals(null, keyFrames(analyze("surround.aac", 6)));
  }

  private static ProbeResult.KeyFrames rounded(ProbeResult.KeyFrames k) {
    return new ProbeResult.KeyFrames(k.atStart(), Math.round(k.longestGap() * 10) / 10.0);
  }

  /** The tag would be a lie for a stream whose segments start anywhere, so it isn't asked for. */
  @Test
  void independentSegmentsAreOnlyAskedForWhenTheyAre() throws Exception {
    AppleStream s = new AppleStream().change("master.m3u8", "#EXT-X-INDEPENDENT-SEGMENTS\n", "");
    for (String segment : List.of("every2.ts", "cut1.ts")) {
      byte[] media = Files.readAllBytes(dir.resolve(segment));
      MapFetcher net = s.net().respond(BASE + "main.ts", c -> new ai.hlsanalyzer.fetch.Response(c.uri(), c.uri(), 206, media, "video/mp2t", 1, false));
      List<Finding> f = new Analyzer(net, new SegmentChecker(net, FfprobeSupport.ffprobe()), options(1), null)
          .analyze(URI.create(BASE + "master.m3u8")).findings();
      assertEquals(segment.equals("every2.ts"), problems(f).contains("ERROR APPLE_INDEPENDENT_SEGMENTS_MISSING"), segment);
      assertEquals(segment.equals("cut1.ts"), problems(f).contains("ERROR APPLE_SEGMENT_START"), segment);
    }
  }
}
