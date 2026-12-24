package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fmp4.fragment;
import static ai.hlsanalyzer.testutil.Fmp4.pictures;
import static ai.hlsanalyzer.testutil.Fmp4.traf;
import static ai.hlsanalyzer.testutil.Fmp4.video;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.TimestampRules.Checked;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.probe.Container;
import ai.hlsanalyzer.probe.Container.Times;
import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Exact times across segments and qualities. All segments here last 6 seconds. */
class ContainerRulesTest {

  private static final URI URL = URI.create("https://example.com/v.m3u8");
  private static final String END = "#EXT-X-ENDLIST\n";

  private static Playlist playlist(String end, String... between) {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
    for (int i = 0; i < 4; i++) {
      s.append(i < between.length ? between[i] : "").append("#EXTINF:6,\n").append(i).append(".m4s\n");
    }
    return PlaylistParser.parse(s + end, URL);
  }

  private static Times video(double start) {
    return video(start, "h264");
  }

  private static Times video(double start, String codec) {
    return new Times("video", codec, Math.round(start * 90_000), Math.round((start + 6) * 90_000), 90_000);
  }

  private static SegmentReport report(int sequence, String codec, Container c) {
    ProbeResult probe = codec == null ? null : new ProbeResult("mov,mp4", 6.0, 0.0, List.of(new ProbeResult.StreamInfo("video", codec, null, null, null,
        null, null, null)), 6.0, null);
    return new SegmentReport(sequence, "https://example.com/" + sequence + ".m4s", 200, 1L, 6.0, null, false, probe, null, null, null, null, null, null, null,
        c, false);
  }

  private static Checked checked(Playlist p, String brand, String codec, Double... starts) {
    List<SegmentReport> out = new ArrayList<>();
    for (int i = 0; i < starts.length; i++) {
      if (starts[i] != null) {
        out.add(report(i, codec, new Container("fmp4", List.of(), brand, 1, Map.of(1L, video(starts[i], codec)))));
      }
    }
    return new Checked(p, out);
  }

  private static void clean(List<Finding> found) {
    assertEquals(List.of(), codes(found), describe(found));
  }

  @Nested
  class Continuity {

    private List<Finding> of(Double... starts) {
      return ContainerRules.continuity(checked(playlist(END), null, null, starts));
    }

    @Test
    void segmentsThatContinueEachOther() {
      clean(of(0.0, 6.0, 12.0));
      clean(of(0.0, 6.0015, 12.0));
      clean(of(0.0, null, 12.3));
      clean(of());
    }

    @ParameterizedTest
    @CsvSource({"6.04, 0.040s after", "5.9, 0.100s before", "6.5, 0.500s after"})
    void segmentsThatDoNot(double second, String says) {
      List<Finding> found = of(0.0, second, 99.0);
      assertEquals(List.of("FMP4_TIME_GAP"), codes(found), describe(found));
      assertEquals(Severity.WARNING, found.get(0).severity());
      assertEquals("https://example.com/1.m4s", found.get(0).source());
      assertTrue(found.get(0).message().startsWith("This segment starts " + says), found.get(0).message());
    }

    /** {@link TimestampRules} reports these, for all formats. */
    @Test
    void largeGapsAreReportedElsewhere() {
      clean(of(0.0, 6.6));
      clean(of(0.0, 0.0));
    }

    @Test
    void theFirstGapIsEnough() {
      assertEquals(1, of(0.0, 6.1, 12.2, 18.3).size());
    }

    @Test
    void announcedDiscontinuities() {
      clean(ContainerRules.continuity(checked(playlist(END, "", "#EXT-X-DISCONTINUITY\n"), null, null, 0.0, 6.1, 12.1)));
    }

    @Test
    void framesForSeeking() {
      Playlist p = PlaylistParser.parse("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-I-FRAMES-ONLY\n#EXTINF:6,\n0.m4s\n#EXTINF:6,\n1.m4s\n" + END, URL);
      clean(ContainerRules.continuity(checked(p, null, null, 0.0, 6.1)));
    }

