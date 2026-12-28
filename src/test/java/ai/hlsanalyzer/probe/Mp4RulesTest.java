package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;
import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fmp4.DELTA;
import static ai.hlsanalyzer.testutil.Fmp4.KEY;
import static ai.hlsanalyzer.testutil.Fmp4.delta;
import static ai.hlsanalyzer.testutil.Fmp4.fragment;
import static ai.hlsanalyzer.testutil.Fmp4.idr;
import static ai.hlsanalyzer.testutil.Fmp4.init;
import static ai.hlsanalyzer.testutil.Fmp4.intra;
import static ai.hlsanalyzer.testutil.Fmp4.key;
import static ai.hlsanalyzer.testutil.Fmp4.nal;
import static ai.hlsanalyzer.testutil.Fmp4.pictures;
import static ai.hlsanalyzer.testutil.Fmp4.predicted;
import static ai.hlsanalyzer.testutil.Fmp4.sound;
import static ai.hlsanalyzer.testutil.Fmp4.sps;
import static ai.hlsanalyzer.testutil.Fmp4.traf;
import static ai.hlsanalyzer.testutil.Fmp4.video;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.Fmp4.Sample;
import ai.hlsanalyzer.testutil.Fmp4.Traf;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What every fMP4 segment needs: each rule with a file that breaks it, and with valid ones that look similar. */
class Mp4RulesTest {

  private static final byte[] VIDEO = init(video(1));
  private static final byte[] BOTH = init(video(1), Fmp4.audio(2));

  private static List<Finding> header(byte[] init) {
    return Mp4Rules.init(Mp4File.init(init), "init");
  }

  private static List<Finding> media(byte[] init, byte[]... segment) {
    Mp4File header = Mp4File.init(init);
    return Mp4Rules.segment(header, new Mp4File(join(segment), header), "s");
  }

  private static void clean(List<Finding> found) {
    assertEquals(List.of(), codes(found), describe(found));
  }

  private static void only(List<Finding> found, Severity severity, String code, String says) {
    assertEquals(List.of(code), codes(found), describe(found));
    assertEquals(severity, found.get(0).severity());
    assertTrue(found.get(0).message().contains(says), found.get(0).message());
  }

  // ---------------------------------------------------------------- the initialization section

  @Nested
  class Init {

    private void invalid(byte[] init, String says) {
      only(header(init), Severity.ERROR, "FMP4_INIT_INVALID", says);
    }

    @Test
    void valid() {
      clean(header(VIDEO));
      clean(header(BOTH));
      clean(header(Fixtures.bytes("fmp4/init.mp4")));
      clean(header(join(Fmp4.ftyp("iso6"), box("free", new byte[20]), Fmp4.moov(video(1)))));
    }

    @Test
    void withoutWhatPlayersNeed() {
      invalid(Fmp4.ftyp("iso6"), "no 'moov' box");
      invalid(init(), "describes no track");
      invalid(join(Fmp4.ftyp("iso6"), box("moov", Fmp4.mvhd(0), video(1))), "no 'mvex' box");
      invalid(join(Fmp4.ftyp("iso6"), box("moov", Fmp4.mvhd(0), video(1), box("mvex", DrmMedia.trex(2, 1)))), "track 1 has no 'trex' box");
      invalid(init(video(1), video(1)), "two tracks have the same ID");
    }

    private static void size(int width, int height, byte[] track) {
      Mp4File.Entry e = Mp4File.init(init(track)).tracks.get(0).entries.get(0);
      assertEquals(List.of(width, height), List.of(e.width(), e.height()));
    }

    @Test
    void theSizeOfThePictures() {
      size(1920, 1080, video(1, Fmp4.sized(Fmp4.avc("avc1", true), 1920, 1080)));
      size(40_000, 720, video(1, Fmp4.sized(DrmMedia.encryptedVideo("cbcs", DrmMedia.KEY_A), 40_000, 720)));
      size(0, 0, video(1));
      size(0, 0, video(1, box("avc1", new byte[24], hex("0780 04")))); // cut off
      size(0, 0, Fmp4.track(1, "soun", Fmp4.AUDIO, 0, Fmp4.put(DrmMedia.clearAudio(), 32, hex("BB80 0000")))); // the sampling rate
    }

