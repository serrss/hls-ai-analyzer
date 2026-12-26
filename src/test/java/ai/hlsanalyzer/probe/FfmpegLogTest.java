package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.Pictures.SILENT;
import static ai.hlsanalyzer.testutil.Pictures.summary;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.TimeLimit;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What is read from the messages of ffmpeg. */
class FfmpegLogTest {

  private static final String INPUT = "[info] Input #0, mpegts, from 'a.ts':\n[info]   Duration: 00:00:04.02, start: 1.400000, bitrate: "
      + "350 kb/s\n[info]   Program 1 \n[info]     Metadata:\n[info]       service_name    : %s\n";

  private static Content sound(String log) {
    return Ffmpeg.content(log, new byte[0], new byte[0], true, false);
  }

  // ---------------------------------------------------------------- loudness

  @Test
  void loudnessAndPeak() {
    Content c = sound(INPUT.formatted("Service01") + summary("-21.8", "-20.7"));
    assertEquals(-21.8, c.loudness());
    assertEquals(-20.7, c.peak());
    assertEquals(false, c.silent());
    assertEquals(0, c.damage());
    assertNull(c.firstError());
    assertEquals(0.4, sound(summary("3.1", "0.4")).peak());
  }

  @Test
  void silence() {
    Content c = sound(SILENT);
    assertEquals(true, c.silent());
    assertNull(c.loudness());
    assertNull(c.peak());
  }

  @ParameterizedTest
  @CsvSource(nullValues = "-", value = {"-70.0, -70.1, true, -, -", "-70.0, -70.0, false, -, -70.0", "-70.0, -30.5, false, -, -30.5",
      "-69.9, -60.0, false, -69.9, -60.0"})
  void nearlySilent(String loudness, String peak, boolean silent, Double loudnessRead, Double peakRead) {
    Content c = sound(summary(loudness, peak));
    assertEquals(silent, c.silent());
    assertEquals(loudnessRead, c.loudness());
    assertEquals(peakRead, c.peak());
  }

  /** The decoder failed, or there is no sound. Then nobody knows whether it is silent. */
  @Test
  void notMeasured() {
    for (Content c : new Content[] {sound(""), sound(INPUT.formatted("Service01")), sound(summary("nan", "nan")),
        Ffmpeg.content(summary("-20.0", "-1.0"), new byte[0], new byte[0], false, false)}) {
      assertNull(c.silent());
      assertNull(c.loudness());
      assertNull(c.peak());
    }
  }

  @Test
  void theLastSummaryCounts() {
    Content c = sound(summary("-70.0", "-inf") + summary("-30.0", "-9.0") + "[info] more\n" + summary("-21.8", "-20.7"));
    assertEquals(-21.8, c.loudness());
    assertEquals(-20.7, c.peak());
    assertTrue(sound(summary("-21.8", "-20.7") + SILENT).silent());
  }

  /** ffmpeg prints the names in the file, too. */
  @Test
  void aNameLikeASummary() {
    Content c = sound(INPUT.formatted("I: -5.0 LUFS Peak: 3.0 dBFS") + summary("-21.8", "-20.7"));
    assertEquals(-21.8, c.loudness());
    assertEquals(-20.7, c.peak());
  }

  @ParameterizedTest
  @ValueSource(strings = {"I: 1.2.3 LUFS", "I: . LUFS", "I: -.. LUFS", "Peak: 1.2.3 dBFS"})
  void aNameWithSomethingLikeANumber(String name) {
    Content c = sound(INPUT.formatted(name) + summary("-21.8", "-20.7"));
    assertEquals(-21.8, c.loudness());
    assertEquals(-20.7, c.peak());
  }

  // ---------------------------------------------------------------- errors

  @Test
  void complaintsWithAndWithoutTheirOrigin() {
    Content c = sound("""
        [h264 @ 0x7fc93c90adc0] [error] corrupted macroblock 9 5 (total_coeff=-1)
        [h264 @ 0x7fc93c90adc0] [info] concealing 50 DC, 50 AC, 50 MV errors in P frame
        [aist#0:1/aac @ 0x7fc93c9081c0] [dec:aac @ 0x7fc93c93dfc0] [error] Error submitting packet to decoder: Invalid data
        [error] without a prefix
        [mpegts @ 0x1] [fatal] the end
        [swscaler @ 0x7fdb68078000] [warning] deprecated pixel format used
        """);
    assertEquals(4, c.damage());
    assertEquals("corrupted macroblock 9 5 (total_coeff=-1)", c.firstError());
    assertEquals("one", sound("[error]  one  \r\n[error] two\r\n").firstError());
  }

