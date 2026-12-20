package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --compare} through the command line. One local server has the stream, another one what it is compared with. */
@Timeout(60)
class CompareCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String HIGH = "#EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,CODECS=\"avc1.640028,mp4a.40.2\"\nhigh.m3u8\n";
  private static final String LOW = "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS=\"avc1.4d401e,mp4a.40.2\"\nlow.m3u8\n";
  private static final String LOWEST_IS_GONE = "Connections slower than 6 Mbps have no quality that fits.";

  @TempDir
  Path work;

  private TestServer stream;
  private TestServer reference;

  private record Run(int code, String out, String err) {}

  @BeforeEach
  void start() throws IOException {
    stream = TestServer.start();
    reference = TestServer.start();
  }

  @AfterEach
  void stop() {
    stream.close();
    reference.close();
  }

  private Run run(Map<String, String> env, String... args) {
    Main main = new Main();
    main.env = env;
    main.workingDir = work;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("--segments", "0", "--ffprobe", work.resolve("no-ffprobe").toString()));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private Run check(String... args) {
    return run(Map.of(), Stream.concat(Stream.of("--no-ai", "-q"), Stream.of(args)).toArray(String[]::new));
  }

  private JsonNode json(String... args) throws IOException {
    Run r = check(Stream.concat(Stream.of("-f", "json"), Stream.of(args)).toArray(String[]::new));
    assertTrue(r.code() <= 1, r.err());
    return JSON.readTree(r.out());
  }

  private static String vod(int segments, String... more) {
    StringBuilder s = new StringBuilder(lines("#EXTM3U", "#EXT-X-VERSION:6", "#EXT-X-TARGETDURATION:6", "#EXT-X-PLAYLIST-TYPE:VOD",
        "#EXT-X-INDEPENDENT-SEGMENTS"));
    for (String line : more) {
      s.append(line).append('\n');
    }
    for (int i = 0; i < segments; i++) {
      s.append("#EXTINF:6.0,\n").append(i).append(".ts\n");
    }
    return s.append("#EXT-X-ENDLIST\n").toString();
  }

  private static String master(String... qualities) {
    return "#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-INDEPENDENT-SEGMENTS\n" + String.join("", qualities);
  }

  private static void serve(TestServer server, String top, String high, String low) {
    server.playlist("/live/master.m3u8", top).playlist("/live/high.m3u8", high).playlist("/live/low.m3u8", low);
  }

  /** The stream lost its lowest quality, and the other one is shorter. */
  private String[] different() {
    serve(reference, master(HIGH, LOW), vod(4), vod(4));
    serve(stream, master(HIGH), vod(3), vod(3));
    return new String[] {"--compare", reference.uri("/live/master.m3u8").toString(), stream.uri("/live/master.m3u8").toString()};
  }

  private static List<String> words(JsonNode report) {
    List<String> all = new ArrayList<>();
    report.path("comparison").path("differences").forEach(d -> all.add(d.path("change").asText() + " " + d.path("where") + " "
        + d.path("what").asText() + " " + d.path("before").asText() + " " + d.path("after").asText()));
    return all;
  }

  private static String[] with(String[] args, String... more) {
    return Stream.concat(Stream.of(more), Stream.of(args)).toArray(String[]::new);
  }

  // ---------------------------------------------------------------- the report

  @Nested
  class Output {

    @Test
    void text() {
      Run r = check(different());
      assertEquals(0, r.code(), r.err());
      String nl = System.lineSeparator();
      assertTrue(r.out().contains(String.join(nl, "Compared with  " + reference.uri("/live/master.m3u8"), "  2 differences.",
          "  - 640x360  removed", "    " + LOWEST_IS_GONE, "  ~ 1920x1080  Length: 24 s → 18 s", "")), r.out());
      assertEquals("", r.err());
    }

    @Test
    void markdown() {
      String out = check(with(different(), "-f", "markdown")).out();
      assertTrue(out.contains("\n## Compared with `" + reference.uri("/live/master.m3u8") + "`\n\n2 differences.\n\n| Where | What changed "
          + "| Effect |\n|---|---|---|\n| 640x360 | removed | " + LOWEST_IS_GONE + " |\n| 1920x1080 | Length: 24 s → 18 s |  |\n"), out);
    }

    @Test
    void html() throws Exception {
      Path file = work.resolve("r.html");
      String out = check(with(different(), "-f", "html", "--html", file.toString())).out();
      assertEquals(out, Files.readString(file));
      assertTrue(out.contains("<h2>Compared with another stream</h2>\n<p><code>" + reference.uri("/live/master.m3u8") + "</code></p>\n"
          + "<p class=\"muted\">2 differences.</p>"), out);
      assertTrue(out.contains("<tr><td>640x360</td><td>removed<br><span class=\"muted\">" + LOWEST_IS_GONE + "</span></td><td></td><td></td></tr>"),
          out);
      assertTrue(out.contains("<tr><td>1920x1080</td><td>Length</td><td>24 s</td><td>18 s</td></tr>"), out);
    }

    @Test
    void jsonHasEveryField() throws Exception {
      JsonNode c = json(different()).path("comparison");
      assertEquals(JSON.readTree("{\"reference\":\"" + reference.uri("/live/master.m3u8") + "\",\"playlists\":1,\"differences\":["
          + "{\"change\":\"REMOVED\",\"area\":\"quality\",\"where\":[\"640x360\"],\"everywhere\":false,\"effect\":\"" + LOWEST_IS_GONE + "\"},"
          + "{\"change\":\"CHANGED\",\"area\":\"quality\",\"where\":[\"1920x1080\"],\"everywhere\":false,\"what\":\"Length\",\"before\":\"24 s\","
          + "\"after\":\"18 s\"}],\"mistakes\":[],\"notes\":[]}"), c);
    }

    @Test
    void withoutTheOptionThereIsNoComparison() throws Exception {
      serve(stream, master(HIGH), vod(3), vod(3));
      String url = stream.uri("/live/master.m3u8").toString();
      assertTrue(json(url).path("comparison").isMissingNode());
      for (String format : List.of("text", "markdown", "html")) {
        assertFalse(check("-f", format, url).out().contains("Compared with"), format);
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"sarif", "junit"})
    void formatsForToolsOnlyHaveTheFindings(String format) {
      Run r = check(with(different(), "-f", format));
      assertEquals(0, r.code(), r.err());
      assertFalse(r.out().contains("640x360"), r.out());
    }

    @Test
    void noDifferences() {
      serve(reference, master(HIGH, LOW), vod(3), vod(3));
      serve(stream, master(HIGH, LOW), vod(3), vod(3));
      String out = check("--compare", reference.uri("/live/master.m3u8").toString(), stream.uri("/live/master.m3u8").toString()).out();
      assertTrue(out.contains("  No differences." + System.lineSeparator()), out);
    }

    @Test
    void localFilesWithAndWithoutAPath() throws Exception {
      Files.writeString(work.resolve("new.m3u8"), vod(3));
      Files.writeString(work.resolve("old.m3u8"), vod(4));
      for (String old : List.of("old.m3u8", work.resolve("old.m3u8").toString(), work.resolve("old.m3u8").toUri().toString())) {
        assertEquals(List.of("CHANGED [] Length 24 s 18 s"), words(json("--compare", old, "new.m3u8")));
      }
    }

    @Test
    void theReviewGetsTheDifferences() throws Exception {
      stream.route("/v1/chat/completions", TestServer.text(200, "application/json", JSON.writeValueAsString(Map.of("choices",
          List.of(Map.of("message", Map.of("content", "{\"status\":\"OK\",\"summary\":\"fine\",\"issues\":[]}")))))));
      Run r = run(Map.of("OPENAI_API_KEY", "test-key-not-real", "OPENAI_BASE_URL", stream.base()), with(different(), "-q"));
      assertTrue(r.out().contains("fine") && r.out().contains("640x360  removed"), r.out());
      String asked = stream.requests("/v1/chat/completions").get(0).body();
      assertTrue(asked.contains(LOWEST_IS_GONE), asked);
    }
  }

  // ---------------------------------------------------------------- exit codes

  @Nested
  class ExitCodes {

    @Test
    void differencesDontCount() {
      assertEquals(0, check(with(different(), "--fail-on", "info")).code());
    }

    /** Only the mistakes of the stream count, and not those of the one it is compared with. */
    @Test
    void mistakesOfTheReferenceDontCount() throws Exception {
      Files.writeString(work.resolve("good.m3u8"), vod(3));
      Files.writeString(work.resolve("bad.m3u8"), vod(3).replaceFirst("#EXTINF:6.0", "#EXTINF:60.0"));
      Run better = check("--compare", "bad.m3u8", "good.m3u8");
      assertEquals(0, better.code(), better.out());
      assertTrue(better.out().contains("EXTINF_EXCEEDS_TARGET  gone"), better.out());
      Run worse = check("--compare", "good.m3u8", "bad.m3u8");
      assertEquals(1, worse.code(), worse.out());
      assertTrue(worse.out().contains("EXTINF_EXCEEDS_TARGET  new"), worse.out());
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://exa mple.com/a.m3u8", "http://[bad/a.m3u8", "https://example.com/%zz.m3u8"})
    void anInvalidUrl(String url) {
      Run r = check("--compare", url, stream.uri("/live/master.m3u8").toString());
      assertEquals(Main.EXIT_USAGE, r.code());
      assertEquals("hls-analyzer: --compare: not a valid URL or path: " + url, r.err().strip());
      assertEquals(List.of(), stream.requests(), "nothing is requested before");
    }

    @ParameterizedTest
    @ValueSource(strings = {"session.har", "SESSION.HAR"})
    void aRecording(String file) throws Exception {
      Files.writeString(work.resolve(file), "{}");
      Run r = check("--compare", file, stream.uri("/live/master.m3u8").toString());
      assertEquals(Main.EXIT_USAGE, r.code());
      assertEquals("hls-analyzer: --compare needs the URL or path of a playlist, not a recording", r.err().strip());
      assertEquals(List.of(), stream.requests());
    }

    @Test
    void aReferenceThatIsNotThere() {
      serve(stream, master(HIGH), vod(3), vod(3));
      String url = stream.uri("/live/master.m3u8").toString();
      for (String gone : List.of(reference.uri("/nothing.m3u8?token=1").toString(), "nothing.m3u8", "ftp://127.0.0.1/a.m3u8")) {
        Run r = check("--compare", gone, url);
        assertEquals(Main.EXIT_FETCH, r.code(), gone);
        assertTrue(r.err().startsWith("hls-analyzer: could not fetch ") && r.err().contains(gone.replaceAll(".*/", "")), r.err());
        assertEquals("", r.out());
      }
    }

    @Test
    void aStreamThatIsNotThere() {
      serve(reference, master(HIGH), vod(3), vod(3));
      Run r = check("--compare", reference.uri("/live/master.m3u8").toString(), stream.uri("/nothing.m3u8").toString());
      assertEquals(Main.EXIT_FETCH, r.code());
      assertTrue(r.err().contains("/nothing.m3u8"), r.err());
    }

    @Test
    void aReferenceThatIsNoPlaylist() throws Exception {
      serve(stream, master(HIGH), vod(3), vod(3));
      reference.route("/page", TestServer.text(200, "text/html", "<html>welcome</html>"));
      JsonNode r = json("--compare", reference.uri("/page").toString(), stream.uri("/live/master.m3u8").toString());
      assertEquals("[\"What it was compared with isn't an HLS playlist: its first line is not #EXTM3U.\"]", r.path("comparison").path("notes")
          .toString());
      assertEquals(0, r.path("comparison").path("differences").size());
    }

    /** One segment with an impossible duration must not cost the whole report. */
    @Test
    void aLiveStreamWithAnImpossibleDuration() throws Exception {
      String live = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z\n#EXTINF:6.0,\n0.ts\n#EXTINF:6.0,\n1.ts\n";
      Files.writeString(work.resolve("good.m3u8"), live);
      Files.writeString(work.resolve("bad.m3u8"), live.replaceFirst("EXTINF:6.0", "EXTINF:99999999999999999999"));
      Run r = check("--compare", "good.m3u8", "bad.m3u8");
      assertEquals(1, r.code(), r.err());
      assertTrue(r.out().contains("EXTINF_EXCEEDS_TARGET"), r.out());
    }
  }

  // ---------------------------------------------------------------- with other options

  @Nested
  class OtherOptions {

    private static final String CUSTOM = "#EXT-X-CUSTOM:1";
    private static final String OTHER = "#EXT-X-OTHER:1";

    private String mistakes(JsonNode report) {
      StringBuilder s = new StringBuilder();
      report.path("comparison").path("mistakes").forEach(m -> s.append(m.path("code").asText()).append(' ').append(m.path("before"))
          .append(' ').append(m.path("after")).append('\n'));
      return s.toString();
    }

    @Test
    void ignoreAppliesToBoth() throws Exception {
      Files.writeString(work.resolve("old.m3u8"), vod(3, CUSTOM).replaceFirst("#EXTINF:6.0", "#EXTINF:60.0"));
      Files.writeString(work.resolve("new.m3u8"), vod(3, CUSTOM, OTHER));
      assertEquals("UNKNOWN_TAG 1 2\nEXTINF_EXCEEDS_TARGET 1 0\n", mistakes(json("--compare", "old.m3u8", "new.m3u8")));
      assertEquals("EXTINF_EXCEEDS_TARGET 1 0\n", mistakes(json("--ignore", "UNKNOWN_TAG", "--compare", "old.m3u8", "new.m3u8")));
      assertEquals("UNKNOWN_TAG 1 2\n", mistakes(json("--ignore", "EXTINF_*", "--compare", "old.m3u8", "new.m3u8")));
      assertEquals("", mistakes(json("--ignore", "*", "--compare", "old.m3u8", "new.m3u8")));
    }

    /** The headers can be a login, so only the host of the stream gets them. */
    @Test
    void headersOnlyGoToTheSameOrigin() {
      String secret = "fake" + "-login-" + "83af";
      different();
      serve(stream, master(HIGH), vod(3), vod(3));
      stream.playlist("/old/master.m3u8", master(HIGH)).playlist("/old/high.m3u8", vod(4));
      String url = stream.uri("/live/master.m3u8").toString();

      Run other = check("-H", "Authorization: Bearer " + secret, "--compare", reference.uri("/live/master.m3u8").toString(), url);
      assertEquals(0, other.code(), other.err());
      assertEquals(3, reference.requests().size());
      reference.requests().forEach(q -> assertNull(q.header("Authorization"), q.toString()));
      assertFalse((other.out() + other.err()).contains(secret));

      Run same = check("-H", "Authorization: Bearer " + secret, "--compare", stream.uri("/old/master.m3u8").toString(), url);
      assertEquals(0, same.code(), same.err());
      for (String path : List.of("/live/master.m3u8", "/live/high.m3u8", "/old/master.m3u8", "/old/high.m3u8")) {
        assertFalse(stream.requests(path).isEmpty(), path);
        stream.requests(path).forEach(q -> assertEquals("Bearer " + secret, q.header("Authorization"), q.toString()));
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "markdown", "html", "json", "sarif", "junit"})
    void redactHidesTheTokenOfTheReference(String format) {
      String secret = "fake" + "-value-" + "7d1e";
      different();
      String url = reference.uri("/live/master.m3u8") + "?token=" + secret;
      String to = stream.uri("/live/master.m3u8").toString();
      Run r = run(Map.of(), "--no-ai", "--redact", "-f", format, "--compare", url, to);
      assertEquals(0, r.code(), r.err());
      assertFalse((r.out() + r.err()).contains(secret), r.out() + r.err());
      assertTrue(r.err().contains("token=REDACTED"), "the progress says so: " + r.err());
      Run gone = check("--redact", "--compare", reference.uri("/gone.m3u8") + "?token=" + secret, to);
      assertEquals(Main.EXIT_FETCH, gone.code());
      assertFalse(gone.err().contains(secret), gone.err());
      Run invalid = check("--redact", "--compare", "http://[bad/?token=" + secret, to);
      assertFalse(invalid.err().contains(secret), invalid.err());
    }

    @Test
    void fixWritesOnlyTheStream() throws Exception {
      Files.writeString(work.resolve("old.m3u8"), vod(3).replaceFirst("#EXTINF:6.0", "#EXTINF:9.0"));
      Files.writeString(work.resolve("new.m3u8"), vod(3).replaceFirst("#EXTINF:6.0", "#EXTINF:8.0"));
      JsonNode r = json("--fix", work.resolve("out").toString(), "--compare", "old.m3u8", "new.m3u8");
      assertEquals(1, r.path("fixes").size(), r.toString());
      assertTrue(words(r).contains("CHANGED [] Length 21 s 20 s"), words(r).toString());
      try (Stream<Path> files = Files.list(work.resolve("out"))) {
        assertEquals(List.of("new.m3u8"), files.map(f -> f.getFileName().toString()).toList());
      }
    }

    @Test
    void aRecordingComparedWithAPlaylist() throws Exception {
      new Har().playlist("https://example.com/v/a.m3u8", vod(3).strip().split("\n")).write(work.resolve("s.har"));
      Files.writeString(work.resolve("old.m3u8"), vod(4));
      assertEquals(List.of("CHANGED [] Length 24 s 18 s"), words(json("--compare", "old.m3u8", "s.har")));
    }

    @Test
    void theBaselineLeavesTheComparisonAlone() throws Exception {
      Files.writeString(work.resolve("old.m3u8"), vod(4));
      Files.writeString(work.resolve("new.m3u8"), vod(3, CUSTOM));
      Path base = work.resolve("base.json");
      check("--json", base.toString(), "new.m3u8");
      JsonNode r = json("--baseline", base.toString(), "--compare", "old.m3u8", "new.m3u8");
      assertEquals(0, r.path("findings").size(), r.toString());
      assertEquals(List.of("CHANGED [] Length 24 s 18 s"), words(r));
      assertEquals("UNKNOWN_TAG 0 1\n", mistakes(r));
    }
  }

  // ---------------------------------------------------------------- redirects

  @Nested
  class Redirects {

    @Test
    void aMediaPlaylistThatMoved() throws Exception {
      serve(reference, master(HIGH, LOW), vod(4), vod(4));
      serve(stream, master(HIGH, LOW), "", vod(4));
      stream.route("/live/high.m3u8", TestServer.redirect(302, "/edge/7/x.m3u8")).playlist("/edge/7/x.m3u8", vod(3));
      String a = reference.uri("/live/master.m3u8").toString();
      String b = stream.uri("/live/master.m3u8").toString();
      JsonNode r = json("--compare", a, b);
      assertEquals(2, r.path("comparison").path("playlists").asInt());
      assertEquals("[]", r.path("comparison").path("notes").toString());
      assertEquals(List.of("CHANGED [\"1920x1080\"] Length 24 s 18 s"), words(r));
      assertEquals(List.of("CHANGED [\"1920x1080\"] Length 18 s 24 s"), words(json("--compare", b, a)), "and the other way round");
    }

    @Test
    void aMasterPlaylistThatMoved() throws Exception {
      serve(reference, master(HIGH, LOW), vod(4), vod(4));
      serve(stream, master(HIGH, LOW), vod(4), vod(4));
      reference.route("/go", TestServer.redirect(302, "/live/master.m3u8"));
      JsonNode c = json("--compare", reference.uri("/go").toString(), stream.uri("/live/master.m3u8").toString()).path("comparison");
      assertEquals(2, c.path("playlists").asInt(), c.toString());
      assertEquals(0, c.path("differences").size(), c.toString());
      assertEquals(reference.uri("/go").toString(), c.path("reference").asText());
    }

    /** Both addresses end at the same file. It is corrected once, and each quality is still compared. */
    @Test
    void twoAddressesForOneFile() throws Exception {
      serve(reference, master(HIGH, LOW), vod(4), vod(4));
      serve(stream, master(HIGH, LOW), "", "");
      stream.route("/live/high.m3u8", TestServer.redirect(302, "/one.m3u8")).route("/live/low.m3u8", TestServer.redirect(302, "/one.m3u8"))
          .playlist("/one.m3u8", vod(4).replaceFirst("#EXTINF:6.0", "#EXTINF:8.0"));
      JsonNode r = json("--fix", work.resolve("out").toString(), "--compare", reference.uri("/live/master.m3u8").toString(),
          stream.uri("/live/master.m3u8").toString());
      assertEquals(1, r.path("fixes").size(), r.path("fixes").toString());
      assertEquals(2, r.path("comparison").path("playlists").asInt());
      assertTrue(words(r).contains("CHANGED [\"1920x1080\",\"640x360\"] Length 24 s 26 s"), words(r).toString());
    }
  }
}
