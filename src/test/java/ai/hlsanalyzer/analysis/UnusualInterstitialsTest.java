package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions.VariantMode;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.report.ReportRenderer;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Ads that are valid but unusual, that lead in circles, or that are made to keep the analyzer busy. */
class UnusualInterstitialsTest {

  private static final String MAIN = "https://example.com/v/index.m3u8";
  private static final String LIST = "https://ads.example.com/list.json";
  private static final String AD1 = "https://ads.example.com/ad1.m3u8";
  private static final String AD2 = "https://ads.example.com/ad2.m3u8";
  private static final String STREAM = "#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"";

  private final MapFetcher net = new MapFetcher().ok(AD1, asset(10)).ok(AD2, asset(5));

  private static String asset(int seconds) {
    return lines("#EXTM3U", "#EXT-X-TARGETDURATION:" + seconds, "#EXTINF:" + seconds + ",", "ad.ts", "#EXT-X-ENDLIST");
  }

  private static String tag(String id, String attributes) {
    return "#EXT-X-DATERANGE:ID=\"" + id + "\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T00:00:04Z\","
        + "X-RESUME-OFFSET=0," + attributes + "\n";
  }

  /** A recording of 30 seconds. {@code tags} begin on line 5. */
  private static String content(String tags) {
    return "#EXTM3U\n#EXT-X-VERSION:8\n#EXT-X-TARGETDURATION:10\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n" + tags
        + "#EXTINF:10,\na.ts\n#EXTINF:10,\nb.ts\n#EXTINF:10,\nc.ts\n#EXT-X-ENDLIST\n";
  }

  private static String listed(String uri, Object duration) {
    return "{\"URI\":\"" + uri + "\",\"DURATION\":" + duration + "}";
  }

  private void list(String... assets) {
    net.ok(LIST, ("{\"ASSETS\":[" + String.join(",", assets) + "]}").getBytes(StandardCharsets.UTF_8), "application/json");
  }

