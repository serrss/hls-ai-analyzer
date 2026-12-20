package ai.hlsanalyzer.probe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.validate.Finding;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Cue times, the timestamp map and the encoding of WebVTT segments. */
class WebVttTest {

  private static final String MAP = "X-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n";

  private static byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static WebVtt parse(String s) {
    return WebVtt.parse(bytes(s), null);
  }

  private static List<String> codes(byte[] data, byte[] init) {
    List<Finding> out = new ArrayList<>();
    SegmentChecker.checkWebVtt(data, init, "u", out);
    return out.stream().map(Finding::code).toList();
  }

  @Test
  void cuesAreOnTheMediaTimeline() {
    WebVtt v = parse("WEBVTT\n" + MAP + "\nid\n00:00:01.000 --> 00:00:02.500 line:0\nHi\n\n01:02.000 --> 01:03.250\nyou\n");
    assertEquals(new WebVtt.Cues(2, 11, 73.25), v.cues());
    assertTrue(v.hasHeader() && v.utf8() && v.hasMap());
    assertNull(v.mapProblem());
    assertNull(v.cueProblem());
    assertEquals(new WebVtt.Cues(1, 5, 6),
        parse("WEBVTT\nX-TIMESTAMP-MAP=LOCAL:01:00:00.000,MPEGTS:0\n\n01:00:05.000 --> 01:00:06.000\nHi\n").cues());
    assertEquals(new WebVtt.Cues(1, 1, 2), parse("WEBVTT\n\n00:01.000 --> 00:02.000\nno map\n").cues());
    assertNull(parse("WEBVTT\n" + MAP + "\n").cues(), "no cues");
  }

  @Test
  void lineEndingsAndByteOrderMark() {
    String text = "WEBVTT - title\n" + MAP + "\n00:01.000 --> 00:02.000\nHi\n";
    for (String end : List.of("\r\n", "\r")) {
      assertEquals(new WebVtt.Cues(1, 11, 12), parse("\uFEFF" + text.replace("\n", end)).cues());
    }
    assertFalse(parse("WEBVTTx\n").hasHeader());
  }

  @ParameterizedTest
  @ValueSource(strings = {"X-TIMESTAMP-MAP=MPEGTS:900000", "X-TIMESTAMP-MAP=LOCAL:00:00:00.000", "X-TIMESTAMP-MAP",
      "X-TIMESTAMP-MAP=MPEGTS:-1,LOCAL:00:00:00.000", "X-TIMESTAMP-MAP=MPEGTS:1,LOCAL:0"})
  void unusableMap(String map) {
    WebVtt v = parse("WEBVTT\n" + map + "\n\n00:01.000 --> 00:02.000\nHi\n");
    assertTrue(v.hasMap());
    assertNotNull(v.mapProblem());
    assertNull(v.cues(), "their media time is unknown");
  }

  @Test
  void mapAfterAnEmptyLine() {
    assertEquals(List.of("WEBVTT_TIMESTAMP_MAP_INVALID"), codes(bytes("WEBVTT\n\n" + MAP + "\n00:01.000 --> 00:02.000\nHi\n"), null));
    assertEquals(List.of("WEBVTT_NO_TIMESTAMP_MAP"), codes(bytes("WEBVTT\n\n00:01.000 --> 00:02.000\n" + MAP), null), "the text of a cue");
  }

  @ParameterizedTest
  @ValueSource(strings = {"00:00:01,000 --> 00:00:02,000", "00:03.000 --> 00:02.000", "00:02.000 --> 00:02.000", "1 --> 2",
      "00:01.000 --> 00:61.000", "00:01.000 -->"})
  void cuesThatPlayersLeaveOut(String timing) {
    WebVtt v = parse("WEBVTT\n" + MAP + "\n00:10.000 --> 00:11.000\nfine\n\n" + timing + "\nHi\n\n" + timing + "\nHi\n");
    assertTrue(v.cueProblem().startsWith("The cue in line 7 "), v.cueProblem());
    assertEquals(2, v.wrongCues());
    assertEquals(new WebVtt.Cues(1, 20, 21), v.cues());
  }

  @Test
  void encoding() {
    String text = "WEBVTT\n" + MAP + "\n00:01.000 --> 00:02.000\nd\u00e9j\u00e0 vu\n";
    assertEquals(List.of(), codes(bytes(text), null));
    assertEquals(List.of("WEBVTT_NOT_UTF8"), codes(text.getBytes(StandardCharsets.ISO_8859_1), null));
  }

  @Test
  void headerFromTheInitSection() {
    byte[] cues = bytes("00:01.000 --> 00:02.000\nHi\n");
    assertEquals(List.of(), codes(cues, bytes("WEBVTT\n" + MAP + "\n")));
    assertEquals(new WebVtt.Cues(1, 11, 12), WebVtt.parse(cues, bytes("WEBVTT\n" + MAP + "\n")).cues());
    assertEquals(List.of("WEBVTT_INVALID"), codes(cues, null));
    assertEquals(List.of("WEBVTT_NO_TIMESTAMP_MAP"), codes(bytes("WEBVTT\n\n"), bytes("WEBVTT\n" + MAP)), "its own header counts");
  }
}