    private List<Finding> pair(Times a, Times b) {
      return ContainerRules.continuity(new Checked(playlist(END), List.of(report(0, null, new Container("fmp4", null, null, 1, Map.of(1L, a))),
          report(1, null, new Container("fmp4", null, null, 1, Map.of(1L, b))))));
    }

    @Test
    void timesThatCannotBeCompared() {
      clean(pair(new Times("video", "h264", 0, null, 90_000), video(6.1)));
      clean(pair(new Times("video", "h264", 0, 6000L, 1000), video(6.1)));
      clean(pair(new Times("audio", "mp4a", 0, 540_000L, 90_000), video(6.1)));
      assertEquals(1, pair(video(0), video(6.1)).size());
    }

    @Test
    void segmentsThatWereNotRead() {
      clean(ContainerRules.continuity(new Checked(playlist(END), List.of(report(0, null, null), report(1, "h264", null)))));
      clean(ContainerRules.continuity(new Checked(playlist(END), null)));
    }
  }

  @Nested
  class Alignment {

    private final Checked usual = checked(playlist(END), "cmfc", "h264", 0.0, 6.0, 12.0);

    private void differ(List<Finding> found, String says) {
      assertEquals(List.of("CMAF_SEGMENTS_NOT_ALIGNED"), codes(found), describe(found));
      assertTrue(found.get(0).message().contains(says), found.get(0).message());
    }

    @Test
    void sameTimes() {
      clean(ContainerRules.alignment(List.of(usual, checked(playlist(END), "cmf2", "h264", 0.001, 6.0, null)), false));
      clean(ContainerRules.alignment(List.of(usual), false));
      clean(ContainerRules.alignment(List.of(), false));
    }

    @Test
    void otherTimes() {
      differ(ContainerRules.alignment(List.of(usual, checked(playlist(END), "cmfc", "h264", 0.0, 6.04, 12.08)), false),
          "Segment 2 of this quality starts at 6.040s, but at 6.000s in the first one");
      differ(ContainerRules.alignment(List.of(usual, checked(playlist(END), "cmfc", "h264", 0.0, 8.0, 12.0)), false), "starts at 8.000s");
      differ(ContainerRules.alignment(List.of(usual, checked(playlist(END), "cmfc", "h264", 0.4)), false), "Segment 1 ");
    }

    /** VARIANT_TIMESTAMPS_DIFFER says that. */
    @Test
    void anotherBeginningIsReportedElsewhere() {
      clean(ContainerRules.alignment(List.of(usual, checked(playlist(END), "cmfc", "h264", 10.0)), false));
    }

    @Test
    void otherCodecs() {
      Checked hevc = checked(playlist(END), "cmfc", "hevc", 0.0, 4.0, 8.0);
      clean(ContainerRules.alignment(List.of(usual, hevc), false));
      differ(ContainerRules.alignment(List.of(usual, hevc, checked(playlist(END), "cmfc", "hevc", 0.0, 6.0)), false), "but at 4.000s");
    }

    @Test
    void onlyCmafThatIsComplete() {
      Double[] other = {0.0, 6.1};
      clean(ContainerRules.alignment(List.of(usual, checked(playlist(END), null, "h264", other)), false));
      clean(ContainerRules.alignment(List.of(usual, checked(playlist(""), "cmfc", "h264", other)), false));
      clean(ContainerRules.alignment(List.of(checked(playlist(""), "cmfc", "h264", 0.0, 6.0), usual), false));
    }
  }

  // ---------------------------------------------------------------- the whole analysis

  /** Two qualities of a stream, checked without ffprobe. */
  @Nested
  class Streams {

    private static final String BASE = "https://example.com/v/";
    private final MapFetcher net = new MapFetcher();

