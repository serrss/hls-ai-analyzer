package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.SteeredStream;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Steering that is unusual but valid, which must give no finding, and servers and manifests that mean harm. */
class SteeringEdgeCasesTest {

  private static final String A = "https://a.example.com/video/";
  private static final String B = "https://b.example.com/video/";

  /** Two pathways with two variants each. */
  private static SteeredStream two(String manifest) {
    return SteeredStream.with(manifest)
        .variant("CDN-A", A + "360.m3u8", "RESOLUTION=640x360,STABLE-VARIANT-ID=\"v360\"")
        .variant("CDN-A", A + "720.m3u8", "RESOLUTION=1280x720,STABLE-VARIANT-ID=\"v720\"")
        .variant("CDN-B", B + "360.m3u8", "RESOLUTION=640x360,STABLE-VARIANT-ID=\"v360\"")
        .variant("CDN-B", B + "720.m3u8", "RESOLUTION=1280x720,STABLE-VARIANT-ID=\"v720\"");
  }

  private static String cloning(String clones) {
    return "{\"VERSION\":1,\"TTL\":300,\"PATHWAY-PRIORITY\":[\"CDN-C\",\"CDN-A\"],\"PATHWAY-CLONES\":[" + clones + "]}";
  }

  private static String clone(String id, String base, String replacement) {
    return "{\"ID\":\"" + id + "\",\"BASE-ID\":\"" + base + "\",\"URI-REPLACEMENT\":" + replacement + "}";
  }

  /** RFC 8216bis §9.12 and §9.13, which name the URIs that the clone has. */
  private static SteeredStream specification(String manifest) {
    SteeredStream s = new SteeredStream().at("https://example.com/videos/video12/mv.m3u8")
        .line("#EXT-X-CONTENT-STEERING:SERVER-URI=\"/steering?video=00012\",PATHWAY-ID=\"CDN-A\"")
        .line("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"A\",NAME=\"English\",DEFAULT=YES,URI=\"eng.m3u8\",LANGUAGE=\"en\","
            + "STABLE-RENDITION-ID=\"Audio-37262\"")
        .line("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"B\",NAME=\"ENGLISH\",DEFAULT=YES,URI=\"https://b.example.com/videos/video12/"
            + "audio-eng.m3u8\",LANGUAGE=\"en\",STABLE-RENDITION-ID=\"Audio-37262\"")
        .serves("eng.m3u8").serves("https://b.example.com/videos/video12/audio-eng.m3u8")
        .variant("CDN-A", "128/video.m3u8", "AUDIO=\"A\",STABLE-VARIANT-ID=\"Video-128\"")
        .variant("CDN-A", "768/video.m3u8", "AUDIO=\"A\",STABLE-VARIANT-ID=\"Video-768\"")
        .variant("CDN-B", "https://backup.example.com/videos/video12/128/video.m3u8", "AUDIO=\"B\",STABLE-VARIANT-ID=\"Video-128\"")
        .variant("CDN-B", "https://backup.example.com/videos/video12/768/video.m3u8", "AUDIO=\"B\",STABLE-VARIANT-ID=\"Video-768\"");
    s.net().ok("https://example.com/steering?video=00012", manifest);
    return s;
  }

  // ---------------------------------------------------------------- valid

  @Test
  void theExampleInTheSpecification() throws Exception {
    assertEquals(List.of(), specification("""
        {"VERSION": 1, "TTL": 300, "RELOAD-URI": "https://example.com/steering?video=00012&session=123",
         "PATHWAY-PRIORITY": ["CDN-A", "CDN-B"]}""").findings());
  }

