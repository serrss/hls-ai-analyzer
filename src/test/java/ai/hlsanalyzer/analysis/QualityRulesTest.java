package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.PictureQuality.Step;
import ai.hlsanalyzer.fetch.HttpFetcher;
import ai.hlsanalyzer.probe.Ffprobe;
import ai.hlsanalyzer.probe.MediaFiles;
import ai.hlsanalyzer.probe.QualityMeter;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.MeasuredMedia;
import ai.hlsanalyzer.testutil.MeasuredMedia.Quality;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Which qualities are compared, and what is said about the result. */
@Timeout(60)
class QualityRulesTest {

  // ---------------------------------------------------------------- judging

  @Nested
  class Judging {

    private final List<String> notes = new ArrayList<>();

    private static Step step(String name, double kbps, double score) {
      return step(name, "h264", kbps, score, 3);
    }

    private static Step step(String name, String codec, double kbps, double score, int segments) {
      return new Step(name, "http://example.com/" + name + ".m3u8", codec, 1280, 720, kbps, score, false, segments);
    }

    private List<Finding> check(String metric, Step... steps) {
      return check(metric, Map.of(), steps);
    }

    private List<Finding> check(String metric, Map<String, Double> rates, Step... steps) {
      List<Finding> f = QualityRules.check(new PictureQuality(metric, List.of(steps)), rates, notes);
      f.forEach(x -> assertTrue(CheckCatalog.get().find(x.code()).isPresent(), x.code()));
      return f;
    }

    @Test
    void aGoodLadder() {
      assertEquals(List.of(), check("VMAF", step("a", 400, 40), step("b", 1000, 70), step("c", 2000, 88), step("d", 5000, 99)));
      assertEquals(List.of(), check("SSIM", step("a", 400, 0.9), step("b", 1000, 0.95), step("c", 2000, 0.951), step("d", 5000, 1)));
      assertEquals(List.of(), notes);
    }

    @Test
    void aStepThatIsNotBetter() {
      List<Finding> f = check("VMAF", step("a", 400, 40), step("b", 1000, 80), step("c", 2000, 80.5), step("d", 5000, 99));
      assertEquals(List.of("QUALITY_NOT_BETTER"), codes(f), describe(f));
      assertEquals(Severity.WARNING, f.get(0).severity());
      assertEquals("http://example.com/c.m3u8", f.get(0).source());
      assertNull(f.get(0).line());
      assertEquals("This quality uses 100% more bandwidth than b (2.0 Mbps instead of 1.0 Mbps) and looks no better: VMAF 80.5 instead of 80.0 in 3 segments.",
          f.get(0).message());
    }

    @Test
    void aStepThatIsWorse() {
      List<Finding> f = check("VMAF", step("a", 400, 60), step("b", 700, 50), step("c", 5000, 99));
      assertEquals("This quality uses 75% more bandwidth than a (700 kbps instead of 400 kbps) and looks worse: VMAF 50.0 instead of 60.0 in 3 segments.",
          f.get(0).message());
      assertFalse(f.get(0).message().contains("--content"));
      f = check("VMAF", step("a", 400, 60), step("b", 700, 5), step("c", 5000, 99));
      assertEquals(1, f.size());
      assertTrue(f.get(0).message().endsWith(" So much less can also mean that it shows another picture, which --content finds out."), f.get(0).message());
    }

    @Test
    void ssim() {
      List<Finding> f = check("SSIM", step("a", 400, 0.95), step("b", 1000, 0.95), step("c", 5000, 1));
      assertEquals(List.of("QUALITY_NOT_BETTER"), codes(f));
      assertTrue(f.get(0).message().contains("looks no better: SSIM 0.9500 instead of 0.9500"), f.get(0).message());
      assertTrue(check("SSIM", step("a", 400, 0.95), step("b", 1000, 0.94), step("c", 5000, 1)).get(0).message().contains("looks worse"));
      assertEquals(List.of(), check("SSIM", step("a", 400, 0.95), step("b", 1000, 0.95001), step("c", 5000, 1)), "how much that is, SSIM doesn't say");
    }

