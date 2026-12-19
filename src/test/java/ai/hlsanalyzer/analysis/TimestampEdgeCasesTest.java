package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.ProbedMedia.MP4;
import static ai.hlsanalyzer.testutil.ProbedMedia.TS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.ProbedMedia;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Whole analyses of streams with unusual but valid timestamps, which must give no finding, and of those with wrong ones. */
@DisabledOnOs(OS.WINDOWS)
class TimestampEdgeCasesTest {

  private static final String END = "#EXT-X-ENDLIST";

  @TempDir
  Path dir;
  private ProbedMedia media;

  @BeforeEach
  void start() throws Exception {
    media = new ProbedMedia(dir);
  }

  // ---------------------------------------------------------------- from segment to segment

  @Test
  void aGapBetweenSegments() throws Exception {
    media.segment("0", TS, 10, 6).segment("2", TS, 22, 6).playlist("v.m3u8", "#EXT-X-VERSION:8", "#EXTINF:6,", "0", "#EXT-X-GAP",
        "#EXTINF:6,", "gone", "#EXTINF:6,", "2", END);
    assertEquals(List.of(), media.findings("v.m3u8", 3));
    media.segment("2", TS, 16, 6);
    assertEquals(List.of(), media.findings("v.m3u8", 3), "segments with a gap between them don't follow each other");
  }

  @Test
  void aSegmentThatCannotBeLoaded() throws Exception {
    media.segment("0", TS, 10, 6).segment("2", TS, 500, 6)
        .playlist("v.m3u8", "#EXTINF:6,", "0", "#EXTINF:6,", "1", "#EXTINF:6,", "2", END);
    assertEquals(List.of(), media.findings("v.m3u8", 3));
  }

  @Test
  void segmentsThatAreFarApart() throws Exception {
    for (int i = 0; i < 9; i++) {
      media.segment("" + i, TS, i * 6, 6);
    }
    List<String> lines = new ArrayList<>();
    for (int i = 0; i < 9; i++) {
      lines.addAll(List.of("#EXTINF:6,", "" + i));
    }
    media.playlist("v.m3u8", lines.toArray(String[]::new));
    assertEquals(List.of(), media.findings("v.m3u8", 3, SegmentChecker.Sample.SPREAD));
  }

  /** ffprobe counts back from the wrap when a segment starts shortly before it. These are its numbers for such a stream. */
  @Test
  void timestampsThatWrap() throws Exception {
    media.segment("0", TS, -7.340911, 4.023222).segment("1", TS, -3.393511, 4.075822).segment("2", TS, 0.623533, 4.058778)
        .playlist("v.m3u8", "#EXTINF:4,", "0", "#EXTINF:4,", "1", "#EXTINF:4,", "2", END);
    assertEquals(List.of(), media.findings("v.m3u8", 3));
    media.segment("1", TS, 95443.7176889 - 3.393511, 4.075822);
    assertEquals(List.of(), media.findings("v.m3u8", 3), "whichever way they are counted");
  }

  /** The timestamps of fMP4 have 64 bits. */
  @Test
  void fragmentedMp4DoesNotWrap() throws Exception {
    media.segment("0", MP4, 95440, 6).segment("1", MP4, 2.28, 6).playlist("v.m3u8", "#EXTINF:6,", "0", "#EXTINF:6,", "1", END);
    assertEquals(List.of("TIMESTAMPS_JUMP"), codes(media.findings("v.m3u8", 2)));
  }

  @Test
  void adsWithTheirOwnTimestamps() throws Exception {
    media.segment("0", TS, 10, 6).segment("ad0", TS, 1.4, 6).segment("ad1", TS, 7.4, 6).segment("1", TS, 16, 6)
        .playlist("v.m3u8", "#EXTINF:6,", "0", "#EXT-X-DISCONTINUITY", "#EXTINF:6,", "ad0", "#EXTINF:6,", "ad1",
            "#EXT-X-DISCONTINUITY", "#EXTINF:6,", "1", END);
    assertEquals(List.of(), media.findings("v.m3u8", 4));
    media.segment("ad1", TS, 1.4, 6);
    assertEquals(ProbedMedia.url("ad1"), single(media.findings("v.m3u8", 4), "TIMESTAMPS_JUMP").source());
  }