  private AnalysisReport analyze(String uri) {
    return assertTimeoutPreemptively(TimeLimit.seconds(10), () -> {
      AnalysisReport r = new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(VariantMode.ALL, 0, 1), null)
          .analyze(URI.create(uri));
      for (ReportRenderer.Format format : ReportRenderer.Format.values()) {
        ReportRenderer.of(format, false, Path.of("/work")).render(r.redacted());
      }
      return r;
    });
  }

  private List<Finding> findings(String tags) {
    net.ok(MAIN, content(tags));
    return analyze(MAIN).findings();
  }

  private void assertClean(List<Finding> f) {
    assertEquals(List.of(), f, describe(f));
  }

  @Nested
  class Valid {

    /** RFC 8216bis, Appendix D.6 and D.7, over https. The tag is the last line there, after EXT-X-ENDLIST. */
    @Test
    void theExamplesOfTheDraft() {
      String head = lines("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-PROGRAM-DATE-TIME:2020-01-02T21:55:40.000Z", "#EXTINF:6,",
          "main1.0.ts", "#EXT-X-ENDLIST");
      net.ok(AD1, asset(15)).ok(AD2, asset(15));
      net.ok(MAIN, head + "#EXT-X-DATERANGE:ID=\"ad1\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2020-01-02T21:55:44.000Z\","
          + "DURATION=15.0,X-ASSET-URI=\"" + AD1 + "\",X-RESUME-OFFSET=0,X-RESTRICT=\"SKIP,JUMP\",X-COM-EXAMPLE-BEACON=123\n");
      assertClean(analyze(MAIN).findings());
      net.ok(MAIN, head + "#EXT-X-DATERANGE:ID=\"ad1\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2020-01-02T21:55:44.000Z\","
          + "DURATION=30.0,X-ASSET-LIST=\"" + LIST + "\",X-RESUME-OFFSET=0,X-SKIP-CONTROL-OFFSET=2,X-SKIP-CONTROL-DURATION=5,"
          + "X-SKIP-CONTROL-LABEL-ID=\"Exit-Label\"\n");
      net.ok(LIST, ("{\"ASSETS\":[" + listed(AD1, 15) + "," + listed(AD2, 15) + "],\"SKIP-CONTROL\":{\"OFFSET\":5,\"DURATION\":20}}")
          .getBytes(StandardCharsets.UTF_8), "application/json");
      assertClean(analyze(MAIN).findings());
      assertEquals(2, net.callsTo(AD1));
      assertEquals(1, net.callsTo(AD2));
    }

    @Test
    void variablesOfThePlaylistItsUrlAndItsMaster() {
      assertClean(findings("#EXT-X-DEFINE:NAME=\"ads\",VALUE=\"https://ads.example.com\"\n"
          + tag("a", "X-ASSET-URI=\"{$ads}/ad1.m3u8\"")));
      net.ok(MAIN + "?ad=ad2", content("#EXT-X-DEFINE:QUERYPARAM=\"ad\"\n"
          + tag("a", "X-ASSET-URI=\"https://ads.example.com/{$ad}.m3u8\"")).replace("VERSION:8", "VERSION:11"));
      assertClean(analyze(MAIN + "?ad=ad2").findings());
      net.ok(MAIN, lines("#EXTM3U", "#EXT-X-VERSION:8", "#EXT-X-DEFINE:NAME=\"ads\",VALUE=\"https://ads.example.com\"", STREAM,
          "v.m3u8"));
      net.ok("https://example.com/v/v.m3u8", content("#EXT-X-DEFINE:IMPORT=\"ads\"\n" + tag("a", "X-ASSET-LIST=\"{$ads}/list.json\"")));
      list(listed(AD1, 10));
      assertClean(analyze(MAIN).findings());
      assertEquals(2, net.callsTo(AD1));
      assertEquals(1, net.callsTo(AD2));
    }

    @Test
    void anAdHasVariablesOfItsOwn() {
      net.ok(AD1, lines("#EXTM3U", "#EXT-X-VERSION:8", "#EXT-X-DEFINE:NAME=\"dir\",VALUE=\"low\"", STREAM, "{$dir}/a.m3u8"));
      net.ok("https://ads.example.com/low/a.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:8", "#EXT-X-DEFINE:IMPORT=\"dir\"",
          "#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "{$dir}.ts", "#EXT-X-ENDLIST"));
      assertClean(findings(tag("a", "DURATION=10,X-ASSET-URI=\"" + AD1 + "\"")));
      assertEquals(1, net.callsTo("https://ads.example.com/low/a.m3u8"));
    }

    @Test
    void theSameAdTwiceInABreakCountsTwiceAndIsLoadedOnce() {
      list(listed(AD1, 10), listed(AD2, 5), listed(AD1, 10));
      assertClean(findings(tag("a", "DURATION=25,X-ASSET-LIST=\"" + LIST + "\"")));
      assertEquals(1, net.callsTo(AD1));
    }

    @Test
    void aByteOrderMarkInTheList() {
      net.ok(LIST, ("\uFEFF{\"ASSETS\":[" + listed(AD1, "1.0e1") + "]}").getBytes(StandardCharsets.UTF_8), null);
      assertClean(findings(tag("a", "X-ASSET-LIST=\"" + LIST + "\"")));
    }

    @Test
    void anAssetThatCannotBeLoadedCountsWithItsDeclaredDuration() {
      list(listed(AD1, 10), listed("https://ads.example.com/gone.m3u8", 20), listed("https://ads.example.com/gone.m3u8", 20));
      List<Finding> f = findings(tag("a", "DURATION=50,X-ASSET-LIST=\"" + LIST + "\""));
      assertEquals(List.of("INTERSTITIAL_UNREACHABLE"), codes(f), describe(f));
      assertEquals(LIST, f.get(0).source());
      assertEquals(1, net.callsTo("https://ads.example.com/gone.m3u8"), "asked once");
    }
  }

  @Nested
  class SeveralTags {

    @Test
    void theAssetMayComeInALaterTag() {
      List<Finding> f = findings("#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T00:00:04Z\"\n" + tag("b", "X-ASSET-URI=\"" + AD2 + "\"")
          + "#EXT-X-DATERANGE:ID=\"a\",CLASS=\"com.apple.hls.interstitial\",X-RESUME-OFFSET=0\n"
          + "#EXT-X-DATERANGE:ID=\"a\",X-ASSET-URI=\"" + AD1 + "\",DURATION=30\n");
      assertEquals(List.of("INTERSTITIAL_DURATION_MISMATCH"), codes(f), describe(f));
      assertEquals(5, f.get(0).line(), "the first tag of the range");
      assertEquals(1, net.callsTo(AD1));
      assertEquals(1, net.callsTo(AD2));
    }

    @Test
    void twoAssetsInTwoTagsAreStillTwo() {
      List<Finding> f = findings(tag("a", "X-ASSET-URI=\"" + AD1 + "\"") + "#EXT-X-DATERANGE:ID=\"a\",X-ASSET-LIST=\"" + LIST + "\"\n");
      assertEquals(List.of("INTERSTITIAL_ASSET_MISSING"), codes(f), describe(f));
      assertEquals(1, net.calls().size(), "nobody knows which one to load");
    }

    @Test
    void theFirstAssetIsLoadedWhenATagContradictsIt() {
      List<Finding> f = findings(tag("a", "X-ASSET-URI=\"" + AD1 + "\"") + "#EXT-X-DATERANGE:ID=\"a\",X-ASSET-URI=\"" + AD2 + "\"\n");
      assertEquals(List.of("DATERANGE_CONFLICTING_ATTRIBUTE"), codes(f), describe(f));
      assertEquals(6, f.get(0).line());
      assertEquals(1, net.callsTo(AD1));
      assertEquals(0, net.callsTo(AD2));
    }
  }

  @Nested
  class MasterPlaylists {

    @Test
    void withoutVariants() {
      net.ok(AD1, lines("#EXTM3U", "#EXT-X-SESSION-DATA:DATA-ID=\"com.example.title\",VALUE=\"Ad\""));
      List<Finding> f = findings(tag("a", "DURATION=10,X-ASSET-URI=\"" + AD1 + "\""));
      assertEquals(List.of("NO_VARIANTS"), codes(f), describe(f));
      assertEquals(AD1, f.get(0).source());
    }

    @Test
    void withAnInvalidOrMissingVariant() {
      net.ok(AD1, lines("#EXTM3U", STREAM, "not a uri"));
      List<Finding> f = findings(tag("a", "DURATION=10,X-ASSET-URI=\"" + AD1 + "\""));
      assertEquals(List.of("INVALID_URI"), codes(f), describe(f));
      net.ok(AD1, lines("#EXTM3U", STREAM, "gone.m3u8"));
      f = findings(tag("a", "DURATION=10,X-ASSET-URI=\"" + AD1 + "\""));
      assertEquals(List.of("INTERSTITIAL_UNREACHABLE"), codes(f), describe(f));
      assertEquals(AD1, f.get(0).source());
      assertEquals(3, f.get(0).line());
    }
  }

  @Nested
  class Circles {

    @Test
    void anAdThatIsTheContent() {
      List<Finding> f = findings(tag("a", "DURATION=30,X-ASSET-URI=\"" + MAIN + "\""));
      assertEquals(List.of("INTERSTITIAL_NESTED"), codes(f), describe(f));
      assertEquals(2, net.calls().size());
      list(listed(MAIN, 30), listed(MAIN, 30));
      f = findings(tag("a", "DURATION=60,X-ASSET-LIST=\"" + LIST + "\""));
      assertEquals(List.of("INTERSTITIAL_NESTED"), codes(f), describe(f));
      assertEquals(5, net.calls().size());
    }

    @Test
    void adsThatScheduleEachOther() {
      net.ok(AD1, content(tag("x", "X-ASSET-URI=\"" + AD2 + "\""))).ok(AD2, content(tag("y", "X-ASSET-URI=\"" + AD1 + "\"")));
      List<Finding> f = findings(tag("a", "X-ASSET-URI=\"" + AD1 + "\"") + tag("b", "X-ASSET-URI=\"" + AD2 + "\""));
      assertEquals(1, f.size(), describe(f));
      assertTrue(single(f, "INTERSTITIAL_NESTED").message().contains("Also seen in 1 other place"), describe(f));
      assertEquals(List.of(MAIN, AD1, AD2), net.calledUris());
    }

    @Test
    void aMasterPlaylistThatListsItselfIsNotFollowedForever() {
      net.ok(AD1, lines("#EXTM3U", STREAM, "ad1.m3u8"));
      findings(tag("a", "X-ASSET-URI=\"" + AD1 + "\""));
      assertEquals(2, net.callsTo(AD1));
    }

    @Test
    void aListThatListsItself() {
      list(listed(LIST, 10));
      List<Finding> f = findings(tag("a", "X-ASSET-LIST=\"" + LIST + "\""));
      assertEquals(List.of("INTERSTITIAL_NOT_A_PLAYLIST"), codes(f), describe(f));
      assertEquals(2, net.callsTo(LIST));
    }
  }

  @Nested
  class Hostile {

    @Test
    void aListCannotCauseAnyNumberOfRequests() {
      String[] assets = new String[10_000];
      for (int i = 0; i < assets.length; i++) {
        assets[i] = listed("https://ads.example.com/" + i + ".m3u8", 1);
      }
      list(assets);
      List<Finding> f = findings(tag("a", "X-ASSET-LIST=\"" + LIST + "\""));
      assertEquals(2 + InterstitialChecker.MAX_ASSETS, net.calls().size());
      assertTrue(single(f, "INTERSTITIAL_LIST_LONG").message().contains("10000 assets"), describe(f));
    }

    @Test
    void thousandsOfDateRangesInTwoVariants() {
      StringBuilder tags = new StringBuilder();
      for (int i = 0; i < 20_000; i++) {
        tags.append(tag("ad" + i, "X-ASSET-URI=\"https://ads.example.com/" + i + ".m3u8\""));
      }
      net.ok(MAIN, lines("#EXTM3U", STREAM, "1.m3u8", STREAM.replace("64000", "96000"), "2.m3u8"));
      net.ok("https://example.com/v/1.m3u8", content(tags.toString())).ok("https://example.com/v/2.m3u8", content(tags.toString()));
      AnalysisReport r = analyze(MAIN);
      assertEquals(3 + AnalysisOptions.DEFAULT_INTERSTITIALS, net.calls().size());
      assertEquals(3, r.findings().size(), describe(r.findings()));
      assertTrue(r.notes().get(0).startsWith("20000 different interstitials are scheduled. 3 of them"), r.notes().toString());
    }

    @Test
    void thousandsOfTagsForOneDateRange() {
      StringBuilder tags = new StringBuilder(tag("a", "X-ASSET-URI=\"" + AD1 + "\""));
      for (int i = 0; i < 20_000; i++) {
        tags.append("#EXT-X-DATERANGE:ID=\"a\",X-COM-EXAMPLE-N=").append(i).append(",X-COM-EXAMPLE-").append(i).append("=1\n");
      }
      List<Finding> f = findings(tags.toString());
      assertEquals(List.of("DATERANGE_CONFLICTING_ATTRIBUTE"), codes(f), "one for the attribute, not for every tag");
      assertEquals(1, net.callsTo(AD1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"X-ASSET-URI", "X-ASSET-LIST", "X-RESTRICT", "X-SNAP", "CUE", "X-RESUME-OFFSET", "X-PLAYOUT-LIMIT",
        "X-SKIP-CONTROL-LABEL-ID", "DURATION", "END-DATE", "X-COM-EXAMPLE"})
    void longValues(String name) {
      for (String piece : new String[] {"a", "9", ",", "a,", "/../", "{$", "?token="}) {
        List<Finding> f = findings("#EXT-X-DATERANGE:ID=\"a\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T00:00:04Z\","
            + name + "=\"" + piece.repeat(500_000 / piece.length()) + "\"\n");
        assertTrue(f.size() < 10, f.size() + " findings for " + piece);
        f.forEach(x -> assertTrue(x.message().length() < 3_000, x.code() + " has " + x.message().length() + " characters"));
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e400", "-1", "-0.5", "1e999999999", "true", "null", "[10]", "{}"})
    void oddDurationsInAList(String duration) {
      list(listed(AD1, duration));
      List<Finding> f = findings(tag("a", "DURATION=10,X-ASSET-LIST=\"" + LIST + "\""));
      assertEquals(1, f.size(), describe(f));
      assertTrue(List.of("INTERSTITIAL_LIST_INVALID", "INTERSTITIAL_DURATION_MISMATCH").contains(f.get(0).code()), describe(f));
    }

    @Test
    void numbersWithThousandsOfDigits() {
      for (int digits : new int[] {400, 5_000, 500_000}) {
        list(listed(AD1, "9".repeat(digits)));
        List<Finding> f = findings(tag("a", "DURATION=" + "9".repeat(digits) + ",X-PLAYOUT-LIMIT=" + "9".repeat(digits)
            + ",X-ASSET-LIST=\"" + LIST + "\""));
        assertTrue(f.size() <= 2, describe(f));
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "1", "\"ASSETS\"", "{\"ASSETS\":null}", "{\"ASSETS\":[}", "{\"ASSETS\":[],", "#EXTM3U"})
    void otherAnswersThanAList(String body) {
      net.ok(LIST, body.getBytes(StandardCharsets.UTF_8), "application/json");
      List<Finding> f = findings(tag("a", "DURATION=10,X-ASSET-LIST=\"" + LIST + "\""));
      assertEquals(List.of("INTERSTITIAL_LIST_INVALID"), codes(f), describe(f));
    }

    @Test
    void elementsThatAreNoAssets() {
      list("null", "1", "\"" + AD1 + "\"", "[]", "{\"URI\":[\"" + AD1 + "\"],\"DURATION\":10}");
      List<Finding> f = findings(tag("a", "X-ASSET-LIST=\"" + LIST + "\""));
      assertTrue(codes(f).stream().allMatch("INTERSTITIAL_LIST_INVALID"::equals), describe(f));
      assertEquals(9, f.size(), describe(f));
      assertEquals(0, net.callsTo(AD1));
    }
  }
}