  /** Only the level counts, not a word in the text. */
  @Test
  void otherLines() {
    Content c = sound(INPUT.formatted("[error] no error") + "[info] error\nerror while decoding\n[warning] [error] x\n [error] x\n"
        + "    Last message repeated 3 times\n[error]\n");
    assertEquals(0, c.damage(), c.firstError());
  }

  /** The decoder has the segment before in a player, and what these messages miss is in there. */
  @ParameterizedTest
  @ValueSource(strings = {"non-existing PPS 0 referenced", "non-existing SPS 1 referenced in buffering period", "PPS id out of range: 0",
      "decode_slice_header error", "no frame!", "co located POCs unavailable", "reference picture missing during reorder",
      "Missing reference picture, default is 65530", "Could not find ref with POC 12", "Error constructing the frame RPS.",
      "mmco: unref short failure", "number of reference frames (0+4) exceeds max (3; probably corrupt input), discarding one",
      "illegal short term buffer state detected", "First slice in a frame missing."})
  void whatIsInAnEarlierSegment(String message) {
    assertEquals(0, sound("[h264 @ 0x1] [error] " + message + "\n").damage());
    Content c = sound("[h264 @ 0x1] [error] " + message + "\n[h264 @ 0x1] [error] error while decoding MB 9 5\n");
    assertEquals(1, c.damage());
    assertEquals("error while decoding MB 9 5", c.firstError());
  }

  /** Until the first key frame, the decoder complains about everything. */
  @Test
  void aSegmentThatStartsBetweenKeyFrames() {
    String log = "[h264 @ 0x1] [error] error while decoding MB 9 5\n";
    assertEquals(1, Ffmpeg.content(log, new byte[0], new byte[0], true, false).damage());
    Content cut = Ffmpeg.content(log + summary(-20), new byte[0], new byte[0], true, true);
    assertEquals(0, cut.damage());
    assertNull(cut.firstError());
    assertEquals(-20.0, cut.loudness());
  }

  // ---------------------------------------------------------------- odd input

  @Test
  void aHugeLog() {
    String one = "[h264 @ 0x7fc93c90adc0] [error] error while decoding MB 9 5\n";
    Content c = assertTimeoutPreemptively(TimeLimit.seconds(10), () -> sound(one.repeat(150_000) + summary(-20)));
    assertEquals(150_000, c.damage());
    assertEquals(-20.0, c.loudness());
  }

  /** Names can be long, and ffmpeg prints them after its own prefix. */
  @Test
  void hugeNames() {
    for (String part : new String[] {"[a @ ", " @ ", "I: ", "1", "I: 1", "[", "]", " ", "\0", "Peak: -", "\r"}) {
      Content c = assertTimeoutPreemptively(TimeLimit.seconds(10), () -> sound(INPUT.formatted(part.repeat(100_000)) + summary(-20)),
          part);
      assertEquals(-20.0, c.loudness(), part);
      assertFalse(c.silent(), part);
    }
  }

  /** Lines that start like a message and never become one. */
  @Test
  void hugeLinesOfTheirOwn() {
    for (String part : new String[] {"[a @ ", "[a @ b] ", "[ @ @ ] ", "[", "[a @ b] [c", "@", "[]"}) {
      Content c = assertTimeoutPreemptively(TimeLimit.seconds(5), () -> sound(part.repeat(200_000) + "\n" + summary(-20)), part);
      assertEquals(-20.0, c.loudness(), part);
      assertEquals(0, c.damage(), part);
    }
  }

  @Test
  void whoSaysIt() {
    for (String who : new String[] {"", "[h264 @ 0x7fc93c90adc0] ", "[vist#0:0/h264 @ 0x600] [dec:h264 @ 0x601] ", "[in#0/mpegts @ 0x1] "}) {
      assertEquals(1, sound(who + "[error] broken\n" + summary(-20)).damage(), who);
      assertEquals(0, sound(who + "[warning] [error] fine\n" + summary(-20)).damage(), who);
    }
  }
}
