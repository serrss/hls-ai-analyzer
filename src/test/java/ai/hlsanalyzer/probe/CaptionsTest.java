package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.CaptionMedia.POP_ON;
import static ai.hlsanalyzer.testutil.CaptionMedia.TEXT_MODE;
import static ai.hlsanalyzer.testutil.CaptionMedia.analog;
import static ai.hlsanalyzer.testutil.CaptionMedia.analogText;
import static ai.hlsanalyzer.testutil.CaptionMedia.command;
import static ai.hlsanalyzer.testutil.CaptionMedia.digital;
import static ai.hlsanalyzer.testutil.CaptionMedia.inOrder;
import static ai.hlsanalyzer.testutil.CaptionMedia.picture;
import static ai.hlsanalyzer.testutil.CaptionMedia.plain;
import static ai.hlsanalyzer.testutil.CaptionMedia.silence;
import static ai.hlsanalyzer.testutil.CaptionMedia.track;
import static ai.hlsanalyzer.testutil.CaptionMedia.ts;
import static ai.hlsanalyzer.testutil.DrmMedia.ascii;
import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import ai.hlsanalyzer.testutil.CaptionMedia;
import ai.hlsanalyzer.testutil.CaptionMedia.Sample;
import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Closed captions in pictures and in tracks of their own. */
class CaptionsTest {

  private static final byte[] VIDEO = DrmMedia.init(track(1, "vide", "avc1"));

  private static Captions found(String... channels) {
    return new Captions(true, List.of(channels));
  }

  private static Captions mp4(Sample... pictures) {
    return Captions.ofMp4(VIDEO, CaptionMedia.segment(pictures));
  }

  private static Captions one(byte[]... captions) {
    return Captions.ofTs(ts(false, picture(false, captions)));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void bothCodecsInBothContainers(boolean hevc) {
    byte[][] pictures = {picture(hevc, command(1, POP_ON)), plain(hevc), picture(hevc, analog(1, 'H', 'I'))};
    assertEquals(found("CC1"), Captions.ofTs(ts(hevc, pictures)));
    assertEquals(found("CC1"), mp4(inOrder(pictures)));
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4})
  void theFourAnalogChannels(int channel) {
    assertEquals(found("CC" + channel), one(analogText(channel)));
  }

  @Test
  void theParityBitDoesntMatter() {
    assertEquals(found("CC1"), one(analog(1, 0x94, 0x20), analog(1, 0xC8, 0x49)));
  }

  @Test
  void digitalServices() {
    assertEquals(found("SERVICE1"), one(digital(1, ascii("HI"))));
    assertEquals(found("SERVICE6"), one(digital(6, ascii("HI"))));
    assertEquals(found("SERVICE12"), one(digital(12, ascii("HI"))));
    assertEquals(found("CC1", "CC3", "SERVICE1"), one(analogText(1), analogText(3), digital(1, ascii("HI"))));
  }

  @Test
  void digitalCommandsAreNoText() {
    // Define a window, whose parameters look like letters, set the pen and clear the window.
    assertEquals(found(), one(digital(1, hex("98 41 42 43 44 45 46 90 41 42 91 41 42 43 97 41 42 43 44 88 41 0C"))));
    assertEquals(found("SERVICE1"), one(digital(1, hex("98 41 42 43 44 45 46 48"))));
  }

  @Test
  void aDigitalPacketInSeveralPictures() {
    byte[] packet = digital(1, ascii("HELLO"));
    byte[][] parts = new byte[packet.length / 3][];
    for (int i = 0; i < parts.length; i++) {
      parts[i] = picture(false, silence(), Arrays.copyOfRange(packet, i * 3, i * 3 + 3));
    }
    assertEquals(found("SERVICE1"), Captions.ofTs(ts(false, parts)));
  }

  @Test
  void captionDataWithoutText() {
    assertEquals(found(), one(silence()));
    assertEquals(found(), one(command(1, POP_ON), silence()), "a command shows nothing");
    assertEquals(found(), one(analog(1, 'H', 'I')), "nothing says where it goes");
    assertEquals(found(), one(command(1, TEXT_MODE), analog(1, 'H', 'I')), "a text page");
    assertEquals(found(), one(command(3, POP_ON), analog(2, 0x01, 0x03), analog(2, 'H', 'I')), "the name of the program");
  }

  @Test
  void noCaptionData() {
    assertEquals(new Captions(false, List.of()), Captions.ofTs(ts(false, plain(false), plain(false))));
    assertEquals(new Captions(false, List.of()), mp4(inOrder(plain(false))));
    assertEquals(new Captions(false, List.of()), Captions.ofTs(Fixtures.bytes("media/seg0.ts")), "a real segment");
    assertEquals(new Captions(false, List.of()), Captions.ofMp4(Fixtures.bytes("fmp4/init.mp4"), Fixtures.bytes("fmp4/seg0.m4s")));
  }

  @Test
  void noVideoOrNotReadable() {
    assertNull(Captions.ofTs(DrmMedia.ts(0x0F)));
    assertNull(Captions.ofTs(new byte[0]));
    assertNull(Captions.ofMp4(DrmMedia.init(track(1, "soun", "mp4a")), CaptionMedia.segment(inOrder(new byte[9]))));
    byte[] scrambled = ts(false, picture(false, analogText(1)));
    for (int at = 2 * 188; at < scrambled.length; at += 188) {
      scrambled[at + 3] |= (byte) 0x80;
    }
    assertNull(Captions.ofTs(scrambled));
  }

