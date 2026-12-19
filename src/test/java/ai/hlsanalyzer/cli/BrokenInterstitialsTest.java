package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions;
import ai.hlsanalyzer.analysis.Analyzer;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.security.Secrets;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.validate.Finding;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Ad breaks that once crashed the analyzer, got past it or put too much into a report. */
class BrokenInterstitialsTest {

  private static final String MAIN = "https://example.com/v/index.m3u8";
  private static final String LIST = "https://ads.example.com/list.json";
  private static final String AD1 = "https://ads.example.com/ad1.m3u8";
  private final MapFetcher net = new MapFetcher().ok(AD1, "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nad.ts\n#EXT-X-ENDLIST\n");

  private static String tag(String id, String attributes) {
    return "#EXT-X-DATERANGE:ID=\"" + id + "\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T00:00:04Z\","
        + "X-RESUME-OFFSET=0," + attributes + "\n";
  }

  private static String content(String tags) {
    return "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:10\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n" + tags
        + "#EXTINF:10,\na.ts\n#EXTINF:10,\nb.ts\n#EXTINF:10,\nc.ts\n#EXT-X-ENDLIST\n";
  }

  private List<Finding> findings(String tags) throws Exception {
    net.ok(MAIN, content(tags));
    return new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1), null)
        .analyze(URI.create(MAIN)).redacted().findings();
  }

  @Test
  void aListInAnUnsupportedEncodingIsInvalid() throws Exception {
    for (byte[] body : new byte[][] {{0, 0, (byte) 0xFF, (byte) 0xFE}, {0, '{', 0, 0}, {0, 0, 0, '{', 0x7F, 0x7F, 0x7F, 0x7F}}) {
      net.ok(LIST, body, "application/json");
      assertEquals(List.of("INTERSTITIAL_LIST_INVALID"), codes(findings(tag("a", "X-ASSET-LIST=\"" + LIST + "\""))));
    }
  }

  @Test
  void cliDoesNotCrashOnAnUnsupportedEncoding() throws Exception {
    try (TestServer s = TestServer.start()) {
      s.route("/list.json", TestServer.bytes("application/json", new byte[] {0, 0, (byte) 0xFF, (byte) 0xFE}, false));
      s.playlist("/m.m3u8", content(tag("a", "X-ASSET-LIST=\"list.json\"")));
      Main main = new Main();
      main.env = Map.of();
      picocli.CommandLine cl = Main.commandLine(main);
      StringWriter out = new StringWriter(), err = new StringWriter();
      cl.setOut(new PrintWriter(out, true));
      cl.setErr(new PrintWriter(err, true));
      int code = cl.execute("--no-ai", "-q", "--segments", "0", s.uri("/m.m3u8").toString());
      assertEquals(1, code, "stdout=[" + out + "] stderr=[" + err + "]");
    }
  }

  @Test
  void everyTagIsComparedWithTheAdItPlays() throws Exception {
    List<Finding> f = findings(tag("a", "DURATION=10,X-ASSET-URI=\"" + AD1 + "\"") + tag("b", "DURATION=30,X-ASSET-URI=\"" + AD1 + "\""));
    assertEquals(List.of("INTERSTITIAL_DURATION_MISMATCH"), codes(f), describe(f));
    assertEquals(6, f.get(0).line());
  }

  @ParameterizedTest
  @ValueSource(strings = {"https://ads.example.com/{$x}.m3u8", "https://ads.example.com/{$x.m3u8"})
  void anAssetUriWithAnUndefinedVariableIsReported(String uri) throws Exception {
    assertFalse(findings(tag("a", "X-ASSET-URI=\"" + uri + "\"")).isEmpty());
  }

  @Test
  void aMasterPlaylistAsAVariantOfAnAdIsReported() throws Exception {
    net.ok(AD1, lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"", "ad1.m3u8"));
    assertFalse(findings(tag("a", "X-ASSET-URI=\"" + AD1 + "\"")).isEmpty());
  }

  @Test
  void twoLinesCannotFloodTheReport() throws Exception {
    StringBuilder a = new StringBuilder();
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < 10_000; i++) {
      a.append(",X-").append(i).append("=1");
      b.append(",X-").append(i).append("=2");
    }
    int n = findings("#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T00:00:04Z\"" + a + "\n#EXT-X-DATERANGE:ID=\"a\"" + b + "\n").size();
    assertTrue(n <= 21, n + " findings about one line");
  }

  @Test
  void theEndOfALiveStreamMayStillListAnEarlierAd() throws Exception {
    net.ok(MAIN, content("#EXT-X-MEDIA-SEQUENCE:500\n" + tag("a", "DURATION=10,X-ASSET-URI=\"" + AD1 + "\"")
        .replace("2026-01-01T00:00:04Z", "2025-12-31T23:59:55Z")));
    List<Finding> f = new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1), null)
        .analyze(URI.create(MAIN)).findings();
    assertEquals(List.of(), codes(f), describe(f));
  }

  @Test
  void aPasswordIsHiddenEvenInAShortenedValue() throws Exception {
    List<Finding> f = findings(tag("a", "X-ASSET-URI=\"" + AD1 + "\",X-RESTRICT=\"https://viewer:" + "canary".repeat(20)
        + "@ads.example.com/\""));
    assertFalse(f.toString().contains("canary"), describe(f));
  }

  @ParameterizedTest
  @ValueSource(strings = {"a?p[auth][token]=canary", "a?token[0][1]=canary", "a?token%5B0%5D%5B1%5D=canary",
      "p?u=https%3A%2F%2Fo.example.com%2Fa%3Ftoken%5B%5D%3Dcanary", "p?u=https%3A%2F%2Fo.example.com%2Fa%3Ftoken[]%3Dcanary"})
  void severalBracketsAndBracketsInAnEncodedUrl(String path) {
    String out = Secrets.redact("https://h.example.com/" + path);
    assertFalse(out.contains("canary"), out);
  }

  @Test
  void theLabelInSkipControlHasTheSameAlphabet() throws Exception {
    net.ok(LIST, ("{\"ASSETS\":[{\"URI\":\"" + AD1 + "\",\"DURATION\":10}],\"SKIP-CONTROL\":{\"LABEL-ID\":\"Skip ad 5\"}}")
        .getBytes(StandardCharsets.UTF_8), "application/json");
    assertEquals(List.of("INTERSTITIAL_LIST_INVALID"), codes(findings(tag("a", "X-ASSET-LIST=\"" + LIST + "\""))));
  }

  @Test
  void simultaneousAdsMustHaveTheSameOrder() throws Exception {
    net.ok("https://example.com/v/1.m3u8", content(tag("a", "X-ASSET-URI=\"" + AD1 + "\"") + tag("b", "X-ASSET-URI=\"" + AD1 + "\"")));
    net.ok("https://example.com/v/2.m3u8", content(tag("b", "X-ASSET-URI=\"" + AD1 + "\"") + tag("a", "X-ASSET-URI=\"" + AD1 + "\"")));
    net.ok(MAIN, lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"", "1.m3u8",
        "#EXT-X-STREAM-INF:BANDWIDTH=96000,CODECS=\"mp4a.40.2\"", "2.m3u8"));
    List<Finding> f = new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1), null)
        .analyze(URI.create(MAIN)).findings();
    assertEquals(List.of("VARIANT_DATERANGES_DIFFER"), codes(f), describe(f));
  }

  @ParameterizedTest
  @ValueSource(strings = {"X-TIMELINE-OCCUPIES=\"POINT,RANGE\"", "X-CONTENT-MAY-VARY=\"YES,NO\"", "X-TIMELINE-STYLE=\"\""})
  void oneValueNotAList(String attribute) throws Exception {
    assertEquals(List.of("INTERSTITIAL_INVALID_ATTRIBUTE"), codes(findings(tag("a", "X-ASSET-URI=\"" + AD1 + "\"," + attribute))));
  }

  @Test
  void theEndDateIsADeclaredDurationToo() throws Exception {
    List<Finding> f = findings(tag("a", "END-DATE=\"2026-01-01T00:00:34Z\",X-ASSET-URI=\"" + AD1 + "\""));
    assertEquals(List.of("INTERSTITIAL_DURATION_MISMATCH"), codes(f), describe(f));
    assertTrue(f.get(0).message().startsWith("The time from START-DATE to END-DATE is 30.0s"), f.get(0).message());
  }

  @Test
  void durationsTooLargeToCalculateWith() throws Exception {
    String digits = "9".repeat(400);
    assertEquals(List.of(), findings(tag("a", "DURATION=" + digits + ",X-ASSET-URI=\"" + AD1 + "\"")));
    net.ok(LIST, ("{\"ASSETS\":[{\"URI\":\"" + AD1 + "\",\"DURATION\":1e400}]}").getBytes(StandardCharsets.UTF_8),
        "application/json");
    List<Finding> f = findings(tag("a", "X-ASSET-LIST=\"" + LIST + "\""));
    assertEquals(List.of("INTERSTITIAL_LIST_INVALID"), codes(f), describe(f));
    assertFalse(f.toString().contains("Infinity"), describe(f));
  }

  @Test
  void textAfterTheListOrTooMuchOfIt() throws Exception {
    String list = "{\"ASSETS\":[{\"URI\":\"" + AD1 + "\",\"DURATION\":10}]}";
    net.ok(LIST, (list + " <html>").getBytes(StandardCharsets.UTF_8), "application/json");
    assertEquals(List.of("INTERSTITIAL_LIST_INVALID"), codes(findings(tag("a", "X-ASSET-LIST=\"" + LIST + "\""))));
    net.respond(LIST, c -> new ai.hlsanalyzer.fetch.Response(c.uri(), c.uri(), 200, list.substring(0, 20)
        .getBytes(StandardCharsets.UTF_8), "application/json", 1, true));
    List<Finding> f = findings(tag("a", "X-ASSET-LIST=\"" + LIST + "\""));
    assertEquals(List.of("INTERSTITIAL_LIST_LONG"), codes(f), describe(f));
  }

  @Test
  void otherClassesMayGiveTheAttributesAnotherMeaning() throws Exception {
    assertEquals(List.of(), findings("#EXT-X-DATERANGE:ID=\"a\",CLASS=\"com.example.x\",START-DATE=\"2026-01-01T00:00:04Z\","
        + "X-ASSET-URI=\"http://ads.example.com/ad1.m3u8\"\n"));
  }
}
