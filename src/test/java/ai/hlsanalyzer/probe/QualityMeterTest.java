package ai.hlsanalyzer.probe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.probe.QualityMeter.Metric;
import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** How ffmpeg is asked, and what is made of its answers. */
@Timeout(60)
class QualityMeterTest {

  private static final Duration LIMIT = Duration.ofSeconds(20);
  private static final String VMAF = " ... libvmaf           VV->V      Calculate the VMAF between two video streams.";
  private static final String SSIM = " TS. ssim              VV->V      Calculate the SSIM between two video streams.";

  @TempDir
  Path dir;

  /** Lists {@code filters}, and answers anything else with {@code script}. */
  private QualityMeter meter(String filters, String script) throws Exception {
    Path list = Files.writeString(dir.resolve("filters"), filters + "\n");
    return QualityMeter.of(FakeProgram.write(dir, "ffmpeg", "case \"$*\" in *-filters*) cat " + FakeProgram.quoted(list) + "; exit 0;; esac", script).toString(), LIMIT);
  }

  private double measure(QualityMeter m) throws Ffprobe.ProbeException {
    return m.measure(dir.resolve("a"), dir.resolve("b"), 640, 360, 25);
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', ignoreLeadingAndTrailingWhitespace = false, value = {VMAF + "|VMAF", SSIM + "|SSIM", " .. libvmaf           VV->V      x|VMAF",
      " T.C libvmaf_cuda      VV->V      x|", " ... ssim360           VV->V      x|", " ... vmafmotion        V->V       x|",
      " ... psnr              VV->V      Like libvmaf or ssim but older.|", "ffmpeg: command not understood|", "|"})
  void whichMetricThereIs(String filters, Metric metric) throws Exception {
    QualityMeter m = meter(filters == null ? "" : filters, "exit 0");
    assertEquals(metric, m == null ? null : m.metric());
  }

  @Test
  void theBetterMetricIsPreferred() throws Exception {
    assertEquals(Metric.VMAF, meter(SSIM + "\n" + VMAF, "exit 0").metric());
  }

  @Test
  void noFfmpeg() throws Exception {
    assertNull(QualityMeter.of("/nonexistent/ffmpeg", LIMIT));
    assertNull(QualityMeter.of(dir.toString(), LIMIT));
    assertNull(QualityMeter.of(FakeProgram.hanging(dir, "hangs").toString(), Duration.ofMillis(300)));
  }

  @Test
  void theLastResultCounts() throws Exception {
    // What a segment calls itself is printed first.
    String said = "printf '    title : VMAF score: 100\\n    title : SSIM Y:1 (inf)\\n[x @ 0x1] VMAF score: 41.5\\n[x @ 0x1] SSIM Y:0.912345 (10.5) U:0.99 (1)\\n' >&2";
    assertEquals(41.5, measure(meter(VMAF, said)));
    assertEquals(0.912345, measure(meter(SSIM, said)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"exit 0", "exit 1", "echo 'VMAF score: nan'", "echo 'VMAF score: '", "echo 'VMAF score: -nan'", "echo 'vmaf score: 5'", "head -c 3000 /dev/zero"})
  void noResult(String script) throws Exception {
    QualityMeter m = meter(VMAF, script);
    Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> measure(m));
    assertEquals("ffmpeg could not compare the pictures", e.getMessage());
  }

  /** Broken media can make a decoder talk without end. */
  @Test
  void aLongLog() throws Exception {
    assertEquals(77, measure(meter(VMAF, "i=0; while [ $i -lt 14 ]; do s=\"$s$s 0123456789 error while decoding\"; i=$((i+1)); done\n"
        + "for i in 1 2 3 4 5 6 7 8 9 10 11 12; do echo \"$s\"; done; echo 'VMAF score: 77'")));
  }

  @Test
  void itHangs() throws Exception {
    // The first call must answer in time, and the second one must not.
    Path hangs = FakeProgram.hanging(dir, "hangs");
    long start = System.nanoTime();
    assertNull(QualityMeter.of(hangs.toString(), Duration.ofMillis(300)));
    assertTrue(System.nanoTime() - start < TimeLimit.seconds(10).toNanos(), "it waited for it");
  }

  // ---------------------------------------------------------------- the command

  private static QualityMeter plain;

  /** The same one for all, because it is only asked what it would start. */
  private QualityMeter plain() throws Exception {
    if (plain == null) {
      plain = meter(VMAF, "exit 0");
    }
    return plain;
  }

  @Test
  void onlyMediaIsOpened() throws Exception {
    List<String> c = plain().command(dir.resolve("a"), dir.resolve("b"), 1280, 720, 25);
    assertEquals(2, c.stream().filter("-i"::equals).count());
    assertEquals(2, c.stream().filter("-format_whitelist"::equals).count());
    assertEquals(2, c.stream().filter("-protocol_whitelist"::equals).count());
    assertEquals(2, c.stream().filter("-max_pixels"::equals).count());
    assertTrue(c.contains("-nostdin"));
    assertTrue(c.lastIndexOf("-format_whitelist") < c.lastIndexOf("-i"), "it is for the input");
    assertEquals(dir.resolve("a").toString(), c.get(c.indexOf("-i") + 1), "the first one is judged");
    assertEquals(dir.resolve("b").toString(), c.get(c.lastIndexOf("-i") + 1));
  }

  @ParameterizedTest(name = "{0}x{1} -> {2}")
  @CsvSource({"640, 360, 640:360", "1920, 1080, 1920:1080", "3840, 2160, 1920:1080", "1080, 1920, 608:1080", "641, 361, 640:360", "2, 2, 2:2", "853, 480, 854:480"})
  void size(int width, int height, String scale) throws Exception {
    String filter = String.join(" ", plain().command(dir.resolve("a"), dir.resolve("b"), width, height, 25));
    assertEquals(3, filter.split("scale=" + scale + ":", -1).length, filter);
  }

  @ParameterizedTest
  @CsvSource({"25, 25.00000", "59.94, 59.94000", "0, 25.00000", "-1, 25.00000", "NaN, 25.00000", "Infinity, 25.00000", "1000, 25.00000", "0.5, 0.50000"})
  void rate(double rate, String fps) throws Exception {
    String filter = String.join(" ", plain().command(dir.resolve("a"), dir.resolve("b"), 640, 360, rate));
    assertEquals(3, filter.split("fps=" + fps + ",", -1).length, filter);
    assertTrue(filter.matches(".*n_subsample=[1-9]\\d*\\b.*"), filter);
  }

  // ---------------------------------------------------------------- the files

  private Path file(String text) throws Exception {
    return Files.writeString(Files.createTempFile(dir, "segment", ".ts"), text);
  }

  @Test
  void filesAreKeptUntilTheEnd() throws Exception {
    URI a = URI.create("http://example.com/a.m3u8");
    URI b = URI.create("http://example.com/b.m3u8");
    MediaFiles files = new MediaFiles();
    Path first = file("a0");
    files.keep(a, 0, first);
    files.keep(b, 0, file("b0"));
    files.keep(a, 1, file("a1"));
    assertFalse(Files.exists(first), "it was moved");
    assertEquals("a0", Files.readString(files.get(a, 0)));
    assertEquals("b0", Files.readString(files.get(b, 0)));
    assertEquals("a1", Files.readString(files.get(a, 1)));
    assertNull(files.get(a, 2));
    assertNull(files.get(null, 0));
    Path folder = files.get(a, 0).getParent();
    files.close();
    assertFalse(Files.exists(folder));
    assertNull(files.get(a, 0));
    files.close();
  }

  @Test
  void theFirstOfTwoFilesStays() throws Exception {
    URI a = URI.create("http://example.com/a.m3u8");
    try (MediaFiles files = new MediaFiles()) {
      files.keep(a, 0, file("first"));
      files.keep(a, 0, file("second"));
      files.keep(a, 1, file("third"));
      assertEquals("first", Files.readString(files.get(a, 0)));
      assertEquals("third", Files.readString(files.get(a, 1)));
      try (var all = Files.list(files.get(a, 0).getParent())) {
        assertEquals(2, all.count(), "the second one is gone");
      }
    }
  }

  @Test
  void withoutAPlaylistTheFileStaysWhereItIs() throws Exception {
    try (MediaFiles files = new MediaFiles()) {
      Path p = file("x");
      files.keep(null, 0, p);
      assertTrue(Files.exists(p), "whoever made it deletes it");
    }
    new MediaFiles().close();
  }

  @Test
  void itCanBeUsedAgain() throws Exception {
    URI a = URI.create("http://example.com/a.m3u8");
    MediaFiles files = new MediaFiles();
    files.keep(a, 0, file("x"));
    files.close();
    files.keep(a, 0, file("y"));
    Path kept = files.get(a, 0);
    assertEquals("y", Files.readString(kept));
    files.close();
    assertFalse(Files.exists(kept.getParent()));
  }
}
