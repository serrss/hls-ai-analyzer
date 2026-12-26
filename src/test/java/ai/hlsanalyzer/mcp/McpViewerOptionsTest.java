package ai.hlsanalyzer.mcp;

import static ai.hlsanalyzer.testutil.McpClient.META;
import static ai.hlsanalyzer.testutil.McpClient.result;
import static ai.hlsanalyzer.testutil.McpClient.talk;
import static ai.hlsanalyzer.testutil.McpClient.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.players.Players;
import ai.hlsanalyzer.testutil.Dialogs;
import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.TestServer;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The arguments {@code players}, {@code origin}, {@code subtitles} and {@code loudness} of analyze_stream. The stream has a mistake for each of them. */
@Timeout(60)
class McpViewerOptionsTest {

  private static final String NETWORK = " doesn't go with a recording: nothing is requested from the network.";
  private static final String TOKEN = "abcdef0123456789abcdef";

  @TempDir
  static Path programs;
  private static String ffmpeg;

  @TempDir
  Path dir;
  private TestServer server;
  private AnalyzerTools tools;

  /** Each segment says how loud it is, 6 s long. */
  @BeforeAll
  static void ffmpeg() throws IOException {
    ffmpeg = FakeProgram.write(programs, "ffmpeg", "if [ \"$2\" = -filters ]; then echo ' ... ebur128           A->N       EBU R128 scanner.'; exit 0; fi",
        "while [ \"$1\" != -i ]; do shift; done",
        "exec awk '{ for (i = 0; i < 60; i++) printf \"[Parsed_ebur128_0 @ 0x1] t: %d  TARGET:-23 LUFS    M: %s S: -23.0\\n\", i, $1 }' \"$2\" >&2").toString();
  }

  private static String master() {
    return "#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"Deutsch\",LANGUAGE=\"de\",URI=\"de.m3u8?token=" + TOKEN + "\"\n"
        + "#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,CODECS=\"avc1.64001f,ec-3\",SUBTITLES=\"s\"\nv.m3u8?token=" + TOKEN + "\n";
  }

  private static String video() {
    return "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n0.ts\n#EXTINF:6,\n1.ts\n"
        + "#EXT-X-CUE-OUT:6\n#EXTINF:6,\n2.ts\n#EXT-X-CUE-IN\n#EXTINF:6,\n3.ts\n#EXTINF:6,\n4.ts\n#EXT-X-ENDLIST\n";
  }

  private static String texts() {
    return "#EXTM3U\n#EXT-X-TARGETDURATION:120\n#EXTINF:120,\nde.vtt\n#EXT-X-ENDLIST\n";
  }

  /** French, a sentence every 4 s. */
  private static String webVtt() {
    StringBuilder b = new StringBuilder("WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:0\n\n");
    int t = 0;
    for (String sentence : Dialogs.in("fr").split("(?<=[.?!]) ")) {
      b.append(String.format("00:%02d:%02d.000 --> 00:%02d:%02d.000\n%s\n\n", t / 60, t % 60, (t + 3) / 60, (t + 3) % 60, sentence));
      t += 4;
    }
    return b.toString();
  }

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
    server.playlist("/master.m3u8", master()).playlist("/v.m3u8", video()).playlist("/de.m3u8", texts());
    server.route("/de.vtt", TestServer.text(200, "text/vtt", webVtt()));
    for (int i = 0; i < 5; i++) {
      server.route("/" + i + ".ts", TestServer.text(200, "video/mp2t", i == 2 ? "-15\n" : "-23\n"));
    }
    tools = tools(ffmpeg);
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private AnalyzerTools tools(String ffmpeg) {
    return new AnalyzerTools(dir, programs.resolve("no-ffprobe").toString(), ffmpeg, Duration.ofSeconds(5));
  }

  private String analyze(String url, String arguments, boolean error) throws Exception {
    JsonNode r = result(tools, "analyze_stream", "{\"url\":\"" + url + "\",\"segments\":0" + (arguments.isEmpty() ? "" : ",") + arguments + "}");
    assertEquals(error, r.get("isError").asBoolean(), r.toString());
    return text(r);
  }

  private String analyze(String arguments) throws Exception {
    return analyze(server.uri("/master.m3u8").toString(), arguments, false);
  }