    /** {@code trex} may come before its track. */
    @Test
    void theOrderInsideMoov() {
      clean(header(join(Fmp4.ftyp("iso6"), box("moov", Fmp4.mvhd(0), box("mvex", DrmMedia.trex(1, 1)), video(1)))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"stts", "stsc", "stco", "stsz"})
    void samplesOfItsOwn(String table) {
      int at = Fmp4.at(VIDEO, "moov/trak/mdia/minf/stbl/" + table) + (table.equals("stsz") ? 16 : 12);
      invalid(Fmp4.put(VIDEO, at, u32(1)), "samples of its own ('" + table + "')");
    }

    @Test
    void aFragmentInIt() {
      invalid(join(VIDEO, fragment(traf(1, 0L, pictures()))), "it contains a fragment");
    }

    @Test
    void mediaInAnotherFile() {
      invalid(Fmp4.put(VIDEO, Fmp4.at(VIDEO, "moov/trak/mdia/minf/dinf/dref") + 16 + 8, u32(0)), "media in another file");
    }

    @ParameterizedTest
    @ValueSource(strings = {"iso6", "iso9", "isoc", "cmfc", "hlsf"})
    void brandsThatAreNewEnough(String brand) {
      clean(header(join(Fmp4.ftyp("mp42", "isom", brand), Fmp4.moov(video(1)))));
      clean(header(join(Fmp4.ftyp(brand), Fmp4.moov(video(1)))));
    }

    @Test
    void brandsThatAreNot() {
      only(header(join(Fmp4.ftyp("isom", "iso5"), Fmp4.moov(video(1)))), Severity.WARNING, "FMP4_BRAND_MISSING", "only the brands isom, iso5");
      only(header(Fmp4.moov(video(1))), Severity.WARNING, "FMP4_BRAND_MISSING", "no 'ftyp' box");
    }

    @Test
    void aDuration() {
      only(header(join(Fmp4.ftyp("iso6"), box("moov", Fmp4.mvhd(6000), video(1), box("mvex", DrmMedia.trex(1, 1))))), Severity.INFO,
          "FMP4_DURATION_NOT_ZERO", "It must be 0");
      only(header(init(Fmp4.track(1, "vide", 90_000, 6000, Fmp4.avc("avc1", true)))), Severity.INFO, "FMP4_DURATION_NOT_ZERO", "'tkhd'");
      clean(header(init(Fmp4.track(1, "vide", 90_000, 0xFFFFFFFFL, Fmp4.avc("avc1", true))))); // unknown
    }

    /** With an entry, Apple's player opens the stream. */
    @Test
    void sampleDependenciesWithoutEntries() {
      byte[] empty = box("sdtp", u32(0));
      only(header(inTheTable(VIDEO, empty)), Severity.ERROR, "FMP4_SDTP_EMPTY", "Neither Safari nor an app on an Apple device opens the stream");
      only(header(inTheTable(init(Fmp4.audio(1)), empty)), Severity.ERROR, "FMP4_SDTP_EMPTY", "'sdtp' box without entries");
      only(header(inTheTable(VIDEO, box("sdtp", new byte[0]))), Severity.ERROR, "FMP4_SDTP_EMPTY", "'sdtp' box without entries");
      clean(header(inTheTable(VIDEO, box("sdtp", u32(0), new byte[] {0x20}))));
      clean(header(inTheTable(VIDEO, box("free", u32(0)))));
    }

    /** The first track with one more box in its sample table. */
    private static byte[] inTheTable(byte[] init, byte[] box) {
      byte[] out = init;
      for (String path : List.of("moov", "moov/trak", "moov/trak/mdia", "moov/trak/mdia/minf", "moov/trak/mdia/minf/stbl")) {
        int at = Fmp4.at(init, path);
        out = Fmp4.put(out, at, u32(ByteBuffer.wrap(init).getInt(at) + box.length));
      }
      int stts = Fmp4.at(init, "moov/trak/mdia/minf/stbl/stts");
      return Fmp4.replace(out, stts, stts, box);
    }

    @Test
    void cutOff() {
      byte[] cut = Arrays.copyOf(VIDEO, VIDEO.length - 40); // in mvex
      List<Finding> found = header(cut);
      assertTrue(codes(found).contains("FMP4_BOX_BROKEN"), describe(found));
      assertTrue(found.get(0).message().startsWith("The initialization section is broken or cut off: the 'moov' box"), found.get(0).message());
      only(header(join(VIDEO, new byte[3])), Severity.ERROR, "FMP4_BOX_BROKEN", "something that isn't a box");
    }
  }