  @ParameterizedTest
  @CsvSource({"16.5,0", "15.5,0", "16.51,1", "15.49,1"})
  void theTolerance(double next, int findings) throws Exception {
    media.segment("0", TS, 10, 6).segment("1", TS, next, 6).playlist("v.m3u8", "#EXTINF:6,", "0", "#EXTINF:6,", "1", END);
    assertEquals(findings, media.findings("v.m3u8", 2).size());
  }

  @Test
  void theSameMistakeInEverySegmentOfEveryVariant() throws Exception {
    for (String v : List.of("a", "b")) {
      String[] lines = new String[9];
      for (int i = 0; i < 4; i++) {
        media.segment(v + i, TS, 1.4, 6);
        lines[2 * i] = "#EXTINF:6,";
        lines[2 * i + 1] = v + i;
      }
      lines[8] = END;
      media.playlist(v + ".m3u8", lines);
    }
    List<Finding> f = media.master("m.m3u8", "a.m3u8", "b.m3u8").findings("m.m3u8", 4);
    assertEquals(List.of("TIMESTAMPS_JUMP"), codes(f), "one for both variants: " + describe(f));
    assertEquals(List.of(ProbedMedia.url("b1")), f.get(0).alsoIn());
  }

  // ---------------------------------------------------------------- from variant to variant

  /** Two variants with one segment, and the same {@code lines} after it. */
  private List<Finding> variants(String formatA, double a, String formatB, double b, String... lines) throws Exception {
    media.segment("a", formatA, a, 6).segment("b", formatB, b, 6);
    for (String v : List.of("a", "b")) {
      List<String> all = new ArrayList<>(List.of("#EXTINF:6,", v));
      all.addAll(List.of(lines));
      media.playlist(v + ".m3u8", all.toArray(String[]::new));
    }
    return media.master("m.m3u8", "a.m3u8", "b.m3u8").findings("m.m3u8", 1);
  }

  @Test
  void variantsOnBothSidesOfTheWrap() throws Exception {
    assertEquals(List.of(), variants(TS, 95443.7, TS, 0.02, END));
    assertEquals(List.of(), variants(TS, -0.02, TS, 95443.7, END));
  }

  @Test
  void variantsThatCannotBeCompared() throws Exception {
    assertEquals(List.of(), variants(TS, 1.4, MP4, 0, END), "TS streams often start at 1.4 s");
    assertEquals(List.of(), variants("aac", 0, TS, 100, END), "packed audio says it in an ID3 tag");
    assertEquals(List.of(), variants(TS, 600, TS, 606), "live: the windows may differ");
  }

  @Test
  void renditionsAndIFramePlaylistsAreNotCompared() throws Exception {
    variants(TS, 10, TS, 10, END);
    media.segment("en", TS, 99, 6).playlist("en.m3u8", "#EXTINF:6,", "en", END)
        .playlist("i.m3u8", "#EXT-X-VERSION:4", "#EXT-X-I-FRAMES-ONLY", "#EXTINF:3,", "#EXT-X-BYTERANGE:9@0", "a", "#EXTINF:3,",
            "#EXT-X-BYTERANGE:9@90", "a", END);
    media.net().ok(ProbedMedia.url("m.m3u8"), "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"x\",NAME=\"en\",URI=\"en.m3u8\"\n"
        + "#EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO=\"x\"\na.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"x\"\nb.m3u8\n"
        + "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=90000,URI=\"i.m3u8\"\n");
    assertEquals(List.of(), media.findings("m.m3u8", 2));
    assertEquals(1, media.net().callsTo(ProbedMedia.url("i.m3u8")));
  }

