package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Fixtures;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --redact} and the exit code with security findings, through the command line and a local server. */
class SecurityCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  // Fake values, one per place a credential can appear in.
  private static final String INPUT = secret("input");
  private static final String VARIANT = secret("variant");
  private static final String MISSING = secret("missing");
  private static final String KEY = secret("key");
  private static final String SEGMENT = secret("segment");
  private static final String QUOTE = secret("quote");
  private static final String BACKSLASH = secret("backslash");
  /** Shown by every format; segment URLs are only in the JSON report. */
  private static final List<String> EVERYWHERE = List.of(INPUT, VARIANT, MISSING, KEY, QUOTE, BACKSLASH);

  @TempDir
  Path work;

  private TestServer server;

  private record Run(int code, String out, String err) {}

  private static String secret(String name) {
    return "fake" + "-" + name + "-" + "9c41";
  }

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
  }

  @AfterEach
  void stop() {
    server.close();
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
    List<String> all = new ArrayList<>(List.of("--ffprobe", work.resolve("no-ffprobe").toString()));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private Run check(String... args) {
    List<String> all = new ArrayList<>(List.of("--no-ai"));
    all.addAll(List.of(args));
    return run(Map.of(), all.toArray(String[]::new));
  }

  /** A stream with a credential in every kind of URL; two end in a character that JSON escapes. */
  private String streamWithSecrets() {
    server.playlist("/live/master.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:3",
            "#EXT-X-STREAM-INF:BANDWIDTH=9000000,CODECS=\"mp4a.40.2\"", "v1.m3u8?sig=" + VARIANT,
            "#EXT-X-STREAM-INF:BANDWIDTH=9000001,CODECS=\"mp4a.40.2\"", "gone.m3u8?signature=" + MISSING))
        .playlist("/live/v1.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin?auth=" + KEY + "\"",
            "#EXTINF:2.0,", "seg0.ts?hdnts=exp=1700000000~acl=/*~hmac=" + SEGMENT,
            "seg1.ts?token=" + QUOTE + "\"", "seg2.ts?token=" + BACKSLASH + "\\", "#EXT-X-ENDLIST"))
        .route("/live/seg0.ts", TestServer.bytes("video/mp2t", Fixtures.bytes("media/seg0.ts"), true));
    return server.uri("/live/master.m3u8") + "?token=" + INPUT;
  }

  private static void assertNoSecrets(String where, String text) {
    for (String s : List.of(INPUT, VARIANT, MISSING, KEY, SEGMENT, QUOTE, BACKSLASH)) {
      assertFalse(text.contains(s), where + " contains " + s + ":\n" + text);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"text", "json", "markdown"})
  void redactHidesEverySecretInEveryReport(String format) throws Exception {
    String url = streamWithSecrets();
    Path side = work.resolve("side.json");
    Path file = work.resolve("report.out");

    Run plain = check("-f", format, "--json", side.toString(), url);
    for (String s : EVERYWHERE) {
      assertTrue(plain.out().contains(s), "without --redact, " + format + " shows " + s + ":\n" + plain.out());
    }
    JsonNode before = JSON.readTree(Files.readString(side));
    assertTrue(before.toString().contains(SEGMENT));
    assertTrue(plain.err().contains(INPUT) && plain.err().contains(VARIANT), plain.err());

    Run redacted = check("--redact", "-f", format, "--json", side.toString(), url);
    assertNoSecrets("stdout", redacted.out());
    assertNoSecrets("stderr", redacted.err());
    assertNoSecrets("--json", Files.readString(side));
    assertTrue(redacted.out().contains("token=REDACTED"), redacted.out());
    assertEquals(plain.code(), redacted.code());
    JsonNode after = JSON.readTree(Files.readString(side));
    assertEquals(before.path("counts"), after.path("counts"));
    assertEquals(before.path("findings").findValuesAsText("code"), after.path("findings").findValuesAsText("code"));
    if (format.equals("json")) {
      assertEquals(after.path("findings"), JSON.readTree(redacted.out()).path("findings"));
    }

    Run toFile = check("--redact", "-f", format, "-o", file.toString(), url);
    assertNoSecrets("-o", Files.readString(file));
    assertNoSecrets("stderr with -o", toFile.err());
  }

  @Test
  void textAfterAQuoteOrBackslashSurvivesRedaction() throws Exception {
    JsonNode j = JSON.readTree(check("--redact", "-f", "json", streamWithSecrets()).out());
    List<String> messages = j.path("findings").findValuesAsText("message");
    assertTrue(messages.contains("Segment seg1.ts?token=REDACTED\" has no EXTINF tag."), messages.toString());
    assertTrue(messages.contains("Segment seg2.ts?token=REDACTED has no EXTINF tag."), messages.toString());
  }

  @Test
  void fetchErrorsAreRedacted() {
    String url = server.uri("/missing.m3u8") + "?token=" + INPUT;
    assertTrue(check(url).err().contains(INPUT));
    Run r = check("--redact", url);
    assertEquals(3, r.code());
    assertTrue(r.err().contains("could not fetch"), r.err());
    assertNoSecrets("stderr", r.err());
  }

  @Test
  void reviewAndWatchSummaryAreRedacted() throws Exception {
    String url = server.uri("/live.m3u8") + "?token=" + INPUT;
    server.playlist("/live.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2", "#EXT-X-FOO", "#EXTINF:2.0,",
        "a.ts", "#EXTINF:2.0,", "b.ts", "#EXTINF:2.0,", "c.ts"));
    String answer = JSON.writeValueAsString(Map.of("status", "WARN", "summary", "Look at " + url, "issues",
        List.of(Map.of("severity", "info", "title", "t " + url, "explanation", "e " + url, "recommendation", "r"))));
    server.route("/v1/chat/completions", TestServer.text(200, "application/json",
        JSON.writeValueAsString(Map.of("choices", List.of(Map.of("message", Map.of("content", answer)))))));
    Map<String, String> env = Map.of("OPENAI_API_KEY", "test-key-not-real", "OPENAI_BASE_URL", server.base());
    String[] args = {"--segments", "0", "--watch", "1ms", "-f", "json", url};

    JsonNode plain = JSON.readTree(run(env, args).out());
    assertTrue(plain.path("ai").toString().contains(INPUT), plain.toString());
    assertTrue(plain.path("watch").path("uri").asText().contains(INPUT), plain.toString());

    List<String> redact = new ArrayList<>(List.of("--redact"));
    redact.addAll(List.of(args));
    Run r = run(env, redact.toArray(String[]::new));
    assertNoSecrets("stdout", r.out());
    assertNoSecrets("stderr", r.err());
    JsonNode j = JSON.readTree(r.out());
    assertTrue(j.path("ai").path("summary").asText().endsWith("?token=REDACTED"), r.out());
    assertTrue(j.path("watch").path("uri").asText().endsWith("?token=REDACTED"), r.out());
  }

  @Test
  void securityFindingsAloneDoNotFailTheDefaultRun() throws Exception {
    server.playlist("/a.m3u8", lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2",
        "#EXT-X-PLAYLIST-TYPE:VOD", "#EXTINF:2.0,", "a.ts?exp=1700000000", "#EXT-X-ENDLIST"));
    String url = server.uri("/a.m3u8").toString();
    Run r = check("-q", "--segments", "0", "-f", "json", url);
    assertEquals(List.of("SEC_TOKEN_EXPIRED"), JSON.readTree(r.out()).path("findings").findValuesAsText("code"));
    assertEquals(0, r.code());
    assertEquals(1, check("-q", "--segments", "0", "--fail-on", "warning", url).code());
  }
}