  /** The finding of each argument. */
  private static List<String> found(String report) {
    return Stream.of("PLAYER_CANNOT_PLAY", "CORS_BLOCKED", "SUBTITLES_LANGUAGE_DIFFERS", "AD_LOUDER").filter(c -> report.contains("`" + c + "`")).toList();
  }

  // ---------------------------------------------------------------- what they find

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
      "players":"video.js"              | PLAYER_CANNOT_PLAY         | Video.js 8 can't play the stream. E-AC-3 in MPEG-TS isn't supported.
      "origin":"https://www.example.com" | CORS_BLOCKED               | Browsers don't let a page on https://www.example.com load the
      "subtitles":true                  | SUBTITLES_LANGUAGE_DIFFERS | The subtitles "Deutsch" (de) are in French, but LANGUAGE says German.
      "loudness":true                   | AD_LOUDER                  | The ad break at 0:12 is 8.0 LU louder than the program
      """)
  void eachOfThem(String argument, String code, String message) throws Exception {
    String report = analyze(argument);
    assertEquals(List.of(code), found(report), report);
    assertTrue(report.contains(message.substring(0, 25)), report);
    assertTrue(report.replace("\\", "").contains(message), report);
  }

  @Test
  void allOfThem() throws Exception {
    String report = analyze("\"players\":\"all,video.js\",\"origin\":\"https://www.example.com\",\"subtitles\":true,\"loudness\":true");
    assertEquals(4, found(report).size(), report);
    assertTrue(report.contains("## Where it plays") && report.contains("Tizen TV"), report);
    assertTrue(report.contains("The page can't load the playlists"), "the page is a reason for a player on it: " + report);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "\"players\":null,\"origin\":null,\"subtitles\":null,\"loudness\":null", "\"subtitles\":false,\"loudness\":false"})
  void noneOfThem(String arguments) throws Exception {
    String report = analyze(arguments);
    assertEquals(List.of(), found(report), report);
    assertFalse(report.contains("Where it plays"), report);
    assertEquals(List.of(), server.requests().stream().filter(r -> r.header("Origin") != null || r.path().endsWith(".vtt") || r.path().endsWith(".ts")).toList());
  }

  /** The table is for somebody who asks, and only a player with a name can fail. */
  @Test
  void allPlayers() throws Exception {
    String report = analyze("\"players\":\"all\"");
    assertEquals(List.of(), found(report));
    for (Players.Known p : Players.known()) {
      assertTrue(report.contains("| " + p.name()), p.name() + " is missing in " + report);
    }
  }

  /** What an assistant reads can end up anywhere, so the addresses in it have no keys. */
  @Test
  void tokensAreHidden() throws Exception {
    String key = "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"https://drm.example/?token=" + TOKEN + "\"\n";
    server.playlist("/v.m3u8", video().replace("#EXTINF:6,\n0.ts", key + "#EXTINF:6,\n0.ts"));
    String report = analyze("\"players\":\"all\",\"origin\":\"https://www.example.com\",\"subtitles\":true");
    assertTrue(report.contains("drm.example"), report);
    assertFalse(report.contains(TOKEN.substring(0, 6)), report);
  }

  /** They are about the stream, and not about the one that it is compared with. */
  @Test
  void comparedWithAnotherStream() throws Exception {
    try (TestServer other = TestServer.start()) {
      other.playlist("/master.m3u8", master()).playlist("/v.m3u8", video()).playlist("/de.m3u8", texts());
      String report = analyze("\"players\":\"video.js\",\"origin\":\"https://www.example.com\",\"subtitles\":true,"
          + "\"compare_with\":\"" + other.uri("/master.m3u8") + "\"");
      assertEquals(3, found(report).size(), report);
      assertTrue(other.requests().stream().noneMatch(r -> r.header("Origin") != null || r.path().endsWith(".vtt")), other.requests().toString());
    }
  }

  // ---------------------------------------------------------------- wrong values

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
      "players":"vlc"            | "players": there is no player "vlc". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all.
      "players":""               | "players": there is no player "". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all.
      "players":"tizen:2030"     | "players": the model year of tizen has to be from 2015 to 2026.
      "players":"hls.js:2020"    | "players": hls.js has no model years. Only webos and tizen have them.
      "players":["hls.js"]       | "players" must be a text.
      "players":true             | "players" must be a text.
      "origin":"example"         | "origin" must be the address of a web page, such as https://www.example.com.
      "origin":""                | "origin" must be the address of a web page, such as https://www.example.com.
      "origin":"file:///a.html"  | "origin" must be the address of a web page, such as https://www.example.com.
      "origin":1                 | "origin" must be a text.
      "subtitles":"yes"          | "subtitles" must be true or false.
      "subtitles":"true"         | "subtitles" must be true or false.
      "subtitles":1              | "subtitles" must be true or false.
      "loudness":"true"          | "loudness" must be true or false.
      "loudness":{}              | "loudness" must be true or false.
      """)
  void wrongValues(String argument, String message) throws Exception {
    assertEquals(message, analyze(server.uri("/master.m3u8").toString(), argument, true));
    assertEquals(List.of(), server.requests(), "nothing is loaded");
  }

  @Test
  void loudnessNeedsFfmpeg() throws Exception {
    tools = tools(programs.resolve("no-ffmpeg").toString());
    String url = server.uri("/master.m3u8").toString();
    assertEquals("\"loudness\" needs ffmpeg with the filter ebur128, which is not installed here.", analyze(url, "\"loudness\":true", true));
    assertEquals(List.of(), server.requests());
    analyze(url, "\"loudness\":false,\"subtitles\":true,\"players\":\"all\",\"origin\":\"https://www.example.com\"", false);
  }

  // ---------------------------------------------------------------- recordings

  @Test
  void aRecording() throws Exception {
    String base = "https://video.example.com/";
    new Har().playlist(base + "master.m3u8", master().split("\n")).playlist(base + "v.m3u8?token=" + TOKEN, video().split("\n"))
        .playlist(base + "de.m3u8?token=" + TOKEN, texts().split("\n")).media(base + "de.vtt", webVtt().getBytes(StandardCharsets.UTF_8), 0.1)
        .write(dir.resolve("player.har"));
    String report = analyze("player.har", "\"players\":\"video.js\",\"subtitles\":true", false);
    assertEquals(List.of("PLAYER_CANNOT_PLAY", "SUBTITLES_LANGUAGE_DIFFERS"), found(report), report);
    assertEquals("\"origin\"" + NETWORK, analyze("player.har", "\"origin\":\"https://www.example.com\"", true));
    assertEquals("\"loudness\"" + NETWORK, analyze("player.har", "\"loudness\":true", true));
    assertEquals("\"origin\"" + NETWORK, analyze("player.har", "\"loudness\":true,\"origin\":\"https://www.example.com\"", true));
    assertEquals(List.of(), server.requests());
  }

  @Test
  void localFiles() throws Exception {
    Files.writeString(dir.resolve("master.m3u8"), master().replace("?token=" + TOKEN, ""));
    Files.writeString(dir.resolve("v.m3u8"), video());
    Files.writeString(dir.resolve("de.m3u8"), texts());
    Files.writeString(dir.resolve("de.vtt"), webVtt());
    for (int i = 0; i < 5; i++) {
      Files.writeString(dir.resolve(i + ".ts"), i == 2 ? "-15\n" : "-23\n");
    }
    String report = analyze("master.m3u8", "\"players\":\"video.js\",\"subtitles\":true,\"loudness\":true,\"origin\":\"https://www.example.com\"", false);
    assertEquals(List.of("PLAYER_CANNOT_PLAY", "SUBTITLES_LANGUAGE_DIFFERS", "AD_LOUDER"), found(report), "a file has no server that could refuse it: " + report);
  }

  // ---------------------------------------------------------------- how assistants learn of them

  @Test
  void theToolSaysThatTheyExist() throws Exception {
    JsonNode list = talk(tools, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{" + META + "}}").get(0).get("result").get("tools");
    JsonNode properties = list.get(0).get("inputSchema").get("properties");
    for (String text : List.of("players", "origin")) {
      assertEquals("string", properties.get(text).get("type").asText(), text);
    }
    for (String flag : List.of("subtitles", "loudness")) {
      assertEquals("boolean", properties.get(flag).get("type").asText(), flag);
    }
    Players.names().forEach(p -> assertTrue(properties.get("players").get("description").asText().contains(p), p + " is missing"));
    assertTrue(properties.get("origin").get("description").asText().contains("https://www.example.com"));
  }
}
