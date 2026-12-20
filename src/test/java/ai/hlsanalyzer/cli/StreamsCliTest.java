package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.StreamList;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;

/** {@code --streams} through the command line. */
class StreamsCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String SECRET = "s3cret";

  private static final String CLEAN = lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6", "#EXT-X-PLAYLIST-TYPE:VOD",
      "#EXTINF:6.0,", "a.ts", "#EXTINF:6.0,", "b.ts", "#EXTINF:6.0,", "c.ts", "#EXTINF:6.0,", "d.ts", "#EXT-X-ENDLIST");
  private static final String WITH_ERROR = CLEAN.replaceFirst("#EXTINF:6.0", "#EXTINF:9.0");
  private static final String WITH_WARNING = CLEAN.replace("#EXT-X-ENDLIST\n", "");
  private static final String WITH_INFO = CLEAN.replaceFirst("#EXTINF", "#EXT-X-CUSTOM:1\n#EXTINF");

  @TempDir
  Path temp;

  /** One level down, so that a file that escapes from it is still found, and deleted. */
  private Path work;
  private TestServer server;

  private record Run(int code, String out, String err) {
    JsonNode json() throws IOException {
      assertFalse(out.isEmpty(), err);
      return JSON.readTree(out);
    }
  }

  @BeforeEach
  void start() throws IOException {
    work = Files.createDirectories(temp.resolve("one/work"));
    server = TestServer.start();
    server.playlist("/clean.m3u8", CLEAN).playlist("/error.m3u8", WITH_ERROR).playlist("/warning.m3u8", WITH_WARNING)
        .playlist("/info.m3u8", WITH_INFO);
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private Run run(Map<String, String> env, String stdin, String... args) {
    Main main = new Main();
    main.env = env;
    main.workingDir = work;
    main.stdin = stdin == null ? InputStream.nullInputStream() : new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8));
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("--no-ai", "--segments", "0"));
    all.addAll(List.of(args));
    return new Run(cl.execute(all.toArray(String[]::new)), out.toString(), err.toString());
  }

  /** Checks a list with these lines, where {@code @} at the beginning is the address of the server. */
  private Run check(List<String> list, String... args) throws IOException {
    Files.writeString(work.resolve("list.txt"), String.join("\n", list).replaceAll("(?m)^@", server.base()));
    List<String> all = new ArrayList<>(List.of("--streams", "list.txt"));
    all.addAll(List.of(args));
    return run(Map.of(), null, all.toArray(String[]::new));
  }

  /** "name status [codes]" of every stream in the report. */
  private static List<String> summary(JsonNode report) {
    List<String> out = new ArrayList<>();
    report.path("streams").forEach(s -> out.add(s.path("name").asText() + " " + s.path("report").path("status").asText("GONE") + " "
        + s.path("report").path("findings").findValuesAsText("code")));
    return out;
  }

  private Map<String, String> files() throws IOException {
    try (Stream<Path> all = Files.walk(temp)) {
      Map<String, String> out = new java.util.TreeMap<>();
      for (Path p : all.filter(Files::isRegularFile).toList()) {
        out.put(work.relativize(p).toString().replace('\\', '/'), Files.readString(p));
      }
      return out;
    }
  }

  // ------------------------------------------------------------------ the result

  @Nested
  class Result {

    @Test
    void everyStreamHasItsOwnFindings() throws IOException {
      Run r = check(List.of("@/error.m3u8 Error", "@/clean.m3u8 Clean", "@/none.m3u8 None", "@/warning.m3u8 Warning", "@/info.m3u8 Info"),
          "-f", "json");
      JsonNode j = r.json();
      assertEquals(List.of("Error FAIL [EXTINF_EXCEEDS_TARGET]", "Clean OK []", "None GONE []", "Warning WARN [VOD_WITHOUT_ENDLIST]",
          "Info OK [UNKNOWN_TAG]"), summary(j));
      assertEquals(JSON.readTree("{\"streams\":5,\"ok\":2,\"warn\":1,\"fail\":1,\"notLoaded\":1}"), j.path("totals"));
      assertEquals(JSON.readTree("{\"errors\":1,\"warnings\":1,\"info\":1}"), j.path("counts"));
      assertEquals(server.base() + "/none.m3u8", j.path("streams").get(2).path("url").asText());
      assertEquals("HTTP 404", j.path("streams").get(2).path("error").asText());
      assertEquals(1, r.code());
    }

    /** The first stream gets its answer when all the others have theirs. */
    @Test
    void theOrderInWhichStreamsFinishDoesntMatter() throws IOException {
      CountDownLatch others = new CountDownLatch(3);
      server.route("/slow.m3u8", ex -> {
        try {
          assertTrue(others.await(20, TimeUnit.SECONDS), "the streams aren't checked at the same time");
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        TestServer.send(ex, 200, "application/vnd.apple.mpegurl", WITH_ERROR.getBytes(StandardCharsets.UTF_8));
      });
      for (String name : List.of("clean", "warning", "info")) {
        String body = Map.of("clean", CLEAN, "warning", WITH_WARNING, "info", WITH_INFO).get(name);
        server.route("/" + name + ".m3u8", ex -> {
          TestServer.send(ex, 200, "application/vnd.apple.mpegurl", body.getBytes(StandardCharsets.UTF_8));
          others.countDown();
        });
      }
      JsonNode j = check(List.of("@/slow.m3u8 Slow", "@/clean.m3u8 Clean", "@/warning.m3u8 Warning", "@/info.m3u8 Info"), "-j", "4", "-f",
          "json").json();
      assertEquals(List.of("Slow FAIL [EXTINF_EXCEEDS_TARGET]", "Clean OK []", "Warning WARN [VOD_WITHOUT_ENDLIST]", "Info OK [UNKNOWN_TAG]"),
          summary(j));
      j.path("streams").forEach(s -> assertEquals(server.base() + "/" + s.path("name").asText().toLowerCase(Locale.ROOT) + ".m3u8",
          s.path("url").asText()));
    }

    @Test
    void manyStreamsAndNoneIsLostOrMixedUp() throws IOException {
      List<String> list = new ArrayList<>();
      List<String> expected = new ArrayList<>();
      for (int i = 0; i < 120; i++) {
        String kind = List.of("clean", "error", "warning", "none").get(i % 4);
        list.add("@/" + kind + ".m3u8?id=" + i + " S" + i);
        expected.add("S" + i + List.of(" OK []", " FAIL [EXTINF_EXCEEDS_TARGET]", " WARN [VOD_WITHOUT_ENDLIST]", " GONE []").get(i % 4));
      }
      JsonNode j = check(list, "-j", "16", "-f", "json").json();
      assertEquals(expected, summary(j));
      assertEquals(JSON.readTree("{\"streams\":120,\"ok\":30,\"warn\":30,\"fail\":30,\"notLoaded\":30}"), j.path("totals"));
      for (int i = 0; i < 120; i++) {
        assertTrue(j.path("streams").get(i).path("url").asText().endsWith("?id=" + i));
      }
    }

    @Test
    void noMoreStreamsAtTheSameTimeThanJobs() throws IOException {
      AtomicInteger now = new AtomicInteger();
      AtomicInteger most = new AtomicInteger();
      server.route("/busy.m3u8", ex -> {
        most.accumulateAndGet(now.incrementAndGet(), Math::max);
        try {
          Thread.sleep(20);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        now.decrementAndGet();
        TestServer.send(ex, 200, "application/vnd.apple.mpegurl", CLEAN.getBytes(StandardCharsets.UTF_8));
      });
      check(IntStream.range(0, 12).mapToObj(i -> "@/busy.m3u8?" + i).toList(), "-j", "3", "-q");
      assertTrue(most.get() <= 3, "at the same time: " + most);
      assertEquals(12, server.requests("/busy.m3u8").size());
    }

    @Test
    void oneThatFailsDoesntStopTheOthers() throws IOException {
      server.route("/hangs.m3u8", server.hang()).route("/broken.m3u8", TestServer.text(500, "text/plain", "no"))
          .route("/page.m3u8", TestServer.text(200, "text/html", "<html>Please log in</html>"));
      JsonNode j = check(List.of("@/hangs.m3u8 Hangs", "@/broken.m3u8 Broken", "@/page.m3u8 Page", "missing.m3u8 File",
          "http://127.0.0.1:1/x.m3u8 Port", "@/clean.m3u8 Clean"), "--timeout", "1", "-f", "json").json();
      List<String> status = summary(j).stream().map(s -> s.replaceAll(" \\[.*", "")).toList();
      assertEquals(List.of("Hangs GONE", "Broken GONE", "Page FAIL", "File GONE", "Port GONE", "Clean OK"), status);
      j.path("streams").forEach(s -> assertTrue(s.has("report") != s.has("error"), s.toString()));
      j.path("streams").forEach(s -> assertFalse(s.path("error").asText("x").isBlank(), "no reason: " + s));
    }

    @Test
    void masterPlaylistsWithEqualFileNamesKeepTheirFindings() throws IOException {
      for (String s : List.of("a", "b")) {
        server.playlist("/" + s + "/master.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:3",
            "#EXT-X-STREAM-INF:BANDWIDTH=100000,CODECS=\"mp4a.40.2\"", "v.m3u8"));
      }
      server.playlist("/a/v.m3u8", CLEAN).playlist("/b/v.m3u8", WITH_ERROR);
      JsonNode streams = check(List.of("@/a/master.m3u8 A", "@/b/master.m3u8 B"), "-f", "json").json().path("streams");
      assertFalse(streams.get(0).path("report").path("findings").findValuesAsText("code").contains("EXTINF_EXCEEDS_TARGET"));
      JsonNode finding = streams.get(1).path("report").path("findings").get(0);
      assertEquals("EXTINF_EXCEEDS_TARGET " + server.base() + "/b/v.m3u8", finding.path("code").asText() + " " + finding.path("source").asText());
    }

    @Test
    void repeatedAddressesAreLoadedOnceAndMentioned() throws IOException {
      JsonNode j = check(List.of("@/clean.m3u8 One", "@/clean.m3u8 Two"), "-f", "json").json();
      assertEquals(List.of("One OK []"), summary(j));
      assertEquals("[\"1 address is in the list more than once and checked once.\"]", j.path("notes").toString());
      assertEquals(1, server.requests("/clean.m3u8").size());
    }

    @Test
    void recordingsCanBeInTheList() throws IOException {
      new Har().playlist("https://cdn.example.com/live.m3u8", WITH_ERROR.split("\n")).write(work.resolve("session.har"));
      JsonNode j = check(List.of("session.har Recorded", "@/clean.m3u8 Clean"), "-f", "json").json();
      assertTrue(summary(j).get(0).startsWith("Recorded FAIL [EXTINF_EXCEEDS_TARGET"), summary(j).toString());
      assertEquals("https://cdn.example.com/live.m3u8", j.path("streams").get(0).path("url").asText());
    }

    /** All the formats in one run, each complete and well formed. */
    @Test
    void everyFormatAtOnce() throws Exception {
      Run r = check(List.of("@/error.m3u8 Error", "@/none.m3u8 None", "@/clean.m3u8 Clean"), "-q", "-f", "markdown", "-o", "r.md", "--json",
          work.resolve("r.json").toString(), "--sarif", work.resolve("r.sarif").toString(), "--junit", work.resolve("r.xml").toString(),
          "--html", work.resolve("r.html").toString(), "-o", work.resolve("r.md").toString());
      assertEquals(new Run(1, "", ""), r);
      assertEquals(List.of("Error FAIL [EXTINF_EXCEEDS_TARGET]", "None GONE []", "Clean OK []"), summary(JSON.readTree(files().get("r.json"))));
      JsonNode results = JSON.readTree(files().get("r.sarif")).path("runs").get(0).path("results");
      assertEquals(List.of("EXTINF_EXCEEDS_TARGET"), results.findValuesAsText("ruleId"));
      Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(work.resolve("r.xml").toFile());
      assertEquals("1 1", d.getDocumentElement().getAttribute("failures") + " " + d.getDocumentElement().getAttribute("errors"));
      for (String name : List.of("Error", "None", "Clean")) {
        assertTrue(files().get("r.md").contains("| " + name + " |"), files().get("r.md"));
        assertTrue(files().get("r.html").contains("<strong>" + name + "</strong>"), files().get("r.html"));
      }
    }
  }

  // ------------------------------------------------------------------ exit codes

  @ParameterizedTest
  @CsvSource({
      "clean,                  error,   0",
      "clean info,             warning, 0",
      "clean info,             info,    1",
      "clean warning,          error,   0",
      "clean warning,          warning, 1",
      "clean error,            error,   1",
      "clean none,             error,   3",
      "none none2,             info,    3",
      "warning none,           error,   3",
      "warning none,           warning, 1",
      "error none,             error,   1",
      "none error,             error,   1"})
  void exitCode(String streams, String failOn, int expected) throws IOException {
    List<String> list = Stream.of(streams.split(" ")).map(s -> "@/" + s + ".m3u8 " + s).toList();
    assertEquals(expected, check(list, "--fail-on", failOn).code());
  }

  @Test
  void ignoredFindingsDontCount() throws IOException {
    Run r = check(List.of("@/error.m3u8 Error", "@/clean.m3u8 Clean"), "--ignore", "EXTINF_*", "-f", "json");
    assertEquals(0, r.code());
    assertEquals(JSON.readTree("{\"streams\":2,\"ok\":2,\"warn\":0,\"fail\":0,\"notLoaded\":0}"), r.json().path("totals"));
  }

  // ------------------------------------------------------------------ the list

  @Nested
  class TheList {

    @Test
    void pathsStartAtTheFolderOfTheList() throws IOException {
      Files.createDirectories(work.resolve("lists"));
      Files.writeString(work.resolve("lists/a.m3u8"), WITH_ERROR);
      Files.writeString(work.resolve("a.m3u8"), CLEAN);
      Files.writeString(work.resolve("lists/list.txt"), "a.m3u8 One\n");
      assertEquals(List.of("One FAIL [EXTINF_EXCEEDS_TARGET]"), summary(run(Map.of(), null, "--streams", "lists/list.txt", "-f", "json").json()));
      // From stdin, there is no such folder.
      assertEquals(List.of("One OK []"), summary(run(Map.of(), "a.m3u8 One\n", "--streams", "-", "-f", "json").json()));
    }

    @Test
    void channelList() throws IOException {
      JsonNode j = check(List.of("#EXTM3U", "#EXTINF:-1 group-title=\"a, b\",Canal d\u00e9j\u00e0 vu", "@/error.m3u8", "#EXTINF:-1,\u043f\u043e\u0442\u0456\u043a",
          "@/clean.m3u8"), "-f", "json").json();
      assertEquals(List.of("Canal d\u00e9j\u00e0 vu FAIL [EXTINF_EXCEEDS_TARGET]", "\u043f\u043e\u0442\u0456\u043a OK []"), summary(j));
    }

    @Test
    void anHlsPlaylistInPlaceOfAListSaysWhatToDo() throws IOException {
      Files.writeString(work.resolve("master.m3u8"), CLEAN);
      Run r = run(Map.of(), null, "--streams", "master.m3u8");
      assertEquals(2, r.code());
      assertEquals("", r.out());
      assertTrue(r.err().contains("HLS playlist") && r.err().contains("Without --streams"), r.err());
    }

    @ParameterizedTest
    @CsvSource({"none.txt, no such file", "., cannot read", "empty.txt, no streams in it", "bad.txt, line 2 is not a valid URL or path"})
    void thatCantBeUsedIsAUsageError(String file, String why) throws IOException {
      Files.writeString(work.resolve("empty.txt"), "# nothing\n");
      Files.writeString(work.resolve("bad.txt"), server.base() + "/clean.m3u8\nhttp://\n");
      Run r = run(Map.of(), null, "--streams", file);
      assertEquals(2, r.code(), r.err());
      assertTrue(r.err().startsWith("hls-analyzer: --streams: ") && r.err().contains(why), r.err());
      assertEquals(1, r.err().lines().count(), r.err());
      assertEquals(List.of(), server.requests());
    }

    @Test
    void whatDoesntGoTogetherIsRefusedBeforeAnythingIsLoaded() throws IOException {
      String url = server.base() + "/clean.m3u8";
      for (String[] args : new String[][] {{url}, {"--compare", url}, {"--stream", "x"}, {"--mcp"}, {"--content"}, {"--watch", "soon"}}) {
        Run r = check(List.of("@/clean.m3u8"), args);
        assertEquals(2, r.code(), String.join(" ", args) + ": " + r.err());
        assertEquals("", r.out());
      }
      assertEquals(List.of(), server.requests());
    }
  }

  // ------------------------------------------------------------------ headers

  @Nested
  class Headers {

    private static final String HEADER = "Authorization: Bearer " + SECRET;

    @Test
    void goToTheHostOfTheStreamsAndToNoOther() throws IOException {
      try (TestServer other = TestServer.start()) {
        other.playlist("/moved.m3u8", CLEAN).playlist("/v.m3u8", CLEAN);
        server.route("/redirect.m3u8", TestServer.redirect(302, other.base() + "/moved.m3u8"));
        server.playlist("/master.m3u8", lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=100000,CODECS=\"mp4a.40.2\"", other.base() + "/v.m3u8",
            "#EXT-X-STREAM-INF:BANDWIDTH=200000,CODECS=\"mp4a.40.2\"", "clean.m3u8"));
        List<String> list = List.of("@/redirect.m3u8 Redirected", "@/master.m3u8 Master", "@/error.m3u8 Error", "@/none.m3u8 None");
        for (String format : List.of("text", "json", "markdown", "html", "sarif", "junit")) {
          Run r = check(list, "-H", HEADER, "-f", format);
          assertFalse((r.out() + r.err()).contains(SECRET), format + ":\n" + r.out() + r.err());
        }
        assertEquals(0, other.requests().stream().filter(r -> r.toString().contains(SECRET)).count());
        assertTrue(other.requests().size() >= 12, "both were loaded from the other host");
        assertTrue(server.requests().stream().allMatch(r -> ("Bearer " + SECRET).equals(r.header("Authorization"))));
      }
    }

    @Test
    void theEnvironmentVariableToo() throws IOException {
      Files.writeString(work.resolve("list.txt"), server.base() + "/clean.m3u8\n" + server.base() + "/info.m3u8\n");
      Run r = run(Map.of("HLS_HEADERS", "\n" + HEADER + "\n\n"), null, "--streams", "list.txt");
      assertEquals(0, r.code(), r.err());
      assertFalse((r.out() + r.err()).contains(SECRET));
      assertEquals(2, server.requests().stream().filter(q -> ("Bearer " + SECRET).equals(q.header("Authorization"))).count());
    }

    @Test
    void streamsOnSeveralHostsAreRefusedBeforeAnythingIsSent() throws IOException {
      try (TestServer other = TestServer.start()) {
        for (String second : List.of(other.base() + "/a.m3u8", "http://localhost:" + server.port() + "/a.m3u8", "https://127.0.0.1:" + server.port()
            + "/a.m3u8", "file.m3u8")) {
          Run r = check(List.of("@/clean.m3u8", second), "-H", HEADER);
          assertEquals(2, r.code(), second);
          assertTrue(r.err().contains("--header"), r.err());
          assertFalse((r.out() + r.err()).contains(SECRET), r.err());
        }
        assertEquals(List.of(), server.requests());
        assertEquals(List.of(), other.requests());
      }
    }

    @Test
    void severalHostsAreFineWithoutHeaders() throws IOException {
      try (TestServer other = TestServer.start()) {
        other.playlist("/a.m3u8", CLEAN);
        assertEquals(0, check(List.of("@/clean.m3u8", other.base() + "/a.m3u8")).code());
      }
    }
  }

  // ------------------------------------------------------------------ --fix

  @Nested
  class Fix {

    /** Playlist n has a file name with a space and n in it, which is what gets corrected. */
    private List<String> numbered(List<String> names) {
      List<String> list = new ArrayList<>();
      for (int i = 0; i < names.size(); i++) {
        server.playlist("/" + i + "/a.m3u8", CLEAN.replace("a.ts", "video " + i + ".ts"));
        list.add("@/" + i + "/a.m3u8 " + names.get(i));
      }
      return list;
    }

    private void assertEachHasItsOwn(List<String> names) throws IOException {
      Map<String, String> before = files();
      JsonNode streams = check(numbered(names), "--fix", "out", "-f", "json").json().path("streams");
      assertEquals(names.size(), streams.size());
      for (int i = 0; i < names.size(); i++) {
        JsonNode fixes = streams.get(i).path("report").path("fixes");
        assertEquals(1, fixes.size(), streams.get(i).toString());
        String text = Files.readString(work.resolve(fixes.get(0).path("file").asText()));
        assertTrue(text.contains("video%20" + i + ".ts"), streams.get(i).path("name") + " has the playlist of another stream:\n" + text);
      }
      List<String> written = files().keySet().stream().filter(f -> !before.containsKey(f) && !f.equals("list.txt")).toList();
      assertEquals(names.size(), written.size(), written.toString());
      assertTrue(written.stream().allMatch(f -> f.matches("out/[^/]+/a\\.m3u8")), written.toString());
    }

    @Test
    void streamsWithTheSameNameHaveTheirOwnFolders() throws IOException {
      assertEachHasItsOwn(List.of("News", "News", "news", "News (2)", "News-2", "NEWS!", "N\u00e9ws", "\u043f\u043e\u0442\u0456\u043a",
          "\u0444\u0456\u043b\u044c\u043c", "stream"));
    }

    @Test
    void aNameCantLeaveTheFolder() throws IOException {
      assertEachHasItsOwn(List.of("../../evil", "..", ".", "/etc/evil", "C:\\evil", "a/../../b", "..\\..\\evil", "~", "-rf", "$(touch x)",
          "a\u202e/..", "..%2f..%2fevil", "x".repeat(300), ".git", "\u2025/evil"));
    }

    @Test
    void foldersAreUniqueAndSafe() {
      List<String> names = List.of("a", "A", "a-2", "a 2", "...", "---", "", "a/b", "a\\b", "a:b", "\u0000", "..a..", "COM1.");
      List<String> folders = ListCheck.folders(names.stream().map(n -> new StreamList.Entry(n, URI.create("x:y"))).toList());
      assertEquals(names.size(), new HashSet<>(folders.stream().map(f -> f.toLowerCase(Locale.ROOT)).toList()).size(), folders.toString());
      folders.forEach(f -> assertTrue(f.matches("[A-Za-z0-9_][A-Za-z0-9._-]*") && !f.endsWith("."), folders.toString()));
    }

    @Test
    void streamsWithNothingToCorrectGetNoFolder() throws IOException {
      check(List.of("@/clean.m3u8 Clean", "@/none.m3u8 None"), "--fix", "out");
      assertFalse(Files.exists(work.resolve("out")));
    }
  }

  // ------------------------------------------------------------------ --baseline

  @Nested
  class OnlyWhatIsNew {

    private Run again(List<String> list) throws IOException {
      return check(list, "--baseline", work.resolve("known.json").toString(), "-f", "json");
    }

    private void remember(List<String> list) throws IOException {
      check(list, "--json", work.resolve("known.json").toString(), "--redact");
      assertTrue(Files.exists(work.resolve("known.json")));
    }

    @Test
    void theSecondRunHasOnlyTheNewFindingsOfEachStream() throws IOException {
      List<String> list = List.of("@/error.m3u8 Error", "@/clean.m3u8 Clean", "@/warning.m3u8 Warning");
      remember(list);
      Run same = again(list);
      assertEquals(0, same.code(), same.out());
      assertEquals(List.of("Error OK []", "Clean OK []", "Warning OK []"), summary(same.json()));

      server.playlist("/clean.m3u8", WITH_ERROR);
      Run worse = again(List.of("@/warning.m3u8 Warning", "@/clean.m3u8 Clean", "@/error.m3u8 Error", "@/info.m3u8 New"));
      assertEquals(1, worse.code());
      assertEquals(List.of("Warning OK []", "Clean FAIL [EXTINF_EXCEEDS_TARGET]", "Error OK []", "New OK [UNKNOWN_TAG]"), summary(worse.json()));
    }

    /** One address for all channels, and the query says which. */
    private void channels(String first, String second) {
      server.route("/live.m3u8", ex -> TestServer.send(ex, 200, "application/vnd.apple.mpegurl",
          ("channel=1".equals(ex.getRequestURI().getQuery()) ? first : second).getBytes(StandardCharsets.UTF_8)));
    }

    private static final List<String> CHANNELS = List.of("@/live.m3u8?channel=1 One", "@/live.m3u8?channel=2 Two");

    @Test
    void whatIsKnownStaysKnownWhenStreamsDifferOnlyInTheirQuery() throws IOException {
      channels(WITH_ERROR, CLEAN);
      remember(CHANNELS);
      Run same = again(CHANNELS);
      assertEquals(List.of("One OK []", "Two OK []"), summary(same.json()), "nothing has changed");
      assertEquals(0, same.code());
    }

    @Test
    void aNewErrorIsntHiddenByThatOfAStreamWithAnotherQuery() throws IOException {
      channels(CLEAN, WITH_ERROR);
      remember(CHANNELS);
      channels(WITH_ERROR, WITH_ERROR);
      Run worse = again(CHANNELS);
      assertEquals(List.of("One FAIL [EXTINF_EXCEEDS_TARGET]", "Two OK []"), summary(worse.json()), "the error of One is new");
      assertEquals(1, worse.code());
    }

    /** The report has the address after the redirect, and the list the one before. */
    @Test
    void aStreamBehindARedirectIsFoundByItsAddressWhenItHasANewName() throws IOException {
      server.route("/start.m3u8", TestServer.redirect(302, "/error.m3u8"));
      remember(List.of("@/start.m3u8 Old name"));
      Run same = again(List.of("@/start.m3u8 New name"));
      assertEquals(List.of("New name OK []"), summary(same.json()), "only the name has changed");
    }

    @Test
    void aReportOfOneStreamIsRefused() throws IOException {
      run(Map.of(), null, "--json", work.resolve("known.json").toString(), server.base() + "/error.m3u8");
      Run r = again(List.of("@/error.m3u8"));
      assertEquals(2, r.code());
      assertTrue(r.err().contains("--baseline") && r.err().contains("--streams"), r.err());
    }
  }

  // ------------------------------------------------------------------ progress

  @Test
  void progressCountsAndNamesTheStreams() throws IOException {
    Run r = check(List.of("@/error.m3u8 Error", "@/none.m3u8 None", "@/clean.m3u8 Clean"), "-j", "1");
    assertEquals(List.of("· [1/3] Error: FAIL, 1 error(s), 0 warning(s), 0 info", "· [2/3] None: not loaded, HTTP 404", "· [3/3] Clean: OK"),
        r.err().lines().toList());
    assertEquals("", check(List.of("@/error.m3u8 Error", "@/none.m3u8 None"), "-q").err());
  }

  @Test
  void watchSaysWhichStreamAnEventIsAbout() throws IOException {
    String live = lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:1", "#EXT-X-MEDIA-SEQUENCE:10", "#EXTINF:1.0,", "10.ts",
        "#EXTINF:1.0,", "11.ts", "#EXTINF:1.0,", "12.ts");
    TestServer.Handler first = TestServer.text(200, "application/vnd.apple.mpegurl", live);
    // For the analysis, for the beginning of the watch, and then the one that went back.
    server.route("/back.m3u8", TestServer.sequence(first, first, TestServer.text(200, "application/vnd.apple.mpegurl",
        live.replace("SEQUENCE:10", "SEQUENCE:5")))).route("/still.m3u8", first);
    Run r = check(List.of("@/still.m3u8 Still", "@/back.m3u8 Back"), "--watch", "3s", "-f", "json");
    List<String> events = r.err().lines().filter(l -> l.contains("MEDIA_SEQUENCE_REGRESSED")).toList();
    assertEquals(1, events.size(), r.err());
    assertTrue(events.get(0).matches("· Back: \\d\\d:\\d\\d:\\d\\d ERROR MEDIA_SEQUENCE_REGRESSED, .*"), events.get(0));
    assertTrue(summary(r.json()).get(1).contains("MEDIA_SEQUENCE_REGRESSED"), summary(r.json()).toString());
    assertFalse(summary(r.json()).get(0).contains("MEDIA_SEQUENCE_REGRESSED"), summary(r.json()).toString());
  }

  // ------------------------------------------------------------------ safety

  @Nested
  class Safety {

    @ParameterizedTest
    @ValueSource(strings = {"text", "json", "markdown", "html", "sarif", "junit"})
    void aNameCantControlTheTerminal(String format) throws IOException {
      String evil = "\u001b]0;owned\u0007\u001b[2J\u009bname";
      Run r = check(List.of("@/error.m3u8 " + evil, "@/none.m3u8 " + evil), "-f", format);
      // JSON has U+009B as it is, also in the report of one stream.
      int from = format.equals("json") ? 0xa0 : 0x7f;
      assertFalse(r.out().codePoints().anyMatch(c -> (c < 0x20 && c != '\n' && c != '\r') || (c >= from && c < 0xa0)), r.out());
      assertFalse(r.err().codePoints().anyMatch(c -> (c < 0x20 && c != '\n' && c != '\r') || (c >= 0x7f && c < 0xa0)), r.err());
    }

    private List<String> withCredentials() {
      String akamai = "/hdnts=exp=1~acl=*~hmac=" + SECRET + "/c.m3u8";
      server.playlist("/token=" + SECRET + "/b.m3u8", WITH_ERROR.replace("a.ts", "my a.ts?token=" + SECRET)).playlist(akamai, WITH_ERROR);
      return List.of("http://user:" + SECRET + "@127.0.0.1:" + server.port() + "/error.m3u8?token=" + SECRET,
          "http://user:" + SECRET + "@127.0.0.1:" + server.port() + "/none.m3u8?token=" + SECRET,
          "@/token=" + SECRET + "/b.m3u8", "@" + akamai, "@/token=" + SECRET + "/none.m3u8", "http://127.0.0.1:1/x.m3u8?sig=" + SECRET,
          "@/none.m3u8?token=" + SECRET + " Named", "token=" + SECRET + "/file.m3u8");
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "json", "markdown", "html", "sarif", "junit"})
    void redactHidesCredentialsInEveryFormatAndInTheProgress(String format) throws IOException {
      Run r = check(withCredentials(), "--redact", "-f", format);
      assertFalse(r.out().isEmpty(), r.err());
      for (String text : List.of(r.out(), r.err())) {
        assertEquals("", text.lines().filter(l -> l.contains(SECRET)).collect(Collectors.joining("\n")));
      }
    }

    /** The folder of a stream without a name is made from its address, and the report says where the files are. */
    @ParameterizedTest
    @ValueSource(strings = {"text", "json", "html"})
    void redactHidesCredentialsInTheFoldersOfFix(String format) throws IOException {
      Run r = check(withCredentials(), "--redact", "--fix", "out", "-f", format);
      assertFalse(r.out().isEmpty(), r.err());
      assertEquals("", (r.out() + r.err()).lines().filter(l -> l.contains(SECRET)).collect(Collectors.joining("\n")));
    }

    /** Without its end, a token isn't recognized any more, so it has to be hidden before the name is cut. */
    @Test
    void redactHidesATokenInThePathThatIsTooLongForAName() throws IOException {
      java.util.function.UnaryOperator<String> encode = s -> java.util.Base64.getUrlEncoder().withoutPadding()
          .encodeToString(s.getBytes(StandardCharsets.UTF_8));
      String claims = encode.apply("{\"sub\":\"viewer-1234567890\",\"exp\":1800000000,\"scope\":\"live\"}");
      String token = encode.apply("{\"alg\":\"HS256\",\"typ\":\"JWT\"}") + "." + claims + "." + encode.apply("not a signature");
      server.playlist("/" + token + "/a.m3u8", WITH_ERROR);
      Run r = check(List.of("@/" + token + "/a.m3u8"), "--redact", "-f", "json");
      assertTrue(r.json().path("streams").get(0).path("url").asText().endsWith("/REDACTED/a.m3u8"), r.out());
      assertFalse(r.out().contains(claims.substring(0, 20)), "name: " + r.json().path("streams").get(0).path("name"));
      assertFalse(r.err().contains(claims.substring(0, 20)), r.err());
    }

    @Test
    void withoutRedactDefaultNamesStillHaveNoQueryAndNoUserInfo() throws IOException {
      JsonNode streams = check(withCredentials(), "-f", "json").json().path("streams");
      assertEquals("127.0.0.1:" + server.port() + "/error.m3u8", streams.get(0).path("name").asText());
      assertEquals("127.0.0.1:" + server.port() + "/none.m3u8", streams.get(1).path("name").asText());
      assertEquals("127.0.0.1:1/x.m3u8", streams.get(5).path("name").asText());
    }
  }
}
