package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Dialogs;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code --subtitles} through the command line: a stream where somebody has uploaded the French text as the German one. */
class SubtitlesCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String TOKEN = "abcdef0123456789abcdef";
  private static final String FINDING = "The subtitles \"Deutsch\" (de) are in French, but LANGUAGE says German.";
  private static final String NONE = "--subtitles: the stream has no subtitle playlists. Closed captions inside of the video aren't read.";
  private static final String VIDEO = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nv.ts\n#EXT-X-ENDLIST\n";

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

  // ---------------------------------------------------------------- a stream

  /** One file with a sentence every 4 s. */
  private static String webVtt(String language) {
    StringBuilder b = new StringBuilder("WEBVTT\n\n");
    int t = 0;
    for (String sentence : Dialogs.in(language).split("(?<=[.?!]) ")) {
      b.append(String.format("00:%02d:%02d.000 --> 00:%02d:%02d.000%n%s%n%n", t / 60, t % 60, (t + 3) / 60, (t + 3) % 60, sentence).replace("\r", ""));
      t += 4;
    }
    return b.toString();
  }

  private static String playlist(String file) {
    return "#EXTM3U\n#EXT-X-TARGETDURATION:120\n#EXTINF:120,\n" + file + "\n#EXT-X-ENDLIST\n";
  }

  private static String master(String... renditions) {
    return "#EXTM3U\n" + String.join("\n", renditions) + "\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,CODECS=\"avc1.64001f,mp4a.40.2\""
        + (renditions.length == 0 ? "" : ",SUBTITLES=\"s\"") + "\nv.m3u8\n";
  }

  private static String rendition(String name, String language, String uri) {
    return "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"" + name + "\",LANGUAGE=\"" + language + "\",URI=\"" + uri + "\"";
  }

  @BeforeEach
  void stream() throws IOException {
    server = TestServer.start();
    server.playlist("/v.m3u8", VIDEO);
    for (String[] s : new String[][] {{"en", "en"}, {"de", "fr"}}) {
      server.route("/" + s[0] + ".vtt", TestServer.text(200, "text/vtt", webVtt(s[1])));
      server.playlist("/" + s[0] + ".m3u8", playlist(s[0] + ".vtt?token=" + TOKEN));
    }
    server.playlist("/a.m3u8", master(rendition("English", "en", "en.m3u8?token=" + TOKEN), rendition("Deutsch", "de", "de.m3u8?token=" + TOKEN)));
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
    List<String> all = new ArrayList<>(List.of("--no-ai", "-q", "--segments", "0"));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private static List<String> findings(JsonNode report) {
    return StreamSupport.stream(report.get("findings").spliterator(), false).filter(f -> f.get("code").asText()
        .matches("SUBTITLES_(LANGUAGE|INCOMPLETE|TEXT|DOUBLED|TOO).*")).map(f -> f.get("message").asText()).toList();
  }

  private static List<String> notes(JsonNode report) {
    return StreamSupport.stream(report.path("notes").spliterator(), false).map(JsonNode::asText).filter(n -> n.contains("--subtitles")).toList();
  }

  // ---------------------------------------------------------------- reports

  @Test
  void theJsonReport() throws Exception {
    Run r = run("--subtitles", "-f", "json", stream);
    assertEquals(Main.EXIT_OK, r.code(), "a warning doesn't fail a build by itself");
    assertEquals(List.of(FINDING), findings(r.json()));
    JsonNode german = r.json().get("subtitles").get("tracks").get(1);
    assertEquals(server.uri("/de.m3u8") + "?token=" + TOKEN, german.get("playlist").asText());
    assertEquals(List.of("Deutsch", "de", "fr"), List.of(german.get("name").asText(), german.get("language").asText(), german.get("foundLanguage").asText()));
    assertEquals(List.of(1, 1), List.of(german.get("files").asInt(), german.get("allFiles").asInt()));
    assertEquals(webVtt("fr").split("-->").length - 1, german.get("texts").asInt());
    assertTrue(german.get("lastText").asDouble() > 60 && german.get("charactersPerSecond").asDouble() > 5, german.toString());
    assertEquals(Main.EXIT_FINDINGS, run("--subtitles", "--fail-on", "warning", stream).code());
    assertEquals(Main.EXIT_OK, run("--fail-on", "warning", stream).code());
  }

  @Test
  void theOtherReports() throws Exception {
    Path html = work.resolve("a.html");
    Path junit = work.resolve("a.xml");
    Path sarif = work.resolve("a.sarif");
    Run r = run("--subtitles", "--html", html.toString(), "--junit", junit.toString(), "--sarif", sarif.toString(), stream);
    assertTrue(r.out().replaceAll("\\s+", " ").contains(FINDING), r.out());
    for (String cell : List.of("English", "Deutsch", "French")) {
      assertTrue(r.out().contains(cell), cell + " is missing in\n" + r.out());
      assertTrue(Files.readString(html).contains(">" + cell + "<"), cell + " is missing in the HTML report");
    }
    assertTrue(run("--subtitles", "-f", "markdown", stream).out().contains("| Deutsch | de | French |"));
    assertTrue(Files.readString(junit).contains("SUBTITLES_LANGUAGE_DIFFERS"));
    assertTrue(Files.readString(sarif).contains("SUBTITLES_LANGUAGE_DIFFERS"));
  }

  /** A playlist is somebody else's text. Nothing in it may become a part of the report's own markup, or a command for the terminal. */
  @Test
  void namesAndTextsWithMarkup() {
    String name = "<b>A</b> | `x` \u001b[31m & <script>alert(1)</script>";
    String text = "WEBVTT\n\n00:01.000 --> 00:02.000\ncaf\u00C3\u00A9|&lt;script&gt;alert(2)&lt;/script&gt;\u001b[31m\n\n00:03.000 --> 00:04.000\ncaf\u00C3\u00A9\n";
    server.route("/x.vtt", TestServer.text(200, "text/vtt", text));
    server.playlist("/x.m3u8", playlist("x.vtt"));
    server.playlist("/b.m3u8", master(rendition(name, "<i>en", "x.m3u8")));
    String b = server.uri("/b.m3u8").toString();
    for (String format : List.of("text", "markdown", "html", "junit")) {
      Run r = run("--subtitles", "-f", format, b);
      assertTrue(r.out().contains("SUBTITLES_TEXT_BROKEN"), format + "\n" + r.out() + r.err());
      assertFalse(r.out().contains("\u001b"), "a command for the terminal in " + format);
      if (format.equals("html") || format.equals("junit")) {
        assertFalse(r.out().contains("<script>alert") || r.out().contains("<b>A"), format);
      }
      if (format.equals("markdown")) {
        String row = r.out().lines().filter(l -> l.startsWith("|") && l.contains("not clear")).findFirst().orElseThrow(() -> new AssertionError(r.out()));
        assertEquals(7, row.replace("\\|", "").chars().filter(c -> c == '|').count(), row);
      }
    }
  }

  /** The addresses of the playlists are in the report, too. */
  @Test
  void tokensAreHiddenWithRedact() {
    for (String format : List.of("json", "text", "markdown", "html")) {
      Run r = run("--subtitles", "--redact", "-f", format, stream);
      assertTrue(r.out().contains("SUBTITLES_LANGUAGE_DIFFERS"), format);
      assertFalse(r.out().contains(TOKEN), format + "\n" + r.out());
      assertFalse(run("--subtitles", "--redact", "-f", format, server.uri("/de.m3u8?token=" + TOKEN).toString()).out().contains(TOKEN), format);
    }
    assertTrue(run("--subtitles", "-f", "json", stream).out().contains(TOKEN));
  }

  @Test
  void onlyWhenAskedFor() throws Exception {
    JsonNode report = run("-f", "json", stream).json();
    assertFalse(report.has("subtitles"));
    assertEquals(List.of(), findings(report));
    assertEquals(List.of(), notes(report));
    assertTrue(server.requests().stream().noneMatch(r -> r.toString().contains(".vtt")));
  }

  // ---------------------------------------------------------------- other addresses

  @Test
  void aSubtitlePlaylistOnItsOwn() throws Exception {
    JsonNode report = run("--subtitles", "-f", "json", server.uri("/de.m3u8").toString()).json();
    JsonNode track = report.get("subtitles").get("tracks").get(0);
    assertEquals("fr", track.get("foundLanguage").asText());
    assertFalse(track.has("name") || track.has("language"), track.toString());
    assertEquals(List.of(), notes(report));
  }

  @Test
  void withoutSubtitles() throws Exception {
    server.playlist("/b.m3u8", master());
    JsonNode report = run("--subtitles", "-f", "json", server.uri("/b.m3u8").toString()).json();
    assertFalse(report.has("subtitles"));
    assertEquals(List.of(NONE), notes(report));
  }

  /** The same headers as for everything else, or a protected server doesn't answer. */
  @Test
  void headersGoWithTheTexts() throws Exception {
    assertEquals(List.of(FINDING), findings(run("--subtitles", "-f", "json", "-H", "X-Test: yes", stream).json()));
    assertEquals(2, server.requests().stream().filter(r -> r.toString().contains(".vtt") && "yes".equals(r.header("X-Test"))).count());
  }

  @Test
  void localFiles() throws Exception {
    Files.writeString(work.resolve("a.m3u8"), master(rendition("Deutsch", "de", "de.m3u8")));
    Files.writeString(work.resolve("v.m3u8"), VIDEO);
    Files.writeString(work.resolve("de.m3u8"), playlist("de.vtt"));
    Files.writeString(work.resolve("de.vtt"), webVtt("fr"));
    assertEquals(List.of(FINDING), findings(run("--subtitles", "-f", "json", "a.m3u8").json()));
  }

  /** Nothing is requested, so what the player loaded has to do. */
  @Test
  void aRecording() throws Exception {
    String base = "https://video.example.com/";
    new Har().playlist(base + "a.m3u8", master(rendition("Deutsch", "de", "de.m3u8")).split("\n")).playlist(base + "v.m3u8", VIDEO.split("\n"))
        .playlist(base + "de.m3u8", playlist("de.vtt").split("\n")).media(base + "de.vtt", webVtt("fr").getBytes(StandardCharsets.UTF_8), 0.1)
        .write(work.resolve("player.har"));
    Run r = run("--subtitles", "-f", "json", "player.har");
    assertEquals(Main.EXIT_OK, r.code(), r.err());
    assertEquals(List.of(FINDING), findings(r.json()));
  }

  /** A viewer watched the film without subtitles. That's no mistake of the stream. */
  @Test
  void aRecordingWithoutTheTexts() throws Exception {
    String base = "https://video.example.com/";
    new Har().playlist(base + "a.m3u8", master(rendition("English", "en", "en.m3u8"), rendition("Deutsch", "de", "de.m3u8")).split("\n")).playlist(base
        + "v.m3u8", VIDEO.split("\n")).playlist(base + "en.m3u8", playlist("en.vtt").split("\n")).media(base + "en.vtt", webVtt("en")
        .getBytes(StandardCharsets.UTF_8), 0.1).playlist(base + "de.m3u8", playlist("de.vtt").split("\n")).write(work.resolve("player.har"));
    Run r = run("--subtitles", "-f", "json", "player.har");
    assertEquals(Main.EXIT_OK, r.code(), r.err());
    assertEquals(List.of(), findings(r.json()));
    assertEquals(1, notes(r.json()).size(), notes(r.json()).toString());
    assertTrue(notes(r.json()).get(0).startsWith("--subtitles: some files of \"Deutsch\" (de) could not be read: "), notes(r.json()).get(0));
  }

  @Test
  void aStreamThatIsNotThere() {
    assertEquals(Main.EXIT_FETCH, run("--subtitles", server.uri("/none.m3u8").toString()).code());
  }
}
