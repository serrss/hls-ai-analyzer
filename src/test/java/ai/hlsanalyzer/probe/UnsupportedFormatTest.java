package ai.hlsanalyzer.probe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What PROBE_FAILED says when FFmpeg recognizes a format that HLS doesn't have. */
class UnsupportedFormatTest {

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"mpeg|an MPEG program stream", "flv|FLV", "avi|AVI", "ogg|Ogg", "wav|WAV", "matroska,webm|\"matroska,webm\""})
  void theFormatIsNamed(String name, String shown) {
    String message = SegmentChecker.unsupported("ffprobe failed: [" + name + " @ 0x7f8a1c004b80] Format not on whitelist 'mpegts,mov,aac'");
    assertTrue(message.startsWith("The segment looks like " + shown + " to FFmpeg. HLS has MPEG-TS"), message);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "Invalid data found when processing input", "Format not on whitelist", "[ @ 0x1] Format not on whitelist",
      "[mpeg @ 0x1] Packet corrupt", "[mpeg @ 0x1 Format not on whitelist"})
  void otherMessagesStayAsTheyAre(String error) {
    assertEquals("ffprobe could not read the segment: " + error + ".", SegmentChecker.unsupported(error));
  }

  @Test
  void aLongMessage() {
    String error = "[mpeg @ ".repeat(20_000);
    assertTrue(SegmentChecker.unsupported(error).startsWith("ffprobe could not read the segment"));
  }
}
