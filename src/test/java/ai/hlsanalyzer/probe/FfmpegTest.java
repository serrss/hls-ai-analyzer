package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.FfmpegSupport.assumeFfmpeg;
import static ai.hlsanalyzer.testutil.FfmpegSupport.clip;
import static ai.hlsanalyzer.testutil.FfmpegSupport.ffmpeg;
import static ai.hlsanalyzer.testutil.Fixtures.parse;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.hlsanalyzer.drm.Protection;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.FfmpegSupport;
import ai.hlsanalyzer.testutil.FfprobeSupport;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Runs ffmpeg, or something that behaves badly in its place. */
@Timeout(60)
class FfmpegTest {

  private static final String DIR = "http://example.com/live/";
  private static final ProbeResult.StreamInfo VIDEO = new ProbeResult.StreamInfo("video", "h264", null, 160, 90, "10/1", null, null);
  private static final ProbeResult.StreamInfo AUDIO = new ProbeResult.StreamInfo("audio", "aac", null, null, null, null, 2, 48000);

  @TempDir
  Path dir;

  private static ProbeResult media(ProbeResult.StreamInfo... streams) {
    return new ProbeResult("mpegts", 4.0, 1.4, List.of(streams), 4.0, null);
  }

  // ---------------------------------------------------------------- the command

  @Test
  void whatIsAskedOfIt() {
    Ffmpeg f = new Ffmpeg("ffmpeg", Duration.ofSeconds(1));
    Path gray = dir.resolve("gray");
    Path jpeg = dir.resolve("jpeg");
    List<String> both = f.command(dir.resolve("a.ts"), true, true, 2, gray, jpeg);
    int input = both.indexOf("-i");
    assertEquals(dir.resolve("a.ts").toString(), both.get(input + 1));
    for (String option : List.of("-protocol_whitelist", "-format_whitelist", "-max_pixels", "-nostdin")) {
      assertTrue(both.indexOf(option) >= 0 && both.indexOf(option) < input, option + " is for the input: " + both);
    }
    assertEquals("file", both.get(both.indexOf("-protocol_whitelist") + 1));
    assertTrue(both.containsAll(List.of("0:v:0", "0:a:0", gray.toString(), jpeg.toString())));
    List<String> sound = f.command(dir.resolve("a.ts"), false, true, 2, gray, jpeg);
    assertFalse(sound.contains("0:v:0") || sound.contains(gray.toString()), sound.toString());
    assertFalse(f.command(dir.resolve("a.ts"), true, false, 2, gray, jpeg).contains("0:a:0"));
  }

  /** A playlist or a script in place of a segment must not lead anywhere. */
  @Test
  void onlyMediaIsOpened() {
    List<String> formats = List.of(Ffprobe.ONLY_MEDIA.get(Ffprobe.ONLY_MEDIA.indexOf("-format_whitelist") + 1).split(","));
    for (String dangerous : List.of("hls", "applehttp", "concat", "dash", "image2", "lavfi", "sdp", "rtsp", "tty", "ffmetadata", "smil")) {
      assertFalse(formats.contains(dangerous), dangerous);
    }
  }

  // ---------------------------------------------------------------- ffmpeg that fails

  @Nested
  class Failures {

    /** The stand-in is a batch file there, which starts a shell with another process id. */
    private static final String KILLING = "killing a batch file doesn't kill the shell that it started";

    /** Notes its process and its arguments, then does what {@code script} says. */
    private Ffmpeg fake(String script, Duration limit) throws Exception {
      Path exe = FakeProgram.write(dir, "ffmpeg", "[ \"$1\" = -version ] && exit 0", "echo $$ > " + FakeProgram.quoted(dir.resolve("pid")),
          "printf '%s\\n' \"$@\" > " + FakeProgram.quoted(dir.resolve("arguments")), script);
      assertTrue(new Ffmpeg(exe.toString(), limit).available()); // macOS checks a new script for a while when it first runs
      return new Ffmpeg(exe.toString(), limit);
    }

    private Ffmpeg fake(String script) throws Exception {
      return fake(script, Duration.ofSeconds(20));
    }

    private Path work() throws Exception {
      return Files.readAllLines(dir.resolve("arguments")).stream().filter(a -> a.endsWith(File.separator + "gray")).map(a -> Path.of(a).getParent())
          .findFirst().orElseThrow();
    }

