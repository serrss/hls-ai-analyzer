package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.DrmMedia.ascii;
import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u16;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The name that a program leaves in the media it wrote. */
class MakerTest {

  private static final int MEGABYTE = 1 << 20;
  private static final Path MEDIA = Path.of("src/test/resources");

  @Nested
  class InMp4 {

    private static final byte[] SHAKA = priv("https://github.com/shaka-project/shaka-packager\0v3.9.3-0a8ba4f-release");
    private static final byte[] APPLE = join(ascii("swre"), hex("00 00 00 00"), ascii("mediafilesegmenter: Version 1.22 (659.13b-240124)"));
    private static final byte[] BENTO4 = handler("Bento4 Video Handler");
    private static final byte[] FFMPEG = tool("Lavf61.7.100");

    /** An ID3 frame, which names its owner before the value. */
    private static byte[] priv(String text) {
      return box("ID32", u32(0), hex("15C7"), ascii("ID3"), hex("04 00 00 00 00 00 57"), ascii("PRIV"), hex("00 00 00 4D 00 00"), ascii(text));
    }

    private static byte[] handler(String name) {
      return box("hdlr", u32(0), u32(0), ascii("vide"), new byte[12], ascii(name), new byte[1]);
    }

    /** The program that wrote a file, as iTunes stores it. */
    private static byte[] tool(String name) {
      byte[] data = box("data", u32(1), u32(0), ascii(name));
      return box("udta", box("meta", u32(0), box("ilst", join(u32(data.length + 8), latin("\u00A9too"), data))));
    }

    /** A video track whose compressor has this name, as in ISO/IEC 14496-12, 12.1.3. */
    private static byte[] compressor(String format, String name) {
      byte[] entry = format.startsWith("avc") ? Fmp4.avc(format, true) : Fmp4.hevc(format, true);
      return Fmp4.video(1, Fmp4.put(entry, 50, join(new byte[] {(byte) name.length()}, ascii(name))));
    }