  // ---------------------------------------------------------------- boxes

  @Nested
  class Boxes {

    private final byte[] moof = Fmp4.moof(traf(1, 0L, pictures()));
    private final byte[] mdat = box("mdat", Fmp4.media(traf(1, 0L, pictures())));

    @Test
    void valid() {
      clean(media(VIDEO, moof, mdat));
      clean(media(BOTH, fragment(traf(1, 0L, pictures()), traf(2, 0L, sound()))));
      clean(media(Fixtures.bytes("fmp4/init.mp4"), Fixtures.bytes("fmp4/seg0.m4s")));
    }

    @Test
    void otherBoxesAroundIt() {
      clean(media(VIDEO, box("styp", hex("6D736478 00000000 6D736478")), box("sidx", new byte[32]), Fmp4.emsg(0, 90_000), Fmp4.emsg(1, 1000),
          box("prft", new byte[24]), moof, mdat, box("free")));
    }

    @Test
    void sizesOf64Bits() {
      byte[] longer = Fmp4.moof(traf(1, 0L, pictures()).shift(8));
      clean(media(VIDEO, longer, Fmp4.wide(mdat)));
      clean(media(VIDEO, Fmp4.wide(longer), mdat));
      clean(header(join(Fmp4.ftyp("iso6"), Fmp4.wide(Fmp4.moov(video(1))))));
    }

    @Test
    void theLastBoxMayGoOnToTheEnd() {
      clean(media(VIDEO, moof, Fmp4.endless(mdat)));
    }

    @Test
    void cutOff() {
      byte[] all = join(moof, mdat);
      only(media(VIDEO, Arrays.copyOf(all, all.length - 1)), Severity.ERROR, "FMP4_BOX_BROKEN", "the 'mdat' box at byte " + moof.length + " says that it has "
          + mdat.length + " bytes, but there are only " + (mdat.length - 1));
      only(media(VIDEO, all, new byte[5]), Severity.ERROR, "FMP4_BOX_BROKEN", "after " + all.length + " of " + (all.length + 5) + " bytes");
      only(media(VIDEO, all, new byte[50]), Severity.ERROR, "FMP4_BOX_BROKEN", "isn't a box");
    }

    /** What is behind the cut isn't missing for another reason. */
    @Test
    void cutOffInsideOfTheFragment() {
      only(media(VIDEO, Arrays.copyOf(moof, 60)), Severity.ERROR, "FMP4_BOX_BROKEN", "the 'moof' box at byte 0");
    }

    @Test
    void anInvalidSizeOf64Bits() {
      only(media(VIDEO, moof, mdat, u32(1), DrmMedia.ascii("free"), hex("FFFFFFFFFFFFFFFF")), Severity.ERROR, "FMP4_BOX_BROKEN", "'free'");
      only(media(VIDEO, moof, mdat, u32(1), DrmMedia.ascii("free"), u32(0), u32(3)), Severity.ERROR, "FMP4_BOX_BROKEN", "isn't a box");
    }

    /** Sample entries may end with zeros that aren't a box. */
    @Test
    void paddingInASampleEntry() {
      clean(header(init(video(1, DrmMedia.entry("vide", "avc1", Fmp4.avcC(true), u32(0))))));
      clean(header(init(Fmp4.track(1, "text", 1000, 0, DrmMedia.entry("text", "wvtt", box("vttC", DrmMedia.ascii("WEBVTT")))))));
    }

