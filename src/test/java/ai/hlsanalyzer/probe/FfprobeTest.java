package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.FfprobeSupport.assumeFfprobe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.FfprobeSupport;
import ai.hlsanalyzer.testutil.Fixtures;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class FfprobeTest {

  @Nested
  class Parse {

    @Test
    void parsesFormatAndStreams() throws Exception {
      ProbeResult r = Ffprobe.parse("""
          {"streams":[
            {"codec_type":"video","codec_name":"h264","profile":"High","width":1280,"height":720,
             "avg_frame_rate":"25/1"},
            {"codec_type":"audio","codec_name":"aac","profile":"LC","channels":2,"sample_rate":"48000"}],
           "format":{"format_name":"mpegts","duration":"6.006000","start_time":"1.400000"}}""");
      assertEquals("mpegts", r.formatName());
      assertEquals(6.006, r.duration(), 1e-9);
      assertEquals(1.4, r.startTime(), 1e-9);
      assertEquals(2, r.streams().size());
      ProbeResult.StreamInfo v = r.ofType("video").get(0);
      assertEquals(new ProbeResult.StreamInfo("video", "h264", "High", 1280, 720, "25/1", null, null), v);
      ProbeResult.StreamInfo a = r.ofType("audio").get(0);
      assertEquals(2, a.channels());
      assertEquals(48000, a.sampleRate(), "numeric strings are accepted");
      assertTrue(r.ofType("subtitle").isEmpty());
    }

    @Test
    void missingOrUnreadableFieldsAreNull() throws Exception {
      ProbeResult r = Ffprobe.parse("""
          {"streams":[{"codec_type":"video","width":"wide","height":null}],
           "format":{"duration":"N/A"}}""");
      assertNull(r.formatName());
      assertNull(r.duration());
      assertNull(r.startTime());
      ProbeResult.StreamInfo s = r.streams().get(0);
      assertNull(s.codec());
      assertNull(s.width());
      assertNull(s.height());
    }

    @Test
    void emptyObject() throws Exception {
      ProbeResult r = Ffprobe.parse("{}");
      assertTrue(r.streams().isEmpty());
      assertNull(r.duration());
    }

    @Test
    void invalidJsonThrows() {
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> Ffprobe.parse("{not json"));
      assertTrue(e.getMessage().startsWith("unreadable ffprobe output"), e.getMessage());
    }
  }

  /** Fake ffprobe executables (POSIX shell scripts) for the process-handling paths. */
  @Nested
  @DisabledOnOs(OS.WINDOWS)
  class FakeExecutable {

    @TempDir
    Path dir;

    private Path script(String name, String body) throws Exception {
      Path p = dir.resolve(name);
      Files.writeString(p, "#!/bin/sh\n" + body + "\n");
      assertTrue(p.toFile().setExecutable(true));
      return p;
    }

    private Path media() throws Exception {
      return Files.write(dir.resolve("seg.ts"), new byte[] {0x47});
    }

    @Test
    void probeRunsTheExecutableWithJsonArgumentsAndParsesItsOutput() throws Exception {
      Path args = dir.resolve("args.txt");
      Path exe = script("ffprobe-ok", "printf '%s\\n' \"$@\" > '" + args + "'\n"
          + "echo '{\"format\":{\"format_name\":\"mpegts\",\"duration\":\"2.0\"},\"streams\":[]}'");
      Path file = media();
      ProbeResult r = new Ffprobe(exe.toString(), Duration.ofSeconds(10)).probe(file);
      assertEquals("mpegts", r.formatName());
      assertEquals(2.0, r.duration());
      List<String> passed = Files.readAllLines(args);
      assertTrue(passed.containsAll(List.of("-v", "error", "-show_format", "-show_streams", "-print_format", "json")),
          passed.toString());
      assertEquals(file.toAbsolutePath().toString(), passed.get(passed.size() - 1));
    }

    @Test
    void nonZeroExitReportsFirstStderrLine() throws Exception {
      Path exe = script("ffprobe-fail", "echo 'boom: invalid data' >&2\necho 'second line' >&2\nexit 3");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofSeconds(10)).probe(media()));
      assertEquals("ffprobe exited with 3: boom: invalid data", e.getMessage());
    }

    @Test
    void nonZeroExitWithoutStderr() throws Exception {
      Path exe = script("ffprobe-quiet-fail", "exit 1");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofSeconds(10)).probe(media()));
      assertEquals("ffprobe exited with 1", e.getMessage());
    }

    @Test
    void timeoutKillsTheProcess() throws Exception {
      Path exe = script("ffprobe-hang", "exec sleep 30");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofMillis(300)).probe(media()));
      assertTrue(e.getMessage().startsWith("ffprobe timed out"), e.getMessage());
    }

    @Test
    void unreadableOutput() throws Exception {
      Path exe = script("ffprobe-garbage", "echo 'not json'");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofSeconds(10)).probe(media()));
      assertTrue(e.getMessage().startsWith("unreadable ffprobe output"), e.getMessage());
    }

    @Test
    void available() throws Exception {
      assertTrue(new Ffprobe(script("ok", "exit 0").toString(), Duration.ofSeconds(5)).available());
      assertFalse(new Ffprobe(script("bad", "exit 1").toString(), Duration.ofSeconds(5)).available());
    }

    @Test
    void firstVideoFrameIsKeyFromFrameJson() throws Exception {
      Path file = media();
      assertEquals(Boolean.TRUE, frames("{\"frames\":[{\"key_frame\":1,\"pict_type\":\"I\"}]}").firstVideoFrameIsKey(file));
      assertEquals(Boolean.FALSE, frames("{\"frames\":[{\"key_frame\":0,\"pict_type\":\"P\"}]}").firstVideoFrameIsKey(file));
      assertEquals(Boolean.FALSE, frames("{\"frames\":[]}").firstVideoFrameIsKey(file), "nothing decodes alone");
      assertEquals(Boolean.FALSE, frames("{}").firstVideoFrameIsKey(file));
      assertNull(frames("{\"frames\":[{\"pict_type\":\"I\"}]}").firstVideoFrameIsKey(file));
      assertNull(new Ffprobe(script("kf-fail", "exit 1").toString(), Duration.ofSeconds(5)).firstVideoFrameIsKey(file),
          "ffprobe failure is unknown, not 'no key frame'");
    }

    @Test
    void firstVideoFrameIsKeyTimesOut() throws Exception {
      Path exe = script("kf-hang", "exec sleep 30");
      assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofMillis(300)).firstVideoFrameIsKey(media()));
    }

    private Ffprobe frames(String json) throws Exception {
      Path exe = script("kf-" + Integer.toHexString(json.hashCode()), "echo '" + json + "'");
      return new Ffprobe(exe.toString(), Duration.ofSeconds(5));
    }
  }

  @Nested
  class MissingExecutable {

    private final Ffprobe missing = new Ffprobe("/nonexistent/dir/ffprobe-missing", Duration.ofSeconds(5));

    @Test
    void notAvailable() {
      assertFalse(missing.available());
    }

    @Test
    void probeThrows(@TempDir Path dir) throws Exception {
      Path f = Files.write(dir.resolve("a.ts"), new byte[] {1});
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> missing.probe(f));
      assertTrue(e.getMessage().startsWith("could not run ffprobe"), e.getMessage());
      assertThrows(Ffprobe.ProbeException.class, () -> missing.firstVideoFrameIsKey(f));
    }
  }

  /** Real ffprobe on the synthetic fixtures; skipped when ffprobe is not on PATH. */
  @Nested
  class RealFfprobe {

    @Test
    void probesTheTsFixture() throws Exception {
      assumeFfprobe();
      ProbeResult r = FfprobeSupport.ffprobe().probe(Fixtures.path("media/seg0.ts"));
      assertEquals("mpegts", r.formatName());
      assertEquals(2.0, r.duration(), 0.1);
      ProbeResult.StreamInfo v = r.ofType("video").get(0);
      assertEquals("h264", v.codec());
      assertEquals(160, v.width());
      assertEquals(90, v.height());
      assertEquals("aac", r.ofType("audio").get(0).codec());
    }

    @Test
    void rejectsGarbage(@TempDir Path dir) throws Exception {
      assumeFfprobe();
      Path f = Files.writeString(dir.resolve("garbage.mp4"), "hello, not media");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> FfprobeSupport.ffprobe().probe(f));
      assertTrue(e.getMessage().startsWith("ffprobe exited with"), e.getMessage());
      assertNull(FfprobeSupport.ffprobe().firstVideoFrameIsKey(f));
    }

    @Test
    void keyFrameDetection() throws Exception {
      assumeFfprobe();
      assertEquals(Boolean.TRUE, FfprobeSupport.ffprobe().firstVideoFrameIsKey(Fixtures.path("media/seg0.ts")));
      assertEquals(Boolean.FALSE, FfprobeSupport.ffprobe().firstVideoFrameIsKey(Fixtures.path("media/nokey.ts")));
    }

    @Test
    void available() {
      assumeFfprobe();
      assertTrue(FfprobeSupport.ffprobe().available());
    }
  }
}
