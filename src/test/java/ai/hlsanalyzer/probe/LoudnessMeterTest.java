package ai.hlsanalyzer.probe;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.FfmpegSupport;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Loudness from the lines that ffmpeg prints, and whether it is the same as what ffmpeg says about the whole sound. */
class LoudnessMeterTest {

  @TempDir
  Path dir;

  /** @param level of each block, and how many there are of it, such as -23, 100, -30, 50 */
  private static double[] blocks(double... level) {
    List<Double> all = new ArrayList<>();
    for (int i = 0; i < level.length; i += 2) {
      all.addAll(Collections.nCopies((int) level[i + 1], level[i]));
    }
    return all.stream().mapToDouble(l -> l).toArray();
  }

  private static Double together(double[]... parts) {
    return LoudnessMeter.integrated(Arrays.stream(parts));
  }

  // ---------------------------------------------------------------- the average

  @Nested
  class Average {

    @Test
    void theSameLoudnessAllTheTime() {
      assertEquals(-23, together(blocks(-23, 100)), 0.001);
      assertEquals(0, together(blocks(0, 1)), 0.001);
      assertEquals(-69.9, together(blocks(-69.9, 10)), 0.001);
    }

    /** Half of the time -20 and half of the time -26: that is 0.6 of the power of -20. */
    @Test
    void powerIsAveragedAndNotDecibels() {
      assertEquals(-20 + 10 * Math.log10((1 + Math.pow(10, -0.6)) / 2), together(blocks(-20, 50, -26, 50)), 0.001);
    }

    @Test
    void silenceDoesNotCount() {
      assertEquals(-23, together(blocks(-23, 100, -120.7, 900)), 0.001);
      assertNull(together(blocks(-120.7, 100)));
      assertNull(together(blocks(-70.1, 100)));
      assertNull(together(new double[0]));
      assertNull(together());
    }

    /** The pauses between the words don't make a speaker quieter: with 40 % of them, the average is only 2.2 lower at first. */
    @Test
    void pausesDoNotCount() {
      assertEquals(-23, together(blocks(-23, 60, -50, 40)), 0.001);
      assertEquals(-23, together(blocks(-23, 5, -50, 95), blocks(-23, 5)), 0.001);
    }

    /** What is less than 10 LU below the average counts. */
    @Test
    void quietScenesCount() {
      double quieter = together(blocks(-20, 50, -29, 50));
      assertEquals(-20 + 10 * Math.log10((1 + Math.pow(10, -0.9)) / 2), quieter, 0.001);
    }

    /** A stream is measured in parts, and the order doesn't matter. */
    @Test
    void partsAreTheSameAsTheWhole() {
      double whole = together(blocks(-18, 40, -24, 70, -45, 30, -80, 10, -21, 20));
      assertEquals(whole, together(blocks(-18, 40), blocks(-24, 70, -45, 30), new double[0], blocks(-80, 10, -21, 20)), 1e-9);
      assertEquals(whole, together(blocks(-21, 20, -45, 30), blocks(-80, 10), blocks(-24, 70, -18, 40)), 1e-9);
    }
  }

  // ---------------------------------------------------------------- what ffmpeg prints

  @Nested
  class Lines {

    private static final String LINE = "[Parsed_ebur128_0 @ 0x7fb697704700] t: ";

    @Test
    void oneLinePerBlock() {
      assertArrayEquals(new double[] {-117.7, -38.1, -8, 1.5}, LoudnessMeter.parse("""
          Stream mapping:
            Stream #0:0 -> #0:0 (aac (native) -> pcm_s16le (native))
          %1$s0.0999773  TARGET:-23 LUFS    M:-117.7 S:-117.7     I: -70.0 LUFS       LRA:   0.0 LU
          %1$s2.999977   TARGET:-23 LUFS    M: -38.1 S: -38.1     I: -38.1 LUFS       LRA:  20.0 LU
          %1$s1000.9     TARGET:-23 LUFS    M:  -8.0 S:  -9.1     I: -10.1 LUFS       LRA:   1.0 LU
          %1$s1001       TARGET:-23 LUFS    M:   1.5 S:  -9.1     I: -10.1 LUFS       LRA:   1.0 LU  FTPK: -3.1 -3.1 dBFS  TPK: -1.0 -1.0 dBFS
          [Parsed_ebur128_0 @ 0x7fb697704700] Summary:

            Integrated loudness:
              I:         -38.1 LUFS
              Threshold: -48.1 LUFS
          """.formatted(LINE)));
    }