    @Test
    void noFragment() {
      only(media(VIDEO, mdat), Severity.ERROR, "FMP4_NO_FRAGMENT", "no 'moof' box");
      only(media(VIDEO, VIDEO, mdat), Severity.ERROR, "FMP4_NO_FRAGMENT", "a whole MP4 file");
      only(media(VIDEO, box("moof", box("mfhd", u32(0), u32(1))), mdat), Severity.ERROR, "FMP4_NO_FRAGMENT", "no 'traf' box");
    }

    /** A frame in each chunk, as for low latency, gives thousands of boxes. That is no reason to call the rest broken. */
    @Test
    void aMinuteOfVeryShortChunks() {
      List<byte[]> chunks = new ArrayList<>();
      for (int i = 0; i < 3600; i++) {
        chunks.add(fragment(traf(1, i * 1500L, new Sample(1500, i == 0 ? KEY : DELTA, 0, i == 0 ? idr() : predicted()))));
      }
      clean(media(VIDEO, chunks.toArray(byte[][]::new)));
    }
  }

  // ---------------------------------------------------------------- tracks and times

  @Nested
  class TracksAndTimes {

    @Test
    void anUnknownTrack() {
      only(media(VIDEO, fragment(traf(2, 0L, pictures()))), Severity.ERROR, "FMP4_TRACK_UNKNOWN", "samples for track 2, but the initialization section "
          + "describes only track 1");
      only(media(BOTH, fragment(traf(1, 0L, pictures()), traf(7, 0L, sound()))), Severity.ERROR, "FMP4_TRACK_UNKNOWN", "describes 2 others");
    }

    @Test
    void aTrackWithoutSamplesHere() {
      clean(media(BOTH, fragment(traf(2, 0L, sound()))));
      clean(media(BOTH, fragment(traf(1, 0L, pictures()), traf(2, 0L))));
    }

    @Test
    void withoutATime() {
      only(media(VIDEO, fragment(traf(1, null, pictures()))), Severity.ERROR, "FMP4_TIME_MISSING", "no 'tfdt' box");
    }

    @Test
    void timesOf32And64Bits() {
      long late = (1L << 32) - 9000; // the next fragment needs 64 bits
      clean(media(VIDEO, fragment(traf(1, late, pictures()).narrow()), fragment(traf(1, late + 9000, pictures()))));
      clean(media(VIDEO, fragment(traf(1, 1L << 40, pictures())), fragment(traf(1, (1L << 40) + 9000, pictures()))));
    }

    @Test
    void chunksThatFollowEachOther() {
      clean(media(VIDEO, fragment(traf(1, 0L, pictures())), fragment(traf(1, 9000L, delta(predicted()))), fragment(traf(1, 12_000L, delta(predicted())))));
      clean(media(VIDEO, fragment(traf(1, 0L, pictures())), fragment(traf(1, 9100L, pictures())))); // 1.1 ms: rounded
      clean(media(BOTH, fragment(traf(1, 0L, pictures())), fragment(traf(2, 0L, sound())), fragment(traf(1, 9000L, pictures())),
          fragment(traf(2, 4800L, sound()))));
    }

    @Test
    void chunksThatDoNot() {
      only(media(VIDEO, fragment(traf(1, 0L, pictures())), fragment(traf(1, 9900L, pictures()))), Severity.WARNING, "FMP4_TIME_GAP",
          "A fragment inside this segment starts 0.010s after the video before it ends");
      only(media(BOTH, fragment(traf(2, 4800L, sound())), fragment(traf(2, 4800L, sound()))), Severity.WARNING, "FMP4_TIME_GAP",
          "starts 0.100s before the audio before it ends");
    }