    private ProcessHandle started() throws Exception {
      Path pid = dir.resolve("pid");
      for (int i = 0; i < 1000 && (!Files.exists(dir.resolve("arguments")) || !Files.readString(dir.resolve("arguments")).contains("/gray\n")); i++) {
        Thread.sleep(10);
      }
      return ProcessHandle.of(Long.parseLong(Files.readString(pid).strip())).orElse(null);
    }

    /** Waits a moment, because a process doesn't end at once. */
    private static boolean gone(ProcessHandle p) throws Exception {
      for (int i = 0; i < 200 && p != null && p.isAlive(); i++) {
        Thread.sleep(10);
      }
      return p == null || !p.isAlive();
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = KILLING)
    void itHangs() throws Exception {
      Ffmpeg f = fake("exec sleep 30", Duration.ofMillis(700));
      long start = System.nanoTime();
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> f.look(dir.resolve("a.ts"), media(VIDEO, AUDIO)));
      assertTrue(e.getMessage().startsWith("ffmpeg timed out after "), e.getMessage());
      assertTrue(System.nanoTime() - start < 10_000_000_000L, "the limit is under a second");
      assertTrue(gone(started()), "ffmpeg still runs");
      assertFalse(Files.exists(work()), "temporary files are left");
    }

    /** A canceled call of the MCP server ends like this. Without the time limit, nothing else would stop ffmpeg. */
    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = KILLING)
    void theAnalysisIsCanceled() throws Exception {
      Ffmpeg f = fake("exec sleep 30");
      AtomicReference<Throwable> thrown = new AtomicReference<>();
      Thread t = new Thread(() -> {
        try {
          f.look(dir.resolve("a.ts"), media(VIDEO));
        } catch (Throwable e) {
          thrown.set(e);
        }
      });
      t.start();
      ProcessHandle p = started();
      try {
        t.interrupt();
        t.join(10_000);
        assertEquals("interrupted", thrown.get().getMessage());
        assertFalse(Files.exists(work()), "temporary files are left");
        assertTrue(gone(p), "ffmpeg still runs");
      } finally {
        if (p != null) {
          p.destroyForcibly();
        }
      }
    }

    @Test
    void itFails() throws Exception {
      Content c = fake("echo '[error] Something is missing' >&2; exit 1").look(dir.resolve("a.ts"), media(VIDEO, AUDIO));
      assertNull(c.frames());
      assertNull(c.black());
      assertNull(c.silent());
      assertNull(c.picture());
      assertEquals("Something is missing", c.firstError());
      assertFalse(c.allBlack() || c.allFrozen());
      assertFalse(Files.exists(work()), "temporary files are left");
    }

    @Test
    void itIsNotThere() {
      Ffmpeg f = new Ffmpeg("/nonexistent/ffmpeg", Duration.ofSeconds(5));
      assertFalse(f.available());
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> f.look(dir.resolve("a.ts"), media(VIDEO)));
      assertTrue(e.getMessage().startsWith("could not run ffmpeg: "), e.getMessage());
    }

    @Test
    void nothingToDecode() throws Exception {
      assertNull(fake("exit 1").look(dir.resolve("a.ts"), media(new ProbeResult.StreamInfo("data", "timed_id3", null, null, null, null,
          null, null))));
      assertFalse(Files.exists(dir.resolve("arguments")), "ffmpeg isn't needed for that");
    }

    private Ffprobe ffprobe() throws Exception {
      Path exe = FakeProgram.write(dir, "ffprobe", "echo '{\"format\":{\"format_name\":\"mpegts\",\"start_time\":\"0\"},"
          + "\"streams\":[{\"index\":0,\"codec_type\":\"video\",\"codec_name\":\"h264\"},{\"index\":1,\"codec_type\":\"audio\","
          + "\"codec_name\":\"aac\"}]}'");
      return new Ffprobe(exe.toString(), Duration.ofSeconds(20));
    }

    /** Checks one segment and returns what it says about decoding it. */
    private SegmentChecker.Result check(MapFetcher net, Playlist p, Ffmpeg f) throws Exception {
      return new SegmentChecker(net, ffprobe(), SegmentChecker.Sample.FIRST, f).check(p, null, 1);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "exit 0 | it got nothing out of it",
        "echo '[error] Something is missing' >&2; exit 1 | Something is missing"})
    void theReportSaysSo(String script, String reason) throws Exception {
      theReportSaysSo(fake(script), reason);
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = KILLING)
    void theReportSaysThatItHangs() throws Exception {
      theReportSaysSo(fake("exec sleep 30", Duration.ofMillis(700)), "ffmpeg timed out after 0s");
    }

    private void theReportSaysSo(Ffmpeg f, String reason) throws Exception {
      SegmentChecker.Result r = check(new MapFetcher().ok(DIR + "a.ts", Fixtures.bytes("media/seg0.ts"), null),
          parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "a.ts"), f);
      Finding not = single(r.findings(), "SEGMENT_NOT_DECODED");
      assertEquals("ffmpeg could not decode this segment (" + reason + "), so picture and sound were not checked.", not.message());
      assertEquals(Severity.INFO, not.severity());
      assertEquals(DIR + "a.ts", not.source());
      assertNull(r.segments().get(0).content());
      assertNotNull(r.segments().get(0).probe(), "what ffprobe said is still there");
      List<String> arguments = Files.readAllLines(dir.resolve("arguments"));
      assertFalse(Files.exists(Path.of(arguments.get(arguments.indexOf("-i") + 1))), "the segment is left");
    }

    // ---------------------------------------------------------------- DRM

    private static final String MAP = "#EXT-X-MAP:URI=\"init.mp4\"";

    private boolean decoded(byte[] init, byte[] media, String key) throws Exception {
      Files.deleteIfExists(dir.resolve("arguments"));
      MapFetcher net = new MapFetcher().ok(DIR + "init.mp4", init, null).ok(DIR + "a.m4s", media, null);
      check(net, parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", key, MAP, "#EXTINF:6,", "a.m4s"), fake("exit 0"));
      return Files.exists(dir.resolve("arguments"));
    }

    /** The decoder would only see noise. */
    @Test
    void nothingIsDecodedWithDrm() throws Exception {
      String key = DrmMedia.widevineKey("SAMPLE-AES", DrmMedia.widevine("cbcs", DrmMedia.KEY_A));
      byte[] sealed = DrmMedia.init(DrmMedia.track(1, "vide", DrmMedia.encryptedVideo("cbcs", DrmMedia.KEY_A), DrmMedia.clearVideo()));
      byte[] clear = DrmMedia.init(DrmMedia.track(1, "vide", DrmMedia.clearVideo()));
      byte[] encrypted = DrmMedia.segment(DrmMedia.traf(1, 1));
      assertFalse(Protection.ofMp4(sealed, encrypted).clear());
      assertFalse(decoded(sealed, encrypted, key));
      assertFalse(decoded(sealed, encrypted, "#EXT-X-KEY:METHOD=NONE"), "the playlist doesn't say so");
      assertTrue(decoded(sealed, DrmMedia.segment(DrmMedia.traf(1, 2)), key), "a clear segment before the encrypted ones");
      assertTrue(decoded(clear, DrmMedia.segment(DrmMedia.traf(1, 0)), "#EXT-X-KEY:METHOD=NONE"));
    }
  }

  // ---------------------------------------------------------------- real media

  @Nested
  class RealMedia {

    private Content look(Path file) throws Exception {
      return ffmpeg().look(file, FfprobeSupport.ffprobe().probe(file));
    }

    @Test
    void pictureAndSound() throws Exception {
      assumeFfmpeg();
      Content c = look(clip(dir.resolve("a.ts"), 2, "testsrc2=size=160x90:rate=10", "sine=frequency=1000"));
      assertEquals(2.0, c.seconds(), 0.13);
      assertEquals(0.0, c.black());
      assertFalse(c.allFrozen());
      assertEquals(false, c.silent());
      assertEquals(-21, c.loudness(), 1.5, "an eighth of the full scale, on two channels");
      assertEquals(-21, c.peak(), 1.5);
      assertEquals(0, c.damage(), c.firstError());
      assertEquals(0xFF, c.picture()[0] & 0xFF);
      assertEquals(0xD8, c.picture()[1] & 0xFF);
      assertTrue(c.picture().length < 40_000, "small enough for a report: " + c.picture().length);
    }

    @Test
    void blackAndSilent() throws Exception {
      assumeFfmpeg();
      Content c = look(clip(dir.resolve("a.ts"), 2, "color=black:size=160x90:rate=10", "anullsrc"));
      assertTrue(c.allBlack());
      assertEquals(true, c.silent());
      assertNull(c.loudness());
    }

    @Test
    void frozenBars() throws Exception {
      assumeFfmpeg();
      Content c = look(clip(dir.resolve("a.ts"), 2, "smptebars=size=640x360:rate=10", "sine"));
      assertTrue(c.allFrozen());
      assertFalse(c.allBlack());
    }

    @Test
    void soundOnly() throws Exception {
      assumeFfmpeg();
      Path aac = clip(dir.resolve("a.aac"), List.of("sine"), "-c:a", "aac", "-t", "2", "-f", "adts");
      Content c = look(aac);
      assertNull(c.frames());
      assertNull(c.black());
      assertNull(c.picture());
      assertEquals(false, c.silent());
      assertNotNull(c.loudness());
      assertEquals(0, c.damage(), c.firstError());
    }

    /** A segment is usually shorter. A crafted one could keep the decoder busy. */
    @Test
    void onlyTheFirstHalfMinute() throws Exception {
      assumeFfmpeg();
      Content c = look(clip(dir.resolve("long.ts"), 40, "color=black:size=64x36:rate=2", "anullsrc"));
      assertEquals(30.0, c.seconds(), 0.5);
    }

    /** It starts between two key frames, so the first second can't be decoded. Players have the segment before. */
    @Test
    void aSegmentThatStartsBetweenKeyFrames() throws Exception {
      assumeFfmpeg();
      List<String> options = new ArrayList<>(FfmpegSupport.H264);
      options.set(options.indexOf("-g") + 1, "20");
      options.addAll(List.of("-c:a", "aac", "-t", "6", "-f", "segment", "-segment_time", "3", "-break_non_keyframes", "1", "-segment_format",
          "mpegts"));
      clip(dir.resolve("cut%d.ts"), List.of("testsrc2=size=160x90:rate=10", "sine"), options.toArray(String[]::new));
      Path second = dir.resolve("cut1.ts");
      assertFalse(FfprobeSupport.ffprobe().probe(second).keyFrames().atStart(), "the clip is not what this test needs");
      Content c = look(second);
      assertEquals(0, c.damage(), c.firstError());
      assertEquals(2.0, c.seconds(), 0.3);
    }

    // -------------------------------------------------------------- something else than media

    /** What ffprobe and ffmpeg say about {@code file} when it names a clip that only they could have opened. */
    private void leadsNowhere(Path file) throws Exception {
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> FfprobeSupport.ffprobe().probe(file));
      assertTrue(e.getMessage().startsWith("ffprobe exited with "), e.getMessage());
      assertNull(FfprobeSupport.ffprobe().firstVideoFrameIsKey(file));
      Content c = ffmpeg().look(file, media(VIDEO, AUDIO));
      assertNull(c.frames());
      assertNull(c.picture());
      assertNull(c.silent());
      assertNull(c.loudness());
    }

    /** So the test fails when the clip could not be opened anyway. */
    private void wouldLeadSomewhere(Path file) throws Exception {
      Process p = new ProcessBuilder("ffprobe", "-v", "error", "-show_entries", "stream=codec_name", "-of", "csv", file.toString())
          .redirectErrorStream(true).start();
      String said = new String(p.getInputStream().readAllBytes());
      assumeTrue(p.waitFor() == 0 && said.contains("h264"), "this ffmpeg doesn't open it: " + said);
    }

    @Test
    void aPlaylistInPlaceOfASegment() throws Exception {
      assumeFfmpeg();
      clip(dir.resolve("private.ts"), 1, "testsrc2=size=160x90:rate=10", "sine");
      Path list = Files.writeString(dir.resolve("a.m3u8"), "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1,\nprivate.ts\n#EXT-X-ENDLIST\n");
      wouldLeadSomewhere(list);
      leadsNowhere(list);
    }

    @Test
    void aScriptInPlaceOfASegment() throws Exception {
      assumeFfmpeg();
      clip(dir.resolve("private.ts"), 1, "testsrc2=size=160x90:rate=10", "sine");
      Path script = Files.writeString(dir.resolve("a.ts"), "ffconcat version 1.0\nfile private.ts\n");
      wouldLeadSomewhere(script);
      leadsNowhere(script);
    }
  }
}
