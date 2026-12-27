package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.DrmMedia.ascii;
import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;
import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.parse;
import static ai.hlsanalyzer.testutil.Fmp4.fragment;
import static ai.hlsanalyzer.testutil.Fmp4.pictures;
import static ai.hlsanalyzer.testutil.Fmp4.sound;
import static ai.hlsanalyzer.testutil.Fmp4.traf;
import static ai.hlsanalyzer.testutil.Fmp4.video;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.testutil.AudioFrames;
import ai.hlsanalyzer.testutil.CaptionMedia;
import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.testutil.Transport;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Damaged files may give any finding, but they never stop the analysis, take long or fill the memory. */
class DamagedMediaTest {

  private static final String DIR = "http://example.com/live/";
  private static final Playlist MAPPED = parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-MAP:URI=\"init.mp4\"", "#EXTINF:6,", "a.m4s");
  private static final Playlist PLAIN = parse("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "a");
  private static final long MEGABYTE = 1 << 20;
  private static final byte[] INIT = Fmp4.cmaf("cmfc", video(1, Fmp4.avc("avc1", true), Fmp4.edits(new long[] {0, 0, 0x10000})), Fmp4.audio(2));
  private static final byte[] SEGMENT = join(Fmp4.emsg(0, 1000), fragment(traf(1, 0L, pictures()), traf(2, 0L, sound())), fragment(traf(1, 9000L, pictures())));

  /** @param init null when the playlist has no EXT-X-MAP */
  private static List<String> check(byte[] init, byte[] data) {
    MapFetcher net = new MapFetcher().ok(DIR + (init == null ? "a" : "a.m4s"), data, null);
    if (init != null) {
      net.ok(DIR + "init.mp4", init, null);
    }
    return codes(new SegmentChecker(net, null).requireCmaf(true).check(init == null ? PLAIN : MAPPED, null, 1).findings());
  }

  // ---------------------------------------------------------------- random damage

  private record Clip(String name, byte[] init, byte[] data, int runs) {
    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<Clip> clips() {
    byte[] sealed = Fmp4.cmaf("cmf2", video(1, DrmMedia.entry("vide", "encv", Fmp4.avcC(true), DrmMedia.sinf("avc1", "cenc", DrmMedia.tenc(DrmMedia.KEY_A)))));
    return Stream.of(new Clip("fMP4", INIT, SEGMENT, 6000),
        new Clip("encrypted fMP4", sealed, fragment(traf(1, 0L, pictures()).with(box("senc", u32(0), u32(3), new byte[24]))), 3000),
        new Clip("HEVC", Fmp4.init(video(1, Fmp4.hevc("hvc1", true))), fragment(traf(1, 0L, Fmp4.key(Fmp4.nal("26 01", 60)))), 3000),
        new Clip("real fMP4", Fixtures.bytes("fmp4/init.mp4"), Fixtures.bytes("fmp4/seg0.m4s"), 500),
        new Clip("MPEG-TS", null, Transport.valid().pat(Transport.MAP).section(Transport.MAP, Transport.map(Transport.VIDEO, join(hex("05 C8"), new byte[200]),
            Transport.stream(0x1B, Transport.VIDEO))).reordered(Transport.VIDEO, 18_000, 15_000, 2).bytes(), 6000),
        new Clip("captions", null, CaptionMedia.ts(false, CaptionMedia.picture(false, CaptionMedia.analogText(1))), 2000),
        new Clip("real MPEG-TS", null, Fixtures.bytes("media/seg0.ts"), 300),
        new Clip("audio", null, join(AudioFrames.tag(3, 0x40, u32(6), new byte[6], AudioFrames.priv(3, AudioFrames.OWNER, new byte[8])), AudioFrames.adts(3)), 6000),
        new Clip("audio with a new tag", null, join(AudioFrames.time(0), AudioFrames.adts(3)), 4000));
  }

  /** The seed is fixed, so what fails once fails again. */
  @ParameterizedTest
  @MethodSource("clips")
  void randomDamage(Clip clip) {
    assertTimeoutPreemptively(TimeLimit.seconds(30), () -> {
      Random random = new Random(140);
      Set<String> found = new TreeSet<>();
      for (int i = 0; i < clip.runs(); i++) {
        boolean header = clip.init() != null && random.nextInt(3) == 0;
        byte[] init = header ? damage(clip.init(), random) : clip.init();
        byte[] data = header && random.nextBoolean() ? clip.data() : damage(clip.data(), random);
        if (data.length == 0 || init != null && init.length == 0) {
          continue;
        }
        try {
          found.addAll(check(init, data));
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
          throw new AssertionError("run " + i + " of " + clip + ", " + data.length + " bytes: " + HexFormat.of().formatHex(data, 0, Math.min(400, data.length)), e);
        }
      }
      assertTrue(found.size() >= (clip.name().contains("audio") ? 3 : 5), "the damage must get as far as the rules: " + found);
    });
  }

  /** Numbers that break calculations are more likely than others. */
  private static byte[] damage(byte[] file, Random random) {
    byte[] b = file.clone();
    for (int times = 1 + random.nextInt(4); times > 0 && b.length > 4; times--) {
      // Tables and headers are at the beginning, and more interesting than what is in the pictures.
      int at = random.nextInt(random.nextBoolean() ? b.length : Math.min(b.length, 700));
      switch (random.nextInt(6)) {
        case 0 -> b[at] = (byte) random.nextInt();
        case 1 -> b[at] ^= (byte) (1 << random.nextInt(8));
        case 2 -> {
          long[] numbers = {0, 1, 7, 8, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFFL, 0x7FFFFFF0L, b.length, random.nextInt()};
          b = Fmp4.put(b, Math.min(at, b.length - 4), u32(numbers[random.nextInt(numbers.length)]));
        }
        case 3 -> b = Arrays.copyOf(b, at);
        case 4 -> {
          byte[] more = new byte[1 + random.nextInt(20)];
          random.nextBytes(more);
          b = Fmp4.replace(b, at, at, more);
        }
        default -> b = Fmp4.replace(b, at, Math.min(b.length, at + 1 + random.nextInt(200)));
      }
    }
    return b;
  }

  // ---------------------------------------------------------------- files made to do harm

  private static byte[] endlessRuns() {
    byte[] run = box("trun", u32(0), u32(0xFFFFFFFFL)); // samples without any bytes that describe them
    byte[] runs = new byte[0];
    for (int i = 0; i < 200; i++) {
      runs = join(runs, run);
    }
    return join(box("moof", box("traf", box("tfhd", u32(0x020000), u32(1)), box("tfdt", u32(0), u32(0)), runs)), box("mdat", new byte[8]));
  }

  private static byte[] nested(String type, int depth) {
    byte[] b = new byte[8 * depth];
    for (int i = 0; i < depth; i++) {
      System.arraycopy(join(u32(8L * (depth - i)), ascii(type)), 0, b, 8 * i, 8);
    }
    return b;
  }

  private static byte[] repeated(byte[] b, int times) {
    byte[] out = new byte[b.length * times];
    for (int i = 0; i < times; i++) {
      System.arraycopy(b, 0, out, i * b.length, b.length);
    }
    return out;
  }

  /** @param megabytes what it may allocate in all, on top of a few times its size */
  private static void bounded(int megabytes, byte[] init, byte[] data) {
    com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    assertTimeoutPreemptively(TimeLimit.seconds(10), () -> {
      long before = threads.getThreadAllocatedBytes(Thread.currentThread().getId());
      check(init, data);
      long used = (threads.getThreadAllocatedBytes(Thread.currentThread().getId()) - before) / MEGABYTE;
      long limit = megabytes + 20 * (data.length + (init == null ? 0 : init.length)) / MEGABYTE;
      assertTrue(used <= limit, used + " MB instead of at most " + limit);
    });
  }

  @Test
  void hugeCounts() {
    bounded(100, INIT, endlessRuns());
    byte[] segment = fragment(traf(1, 0L, pictures()));
    bounded(20, INIT, Fmp4.put(segment, Fmp4.at(segment, "moof/traf/trun") + 12, u32(0xFFFFFFFFL)));
    byte[] init = Fmp4.put(INIT, Fmp4.at(INIT, "moov/trak/edts/elst") + 12, u32(0xFFFFFFFFL));
    bounded(20, Fmp4.put(init, Fmp4.at(init, "moov/trak/mdia/minf/stbl/stsd") + 12, u32(0xFFFFFFFFL)), segment);
  }

  @Test
  void manyBoxes() {
    bounded(50, INIT, repeated(box("free"), 200_000));
    bounded(50, INIT, repeated(box("moof"), 200_000));
    bounded(50, INIT, repeated(Fmp4.emsg(0, 1), 50_000));
    bounded(50, join(Fmp4.ftyp("iso6"), box("moov", repeated(box("trak"), 200_000))), SEGMENT);
    bounded(50, INIT, box("moof", repeated(box("traf"), 200_000)));
  }

  /** Each level is one more call. */
  @ParameterizedTest
  @ValueSource(strings = {"mdia", "minf", "stbl", "dinf", "edts"})
  void nestedBoxes(String type) {
    bounded(50, join(Fmp4.ftyp("iso6"), box("moov", box("trak", nested(type, 19_000)))), SEGMENT);
  }

  @Test
  void manyPacketsAndTables() {
    byte[] tables = Transport.program().bytes();
    bounded(50, null, repeated(tables, 10_000));
    Transport streams = Transport.program();
    for (int pid = 0x20; pid < 0x1FFF; pid++) {
      streams.media(pid, pid, 0, 1);
    }
    bounded(200, null, streams.bytes()); // the search for captions has a buffer for each stream
    bounded(50, null, join(tables, repeated(Arrays.copyOf(hex("47 1000 10"), 188), 20_000)));
  }

  @Test
  void manyTagsAndFrames() {
    bounded(50, null, repeated(AudioFrames.tag(4, 0), 100_000));
    bounded(50, null, repeated(hex("FFF14C80 00FFFC"), 200_000));
    bounded(50, null, AudioFrames.tag(4, 0, repeated(AudioFrames.frame(4, "TXXX", new byte[0]), 100_000)));
  }

  /** The largest numbers that boxes can have, so that sums become negative. */
  @Test
  void hugeTimes() {
    for (long time : new long[] {Long.MAX_VALUE, Long.MIN_VALUE, -1}) {
      check(INIT, join(fragment(traf(1, time, pictures())), fragment(traf(1, 0L, pictures())), fragment(traf(1, time, pictures()))));
    }
    check(INIT, join(u32(1), ascii("moof"), u32(0x7FFFFFFF), u32(-1), SEGMENT));
    for (byte[] b : List.of(new byte[1], new byte[7], new byte[8], new byte[16], ascii("....moof"), ascii("....styp"))) {
      check(INIT, b);
      check(b, SEGMENT);
      check(null, b);
    }
  }
}