    @Test
    void severalPartsForOneTrack() {
      clean(media(VIDEO, fragment(traf(1, 0L, pictures()), traf(1, 9000L, pictures()))));
      only(media(VIDEO, fragment(traf(1, 0L, pictures()), traf(1, 0L, pictures()))), Severity.WARNING, "FMP4_TIME_GAP", "0.100s before");
    }

    /** Then nobody knows where the next fragment should begin. */
    @Test
    void unknownDurations() {
      Sample[] unknown = {new Sample(0, KEY, 0, idr()), new Sample(0, DELTA, 0, predicted())};
      clean(media(VIDEO, fragment(traf(1, 0L, unknown)), fragment(traf(1, 500_000L, unknown))));
    }

    /** Subtitles have nothing to say most of the time. */
    @Test
    void sparseSubtitles() {
      byte[] init = init(Fmp4.track(1, "text", 1000, 0, DrmMedia.entry("text", "wvtt")));
      Sample cue = new Sample(500, KEY, 0, box("vtte"));
      clean(media(init, fragment(traf(1, 0L, cue)), fragment(traf(1, 4000L, cue))));
      clean(media(init, fragment(traf(1, 0L))));
    }
  }

  // ---------------------------------------------------------------- how long it lasts

  /** {@link Mp4File#seconds}. {@link Fmp4#pictures()} and {@link Fmp4#sound()} last a tenth of a second. */
  @Nested
  class Seconds {

    private static Double seconds(byte[] init, byte[]... segment) {
      Mp4File header = Mp4File.init(init);
      return new Mp4File(join(segment), header).seconds(header);
    }

    private static void lasts(double expected, byte[] init, byte[]... segment) {
      Double found = seconds(init, segment);
      assertNotNull(found);
      assertEquals(expected, found, 1e-9);
    }

    @Test
    void severalFragments() {
      lasts(0.1, VIDEO, fragment(traf(1, 0L, pictures())));
      lasts(0.2, VIDEO, fragment(traf(1, 900_000L, pictures())), fragment(traf(1, 909_000L, pictures())));
      lasts(0.2, VIDEO, fragment(traf(1, 9000L, pictures())), fragment(traf(1, 0L, pictures())));
      lasts(0.2, VIDEO, fragment(traf(1, 0L, pictures()), traf(1, 9000L, pictures())));
      lasts(0.3, VIDEO, fragment(traf(1, 0L, pictures())), fragment(traf(1, 18_000L, pictures()))); // with a gap
    }

    /** Each track has its own units. Subtitles may last longer than what they belong to. */
    @Test
    void theLongestTrack() {
      lasts(0.1, BOTH, fragment(traf(1, 0L, pictures()), traf(2, 0L, sound())));
      lasts(0.2, BOTH, fragment(traf(1, 0L, pictures()), traf(2, 0L, sound())), fragment(traf(2, 4800L, sound())));
      lasts(0.1, BOTH, fragment(traf(1, 0L, pictures()))); // the other one has nothing here
      byte[] subtitles = init(video(1), Fmp4.track(2, "text", 1000, 0, DrmMedia.entry("text", "stpp")));
      lasts(0.1, subtitles, fragment(traf(1, 0L, pictures()), traf(2, 0L, new Sample(60_000, KEY, 0, new byte[9]))));
    }

    /** Then the samples follow those before them. */
    @Test
    void withoutATime() {
      lasts(0.2, VIDEO, fragment(traf(1, null, pictures())), fragment(traf(1, null, pictures())));
      lasts(0.2, VIDEO, fragment(traf(1, 900_000L, pictures())), fragment(traf(1, null, pictures())));
      assertNull(seconds(VIDEO, fragment(traf(1, null, pictures())), fragment(traf(1, 900_000L, pictures()))), "the first could begin anywhere");
    }

