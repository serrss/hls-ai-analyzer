package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Har;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Recordings (.har files) through the command line. The hosts don't exist, so any request would fail. */
class RecordingCliTest {

  private static final String BASE = "https://cdn.example.com/live/";
  private static final String[] MASTER = {"#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=3000000,CODECS=\"avc1.4d401f\",RESOLUTION=1280x720",
      "high.m3u8", "#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS=\"avc1.4d401f\",RESOLUTION=640x360", "low.m3u8",
      "#EXT-X-STREAM-INF:BANDWIDTH=300000,CODECS=\"avc1.4d401f\",RESOLUTION=320x180", "tiny.m3u8"};

  @TempDir
  Path dir;

  private record Output(int code, String out, String err) {}

  private record Run(int code, JsonNode report, String err) {
    List<String> codes() {
      List<String> out = new ArrayList<>();
      report.get("findings").forEach(f -> out.add(f.get("code").asText()));
      return out;
    }

    String text(String code) {
      for (JsonNode f : report.get("findings")) {
        if (f.get("code").asText().equals(code)) {
          return f.get("message").asText() + " @" + f.path("source").asText();
        }
      }
      return "";
    }

    String notes() {
      return report.get("notes").toString();
    }
  }

  private Run run(Har har, String... args) throws Exception {
    return run(har.write(dir.resolve("session.har")).toString(), args);
  }

  private Run run(String input, String... args) throws Exception {
    List<String> quiet = new ArrayList<>(List.of(args));
    quiet.add("-q");
    Output o = execute("json", input, quiet.toArray(String[]::new));
    return new Run(o.code(), o.out().isBlank() ? null : new ObjectMapper().readTree(o.out()), o.err());
  }

