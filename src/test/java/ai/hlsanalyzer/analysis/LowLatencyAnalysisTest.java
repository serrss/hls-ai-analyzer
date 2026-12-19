package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** PlaylistReport's partTarget component and how the Analyzer fills it in for LL-HLS media playlists. */
class LowLatencyAnalysisTest {

  private static final String D = "https://example.com/stream/";

  private static AnalysisReport analyze(MapFetcher f, String uri) throws FetchException {
    return new Analyzer(f, new SegmentChecker(f, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1),
        null).analyze(URI.create(uri));
  }

  @Nested
  class Record {

    @Test
    void compatibilityConstructorLeavesPartTargetNull() {
      PlaylistReport old = new PlaylistReport("media", D + "a.m3u8", null, "media", 6, 4L, 3, 12.0, true, null, null,
          null, null, null);
      assertNull(old.partTarget());
      assertEquals(new PlaylistReport("media", D + "a.m3u8", null, "media", 6, 4L, 3, 12.0, true, null, null, null,
          null, null, null), old);
    }

    @Test
    void canonicalConstructorKeepsPartTarget() {
      PlaylistReport ll = new PlaylistReport("media", D + "a.m3u8", null, "media", 6, 4L, 3, 12.0, true, null, null,
          null, null, null, 0.5);
      assertEquals(0.5, ll.partTarget());
      assertEquals("media", ll.role());
      assertEquals(4L, ll.targetDuration());
    }
  }

  @Nested
  class AnalyzerSetsPartTarget {

    @Test
    void lowLatencyMediaPlaylist() throws Exception {
      MapFetcher f = new MapFetcher().ok(D + "live.m3u8", Fixtures.text("llhls/valid-llhls.m3u8"));
      AnalysisReport r = analyze(f, D + "live.m3u8");
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      PlaylistReport p = r.playlists().get(0);
      assertEquals("media", p.type());
      assertEquals(1.0, p.partTarget());
      assertEquals(4L, p.targetDuration());
      assertEquals(true, p.live());
      assertEquals(List.of(D + "live.m3u8"), f.calledUris(), "parts, hints and rendition reports are not fetched");
    }

    @Test
    void deltaUpdateWithPartInfButNoParts() throws Exception {
      MapFetcher f = new MapFetcher().ok(D + "live.m3u8", Fixtures.text("llhls/delta-update.m3u8"));
      assertEquals(1.0, analyze(f, D + "live.m3u8").playlists().get(0).partTarget());
    }

    @Test
    void partsWithoutPartInfHaveNoPartTarget() throws Exception {
      MapFetcher f = new MapFetcher().ok(D + "live.m3u8", Fixtures.text("llhls/parts-without-info.m3u8"));
      assertNull(analyze(f, D + "live.m3u8").playlists().get(0).partTarget());
    }

    @Test
    void regularMediaPlaylistHasNoPartTarget() throws Exception {
      MapFetcher f = new MapFetcher().ok(D + "index.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:3",
          "#EXT-X-TARGETDURATION:2", "#EXT-X-PLAYLIST-TYPE:VOD", "#EXTINF:2.0,", "s0.ts", "#EXT-X-ENDLIST"));
      assertNull(analyze(f, D + "index.m3u8").playlists().get(0).partTarget());
    }

    @Test
    void masterHasNoPartTargetButItsLowLatencyVariantDoes() throws Exception {
      MapFetcher f = new MapFetcher()
          .ok(D + "master.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:6",
              "#EXT-X-STREAM-INF:BANDWIDTH=1280000,CODECS=\"avc1.42c00d,mp4a.40.2\",RESOLUTION=160x90",
              "v1/live.m3u8"))
          .ok(D + "v1/live.m3u8", Fixtures.text("llhls/valid-llhls.m3u8"));
      AnalysisReport r = analyze(f, D + "master.m3u8");
      PlaylistReport master = r.playlists().get(0);
      assertEquals("master", master.role());
      assertNull(master.partTarget());
      PlaylistReport variant = r.playlists().stream().filter(p -> (D + "v1/live.m3u8").equals(p.uri())).findFirst()
          .orElseThrow();
      assertEquals(1.0, variant.partTarget());
    }

    @Test
    void lowLatencyFindingsAreAttributedToTheMediaPlaylist() throws Exception {
      MapFetcher f = new MapFetcher().ok(D + "live.m3u8", Fixtures.text("llhls/broken-llhls.m3u8"));
      AnalysisReport r = analyze(f, D + "live.m3u8");
      assertEquals(new AnalysisReport.Counts(11, 4, 0), r.counts(), describe(r.findings()));
      assertEquals(AnalysisReport.Status.FAIL, r.status());
      assertTrue(r.findings().stream().allMatch(x -> (D + "live.m3u8").equals(x.source())), describe(r.findings()));
      assertEquals(1.0, r.playlists().get(0).partTarget());
    }
  }
}
