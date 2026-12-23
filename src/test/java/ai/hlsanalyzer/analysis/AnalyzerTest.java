package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.FfprobeSupport.assumeFfprobe;
import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fixtures.withCode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.ai.ReviewPromptTestAccess;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.HttpFetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.FfprobeSupport;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnalyzerTest {

  private static final String D = "https://example.com/stream/";
  private static final String MASTER = D + "master.m3u8";

  private static final String MEDIA = lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
      "#EXT-X-PLAYLIST-TYPE:VOD", "#EXTINF:2.0,", "s0.ts", "#EXTINF:2.0,", "s1.ts", "#EXT-X-ENDLIST");

  private static final String VARIANT_ATTRS = "CODECS=\"avc1.42c00d,mp4a.40.2\",RESOLUTION=160x90";

  private static AnalysisReport analyze(MapFetcher f, String uri, AnalysisOptions options) throws FetchException {
    return new Analyzer(f, new SegmentChecker(f, null), options, null).analyze(URI.create(uri));
  }

  private static AnalysisReport analyze(MapFetcher f, String uri) throws FetchException {
    return analyze(f, uri, new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1));
  }

  private static String master(String... body) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:3"));
    l.addAll(List.of(body));
    return lines(l.toArray(String[]::new));
  }

  @Nested
  class TopLevel {

    @Test
    void mediaPlaylistReport() throws Exception {
      MapFetcher f = new MapFetcher().ok(D + "index.m3u8", MEDIA);
      AnalysisReport r = analyze(f, D + "index.m3u8");
      assertEquals("hls-analyzer", r.tool());
      assertEquals("media", r.playlistType());
      assertEquals(D + "index.m3u8", r.url());
      assertEquals(AnalysisReport.Status.OK, r.status());
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      PlaylistReport p = r.playlists().get(0);
      assertEquals("media", p.role());
      assertEquals("media", p.type());
      assertEquals(3, p.version());
      assertEquals(2L, p.targetDuration());
      assertEquals(2, p.segmentCount());
      assertEquals(4.0, p.totalDuration());
      assertFalse(p.live());
      assertEquals("VOD", p.playlistType());
      assertNull(p.segments(), "segments=0: nothing downloaded");
      assertTrue(r.notes().isEmpty());
      assertTrue(r.excerpts().get(D + "index.m3u8").startsWith("#EXTM3U"));
      assertTrue(r.durationMs() >= 0);
      assertTrue(r.startedAt() != null);
    }

    @Test
    void topLevelHttpErrorThrows() {
      MapFetcher f = new MapFetcher().status(MASTER, 404);
      FetchException e = assertThrows(FetchException.class, () -> analyze(f, MASTER));
      assertEquals(404, e.status());
      assertEquals("HTTP 404", e.getMessage());
    }

    @Test
    void topLevelTransportErrorPropagates() {
      MapFetcher f = new MapFetcher().fail(MASTER, "connection refused");
      assertEquals("connection refused", assertThrows(FetchException.class, () -> analyze(f, MASTER)).getMessage());
    }

    @Test
    void segmentsAreProbedForTopLevelMedia() throws Exception {
      MapFetcher f = new MapFetcher().ok(D + "index.m3u8", MEDIA).ok(D + "s0.ts", Fixtures.bytes("media/seg0.ts"),
          "video/mp2t");
      AnalysisReport r = analyze(f, D + "index.m3u8", new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1, 1));
      assertEquals(1, r.playlists().get(0).segments().size());
      assertEquals(List.of(D + "index.m3u8", D + "s0.ts"), f.calledUris());
      assertEquals(1, r.notes().size(), "ffprobe-missing note");
      assertTrue(r.notes().get(0).startsWith("ffprobe was not found"), r.notes().get(0));
    }

    @Test
    void inputWithoutExtM3uIsNotFollowed() throws Exception {
      MapFetcher f = new MapFetcher().ok(D + "list.txt", lines("v1.m3u8", "v2.m3u8").getBytes(StandardCharsets.UTF_8),
          "text/plain");
      AnalysisReport r = analyze(f, D + "list.txt", new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1, 1));
      assertEquals(List.of(D + "list.txt"), f.calledUris(), "nothing listed in a non-playlist is fetched");
      PlaylistReport p = r.playlists().get(0);
      assertEquals("input", p.role());
      assertEquals("not an HLS playlist (no #EXTM3U)", p.error());
      assertTrue(codes(r.findings()).contains("MISSING_EXTM3U"), describe(r.findings()));
      assertTrue(codes(r.findings()).contains("PLAYLIST_CONTENT_TYPE"), describe(r.findings()));
      assertTrue(r.excerpts().isEmpty(), "a non-playlist body is never excerpted");
    }

    @Test
    void contentTypeIsOnlyCheckedWhenThePathIsNotM3u8() throws Exception {
      MapFetcher ok = new MapFetcher().ok(D + "live", MEDIA.getBytes(StandardCharsets.UTF_8),
          "application/vnd.apple.mpegurl; charset=utf-8");
      assertTrue(withCode(analyze(ok, D + "live").findings(), "PLAYLIST_CONTENT_TYPE").isEmpty());
      MapFetcher legacy = new MapFetcher().ok(D + "live", MEDIA.getBytes(StandardCharsets.UTF_8), "audio/mpegurl");
      assertTrue(withCode(analyze(legacy, D + "live").findings(), "PLAYLIST_CONTENT_TYPE").isEmpty());
      MapFetcher m3u = new MapFetcher().ok(D + "a.m3u", MEDIA.getBytes(StandardCharsets.UTF_8), null);
      assertTrue(withCode(analyze(m3u, D + "a.m3u").findings(), "PLAYLIST_CONTENT_TYPE").isEmpty());

      MapFetcher odd = new MapFetcher().ok(D + "live", MEDIA.getBytes(StandardCharsets.UTF_8), ";");
      single(analyze(odd, D + "live").findings(), "PLAYLIST_CONTENT_TYPE");
      MapFetcher bad = new MapFetcher().ok(D + "live", MEDIA.getBytes(StandardCharsets.UTF_8), null);
      Finding f = single(analyze(bad, D + "live").findings(), "PLAYLIST_CONTENT_TYPE");
      assertEquals(Severity.WARNING, f.severity());
      assertTrue(f.message().contains("'none'"), f.message());
    }

    @Test
    void longPlaylistExcerptIsTruncated() throws Exception {
      List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-TARGETDURATION:2"));
      for (int i = 0; i < 60; i++) {
        l.add("#EXTINF:2,");
        l.add("s" + i + ".ts");
      }
      MapFetcher f = new MapFetcher().ok(D + "long.m3u8", lines(l.toArray(String[]::new)));
      String excerpt = analyze(f, D + "long.m3u8").excerpts().get(D + "long.m3u8");
      assertEquals(81, excerpt.split("\n").length);
      assertTrue(excerpt.endsWith("# ... 42 more lines"), excerpt.substring(excerpt.length() - 40));
    }

    @Test
    void findingsAreSortedBySeverityThenSourceThenLine() throws Exception {
      MapFetcher f = new MapFetcher().ok(D + "index.m3u8", lines("#EXTM3U", "#EXT-X-CUSTOM:1",
          "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "a.ts ", "b.ts", "#EXTINF:x,", "c.ts", "#EXT-X-ENDLIST"));
      List<Finding> findings = analyze(f, D + "index.m3u8").findings();
      List<Finding> sorted = new ArrayList<>(findings);
      sorted.sort(AnalysisReport.ORDER);
      assertEquals(sorted, findings);
      assertEquals(Severity.ERROR, findings.get(0).severity());
      assertEquals(Severity.INFO, findings.get(findings.size() - 1).severity());
    }
  }

  @Nested
  class MasterPlaylists {

    private MapFetcher masterWithEverything() {
      return new MapFetcher()
          .ok(MASTER, master(
              "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"English\",URI=\"audio/en.m3u8\"",
              "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\",URI=\"subs/en.m3u8\"",
              "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"CC1\",INSTREAM-ID=\"CC1\"",
              "#EXT-X-STREAM-INF:BANDWIDTH=200000," + VARIANT_ATTRS + ",AUDIO=\"aud\",SUBTITLES=\"subs\","
                  + "CLOSED-CAPTIONS=\"cc\"",
              "v1/index.m3u8",
              "#EXT-X-STREAM-INF:BANDWIDTH=400000," + VARIANT_ATTRS + ",AUDIO=\"aud\",SUBTITLES=\"subs\","
                  + "CLOSED-CAPTIONS=\"cc\"",
              "v2/index.m3u8",
              "#EXT-X-STREAM-INF:BANDWIDTH=400000," + VARIANT_ATTRS + ",AUDIO=\"aud\",SUBTITLES=\"subs\","
                  + "CLOSED-CAPTIONS=\"cc\"",
              "v2/index.m3u8",
              "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=50000,RESOLUTION=160x90,URI=\"v1/iframes.m3u8\""))
          .ok(D + "v1/index.m3u8", MEDIA).ok(D + "v2/index.m3u8", MEDIA)
          .ok(D + "audio/en.m3u8", MEDIA).ok(D + "subs/en.m3u8", MEDIA)
          .ok(D + "v1/iframes.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:4", "#EXT-X-TARGETDURATION:2",
              "#EXT-X-I-FRAMES-ONLY", "#EXT-X-BYTERANGE:1000@0", "#EXTINF:2.0,", "s0.ts", "#EXT-X-ENDLIST"));
    }

    @Test
    void visitsEveryVariantRenditionAndIFramePlaylistOnce() throws Exception {
      MapFetcher f = masterWithEverything();
      AnalysisReport r = analyze(f, MASTER);
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      assertEquals(List.of(MASTER, D + "v1/index.m3u8", D + "v2/index.m3u8", D + "audio/en.m3u8",
          D + "subs/en.m3u8", D + "v1/iframes.m3u8"), f.calledUris(), "de-duplicated, in master order");
      assertEquals(List.of("master", "variant", "variant", "audio", "subtitles", "iframe"),
          r.playlists().stream().map(PlaylistReport::role).toList());
      PlaylistReport m = r.playlists().get(0);
      assertEquals(3, m.variantCount());
      assertEquals(3, m.renditionCount());
      assertEquals("English (aud)", r.playlists().get(3).label());
      assertEquals("160x90", r.playlists().get(5).label());
      assertEquals("master", r.playlistType());
    }

    @Test
    void variantModeFirstAndNone() throws Exception {
      MapFetcher first = masterWithEverything();
      analyze(first, MASTER, new AnalysisOptions(AnalysisOptions.VariantMode.FIRST, 0, 1));
      assertEquals(List.of(MASTER, D + "v1/index.m3u8"), first.calledUris());

      MapFetcher none = masterWithEverything();
      AnalysisReport r = analyze(none, MASTER, new AnalysisOptions(AnalysisOptions.VariantMode.NONE, 0, 1));
      assertEquals(List.of(MASTER), none.calledUris());
      assertEquals(1, r.playlists().size());
    }

    @Test
    void renditionRolesAreAFixedSet() throws Exception {
      MapFetcher f = new MapFetcher().ok(MASTER, master(
          "#EXT-X-MEDIA:TYPE=VIDEO,GROUP-ID=\"v\",NAME=\"Angle\",URI=\"video.m3u8\"",
          "#EXT-X-MEDIA:TYPE=\u001b[31mEVIL,GROUP-ID=\"x\",NAME=\"x\",URI=\"weird.m3u8\"",
          "#EXT-X-MEDIA:GROUP-ID=\"y\",NAME=\"y\",URI=\"untyped.m3u8\"",
          "#EXT-X-STREAM-INF:BANDWIDTH=1," + VARIANT_ATTRS, "v.m3u8"))
          .ok(D + "video.m3u8", MEDIA).ok(D + "weird.m3u8", MEDIA).ok(D + "untyped.m3u8", MEDIA)
          .ok(D + "v.m3u8", MEDIA);
      List<String> roles = analyze(f, MASTER).playlists().stream().map(PlaylistReport::role).toList();
      assertEquals(List.of("master", "variant", "video", "rendition", "rendition"), roles);
    }

    @Test
    void unreachableVariants() throws Exception {
      MapFetcher f = new MapFetcher().ok(MASTER, master(
          "#EXT-X-STREAM-INF:BANDWIDTH=1," + VARIANT_ATTRS, "gone.m3u8",
          "#EXT-X-STREAM-INF:BANDWIDTH=2," + VARIANT_ATTRS, "broken.m3u8"))
          .status(D + "gone.m3u8", 404).fail(D + "broken.m3u8", "connection reset");
      AnalysisReport r = analyze(f, MASTER);
      List<Finding> u = withCode(r.findings(), "PLAYLIST_UNREACHABLE");
      assertEquals(2, u.size(), describe(r.findings()));
      assertTrue(u.stream().allMatch(x -> x.severity() == Severity.ERROR && x.source().equals(MASTER)));
      assertEquals(List.of(4, 6), u.stream().map(Finding::line).toList(), "points at the URI lines in the master");
      assertTrue(u.get(0).message().contains("returned HTTP 404"), u.get(0).message());
      assertTrue(u.get(1).message().contains("connection reset"), u.get(1).message());
      assertEquals("HTTP 404", r.playlists().get(1).error());
      assertEquals("connection reset", r.playlists().get(2).error());
      assertEquals(AnalysisReport.Status.FAIL, r.status());
    }

    @Test
    void variantThatIsAMasterPlaylist() throws Exception {
      MapFetcher f = new MapFetcher().ok(MASTER, master("#EXT-X-STREAM-INF:BANDWIDTH=1," + VARIANT_ATTRS, "m2.m3u8"))
          .ok(D + "m2.m3u8", master("#EXT-X-STREAM-INF:BANDWIDTH=1," + VARIANT_ATTRS, "v.m3u8"));
      Finding v = single(analyze(f, MASTER).findings(), "VARIANT_NOT_MEDIA_PLAYLIST");
      assertEquals(4, v.line());
      assertTrue(v.message().contains("is a master playlist"), v.message());
      assertEquals(2, f.calls().size(), "a nested master is not followed further");
    }

    @Test
    void iFramePlaylistMustBeIFramesOnlyAndIsNotProbed() throws Exception {
      MapFetcher f = new MapFetcher().ok(MASTER, master("#EXT-X-STREAM-INF:BANDWIDTH=1," + VARIANT_ATTRS, "v.m3u8",
          "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,URI=\"i.m3u8\""))
          .ok(D + "v.m3u8", MEDIA).ok(D + "i.m3u8", MEDIA);
      AnalysisReport r = analyze(f, MASTER, new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1, 1));
      Finding i = single(r.findings(), "IFRAME_PLAYLIST_NOT_IFRAMES_ONLY");
      assertEquals(5, i.line());
      assertEquals(Severity.ERROR, i.severity());
      assertEquals(1, f.callsTo(D + "s0.ts"), "only the variant's segment is downloaded, not the iframe one");
    }

    @Test
    void nonPlaylistVariantBodyIsReportedButNeverEchoed() throws Exception {
      String secret = "token-sentinel-6f1d2c";
      MapFetcher f = new MapFetcher().ok(MASTER, master("#EXT-X-STREAM-INF:BANDWIDTH=1," + VARIANT_ATTRS,
          "http://169.254.169.254/latest/meta-data/iam", "#EXT-X-STREAM-INF:BANDWIDTH=2," + VARIANT_ATTRS, "v.m3u8"))
          .ok("http://169.254.169.254/latest/meta-data/iam",
              ("{\"Code\":\"Success\",\"Token\":\"" + secret + "\"}\nrole/" + secret + "\n").getBytes(
                  StandardCharsets.UTF_8), "text/plain")
          .ok(D + "v.m3u8", MEDIA);
      AnalysisReport r = analyze(f, MASTER, new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1, 1));

      Finding n = single(r.findings(), "NOT_A_PLAYLIST_RESPONSE");
      assertEquals(Severity.ERROR, n.severity());
      assertEquals(MASTER, n.source());
      assertEquals(4, n.line());
      assertEquals("RFC 8216 §4.3.1.1", n.reference());
      PlaylistReport p = r.playlists().get(1);
      assertEquals("not an HLS playlist (no #EXTM3U)", p.error());
      assertTrue(withCode(r.findings(), "PLAYLIST_CONTENT_TYPE").isEmpty(), "not validated further");
      assertTrue(withCode(r.findings(), "EXTINF_MISSING").isEmpty(), "not validated further");
      assertFalse(f.calledUris().stream().anyMatch(u -> u.contains("role")), "nothing in the body is fetched");
      assertEquals(java.util.Set.of(MASTER, D + "v.m3u8"), r.excerpts().keySet(),
          "the first *real* variant is excerpted instead");

      String prompt = ReviewPromptTestAccess.userContent(r);
      assertFalse(prompt.contains(secret), "the body must not reach the AI prompt");
      assertFalse(new ai.hlsanalyzer.report.JsonRenderer().render(r).contains(secret));
    }

    @Test
    void remoteMasterCannotReadLocalFiles(@TempDir Path dir) throws Exception {
      String secret = "local-file-sentinel-9a7b";
      Path local = Files.writeString(dir.resolve("secret.m3u8"), lines("#EXTM3U", "# " + secret,
          "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "s.ts", "#EXT-X-ENDLIST"));
      try (TestServer server = TestServer.start()) {
        server.playlist("/master.m3u8", master("#EXT-X-STREAM-INF:BANDWIDTH=1," + VARIANT_ATTRS,
            local.toUri().toString()));
        HttpFetcher fetcher = new HttpFetcher(Duration.ofSeconds(5), "test", false);
        AnalysisReport r = new Analyzer(fetcher, new SegmentChecker(fetcher, null),
            new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1, 1), null).analyze(server.uri("/master.m3u8"));
        Finding u = single(r.findings(), "PLAYLIST_UNREACHABLE");
        assertTrue(u.message().contains("refusing to read a local file"), u.message());
        assertFalse(ReviewPromptTestAccess.userContent(r).contains(secret));
        assertEquals(1, r.excerpts().size());
      }
    }

    @Test
    void validMasterFixtureIsClean() throws Exception {
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      AnalysisReport r = new Analyzer(files, new SegmentChecker(files, null), AnalysisOptions.defaults(), null)
          .analyze(Fixtures.uri("media/valid-master.m3u8"));
      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      assertEquals(AnalysisReport.Status.OK, r.status());
      assertEquals(1, r.playlists().get(1).segments().size());
    }

    @Test
    void sdtFirstFixtureWarns() throws Exception {
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      AnalysisReport r = new Analyzer(files, new SegmentChecker(files, null), AnalysisOptions.defaults(), null)
          .analyze(Fixtures.uri("media/sdt-first.m3u8"));
      assertEquals(List.of("TS_PAT_NOT_FIRST"), codes(r.findings()));
      assertEquals(AnalysisReport.Status.WARN, r.status());
    }

    @Test
    void mismatchFixture() throws Exception {
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      AnalysisReport noProbe = new Analyzer(files, new SegmentChecker(files, null), AnalysisOptions.defaults(), null)
          .analyze(Fixtures.uri("media/master-mismatch.m3u8"));
      assertEquals(List.of("BANDWIDTH_EXCEEDED"), codes(noProbe.findings()), describe(noProbe.findings()));

      assumeFfprobe();
      AnalysisReport probed = new Analyzer(files, new SegmentChecker(files, FfprobeSupport.ffprobe()),
          AnalysisOptions.defaults(), null).analyze(Fixtures.uri("media/master-mismatch.m3u8"));
      assertTrue(codes(probed.findings()).containsAll(List.of("BANDWIDTH_EXCEEDED", "CODECS_MISMATCH",
          "RESOLUTION_MISMATCH")), describe(probed.findings()));
      assertTrue(probed.notes().isEmpty());
    }

    @Test
    void masterIndependentSegmentsFlagIsPassedToMediaChecks() throws Exception {
      assumeFfprobe();
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      SegmentChecker checker = new SegmentChecker(files, FfprobeSupport.ffprobe());
      AnalysisReport viaMaster = new Analyzer(files, checker, AnalysisOptions.defaults(), null)
          .analyze(Fixtures.uri("media/indep-master.m3u8"));
      Finding f = single(viaMaster.findings(), "INDEPENDENT_SEGMENT_NO_KEYFRAME");
      assertEquals(Severity.ERROR, f.severity());

      AnalysisReport direct = new Analyzer(files, checker, AnalysisOptions.defaults(), null)
          .analyze(Fixtures.uri("media/nokey-media.m3u8"));
      assertTrue(withCode(direct.findings(), "INDEPENDENT_SEGMENT_NO_KEYFRAME").isEmpty(),
          "the media playlist alone does not declare EXT-X-INDEPENDENT-SEGMENTS: " + describe(direct.findings()));

      AnalysisReport valid = new Analyzer(files, checker, AnalysisOptions.defaults(), null)
          .analyze(Fixtures.uri("media/valid-master.m3u8"));
      assertTrue(valid.findings().isEmpty(), describe(valid.findings()));
    }
  }

  @Nested
  class CrossChecks {

    private static final String LIVE = lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
        "#EXTINF:2.0,", "s0.ts", "#EXTINF:2.0,", "s1.ts", "#EXTINF:2.0,", "s2.ts");

    private MapFetcher twoVariants(String a, String b) {
      return new MapFetcher().ok(MASTER, master("#EXT-X-STREAM-INF:BANDWIDTH=1," + VARIANT_ATTRS, "a.m3u8",
          "#EXT-X-STREAM-INF:BANDWIDTH=2," + VARIANT_ATTRS, "b.m3u8")).ok(D + "a.m3u8", a).ok(D + "b.m3u8", b);
    }

    @Test
    void liveAndVodMixed() throws Exception {
      Finding f = single(analyze(twoVariants(MEDIA, LIVE), MASTER).findings(), "VARIANTS_LIVE_MISMATCH");
      assertEquals(Severity.WARNING, f.severity());
      assertEquals(MASTER, f.source());
      assertTrue(f.message().startsWith("1 of 2"), f.message());
    }

    @Test
    void vodDurationsDiffer() throws Exception {
      String longer = MEDIA.replace("#EXT-X-ENDLIST", "#EXTINF:2.0,\ns2.ts\n#EXTINF:2.0,\ns3.ts\n#EXT-X-ENDLIST");
      Finding f = single(analyze(twoVariants(MEDIA, longer), MASTER).findings(), "VARIANT_DURATION_MISMATCH");
      assertEquals(Severity.WARNING, f.severity());
      String withinTarget = MEDIA.replace("#EXT-X-ENDLIST", "#EXTINF:2.0,\ns2.ts\n#EXT-X-ENDLIST");
      assertTrue(withCode(analyze(twoVariants(MEDIA, withinTarget), MASTER).findings(), "VARIANT_DURATION_MISMATCH")
          .isEmpty(), "a difference of one target duration is tolerated");
    }

    @Test
    void targetDurationsDiffer() throws Exception {
      Finding f = single(analyze(twoVariants(MEDIA, MEDIA.replace("TARGETDURATION:2", "TARGETDURATION:3")), MASTER)
          .findings(), "VARIANT_TARGET_DURATIONS_DIFFER");
      assertEquals(Severity.INFO, f.severity());
      assertTrue(f.message().contains("[2, 3]"), f.message());
    }

    @Test
    void discontinuitiesDifferFixture() throws Exception {
      HttpFetcher files = new HttpFetcher(Duration.ofSeconds(5), "test", true);
      AnalysisReport r = new Analyzer(files, new SegmentChecker(files, null),
          new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1), null).analyze(Fixtures.uri("media/disc-master.m3u8"));
      Finding f = single(r.findings(), "VARIANT_DISCONTINUITIES_DIFFER");
      assertEquals(Severity.WARNING, f.severity());
      assertEquals("RFC 8216 §6.2.4", f.reference());
      assertEquals(Fixtures.uri("media/disc-master.m3u8").toString(), f.source());
      assertTrue(f.message().contains("[1, 0]"), f.message());
    }

    @Test
    void discontinuitySequenceOffsetsCountTowardsTheTotal() throws Exception {
      String withDisc = MEDIA.replace("#EXTINF:2.0,\ns1.ts", "#EXT-X-DISCONTINUITY\n#EXTINF:2.0,\ns1.ts");
      String withSeq = MEDIA.replace("#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-DISCONTINUITY-SEQUENCE:1");
      assertTrue(withCode(analyze(twoVariants(withDisc, withSeq), MASTER).findings(), "VARIANT_DISCONTINUITIES_DIFFER")
          .isEmpty());
      assertEquals(1, withCode(analyze(twoVariants(withDisc, MEDIA), MASTER).findings(),
          "VARIANT_DISCONTINUITIES_DIFFER").size());
    }

    @Test
    void liveVariantsAreNotComparedForDiscontinuitiesOrDuration() throws Exception {
      String liveDisc = LIVE.replace("#EXTINF:2.0,\ns1.ts", "#EXT-X-DISCONTINUITY\n#EXTINF:2.0,\ns1.ts");
      List<String> c = codes(analyze(twoVariants(LIVE, liveDisc + "#EXTINF:2.0,\ns3.ts\n#EXTINF:2.0,\ns4.ts\n"), MASTER)
          .findings());
      assertFalse(c.contains("VARIANT_DISCONTINUITIES_DIFFER"), c.toString());
      assertFalse(c.contains("VARIANT_DURATION_MISMATCH"), c.toString());
    }

    @Test
    void singleVariantHasNoCrossChecks() throws Exception {
      MapFetcher f = new MapFetcher().ok(MASTER, master("#EXT-X-STREAM-INF:BANDWIDTH=100000," + VARIANT_ATTRS, "a.m3u8"))
          .ok(D + "a.m3u8", MEDIA);
      assertTrue(analyze(f, MASTER).findings().isEmpty());
    }
  }

  @Nested
  class Parallelism {

    /** A master with 12 variants that each produce different findings, served with random delays. */
    private MapFetcher randomlySlow(long seed) {
      Random random = new Random(seed);
      List<String> body = new ArrayList<>();
      MapFetcher f = new MapFetcher();
      for (int i = 0; i < 12; i++) {
        body.add("#EXT-X-STREAM-INF:BANDWIDTH=" + (100000 + i) + "," + VARIANT_ATTRS);
        body.add("v" + i + ".m3u8");
        String media = MEDIA.replace("TARGETDURATION:2", "TARGETDURATION:" + (2 + i % 3))
            .replace("s1.ts", i % 2 == 0 ? "s1.ts" : "bad uri " + i + ".ts");
        int delay = random.nextInt(15);
        byte[] bytes = media.getBytes(StandardCharsets.UTF_8);
        f.respond(D + "v" + i + ".m3u8", c -> {
          try {
            Thread.sleep(delay);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          return new Response(c.uri(), c.uri(), 200, bytes, MapFetcher.M3U8, delay, false);
        });
      }
      f.ok(MASTER, master(body.toArray(String[]::new)));
      return f;
    }

    @Test
    void parallelRunsMatchSequentialOrder() throws Exception {
      AnalysisReport sequential = analyze(randomlySlow(1), MASTER,
          new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1));
      for (long seed = 2; seed < 5; seed++) {
        List<String> progress = new CopyOnWriteArrayList<>();
        MapFetcher f = randomlySlow(seed);
        AnalysisReport parallel = new Analyzer(f, new SegmentChecker(f, null),
            new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 8), progress::add).analyze(URI.create(MASTER));
        assertEquals(sequential.findings(), parallel.findings(), "findings order with seed " + seed);
        assertEquals(sequential.playlists(), parallel.playlists(), "playlist order with seed " + seed);
        assertEquals(sequential.excerpts(), parallel.excerpts());
        assertEquals(13, progress.size(), "one progress line for the master and one per variant");
      }
      assertFalse(sequential.findings().isEmpty());
    }

    @Test
    void jobsAreClampedAndDefaultIsFour() throws Exception {
      assertEquals(4, new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1).jobs());
      assertEquals(AnalysisOptions.VariantMode.ALL, AnalysisOptions.defaults().variants());
      assertEquals(1, AnalysisOptions.defaults().segmentsPerPlaylist());
      AnalysisReport r = analyze(randomlySlow(9), MASTER, new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 0));
      assertEquals(13, r.playlists().size(), "jobs=0 still processes everything");
    }
  }

  @Nested
  class MergeRepeats {

    private Finding f(Severity s, String code, String msg, String source, Integer line) {
      return new Finding(s, code, msg, source, line, "RFC 8216 §3.2");
    }

    @Test
    void identicalLinelessFindingsFromDifferentSourcesCollapse() {
      List<Finding> merged = Analyzer.mergeRepeats(List.of(
          f(Severity.WARNING, "TS_PAT_NOT_FIRST", "PAT not first.", "a.ts", null),
          f(Severity.WARNING, "TS_PAT_NOT_FIRST", "PAT not first.", "b.ts", null),
          f(Severity.WARNING, "TS_PAT_NOT_FIRST", "PAT not first.", "c.ts", null)));
      assertEquals(1, merged.size());
      assertEquals("PAT not first. Also seen in 2 other place(s).", merged.get(0).message());
      assertEquals("a.ts", merged.get(0).source());
      assertEquals("RFC 8216 §3.2", merged.get(0).reference());
    }

    @Test
    void sameSourceDuplicatesCollapseWithoutANote() {
      List<Finding> merged = Analyzer.mergeRepeats(List.of(
          f(Severity.ERROR, "X", "m", "a", null), f(Severity.ERROR, "X", "m", "a", null)));
      assertEquals(List.of(f(Severity.ERROR, "X", "m", "a", null)), merged);
    }

    @Test
    void lineFindingsAndDifferentSeveritiesStayApart() {
      List<Finding> in = List.of(
          f(Severity.ERROR, "X", "m", "a", 3), f(Severity.ERROR, "X", "m", "b", 3),
          f(Severity.WARNING, "Y", "m", "a", null), f(Severity.INFO, "Y", "m", "b", null),
          f(Severity.WARNING, "Y", "other", "c", null));
      assertEquals(in, Analyzer.mergeRepeats(in));
    }

    @Test
    void keepsFirstSeenOrder() {
      List<Finding> in = new ArrayList<>(List.of(f(Severity.INFO, "A", "1", "x", null),
          f(Severity.ERROR, "B", "2", "x", null)));
      Collections.reverse(in);
      assertEquals(in, Analyzer.mergeRepeats(in));
    }
  }

  /** What --fix and --compare get after an analysis. */
  @Nested
  class LoadedPlaylists {

    private static final String TWO = master("#EXT-X-STREAM-INF:BANDWIDTH=2," + VARIANT_ATTRS, "b.m3u8",
        "#EXT-X-STREAM-INF:BANDWIDTH=1," + VARIANT_ATTRS, "a.m3u8", "#EXT-X-STREAM-INF:BANDWIDTH=3," + VARIANT_ATTRS, "gone.m3u8");

    private Analyzer analyzed(MapFetcher f, String uri) throws FetchException {
      Analyzer a = new Analyzer(f, new SegmentChecker(f, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1), null);
      a.analyze(URI.create(uri));
      return a;
    }

    private static MapFetcher moved(MapFetcher f, String from, String to, String body) {
      return f.respond(from, c -> new Response(c.uri(), URI.create(to), 200, body.getBytes(StandardCharsets.UTF_8), MapFetcher.M3U8, 1, false));
    }

    private static List<String> requested(Analyzer a) {
      return a.documents().stream().map(d -> d.requested().toString()).toList();
    }

    @Test
    void theInputIsFirst() throws Exception {
      Analyzer a = analyzed(new MapFetcher().ok(MASTER, TWO).ok(D + "a.m3u8", MEDIA).ok(D + "b.m3u8", MEDIA), MASTER);
      assertEquals(List.of(MASTER, D + "a.m3u8", D + "b.m3u8"), requested(a), "without the one that wasn't there");
      assertEquals(List.of(TWO, MEDIA, MEDIA), a.documents().stream().map(TextAnalysis.Document::text).toList());
      assertEquals(3, a.playlists().size());
    }

    @Test
    void twoAddressesForOneFile() throws Exception {
      String one = "https://cdn.example.com/one.m3u8";
      MapFetcher f = moved(moved(new MapFetcher(), D + "a.m3u8", one, MEDIA), D + "b.m3u8", one, MEDIA);
      Analyzer a = analyzed(moved(f, "https://example.com/go", MASTER, TWO), "https://example.com/go");
      assertEquals(List.of(MASTER, one), a.playlists().stream().map(r -> r.finalUri().toString()).toList(), "each file once");
      assertEquals("https://example.com/go", requested(a).get(0));
      assertEquals(List.of(D + "a.m3u8", D + "b.m3u8"), requested(a).stream().skip(1).sorted().toList(), "as the master playlist gives them");
      assertEquals(List.of(MASTER, one, one), a.documents().stream().map(d -> d.uri().toString()).toList());
    }

    @Test
    void onlyThoseOfTheLastAnalysis() throws Exception {
      MapFetcher f = new MapFetcher().ok(MASTER, TWO).ok(D + "a.m3u8", MEDIA).ok(D + "b.m3u8", MEDIA);
      Analyzer a = analyzed(f, MASTER);
      a.analyze(URI.create(D + "a.m3u8"));
      assertEquals(List.of(D + "a.m3u8"), requested(a));
    }
  }
}