    @Test
    void whenTheBoxesDoNotSayIt() {
      byte[] good = fragment(traf(1, 0L, pictures()));
      assertNull(seconds(VIDEO), "no fragment");
      assertNull(seconds(VIDEO, box("mdat", new byte[20])), "no fragment");
      assertNull(seconds(VIDEO, fragment(traf(7, 0L, pictures()))), "another track");
      assertNull(seconds(VIDEO, good, fragment(traf(1, 9000L, key(idr()), new Sample(0, DELTA, 0, predicted())))), "a sample without a duration");
      assertNull(seconds(VIDEO, Arrays.copyOf(good, good.length - 1)), "cut off in the media data");
      assertNull(seconds(VIDEO, good, Arrays.copyOf(good, 40)), "cut off in the second fragment");
    }

    @Test
    void withoutUnits() {
      byte[] none = Fmp4.track(1, "vide", 0, 0, Fmp4.avc("avc1", true));
      assertNull(seconds(init(none), fragment(traf(1, 0L, pictures()))));
      lasts(0.1, init(none, Fmp4.audio(2)), fragment(traf(1, 0L, pictures()), traf(2, 0L, sound())));
    }
  }

  // ---------------------------------------------------------------- where the samples are

  @Nested
  class Positions {

    @Test
    void severalRuns() {
      Traf two = traf(1, 0L, key(idr()), delta(predicted())).run(true, delta(predicted()));
      clean(media(VIDEO, fragment(two)));
      Traf follows = traf(1, 0L, key(idr()), delta(predicted())).run(false, delta(predicted()));
      clean(media(VIDEO, fragment(follows)));
      clean(media(BOTH, fragment(traf(1, 0L, key(idr())).run(false, delta(predicted())), traf(2, 0L, sound()))));
    }

    /** Without a position, the samples would begin where the fragment does. */
    @Test
    void noPositionAtAll() {
      Finding f = single(media(VIDEO, fragment(traf(1, 0L).run(false, pictures()))), "FMP4_SAMPLES_OUTSIDE");
      assertTrue(f.message().contains("samples of track 1 are said to be at bytes 0 to "), f.message());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, -8, 100_000})
    void wrongPositions(int shift) {
      List<Finding> found = media(VIDEO, fragment(traf(1, 0L, pictures()).shift(shift)));
      assertTrue(codes(found).contains("FMP4_SAMPLES_OUTSIDE"), describe(found));
    }

    @Test
    void beforeTheSegment() {
      byte[] segment = fragment(traf(1, 0L, pictures()));
      List<Finding> found = media(VIDEO, Fmp4.put(segment, Fmp4.at(segment, "moof/traf/trun") + 16, u32(-50)));
      assertEquals(List.of("FMP4_SAMPLES_OUTSIDE"), codes(found), describe(found));
    }

    @Test
    void aPositionThatIsTooLargeForANumber() {
      byte[] segment = join(box("styp", hex("6D736478 00000000")), fragment(traf(1, 0L, pictures())));
      List<Finding> found = media(VIDEO, Fmp4.put(segment, Fmp4.at(segment, "moof/traf/trun") + 16, u32(0x7FFFFFFF)));
      assertEquals(List.of("FMP4_SAMPLES_OUTSIDE"), codes(found), describe(found));
    }

    @Test
    void withoutMediaData() {
      only(media(VIDEO, Fmp4.moof(traf(1, 0L, pictures()))), Severity.ERROR, "FMP4_SAMPLES_OUTSIDE", "no media data ('mdat') there");
    }

    /** Media data may come before its fragment. */
    @Test
    void mediaDataBeforeTheFragment() {
      byte[] media = Fmp4.media(traf(1, 0L, pictures()));
      int behind = Fmp4.moof(traf(1, 0L, pictures())).length + 8;
      clean(media(VIDEO, box("free", new byte[20]), box("mdat", media), Fmp4.moof(traf(1, 0L, pictures()).shift(-behind - media.length))));
    }

    @Test
    void positionsInAFile() {
      only(media(VIDEO, fragment(traf(1, 0L, pictures()).flags(0x000001))), Severity.ERROR, "FMP4_ADDRESSING_INVALID", "base-data-offset");
    }

    /** With one track, the positions count from the fragment anyway. */
    @Test
    void oneTrackWithoutTheFlag() {
      clean(media(VIDEO, fragment(traf(1, 0L, pictures()).flags(0))));
    }