    @ParameterizedTest(name = "{0} segments -> {1}")
    @CsvSource({"1, INFO, in one segment.", "2, INFO, in 2 segments.", "3, WARNING, in 3 segments.", "9, WARNING, in 9 segments."})
    void fewSegmentsProveLittle(int segments, Severity severity, String part) {
      Finding f = check("VMAF", step("a", "h264", 400, 60, segments), step("b", "h264", 800, 60, segments), step("c", "h264", 5000, 99, segments)).get(0);
      assertEquals(severity, f.severity());
      assertTrue(f.message().endsWith(part), f.message());
    }

    @ParameterizedTest(name = "{0} kbps instead of 1000, VMAF +{1} -> {2}")
    @CsvSource({"1149, 0, ", "1150, 0, QUALITY_NOT_BETTER", "1150, 1, QUALITY_NOT_BETTER", "1240, 1.1, ", "1249, 2.9, ", "1250, 2.9, QUALITY_GAIN_SMALL",
        "1250, 1.1, QUALITY_GAIN_SMALL", "1250, 3, ", "9000, 1, QUALITY_NOT_BETTER"})
    void limits(double kbps, double gain, String code) {
      List<Finding> f = check("VMAF", step("a", 1000, 60), step("b", kbps, 60 + gain), step("c", 20000, 99));
      assertEquals(code == null ? List.of() : List.of(code), codes(f), describe(f));
    }

    @Test
    void aSmallGain() {
      List<Finding> f = check("VMAF", step("a", 1000, 60), step("b", 2000, 62.5), step("c", 5000, 99));
      assertEquals(List.of("QUALITY_GAIN_SMALL"), codes(f));
      assertEquals(Severity.INFO, f.get(0).severity());
      assertEquals("http://example.com/b.m3u8", f.get(0).source());
      assertEquals("This quality uses 100% more bandwidth than a (2.0 Mbps instead of 1.0 Mbps), but it gains only 2.5 points of VMAF, which few viewers "
          + "will notice. The ladder could do without one of them.", f.get(0).message());
      assertEquals(List.of(), check("SSIM", step("a", 1000, 0.95), step("b", 2000, 0.951), step("c", 5000, 1)), "its points mean something else");
    }

    /** The best step often gains little over a good one below it, and is told so like any other. */
    @Test
    void theBestStepIsJudgedToo() {
      assertEquals(List.of("QUALITY_GAIN_SMALL"), codes(check("VMAF", step("a", 1000, 60), step("b", 4000, 98), step("c", 8000, 100))));
    }

    @Test
    void theCheapestOneIsNamed() {
      List<Finding> f = check("VMAF", step("a", 500, 80), step("b", 1000, 80), step("c", 2000, 80), step("d", 9000, 99));
      assertEquals(2, f.size(), describe(f));
      assertTrue(f.stream().allMatch(x -> x.message().contains("than a (")), describe(f));
    }

    /** More pictures per second cost more, and the metric doesn't see them. */
    @Test
    void aHigherFrameRateIsNotBlamed() {
      Step[] steps = {step("a", 1000, 80), step("b", 2000, 80), step("c", 9000, 99)};
      String a = steps[0].uri();
      String b = steps[1].uri();
      assertEquals(List.of(), check("VMAF", Map.of(a, 25.0, b, 50.0), steps));
      assertEquals(List.of(), check("VMAF", Map.of(a, 30.0, b, 59.94), step("a", 1000, 80), step("b", 2000, 82), step("c", 9000, 99)), "nor for a small gain");
      assertEquals(List.of("QUALITY_NOT_BETTER"), codes(check("VMAF", Map.of(a, 50.0, b, 25.0), steps)), "a lower one is no excuse");
      assertEquals(List.of("QUALITY_NOT_BETTER"), codes(check("VMAF", Map.of(a, 25.0, b, 29.97), steps)), "hardly more");
    }

    @ParameterizedTest
    @CsvSource({"VMAF, 97.1, 100", "SSIM, 0.9901, 1"})
    void tooSimpleToJudge(String metric, double low, double high) {
      assertEquals(List.of(), check(metric, step("a", 100, low), step("b", 5000, low), step("c", 9000, high)));
      assertEquals(1, notes.size(), notes.toString());
      assertTrue(notes.get(0).startsWith("--quality: all h264 qualities look almost the same in the checked segments."), notes.get(0));
    }

