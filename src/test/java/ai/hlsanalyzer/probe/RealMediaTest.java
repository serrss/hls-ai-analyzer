package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.testutil.AudioFrames;
import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.FfmpegSupport;
import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Media from real encoders has no mistakes, and each one that is put into it is found. */
@Timeout(120)
class RealMediaTest {

  private static final String DIR = "http://example.com/live/";
  private static final String PICTURE = "testsrc2=size=160x90:rate=10";
  private static final String SOUND = "sine=frequency=440:sample_rate=48000";
  private static final List<String> HEVC = List.of("-c:v", "libx265", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-tag:v", "hvc1", "-x265-params",
      "log-level=error:keyint=10:min-keyint=10:scenecut=0");
  private static final List<String> REORDERED = List.of("-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-bf", "2", "-g", "10",
      "-x264-params", "open-gop=1");
  private static final String FRAGMENTS = "+frag_keyframe+empty_moov+default_base_moof";

  @TempDir
  static Path dir;

  /** The initialization section and the segments of each clip, or only a segment. */
  private static final Map<String, List<byte[]>> CLIPS = new LinkedHashMap<>();

  @BeforeAll
  static void encode() throws Exception {
    FfmpegSupport.assumeFfmpeg();
    clip("h264", List.of(PICTURE), FfmpegSupport.H264, "-movflags", FRAGMENTS);
    clip("reordered", List.of(PICTURE), REORDERED, "-movflags", FRAGMENTS);
    clip("hevc", List.of(PICTURE), HEVC, "-movflags", FRAGMENTS);
    clip("muxed", List.of(PICTURE, SOUND), FfmpegSupport.H264, "-c:a", "aac", "-movflags", FRAGMENTS);
    clip("audio", List.of(SOUND), List.of("-c:a", "aac"), "-movflags", "+empty_moov+default_base_moof", "-frag_duration", "1000000");
    clip("cmaf", List.of(PICTURE), FfmpegSupport.H264, "-movflags", "+cmaf+frag_keyframe+empty_moov");
    clip("reordered cmaf", List.of(PICTURE), REORDERED, "-movflags", "+cmaf+frag_keyframe+empty_moov");
    clip("late cmaf", List.of(PICTURE), REORDERED, "-movflags", "+cmaf+frag_keyframe+delay_moov", "-output_ts_offset", "0.5");
    CLIPS.put("ts", List.of(Files.readAllBytes(FfmpegSupport.clip(dir.resolve("ts.ts"), 2, PICTURE, SOUND))));
    CLIPS.put("aac", List.of(join(AudioFrames.time(900_000), Files.readAllBytes(FfmpegSupport.clip(dir.resolve("aac.aac"), List.of(SOUND), "-t", "2", "-c:a",
        "aac", "-f", "adts")))));
  }

  private static void clip(String name, List<String> sources, List<String> codec, String... more) throws Exception {
    List<String> options = new ArrayList<>(codec);
    options.addAll(List.of(more));
    options.addAll(List.of("-t", "3", "-f", "mp4"));
    List<byte[]> parts = Fmp4.split(Files.readAllBytes(FfmpegSupport.clip(dir.resolve(name + ".mp4"), sources, options.toArray(String[]::new))));
    assertTrue(parts.size() > 2, name + " has only " + parts.size() + " parts");
    CLIPS.put(name, parts);
  }

  private static List<Finding> fmp4(byte[] init, byte[]... segments) {
    MapFetcher net = new MapFetcher().ok(DIR + "init.mp4", init, null);
    List<String> lines = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-TARGETDURATION:1", "#EXT-X-MAP:URI=\"init.mp4\""));
    for (int i = 0; i < segments.length; i++) {
      net.ok(DIR + i + ".m4s", segments[i], null);
      lines.addAll(List.of("#EXTINF:1,", i + ".m4s"));
    }
    return found(net, lines);
  }

  private static List<Finding> single(String name, byte[] data) {
    return found(new MapFetcher().ok(DIR + name, data, null), List.of("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", name));
  }

  private static List<Finding> found(MapFetcher net, List<String> lines) {
    Playlist p = parse(lines.toArray(String[]::new));
    return new SegmentChecker(net, null).check(p, null, 10).findings().stream().filter(f -> !f.code().equals("TS_PAT_NOT_FIRST")).toList();
  }

  private static void codes(List<Finding> found, String... codes) {
    assertEquals(List.of(codes), found.stream().map(Finding::code).toList(), describe(found));
  }

  private static byte[] init(String clip) {
    return CLIPS.get(clip).get(0);
  }

  private static byte[] segment(String clip) {
    return CLIPS.get(clip).get(1);
  }

  // ---------------------------------------------------------------- nothing is wrong