    @Test
    void severalTracksWithoutTheFlag() {
      List<Finding> found = media(BOTH, fragment(traf(1, 0L, pictures()).flags(0), traf(2, 0L, sound()).flags(0)));
      only(found, Severity.ERROR, "FMP4_ADDRESSING_INVALID", "default-base-is-moof");
    }
  }

  // ---------------------------------------------------------------- encryption

  @Nested
  class Encryption {

    private final byte[] cenc = init(video(1, DrmMedia.encryptedVideo("cenc", DrmMedia.KEY_A)));
    private final Sample[] noise = {key(new byte[50]), delta(new byte[20])};

    @Test
    void withoutVectors() {
      only(media(cenc, fragment(traf(1, 0L, noise))), Severity.ERROR, "FMP4_ENCRYPTION_DATA_MISSING", "neither a 'senc' box");
      only(media(cenc, fragment(traf(1, 0L, noise).with(box("saiz", new byte[9])))), Severity.ERROR, "FMP4_ENCRYPTION_DATA_MISSING", "'saiz' and 'saio'");
    }

    @Test
    void withVectors() {
      clean(media(cenc, fragment(traf(1, 0L, noise).with(box("senc", u32(0), u32(2), new byte[16])))));
      clean(media(cenc, fragment(traf(1, 0L, noise).with(box("saiz", new byte[9]), box("saio", new byte[12])))));
      clean(media(cenc, fragment(traf(1, 0L, noise).with(box("uuid", hex("A2394F52 5A9B 4F14 A244 6C427C648DF4"), new byte[24])))));
      clean(media(cenc, fragment(traf(1, 0L))));
    }

    /** With cbcs, all samples usually share one vector, which is in the initialization section. */
    @Test
    void aConstantVector() {
      clean(media(init(video(1, DrmMedia.encryptedVideo("cbcs", DrmMedia.KEY_A))), fragment(traf(1, 0L, noise))));
    }

    /** Groups can say that their samples are clear or have a constant vector. */
    @Test
    void keyGroups() {
      clean(media(cenc, fragment(traf(1, 0L, noise).with(DrmMedia.keyGroups(DrmMedia.KEY_B)))));
      only(media(cenc, fragment(traf(1, 0L, noise).with(Fmp4.roll()))), Severity.ERROR, "FMP4_ENCRYPTION_DATA_MISSING", "track 1");
    }

    @Test
    void aClearTrack() {
      clean(media(VIDEO, fragment(traf(1, 0L, pictures()))));
    }

    @Test
    void encryptedPicturesAreNotLookedInto() {
      byte[] init = init(video(1, DrmMedia.entry("vide", "encv", Fmp4.avcC(true), DrmMedia.sinf("avc1", "cbcs", DrmMedia.tenc(DrmMedia.KEY_A, 0x19)))));
      clean(media(init, fragment(traf(1, 0L, noise))));
      only(media(VIDEO, fragment(traf(1, 0L, key(hex("FF FF FF FF 00"))))), Severity.ERROR, "FMP4_NAL_LENGTHS_WRONG", "don't add up");
    }
  }

  // ---------------------------------------------------------------- pictures

  @Nested
  class Pictures {

    private byte[] with(String format, boolean sets) {
      return init(video(1, format.startsWith("a") ? Fmp4.avc(format, sets) : Fmp4.hevc(format, sets)));
    }

    @Test
    void startCodes() {
      byte[] picture = idr();
      System.arraycopy(u32(1), 0, picture, 0, 4);
      only(media(VIDEO, fragment(traf(1, 0L, key(picture)))), Severity.ERROR, "FMP4_NAL_LENGTHS_WRONG", "start codes");
    }

    @Test
    void lengthsThatAreTooLarge() {
      only(media(VIDEO, fragment(traf(1, 0L, key(Arrays.copyOf(idr(), 40))))), Severity.ERROR, "FMP4_NAL_LENGTHS_WRONG", "don't add up");
      only(media(VIDEO, fragment(traf(1, 0L, key(join(idr(), new byte[3]))))), Severity.ERROR, "FMP4_NAL_LENGTHS_WRONG", "don't add up");
    }

