package ai.hlsanalyzer.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.Splices;
import ai.hlsanalyzer.watch.LiveWatcher;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class SpliceFalsePositivesTest {

  private static List<Finding> check(String... lines) {
    return PlaylistValidator.validate(Fixtures.parse(("#EXTM3U\n#EXT-X-VERSION:8\n#EXT-X-TARGETDURATION:60\n"
        + "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n" + String.join("\n", lines) + "\n#EXTINF:60,\na.ts\n#EXTINF:60,\nb.ts\n#EXTINF:60,\nc.ts").split("\n")));
  }

  private static String at(String id, int second, String rest) {
    return String.format("#EXT-X-DATERANGE:ID=\"%s\",START-DATE=\"2026-01-01T00:00:%02dZ\",%s", id, second, rest);
  }

  private static String out(int event) {
    return "SCTE35-OUT=" + Splices.insert(event, true, 5.0);
  }

  private static String in(int event) {
    return "DURATION=5,SCTE35-IN=" + Splices.insert(event, false, null);
  }

  private static void assertClean(String... lines) {
    List<Finding> f = check(lines);
    assertEquals(List.of(), Fixtures.codes(f), Fixtures.describe(f));
  }

  @Test
  void aVariableOfTheMasterPlaylistIsNotCheckedWithoutIt() {
    assertEquals(List.of("VARIABLE_NOT_AVAILABLE"),
        Fixtures.codes(check("#EXT-X-DEFINE:IMPORT=\"splice\"", at("a", 4, "SCTE35-OUT={$splice}"))));
  }

  @Test
  void onlyTheDurationsOfWhatStartsAreAnnounced() {
    assertClean(at("a", 4, "PLANNED-DURATION=30,SCTE35-OUT=" + Splices.signal(Splices.segmentation(1, 0x31, 0.0),
        Splices.segmentation(2, 0x30, null))));
  }

  @Test
  void theDurationOfAProgramIsNotThatOfTheBreak() {
    assertClean(at("a", 4, "PLANNED-DURATION=30,SCTE35-OUT=" + Splices.signal(Splices.segmentation(1, 0x10, 3600.0),
        Splices.segmentation(2, 0x34, null))));
  }

  @Test
  void aBreakWithoutADurationWhoseFirstAdHasOne() {
    assertClean(at("a", 4, "PLANNED-DURATION=120,SCTE35-OUT=" + Splices.signal(Splices.segmentation(1, 0x34, null),
        Splices.segmentation(2, 0x30, 30.0))));
  }

  @Test
  void theEndBelongsToTheLatestBreakWithItsEvent() {
    List<Finding> f = Fixtures.withCode(check(at("a", 0, "DURATION=5," + out(7)), at("b", 20, out(7)), at("c", 20, in(7))),
        "SCTE35_PAIR_SPLIT");
    assertEquals(1, f.size());
    assertTrue(f.get(0).message().contains("starts in \"b\" (line 6)"), f.get(0).message());
  }

  @Test
  void aBreakThatIsOverIsNotEndedAgain() {
    assertClean(at("a", 0, "DURATION=5," + out(7)), at("b", 40, in(7)));
  }

  @Test
  void anEndBeforeTheStartBelongsToAnEarlierBreak() {
    assertClean(at("b", 40, out(7)), at("a", 4, in(7)));
  }

  @Test
  void anAdWhoseStartHasLeftWhileTheBreakGoesOn() {
    assertClean(at("break", 0, "SCTE35-OUT=" + Splices.signal(Splices.segmentation(1, 0x34, 60.0), Splices.segmentation(2, 0x30, 30.0))),
        at("ad1", 0, "DURATION=30,SCTE35-IN=" + Splices.signal(Splices.segmentation(2, 0x31, null), Splices.segmentation(3, 0x30, 30.0))));
  }

  @Test
  void interstitialsNeedTheirOwnIds() {
    String ad = "CLASS=\"com.apple.hls.interstitial\",X-RESUME-OFFSET=0,X-ASSET-URI=\"https://ads.example.com/1.m3u8\",";
    assertClean(at("ad", 4, ad + out(7)), at("break", 4, in(7)));
  }

  @Test
  void eventsOfTheTwoCommandsAreCountedSeparately() {
    assertClean(at("a", 0, out(1)), at("b", 20, "DURATION=5,SCTE35-IN=" + Splices.signal(Splices.segmentation(1, 0x35, null))));
  }

  @Test
  void aMissingIdIsNotCalledNull() {
    List<Finding> f = check("#EXT-X-DATERANGE:START-DATE=\"2026-01-01T00:00:04Z\"," + out(7), at("b", 4, in(7)));
    assertFalse(f.toString().contains("\"null\""), Fixtures.describe(f));
  }

  @Test
  void aKnownSplitPairThatMovesWithTheWindowHasNotAppeared() {
    String head = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:";
    String pair = at("a", 10, out(7)) + "\n#EXTINF:6,\ns1.ts\n" + at("b", 10, in(7)) + "\n#EXTINF:6,\ns2.ts\n#EXTINF:6,\ns3.ts\n";
    String first = head + "0\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n#EXTINF:6,\ns0.ts\n" + pair;
    String second = head + "1\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:06Z\n" + pair + "#EXTINF:6,\ns4.ts\n";
    AtomicInteger loads = new AtomicInteger();
    AtomicLong clock = new AtomicLong();
    MapFetcher net = new MapFetcher().respond("http://example.com/live.m3u8", c -> new Response(c.uri(), c.uri(), 200,
        (loads.getAndIncrement() == 0 ? first : second).getBytes(StandardCharsets.UTF_8), MapFetcher.M3U8, 1, false));
    List<Finding> f = new LiveWatcher(net, null, clock::addAndGet, clock::get)
        .watch(URI.create("http://example.com/live.m3u8"), Duration.ofSeconds(9)).findings();
    assertEquals(List.of(), Fixtures.codes(f), Fixtures.describe(f));
  }
}