  @Test
  void everyVariantIsComparedWithTheFirst() throws Exception {
    for (int i = 0; i < 4; i++) {
      media.segment("s" + i, TS, i == 2 ? 20 : 10, 6).playlist("v" + i + ".m3u8", "#EXTINF:6,", "s" + i, END);
    }
    List<Finding> f = media.master("m.m3u8", "v0.m3u8", "v1.m3u8", "v2.m3u8", "v3.m3u8").findings("m.m3u8", 1);
    assertEquals(List.of(ProbedMedia.url("v2.m3u8")), f.stream().map(Finding::source).toList(), describe(f));
  }

  // ---------------------------------------------------------------- caching

  private static final String LIVE = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n0.ts\n";

  private static List<Finding> caching(String playlist, Map<String, List<String>> headers) {
    URI url = URI.create("https://example.com/v.m3u8");
    List<Finding> out = new ArrayList<>();
    Analyzer.checkCaching(new Response(url, url, 200, new byte[0], null, 1, false, headers, null),
        PlaylistParser.parse(playlist, url), out);
    return out;
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', nullValues = "-", value = {
      "s-maxage=60, max-age=1 | - | 1", "max-age=1 ; s-maxage=60 | - | 1", "MAX-AGE = 60 | - | 1", "max-age=99999999999 | - | 1",
      "max-age=2, stale-while-revalidate=600, stale-if-error=600 | - | 0", "x-max-age=600 | - | 0", "max-age=-600 | - | 0",
      "max-age= | - | 0", "s-maxage=0, max-age=600 | - | 0", "- | 9 | 0", "- | 10 | 1", "- | -600 | 0", "- | 600s | 0", "- | ' 45 ' | 1"})
  void cacheHeaders(String cache, String age, int findings) {
    Map<String, List<String>> headers = new java.util.HashMap<>();
    if (cache != null) {
      headers.put("cache-control", List.of(cache));
    }
    if (age != null) {
      headers.put("age", List.of(age));
    }
    assertEquals(findings, caching(LIVE, headers).size());
  }

  @Test
  void cacheHeadersOnSeveralLines() {
    assertEquals(1, caching(LIVE, Map.of("cache-control", List.of("public", "max-age=60"))).size());
    assertEquals(0, caching(LIVE, Map.of("cache-control", List.of("max-age=60", "no-store"))).size());
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"#EXTM3U~#EXTINF:6,~0.ts | 0", "#EXTM3U~#EXT-X-TARGETDURATION:0~#EXTINF:0,~0.ts | 0",
      "#EXTM3U~#EXT-X-STREAM-INF:BANDWIDTH=1~v.m3u8 | 0", "#EXTM3U~#EXT-X-TARGETDURATION:6~#EXT-X-PLAYLIST-TYPE:EVENT~#EXTINF:6,~0.ts | 1"})
  void playlistsThatChangeAndOthers(String playlist, int findings) {
    assertEquals(findings, caching(playlist.replace('~', '\n'), Map.of("cache-control", List.of("max-age=3600"))).size());
  }

  @Test
  void aLiveRenditionThatIsCachedTooLong() throws Exception {
    String root = "https://example.com/";
    MapFetcher net = new MapFetcher().ok(root + "m.m3u8", "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"x\",NAME=\"en\",URI=\"en.m3u8\"\n"
        + "#EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO=\"x\"\nv.m3u8\n").ok(root + "v.m3u8", LIVE);
    net.respond(root + "en.m3u8", c -> new Response(c.uri(), c.uri(), 200, LIVE.getBytes(StandardCharsets.UTF_8), MapFetcher.M3U8, 1,
        false, Map.of("cache-control", List.of("max-age=30")), null));
    List<Finding> f = new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0), null)
        .analyze(URI.create(root + "m.m3u8")).findings();
    assertTrue(single(f, "LIVE_PLAYLIST_CACHED").source().endsWith("/en.m3u8"), describe(f));
  }
}
