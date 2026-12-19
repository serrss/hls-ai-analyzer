package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --interstitials} through the command line. Two local servers stand for the origin and the ad server. */
class InterstitialCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  @TempDir
  Path work;

  private TestServer origin;
  private TestServer ads;

  private record Run(int code, String out, String err) {}

  @BeforeEach
  void start() throws IOException {
    origin = TestServer.start();
    ads = TestServer.start();
  }

  @AfterEach
  void stop() {
    origin.close();
    ads.close();
  }

  private Run check(String... args) {
    Main main = new Main();
    main.env = Map.of();
    main.workingDir = work;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("--no-ai", "--segments", "0"));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private JsonNode json(String... args) throws IOException {
    List<String> all = new ArrayList<>(List.of("-q", "-f", "json"));
    all.addAll(List.of(args));
    Run r = check(all.toArray(String[]::new));
    assertEquals("", r.err());
    return JSON.readTree(r.out());
  }

  private static List<String> codes(JsonNode report) {
    return report.path("findings").findValuesAsText("code");
  }

  private static String tag(String id, String attributes) {
    return "#EXT-X-DATERANGE:ID=\"" + id + "\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T00:00:04Z\","
        + "X-RESUME-OFFSET=0," + attributes;
  }

  /** A recording of 30 seconds. The first tag is on line 5. */
  private static String content(String... tags) {
    return lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:10", "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z",
        String.join("\n", tags), "#EXTINF:10,", "a.ts", "#EXTINF:10,", "b.ts", "#EXTINF:10,", "c.ts", "#EXT-X-ENDLIST");
  }

  private static String ad(int seconds) {
    return lines("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXTINF:" + seconds + ",", "ad.ts", "#EXT-X-ENDLIST");
  }

  private static TestServer.Handler list(String... assets) {
    return TestServer.text(200, "application/json", "{\"ASSETS\":[" + String.join(",", assets) + "]}");
  }

  private static String asset(String uri, int seconds) {
    return "{\"URI\":\"" + uri + "\",\"DURATION\":" + seconds + "}";
  }

  /** A stream with five different ads. */
  private String fiveAds() {
    String[] tags = new String[5];
    for (int i = 0; i < 5; i++) {
      tags[i] = tag("ad" + i, "DURATION=10,X-ASSET-URI=\"" + ads.uri("/" + i + ".m3u8") + "\"");
      ads.playlist("/" + i + ".m3u8", ad(10));
    }
    origin.playlist("/main.m3u8", content(tags));
    return origin.uri("/main.m3u8").toString();
  }

  // ------------------------------------------------------------------ the option

  @Test
  void threeAreLoadedByDefault() throws Exception {
    JsonNode r = json(fiveAds());
    assertEquals(List.of("/0.m3u8", "/1.m3u8", "/2.m3u8"), ads.requests().stream().map(TestServer.Request::path).toList());
    assertEquals(List.of(), codes(r));
    assertEquals("5 different interstitials are scheduled. 3 of them were loaded (--interstitials N loads more).",
        r.path("notes").get(0).asText());
  }

  @ParameterizedTest
  @CsvSource({"0, 0, false", "1, 1, true", "5, 5, false", "2147483647, 5, false"})
  void asManyAsAskedFor(String option, int loaded, boolean note) throws Exception {
    JsonNode r = json("--interstitials", option, fiveAds());
    assertEquals(loaded, ads.requests().size());
    assertEquals(note, r.path("notes").toString().contains("interstitials"), r.path("notes").toString());
    assertEquals(1, origin.requests().size());
  }

  @Test
  void theLastValueWins() throws Exception {
    json("--interstitials", "0", fiveAds(), "--interstitials=2");
    assertEquals(2, ads.requests().size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"-1", "-2147483648", "2147483648", "two", "1.5", ""})
  void otherValuesAreUsageErrors(String value) {
    Run r = check("--interstitials=" + value, fiveAds());
    assertEquals(2, r.code(), r.err());
    assertTrue(r.err().contains("--interstitials"), r.err());
    assertEquals("", r.out());
    assertEquals(0, origin.requests().size() + ads.requests().size(), "nothing is fetched");
  }

  @Test
  void helpNamesTheOptionAndItsDefault() {
    String help = check("--help").out().replaceAll("\\s+", " ");
    assertTrue(help.contains("--interstitials=N"), help);
    assertTrue(help.contains("sends requests to the ad server; 0 disables (default: 3)"), help);
  }

  // ------------------------------------------------------------------ requests

  @Test
  void relativeUrisFollowRedirects() throws Exception {
    origin.route("/go.m3u8", TestServer.redirect(302, "/vod/a/index.m3u8"))
        .playlist("/vod/a/index.m3u8", content(tag("ad", "DURATION=20,X-ASSET-LIST=\"../ads/list.json?id=1\"")))
        .route("/vod/ads/list.json", TestServer.redirect(307, ads.base() + "/decision/7.json"));
    ads.route("/decision/7.json", list(asset(ads.base() + "/r/ad.m3u8", 10), asset(ads.base() + "/plain.m3u8", 10)))
        .route("/r/ad.m3u8", TestServer.redirect(301, "/cdn/7/master.m3u8"))
        .playlist("/cdn/7/master.m3u8", lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"", "v/low.m3u8"))
        .playlist("/cdn/7/v/low.m3u8", ad(10))
        .playlist("/plain.m3u8", ad(10));

    JsonNode r = json(origin.uri("/go.m3u8").toString());
    assertEquals(List.of(), codes(r), r.toString());
    assertEquals("id=1", origin.requests("/vod/ads/list.json").get(0).query());
    List<String> reported = new ArrayList<>();
    r.path("playlists").forEach(p -> {
      if (p.path("role").asText().equals("interstitial")) {
        reported.add(p.path("uri").asText());
      }
    });
    assertEquals(List.of(ads.base() + "/cdn/7/master.m3u8", ads.base() + "/cdn/7/v/low.m3u8", ads.base() + "/plain.m3u8"),
        reported);
  }

  @Test
  void aProblemInARedirectedListNamesWhereItCameFrom() throws Exception {
    origin.playlist("/main.m3u8", content(tag("ad", "X-ASSET-LIST=\"list.json\"")))
        .route("/list.json", TestServer.redirect(302, ads.base() + "/l/7.json"));
    ads.route("/l/7.json", list(asset("ad.m3u8", 10))).playlist("/l/ad.m3u8", ad(10));
    JsonNode r = json(origin.uri("/main.m3u8").toString());
    assertEquals(List.of("INTERSTITIAL_LIST_INVALID"), codes(r));
    assertEquals(ads.base() + "/l/7.json", r.path("findings").get(0).path("source").asText());
    assertEquals(0, ads.requests("/l/ad.m3u8").size(), "only X-ASSET-LIST itself may be relative");
  }

  @Test
  void aListThatRedirectsToItselfEnds() throws Exception {
    origin.playlist("/main.m3u8", content(tag("ad", "X-ASSET-LIST=\"list.json\"")))
        .route("/list.json", TestServer.redirect(302, "/list.json"));
    JsonNode r = json(origin.uri("/main.m3u8").toString());
    assertEquals(List.of("INTERSTITIAL_UNREACHABLE"), codes(r));
    assertTrue(r.path("findings").get(0).path("message").asText().contains("too many redirects"), r.toString());
    assertEquals(5, r.path("findings").get(0).path("line").asInt());
  }

  @Test
  void theAdServerDoesNotGetTheHeadersForTheOrigin() throws Exception {
    origin.playlist("/main.m3u8", content(tag("a", "X-ASSET-URI=\"" + ads.uri("/ad.m3u8") + "\""),
        tag("b", "X-ASSET-LIST=\"list.json\""))).route("/list.json", list(asset(ads.uri("/listed.m3u8").toString(), 10)));
    ads.playlist("/ad.m3u8", ad(10)).playlist("/listed.m3u8", ad(10));
    json("-H", "Authorization: Bearer fake-login", origin.uri("/main.m3u8").toString());
    assertEquals("Bearer fake-login", origin.requests("/list.json").get(0).header("Authorization"));
    assertEquals(2, ads.requests().size());
    ads.requests().forEach(r -> assertNull(r.header("Authorization"), r.toString()));
  }

  // ------------------------------------------------------------------ local files

  @Test
  void aLocalPlaylistMayUseLocalAds() throws Exception {
    Path ad = Files.writeString(work.resolve("ad.m3u8"), ad(10));
    Files.writeString(work.resolve("ads.json"), "{\"ASSETS\":[" + asset(ad.toUri().toString(), 10) + "]}");
    Files.writeString(work.resolve("main.m3u8"), content(tag("ad", "DURATION=10,X-ASSET-LIST=\"ads.json\"")));
    JsonNode r = json("main.m3u8");
    assertEquals(List.of(), codes(r), r.toString());
    assertEquals(2, r.path("playlists").size());
  }

  @Test
  void aRemotePlaylistCannotReadLocalFilesThroughAnAd() throws Exception {
    String file = Files.writeString(work.resolve("ad.m3u8"), ad(10).replace("ad.ts", "private.ts")).toUri().toString();
    origin.playlist("/main.m3u8", content(tag("a", "X-ASSET-URI=\"" + file + "\""), tag("b", "X-ASSET-LIST=\"" + file + "?b\""),
        tag("c", "X-ASSET-LIST=\"list.json\""))).route("/list.json", list(asset(file + "?c", 10)));
    JsonNode r = json(origin.uri("/main.m3u8").toString());
    assertEquals(3, codes(r).stream().filter("INTERSTITIAL_UNREACHABLE"::equals).count(), r.toString());
    assertEquals(3, r.toString().split("refusing to read a local file", -1).length - 1, r.toString());
    assertEquals(1, r.path("playlists").size(), "no ad was read");
    assertFalse(r.toString().contains("private.ts"), r.toString());
  }

  // ------------------------------------------------------------------ reports

  @ParameterizedTest
  @ValueSource(strings = {"text", "json", "markdown", "html", "sarif", "junit"})
  void redactHidesTheTokensOfAds(String format) throws Exception {
    List<String> secrets = new ArrayList<>();
    for (String name : List.of("list", "path", "variant", "password", "start", "nested")) {
      secrets.add("fake" + "-" + name + "-" + "9c41");
    }
    String path = "/hdntl=exp=1700000000~acl=/*~hmac=" + secrets.get(1) + "/ad.m3u8";
    String nested = "/proxy.m3u8?u=https%253A%252F%252Fo.example.com%252Fa%253Ftoken%253D" + secrets.get(5);
    origin.playlist("/main.m3u8", content(tag("a", "X-ASSET-LIST=\"" + ads.base() + "/list.json?token%5B%5D=" + secrets.get(0) + "\""),
        tag("b", "X-ASSET-URI=\"http://viewer:" + secrets.get(3) + "@127.0.0.1:" + ads.port() + "/gone.m3u8?st=" + secrets.get(4)
            + "\"")));
    ads.route("/list.json", list(asset(ads.base() + path, 10), asset(ads.base() + nested, 10), "{}"))
        .playlist(path, lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"", "low.m3u8?sig=" + secrets.get(2)));
    String url = origin.uri("/main.m3u8").toString();

    Run plain = check("-f", "json", url);
    for (String s : secrets) {
      assertTrue(plain.out().contains(s), "without --redact, the report shows " + s + ":\n" + plain.out());
    }
    Path side = work.resolve("side.json");
    Run hidden = check("--redact", "-f", format, "--json", side.toString(), url);
    for (String s : secrets) {
      assertFalse(hidden.out().contains(s), s + " in " + format + ":\n" + hidden.out());
      assertFalse(hidden.err().contains(s), s + " in stderr:\n" + hidden.err());
      assertFalse(Files.readString(side).contains(s), s + " in --json");
    }
    assertTrue(hidden.err().contains("token%5B%5D=REDACTED"), hidden.err());
    assertEquals(plain.code(), hidden.code());
    assertEquals(codes(JSON.readTree(plain.out())), codes(JSON.readTree(Files.readString(side))));
  }

  @Test
  void aBrokenAdFailsTheRunUnlessItIsIgnored() {
    origin.playlist("/main.m3u8", content(tag("ad", "X-ASSET-URI=\"" + ads.uri("/gone.m3u8") + "\"")));
    String url = origin.uri("/main.m3u8").toString();
    assertEquals(1, check("-q", url).code());
    assertEquals(0, check("-q", "--interstitials", "0", url).code());
    assertEquals(0, check("-q", "--ignore", "INTERSTITIAL_*", url).code());
  }

  @Test
  void aBaselineKnowsAnAdWhateverItsToken() throws Exception {
    Path before = work.resolve("before.json");
    String url = origin.uri("/main.m3u8").toString();
    ads.route("/list.json", TestServer.text(200, "application/json", "{}"));
    for (String token : List.of("one", "two")) {
      origin.playlist("/main.m3u8", content(tag("a", "X-ASSET-LIST=\"" + ads.uri("/list.json?token=" + token) + "\""),
          tag("b", "X-ASSET-URI=\"" + ads.uri("/gone.m3u8?token=" + token) + "\"")));
      if (token.equals("one")) {
        assertEquals(2, codes(json("--json", before.toString(), url)).size());
      } else {
        assertEquals(List.of(), codes(json("--baseline", before.toString(), url)));
      }
    }
  }

  @Test
  void watchDoesNotFollowAnAdInsteadOfTheContent() throws Exception {
    origin.playlist("/main.m3u8", content(tag("ad", "X-ASSET-URI=\"" + ads.uri("/live.m3u8") + "\"")));
    ads.playlist("/live.m3u8", content().replace("#EXT-X-ENDLIST\n", ""));
    JsonNode r = json("--watch", "2s", origin.uri("/main.m3u8").toString());
    assertEquals(List.of("INTERSTITIAL_NOT_VOD"), codes(r), r.toString());
    assertTrue(r.path("notes").toString().contains("no live media playlist to watch"), r.path("notes").toString());
    assertEquals(1, ads.requests("/live.m3u8").size());
  }
}