  @Test
  void theCloneInTheSpecification() throws Exception {
    SteeredStream s = specification("""
        {"VERSION": 1, "TTL": 300, "PATHWAY-PRIORITY": ["CDN-A-CLONE", "CDN-A"], "PATHWAY-CLONES": [
          {"BASE-ID": "CDN-A", "ID": "CDN-A-CLONE", "URI-REPLACEMENT": {"HOST": "b2.example.com",
           "PARAMS": {"token": "dkfs1239414"},
           "PER-VARIANT-URIS": {"Video-768": "https://pv.example.com/videos/video12/768/video.m3u8"},
           "PER-RENDITION-URIS": {"Audio-37262": "https://pr.example.com/videos/video12/audio-eng.m3u8?a=1"}}}]}""")
        .serves("https://b2.example.com/videos/video12/128/video.m3u8?token=dkfs1239414")
        .serves("https://pv.example.com/videos/video12/768/video.m3u8")
        .serves("https://pr.example.com/videos/video12/audio-eng.m3u8?a=1");
    assertEquals(List.of(), s.findings(), s.net().calledUris().toString());
    assertEquals(1, s.net().callsTo("https://b2.example.com/videos/video12/128/video.m3u8?token=dkfs1239414"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-B\"]}",
      "{\"PATHWAY-PRIORITY\":[\"CDN-A\",\"CDN-B\"],\"TTL\":1,\"VERSION\":1}",
      "{\"VERSION\":1,\"TTL\":86400,\"PATHWAY-PRIORITY\":[\"CDN-A\"],\"PATHWAY-CLONES\":[]}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"],\"RELOAD-URI\":\"next?session=1\"}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"],\"RELOAD-URI\":\"//steer2.example.com/x\"}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"],\"X-COM-EXAMPLE\":{\"a\":[1,null,{\"VERSION\":9}]},\"ttl\":-1}",
      "\r\n\t {\"VERSION\" : 1 , \"PATHWAY-PRIORITY\" : [ \"CDN-A\" ] } \n\n",
      "\uFEFF{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"]}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"\\u0043DN-A\"]}"})
  void validManifests(String json) throws Exception {
    assertEquals(List.of(), two(json).findings());
  }

  @ParameterizedTest
  @ValueSource(strings = {".", "..", "-", "_", "0", "cdn.eu-west_1.2026"})
  void pathwayIdsWithUnusualNames(String id) throws Exception {
    assertEquals(List.of(), SteeredStream.with("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"" + id + "\",\"B\"]}")
        .variant(id, A + "360.m3u8", "").variant("B", B + "360.m3u8", "").findings());
  }

  @Test
  void pathwaysThatDifferOnlyInWhatViewersDoNotSee() throws Exception {
    SteeredStream s = SteeredStream.with("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"A\",\"B\"]}")
        .line("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en\",URI=\"" + A + "en.m3u8\"")
        .line("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"b\",NAME=\"en\",URI=\"" + B + "en.m3u8\"")
        .serves(A + "en.m3u8").serves(B + "en.m3u8");
    s.line("#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"a\",PATHWAY-ID=\"A\",RESOLUTION=640x360,CODECS=\"avc1.4d401f,mp4a.40.2\"")
        .line(A + "360.m3u8").serves(A + "360.m3u8");
    s.line("#EXT-X-STREAM-INF:CODECS=\"mp4a.40.5, avc1.64001f\",BANDWIDTH=2100000,AVERAGE-BANDWIDTH=1900000,"
        + "RESOLUTION=640x360,PATHWAY-ID=\"B\",AUDIO=\"b\"").line(B + "360.m3u8").serves(B + "360.m3u8");
    assertEquals(List.of(), s.findings());
  }

  @Test
  void theOrderOfVariantsAndPathwaysDoesNotMatter() throws Exception {
    assertEquals(List.of(), SteeredStream.with("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"A\",\"B\"]}")
        .variant("B", B + "720.m3u8", "RESOLUTION=1280x720").variant("A", A + "360.m3u8", "RESOLUTION=640x360")
        .variant("A", A + "720.m3u8", "RESOLUTION=1280x720").variant("B", B + "360.m3u8", "RESOLUTION=640x360").findings());
  }

  @Test
  void aServerUriWithAVariable() throws Exception {
    SteeredStream s = new SteeredStream().line("#EXT-X-VERSION:8").line("#EXT-X-DEFINE:NAME=\"host\",VALUE=\"steer.example.com\"")
        .line("#EXT-X-CONTENT-STEERING:SERVER-URI=\"https://{$host}/manifest\",PATHWAY-ID=\"CDN-B\"")
        .variant("CDN-A", A + "360.m3u8", "").variant("CDN-B", B + "360.m3u8", "");
    s.net().ok(SteeredStream.SERVER, "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-B\"]}");
    assertEquals(List.of(), s.findings());
    assertEquals(1, s.net().callsTo(SteeredStream.SERVER));
  }

  @Test
  void aManifestBehindARedirect() throws Exception {
    URI moved = URI.create("https://eu.steer.example.com/manifest");
    SteeredStream s = two("");
    s.net().respond(SteeredStream.SERVER, c -> new Response(c.uri(), moved, 200,
        "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"],\"TTL\":0}".getBytes(StandardCharsets.UTF_8), "application/json", 1, false));
    assertEquals(moved.toString(), single(s.findings(), "STEERING_MANIFEST_INVALID").source());
  }

  @ParameterizedTest
  @ValueSource(strings = {"data:,", "data:application/json,", "DATA:application/json;charset=utf-8,", "data:;charset=UTF-8,"})
  void manifestsInThePlaylistAreNotRequested(String start) throws Exception {
    SteeredStream s = new SteeredStream().line("#EXT-X-CONTENT-STEERING:SERVER-URI=\"" + start
        + "%7B%22VERSION%22%3A1%2C%22PATHWAY-PRIORITY%22%3A%5B%22CDN-A%22%5D,%22X%22:%22a+b%22%7D\"")
        .variant("CDN-A", A + "360.m3u8", "").variant("CDN-B", B + "360.m3u8", "");
    assertEquals(List.of(), s.findings());
    assertEquals(3, s.net().calls().size(), "the master playlist and two variants: " + s.net().calledUris());
  }

  @ParameterizedTest
  @ValueSource(strings = {"data:", "data:application/json", "data:application/json,%zz", "data:application/json;base64,e30", "data:,[]"})
  void manifestsInThePlaylistThatAreBroken(String uri) throws Exception {
    SteeredStream s = new SteeredStream().line("#EXT-X-CONTENT-STEERING:SERVER-URI=\"" + uri + "\"")
        .variant("CDN-A", A + "360.m3u8", "").variant("CDN-B", B + "360.m3u8", "");
    List<Finding> f = s.findings();
    assertFalse(f.isEmpty());
    f.forEach(x -> assertTrue(x.severity() == Severity.ERROR && x.source().equals(SteeredStream.MASTER), describe(f)));
  }

  @Test
  void withoutVariantsTheSteeringServerIsLeftAlone() throws Exception {
    SteeredStream s = two("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"]}");
    assertEquals(List.of(), codes(s.findings(AnalysisOptions.VariantMode.NONE)));
    assertEquals(0, s.net().callsTo(SteeredStream.SERVER));
    s.findings(AnalysisOptions.VariantMode.FIRST);
    assertEquals(1, s.net().callsTo(SteeredStream.SERVER));
  }

  // ---------------------------------------------------------------- servers

  @ParameterizedTest
  @ValueSource(ints = {400, 403, 404, 410, 429, 500})
  void serversThatRefuse(int status) throws Exception {
    SteeredStream s = two("");
    s.net().status(SteeredStream.SERVER, status);
    Finding f = single(s.findings(), "STEERING_SERVER_UNREACHABLE");
    assertEquals(Severity.WARNING, f.severity());
    assertTrue(f.message().contains("HTTP " + status), f.message());
    assertEquals(SteeredStream.MASTER, f.source());
    assertEquals(2, f.line());
    assertEquals(1, s.net().callsTo(SteeredStream.SERVER), "it isn't asked again");
  }

  @Test
  void aServerThatDoesNotAnswerInTime() throws Exception {
    SteeredStream s = two("");
    s.net().fail(SteeredStream.SERVER, "timed out after 5s");
    assertTrue(single(s.findings(), "STEERING_SERVER_UNREACHABLE").message().contains("timed out after 5s"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"canary <html>", "{\"canary\":", "\"canary\"", "{\"VERSION\":1} canary", "{'VERSION':1,'canary':2}"})
  void otherAnswersAreNotQuoted(String body) throws Exception {
    List<Finding> f = two(body).findings();
    assertEquals(List.of("STEERING_MANIFEST_INVALID"), codes(f));
    assertFalse(f.toString().contains("canary"), f.toString());
  }

  @Test
  void hugeAndDeepManifests() throws Exception {
    SteeredStream s = two("[".repeat(200_000));
    assertEquals(List.of("STEERING_MANIFEST_INVALID"), codes(s.findings()));
    long limit = s.net().calls().stream().filter(c -> c.uri().toString().equals(SteeredStream.SERVER)).findFirst().orElseThrow()
        .maxBytes();
    assertTrue(limit <= 1024 * 1024, "at most 1 MB is read, not " + limit);
    assertEquals(List.of("STEERING_MANIFEST_INVALID"), codes(two("{\"VERSION\":" + "9".repeat(100_000) + "}").findings()).stream()
        .distinct().toList());
  }

  @Test
  void longNamesAreCut() throws Exception {
    String id = "x".repeat(100_000);
    List<Finding> f = two("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"" + id + "\",\"CDN-A\",\"" + id + "y\"]}").findings();
    assertTrue(single(f, "STEERING_PRIORITY_UNKNOWN").message().length() < 400, describe(f));
  }

  // ---------------------------------------------------------------- clones

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "https://a.example.com:8443/x/360.m3u8?q=1%202 | {'HOST':'c.example.com'} | https://c.example.com:8443/x/360.m3u8?q=1%202",
      "https://a.example.com/x/360.m3u8 | {'HOST':'c.example.com:444'} | https://c.example.com:444/x/360.m3u8",
      "360.m3u8?q=1 | {'HOST':'c.example.com'} | https://c.example.com/video/360.m3u8?q=1",
      "360.m3u8 | {'PARAMS':{'cdn':'c'}} | https://example.com/video/360.m3u8?cdn=c",
      "360.m3u8?q=1 | {'PARAMS':{'a':'x&y=z','b':'ü'}} | https://example.com/video/360.m3u8?q=1&a=x%26y%3Dz&b=%C3%BC",
      "360.m3u8 | {'HOST':'c.example.com','PER-VARIANT-URIS':{'other':'https://d.example.com/x'}} | https://c.example.com/video/360.m3u8",
      "360.m3u8 | {'HOST':'[2001:db8::5]:8443'} | https://[2001:db8::5]:8443/video/360.m3u8"})
  void theFirstVariantOfAClone(String variant, String replacement, String expected) throws Exception {
    SteeredStream s = SteeredStream.with(cloning(clone("CDN-C", "CDN-A", replacement.replace('\'', '"'))))
        .variant("CDN-A", variant, "STABLE-VARIANT-ID=\"v360\"").variant("CDN-B", B + "360.m3u8", "").serves(expected);
    assertEquals(List.of(), s.findings(), s.net().calledUris().toString());
    assertEquals(1, s.net().callsTo(expected), s.net().calledUris().toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"\"", "5", "null", "\"c.example.com/evil\"", "\"user@c.example.com\"", "\"https://c.example.com\"",
      "\"c.example.com:123456\"", "\"c.example.com\\r\\nX: y\"", "\"c.example.com?\""})
  void hostsThatAreNone(String host) throws Exception {
    SteeredStream s = two(cloning(clone("CDN-C", "CDN-A", "{\"HOST\":" + host + "}")));
    assertEquals(List.of("STEERING_MANIFEST_INVALID"), codes(s.findings()));
    assertEquals(6, s.net().calls().size(), "nothing is requested for the clone: " + s.net().calledUris());
  }

  @Test
  void aCloneThatLeadsToSomethingElse() throws Exception {
    SteeredStream s = two(cloning(clone("CDN-C", "CDN-A", "{\"HOST\":\"c.example.com\"}")));
    s.net().ok("https://c.example.com/video/360.m3u8", "<html>canary");
    Finding f = single(s.findings(), "STEERING_CLONE_UNREACHABLE");
    assertTrue(f.message().contains("not an HLS playlist") && !f.message().contains("canary"), f.message());
    assertEquals(SteeredStream.SERVER, f.source());
  }

  @Test
  void aCloneOfAClone() throws Exception {
    assertEquals(List.of(), two(cloning(clone("CDN-C", "CDN-A", "{\"HOST\":\"c.example.com\"}") + ","
        + clone("CDN-D", "CDN-C", "{\"HOST\":\"d.example.com\"}"))).serves("https://c.example.com/video/360.m3u8")
        .serves("https://d.example.com/video/360.m3u8").findings());
    List<Finding> f = two(cloning(clone("CDN-D", "CDN-C", "{\"HOST\":\"d.example.com\"}") + ","
        + clone("CDN-C", "CDN-A", "{\"HOST\":\"c.example.com\"}"))).serves("https://c.example.com/video/360.m3u8").findings();
    assertTrue(single(f, "STEERING_MANIFEST_INVALID").message().contains("nor defined before it"), describe(f));
  }

  @Test
  void aCloneOfItself() throws Exception {
    assertEquals(List.of("STEERING_MANIFEST_INVALID"), codes(two(cloning(clone("CDN-C", "CDN-C", "{}"))).findings()));
  }

  @Test
  void thousandsOfClones() throws Exception {
    StringBuilder clones = new StringBuilder();
    for (int i = 0; i < 5_000; i++) {
      clones.append(i == 0 ? "" : ",").append(clone("C" + i, "CDN-A", "{\"HOST\":\"c" + i + ".example.com\"}"));
    }
    SteeredStream s = two("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"C4999\",\"CDN-A\"],\"PATHWAY-CLONES\":[" + clones + "]}");
    List<Finding> f = s.findings();
    assertEquals(SteeringChecker.MAX_CLONES, f.size(), describe(f.subList(0, Math.min(8, f.size()))));
    MapFetcher net = s.net();
    assertEquals(6 + SteeringChecker.MAX_CLONES, net.calls().size());
  }
}