    @Test
    void codecsAreJudgedApart() {
      List<Finding> f = check("VMAF", step("a", "h264", 1000, 80, 3), step("b", "h264", 5000, 99, 3), step("c", "hevc", 2000, 80, 3), step("d", "hevc", 3000, 80, 3),
          step("e", "hevc", 9000, 99, 3), step("f", "av1", 100, 99, 3), step("g", "av1", 900, 99, 3));
      assertEquals(1, f.size(), describe(f));
      assertTrue(f.get(0).source().endsWith("d.m3u8") && f.get(0).message().contains("than c ("), describe(f));
      assertEquals(1, notes.size());
      assertTrue(notes.get(0).contains("all av1 qualities"), notes.get(0));
    }

    @Test
    void nothingMeasured() {
      assertEquals(List.of(), check("VMAF"));
    }
  }

  // ---------------------------------------------------------------- frame rates

  @ParameterizedTest
  @CsvSource({"25/1, 25", "30000/1001, 29.97", "60, 60", "0/0, 25", "1/0, 25", "-5/1, 25", "1000/1, 25", "240/1, 240", "x/y, 25", "/, 25", "'', 25", ", 25", "NaN, 25"})
  void frameRates(String said, double rate) {
    assertEquals(rate, QualityRules.rate(new ai.hlsanalyzer.probe.ProbeResult.StreamInfo("video", "h264", null, 16, 16, said, null, null)), 0.01);
  }

  // ---------------------------------------------------------------- measuring

  @Nested
  class Measuring {

    @TempDir
    Path dir;

    private final Quality low = new Quality("low", 180, 100, 40);
    private final Quality mid = new Quality("mid", 360, 200, 70);
    private final Quality high = new Quality("high", 720, 400, 99);

    private MeasuredMedia media;

    private AnalysisReport analyze(int count, Quality... qualities) throws Exception {
      media = new MeasuredMedia(dir).stream("master.m3u8", 4, qualities);
      return analyze(count, SegmentChecker.Sample.FIRST);
    }

    private AnalysisReport analyze(int count, SegmentChecker.Sample sample) throws Exception {
      Duration limit = Duration.ofSeconds(20);
      HttpFetcher files = new HttpFetcher(limit, "test", true);
      AnalysisReport r = new Analyzer(files, new SegmentChecker(files, new Ffprobe(media.ffprobe(), limit), sample, null, new MediaFiles()),
          new AnalysisOptions(AnalysisOptions.VariantMode.ALL, count), null, QualityMeter.of(media.ffmpeg(), limit)).analyze(dir.resolve("master.m3u8").toUri());
      for (Path p : media.asked()) {
        assertFalse(Files.exists(p) || Files.exists(p.getParent()), p + " is left");
      }
      return r;
    }

    private static String steps(AnalysisReport r) {
      return r.quality() == null ? "nothing" : r.quality().variants().stream().map(s -> s.uri().replaceAll(".*/|\\.m3u8", "") + " " + s.score() + (s.best() ? " best" : ""))
          .collect(Collectors.joining(", "));
    }

    private static List<String> about(AnalysisReport r) {
      return r.notes().stream().filter(n -> n.startsWith("--quality")).toList();
    }

    private static List<Finding> findings(AnalysisReport r) {
      return r.findings().stream().filter(f -> f.code().startsWith("QUALITY_")).toList();
    }

    @Test
    void fromTheLowestBitrateToTheHighest() throws Exception {
      AnalysisReport r = analyze(3, high, low, mid);
      assertEquals("VMAF", r.quality().metric());
      assertEquals("low 40.0, mid 70.0, high 99.0 best", steps(r));
      Step s = r.quality().variants().get(0);
      assertEquals(List.of("h264", 320, 180, 100.0, 3), List.of(s.codec(), s.width(), s.height(), s.bitrateKbps(), s.segments()));
      assertTrue(s.name().startsWith("320x180"), s.name());
      assertEquals(List.of(), about(r));
      assertEquals(List.of(), findings(r));
      assertEquals(18, media.asked().size(), "two files for each of nine comparisons");
    }

