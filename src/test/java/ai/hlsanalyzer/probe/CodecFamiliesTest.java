package ai.hlsanalyzer.probe;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CodecFamiliesTest {

  @Test
  void knownIsCaseInsensitiveAndNullSafe() {
    assertTrue(CodecFamilies.known("h264"));
    assertTrue(CodecFamilies.known("H264"));
    assertTrue(CodecFamilies.known("eac3"));
    assertFalse(CodecFamilies.known("mpeg2video"));
    assertFalse(CodecFamilies.known(null));
  }

  @ParameterizedTest(name = "{0} is declared by {1}")
  @CsvSource(delimiter = '|', value = {
      "h264 | avc1.64001f",
      "h264 | AVC3.640028",
      "hevc | hvc1.1.6.L93.B0",
      "hevc | hev1.2.4.L120.B0",
      "hevc | dvh1.05.06",
      "av1  | av01.0.04M.08",
      "vp9  | vp09.00.10.08",
      "vp8  | vp08",
      "aac  | mp4a.40.2",
      "aac  | mp4a.40.5",
      "aac  | mp4a.40.29",
      "mp3  | mp4a.40.34",
      "mp3  | mp4a.6B",
      "ac3  | ac-3",
      "eac3 | ec-3",
      "opus | Opus"})
  void declared(String ffprobe, String codecs) {
    assertTrue(CodecFamilies.declared(ffprobe, List.of("other.1", codecs)));
  }

  @ParameterizedTest(name = "{0} is not declared by {1}")
  @CsvSource(delimiter = '|', value = {
      "h264 | hvc1.1.6.L93.B0",
      "hevc | avc1.64001f",
      "h264 | avc",
      "aac  | mp4a.40.34",
      "mp3  | mp4a.40.2",
      "ac3  | ec-3",
      "eac3 | ac-3",
      "opus | mp4a.40.2"})
  void notDeclared(String ffprobe, String codecs) {
    assertFalse(CodecFamilies.declared(ffprobe, List.of(codecs)));
  }

  @Test
  void unknownCodecsNeverComplain() {
    assertTrue(CodecFamilies.declared("mpeg2video", List.of("avc1.64001f")));
    assertTrue(CodecFamilies.declared("truehd", List.of()));
  }
}
