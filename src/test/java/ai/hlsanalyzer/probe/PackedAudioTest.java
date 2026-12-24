package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.AudioFrames.OWNER;
import static ai.hlsanalyzer.testutil.AudioFrames.adts;
import static ai.hlsanalyzer.testutil.AudioFrames.frame;
import static ai.hlsanalyzer.testutil.AudioFrames.priv;
import static ai.hlsanalyzer.testutil.AudioFrames.tag;
import static ai.hlsanalyzer.testutil.AudioFrames.time;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;
import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Audio without a container: the tag with its time, and the frames behind it. */
class PackedAudioTest {

  private static void clean(byte[]... parts) {
    List<Finding> found = PackedAudio.check(join(parts), "s");
    assertEquals(List.of(), codes(found), describe(found));
  }

  private static void only(Severity severity, String code, String says, byte[]... parts) {
    List<Finding> found = PackedAudio.check(join(parts), "s");
    assertEquals(List.of(code), codes(found), describe(found));
    assertEquals(severity, found.get(0).severity());
    assertEquals("RFC 8216 §3.4", found.get(0).reference());
    assertTrue(found.get(0).message().contains(says), found.get(0).message());
  }

  @Test
  void whatItLooksLike() {
    for (byte[] b : List.of(adts(1), time(0), hex("FFFB9064 000000000000"), hex("0B77 0000 0000 0000 0000"), Fixtures.bytes("media/packed-audio.aac"))) {
      assertTrue(PackedAudio.looksLike(b));
    }
    for (byte[] b : List.of(new byte[0], new byte[20], hex("FFF1"), Fixtures.bytes("media/seg0.ts"), DrmMedia.ascii("ID4 and more"), DrmMedia.ascii("WEBVTT\n\n\n\n"))) {
      assertFalse(PackedAudio.looksLike(b));
    }
  }

  @Test
  void valid() {
    clean(time(900_000), adts(5));
    clean(time((1L << 33) - 1), adts(1));
    clean(time(0), hex("FFFB9064"), new byte[400]); // MP3
    clean(time(0), hex("0B77"), new byte[400]); // AC-3
  }

  @Test
  void withoutATime() {
    only(Severity.WARNING, "AUDIO_TIMESTAMP_MISSING", OWNER, adts(3));
    only(Severity.WARNING, "AUDIO_TIMESTAMP_MISSING", OWNER, Fixtures.bytes("media/packed-audio.aac"));
    only(Severity.WARNING, "AUDIO_TIMESTAMP_MISSING", OWNER, tag(4, 0, frame(4, "TIT2", hex("03 41"))), adts(3));
    only(Severity.WARNING, "AUDIO_TIMESTAMP_MISSING", OWNER, tag(4, 0, priv(4, "com.example.other", new byte[8])), adts(3));
  }

  /** The tag may have other frames, zeros at its end, or be followed by a second one. */
  @Test
  void otherPlacesForTheTime() {
    byte[] title = frame(4, "TIT2", hex("03 41"));
    byte[] stamp = priv(4, OWNER, new byte[8]);
    clean(tag(4, 0, title, stamp, new byte[50]), adts(2));
    clean(tag(4, 0, title), tag(4, 0, stamp), adts(2));
    clean(tag(4, 0x10, stamp), DrmMedia.ascii("3DI"), new byte[7], adts(2)); // with a footer
  }

  @Test
  void otherVersionsOfTheTag() {
    byte[] large = frame(3, "TXXX", new byte[200]); // where 2.3 and 2.4 write the length differently
    clean(tag(3, 0, large, priv(3, OWNER, new byte[8])), adts(2));
    clean(tag(3, 0x40, u32(6), new byte[6], priv(3, OWNER, new byte[8])), adts(2));
    clean(tag(4, 0x40, hex("00000006 0100"), priv(4, OWNER, new byte[8])), adts(2));
  }

  @Test
  void invalidTimes() {
    only(Severity.ERROR, "AUDIO_TIMESTAMP_INVALID", "more than 33 bits", time(1L << 33), adts(2));
    only(Severity.ERROR, "AUDIO_TIMESTAMP_INVALID", "more than 33 bits", time(-1), adts(2));
    only(Severity.ERROR, "AUDIO_TIMESTAMP_INVALID", "has 4 bytes instead of 8", tag(4, 0, priv(4, OWNER, new byte[4])), adts(2));
  }

  @Test
  void framesThatDoNotFollowEachOther() {
    byte[] frames = adts(3);
    only(Severity.WARNING, "AUDIO_FRAMES_BROKEN", "ends in the middle of a frame", time(0), Arrays.copyOf(frames, 250));
    only(Severity.WARNING, "AUDIO_FRAMES_BROKEN", "ends in the middle of a frame", time(0), frames, hex("FFF1"));
    only(Severity.WARNING, "AUDIO_FRAMES_BROKEN", "isn't an AAC frame", time(0), frames, new byte[20], frames);
    clean(time(0), frames, tag(4, 0, frame(4, "TIT2", hex("03 41"))), frames); // metadata between them
  }

  /** The size of an extended header can be anything. */
  @ParameterizedTest
  @ValueSource(ints = {0, 6, 0x7FFFFFFF, 0x7FFFFFF0, 0x7FFFFFEC, 0x7FFFFFE8, -1, Integer.MIN_VALUE})
  void madeUpSizes(int size) {
    PackedAudio.check(join(tag(3, 0x40, u32(size), new byte[40]), adts(1)), "s");
    PackedAudio.check(join(tag(3, 0, DrmMedia.ascii("PRIV"), u32(size), new byte[40]), adts(1)), "s");
    PackedAudio.check(join(DrmMedia.ascii("ID3"), hex("04 00 40 7F7F7F7F"), u32(size), new byte[20]), "s");
  }
}