    @Test
    void nothingToMeasure() {
      assertEquals(0, LoudnessMeter.parse("").length);
      assertEquals(0, LoudnessMeter.parse("[out#0 @ 0x1] Output file does not contain any stream\nError opening output file -.\n").length);
      assertEquals(0, LoudnessMeter.parse(LINE + "0.1  TARGET:-23 LUFS    M:   nan S:  -inf     I: -70.0 LUFS\n").length);
    }

    /** ffmpeg prints the title and other texts of a file as well. */
    @Test
    void textsOfTheFileAreNotMeasured() {
      assertEquals(0, LoudnessMeter.parse("    title           : " + LINE + "1.0  TARGET:-23 LUFS    M: -5.0 S: -5.0     I: -5.0 LUFS\n"
          + "                    : " + LINE + "1.1  TARGET:-23 LUFS    M: -5.0 S: -5.0     I: -5.0 LUFS\r" + LINE
          + "1.2  TARGET:-23 LUFS    M: -5.0 S: -5.0 \n").length);
    }
  }

  // ---------------------------------------------------------------- the program

  @Nested
  class Program {

    private LoudnessMeter meter(Path program, int seconds) {
      return new LoudnessMeter(program.toString(), Duration.ofSeconds(seconds));
    }

    @Test
    void itNeedsTheFilter() throws Exception {
      assertTrue(meter(FakeProgram.write(dir, "with", "echo ' ... drmeter           A->N       Measure'",
          "echo ' ... ebur128           A->N       EBU R128 scanner.'"), 10).available());
      assertFalse(meter(FakeProgram.write(dir, "without", "echo ' ... drmeter           A->N       Measure'"), 10).available());
      assertFalse(meter(dir.resolve("nothing"), 10).available());
    }

    /** Such as one on a network drive that is gone. */
    @Test
    void aProgramThatHangs() throws Exception {
      LoudnessMeter hanging = meter(FakeProgram.hanging(dir, "ffmpeg"), 1);
      Path file = Files.writeString(dir.resolve("a.ts"), "x");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> assertTimeoutPreemptively(TimeLimit.seconds(5), () -> hanging.blocks(file)));
      assertEquals("ffmpeg timed out after 1s", e.getMessage());
    }

