package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.hlsanalyzer.probe.QualityMeter;
import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.FfmpegSupport;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.MeasuredMedia;
import ai.hlsanalyzer.testutil.MeasuredMedia.Quality;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --quality} through the command line. */
@Timeout(120)
class QualityCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Quality LOW = new Quality("low", 180, 100, 40);
  private static final Quality WASTE = new Quality("waste", 360, 200, 40);
  private static final Quality HIGH = new Quality("high", 720, 400, 99);

  @TempDir
  Path work;

  private record Run(int code, String out, String err) {
    JsonNode json() throws IOException {
      assertFalse(out.isEmpty(), err);
      return JSON.readTree(out);
    }
  }

  private Run run(String ffprobe, String ffmpeg, String... args) {
    Main main = new Main();
    main.env = Map.of();
    main.workingDir = work;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("--no-ai", "-q", "--ffprobe", ffprobe, "--ffmpeg", ffmpeg));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private static List<String> found(JsonNode report) {
    return StreamSupport.stream(report.get("findings").spliterator(), false).map(f -> f.get("code").asText()).filter(c -> c.startsWith("QUALITY_")).toList();
  }

  private static List<String> notes(JsonNode report) {
    List<String> notes = new ArrayList<>();
    report.path("notes").forEach(n -> notes.add(n.asText()));
    return notes.stream().filter(n -> n.contains("--quality")).toList();
  }

  // ---------------------------------------------------------------- without media

  @Nested
  class WithStandIns {

    private MeasuredMedia media;

    private Run run(String... args) throws IOException {
      if (media == null) {
        media = new MeasuredMedia(work).stream("master.m3u8", 3, LOW, WASTE, HIGH);
      }
      Run r = QualityCliTest.this.run(media.ffprobe(), media.ffmpeg(), args);
      for (Path p : media.asked()) {
        assertFalse(Files.exists(p) || Files.exists(p.getParent()), p + " is left");
      }
      return r;
    }

    private void unusable(String message, String... args) throws IOException {
      Run r = run(args);
      assertEquals(Main.EXIT_USAGE, r.code());
      assertEquals("hls-analyzer: " + message, r.err().strip());
      assertEquals("", r.out());
      assertEquals(List.of(), media.asked());
    }

    @Test
    void whatItNeeds() throws IOException {
      unusable("--quality needs segments to decode, so it doesn't go with --segments 0", "--quality", "--segments", "0", "master.m3u8");
      unusable("--quality needs ffmpeg with the filter libvmaf or ssim, which was not found (--ffmpeg PATH says where it is)", "--quality", "--ffmpeg",
          "/nonexistent", "master.m3u8");
      unusable("--quality needs ffprobe, which was not found (--ffprobe PATH says where it is)", "--quality", "--ffprobe", "/nonexistent", "master.m3u8");
      media = new MeasuredMedia(work, "psnr");
      unusable("--quality needs ffmpeg with the filter libvmaf or ssim, which was not found (--ffmpeg PATH says where it is)", "--quality", "master.m3u8");
    }

    @Test
    void onlyWhenAskedFor() throws IOException {
      Run r = run("-f", "json", "master.m3u8");
      assertFalse(r.json().has("quality"), r.out());
      assertEquals(List.of(), found(r.json()));
      assertEquals(List.of(), media.asked());
    }

    @Test
    void theJsonReport() throws IOException {
      Run r = run("--quality", "--segments", "3", "-f", "json", "master.m3u8");
      assertEquals(List.of("QUALITY_NOT_BETTER"), found(r.json()));
      JsonNode q = r.json().get("quality");
      assertEquals("VMAF", q.get("metric").asText());
      assertEquals(List.of(40.0, 40.0, 99.0), q.findValues("score").stream().map(JsonNode::asDouble).toList());
      assertEquals(List.of(100.0, 200.0, 400.0), q.findValues("bitrateKbps").stream().map(JsonNode::asDouble).toList());
      assertEquals(2, q.size(), "only what the schema says: " + q);
      assertEquals(List.of(), CompatibilityTest.problems(r.out()));
    }

    @ParameterizedTest
    @CsvSource({"text, Picture quality", "markdown, ## Picture quality", "html, <h2>Picture quality</h2>"})
    void theOtherReports(String format, String title) throws IOException {
      Run r = run("--quality", "--segments", "3", "-f", format, "master.m3u8");
      assertTrue(r.out().contains(title) && r.out().contains("+59.0, best") && r.out().contains("QUALITY_NOT_BETTER"), r.out());
    }

    @Test
    void jobsMakeNoDifference() throws IOException {
      JsonNode one = run("--quality", "--segments", "3", "--jobs", "1", "-f", "json", "master.m3u8").json();
      JsonNode many = run("--quality", "--segments", "3", "--jobs", "32", "-f", "json", "master.m3u8").json();
      assertEquals(one.get("quality"), many.get("quality"));
      assertEquals(one.get("findings"), many.get("findings"));
    }

    @Test
    void findingsCanBeIgnored() throws IOException {
      JsonNode r = run("--quality", "--segments", "3", "--ignore", "QUALITY_*", "-f", "json", "master.m3u8").json();
      assertEquals(List.of(), found(r));
      assertEquals(3, r.get("quality").get("variants").size(), "the numbers stay");
    }

    @Test
    void anotherStreamToCompareWith() throws IOException {
      media = new MeasuredMedia(work).stream("master.m3u8", 3, LOW, WASTE, HIGH).stream("before.m3u8", 3, new Quality("old", 180, 100, 40),
          new Quality("best", 720, 400, 99));
      JsonNode r = run("--quality", "--segments", "3", "--compare", "before.m3u8", "-f", "json", "master.m3u8").json();
      assertEquals(3, r.get("quality").get("variants").size());
      assertTrue(r.get("comparison").toString().contains("QUALITY_NOT_BETTER"), "it is new in this one: " + r.get("comparison"));
      assertEquals(30, media.asked().size(), "both were measured");
    }

    @Test
    void aList() throws IOException {
      Files.writeString(work.resolve("streams.txt"), "master.m3u8 One\nlow.m3u8 Two\ngood.m3u8 Three\n");
      media = new MeasuredMedia(work).stream("master.m3u8", 3, LOW, WASTE, HIGH).stream("good.m3u8", 3, new Quality("a", 180, 100, 40), new Quality("b", 720, 400, 99));
      Run r = run("--quality", "--segments", "3", "--jobs", "3", "-f", "json", "--streams", "streams.txt");
      assertEquals(List.of(), CompatibilityTest.problems(r.out()));
      assertEquals(30, media.asked().size());
      assertTrue(r.out().contains("QUALITY_NOT_BETTER"), r.out());
    }

    @Test
    void whileWatching() throws IOException {
      media = new MeasuredMedia(work).stream("master.m3u8", 3, LOW, WASTE, HIGH);
      for (Quality q : List.of(LOW, WASTE, HIGH)) {
        List<String> live = new ArrayList<>(MeasuredMedia.playlist(q, 3));
        live.removeIf(l -> l.equals("#EXT-X-ENDLIST") || l.startsWith("#EXT-X-PLAYLIST-TYPE"));
        Files.write(work.resolve(q.name() + ".m3u8"), live);
      }
      JsonNode r = run("--quality", "--segments", "3", "--watch", "1s", "-f", "json", "master.m3u8").json();
      assertTrue(r.has("watch"), r.toString());
      assertEquals(3, r.get("quality").get("variants").size());
      assertEquals(List.of("QUALITY_NOT_BETTER"), found(r));
      assertEquals(18, media.asked().size(), "once, and not with every reload");
    }

    private static final String BASE = "https://example.com/v/";

    private static Har recording(boolean media, Quality... qualities) {
      Har har = new Har().playlist(BASE + "master.m3u8", MeasuredMedia.master(qualities).toArray(String[]::new));
      for (Quality q : qualities) {
        har.playlist(BASE + q.name() + ".m3u8", MeasuredMedia.playlist(q, 2).toArray(String[]::new));
        for (int i = 0; i < 2; i++) {
          if (media) {
            har.media(BASE + q.name() + i + ".seg", MeasuredMedia.segment(q, i), 0.1);
          } else {
            har.loaded(BASE + q.name() + i + ".seg", 0.1);
          }
        }
      }
      return har;
    }

    @Test
    void aRecording() throws IOException {
      recording(true, LOW, WASTE, HIGH).write(work.resolve("a.har"));
      JsonNode r = run("--quality", "-f", "json", "--segments", "2", "a.har").json();
      assertEquals(3, r.get("quality").get("variants").size(), r.toString());
      assertEquals(List.of("QUALITY_NOT_BETTER"), found(r));
      recording(false, LOW, HIGH).write(work.resolve("b.har"));
      r = run("--quality", "-f", "json", "--segments", "2", "b.har").json();
      assertFalse(r.has("quality"));
      assertEquals(List.of("--quality: there were no two qualities with the same codec whose pictures could be compared."), notes(r));
    }

    /** Whoever asks for it must see that nothing was compared. */
    @ParameterizedTest
    @ValueSource(strings = {"low.m3u8", "--variants first master.m3u8", "--variants none master.m3u8"})
    void nothingToCompare(String args) throws IOException {
      List<String> all = new ArrayList<>(List.of("--quality", "-f", "json"));
      all.addAll(List.of(args.split(" ")));
      JsonNode r = run(all.toArray(String[]::new)).json();
      assertFalse(r.has("quality"));
      assertEquals(1, notes(r).size(), "no note says why: " + r.path("notes"));
    }

    // -------------------------------------------------------------- encryption

    private void encrypt(Quality q, String key, boolean really) throws Exception {
      Path p = work.resolve(q.name() + ".m3u8");
      Files.writeString(p, Files.readString(p).replaceFirst("#EXTINF", key + "\n#EXTINF"));
      for (int i = 0; really && i < 3; i++) {
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(new byte[16], "AES"), new IvParameterSpec(new byte[16]));
        Path s = work.resolve(q.name() + i + ".seg");
        Files.write(s, c.doFinal(Files.readAllBytes(s)));
      }
    }

    @Test
    void encryptedSegments() throws Exception {
      media = new MeasuredMedia(work).stream("master.m3u8", 3, LOW, WASTE, HIGH);
      Files.write(work.resolve("k"), new byte[16]);
      encrypt(LOW, "#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0x00000000000000000000000000000000", true);
      encrypt(WASTE, "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",KEYFORMAT=\"com.apple.streamingkeydelivery\",KEYFORMATVERSIONS=\"1\"", false);
      JsonNode r = run("--quality", "--segments", "2", "-f", "json", "master.m3u8").json();
      assertEquals(List.of(40.0, 99.0), r.get("quality").findValues("score").stream().map(JsonNode::asDouble).toList(), "the first one can be decrypted");
      assertEquals(1, notes(r).size(), notes(r).toString());
      assertTrue(notes(r).get(0).startsWith("--quality: 640x360 "), notes(r).get(0));
    }
  }

  // ---------------------------------------------------------------- a process of its own

  /** Its temporary files are in a folder of their own, where nothing may be left. */
  @Nested
  class Leftovers {

    private Path temp;

    private Process start(MeasuredMedia media, String ffmpeg) throws IOException {
      temp = Files.createDirectories(work.resolve("temp"));
      return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Djava.io.tmpdir=" + temp, "-cp",
          System.getProperty("java.class.path"), Main.class.getName(), "--no-ai", "-q", "--quality", "--segments", "2", "--ffprobe", media.ffprobe(),
          "--ffmpeg", ffmpeg, "master.m3u8").directory(work.toFile()).redirectErrorStream(true).redirectOutput(work.resolve("said").toFile()).start();
    }

    private List<String> left() throws IOException {
      try (var all = Files.walk(temp)) {
        return all.filter(p -> !p.equals(temp)).map(p -> temp.relativize(p).toString()).filter(p -> p.startsWith("hls-analyzer")).toList();
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"99", "fails", "garbage"})
    void nothingIsLeft(String score) throws Exception {
      MeasuredMedia media = new MeasuredMedia(work).stream("master.m3u8", 3, LOW, new Quality("high", 720, 400, score), LOW, WASTE);
      Process p = start(media, media.ffmpeg());
      try {
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "it hangs");
      } finally {
        p.destroyForcibly();
      }
      assertFalse(media.asked().isEmpty(), Files.readString(work.resolve("said")));
      assertTrue(media.asked().get(0).startsWith(temp.toRealPath()) || media.asked().get(0).startsWith(temp), media.asked().toString());
      assertEquals(List.of(), left());
    }

    /** What the user downloaded must not stay when the program is told to stop. */
    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "a process can't be asked to end there, only be killed")
    void itIsStopped() throws Exception {
      MeasuredMedia media = new MeasuredMedia(work).stream("master.m3u8", 3, LOW, HIGH);
      Path pid = work.resolve("pid");
      Path slow = FakeProgram.write(work, "slow", "case \"$*\" in *-filters*) echo ' ... ssim              VV->V      x'; exit 0;; esac",
          "echo $$ >> " + FakeProgram.quoted(pid), "exec sleep 30");
      Process p = start(media, slow.toString());
      try {
        for (int i = 0; i < 3000 && (!Files.exists(pid) || Files.size(pid) < 2) && p.isAlive(); i++) {
          Thread.sleep(10);
        }
        assertTrue(Files.exists(pid), Files.readString(work.resolve("said")));
        p.destroy();
        assertTrue(p.waitFor(20, TimeUnit.SECONDS), "it goes on");
        assertNotEquals(0, p.exitValue());
        assertEquals(List.of(), left().stream().filter(f -> f.startsWith("hls-analyzer-media")).toList());
      } finally {
        p.destroyForcibly();
        for (String line : Files.exists(pid) ? Files.readAllLines(pid) : List.<String>of()) {
          ProcessHandle.of(Long.parseLong(line.strip())).ifPresent(ProcessHandle::destroyForcibly);
        }
      }
    }
  }

  // ---------------------------------------------------------------- real pictures

  @Nested
  class RealMedia {

    /** The ffmpeg of this computer, with or without VMAF. Ubuntu's has none. */
    private String ffmpeg(QualityMeter.Metric metric) throws IOException {
      FfmpegSupport.assumeFfmpeg();
      QualityMeter here = QualityMeter.of("ffmpeg", Duration.ofSeconds(30));
      assumeTrue(here != null, "this ffmpeg can't compare pictures");
      if (metric == here.metric()) {
        return "ffmpeg";
      }
      assumeTrue(metric == QualityMeter.Metric.SSIM, "this ffmpeg has no VMAF");
      return FakeProgram.write(work, "without-vmaf", "case \"$*\" in", "  *-filters*) ffmpeg \"$@\" | grep -v libvmaf;;", "  *) exec ffmpeg \"$@\";;", "esac").toString();
    }

    /** Two segments of a second each. What it shows is made of {@code detail} lines first, and then has {@code height} lines. */
    private void quality(String name, int detail, int height, int crf) throws Exception {
      List<String> options = new ArrayList<>(FfmpegSupport.H264);
      options.addAll(List.of("-t", "2", "-vf", "scale=" + detail * 16 / 9 / 2 * 2 + ":" + detail + ",scale=" + height * 16 / 9 / 2 * 2 + ":" + height, "-crf",
          String.valueOf(crf), "-f", "segment", "-segment_time", "1", "-segment_format", "mpegts", "-segment_list", work.resolve(name + ".m3u8").toString(),
          "-segment_list_type", "m3u8"));
      FfmpegSupport.clip(work.resolve(name + "%d.ts"), List.of("testsrc2=size=640x360:rate=10"), options.toArray(String[]::new));
    }

    private void master(String... namesAndHeights) throws IOException {
      StringBuilder s = new StringBuilder("#EXTM3U\n");
      for (String n : namesAndHeights) {
        int height = Integer.parseInt(n.replaceAll("\\D", ""));
        s.append("#EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=").append(height * 16 / 9 / 2 * 2).append('x').append(height).append('\n').append(n).append(".m3u8\n");
      }
      Files.writeString(work.resolve("master.m3u8"), s);
    }

    @ParameterizedTest
    @EnumSource
    void aLadder(QualityMeter.Metric metric) throws Exception {
      String ffmpeg = ffmpeg(metric);
      quality("low90", 90, 90, 25);
      quality("blurred180", 36, 180, 1); // many bits for little detail
      quality("high360", 360, 360, 12);
      master("low90", "blurred180", "high360");
      JsonNode r = run("ffprobe", ffmpeg, "--quality", "--segments", "2", "-f", "json", "master.m3u8").json();
      JsonNode q = r.get("quality");
      assertEquals(metric.name(), q.get("metric").asText(), r.toString());
      Map<Integer, Double> scores = new java.util.HashMap<>();
      q.get("variants").forEach(v -> scores.put(v.get("height").asInt(), v.get("score").asDouble()));
      double same = metric == QualityMeter.Metric.VMAF ? 95 : 0.9999;
      assertTrue(scores.get(360) >= same, "compared with itself: " + scores);
      assertTrue(scores.get(180) < scores.get(90) && scores.get(90) < scores.get(360), scores.toString());
      assertEquals(List.of("QUALITY_NOT_BETTER"), found(r), r.toString());
      assertEquals(List.of(), notes(r));
      assertEquals(2, q.get("variants").get(0).get("segments").asInt());
    }

    @ParameterizedTest
    @EnumSource
    void aFrozenPictureProvesNothing(QualityMeter.Metric metric) throws Exception {
      String ffmpeg = ffmpeg(metric);
      for (String name : List.of("a90", "b180")) {
        List<String> options = new ArrayList<>(FfmpegSupport.H264);
        options.addAll(List.of("-t", "1", "-f", "mpegts"));
        int height = Integer.parseInt(name.substring(1));
        FfmpegSupport.clip(work.resolve(name + ".ts"), List.of("color=black:size=" + height * 16 / 9 + "x" + height + ":rate=10"), options.toArray(String[]::new));
        Files.writeString(work.resolve(name + ".m3u8"), "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:1,\n" + name + ".ts\n#EXT-X-ENDLIST\n");
      }
      master("a90", "b180");
      JsonNode r = run("ffprobe", ffmpeg, "--quality", "--segments", "1", "-f", "json", "master.m3u8").json();
      assertEquals(2, r.get("quality").get("variants").size());
      assertEquals(List.of(), found(r));
      assertTrue(notes(r).get(0).contains("too simple to judge"), notes(r).toString());
    }

    /** Different sizes, rates and shapes in one ladder. */
    @Test
    void unevenQualities() throws Exception {
      String ffmpeg = ffmpeg(QualityMeter.Metric.SSIM);
      quality("a90", 90, 90, 25);
      List<String> options = new ArrayList<>(FfmpegSupport.H264);
      options.addAll(List.of("-t", "2", "-f", "segment", "-segment_time", "1", "-segment_format", "mpegts", "-segment_list", work.resolve("b242.m3u8").toString(),
          "-segment_list_type", "m3u8", "-crf", "12"));
      options.set(options.indexOf("-g") + 1, "20");
      options.set(options.indexOf("-keyint_min") + 1, "20");
      FfmpegSupport.clip(work.resolve("b242%d.ts"), List.of("testsrc2=size=322x242:rate=20"), options.toArray(String[]::new));
      master("a90", "b242");
      JsonNode r = run("ffprobe", ffmpeg, "--quality", "--segments", "2", "-f", "json", "master.m3u8").json();
      assertEquals(2, r.path("quality").path("variants").size(), r.toString());
      assertTrue(r.get("quality").get("variants").get(1).get("score").asDouble() > 0.9999, r.get("quality").toString());
    }
  }
}
