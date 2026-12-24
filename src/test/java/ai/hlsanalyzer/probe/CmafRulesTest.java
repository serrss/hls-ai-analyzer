package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fmp4.DELTA;
import static ai.hlsanalyzer.testutil.Fmp4.KEY;
import static ai.hlsanalyzer.testutil.Fmp4.cmaf;
import static ai.hlsanalyzer.testutil.Fmp4.delta;
import static ai.hlsanalyzer.testutil.Fmp4.edits;
import static ai.hlsanalyzer.testutil.Fmp4.fragment;
import static ai.hlsanalyzer.testutil.Fmp4.idr;
import static ai.hlsanalyzer.testutil.Fmp4.pictures;
import static ai.hlsanalyzer.testutil.Fmp4.predicted;
import static ai.hlsanalyzer.testutil.Fmp4.sound;
import static ai.hlsanalyzer.testutil.Fmp4.traf;
import static ai.hlsanalyzer.testutil.Fmp4.video;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.Fmp4.Sample;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What CMAF asks for on top of fMP4. */
class CmafRulesTest {

  private static final byte[] VIDEO = cmaf("cmfc", video(1));
  private static final byte[] STRICT = cmaf("cmf2", video(1));
  private static final long[] WHOLE = {0, 6000, 0x10000};

  private static List<Finding> header(byte[] init) {
    return CmafRules.init(Mp4File.init(init), "init");
  }

  private static List<Finding> media(byte[] init, byte[]... segment) {
    Mp4File header = Mp4File.init(init);
    return CmafRules.segment(header, new Mp4File(join(segment), header), "s");
  }

  private static void clean(List<Finding> found) {
    assertEquals(List.of(), codes(found), describe(found));
  }

  private static void only(List<Finding> found, Severity severity, String code, String says) {
    assertEquals(List.of(code), codes(found), describe(found));
    assertEquals(severity, found.get(0).severity());
    assertTrue(found.get(0).message().contains(says), found.get(0).message());
    assertTrue(found.get(0).reference().startsWith("ISO/IEC 23000-19 §"), found.get(0).reference());
  }

  @Nested
  class Header {

    @Test
    void brands() {
      assertEquals("cmfc", CmafRules.brand(Mp4File.init(VIDEO)));
      assertEquals("cmf2", CmafRules.brand(Mp4File.init(STRICT)));
      assertEquals("cmf2", CmafRules.brand(Mp4File.init(Fmp4.ftyp("cmfc", "cmf2"))));
      assertNull(CmafRules.brand(Mp4File.init(Fmp4.init(video(1)))));
      assertNull(CmafRules.brand(null));
      clean(header(VIDEO));
      clean(header(STRICT));
      clean(header(cmaf("cmfc", Fmp4.audio(1))));
      only(header(Fmp4.init(video(1))), Severity.WARNING, "CMAF_BRAND_MISSING", "neither the brand 'cmfc' nor 'cmf2', but iso6");
    }

    @Test
    void severalTracks() {
      only(header(cmaf("cmfc", video(1), Fmp4.audio(2))), Severity.ERROR, "CMAF_SEVERAL_TRACKS", "2 tracks (video, audio)");
      only(header(cmaf("cmfc", Fmp4.audio(1), Fmp4.audio(2))), Severity.ERROR, "CMAF_SEVERAL_TRACKS", "one in each file.");
    }

    @Test
    void theOrderOfTheBoxes() {
      byte[] ftyp = Fmp4.ftyp("iso6", "cmfc");
      byte[] moov = Fmp4.moov(video(1));
      byte[] defaults = box("mvex", DrmMedia.trex(1, 1));
      only(header(join(moov, ftyp)), Severity.ERROR, "CMAF_HEADER_INVALID", "'ftyp' must be the first box");
      only(header(join(ftyp, moov, moov)), Severity.ERROR, "CMAF_HEADER_INVALID", "more than one 'moov'");
      only(header(join(ftyp, box("moov", video(1), Fmp4.mvhd(0), defaults))), Severity.ERROR, "CMAF_HEADER_INVALID", "'mvhd' must be the first box");
      only(header(join(ftyp, moov, box("udta"))), Severity.ERROR, "CMAF_HEADER_INVALID", "metadata");
      clean(header(join(ftyp, box("moov", Fmp4.mvhd(0), defaults, video(1), box("udta")))));
      clean(header(join(ftyp, box("free"), moov)));
    }