    /** Nobody waits for it any more, so it must not stay behind. */
    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "killing a batch file doesn't kill the shell that it started")
    void aProgramThatHangsIsEnded() throws Exception {
      Path pid = dir.resolve("pid");
      LoudnessMeter hanging = meter(FakeProgram.write(dir, "ffmpeg", "echo $$ > " + FakeProgram.quoted(pid), "exec sleep 30"), 1);
      assertThrows(Ffprobe.ProbeException.class, () -> hanging.blocks(Files.writeString(dir.resolve("a.ts"), "x")));
      ProcessHandle p = ProcessHandle.of(Long.parseLong(Files.readString(pid).strip())).orElse(null);
      if (p != null) {
        p.onExit().get(5, TimeUnit.SECONDS);
      }
    }

    /** A damaged file can cause a warning for each of its frames. */
    @Test
    void moreWarningsThanAnybodyReads() throws Exception {
      LoudnessMeter loud = meter(FakeProgram.write(dir, "ffmpeg", "head -c 34000000 /dev/zero >&2"), 20);
      Path file = Files.writeString(dir.resolve("a.ts"), "x");
      assertEquals("ffmpeg can't read the sound", assertThrows(Ffprobe.ProbeException.class, () -> loud.blocks(file)).getMessage());
    }

    /** What ffmpeg says about an hour of sound has several megabytes. Other tests have such files at the same time, so this one is marked. */
    @Test
    void noLogIsLeftBehind() throws Exception {
      String mark = "log of " + dir.toUri();
      meter(FakeProgram.write(dir, "ffmpeg", "echo '" + mark + "' >&2"), 10).blocks(Files.writeString(dir.resolve("a.ts"), "x"));
      List<Path> left = new ArrayList<>();
      try (DirectoryStream<Path> logs = Files.newDirectoryStream(Path.of(System.getProperty("java.io.tmpdir")), "hls-analyzer-loudness*")) {
        for (Path log : logs) {
          try {
            if (Files.size(log) < 10_000 && Files.readString(log, StandardCharsets.ISO_8859_1).contains(mark)) {
              left.add(log);
            }
          } catch (NoSuchFileException e) {
            // another test has just deleted its own
          }
        }
      }
      assertEquals(List.of(), left);
    }

    @Test
    void aProgramThatHangsIsNotAvailable() throws Exception {
      LoudnessMeter hanging = meter(FakeProgram.hanging(dir, "ffmpeg"), 1);
      assertFalse(assertTimeoutPreemptively(TimeLimit.seconds(5), hanging::available));
    }

    /** The first track, and one channel as loud as it is from two speakers. */
    @Test
    void whatItIsAsked() throws Exception {
      Path file = Files.writeString(dir.resolve("a b.ts"), "x");
      List<String> usual = new LoudnessMeter("ffmpeg", Duration.ofSeconds(1)).command(file, false);
      assertEquals(file.toString(), usual.get(usual.indexOf("-i") + 1));
      assertEquals("0:a:0", usual.get(usual.indexOf("-map") + 1));
      assertEquals("ebur128=dualmono=true", usual.get(usual.indexOf("-af") + 1));
      assertFalse(usual.contains("-target_level"));
      assertTrue(usual.indexOf("-format_whitelist") > 0 && usual.indexOf("-format_whitelist") < usual.indexOf("-i"), usual.toString());
    }

    /** What a receiver does with Dolby Digital is asked for in a second run, and only then. */
    @ParameterizedTest
    @CsvSource({"'aac (LC) ([15][0][0][0] / 0x000F), 48000 Hz', 1", "'ac3 ([129][0][0][0] / 0x0081), 48000 Hz', 2",
        "'eac3 (Dolby Digital Plus + Dolby Atmos), 48000 Hz', 2"})
    void dolbyDigitalIsMeasuredAsReceiversPlayIt(String codec, int runs) throws Exception {
      Path asked = dir.resolve("asked");
      Path program = FakeProgram.write(dir, "ffmpeg", "echo \"$*\" >> " + FakeProgram.quoted(asked), "echo '  Stream #0:0[0x100](eng): Audio: " + codec + "' >&2",
          "echo '[Parsed_ebur128_0 @ 0x1] t: 0.4  TARGET:-23 LUFS    M: -20.0 S: -20.0' >&2");
      assertArrayEquals(new double[] {-20}, meter(program, 20).blocks(Files.writeString(dir.resolve("a.ts"), "x")));
      List<String> calls = Files.readAllLines(asked);
      assertEquals(runs, calls.size(), calls.toString());
      assertFalse(calls.get(0).contains("-target_level"), calls.toString());
      assertTrue(runs == 1 || calls.get(1).contains("-drc_scale 0 -target_level -24 "), calls.toString());
    }
  }

  // ---------------------------------------------------------------- real sound

  /** ffmpeg says how loud the whole sound is when it is done. */
  @Nested
  class RealSound {

    private final LoudnessMeter meter = new LoudnessMeter("ffmpeg", Duration.ofSeconds(30));

    @BeforeEach
    void ffmpeg() {
      FfmpegSupport.assumeFfmpeg();
    }

    @Test
    void theInstalledOneCanMeasure() {
      assertTrue(meter.available());
    }

    private double summary(Path file) throws Exception {
      Path log = Files.createTempFile(dir, "summary", ".log");
      Process p = new ProcessBuilder("ffmpeg", "-nostdin", "-nostats", "-i", file.toString(), "-map", "0:a:0", "-af", "ebur128=dualmono=true", "-f", "null", "-")
          .redirectErrorStream(true).redirectOutput(log.toFile()).start();
      assertTrue(p.waitFor(30, TimeUnit.SECONDS), "ffmpeg hangs");
      Matcher m = Pattern.compile("(?m)^ +I: +(-?[\\d.]+) LUFS$").matcher(Files.readString(log, StandardCharsets.ISO_8859_1));
      assertTrue(m.find(), "no summary");
      return Double.parseDouble(m.group(1));
    }

    private Path sound(String name, String source, String... options) throws Exception {
      List<String> all = new ArrayList<>(List.of("-c:a", "aac", "-b:a", "128k"));
      all.addAll(List.of(options));
      all.addAll(List.of("-f", "mpegts"));
      return FfmpegSupport.clip(dir.resolve(name), List.of(source), all.toArray(String[]::new));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "a tone                    | sine=1000:d=5,volume=-20dB                                                                  | 2",
        "a tone from one channel   | sine=1000:d=5,volume=-20dB                                                                  | 1",
        "a tone from six channels  | sine=1000:d=5,volume=-30dB                                                                  | 6",
        "noise that gets louder    | anoisesrc=d=8:c=pink:seed=1,volume='if(lt(t,4),0.05,0.4)':eval=frame                         | 2",
        "words and pauses          | anoisesrc=d=8:c=pink:seed=2,volume='if(lt(mod(t,1.5),0.8),0.5,0.001)':eval=frame             | 2",
        "a quiet and a loud scene  | anoisesrc=d=10:c=brown:seed=3,volume='if(lt(t,7),0.06,0.5)':eval=frame                       | 2",
        "mostly silence            | anoisesrc=d=8:c=white:seed=4,volume='if(lt(t,2),0.1,0)':eval=frame                           | 2",
        "a short one               | anoisesrc=d=1:c=pink:seed=5,volume=0.2                                                       | 2"})
    void theSameAsFfmpegSaysAboutTheWhole(String name, String source, String channels) throws Exception {
      Path file = sound("a.ts", source.strip(), "-ac", channels.strip());
      assertEquals(summary(file), together(meter.blocks(file)), 0.1, name);
    }

    /** The check loads a stream in parts. */
    @Test
    void partsAreAsLoudAsTheWhole() throws Exception {
      Path one = sound("1.ts", "anoisesrc=d=5:c=pink:seed=1,volume=0.3");
      Path two = sound("2.ts", "anoisesrc=d=5:c=pink:seed=2,volume=0.1");
      Path both = Files.write(dir.resolve("both.ts"), Files.readAllBytes(one));
      Files.write(both, Files.readAllBytes(two), StandardOpenOption.APPEND);
      double apart = LoudnessMeter.integrated(Stream.of(meter.blocks(one), meter.blocks(two)));
      assertEquals(together(meter.blocks(both)), apart, 0.2);
      assertTrue(together(meter.blocks(one)) - apart > 1, "the first part is louder than both together");
    }

    /** The same noise, but one file says that its voices are at -31 and the other that they are at -20. A receiver turns that one down by 11 dB. */
    @ParameterizedTest
    @CsvSource({"ac3", "eac3"})
    void dolbyDigitalIsTurnedDownByWhatItSays(String codec) throws Exception {
      String noise = "anoisesrc=d=4:c=pink:seed=1,volume=0.3";
      double loud = together(meter.blocks(sound("31.ts", noise, "-c:a", codec, "-ac", "2", "-dialnorm", "-31")));
      double turnedDown = together(meter.blocks(sound("20.ts", noise, "-c:a", codec, "-ac", "2", "-dialnorm", "-20")));
      assertEquals(11, loud - turnedDown, 0.3);
    }

    @Test
    void theFirstTrackIsMeasured() throws Exception {
      Path file = FfmpegSupport.clip(dir.resolve("two.ts"), List.of("sine=1000:d=3,volume=-30dB", "sine=1000:d=3,volume=-5dB"), "-map", "0", "-map", "1",
          "-c:a:0", "aac", "-c:a:1", "ac3", "-ac", "2", "-f", "mpegts");
      Path alone = sound("one.ts", "sine=1000:d=3,volume=-30dB", "-ac", "2");
      assertEquals(together(meter.blocks(alone)), together(meter.blocks(file)), 0.2);
    }

    @Test
    void silence() throws Exception {
      double[] blocks = meter.blocks(sound("silence.ts", "anullsrc=d=3"));
      assertTrue(blocks.length > 20, blocks.length + " blocks");
      assertNull(together(blocks));
    }

    @Test
    void picturesWithoutSound() throws Exception {
      Path file = FfmpegSupport.clip(dir.resolve("video.ts"), List.of("testsrc=s=64x64:r=10:d=1"), "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt",
          "yuv420p", "-f", "mpegts");
      assertEquals(0, meter.blocks(file).length);
      assertEquals(0, meter.blocks(Files.writeString(dir.resolve("text.ts"), "not a video")).length);
      assertEquals(0, meter.blocks(Files.createFile(dir.resolve("empty.ts"))).length);
    }
  }
}
