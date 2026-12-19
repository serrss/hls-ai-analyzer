package ai.hlsanalyzer.validate;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.Splices;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** SCTE-35 messages in whole playlists: live windows, several breaks, ads of a break and variants. */
class SplicePlaylistsTest {

  private static final String INTERSTITIAL = ",CLASS=\"com.apple.hls.interstitial\",X-RESUME-OFFSET=0";
  private static final String ASSET = ",X-ASSET-URI=\"https://ads.example.com/ad1.m3u8\"";

  private static Playlist playlist(boolean ended, String... ranges) {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:8\n#EXT-X-TARGETDURATION:60\n"
        + "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n");
    for (String r : ranges) { // the first is on line 5
      s.append(r.startsWith("#") ? r : "#EXT-X-DATERANGE:" + r).append('\n');
    }
    return Fixtures.parse((s + "#EXTINF:60,\na.ts\n#EXTINF:60,\nb.ts\n#EXTINF:60,\nc.ts" + (ended ? "\n#EXT-X-ENDLIST" : ""))
        .split("\n"));
  }

  private static Playlist live(String... ranges) {
    return playlist(false, ranges);
  }

  private static Playlist vod(String... ranges) {
    return playlist(true, ranges);
  }

  private static void assertClean(Playlist p) {
    List<Finding> f = PlaylistValidator.validate(p);
    assertEquals(List.of(), codes(f), describe(f));
  }

  /** A date range that starts in the given second of the first minute. */
  private static String at(String id, int second) {
    return String.format("ID=\"%s\",START-DATE=\"2026-01-01T00:00:%02dZ\"", id, second);
  }

  private static String out(int event, Double seconds) {
    return ",SCTE35-OUT=" + Splices.insert(event, true, seconds);
  }

  private static String in(int event) {
    return ",SCTE35-IN=" + Splices.insert(event, false, null);
  }

  @Nested
  class LiveWindow {

    @Test
    void aBreakThatHasNotEndedYet() {
      assertClean(live(at("a", 4) + ",PLANNED-DURATION=30" + out(7, 30.0)));
    }

    @Test
    void theStartHasAlreadyLeft() {
      assertClean(live(at("a", 4) + ",DURATION=30" + in(7)));
    }

    @Test
    void theStartHasLeftAndItsEventIsUsedForTheNextBreak() {
      assertClean(live(at("a", 4) + ",DURATION=10" + in(7), at("b", 40) + out(7, 10.0)));
      assertClean(live(at("a", 4) + ",DURATION=10" + in(7), at("b", 40) + out(7, 10.0), "ID=\"b\",DURATION=10" + in(7)));
    }
  }

  @Nested
  class SeveralBreaks {

    @Test
    void theSameEventForEveryBreak() {
      assertClean(vod(at("a", 0) + out(1, 5.0), "ID=\"a\",DURATION=5" + in(1), at("b", 20) + out(1, 5.0),
          "ID=\"b\",DURATION=5" + in(1), at("c", 40) + out(1, 5.0), "ID=\"c\",DURATION=5" + in(1)));
    }

    @Test
    void everyBreakIsCheckedOnItsOwn() {
      List<Finding> f = PlaylistValidator.validate(vod(at("a", 0) + ",PLANNED-DURATION=5,DURATION=5" + out(1, 5.0) + in(1),
          at("b", 20) + ",PLANNED-DURATION=15" + out(2, 5.0), "ID=\"b\",DURATION=5" + in(2), at("c", 40) + out(3, 5.0),
          "ID=\"c\"" + in(3)));
      assertEquals(List.of("SCTE35_DURATION_MISMATCH", "SCTE35_END_WITHOUT_DURATION"), codes(f), describe(f));
      assertEquals(List.of(6, 9), f.stream().map(Finding::line).toList());
    }

    @Test
    void aBreakAndItsAdsShareTheirMessages() {
      String start = Splices.signal(Splices.segmentation(1, 0x34, 60.0), Splices.segmentation(2, 0x30, 30.0));
      String next = Splices.signal(Splices.segmentation(2, 0x31, null), Splices.segmentation(3, 0x30, 30.0));
      String end = Splices.signal(Splices.segmentation(3, 0x31, null), Splices.segmentation(1, 0x35, null));
      assertClean(vod(at("break", 0) + ",PLANNED-DURATION=60,SCTE35-OUT=" + start, at("ad1", 0) + ",PLANNED-DURATION=30,"
          + "SCTE35-OUT=" + start, "ID=\"ad1\",DURATION=30,SCTE35-IN=" + next, at("ad2", 30) + ",PLANNED-DURATION=30,SCTE35-OUT="
          + next, "ID=\"ad2\",DURATION=30,SCTE35-IN=" + end, "ID=\"break\",DURATION=60,SCTE35-IN=" + end));
    }

    @Test
    void theDurationMayBeInTheFirstTag() {
      assertClean(vod(at("a", 4) + ",DURATION=5" + out(7, 5.0), "ID=\"a\"" + in(7)));
    }

    @Test
    void anEncryptedMessageFitsAnywhere() {
      String hidden = Splices.withChecksum("FC3018" + "00" + "8200000000" + "00" + "FFF005" + "A1B2C3D4E5F6A7B8C9DA");
      assertClean(vod(at("a", 4) + ",PLANNED-DURATION=5,DURATION=5,SCTE35-OUT=" + hidden + ",SCTE35-IN=" + hidden));
    }

    @Test
    void aVariableMayHoldTheMessage() {
      assertClean(vod("#EXT-X-DEFINE:NAME=\"splice\",VALUE=\"" + Splices.insert(1, true, 30.0) + "\"",
          at("a", 4) + ",PLANNED-DURATION=30,SCTE35-OUT={$splice}"));
    }

    @Test
    void everythingWrongInOneLine() {
      String start = Splices.insert(7, true, 5.0);
      String changed = start.substring(0, start.length() - 8) + "00000000";
      List<Finding> f = PlaylistValidator.validate(vod(at("a", 4) + ",PLANNED-DURATION=99,SCTE35-OUT=\"" + changed
          + "\",SCTE35-IN=\"" + changed + "\",SCTE35-CMD=\"" + Splices.cancel(3) + "\""));
      assertTrue(f.size() <= 10, describe(f));
      assertTrue(f.stream().allMatch(x -> x.line() == 5 && x.code().startsWith("SCTE35_")), describe(f));
    }
  }

  @Nested
  class Interstitials {

    @Test
    void theBreakAndItsInterstitialCarryTheSameStart() {
      String ad = at("ad", 4) + INTERSTITIAL + ASSET + ",DURATION=30" + out(7, 30.0);
      String end = "ID=\"break\",DURATION=30" + in(7);
      assertClean(vod(at("break", 4) + out(7, 30.0), ad, end));
      assertClean(vod(ad, at("break", 4) + out(7, 30.0), end));
    }

    @Test
    void theMessageOfAnInterstitialIsCheckedToo() {
      List<Finding> f = PlaylistValidator.validate(vod(at("ad", 4) + INTERSTITIAL + ",SCTE35-OUT=0x00"));
      assertEquals(List.of("INTERSTITIAL_ASSET_MISSING", "SCTE35_INVALID"), codes(f).stream().sorted().toList(), describe(f));
    }
  }

  @Nested
  class Variants {

    private List<Finding> compare(Playlist... variants) {
      return DateRangeRules.variants(List.of(variants), "https://example.com/master.m3u8");
    }

    @Test
    void theSameMessagesInEveryVariant() {
      String[] ranges = {at("a", 4) + out(7, 5.0), "ID=\"a\",DURATION=5" + in(7)};
      assertEquals(List.of(), compare(vod(ranges), vod(ranges), vod(at("a", 4) + ",DURATION=5" + in(7) + out(7, 5.0))));
    }

    @Test
    void anotherMessageIsReportedOnce() {
      for (boolean ended : new boolean[] {true, false}) {
        Playlist other = playlist(ended, at("a", 4) + out(8, 5.0));
        List<Finding> f = compare(playlist(ended, at("a", 4) + out(7, 5.0)), other, other);
        assertEquals(List.of("VARIANT_DATERANGES_DIFFER"), codes(f), describe(f));
        assertTrue(f.get(0).message().contains("SCTE35-OUT of \"a\" is not the same"), f.get(0).message());
      }
    }

    @Test
    void aLiveVariantMayAlreadyHaveTheEnd() {
      Playlist started = live(at("a", 4) + out(7, 5.0));
      Playlist over = live(at("a", 4) + out(7, 5.0), "ID=\"a\",DURATION=5" + in(7));
      assertEquals(List.of(), compare(started, over));
      assertEquals(List.of(), compare(over, started));
    }

    @Test
    void theStartMayHaveLeftOnlyOneLiveVariant() {
      Playlist both = live(at("a", 4) + out(7, 5.0), at("a", 4) + ",DURATION=5" + in(7));
      Playlist end = live(at("a", 4) + ",DURATION=5" + in(7));
      assertEquals(List.of(), compare(both, end));
      assertEquals(List.of(), compare(end, both));
    }

    @Test
    void aRecordingMustHaveTheEndInEveryVariant() {
      List<Finding> f = compare(vod(at("a", 4) + out(7, 5.0)), vod(at("a", 4) + out(7, 5.0), "ID=\"a\",DURATION=5" + in(7)));
      assertEquals(List.of("VARIANT_DATERANGES_DIFFER"), codes(f), describe(f));
      assertTrue(f.get(0).message().contains("\"a\" has more attributes"), f.get(0).message());
    }
  }
}