    @Test
    void whatIsWrongIsAFinding() throws Exception {
      AnalysisReport r = analyze(3, low, mid, new Quality("waste", 540, 300, 70), high);
      List<Finding> f = findings(r);
      assertEquals(List.of("QUALITY_NOT_BETTER"), codes(f), describe(f));
      assertTrue(f.get(0).source().endsWith("/waste.m3u8"), f.get(0).source());
      assertTrue(f.get(0).message().contains("uses 50% more bandwidth than 640x360"), f.get(0).message());
    }

    @Test
    void theRateComesFromTheStream() throws Exception {
      assertEquals(List.of(), findings(analyze(3, low, mid, new Quality("smooth", 360, 300, 70).rate("50/1"), high)));
    }

    @Test
    void withSsim() throws Exception {
      media = new MeasuredMedia(dir, "ssim").stream("master.m3u8", 4, new Quality("low", 180, 100, 0.8123456), new Quality("high", 720, 400, 1));
      AnalysisReport r = analyze(1, SegmentChecker.Sample.FIRST);
      assertEquals("SSIM", r.quality().metric());
      assertEquals("low 0.81235, high 1.0 best", steps(r));
    }

    /** They can't be decoded alike, so their pictures say nothing about each other. */
    @Test
    void codecsAreMeasuredApart() throws Exception {
      AnalysisReport r = analyze(1, low, new Quality("h", 360, 150, 60).codec("hevc"), high, new Quality("i", 720, 300, 98).codec("hevc"),
          new Quality("alone", 720, 350, 97).codec("av1"));
      assertEquals("low 40.0, high 99.0 best, h 60.0, i 98.0 best", steps(r));
    }

    @Test
    void hdrIsLeftOut() throws Exception {
      AnalysisReport r = analyze(1, low.range("SDR"), high.range("SDR"), new Quality("pq", 720, 500, 5).range("PQ"), new Quality("hlg", 720, 600, 5).range("HLG"));
      assertEquals("low 40.0, high 99.0 best", steps(r));
      assertEquals(List.of("--quality: HDR qualities were left out, because the metrics are made for SDR."), about(r));
    }

    @Test
    void nothingToCompare() throws Exception {
      for (Quality other : List.of(high.codec("hevc"), high.range("PQ"))) {
        AnalysisReport r = analyze(1, low, other);
        assertEquals("nothing", steps(r));
        assertEquals("--quality: there were no two qualities with the same codec whose pictures could be compared.", about(r).get(about(r).size() - 1));
        assertEquals(List.of(), media.asked());
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"time", "key frame"})
    void aQualityWithoutTheSameMoments(String why) throws Exception {
      AnalysisReport r = analyze(2, low, why.equals("time") ? mid.start(0.5) : mid.withoutKeyFrame(), high);
      assertEquals("low 40.0, high 99.0 best", steps(r));
      assertEquals(1, about(r).size(), r.notes().toString());
      assertTrue(about(r).get(0).matches("--quality: 640x360 .* was left out, because no checked segment starts at the same time as in 1280x720 .*, or none could be read\\."),
          about(r).get(0));
    }

    /** One segment later: the first moment is only in two of them, so nobody is judged by it. */
    @Test
    void onlyMomentsThatAllHave() throws Exception {
      AnalysisReport r = analyze(3, low, mid.start(MeasuredMedia.SECONDS), high);
      assertEquals("low 40.0, mid 70.0, high 99.0 best", steps(r));
      assertTrue(r.quality().variants().stream().allMatch(s -> s.segments() == 2), r.quality().toString());
      assertEquals(12, media.asked().size());
    }

    /** MPEG-TS starts again at zero after 26.5 hours, and one encoder may do so earlier than another. */
    @Test
    void timestampsThatWrap() throws Exception {
      assertEquals("low 40.0, high 99.0 best", steps(analyze(2, low, high.start((1L << 33) / 90_000.0))));
    }