    @Test
    void severalUnitsInAPicture() {
      clean(media(VIDEO, fragment(traf(1, 0L, key(join(nal("09 10", 2), nal("06 05", 20), idr(), idr()))))));
    }

    @Test
    void parameterSets() {
      only(media(with("avc1", false), fragment(traf(1, 0L, pictures()))), Severity.ERROR, "FMP4_PARAMETER_SETS_MISSING", "(avc1)");
      only(media(with("avc3", false), fragment(traf(1, 0L, pictures()))), Severity.ERROR, "FMP4_PARAMETER_SETS_MISSING", "which allows them in the pictures");
      only(media(with("hvc1", false), fragment(traf(1, 0L, key(nal("26 01", 50))))), Severity.ERROR, "FMP4_PARAMETER_SETS_MISSING", "(hvc1)");
      clean(media(with("avc3", false), fragment(traf(1, 0L, key(join(sps(), idr())), delta(predicted())))));
      clean(media(with("hev1", false), fragment(traf(1, 0L, key(join(nal("42 01", 20), nal("26 01", 50)))))));
      clean(media(with("hvc1", true), fragment(traf(1, 0L, key(nal("26 01", 50)), delta(nal("02 01", 30))))));
    }

    @Test
    void markedAsKeyFramesButNot() {
      only(media(VIDEO, fragment(traf(1, 0L, key(idr()), key(predicted()), key(predicted())))), Severity.WARNING, "FMP4_KEY_FRAME_FLAG_WRONG", "2 picture(s)");
      only(media(with("hvc1", true), fragment(traf(1, 0L, key(nal("26 01", 50)), key(nal("02 01", 30))))), Severity.WARNING, "FMP4_KEY_FRAME_FLAG_WRONG",
          "1 picture(s)");
    }

    @Test
    void theFirstOneIsNotMarked() {
      only(media(VIDEO, fragment(traf(1, 0L, delta(idr()), delta(predicted())))), Severity.WARNING, "FMP4_KEY_FRAME_FLAG_WRONG", "starts with a key frame");
      clean(media(VIDEO, fragment(traf(1, 0L, key(idr()), delta(idr()))))); // later, it is only a missed chance
      clean(media(VIDEO, fragment(traf(1, 0L, delta(predicted()))))); // a part that doesn't begin with a key frame
    }

    /** With open GOPs, players can start at pictures that aren't IDR. */
    @Test
    void openGops() {
      clean(media(VIDEO, fragment(traf(1, 0L, key(intra()), delta(predicted())))));
      clean(media(with("hvc1", true), fragment(traf(1, 0L, key(nal("2A 01", 50)), delta(nal("12 01", 30)))))); // CRA with RASL
    }

    /** A sample that only has other units, such as captions, isn't wrong. */
    @Test
    void noPictureInIt() {
      clean(media(VIDEO, fragment(traf(1, 0L, key(nal("06 05", 20))))));
      clean(media(VIDEO, fragment(traf(1, 0L, key(idr()), new Sample(3000, DELTA, 0, new byte[0])))));
    }

    @Test
    void otherCodecsAreNotLookedInto() {
      byte[] av1 = init(video(1, DrmMedia.entry("vide", "av01", box("av1C", hex("81000C00")))));
      clean(media(av1, fragment(traf(1, 0L, key(new byte[30]), delta(new byte[9])))));
    }

    @Test
    void inTheSecondTrack() {
      byte[] init = init(Fmp4.audio(1), video(2));
      clean(media(init, fragment(traf(1, 0L, sound()), traf(2, 0L, pictures()))));
      only(media(init, fragment(traf(1, 0L, sound()), traf(2, 0L, key(idr()), key(predicted())))), Severity.WARNING, "FMP4_KEY_FRAME_FLAG_WRONG", "1 picture(s)");
    }
  }
}