  @ParameterizedTest
  @ValueSource(strings = {"h264", "reordered", "hevc", "muxed", "audio", "cmaf", "reordered cmaf"})
  void undamaged(String clip) {
    List<byte[]> parts = CLIPS.get(clip);
    codes(fmp4(parts.get(0), parts.subList(1, parts.size()).toArray(byte[][]::new)));
    codes(fmp4(parts.get(0), join(parts.subList(1, parts.size()).toArray(byte[][]::new)))); // several fragments in a segment
  }

  /** When a stream doesn't begin at 0, ffmpeg writes an edit list with two entries, as its HLS muxer always does with B pictures. */
  @Test
  void undamagedCmafWithTwoEdits() {
    List<Finding> found = fmp4(init("late cmaf"), segment("late cmaf"), CLIPS.get("late cmaf").get(2));
    codes(found, "CMAF_EDIT_LIST_INVALID");
    assertEquals(Severity.WARNING, found.get(0).severity());
  }

  @Test
  void undamagedTsAndAudio() {
    codes(single("a.ts", segmentTs()));
    codes(single("a.aac", CLIPS.get("aac").get(0)));
  }

  private static byte[] segmentTs() {
    return CLIPS.get("ts").get(0).clone();
  }

  // ---------------------------------------------------------------- fMP4 with one mistake

  @Nested
  class Fragments {

    @ParameterizedTest
    @ValueSource(strings = {"h264", "hevc", "muxed", "audio"})
    void cutOff(String clip) {
      byte[] b = segment(clip);
      codes(fmp4(init(clip), Arrays.copyOf(b, b.length * 2 / 3)), "FMP4_BOX_BROKEN");
      codes(fmp4(init(clip), Arrays.copyOf(b, b.length - 1)), "FMP4_BOX_BROKEN");
      codes(fmp4(init(clip), Arrays.copyOf(b, Fmp4.at(b, "mdat"))), "FMP4_SAMPLES_OUTSIDE");
    }

    @Test
    void anotherTime() {
      byte[] b = segment("h264");
      byte[] second = CLIPS.get("h264").get(2);
      int at = Fmp4.at(second, "moof/traf/tfdt") + 12;
      long time = ByteBuffer.wrap(second).getLong(at);
      long scale = ByteBuffer.wrap(init("h264")).getInt(Fmp4.at(init("h264"), "moov/trak/mdia/mdhd") + 20);
      byte[] late = Fmp4.put(second, at, join(u32(time + scale / 10 >> 32), u32(time + scale / 10)));
      codes(fmp4(init("h264"), join(b, second)));
      codes(fmp4(init("h264"), join(b, late)), "FMP4_TIME_GAP");
    }

    @Test
    void withoutATime() {
      byte[] b = segment("h264");
      codes(fmp4(init("h264"), Fmp4.put(b, Fmp4.at(b, "moof/traf/tfdt") + 4, DrmMedia.ascii("free"))), "FMP4_TIME_MISSING");
    }

    @Test
    void theInitializationSectionOfAnotherStream() {
      codes(fmp4(init("h264"), segment("muxed")), "FMP4_TRACK_UNKNOWN");
      byte[] b = segment("h264");
      codes(fmp4(init("h264"), Fmp4.put(b, Fmp4.at(b, "moof/traf/tfhd") + 12, u32(5))), "FMP4_TRACK_UNKNOWN");
    }

    @Test
    void positions() {
      byte[] b = segment("h264");
      int at = Fmp4.at(b, "moof/traf/trun") + 16;
      codes(fmp4(init("h264"), Fmp4.put(b, at, u32(b.length))), "FMP4_SAMPLES_OUTSIDE");
      byte[] m = segment("muxed");
      codes(fmp4(init("muxed"), Fmp4.put(m, Fmp4.at(m, "moof/traf/tfhd") + 9, new byte[] {0})), "FMP4_ADDRESSING_INVALID");
    }

    @ParameterizedTest
    @ValueSource(strings = {"h264", "hevc"})
    void startCodesInsteadOfLengths(String clip) {
      byte[] b = segment(clip).clone();
      int at = Fmp4.at(b, "mdat") + 8;
      while (at + 4 <= b.length) {
        int length = ByteBuffer.wrap(b).getInt(at);
        System.arraycopy(u32(1), 0, b, at, 4);
        at += 4 + length;
      }
      codes(fmp4(init(clip), b), "FMP4_NAL_LENGTHS_WRONG");
    }

    @ParameterizedTest
    @ValueSource(strings = {"h264", "hevc"})
    void keyFrames(String clip) {
      byte[] b = segment(clip);
      int run = Fmp4.at(b, "moof/traf/trun");
      int flags = ByteBuffer.wrap(b).getInt(run + 8) & 0xFFFFFF;
      assertEquals(4, flags & 0x404, "only the first picture has flags of its own");
      codes(fmp4(init(clip), Fmp4.put(b, run + 20, u32(Fmp4.DELTA))), "FMP4_KEY_FRAME_FLAG_WRONG");
      int usual = Fmp4.at(b, "moof/traf/tfhd");
      assertEquals(0x38, ByteBuffer.wrap(b).getInt(usual + 8) & 0x3B, "duration, size and flags");
      codes(fmp4(init(clip), Fmp4.put(b, usual + 24, u32(Fmp4.KEY))), "FMP4_KEY_FRAME_FLAG_WRONG");
    }