    /** After a discontinuity the same times come again, with another picture. */
    @Test
    void discontinuities() throws Exception {
      media = new MeasuredMedia(dir).stream("master.m3u8", 4, low, high);
      Files.write(dir.resolve("low1.seg"), MeasuredMedia.segment(low, 0));
      Files.write(dir.resolve("high1.seg"), MeasuredMedia.segment(high, 0));
      for (String name : List.of("low", "high")) {
        Path p = dir.resolve(name + ".m3u8");
        Files.writeString(p, Files.readString(p).replace("#EXTINF:2,\n" + name + "1.seg", "#EXT-X-DISCONTINUITY\n#EXTINF:2,\n" + name + "1.seg"));
      }
      AnalysisReport r = analyze(2, SegmentChecker.Sample.FIRST);
      assertEquals(2, r.quality().variants().get(0).segments());
      Path p = dir.resolve("low.m3u8");
      Files.writeString(p, Files.readString(p).replace("#EXT-X-DISCONTINUITY\n", ""));
      Files.delete(dir.resolve("asked"));
      r = analyze(2, SegmentChecker.Sample.FIRST);
      assertEquals(1, r.quality().variants().get(0).segments(), "its second segment is in another part");
    }

    @ParameterizedTest
    @ValueSource(strings = {"fails", "garbage", "", "-inf"})
    void ffmpegFailsForOne(String score) throws Exception {
      AnalysisReport r = analyze(2, low, new Quality("mid", 360, 200, score), high);
      assertEquals("low 40.0, high 99.0 best", steps(r));
      assertTrue(about(r).get(0).matches("--quality: 640x360 .* was left out: ffmpeg could not compare the pictures\\."), about(r).toString());
      assertEquals(1, about(r).size());
    }

    @Test
    void ffmpegFailsForTheBest() throws Exception {
      AnalysisReport r = analyze(2, low, mid, new Quality("high", 720, 400, "fails"));
      assertNull(r.quality());
      assertEquals(2, about(r).size(), r.notes().toString());
      assertTrue(about(r).get(0).contains("1280x720") && about(r).get(1).contains("no two qualities"), about(r).toString());
      assertEquals(List.of(), findings(r));
    }

    /** Only one segment of one quality is broken. Its others would be other scenes than those of the rest. */
    @Test
    void aSegmentThatIsMissing() throws Exception {
      media = new MeasuredMedia(dir).stream("master.m3u8", 4, low, mid, high);
      Files.delete(dir.resolve("mid1.seg"));
      AnalysisReport r = analyze(3, SegmentChecker.Sample.FIRST);
      assertEquals("low 40.0, mid 70.0, high 99.0 best", steps(r));
      assertTrue(r.quality().variants().stream().allMatch(s -> s.segments() == 2), r.quality().toString());
    }

    @Test
    void thePlaylistOfOneQualityIsMissing() throws Exception {
      media = new MeasuredMedia(dir).stream("master.m3u8", 4, low, mid, high);
      Files.delete(dir.resolve("mid.m3u8"));
      assertEquals("low 40.0, high 99.0 best", steps(analyze(1, SegmentChecker.Sample.FIRST)));
    }

    /** Without a duration there is no bitrate, and so nothing to say about what a quality costs. */
    @Test
    void segmentsThatLastZeroSeconds() throws Exception {
      media = new MeasuredMedia(dir).stream("master.m3u8", 4, low, new Quality("mid", 360, 200, 40), high);
      for (String name : List.of("low", "mid", "high")) {
        Path p = dir.resolve(name + ".m3u8");
        Files.writeString(p, Files.readString(p).replace("#EXTINF:2,", "#EXTINF:0,"));
      }
      List<Finding> f = findings(analyze(3, SegmentChecker.Sample.FIRST));
      assertEquals(List.of(), f, describe(f));
    }

    // -------------------------------------------------------------- ffmpeg that doesn't end

    private static final String KILLING = "killing a batch file doesn't kill the shell that it started";

    /** It has SSIM, but each comparison takes half a minute. */
    private Path slow() throws Exception {
      media = new MeasuredMedia(dir).stream("master.m3u8", 4, low, high);
      return FakeProgram.write(dir, "slow", "case \"$*\" in *-filters*) echo ' ... ssim              VV->V      x'; exit 0;; esac",
          "for a; do [ \"$before\" = -i ] && echo \"$a\" >> " + FakeProgram.quoted(dir.resolve("files")) + "; before=$a; done",
          "echo $$ >> " + FakeProgram.quoted(dir.resolve("pids")), "exec sleep 30");
    }

