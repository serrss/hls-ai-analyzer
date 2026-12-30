package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.CaptionMedia.plain;
import static ai.hlsanalyzer.testutil.CaptionMedia.ts;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.Fmp4.fragment;
import static ai.hlsanalyzer.testutil.Fmp4.idr;
import static ai.hlsanalyzer.testutil.Fmp4.init;
import static ai.hlsanalyzer.testutil.Fmp4.key;
import static ai.hlsanalyzer.testutil.Fmp4.nal;
import static ai.hlsanalyzer.testutil.Fmp4.pictures;
import static ai.hlsanalyzer.testutil.Fmp4.traf;
import static ai.hlsanalyzer.testutil.Fmp4.video;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.Fmp4;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Pictures that a decoder with LCEVC makes larger: which sizes are possible, and how a segment says it. */
class LcevcTest {

  /** How the message of a real stream begins. Its length is 3 * 255 + 75. */
  static final String MESSAGE = "06 04 FFFFFF 4B B4005000 000300 01";
  private static final byte[] VIDEO = init(video(1));
  private static final byte[] BOTH = init(video(1), Fmp4.audio(2));

  /** One picture in MPEG-TS, with a message in front of it. */
  static byte[] inTs(String message) {
    return ts(false, join(hex("00000001"), hex(message), new byte[] {0x5A, 0x5A}, plain(false)));
  }

  /** The same in fMP4. */
  static byte[] inMp4(String message) {
    return fragment(traf(1, 0L, key(join(nal(message, 100), idr()))));
  }

  // ---------------------------------------------------------------- sizes

  @ParameterizedTest
  @CsvSource({"960,400, 1920,800", "640,268, 1280,536", "480,270, 1920,1080", "428,356, 856,356", "428,480, 856,480", "480,1080, 1920,1080",
      "480,540, 1920,1080", "683,384, 1366,768", "684,384, 1366,768", "342,192, 1366,768", "214,120, 854,480", "960,136, 1920,270"})
  void sizesThatItCanMake(int width, int height, int toWidth, int toHeight) {
    assertTrue(Lcevc.enlarges(width, height, toWidth, toHeight));
  }

  @ParameterizedTest
  @CsvSource({"1920,1080, 1920,1080", "1920,540, 1920,1080", "960,270, 1920,1080", "640,360, 1920,1080", "240,135, 1920,1080", "1920,1080, 960,540",
      "416,240, 340,192", "960,400, 1920,1080", "958,540, 1920,1080", "686,384, 1366,768", "682,384, 1366,768", "0,0, 1920,1080"})
  void otherSizes(int width, int height, int toWidth, int toHeight) {
    assertFalse(Lcevc.enlarges(width, height, toWidth, toHeight));
  }

  // ---------------------------------------------------------------- what the segment says

  @ParameterizedTest
  @ValueSource(strings = {MESSAGE, "06 04 0A B4005000", "06 04 FF 00 B4005000", "4E 01 04 FF 4B B4005000", "06 05 02 5A5A 04 0A B4005000"})
  void messagesInThePictures(String message) {
    assertTrue(Lcevc.in(null, inTs(message)));
    assertTrue(Lcevc.in(VIDEO, inMp4(message)));
  }

  /** Another type, another provider, and the bytes without a message around them. */
  @ParameterizedTest
  @ValueSource(strings = {"06 05 FFFFFF 4B B4005000", "06 05 0A B4005000", "06 04 FF 4B B5003100", "06 04 0A B4005001", "06 04 FF 4B 00 B4005000", "B4005000"})
  void otherMessages(String message) {
    assertFalse(Lcevc.in(null, inTs(message)));
    assertFalse(Lcevc.in(VIDEO, inMp4(message)));
  }

  @Test
  void withoutMessages() {
    assertFalse(Lcevc.in(null, Fixtures.bytes("media/seg0.ts")));
    assertFalse(Lcevc.in(Fixtures.bytes("fmp4/init.mp4"), Fixtures.bytes("fmp4/seg0.m4s")));
    assertFalse(Lcevc.in(null, new byte[0]));
  }

  /** The message may go on in the next packet, wherever it is cut. */
  @Test
  void acrossPackets() {
    for (int before = 0; before < 184; before++) {
      byte[] fill = plain(false);
      assertTrue(Lcevc.in(null, ts(false, plain(false), join(fill, new byte[before], hex("00000001" + MESSAGE), fill))), before + " bytes before it");
    }
  }

  @Test
  void theSameBytesInSound() {
    byte[] ts = inTs(MESSAGE);
    int start = 3 * 188 + 4; // behind the tables and the clock
    assertEquals((byte) 0xE0, ts[start + 3]);
    ts[start + 3] = (byte) 0xC0;
    assertFalse(Lcevc.in(null, ts));
    Fmp4.Sample sound = new Fmp4.Sample(4800, Fmp4.KEY, 0, hex(MESSAGE));
    assertFalse(Lcevc.in(BOTH, fragment(traf(1, 0L, pictures()), traf(2, 0L, sound))));
  }

  @Test
  void aTrackOfItsOwn() {
    byte[] segment = fragment(traf(1, 0L, pictures()));
    assertTrue(Lcevc.in(init(video(1), video(2, DrmMedia.entry("vide", "lvc1"))), segment));
    byte[] sealed = DrmMedia.entry("vide", "encv", DrmMedia.sinf("lvc1", "cbcs", DrmMedia.tenc(DrmMedia.KEY_A, 0x19)));
    assertTrue(Lcevc.in(init(video(1), video(2, sealed)), segment), "encrypted");
    assertFalse(Lcevc.in(init(video(1), video(2)), segment));
  }

  // ---------------------------------------------------------------- broken files

  @Test
  void damagedFiles() {
    byte[] ts = inTs(MESSAGE);
    byte[] mp4 = inMp4(MESSAGE);
    for (int n = 0; n < ts.length; n++) {
      Lcevc.in(null, DrmMedia.cut(ts, n));
    }
    for (int n = 0; n < mp4.length; n++) {
      Lcevc.in(VIDEO, DrmMedia.cut(mp4, n));
    }
    for (int n = 0; n < VIDEO.length; n++) {
      Lcevc.in(DrmMedia.cut(VIDEO, n), mp4);
    }
    Random r = new Random(7);
    byte[] noise = new byte[400];
    for (int i = 0; i < 3000; i++) {
      Lcevc.in(null, CaptionsTest.damaged(ts, r));
      Lcevc.in(i % 2 == 0 ? VIDEO : CaptionsTest.damaged(VIDEO, r), CaptionsTest.damaged(mp4, r));
      r.nextBytes(noise);
      Lcevc.in(noise, noise);
      noise[0] = noise[188] = 0x47;
      Lcevc.in(null, noise);
    }
  }
}