  /** The text comes first in the file, but its picture is shown after the one with the command. */
  @Test
  void picturesAreReadInTheOrderInWhichTheyAreShown() {
    Sample[] pictures = {new Sample(0, 3000, 3000, plain(false)), new Sample(3000, 12_000, 3000, picture(false, analog(1, 'H', 'I'))),
        new Sample(6000, 6000, 3000, picture(false, command(1, POP_ON))), new Sample(9000, 9000, 3000, plain(false))};
    assertEquals(found("CC1"), Captions.ofTs(ts(false, pictures)));
    assertEquals(found("CC1"), mp4(pictures));
  }

  @Test
  void bytesThatVideoStreamsPutInBetween() {
    assertEquals(found("CC1"), one(new byte[3], new byte[3], analogText(1), new byte[3], new byte[3]));
  }

  @Test
  void aTrackOfTheirOwn() {
    byte[] init = DrmMedia.init(track(1, "vide", "avc1"), track(2, "clcp", "c608"));
    byte[] segment = CaptionMedia.segment(inOrder(plain(false)), inOrder(join(box("cdat", hex("1420 4849")), box("cdt2", hex("1520 4849")))));
    assertEquals(found("CC1", "CC3"), Captions.ofMp4(init, segment));
    byte[] digital = digital(2, ascii("HI"));
    byte[] cdp = box("ccdp", hex("9669 20 4F 43 0001 72"), new byte[] {(byte) (0xE0 | digital.length / 3)}, digital);
    assertEquals(found("SERVICE2"), Captions.ofMp4(DrmMedia.init(track(1, "vide", "avc1"), track(2, "clcp", "c708")),
        CaptionMedia.segment(inOrder(plain(false)), inOrder(cdp))));
  }

  // ---------------------------------------------------------------- broken and hostile files

  private static final byte[] TS = ts(false, picture(false, analogText(1), digital(1, ascii("HI"))), picture(false, analogText(3)));
  private static final byte[] BOTH = DrmMedia.init(track(1, "vide", "avc1"), track(2, "clcp", "c708"));
  private static final byte[] MP4 = CaptionMedia.segment(inOrder(picture(false, analogText(1), digital(1, ascii("HI")))),
      inOrder(join(box("cdat", hex("1420 4849")), box("ccdp", hex("9669 20 4F 43 0001 72 E1 FC 1420")))));

  @Test
  void filesThatAreCutOff() {
    assertTimeoutPreemptively(TimeLimit.seconds(20), () -> {
      for (int n = 0; n < TS.length; n++) {
        Captions.ofTs(DrmMedia.cut(TS, n));
      }
      for (int n = 0; n < MP4.length; n++) {
        Captions.ofMp4(BOTH, DrmMedia.cut(MP4, n));
      }
      for (int n = 0; n < BOTH.length; n++) {
        Captions.ofMp4(DrmMedia.cut(BOTH, n), MP4);
      }
    });
  }

  @Test
  void filesWithRandomDamage() {
    Random r = new Random(7);
    assertTimeoutPreemptively(TimeLimit.seconds(40), () -> {
      for (int i = 0; i < 20_000; i++) {
        Captions.ofTs(damaged(TS, r));
        Captions.ofMp4(i % 2 == 0 ? BOTH : damaged(BOTH, r), damaged(MP4, r));
      }
      byte[] noise = new byte[188 * 20];
      for (int i = 0; i < 2000; i++) {
        r.nextBytes(noise);
        Captions.ofMp4(noise, noise);
        for (int at = 0; at < noise.length; at += 188) {
          noise[at] = 0x47;
        }
        Captions.ofTs(noise);
      }
    });
  }

  static byte[] damaged(byte[] b, Random r) {
    byte[] out = b.clone();
    for (int n = 1 + r.nextInt(6); n > 0; n--) {
      out[r.nextInt(out.length)] = (byte) (r.nextBoolean() ? r.nextInt(256) : r.nextBoolean() ? 0xFF : 0);
    }
    return out;
  }

  @Test
  void aMadeUpNumberOfSamples() {
    byte[] segment = join(box("moof", box("traf", box("tfhd", u32(0x020000), u32(1)), box("trun", u32(0), u32(0xFFFFFFFFL)))), new byte[100]);
    assertTimeoutPreemptively(TimeLimit.seconds(10), () -> Captions.ofMp4(VIDEO, segment));
  }

  /** Each of many samples says that it is the whole file. */
  @Test
  void samplesOnTopOfEachOther() {
    int runs = 60_000;
    int size = runs * 24;
    ByteArrayOutputStream all = new ByteArrayOutputStream();
    for (int i = 0; i < runs; i++) {
      all.writeBytes(box("trun", u32(0x000201), u32(1), u32(0), u32(size)));
    }
    byte[] segment = box("moof", box("traf", box("tfhd", u32(0x020000), u32(1)), all.toByteArray()));
    assertTimeoutPreemptively(TimeLimit.seconds(10), () -> Captions.ofMp4(VIDEO, segment));
  }
}