    @Test
    void parameterSets() {
      byte[] init = init("h264").clone();
      int at = new String(init, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("avcC") + 4 + 5;
      init[at] &= (byte) 0xE0;
      codes(fmp4(init, segment("h264")), "FMP4_PARAMETER_SETS_MISSING");
    }

    @Test
    void encryptedWithoutVectors() {
      byte[] init = DrmMedia.encrypt(init("muxed"), "cenc", DrmMedia.KEY_A);
      List<Finding> found = fmp4(init, segment("muxed"));
      assertEquals(1, found.stream().filter(f -> f.code().equals("FMP4_ENCRYPTION_DATA_MISSING")).count(), describe(found));
      codes(fmp4(init, DrmMedia.seal(segment("muxed"))).stream().filter(f -> !f.code().startsWith("DRM_")).toList());
    }

    @Test
    void theWholeFile() throws Exception {
      byte[] whole = Files.readAllBytes(FfmpegSupport.clip(dir.resolve("whole.mp4"), List.of(PICTURE), options(FfmpegSupport.H264, "-t", "1")));
      codes(fmp4(init("h264"), whole), "FMP4_NO_FRAGMENT");
      codes(single("a.mp4", whole), "FMP4_WITHOUT_MAP");
      assertTrue(fmp4(whole, segment("h264")).stream().anyMatch(f -> f.code().equals("FMP4_INIT_INVALID")));
    }

    private static String[] options(List<String> a, String... b) {
      List<String> all = new ArrayList<>(a);
      all.addAll(List.of(b));
      return all.toArray(String[]::new);
    }

    @Test
    void cmaf() {
      byte[] b = segment("cmaf");
      codes(fmp4(init("cmaf"), join(b, DrmMedia.box("mdat", new byte[4]))), "CMAF_FRAGMENT_INVALID");
    }
  }

  // ---------------------------------------------------------------- MPEG-TS and audio with one mistake

  @Nested
  class Packets {

    /** The first packet of the video that starts no picture and has one before and behind it. */
    private int inside(byte[] b) {
      for (int at = b.length / 188 / 2 * 188; at < b.length; at += 188) {
        boolean video = ((b[at + 1] & 0x1F) << 8 | b[at + 2] & 0xFF) == 0x100;
        if (video && (b[at + 1] & 0x40) == 0 && (b[at + 3] & 0x30) == 0x10) {
          return at;
        }
      }
      throw new AssertionError("no such packet");
    }

    @Test
    void lost() {
      byte[] b = segmentTs();
      codes(single("a.ts", Fmp4.replace(b, inside(b), inside(b) + 188)), "TS_PACKETS_LOST");
      byte[] twice = Fmp4.replace(b, inside(b), inside(b), Arrays.copyOfRange(b, inside(b), inside(b) + 188));
      codes(single("a.ts", twice));
    }

    @Test
    void damaged() {
      byte[] b = segmentTs();
      b[inside(b) + 1] |= (byte) 0x80;
      codes(single("a.ts", b), "TS_PACKETS_DAMAGED");
    }

    @Test
    void cutOffOrMixedUp() {
      byte[] b = segmentTs();
      codes(single("a.ts", Arrays.copyOf(b, b.length - 100)), "TS_CUT_OFF");
      codes(single("a.ts", Fmp4.replace(b, inside(b) + 50, inside(b) + 53)), "TS_SYNC_LOST");
    }

    @Test
    void tables() {
      byte[] b = segmentTs();
      for (int at = 0; at < b.length; at += 188) {
        int pid = (b[at + 1] & 0x1F) << 8 | b[at + 2] & 0xFF;
        if (pid == 0) {
          b[at + 18] ^= 1; // the checksum
        }
      }
      codes(single("a.ts", b), "TS_TABLE_CRC_WRONG");
    }

    @Test
    void audio() {
      byte[] b = CLIPS.get("aac").get(0);
      codes(single("a.aac", Arrays.copyOf(b, b.length - 5)), "AUDIO_FRAMES_BROKEN");
      codes(single("a.aac", Arrays.copyOfRange(b, AudioFrames.time(0).length, b.length)), "AUDIO_TIMESTAMP_MISSING");
      codes(single("a.aac", join(AudioFrames.time(1L << 40), Arrays.copyOfRange(b, AudioFrames.time(0).length, b.length))), "AUDIO_TIMESTAMP_INVALID");
    }
  }
}