    private void quality(String name, byte[] init, byte[]... segments) {
      StringBuilder list = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:1\n#EXT-X-MAP:URI=\"" + name + ".mp4\"\n");
      net.ok(BASE + name + ".mp4", init, "video/mp4");
      for (int i = 0; i < segments.length; i++) {
        list.append("#EXTINF:0.1,\n").append(name).append(i).append(".m4s\n");
        net.ok(BASE + name + i + ".m4s", segments[i], "video/mp4");
      }
      net.ok(BASE + name + ".m3u8", list + END);
    }

    private List<String> analyze(AnalysisOptions.Profile profile, String secondCodec) throws Exception {
      net.ok(BASE + "master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"avc1.42c00d\",RESOLUTION=160x90\na.m3u8\n"
          + "#EXT-X-STREAM-INF:BANDWIDTH=2000000,CODECS=\"" + secondCodec + "\",RESOLUTION=320x180\nb.m3u8\n");
      return codes(new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 2, 1, 0, profile), null)
          .analyze(URI.create(BASE + "master.m3u8")).findings()).stream().filter(c -> c.startsWith("FMP4_") || c.startsWith("CMAF_")).toList();
    }

    private static byte[] at(long time) {
      return fragment(traf(1, time, pictures()));
    }

    @Test
    void gapsBetweenSegments() throws Exception {
      byte[] init = Fmp4.init(Fmp4.video(1));
      quality("a", init, at(0), at(9000));
      quality("b", init, at(0), at(9900));
      assertEquals(List.of("FMP4_TIME_GAP"), analyze(AnalysisOptions.Profile.NONE, "avc1.42c00d"));
    }

    @Test
    void qualitiesThatAreNotAligned() throws Exception {
      byte[] init = Fmp4.cmaf("cmfc", Fmp4.video(1));
      quality("a", init, at(0), at(9000));
      quality("b", init, fragment(traf(1, 0L, pictures()).run(true, Fmp4.delta(Fmp4.predicted()))), at(12_000));
      assertEquals(List.of("CMAF_SEGMENTS_NOT_ALIGNED"), analyze(AnalysisOptions.Profile.NONE, "avc1.42c00d"));
    }

    /** {@code --profile cmaf} is for streams that don't say that they are CMAF. */
    @Test
    void qualitiesThatAreNotAlignedWithTheProfile() throws Exception {
      byte[] init = Fmp4.init(Fmp4.video(1));
      quality("a", init, at(0), at(9000));
      quality("b", init, fragment(traf(1, 0L, pictures()).run(true, Fmp4.delta(Fmp4.predicted()))), at(12_000));
      assertEquals(List.of(), analyze(AnalysisOptions.Profile.NONE, "avc1.42c00d"));
      List<String> found = analyze(AnalysisOptions.Profile.CMAF, "avc1.42c00d");
      assertTrue(found.contains("CMAF_SEGMENTS_NOT_ALIGNED"), found.toString());
    }

    /** Players don't change between codecs, and that must not depend on ffprobe. */
    @Test
    void otherCodecsWithoutFfprobe() throws Exception {
      quality("a", Fmp4.cmaf("cmfc", Fmp4.video(1)), at(0), at(9000));
      quality("b", Fmp4.cmaf("cmfc", Fmp4.video(1, Fmp4.hevc("hvc1", true))), fragment(traf(1, 0L, Fmp4.key(Fmp4.nal("26 01", 50)),
          Fmp4.delta(Fmp4.nal("02 01", 30)))), fragment(traf(1, 6000L, Fmp4.key(Fmp4.nal("26 01", 50)))));
      assertEquals(List.of(), analyze(AnalysisOptions.Profile.NONE, "hvc1.1.6.L60.B0"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NONE", "CMAF", "APPLE"})
    void aCorrectStream(AnalysisOptions.Profile profile) throws Exception {
      byte[] init = Fmp4.cmaf("cmfc", Fmp4.video(1));
      quality("a", init, at(0), at(9000));
      quality("b", init, at(0), at(9000));
      assertEquals(List.of(), analyze(profile, "avc1.42c00d"));
    }
  }
}