  private Output execute(String format, String input, String... args) {
    Main main = new Main();
    main.env = Map.of();
    main.workingDir = dir;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("--no-ai", "-f", format, input));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Output(code, out.toString(), err.toString());
  }

  private static String[] live(int sequence, String prefix, int... numbers) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6", "#EXT-X-MEDIA-SEQUENCE:"
        + sequence));
    for (int n : numbers) {
      l.add("#EXTINF:6,");
      l.add(prefix + n + ".ts");
    }
    return l.toArray(String[]::new);
  }

  private static String[] vod(String prefix) {
    List<String> l = new ArrayList<>(List.of(live(0, prefix, 0, 1, 2, 3)));
    l.add("#EXT-X-ENDLIST");
    return l.toArray(String[]::new);
  }

  @Test
  void aGoodSession() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", vod("h"))
        .loaded(BASE + "h0.ts", 1).loaded(BASE + "h1.ts", 1).playlist(BASE + "low.m3u8", vod("l")).loaded(BASE + "l2.ts", 1)
        .loaded(BASE + "h3.ts", 1);
    Run r = run(har);
    assertEquals(0, r.code(), r.err());
    assertEquals(List.of(), r.codes());
    assertEquals(BASE + "master.m3u8", r.report().get("url").asText());
    assertEquals(3, r.report().get("playlists").size());
    assertTrue(r.notes().contains("1 of 3 media playlists are not in the recording"), r.notes());
    assertTrue(r.notes().contains("7 requests for this stream from 2026-01-01 12:00:00 to 2026-01-01 12:00:06 UTC"), r.notes());
    assertTrue(r.notes().contains("1280x720 3.00 Mbps x2, then 640x360 0.90 Mbps x1, then 1280x720 3.00 Mbps x1."), r.notes());
    assertTrue(r.notes().contains("doesn't contain the media of the segments"), r.notes());
  }

  @Test
  void reloadsOfALivePlaylist() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", live(10, "h", 10, 11, 12, 13))
        .at(7).playlist(BASE + "high.m3u8", live(11, "h", 11, 12, 13, 14))
        .at(13).playlist(BASE + "high.m3u8", live(9, "h", 9, 10, 11, 12))
        .at(19).failed(BASE + "high.m3u8", 503);
    Run r = run(har);
    assertEquals(1, r.code(), r.err());
    assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED", "PLAYLIST_RELOAD_FAILED"), r.codes());
    assertTrue(r.text("MEDIA_SEQUENCE_REGRESSED").contains("from 11 to 9"));
    assertEquals(4, r.report().get("watch").get("reloads").asInt());
    assertEquals(18, r.report().get("watch").get("seconds").asDouble(), 0.1);
  }

  @Test
  void aStreamThatStalls() throws Exception {
    Har har = new Har().playlist(BASE + "index.m3u8", live(10, "h", 10, 11, 12, 13));
    for (int t = 6; t <= 30; t += 6) {
      har.at(t).playlist(BASE + "index.m3u8", live(10, "h", 10, 11, 12, 13));
    }
    assertEquals(List.of("STREAM_STALLED"), run(har).codes());
  }

  @Test
  void addressesOfLowLatencyReloadsAreThoseOfThePlaylist() throws Exception {
    Har har = new Har().playlist(BASE + "index.m3u8?token=a", live(10, "h", 10, 11, 12, 13))
        .playlist(BASE + "index.m3u8?token=a&_HLS_msn=14", live(11, "h", 11, 12, 13, 99))
        .playlist(BASE + "index.m3u8?_HLS_msn=15&token=a", live(12, "h", 12, 13, 14, 15));
    Run r = run(har);
    assertEquals(List.of("SEGMENT_CHANGED"), r.codes());
    assertFalse(r.notes().contains("other stream"), r.notes());
  }

  @Test
  void failedAndSlowSegments() throws Exception {
    Har har = new Har().playlist(BASE + "index.m3u8", vod("s")).loaded(BASE + "s0.ts", 7.5).failed(BASE + "s1.ts", 404)
        .failed(BASE + "s1.ts", 404).loaded(BASE + "s2.ts", 9).loaded(BASE + "s3.ts", 2);
    Run r = run(har);
    assertEquals(1, r.code());
    assertEquals(List.of("RECORDED_REQUEST_FAILED", "RECORDED_SEGMENTS_SLOW"), r.codes());
    assertEquals("2 of 5 segment request(s) of the player failed with HTTP 404, the first at 2026-01-01 12:00:02 UTC. @" + BASE
        + "s1.ts", r.text("RECORDED_REQUEST_FAILED"));
    assertTrue(r.text("RECORDED_SEGMENTS_SLOW").startsWith("2 of 3 segments took longer"), r.text("RECORDED_SEGMENTS_SLOW"));
    assertTrue(r.text("RECORDED_SEGMENTS_SLOW").contains("took 9.0s for 6.0s of media"), r.text("RECORDED_SEGMENTS_SLOW"));
  }

  @Test
  void requestsWithoutAnAnswer() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", vod("s"));
    for (String[] r : new String[][] {{"s0.ts", "net::ERR_FAILED"}, {"s1.ts", "net::ERR_ABORTED"}, {"s2.ts", "net::ERR_FAILED"},
        {"low.m3u8", "net::ERR_TIMED_OUT"}}) {
      har.failed(BASE + r[0], 0);
      ((ObjectNode) har.last().get("response")).put("_error", r[1]);
    }
    Run r = run(har);
    assertEquals(List.of("PLAYLIST_UNREACHABLE", "RECORDED_REQUEST_FAILED"), r.codes());
    assertTrue(r.text("RECORDED_REQUEST_FAILED").startsWith("2 of 2 segment request(s) of the player got no usable answer "
        + "(net::ERR_FAILED), the first at"), r.text("RECORDED_REQUEST_FAILED"));
    assertTrue(r.text("RECORDED_REQUEST_FAILED").contains("CORS"), r.text("RECORDED_REQUEST_FAILED"));
    assertTrue(r.text("PLAYLIST_UNREACHABLE").contains("net::ERR_TIMED_OUT"), r.text("PLAYLIST_UNREACHABLE"));
  }

  @Test
  void oddDatesAndAddresses() throws Exception {
    Har har = new Har().playlist("https://CDN.example.com:443/live/index.m3u8", live(1, "s", 1, 2, 3));
    har.last().put("startedDateTime", "+999999999-01-01T00:00:00Z");
    har.playlist(BASE + "index.m3u8", live(2, "s", 2, 3, 4)).last().put("startedDateTime", "yesterday");
    har.failed(BASE + "s3.ts", 500).last().remove("timings");
    Run r = run(har);
    assertEquals(List.of("RECORDED_REQUEST_FAILED"), r.codes());
    assertTrue(r.notes().contains("3 requests for this stream"), r.notes());
  }

  @Test
  void oneSlowSegmentIsNoProblem() throws Exception {
    assertEquals(List.of(), run(new Har().playlist(BASE + "index.m3u8", vod("s")).loaded(BASE + "s0.ts", 7)
        .loaded(BASE + "s1.ts", 1)).codes());
  }

  @Test
  void recordedMediaIsChecked() throws Exception {
    Har har = new Har().playlist(BASE + "index.m3u8", vod("s")).loaded(BASE + "s0.ts", 1)
        .media(BASE + "s1.ts", new byte[0], 1).media(BASE + "s2.ts", "<html>".getBytes(), 1);
    Run r = run(har, "--segments", "5", "--ffprobe", "/nonexistent");
    assertTrue(r.codes().contains("SEGMENT_EMPTY"), r.codes().toString());
    assertEquals(2, r.report().get("playlists").get(0).get("segments").size());
  }

  @Test
  void redirects() throws Exception {
    Har har = new Har().redirect(BASE + "start.m3u8", "https://edge.example.com/a/master.m3u8")
        .playlist("https://edge.example.com/a/master.m3u8", MASTER)
        .playlist("https://edge.example.com/a/high.m3u8", vod("h")).loaded("https://edge.example.com/a/h0.ts", 1);
    Run r = run(har);
    assertEquals(List.of(), r.codes());
    assertEquals("https://edge.example.com/a/master.m3u8", r.report().get("url").asText());
  }

  @Test
  void theMainStreamAndTheAdBeforeIt() throws Exception {
    Har har = new Har().playlist("https://ads.example.com/ad.m3u8", vod("ad")).loaded("https://ads.example.com/ad0.ts", 1)
        .playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", vod("h")).loaded(BASE + "h0.ts", 1)
        .loaded(BASE + "h1.ts", 1);
    Run r = run(har);
    assertEquals(BASE + "master.m3u8", r.report().get("url").asText());
    assertTrue(r.notes().contains("1 other stream(s); --stream TEXT checks one of them: https://ads.example.com/ad.m3u8"), r.notes());
    assertEquals("https://ads.example.com/ad.m3u8", run(har, "--stream", "ads.example").report().get("url").asText());
    Run none = run(har, "--stream", "nothing");
    assertEquals(3, none.code());
    assertTrue(none.err().contains("no stream in the recording has this text in its URL"), none.err());
  }

  @Test
  void tokensAreComparedWithTheTimeOfTheRecording() throws Exception {
    String url = BASE + "index.m3u8?Expires=" + Har.START.plusSeconds(3600).getEpochSecond() + "&Signature=canary&Key-Pair-Id=K";
    Run r = run(new Har().playlist(url, vod("s")).loaded(BASE + "s0.ts", 1), "--redact");
    assertFalse(r.codes().contains("SEC_TOKEN_NOT_ENFORCED"), r.codes().toString());
    assertFalse(r.report().toString().contains("canary"), r.report().toString());
  }

  @Test
  void whatIsNotPartOfTheStreamIsIgnored() throws Exception {
    Har har = new Har().failed("https://www.example.com/favicon.ico", 404).playlist(BASE + "index.m3u8", vod("s"));
    ((ObjectNode) har.last().get("response")).put("status", 0); // given up by the player
    har.playlist(BASE + "index.m3u8", vod("s"));
    ObjectNode post = har.playlist(BASE + "license.m3u8", "#EXTM3U").last();
    ((ObjectNode) post.get("request")).put("method", "POST");
    har.playlist("blob:https://www.example.com/1", "#EXTM3U").playlist("not a url", "#EXTM3U");
    Run r = run(har);
    assertEquals(List.of(), r.codes());
    assertTrue(r.notes().contains("1 requests for this stream"), r.notes());
    assertFalse(r.notes().contains("other stream"), r.notes());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "{}", "[]", "{\"log\":{}}", "{\"log\":{\"entries\":{}}}", "{\"log\":[]}", "#EXTM3U\n", "{\"log\":{\"entries\":[{"})
  void otherFiles(String content) throws Exception {
    Files.writeString(dir.resolve("x.har"), content);
    Run r = run("x.har");
    assertEquals(2, r.code(), r.err());
    assertTrue(r.err().startsWith("hls-analyzer: cannot use x.har: "), r.err());
    assertEquals(1, r.err().lines().count(), r.err());
  }

  @Test
  void nothingToCheck() throws Exception {
    Run missing = run("none.har");
    assertEquals(2, missing.code());
    assertTrue(missing.err().contains("no such file"), missing.err());
    Har evicted = new Har().loaded(BASE + "master.m3u8", 1);
    for (Har har : List.of(new Har(), evicted)) {
      Run r = run(har);
      assertEquals(3, r.code());
      assertTrue(r.err().contains("there is no HLS playlist in the recording"), r.err());
    }
  }

  @Test
  void recordingsOfAPageOnlyKnowWhereARedirectEnded() throws Exception {
    Har har = new Har().playlist("https://start.example.com/go", "#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-STREAM-INF:BANDWIDTH=1000000,"
        + "CODECS=\"avc1.4d401f\",RESOLUTION=640x360", "v/index.m3u8");
    ((com.fasterxml.jackson.databind.node.ObjectNode) har.last().get("response")).put("_finalURL", BASE + "master.m3u8");
    har.playlist(BASE + "v/index.m3u8", "#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:4", "#EXTINF:9,", "a.ts",
        "#EXT-X-ENDLIST").write(dir.resolve("a.har"));
    Run r = run("a.har");
    assertTrue(r.report().toString().contains("EXTINF_EXCEEDS_TARGET"), r.err());
    for (String odd : new String[] {"file:///etc/passwd", "::", "/x", "data:,x"}) {
      ((com.fasterxml.jackson.databind.node.ObjectNode) har.last().get("response")).put("_finalURL", odd);
      har.write(dir.resolve("b.har"));
      assertEquals(1, run("b.har").code(), odd);
    }
  }

  @Test
  void servesAssistants() throws Exception {
    new Har().playlist(BASE + "index.m3u8", vod("s")).failed(BASE + "s1.ts", 404).write(dir.resolve("a.har"));
    Main main = new Main();
    main.env = Map.of("HLS_HEADERS", "Authorization: canary");
    main.workingDir = dir;
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    main.stdout = out;
    main.stdin = new java.io.ByteArrayInputStream(("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}\n"
        + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"analyze_stream\",\"arguments\":"
        + "{\"url\":\"a.har\",\"stream\":\"index\"}}}\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertEquals(0, Main.commandLine(main).execute("--mcp"));
    assertEquals(2, out.toString().lines().count(), out.toString());
    assertTrue(out.toString().contains("RECORDED_REQUEST_FAILED"), out.toString());
    assertEquals(2, run("a.har", "--mcp").code());
  }

  @Test
  void optionsThatNeedTheNetwork() throws Exception {
    Har har = new Har().playlist(BASE + "index.m3u8", vod("s"));
    assertTrue(run(har, "--watch", "10s").err().contains("--watch doesn't go with a recording"));
    assertTrue(run(har, "-H", "Cookie: a=b").err().contains("--header doesn't go with a recording"));
    Run r = run(BASE + "master.m3u8", "--stream", "x");
    assertEquals(2, r.code());
    assertTrue(r.err().contains("--stream only goes with a recording"), r.err());
  }

  // ---------------------------------------------------------------- what browsers and proxies write

  @Test
  void encodingsOfTheFile() throws Exception {
    String har = new Har().playlist(BASE + "index.m3u8", vod("s")).toString();
    Files.writeString(dir.resolve("bom.har"), "\uFEFF" + har);
    Files.write(dir.resolve("utf16.har"), ("\uFEFF" + har).getBytes(StandardCharsets.UTF_16LE));
    for (String name : List.of("bom.har", "utf16.har")) {
      Run r = run(name);
      assertEquals(0, r.code(), r.err());
      assertEquals(List.of(), r.codes());
    }
  }

  @Test
  void namesOfTheFile() throws Exception {
    Path file = new Har().playlist(BASE + "index.m3u8", vod("s")).write(dir.resolve("My Session.HAR"));
    for (String input : List.of("My Session.HAR", file.toString(), file.toUri().toString())) {
      Run r = run(input);
      assertEquals(0, r.code(), r.err());
      assertEquals(BASE + "index.m3u8", r.report().get("url").asText());
    }
  }

  @Test
  void onlyWhatIsNeeded() throws Exception {
    Har har = new Har().playlist(BASE + "index.m3u8", vod("s"));
    har.response().remove(List.of("headers", "redirectURL"));
    har.last().remove(List.of("time", "timings"));
    ((ObjectNode) har.last().get("request")).remove("headers");
    Run r = run(har);
    assertEquals(0, r.code(), r.err());
    assertEquals(List.of(), r.codes());
  }

  /** Any value can be missing, null or of another type. The seed is fixed, so every run is the same. */
  @Test
  void wrongTypesAreNoUnexpectedError() throws Exception {
    Har har = new Har().redirect(BASE + "start.m3u8", BASE + "master.m3u8").playlist(BASE + "master.m3u8", MASTER)
        .playlist(BASE + "high.m3u8", live(10, "h", 10, 11, 12)).at(7).playlist(BASE + "high.m3u8?_HLS_msn=13", live(11, "h", 11, 12, 13))
        .media(BASE + "h11.ts", new byte[376], 2).failed(BASE + "h12.ts", 404).failed(BASE + "low.m3u8", 0).error("net::ERR_FAILED");
    ObjectMapper json = new ObjectMapper();
    Random random = new Random(42);
    String[] values = {"null", "0", "-1", "1e400", "99999999999999999999", "true", "\"\"", "\"x\"", "\"#EXTM3U\"", "[]", "{}", "[[]]",
        "[null]", "\"base64\"", "\"\\u0000\"", "\"9999-12-31T23:59:59Z\"", "\"0001-01-01T00:00:00+18:00\"", "\"http://[::1\"", "206", "302", "599"};
    for (int i = 0; i < 300; i++) {
      JsonNode root = json.readTree(har.toString());
      List<JsonNode> containers = new ArrayList<>();
      addContainers(root.get("log").get("entries"), containers);
      for (int n = random.nextInt(4); n >= 0; n--) {
        JsonNode c = containers.get(random.nextInt(containers.size()));
        JsonNode value = json.readTree(values[random.nextInt(values.length)]);
        if (c instanceof ArrayNode a && !a.isEmpty()) {
          a.set(random.nextInt(a.size()), value);
        } else if (c instanceof ObjectNode o && !o.isEmpty()) {
          List<String> names = new ArrayList<>();
          o.fieldNames().forEachRemaining(names::add);
          o.set(names.get(random.nextInt(names.size())), value);
        }
      }
      Files.write(dir.resolve("odd.har"), json.writeValueAsBytes(root));
      Run r = run("odd.har", "--segments", "3", "--ffprobe", "/nonexistent");
      assertTrue(r.code() != 4 && r.code() != 2, () -> r.err() + root);
    }
  }

  private static void addContainers(JsonNode node, List<JsonNode> out) {
    if (node.isContainerNode()) {
      out.add(node);
      node.forEach(n -> addContainers(n, out));
    }
  }

  @Test
  void redirectsThatLeadNowhere() throws Exception {
    Run r = run(new Har().playlist(BASE + "index.m3u8", vod("s")).redirect(BASE + "s0.ts", BASE + "a").redirect(BASE + "a", BASE + "b")
        .redirect(BASE + "b", BASE + "a").redirect(BASE + "s1.ts", "http://[bad").redirect(BASE + "s2.ts", "").redirect(BASE + "s3.ts", BASE + "s3.ts"));
    assertEquals(0, r.code(), r.err());
    assertEquals(List.of(), r.codes());
  }

  @Test
  void segmentsThatArePartsOfAFile() throws Exception {
    Har har = new Har().playlist(BASE + "index.m3u8", "#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-TARGETDURATION:6",
        "#EXT-X-MAP:URI=\"v.mp4\",BYTERANGE=\"100@0\"", "#EXTINF:6,", "#EXT-X-BYTERANGE:1000@100", "v.mp4", "#EXTINF:6,",
        "#EXT-X-BYTERANGE:1000@1100", "v.mp4", "#EXT-X-ENDLIST")
        .media(BASE + "v.mp4", new byte[100], 1).status(206).requestHeader("range", "bytes=0-99")
        .media(BASE + "v.mp4", new byte[1000], 1).status(206).requestHeader("Range", "bytes=100-1099");
    Run r = run(har, "--segments", "5", "--ffprobe", "/nonexistent");
    assertEquals(List.of(), r.codes());
    JsonNode segments = r.report().get("playlists").get(0).get("segments");
    assertEquals(1, segments.size(), "the second one isn't in the recording");
    assertEquals(1000, segments.get(0).get("bytes").asInt());
  }

  @Test
  void interstitialsThatTheRecordingHas() throws Exception {
    String range = "#EXT-X-DATERANGE:ID=\"%s\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T12:00:06Z\",DURATION=24,"
        + "X-RESUME-OFFSET=0,X-ASSET-LIST=\"https://ads.example.com/%s\"";
    List<String> playlist = new ArrayList<>(List.of(vod("s")));
    playlist.addAll(4, List.of(String.format(range, "a", "a"), String.format(range, "b", "b"), "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z"));
    Har har = new Har().playlist(BASE + "index.m3u8", playlist.toArray(String[]::new))
        .playlist("https://ads.example.com/a?_HLS_primary_id=1&_HLS_start_offset=0",
            "{\"ASSETS\":[{\"URI\":\"https://ads.example.com/ad.m3u8\",\"DURATION\":24}]}").type("application/json");
    Run r = run(har);
    assertEquals(List.of(), r.codes(), "neither the second list nor the playlist of the ad was requested");
    har.playlist("https://ads.example.com/ad.m3u8?_HLS_primary_id=1", live(0, "ad", 0, 1));
    assertEquals(List.of("INTERSTITIAL_NOT_VOD", "LIVE_WINDOW_TOO_SHORT"), run(har).codes().stream().sorted().toList());
    assertEquals(List.of(), run(har, "--interstitials", "0").codes());
  }

  // ---------------------------------------------------------------- secrets and hostile text

  /** Everything that is marked as a canary is a credential. */
  private static Har secrets() {
    String media = BASE + "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJjYW5hcnkifQ.canarysignature/high.m3u8?sig=canary1";
    String query = "?hdnts=exp=1~acl=/*~hmac=canary2";
    String folder = media.substring(0, media.indexOf("high.m3u8"));
    return new Har().playlist("https://user:canary3@ads.example.com/ad.m3u8?token=canary4", vod("ad"))
        .failed("https://user:canary3@ads.example.com/ad1.ts", 404)
        .playlist(BASE + "master.m3u8?token=canary5", "#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=900000", media.substring(BASE.length()),
            "#EXT-X-STREAM-INF:BANDWIDTH=300000", "low.m3u8?sig=canary6")
        .playlist(media, live(11, "h", 11, 12, 13)).at(8).playlist(media, live(9, "x", 9, 10, 11)).at(14).failed(media, 403)
        .failed(folder + "h12.ts" + query, 403).loaded(folder + "h11.ts" + query, 9).loaded(folder + "h13.ts" + query, 9)
        .failed(BASE + "low.m3u8?sig=canary6", 0).error("net::ERR_FAILED https://x.example.com/?token=canary7")
        .requestHeader("Authorization", "Bearer canary8").requestHeader("Cookie", "token=canary9");
  }

  @ParameterizedTest
  @ValueSource(strings = {"text", "json", "markdown", "html", "sarif", "junit"})
  void redactHidesWhatTheRecordingHas(String format) {
    secrets().write(dir.resolve("s.har"));
    for (String stream : List.of("master", "ads.example")) {
      Output shown = execute(format, "s.har", "--stream", stream);
      assertTrue(shown.out().contains("canary"), "otherwise this test would prove nothing: " + shown.out());
      Output r = execute(format, "s.har", "--stream", stream, "--redact");
      assertEquals(shown.code(), r.code());
      assertFalse((r.out() + r.err()).contains("canary"), () -> r.out() + r.err());
    }
  }

  @Test
  void textOfTheBrowserIsNotTrusted() throws Exception {
    new Har().playlist(BASE + "index.m3u8", vod("s")).failed(BASE + "s0.ts", 0).error("net::ERR_X \u001b[31m<script>alert(1)</script>")
        .write(dir.resolve("e.har"));
    for (String format : List.of("text", "markdown", "html", "sarif", "junit")) {
      Output r = execute(format, "e.har", "-q");
      assertTrue(r.out().contains("net::ERR_X"), r.out());
      assertFalse(r.out().contains("\u001b"), format);
      assertFalse(!format.equals("text") && !format.equals("sarif") && r.out().contains("<script>alert"), format);
    }
  }

  // ---------------------------------------------------------------- with other options

  @Test
  void ignoreFailOnAndBaseline() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", vod("h")).failed(BASE + "h1.ts", 404)
        .loaded(BASE + "h2.ts", 9).loaded(BASE + "h3.ts", 9);
    Path baseline = dir.resolve("baseline.json");
    assertEquals(List.of("RECORDED_REQUEST_FAILED", "RECORDED_SEGMENTS_SLOW"), run(har, "--json", baseline.toString()).codes());
    assertEquals(List.of(), run(har, "--ignore", "RECORDED_*").codes());
    Run slow = run(har, "--ignore", "RECORDED_REQUEST_FAILED");
    assertEquals(0, slow.code());
    assertEquals(List.of("RECORDED_SEGMENTS_SLOW"), slow.codes());
    assertEquals(1, run(har, "--ignore", "RECORDED_REQUEST_FAILED", "--fail-on", "warning").code());
    Run known = run(har, "--baseline", baseline.toString());
    assertEquals(0, known.code());
    assertEquals(List.of(), known.codes());
    har.failed(BASE + "h0.ts", 500);
    assertTrue(run(har, "--baseline", baseline.toString()).text("RECORDED_REQUEST_FAILED").contains("HTTP 500"));
  }

  @Test
  void whatThePlayerGotIsCheckedWithoutVariantsAndSegmentsToo() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", live(11, "h", 11, 12, 13)).at(7)
        .playlist(BASE + "high.m3u8", live(9, "h", 9, 10, 11)).failed(BASE + "h11.ts", 404);
    Run r = run(har, "--variants", "none", "--segments", "0", "--interstitials", "0");
    assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED", "RECORDED_REQUEST_FAILED"), r.codes().stream().sorted().toList());
  }
}
