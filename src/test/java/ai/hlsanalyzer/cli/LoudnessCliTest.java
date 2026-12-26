package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code --loudness} through the command line. A shell script stands for ffmpeg: each segment says how loud it is, 6 s long. */
class LoudnessCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String TOKEN = "abcdef0123456789abcdef";
  private static final String FINDING = "The ad break at 0:12 is 8.0 LU louder than the program: -15.0 LUFS, and the program has -23.0 LUFS.";

  @TempDir
  static Path programs;
  private static String ffmpeg;
  private static String without;

  @TempDir
  Path work;
  private TestServer server;
  private String stream;

  private record Run(int code, String out, String err) {
    JsonNode json() throws IOException {
      assertFalse(out.isEmpty(), err);
      return JSON.readTree(out);
    }
  }

  @BeforeAll
  static void ffmpeg() throws IOException {
    ffmpeg = FakeProgram.write(programs, "ffmpeg", "if [ \"$2\" = -filters ]; then echo ' ... ebur128           A->N       EBU R128 scanner.'; exit 0; fi",
        "while [ \"$1\" != -i ]; do shift; done",
        "exec awk '{ for (i = 0; i < 60; i++) printf \"[Parsed_ebur128_0 @ 0x1] t: %d  TARGET:-23 LUFS    M: %s S: -23.0\\n\", i, $1 }' \"$2\" >&2").toString();
    without = FakeProgram.write(programs, "without", "echo ' ... volumedetect      A->A       Detect audio volume.'").toString();
  }

  @BeforeEach
  void stream() throws IOException {
    server = TestServer.start();
    StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:6\n");
    String[] loud = {"-23", "-23", "-15", "-23", "-23"};
    for (int i = 0; i < loud.length; i++) {
      server.route("/" + i + ".seg", TestServer.text(200, "video/mp2t", loud[i] + "\n"));
      b.append(i == 2 ? "#EXT-X-CUE-OUT:6\n" : i == 3 ? "#EXT-X-CUE-IN\n" : "").append("#EXTINF:6,\n").append(i).append(".seg?token=" + TOKEN + "\n");
    }
    server.playlist("/a.m3u8", b + "#EXT-X-ENDLIST\n");
    stream = server.uri("/a.m3u8").toString();
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private Run run(String... args) {
    Main main = new Main();
    main.env = Map.of();
    main.workingDir = work;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("--no-ai", "-q", "--segments", "0", "--ffmpeg", ffmpeg));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private static List<String> findings(JsonNode report) {
    return StreamSupport.stream(report.get("findings").spliterator(), false).filter(f -> f.get("code").asText().equals("AD_LOUDER")).map(f -> f.get("message")
        .asText()).toList();
  }

  // ---------------------------------------------------------------- reports

  @Test
  void theJsonReport() throws Exception {
    Run r = run("--loudness", "-f", "json", stream);
    assertEquals(Main.EXIT_OK, r.code(), "a loud ad is a warning, and doesn't fail a build by itself");
    assertEquals(List.of(FINDING), findings(r.json()));
    JsonNode l = r.json().get("loudness");
    assertEquals(-23, l.get("program").asDouble());
    assertEquals(24, l.get("measuredSeconds").asDouble());
    JsonNode b = l.get("breaks").get(0);
    assertEquals(List.of(12.0, 6.0, -15.0, 8.0), List.of(b.get("start").asDouble(), b.get("seconds").asDouble(), b.get("loudness").asDouble(), b.get("louderBy")
        .asDouble()));
    assertEquals("EXT-X-CUE-OUT", b.get("foundBy").asText());
    assertFalse(b.has("time"), "only a live stream has one: " + b);
    assertEquals(1, b.get("ads").size());
    assertEquals(Main.EXIT_FINDINGS, run("--loudness", "--fail-on", "warning", stream).code());
  }

  @Test
  void theOtherReports() throws Exception {
    Path html = work.resolve("a.html");
    Path junit = work.resolve("a.xml");
    Path sarif = work.resolve("a.sarif");
    Run r = run("--loudness", "--html", html.toString(), "--junit", junit.toString(), "--sarif", sarif.toString(), stream);
    assertTrue(r.out().replaceAll("\\s+", " ").contains(FINDING), r.out());
    for (String cell : List.of("Program", "0:24 measured", "-23.0 LUFS", "Break at 0:12, EXT-X-CUE-OUT", "0:06", "-15.0 LUFS", "+8.0 LU")) {
      assertTrue(r.out().contains(cell), cell + " is missing in\n" + r.out());
      assertTrue(Files.readString(html).contains(">" + cell + "<"), cell + " is missing in the HTML report");
    }
    Run markdown = run("--loudness", "-f", "markdown", stream);
    assertTrue(markdown.out().contains("| Break at 0:12, EXT-X-CUE-OUT | 0:06 | -15.0 LUFS | +8.0 LU |"), markdown.out());
    assertTrue(Files.readString(junit).contains("AD_LOUDER"));
    assertTrue(Files.readString(sarif).contains("AD_LOUDER"));
  }

  /** The addresses of the ads are in the report, too. */
  @Test
  void tokensAreHiddenWithRedact() {
    for (String format : List.of("json", "text", "markdown", "html")) {
      Run r = run("--loudness", "--redact", "-f", format, stream);
      assertTrue(r.out().contains("AD_LOUDER"), format);
      assertFalse(r.out().contains(TOKEN), format + "\n" + r.out());
    }
    assertTrue(run("--loudness", "-f", "json", stream).out().contains(TOKEN));
  }

  @Test
  void onlyWhenAskedFor() throws Exception {
    JsonNode report = run("--ffmpeg", without, "-f", "json", stream).json();
    assertFalse(report.has("loudness"));
    assertEquals(List.of(), findings(report));
    assertFalse(report.toString().contains("--loudness"), report.toString());
  }

  // ---------------------------------------------------------------- what it needs

  private void unusable(Run r, String message) {
    assertEquals(Main.EXIT_USAGE, r.code(), r.out());
    assertEquals("hls-analyzer: " + message, r.err().strip());
    assertEquals("", r.out());
  }

  @Test
  void ffmpegIsMissing() {
    String message = "--loudness needs ffmpeg with the filter ebur128, which was not found (--ffmpeg PATH says where it is)";
    unusable(run("--loudness", "--ffmpeg", work.resolve("none").toString(), stream), message);
    unusable(run("--loudness", "--ffmpeg", without, stream), message);
  }

  @Test
  void aRecordingHasNoSound() {
    new Har().playlist("https://video.example.com/a.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "1.ts", "#EXT-X-ENDLIST")
        .media("https://video.example.com/1.ts", new byte[] {0x47}, 0.1).write(work.resolve("player.har"));
    unusable(run("--loudness", "player.har"), "--loudness doesn't go with a recording: nothing is requested from the network");
  }

  @Test
  void aStreamThatIsNotThere() {
    assertEquals(Main.EXIT_FETCH, run("--loudness", server.uri("/none.m3u8").toString()).code());
  }
}
