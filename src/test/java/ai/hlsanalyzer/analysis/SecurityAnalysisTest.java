package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Where the Analyzer runs the security checks: on every playlist, its response, and the variants together. */
class SecurityAnalysisTest {

  private static final String HTTP = "http://example.com/stream/";
  private static final String HTTPS = "https://example.com/stream/";
  private static final String CLEAR = media("#EXTINF:2.0,", "s0.ts");
  private static final String ENCRYPTED = media("#EXT-X-KEY:METHOD=AES-128,URI=\"k?t=1\"", "#EXTINF:2.0,", "s0.ts");
  private static final String MASTER = lines("#EXTM3U", "#EXT-X-VERSION:3",
      "#EXT-X-STREAM-INF:BANDWIDTH=100000,CODECS=\"avc1.42c00d,mp4a.40.2\",RESOLUTION=160x90", "a.m3u8",
      "#EXT-X-STREAM-INF:BANDWIDTH=200000,CODECS=\"avc1.42c00d,mp4a.40.2\",RESOLUTION=160x90", "b.m3u8");

  private static String media(String... body) {
    return lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2", "#EXT-X-PLAYLIST-TYPE:VOD",
        String.join("\n", body), "#EXT-X-ENDLIST");
  }

  private static AnalysisReport analyze(MapFetcher f, String uri) throws Exception {
    return new Analyzer(f, new SegmentChecker(f, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1),
        null).analyze(URI.create(uri));
  }

  private static MapFetcher master(String dir, String a, String b) {
    return new MapFetcher().ok(dir + "master.m3u8", MASTER).ok(dir + "a.m3u8", a).ok(dir + "b.m3u8", b);
  }

  @Test
  void theSameProblemInEveryPlaylistIsOneWarning() throws Exception {
    AnalysisReport r = analyze(master(HTTP, CLEAR, CLEAR), HTTP + "master.m3u8");
    Finding f = single(r.findings(), "SEC_PLAYLIST_OVER_HTTP");
    assertEquals(HTTP + "master.m3u8", f.source());
    assertTrue(f.message().endsWith("Also seen in 2 other place(s)."), f.message());
    assertEquals(new AnalysisReport.Counts(0, 1, 0), r.counts(), describe(r.findings()));
    assertEquals(AnalysisReport.Status.WARN, r.status());
  }

  @Test
  void variantsAreComparedWithEachOther() throws Exception {
    AnalysisReport r = analyze(master(HTTPS, ENCRYPTED, CLEAR), HTTPS + "master.m3u8");
    assertEquals(List.of("SEC_VARIANTS_PARTLY_ENCRYPTED"), codes(r.findings()), describe(r.findings()));
    assertEquals(HTTPS + "master.m3u8", r.findings().get(0).source());
    assertTrue(analyze(master(HTTPS, ENCRYPTED, ENCRYPTED), HTTPS + "master.m3u8").findings().isEmpty());
  }

  @Test
  void responsesOfTheInputAndOfVariantsAreChecked() throws Exception {
    MapFetcher f = master(HTTPS, CLEAR, CLEAR);
    f.respond(HTTPS + "master.m3u8", c -> new Response(c.uri(), c.uri(), 200, MASTER.getBytes(StandardCharsets.UTF_8),
        MapFetcher.M3U8, 1, false, Map.of("set-cookie", List.of("hdntl=x; Secure")), null));
    f.respond(HTTPS + "b.m3u8", c -> new Response(c.uri(), c.uri(), 200, CLEAR.getBytes(StandardCharsets.UTF_8),
        MapFetcher.M3U8, 1, false, Map.of(), Instant.now().plusSeconds(3600)));
    List<Finding> found = analyze(f, HTTPS + "master.m3u8").findings();
    assertEquals(HTTPS + "master.m3u8", single(found, "SEC_COOKIE_NOT_PROTECTED").source());
    assertEquals(HTTPS + "b.m3u8", single(found, "SEC_CERT_EXPIRES_SOON").source());
    assertEquals(2, found.size(), describe(found));
  }

  @Test
  void aBodyThatIsNotAPlaylistIsNotSearchedForSecrets() throws Exception {
    MapFetcher f = new MapFetcher().ok(HTTP + "page.m3u8", lines("<html>", "?api_key=" + "fake" + "value1"));
    List<String> found = codes(analyze(f, HTTP + "page.m3u8").findings());
    assertTrue(found.contains("MISSING_EXTM3U"), found.toString());
    assertFalse(found.stream().anyMatch(c -> c.startsWith("SEC_")), found.toString());
  }
}
