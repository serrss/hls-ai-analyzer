package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions.VariantMode;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class InterstitialCheckerTest {

  private static final String MAIN = "https://example.com/v/index.m3u8";
  private static final String LIST = "https://ads.example.com/list.json";
  private static final String AD1 = "https://ads.example.com/ad1.m3u8";
  private static final String AD2 = "https://ads.example.com/ad2/master.m3u8";

  private final MapFetcher net = new MapFetcher().ok(AD1, asset(10)).ok(AD2, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,"
      + "CODECS=\"avc1.64001f\",RESOLUTION=640x360\nlow.m3u8\n").ok("https://ads.example.com/ad2/low.m3u8", asset(5));

  private static String asset(int seconds) {
    return "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:" + seconds + ",\nad.ts\n#EXT-X-ENDLIST\n";
  }

  private static String tag(String id, String attributes) {
    return "#EXT-X-DATERANGE:ID=\"" + id + "\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T00:00:04Z\","
        + "X-RESUME-OFFSET=0," + attributes + "\n";
  }

  private static String content(String tags, boolean ended) {
    return "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n" + tags
        + "#EXTINF:10,\na.ts\n#EXTINF:10,\nb.ts\n#EXTINF:10,\nc.ts\n" + (ended ? "#EXT-X-ENDLIST\n" : "");
  }

  private MapFetcher json(String uri, String body) {
    return net.ok(uri, body.getBytes(StandardCharsets.UTF_8), "application/json");
  }

  private AnalysisReport analyze(int interstitials) throws Exception {
    return new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(VariantMode.ALL, 0, 1, interstitials), null)
        .analyze(URI.create(MAIN));
  }

  private List<Finding> findings(String attributes) throws Exception {
    net.ok(MAIN, content(tag("ad", attributes), true));
    List<Finding> f = analyze(3).findings();
    f.forEach(x -> assertTrue(CheckCatalog.get().find(x.code()).isPresent(), x.code()));
    return f;
  }

  private void assertOnly(String code, String part, List<Finding> f) {
    assertEquals(List.of(code), Fixtures.codes(f), Fixtures.describe(f));
    assertTrue(f.get(0).message().contains(part), f.get(0).message());
  }

  @Test
  void loadsTheListAndItsAssets() throws Exception {
    json(LIST, "{\"ASSETS\":[{\"URI\":\"" + AD1 + "\",\"DURATION\":10},{\"URI\":\"" + AD2 + "\",\"DURATION\":5.2}],"
        + "\"SKIP-CONTROL\":{\"OFFSET\":5,\"DURATION\":10,\"LABEL-ID\":\"x\"}}");
    assertEquals(List.of(), findings("DURATION=15,X-ASSET-LIST=\"" + LIST + "\""));
    List<PlaylistReport> ads = analyze(3).playlists().stream().filter(p -> p.role().equals("interstitial")).toList();
    assertEquals(List.of(AD1, AD2, "https://ads.example.com/ad2/low.m3u8"), ads.stream().map(PlaylistReport::uri).toList());
  }

  @Test
  void wrongDurations() throws Exception {
    assertOnly("INTERSTITIAL_DURATION_MISMATCH", "DURATION is 30.0s, but the interstitial lasts 10.0s",
        findings("DURATION=30,X-ASSET-URI=\"" + AD1 + "\""));
    assertOnly("INTERSTITIAL_DURATION_MISMATCH", "PLANNED-DURATION is 30.0s",
        findings("PLANNED-DURATION=30,X-ASSET-URI=\"" + AD1 + "\""));
    assertEquals(List.of(), findings("DURATION=6,X-PLAYOUT-LIMIT=6,X-ASSET-URI=\"" + AD1 + "\""));
    json(LIST, "{\"ASSETS\":[{\"URI\":\"" + AD1 + "\",\"DURATION\":15}]}");
    assertOnly("INTERSTITIAL_DURATION_MISMATCH", "Asset 1 in the asset list has a DURATION of 15.0s, but its playlist lasts "
        + "10.0s", findings("X-ASSET-LIST=\"" + LIST + "\""));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
      "<html>secret</html> | not a JSON object",
      "[] | not a JSON object",
      "{\"assets\":[]} | case-sensitive",
      "{\"ASSETS\":{}} | no \"ASSETS\" array",
      "{\"ASSETS\":[{\"URI\":\"https://ads.example.com/ad1.m3u8\"}]} | Asset 1 in the asset list has no \"DURATION\"",
      "{\"ASSETS\":[{\"URI\":\"https://ads.example.com/ad1.m3u8\",\"DURATION\":\"10\"}]} | isn't a non-negative number",
      "{\"ASSETS\":[{\"DURATION\":10}]} | has no \"URI\"",
      "{\"ASSETS\":[{\"URI\":\"ad1.m3u8\",\"DURATION\":10}]} | isn't an absolute URI",
      "{\"ASSETS\":[{\"URI\":\"https://ads.example.com/ad1.m3u8\",\"DURATION\":10}],\"SKIP-CONTROL\":{\"OFFSET\":1.5}} "
          + "| \"OFFSET\" in \"SKIP-CONTROL\""})
  void brokenLists(String body, String part) throws Exception {
    json(LIST, body);
    List<Finding> f = findings("X-ASSET-LIST=\"" + LIST + "\"");
    assertOnly("INTERSTITIAL_LIST_INVALID", part, f);
    assertEquals(LIST, f.get(0).source());
    assertFalse(f.get(0).message().contains("secret"), "the body may come from some other service");
  }

  @Test
  void anEmptyListIsNormal() throws Exception {
    json("https://example.com/v/ads.json?id=1", "{\"ASSETS\":[]}");
    assertOnly("INTERSTITIAL_LIST_EMPTY", "no ad to show", findings("DURATION=15,X-ASSET-LIST=\"ads.json?id=1\""));
  }

  @Test
  void unreachable() throws Exception {
    List<Finding> f = findings("X-ASSET-LIST=\"" + LIST + "\"");
    assertOnly("INTERSTITIAL_UNREACHABLE", "asset list of an interstitial, " + LIST + ": HTTP 404", f);
    assertEquals(MAIN, f.get(0).source());
    assertEquals(4, f.get(0).line());
    net.fail("https://ads.example.com/x.m3u8", "timed out");
    assertOnly("INTERSTITIAL_UNREACHABLE", "timed out", findings("X-ASSET-URI=\"https://ads.example.com/x.m3u8\""));
  }

  @Test
  void assetsMustBeCompletePlaylists() throws Exception {
    net.ok(AD1, "<html>secret</html>");
    assertOnly("INTERSTITIAL_NOT_A_PLAYLIST", AD1, findings("X-ASSET-URI=\"" + AD1 + "\""));
    net.ok(AD1, content("", false));
    assertOnly("INTERSTITIAL_NOT_VOD", "no EXT-X-ENDLIST", findings("DURATION=99,X-ASSET-URI=\"" + AD1 + "\""));
    net.ok(AD1, content(tag("inner", "X-ASSET-URI=\"" + AD2 + "\""), true));
    assertOnly("INTERSTITIAL_NESTED", "of its own", findings("X-ASSET-URI=\"" + AD1 + "\""));
    assertEquals(0, net.callsTo(AD2), "players don't load them either");
  }

  @Test
  void mistakesInAnAdAreReportedToo() throws Exception {
    net.ok(AD1, asset(10).replace("TARGETDURATION:10", "TARGETDURATION:5"));
    List<Finding> f = findings("X-ASSET-URI=\"" + AD1 + "\"");
    assertEquals(AD1, Fixtures.single(f, "EXTINF_EXCEEDS_TARGET").source());
  }

  @Test
  void plainHttpAdsInAnHttpsStream() throws Exception {
    net.ok("http://ads.example.com/ad1.m3u8", asset(10));
    assertOnly("SEC_MIXED_CONTENT", "plain http", findings("X-ASSET-URI=\"http://ads.example.com/ad1.m3u8\""));
    json(LIST, "{\"ASSETS\":[{\"URI\":\"http://ads.example.com/ad1.m3u8\",\"DURATION\":10}]}");
    assertOnly("SEC_MIXED_CONTENT", "Asset 1", findings("X-ASSET-LIST=\"" + LIST + "\""));
  }

  @Test
  void theLimit() throws Exception {
    StringBuilder tags = new StringBuilder();
    for (int i = 1; i <= 5; i++) {
      net.ok("https://ads.example.com/" + i + ".m3u8", asset(10));
      tags.append(tag("ad" + i, "X-ASSET-URI=\"https://ads.example.com/" + i + ".m3u8\""));
    }
    net.ok(MAIN, content(tags.toString(), true));
    AnalysisReport r = analyze(2);
    assertEquals(1, net.callsTo("https://ads.example.com/2.m3u8"));
    assertEquals(0, net.callsTo("https://ads.example.com/3.m3u8"));
    assertTrue(r.notes().stream().anyMatch(n -> n.startsWith("5 different interstitials")), r.notes().toString());

    net.ok(MAIN, content(tags.toString(), false));
    analyze(1);
    assertEquals(1, net.callsTo("https://ads.example.com/5.m3u8"), "the last one of a live playlist is still to come");

    int before = net.calls().size();
    assertEquals(List.of(), analyze(0).notes());
    assertEquals(before + 1, net.calls().size(), "0 sends nothing to the ad server");
  }

  @Test
  void variantsShareTheirAds() throws Exception {
    String tags = tag("a", "X-ASSET-URI=\"" + AD1 + "\"") + tag("b", "X-ASSET-URI=\"" + AD1 + "\"");
    net.ok(MAIN, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"avc1.64001f\",RESOLUTION=640x360\n1.m3u8\n"
        + "#EXT-X-STREAM-INF:BANDWIDTH=2000000,CODECS=\"avc1.64001f\",RESOLUTION=1280x720\n2.m3u8\n");
    net.ok("https://example.com/v/1.m3u8", content(tags, true)).ok("https://example.com/v/2.m3u8", content(tags, true));
    assertEquals(List.of(), analyze(3).findings());
    assertEquals(1, net.callsTo(AD1));
  }

  @Test
  void aHostileListCantFloodTheReport() throws Exception {
    json(LIST, "{\"ASSETS\":[" + "{},".repeat(200_000) + "{}]}");
    List<Finding> f = findings("X-ASSET-LIST=\"" + LIST + "\"");
    assertTrue(f.size() <= 2 * InterstitialChecker.MAX_ASSETS + 1, f.size() + " findings");
    json(LIST, "[".repeat(500_000));
    assertOnly("INTERSTITIAL_LIST_INVALID", "not a JSON object", findings("X-ASSET-LIST=\"" + LIST + "\""));
  }
}