    private static byte[] latin(String s) {
      return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** An initialization section with a video track, and with these boxes behind it. */
    private static byte[] init(byte[]... more) {
      return join(Fmp4.init(Fmp4.video(1)), join(more));
    }

    private static Maker found(String program, String version) {
      return new Maker(program, version, false);
    }

    @ParameterizedTest
    @CsvSource({"shaka-project, v3.9.3-0a8ba4f-release", "google, v2.4.1-c731217-release", "google, 84764e8-debug",
        "shaka-project, v2.6.1-634af65-debug"})
    void shakaPackager(String owner, String version) {
      byte[] init = init(priv("https://github.com/" + owner + "/shaka-packager\0" + version));
      assertEquals(found("shaka-packager", version), Maker.ofMp4(init));
      assertEquals(found("shaka-packager", version), Maker.ofMp4(join(init, box("free"))));
    }

    @Test
    void appleSegmenter() {
      assertEquals(found("mediafilesegmenter", "1.22"), Maker.ofMp4(init(box("udta", APPLE))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bento4 Video Handler", "Bento4 Sound Handler"})
    void bento4(String name) {
      assertEquals(found("bento4", null), Maker.ofMp4(init(handler(name))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"61.7.100", "58.29.100", "60.16.100", "62.12.100"})
    void ffmpeg(String version) {
      assertEquals(found("ffmpeg", version), Maker.ofMp4(init(tool("Lavf" + version))));
    }

    @ParameterizedTest
    @CsvSource({"avc1, Elemental H.264", "avc3, Elemental H.264", "hvc1, Elemental HEVC", "hev1, Elemental H.265", "avc1, Elemental AVC Encoder"})
    void awsElemental(String format, String name) {
      assertEquals(found("elemental", null), Maker.ofMp4(Fmp4.init(compressor(format, name))));
    }

    /** What FFmpeg 7.1 really wrote. */
    @Test
    void aRealFile() throws Exception {
      assertEquals(found("ffmpeg", "61.7.100"), Maker.ofMp4(Files.readAllBytes(MEDIA.resolve("fmp4/init.mp4"))));
    }

    /** A packager can keep what the program before it wrote. */
    @Test
    void theMostExactNameWins() {
      assertEquals(found("shaka-packager", "v3.9.3-0a8ba4f-release"), Maker.ofMp4(init(FFMPEG, SHAKA)));
      assertEquals(found("shaka-packager", "v3.9.3-0a8ba4f-release"), Maker.ofMp4(init(SHAKA, FFMPEG, BENTO4, APPLE)));
      assertEquals(found("mediafilesegmenter", "1.22"), Maker.ofMp4(init(FFMPEG, APPLE)));
      assertEquals(found("bento4", null), Maker.ofMp4(init(FFMPEG, BENTO4)));
      assertEquals(found("ffmpeg", "61.7.100"), Maker.ofMp4(join(Fmp4.init(compressor("avc1", "Elemental H.264")), FFMPEG)));
    }

    /** The encoder isn't who packaged it, and an address alone can be anywhere. */
    @Test
    void namesThatAreNotEnough() {
      assertNull(Maker.ofMp4(init()));
      assertNull(Maker.ofMp4(Fmp4.init(compressor("avc1", "Lavc61.19.101 libx264"))));
      assertNull(Maker.ofMp4(Fmp4.init(compressor("avc1", "AVC Coding"))));
      assertNull(Maker.ofMp4(init(ascii("Lavf61.7.100"))), "not where FFmpeg writes it");
      assertNull(Maker.ofMp4(init(tool("Lavf"))), "with -fflags +bitexact");
      assertNull(Maker.ofMp4(init(tool("HandBrake 1.9.0"))));
      assertNull(Maker.ofMp4(init(priv("https://github.com/shaka-project/shaka-packager"))));
      assertNull(Maker.ofMp4(init(priv("https://github.com/example/shaka-packager\0v1.0.0"))));
      assertNull(Maker.ofMp4(init(ascii("mediafilesegmenter: Version 1.22"))));
      assertNull(Maker.ofMp4(init(ascii("Bento4 Video Handler"))));
      assertNull(Maker.ofMp4(init(handler("VideoHandler"))));
      assertNull(Maker.ofMp4(init(ascii("Elemental H.264"))));
    }

    @Test
    void randomBytes() {
      byte[] data = new byte[2 * MEGABYTE];
      new Random(7).nextBytes(data);
      assertNull(Maker.ofMp4(data));
      assertNull(Maker.ofMp4(new byte[0]));
      assertNull(Maker.ofMp4(new byte[5000]));
    }

    @Test
    void onlyTheFirstMegabyteIsRead() {
      for (byte[] name : new byte[][] {SHAKA, APPLE, BENTO4, FFMPEG}) {
        assertNull(Maker.ofMp4(join(new byte[MEGABYTE], name)));
        assertNull(Maker.ofMp4(join(new byte[MEGABYTE - 30], name)), "the name isn't complete");
        assertEquals(Maker.ofMp4(name), Maker.ofMp4(join(new byte[MEGABYTE - name.length], name, new byte[MEGABYTE])));
      }
    }

    /** Files made to keep a search busy. */
    @ParameterizedTest
    @ValueSource(strings = {"swre", "hdlr\0\0\0\0", "\u00A9too", "avc1", "avc1\u000F", "https://github.com/google/shaka-packager",
        "swremediafilesegmenter: "})
    void beginningsOfNames(String beginning) {
      byte[] data = latin(beginning.repeat(MEGABYTE / beginning.length() + 1));
      assertNull(assertTimeout(TimeLimit.seconds(2), () -> Maker.ofMp4(data)));
    }

    /** A file that ends early. */
    @Test
    void everyBeginningOfAFile() {
      for (byte[] name : new byte[][] {SHAKA, APPLE, BENTO4, FFMPEG, compressor("avc1", "Elemental H.264")}) {
        for (int i = 0; i <= name.length; i++) {
          byte[] cut = Arrays.copyOf(name, i);
          assertDoesNotThrow(() -> Maker.ofMp4(cut));
        }
      }
    }
  }

  @Nested
  class InMpegTs {

    private static final int PACKET = 188;
    private static final Maker FFMPEG = new Maker("ffmpeg", null, true);

    /** A service description table (ETSI EN 300 468, 5.2.3) with one service. */
    private static byte[] table(String provider) {
      byte[] descriptor = join(new byte[] {(byte) provider.length()}, ascii(provider), new byte[] {9}, ascii("Service01"));
      byte[] services = join(hex("0001 FC 80"), new byte[] {(byte) (descriptor.length + 2), 0x48, (byte) (descriptor.length + 1), 1}, descriptor);
      byte[] body = join(hex("0001 C1 00 00 FF01 FF"), services, u32(0x317C43CAL));
      return join(hex("42"), u16(0xF000 | body.length), body);
    }

    /** @param start whether a table begins in it, @param before what stands between the header and the pointer */
    private static byte[] packet(int pid, boolean start, byte[] before, byte[] table) {
      byte[] out = new byte[PACKET];
      Arrays.fill(out, (byte) 0xFF);
      byte[] content = {(byte) (before.length > 0 ? 0x30 : 0x10)};
      byte[] head = join(hex("47"), u16((start ? 0x4000 : 0) | pid), content, before, new byte[1], table);
      System.arraycopy(head, 0, out, 0, Math.min(PACKET, head.length));
      return out;
    }

    private static byte[] names(String provider) {
      return packet(0x11, true, new byte[0], table(provider));
    }

    private static byte[] video() {
      return packet(0x100, true, new byte[0], new byte[100]);
    }

    @Test
    void ffmpeg() {
      assertEquals(FFMPEG, Maker.ofTs(names("FFmpeg")));
      assertEquals(FFMPEG, Maker.ofTs(join(video(), video(), names("FFmpeg"), video())));
    }

    /** What FFmpeg really wrote, and a segment without a table of services. */
    @Test
    void realSegments() throws Exception {
      assertEquals(FFMPEG, Maker.ofTs(Files.readAllBytes(MEDIA.resolve("media/sdt-first.ts"))));
      assertNull(Maker.ofTs(Files.readAllBytes(MEDIA.resolve("media/packed-audio.aac"))));
    }

    /** The first one is in a public stream. */
    @ParameterizedTest
    @ValueSource(strings = {"lumberjack", "FFmpeg2", "ffmpeg", "FFmpe", "", " FFmpeg"})
    void others(String provider) {
      assertNull(Maker.ofTs(names(provider)));
    }

    @Test
    void withAnAdaptationField() {
      assertEquals(FFMPEG, Maker.ofTs(packet(0x11, true, hex("07 00 FFFFFFFFFFFF"), table("FFmpeg"))));
      assertEquals(FFMPEG, Maker.ofTs(packet(0x11, true, hex("00"), table("FFmpeg"))));
      assertNull(Maker.ofTs(packet(0x11, true, hex("FF"), table("FFmpeg"))), "longer than the packet");
      assertNull(Maker.ofTs(packet(0x11, true, hex("B7"), table("FFmpeg"))), "as long as the packet");
      byte[] only = packet(0x11, true, hex("00"), table("FFmpeg"));
      only[3] = 0x20;
      assertNull(Maker.ofTs(only), "without a payload");
    }

    @Test
    void otherPackets() {
      assertNull(Maker.ofTs(packet(0x12, true, new byte[0], table("FFmpeg"))), "another PID");
      assertNull(Maker.ofTs(packet(0x1011, true, new byte[0], table("FFmpeg"))), "another PID with the same last byte");
      assertNull(Maker.ofTs(packet(0x11, false, new byte[0], table("FFmpeg"))), "the middle of a table");
      byte[] other = names("FFmpeg");
      other[5] = 0x46;
      assertNull(Maker.ofTs(other), "the services of another stream");
      byte[] noSync = names("FFmpeg");
      noSync[0] = 0x48;
      assertNull(Maker.ofTs(noSync));
      assertNull(Maker.ofTs(join(new byte[1], names("FFmpeg"), new byte[PACKET])), "not in step");
    }

    @Test
    void aDescriptorLongerThanThePacket() {
      byte[] data = names("FFmpeg");
      int length = 5 + 11 + 5 + 3; // the name comes behind it
      assertEquals(6, data[length]);
      data[length] = (byte) 0xFF;
      assertNull(Maker.ofTs(data));
      data[length] = (byte) 200;
      assertNull(Maker.ofTs(join(data, names("lumberjack"))));
    }

    @Test
    void aTableAtTheEndOfThePacket() {
      for (int pointer = 0; pointer < 256; pointer++) {
        byte[] data = names("FFmpeg");
        data[4] = (byte) pointer;
        assertEquals(pointer == 0 ? FFMPEG : null, Maker.ofTs(data));
      }
    }

    /** The name comes in the first half second, and a segment can have many megabytes. */
    @Test
    void onlyTheFirstPacketsAreRead() {
      byte[] film = new byte[1999 * PACKET];
      for (int at = 0; at < film.length; at += PACKET) {
        film[at] = 0x47;
      }
      assertEquals(FFMPEG, Maker.ofTs(join(film, names("FFmpeg"))));
      assertNull(Maker.ofTs(join(film, video(), names("FFmpeg"))));
    }

    @Test
    void truncated() {
      byte[] data = names("FFmpeg");
      for (int i = 0; i < data.length; i++) {
        assertNull(Maker.ofTs(Arrays.copyOf(data, i)));
      }
    }

    /** All that a table can say, with every length that it can have. */
    @Test
    void randomPackets() {
      Random random = new Random(11);
      for (int i = 0; i < 20_000; i++) {
        byte[] data = new byte[random.nextInt(4 * PACKET)];
        random.nextBytes(data);
        for (int at = 0; at + 4 < data.length; at += PACKET) {
          data[at] = 0x47;
          data[at + 1] = 0x40;
          data[at + 2] = 0x11;
          int table = at + 5 + (random.nextBoolean() ? 0 : random.nextInt(PACKET));
          if (random.nextBoolean()) {
            data[at + 3] = 0x10;
            data[at + 4] = (byte) (table - at - 5);
          }
          if (table + 16 < data.length) {
            data[table] = 0x42;
            data[table + 16] = 0x48;
          }
        }
        assertDoesNotThrow(() -> Maker.ofTs(data), () -> Arrays.toString(data));
        assertDoesNotThrow(() -> Maker.ofMp4(data));
      }
    }
  }
}
