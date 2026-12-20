package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Fixer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --fix} through the command line: the files it writes, and what the report says about them. */
class FixCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String NL = System.lineSeparator();
  private static final String NOTHING = "--fix: no file was written, because no mistake here has only one sensible correction.";

  private static final String MASTER = lines("#EXTM3U", "#EXT-X-VERSION:3",
      "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",DEFAULT=yes,URI=\"../audio/a.m3u8\"",
      "#EXT-X-STREAM-INF:BANDWIDTH=1000,CODECS=\"mp4a.40.2\",AUDIO=\"a\"", "v1/v.m3u8");
  private static final String MEDIA = lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6", "#EXT-X-PLAYLIST-TYPE:VOD",
      "#EXTINF:6.0,", "my video.ts");
  private static final String MEDIA_CORRECTED = MEDIA.replace("my video", "my%20video") + "#EXT-X-ENDLIST\n";

  @TempDir
  Path work;

  private TestServer server;

  private record Run(int code, String out, String err) {}

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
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
    return new Run(cl.execute(args), out.toString(), err.toString());
  }

  private Run check(String... args) {
    List<String> all = new ArrayList<>(List.of("-q", "--no-ai", "--segments", "0"));
    all.addAll(List.of(args));
    return run(all.toArray(String[]::new));
  }

  private JsonNode json(String... args) throws IOException {
    List<String> all = new ArrayList<>(List.of("-f", "json"));
    all.addAll(List.of(args));
    Run r = check(all.toArray(String[]::new));
    assertFalse(r.out().isEmpty(), r.err());
    return JSON.readTree(r.out());
  }

  private String local(String path, String text) throws IOException {
    Path file = work.resolve(path);
    Files.createDirectories(file.getParent());
    return Files.writeString(file, text).toString();
  }

  /** The content of every file in the working directory. */
  private Map<String, String> files() throws IOException {
    Map<String, String> out = new TreeMap<>();
    try (Stream<Path> all = Files.walk(work)) {
      for (Path p : all.filter(Files::isRegularFile).toList()) {
        out.put(work.relativize(p).toString().replace('\\', '/'), Files.readString(p));
      }
    }
    return out;
  }

  private static List<String> texts(JsonNode list, String field) {
    List<String> out = new ArrayList<>();
    list.forEach(n -> out.add(n.path(field).asText().replace('\\', '/')));
    return out;
  }

  // ------------------------------------------------------------------ files

  @Nested
  class Streams {

    private void assertCorrected(Map<String, String> originals) throws IOException {
      Map<String, String> expected = new TreeMap<>(originals);
      expected.put("out/main/master.m3u8", MASTER.replace("DEFAULT=yes", "DEFAULT=YES"));
      expected.put("out/main/v1/v.m3u8", MEDIA_CORRECTED);
      expected.put("out/audio/a.m3u8", MEDIA_CORRECTED);
      assertEquals(expected, files());

      JsonNode again = json(work.resolve("out/main/master.m3u8").toString());
      assertEquals(3, again.path("playlists").size(), "the corrected master playlist leads to the other two: " + again);
      assertEquals(List.of(), texts(again.path("findings"), "code").stream()
          .filter(c -> Fixer.CODES.contains(c) || c.equals("PLAYLIST_UNREACHABLE")).toList());
    }

    @Test
    void fromAFolder() throws IOException {
      String input = local("in/main/master.m3u8", MASTER);
      local("in/main/v1/v.m3u8", MEDIA);
      local("in/audio/a.m3u8", MEDIA);
      Map<String, String> originals = files();
      JsonNode j = json("--fix", "out", input);
      assertEquals(List.of("out/main/master.m3u8", "out/audio/a.m3u8", "out/main/v1/v.m3u8"), texts(j.path("fixes"), "file"));
      assertCorrected(originals);
    }

    @Test
    void fromAServer() throws IOException {
      server.playlist("/live/main/master.m3u8", MASTER).playlist("/live/main/v1/v.m3u8", MEDIA).playlist("/live/audio/a.m3u8", MEDIA);
      JsonNode j = json("--fix", "out", server.uri("/live/main/master.m3u8") + "?id=1");
      assertEquals(List.of(server.uri("/live/main/master.m3u8") + "?id=1", server.uri("/live/audio/a.m3u8").toString(),
          server.uri("/live/main/v1/v.m3u8").toString()), texts(j.path("fixes"), "source"));
      assertCorrected(Map.of());
      assertEquals(1, server.requests("/live/audio/a.m3u8").size(), "nothing is loaded twice");
    }

    /** The place after the redirect is the one that relative URIs start from. */
    @Test
    void afterARedirect() throws IOException {
      server.route("/start.m3u8", TestServer.redirect(302, "/live/main/master.m3u8"))
          .playlist("/live/main/master.m3u8", MASTER).playlist("/live/main/v1/v.m3u8", MEDIA).playlist("/live/audio/a.m3u8", MEDIA);
      check("--fix", "out", server.uri("/start.m3u8").toString());
      assertCorrected(Map.of());
    }

    @Test
    void withoutItsVariants() throws IOException {
      server.playlist("/live/main/master.m3u8", MASTER);
      JsonNode j = json("--fix", "out", "--variants", "none", server.uri("/live/main/master.m3u8").toString());
      assertEquals(List.of("out/master.m3u8"), texts(j.path("fixes"), "file"));
      assertEquals(Map.of("out/master.m3u8", MASTER.replace("DEFAULT=yes", "DEFAULT=YES")), files());
    }

    @Test
    void anErrorPageInPlaceOfAVariant() throws IOException {
      server.playlist("/live/main/master.m3u8", MASTER).playlist("/live/audio/a.m3u8", MEDIA)
          .route("/live/main/v1/v.m3u8", TestServer.text(200, "text/html", "<html>\n <body>Please log in </body>\n</html>\n"));
      check("--fix", "out", server.uri("/live/main/master.m3u8").toString());
      assertEquals(List.of("out/audio/a.m3u8", "out/main/master.m3u8"), List.copyOf(files().keySet()));
    }

    @Test
    void aFileWithoutItsFirstLine() throws IOException {
      String input = local("in/a.m3u8", MEDIA_CORRECTED.replace("#EXTM3U\n", ""));
      assertEquals(1, check("--fix", "out", input).code());
      assertEquals(MEDIA_CORRECTED, files().get("out/a.m3u8"));
    }
  }

  // ------------------------------------------------------------------ the report

  @Nested
  class Report {

    @Test
    void textShowsTheFileAndItsLines() throws IOException {
      Run r = check("--fix", "out", local("in/a.m3u8", MEDIA));
      assertTrue(r.out().contains(NL + "Corrected  " + Path.of("out", "a.m3u8") + NL
          + "  line 6  INVALID_URI" + NL + "    - my video.ts" + NL + "    + my%20video.ts" + NL
          + "  new line 7  VOD_WITHOUT_ENDLIST" + NL + "    + #EXT-X-ENDLIST" + NL), r.out());
      assertFalse(r.out().contains(work.resolve("out").toString()), "the folder as it was given: " + r.out());
      assertTrue(r.out().replaceAll("\\s+", " ").contains("--fix: 2 line(s) corrected in 1 playlist(s), written to out. The "
          + "findings are those of the originals."), r.out());
      assertTrue(r.out().contains("INVALID_URI  a.m3u8:6"), "still a finding: " + r.out());
    }

    @Test
    void jsonHasEveryChange() throws IOException {
      String input = local("in/a.m3u8", MEDIA);
      JsonNode j = json("--fix", "out", input);
      assertEquals(1, j.path("fixes").size());
      JsonNode fix = j.path("fixes").get(0);
      assertEquals(Path.of(input).toUri().toString(), fix.path("source").asText());
      assertEquals(Path.of("out", "a.m3u8").toString(), fix.path("file").asText());
      assertEquals(JSON.readTree("[{\"codes\":[\"INVALID_URI\"],\"line\":6,\"newLine\":6,\"before\":\"my video.ts\",\"after\":\"my%20video.ts\"},"
          + "{\"codes\":[\"VOD_WITHOUT_ENDLIST\"],\"newLine\":7,\"after\":\"#EXT-X-ENDLIST\"}]"),
          fix.path("changes"));
    }

    /** Everything else in the report is about the originals. */
    @Test
    void onlyTheCorrectionsAndTheNoteAreAdded() throws IOException {
      String input = local("in/a.m3u8", MEDIA);
      ObjectNode without = (ObjectNode) json(input);
      assertFalse(without.has("fixes"), without.toString());
      ObjectNode with = (ObjectNode) json("--fix", "out", input);
      assertEquals(without.path("notes").size() + 1, with.path("notes").size());
      for (ObjectNode report : List.of(without, with)) {
        report.remove(List.of("fixes", "notes", "startedAt", "durationMs"));
      }
      assertEquals(without, with);
    }

    @Test
    void theFileOfAnotherFormatHasThemToo() throws IOException {
      Path side = work.resolve("report.json");
      check("--fix", "out", "--json", side.toString(), local("in/a.m3u8", MEDIA));
      assertEquals(1, JSON.readTree(Files.readString(side)).path("fixes").size());
    }

    @Test
    void ignoredFindingsAreCorrectedAnyway() throws IOException {
      JsonNode j = json("--fix", "out", "--ignore", "INVALID_URI,VOD_WITHOUT_ENDLIST", local("in/a.m3u8", MEDIA));
      assertEquals(List.of("LIVE_WINDOW_TOO_SHORT"), texts(j.path("findings"), "code"), "the one that wasn't ignored");
      assertEquals(2, j.path("fixes").get(0).path("changes").size());
      assertEquals(MEDIA_CORRECTED, files().get("out/a.m3u8"));
    }

    @ParameterizedTest
    @CsvSource({"true, error", "true, warning", "true, info", "false, error", "false, warning", "false, info"})
    void theExitCodeIsTheSame(boolean wrong, String failOn) throws IOException {
      String input = local("in/a.m3u8", wrong ? MEDIA : MEDIA_CORRECTED);
      Run without = check("--fail-on", failOn, input);
      assertEquals(wrong ? 1 : 0, without.code(), without.out());
      assertEquals(without.code(), check("--fail-on", failOn, "--fix", "out", input).code());
    }

    @Test
    void theExitCodeIsTheSameWhenNothingWasLoaded() throws IOException {
      String missing = server.uri("/missing.m3u8").toString();
      Run r = check("--fix", "out", missing);
      assertEquals(check(missing).code(), r.code());
      assertEquals("", r.out());
      assertEquals(Map.of(), files());
    }
  }

  // ------------------------------------------------------------------ nothing written

  @Nested
  class NothingWritten {

    /** The second one is wrong, but only a person knows the right BANDWIDTH. */
    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-STREAM-INF:BANDWIDTH=1000,CODECS=\"mp4a.40.2\"", "#EXT-X-STREAM-INF:CODECS=\"mp4a.40.2\""})
    void withoutAnythingToCorrect(String variant) throws IOException {
      String input = local("in/master.m3u8", lines("#EXTM3U", variant, "v.m3u8"));
      local("in/v.m3u8", MEDIA_CORRECTED);
      Map<String, String> before = files();
      JsonNode j = json("--fix", "out", input);
      assertTrue(j.path("fixes").isArray() && j.path("fixes").isEmpty(), j.path("fixes").toString());
      assertTrue(j.path("notes").toString().contains(NOTHING), j.path("notes").toString());

      Run text = check("--fix", "out", input);
      assertFalse(text.out().contains("Corrected"), text.out());
      assertTrue(text.out().replaceAll("\\s+", " ").contains(NOTHING), text.out());
      assertEquals(before, files());
      assertFalse(Files.exists(work.resolve("out")));
    }

    private void assertRefused(String folder, String input, String message) throws IOException {
      Map<String, String> before = files();
      Run r = check("--fix", folder, "--json", work.resolve("report.json").toString(), input);
      assertEquals(2, r.code(), r.err());
      assertEquals("", r.out());
      assertEquals(1, r.err().lines().count(), r.err());
      assertTrue(r.err().startsWith("hls-analyzer: --fix: "), r.err());
      assertTrue(r.err().contains(message), r.err());
      assertEquals(before, files(), "no corrected playlist and no report");
    }

    @Test
    void overAnOriginal() throws IOException {
      String input = local("in/main/master.m3u8", MASTER);
      local("in/main/v1/v.m3u8", MEDIA);
      local("in/audio/a.m3u8", MEDIA);
      assertRefused("in", input, "is one of the playlists that were checked. Give --fix another folder");
      assertRefused(work.resolve("in").toString(), input, "is one of the playlists that were checked.");
    }

    @Test
    void whenTheFolderIsAFile() throws IOException {
      String input = local("in/a.m3u8", MEDIA);
      local("notes.txt", "keep me");
      assertRefused("notes.txt", input, "notes.txt");
    }
  }

  // ------------------------------------------------------------------ --redact

  @Nested
  class Redact {

    private static final String SECRET = "fake" + "-value-" + "7d1e";

    @ParameterizedTest
    @ValueSource(strings = {"text", "json", "markdown", "html", "sarif", "junit"})
    void hidesTheTokensInTheLines(String format) throws IOException {
      String media = MEDIA.replace("my video.ts", "my video.ts?token=" + SECRET);
      server.playlist("/a.m3u8", media);
      String url = server.uri("/a.m3u8") + "?token=" + SECRET;
      Run r = check("--redact", "--fix", "out", "-f", format, url);
      assertFalse((r.out() + r.err()).contains(SECRET), r.out() + r.err());
      assertEquals(media.replace("my video", "my%20video") + "#EXT-X-ENDLIST\n", files().get("out/a.m3u8"), "the file still works");
    }

    @Test
    void keepsTheRestOfTheLines() throws IOException {
      server.playlist("/a.m3u8", MEDIA.replace("my video.ts", "my video.ts?token=" + SECRET + "&n=1"));
      String url = server.uri("/a.m3u8").toString();
      assertTrue(json("--fix", "out", url).toString().contains(SECRET), "without --redact, the report shows it");
      JsonNode change = json("--redact", "--fix", "out", url).path("fixes").get(0).path("changes").get(0);
      assertEquals("my video.ts?token=REDACTED&n=1", change.path("before").asText());
      assertEquals("my%20video.ts?token=REDACTED&n=1", change.path("after").asText());
    }

    /** Some servers put the token in the path, which is where the name of the file comes from. */
    @ParameterizedTest
    @ValueSource(strings = {"text", "json"})
    void hidesTheTokensInTheNamesOfFiles(String format) throws IOException {
      String path = "/sig=" + SECRET + "/v.m3u8";
      server.playlist("/m.m3u8", lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1000,CODECS=\"mp4a.40.2\"", path.substring(1)))
          .playlist(path, MEDIA);
      String url = server.uri("/m.m3u8").toString();
      Run without = check("--redact", "-f", format, url);
      assertFalse(without.out().contains(SECRET), without.out());
      Run r = check("--redact", "--fix", "out", "-f", format, url);
      assertEquals(1, files().size(), files().keySet().toString());
      assertFalse((r.out() + r.err()).contains(SECRET), r.out() + r.err());
    }
  }

  // ------------------------------------------------------------------ --explain

  @Test
  void explainSaysWhatCanBeCorrected() {
    String line = "--fix DIR can correct this where only one correction makes sense.";
    List<String> said = new ArrayList<>();
    for (CheckCatalog.Check c : CheckCatalog.get().all()) {
      Run r = run("--explain", c.code());
      assertEquals(0, r.code(), r.err());
      if (r.out().contains("--fix")) {
        said.add(c.code());
        assertEquals(line, r.out().lines().toList().get(2), r.out());
      }
    }
    assertEquals(Fixer.CODES.stream().sorted().toList(), said.stream().sorted().toList());
  }

  @Test
  void theBrokenFixturesGetBetter() throws IOException {
    for (String resource : List.of("playlists/media-broken.m3u8", "playlists/master-broken.m3u8")) {
      String folder = resource.replaceAll("\\W", "-");
      JsonNode before = json("--variants", "none", "--fix", folder, Fixtures.path(resource).toString());
      String file = before.path("fixes").get(0).path("file").asText();
      JsonNode after = json("--variants", "none", work.resolve(file).toString());
      assertTrue(after.path("counts").path("errors").asInt() < before.path("counts").path("errors").asInt(), after.toString());
    }
  }
}