    private Analyzer analyzer(Path ffmpeg, Duration limit) {
      HttpFetcher files = new HttpFetcher(limit, "test", true);
      return new Analyzer(files, new SegmentChecker(files, new Ffprobe(media.ffprobe(), Duration.ofSeconds(20)), SegmentChecker.Sample.FIRST, null, new MediaFiles()),
          new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1), null, QualityMeter.of(ffmpeg.toString(), limit));
    }

    private void nothingRunsAndNothingIsLeft() throws Exception {
      for (String pid : Files.readAllLines(dir.resolve("pids"))) {
        ProcessHandle p = ProcessHandle.of(Long.parseLong(pid.strip())).orElse(null);
        for (int i = 0; i < 200 && p != null && p.isAlive(); i++) {
          Thread.sleep(10);
        }
        assertFalse(p != null && p.isAlive(), "ffmpeg still runs");
      }
      for (String f : Files.readAllLines(dir.resolve("files"))) {
        assertFalse(Files.exists(Path.of(f)) || Files.exists(Path.of(f).getParent()), f + " is left");
      }
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = KILLING)
    void ffmpegHangs() throws Exception {
      AnalysisReport r = analyzer(slow(), Duration.ofSeconds(2)).analyze(dir.resolve("master.m3u8").toUri());
      assertNull(r.quality());
      assertTrue(about(r).get(0).endsWith("was left out: ffmpeg timed out after 2s."), about(r).toString());
      nothingRunsAndNothingIsLeft();
    }

    /** As when a call of the MCP server is canceled. */
    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = KILLING)
    void theAnalysisIsCanceled() throws Exception {
      Analyzer a = analyzer(slow(), Duration.ofSeconds(20));
      AtomicReference<Throwable> thrown = new AtomicReference<>();
      Thread t = new Thread(() -> {
        try {
          a.analyze(dir.resolve("master.m3u8").toUri());
        } catch (Throwable e) {
          thrown.set(e);
        }
      });
      t.start();
      Path pids = dir.resolve("pids");
      for (int i = 0; i < 1500 && (!Files.exists(pids) || Files.size(pids) < 2); i++) {
        Thread.sleep(10);
      }
      t.interrupt();
      t.join(10_000);
      assertFalse(t.isAlive(), "it goes on");
      assertEquals("interrupted", thrown.get().getMessage());
      nothingRunsAndNothingIsLeft();
    }

    /** With other groups of sound, for example. */
    @Test
    void theSamePlaylistTwice() throws Exception {
      media = new MeasuredMedia(dir).stream("master.m3u8", 4, low, high);
      Files.write(dir.resolve("master.m3u8"), MeasuredMedia.master(low, high, low, high));
      assertEquals("low 40.0, high 99.0 best", steps(analyze(2, SegmentChecker.Sample.FIRST)));
      assertEquals(8, media.asked().size());
    }

    /** The same quality from two CDNs: both are listed, and neither is worse than the other. */
    @Test
    void theSameQualityFromTwoServers() throws Exception {
      AnalysisReport r = analyze(3, low, high, new Quality("copy", 720, 400, 99));
      assertEquals(3, r.quality().variants().size());
      assertEquals(1, r.quality().variants().stream().filter(Step::best).count());
      assertEquals(List.of(), findings(r));
    }

    @Test
    void theAnalyzerCanBeUsedAgain() throws Exception {
      media = new MeasuredMedia(dir).stream("master.m3u8", 4, low, high);
      Duration limit = Duration.ofSeconds(20);
      HttpFetcher files = new HttpFetcher(limit, "test", true);
      Analyzer a = new Analyzer(files, new SegmentChecker(files, new Ffprobe(media.ffprobe(), limit), SegmentChecker.Sample.FIRST, null, new MediaFiles()),
          new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1), null, QualityMeter.of(media.ffmpeg(), limit));
      assertEquals("low 40.0, high 99.0 best", steps(a.analyze(dir.resolve("master.m3u8").toUri())));
      assertEquals("low 40.0, high 99.0 best", steps(a.analyze(dir.resolve("master.m3u8").toUri())));
      assertNull(a.analyze(dir.resolve("low.m3u8").toUri()).quality());
      for (Path p : media.asked()) {
        assertFalse(Files.exists(p.getParent()), p + " is left");
      }
    }
  }
}