    /** That there is no moov is a mistake of its own. */
    @Test
    void withoutMoov() {
      clean(header(Fmp4.ftyp("cmfc")));
    }

    @Test
    void editLists() {
      byte[] entry = Fmp4.avc("avc1", true);
      clean(header(cmaf("cmfc", video(1, entry, edits(WHOLE)))));
      clean(header(cmaf("cmf2", Fmp4.track(1, "soun", Fmp4.AUDIO, 0, DrmMedia.clearAudio(), edits(WHOLE)))));
      only(header(cmaf("cmf2", video(1, entry, edits(WHOLE)))), Severity.ERROR, "CMAF_EDIT_LIST_INVALID", "'cmf2' doesn't allow");
      only(header(cmaf("cmfc", video(1, entry, edits(new long[] {100, -1, 0x10000}, WHOLE)))), Severity.WARNING, "CMAF_EDIT_LIST_INVALID", "2 entries");
      only(header(cmaf("cmfc", video(1, entry, edits(WHOLE), edits(WHOLE)))), Severity.WARNING, "CMAF_EDIT_LIST_INVALID", "several lists");
      only(header(cmaf("cmfc", video(1, entry, edits(new long[] {0, 0, 0x20000})))), Severity.WARNING, "CMAF_EDIT_LIST_INVALID", "rate must be 1");
      only(header(cmaf("cmfc", video(1, entry, edits(new long[] {9000, 0, 0x10000})))), Severity.WARNING, "CMAF_EDIT_LIST_INVALID", "duration must be 0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"cenc", "cbcs", "cens", "cbc1"})
    void encryption(String scheme) {
      List<Finding> found = header(cmaf("cmfc", video(1, DrmMedia.encryptedVideo(scheme, DrmMedia.KEY_A))));
      if (scheme.equals("cenc") || scheme.equals("cbcs")) {
        clean(found);
      } else {
        only(found, Severity.ERROR, "CMAF_ENCRYPTION_INVALID", "encrypted with '" + scheme + "'");
      }
    }
  }

  @Nested
  class Segments {

    private final byte[] mdat = box("mdat", Fmp4.media(traf(1, 0L, pictures())));

    private void invalid(byte[] segment, String says) {
      only(media(VIDEO, segment), Severity.ERROR, "CMAF_FRAGMENT_INVALID", says);
    }

    @Test
    void valid() {
      byte[] segment = fragment(traf(1, 0L, pictures()));
      clean(media(VIDEO, segment));
      clean(media(STRICT, segment));
      clean(media(VIDEO, box("styp", DrmMedia.ascii("cmfs"), new byte[4]), box("prft", new byte[24]), segment));
      clean(media(cmaf("cmfc", Fmp4.audio(1)), fragment(traf(1, 0L, sound()))));
    }

    /** Chunks for low latency: only the first one needs a key frame. */
    @Test
    void chunks() {
      clean(media(VIDEO, fragment(traf(1, 0L, pictures())), fragment(traf(1, 9000L, delta(predicted()))), fragment(traf(1, 12_000L, delta(predicted())))));
    }

    @Test
    void fragments() {
      byte[] moof = Fmp4.moof(traf(1, 0L, pictures()));
      invalid(moof, "no 'mdat' box behind 'moof'");
      invalid(join(moof, mdat, box("mdat")), "2 'mdat' boxes");
      invalid(join(moof, fragment(traf(1, 9000L, pictures()))), "no 'mdat'");
      invalid(fragment(traf(1, 0L, pictures()), traf(1, 9000L, pictures())), "2 'traf' boxes for one track");
      invalid(fragment(traf(1, 0L, pictures()).flags(0)), "default-base-is-moof");
      invalid(fragment(traf(1, 0L, Fmp4.key(idr())).run(false, delta(predicted()))), "data-offset-present");
      invalid(fragment(traf(1, 0L, pictures()).version(2)), "'trun' has version 2");
      clean(media(VIDEO, fragment(traf(1, 0L, Fmp4.key(idr())).run(true, delta(predicted())))));
    }

    /** Several tracks are reported once, for the header. */
    @Test
    void severalTracks() {
      clean(media(cmaf("cmfc", video(1), Fmp4.audio(2)), fragment(traf(1, 0L, pictures()), traf(2, 0L, sound()))));
    }

    @Test
    void withoutAKeyFrame() {
      only(media(VIDEO, fragment(traf(1, 0L, delta(predicted()), Fmp4.key(idr())))), Severity.ERROR, "CMAF_SEGMENT_NO_KEY_FRAME", "doesn't start with a key frame");
      clean(media(cmaf("cmfc", Fmp4.audio(1)), fragment(traf(1, 0L, new Sample(1024, DELTA, 0, new byte[9])))));
    }

    @Test
    void whenTheFirstPictureIsShown() {
      Sample[] late = {new Sample(3000, KEY, 6000, idr()), new Sample(3000, DELTA, 6000, predicted())};
      Sample[] reordered = {new Sample(3000, KEY, 0, idr()), new Sample(3000, DELTA, 3000, predicted()), new Sample(3000, DELTA, -3000, predicted())};
      only(media(VIDEO, fragment(traf(1, 0L, late))), Severity.WARNING, "CMAF_COMPOSITION_INVALID", "0.067s after the time of its fragment");
      Sample[] early = {new Sample(3000, KEY, -900, idr())};
      only(media(VIDEO, fragment(traf(1, 0L, early))), Severity.WARNING, "CMAF_COMPOSITION_INVALID", "0.010s before");
      clean(media(VIDEO, fragment(traf(1, 0L, reordered))));
      clean(media(cmaf("cmfc", video(1, Fmp4.avc("avc1", true), edits(WHOLE))), fragment(traf(1, 0L, late))));
      clean(media(VIDEO, fragment(traf(1, 0L, new Sample(3000, KEY, 90, idr()))))); // rounded
    }

    @Test
    void versionOfTheRun() {
      only(media(STRICT, fragment(traf(1, 0L, pictures()).version(0))), Severity.ERROR, "CMAF_COMPOSITION_INVALID", "needs version 1");
      clean(media(VIDEO, fragment(traf(1, 0L, pictures()).version(0))));
      clean(media(cmaf("cmf2", Fmp4.audio(1)), fragment(traf(1, 0L, sound()).version(0))));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void eventMessages(int version) {
      byte[] segment = fragment(traf(1, 0L, pictures()));
      clean(media(VIDEO, Fmp4.emsg(version, Fmp4.VIDEO), segment));
      only(media(VIDEO, Fmp4.emsg(version, Fmp4.VIDEO), Fmp4.emsg(version, 1000), segment), Severity.WARNING, "CMAF_EVENT_TIMESCALE",
          "counts 1000 units per second, and the track 90000");
    }

    /** These have a finding of {@link Mp4Rules}. */
    @Test
    void nothingToSay() {
      clean(media(VIDEO, mdat));
      clean(media(VIDEO, box("moof", box("mfhd", new byte[8])), mdat));
      clean(CmafRules.segment(null, new Mp4File(fragment(traf(1, 0L, pictures())), null), "s"));
      clean(media(VIDEO, fragment(traf(9, 0L, pictures()))));
    }
  }
}
