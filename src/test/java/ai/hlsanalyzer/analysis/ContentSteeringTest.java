package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** EXT-X-CONTENT-STEERING, the pathways of a master playlist and the steering manifest. */
class ContentSteeringTest {

  private static final String MASTER = "https://example.com/master.m3u8";
  private static final String SERVER = "https://steer.example.com/manifest?video=1";
  private static final String VOD = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n";
  private static final String GOOD = "{\"VERSION\":1,\"TTL\":300,\"RELOAD-URI\":\"https://steer.example.com/next\","
      + "\"PATHWAY-PRIORITY\":[\"CDN-B\",\"CDN-A\"]}";

  private final MapFetcher net = new MapFetcher();

  private static String master(String steering, String... pathwaysAndHeights) {
    StringBuilder s = new StringBuilder("#EXTM3U\n" + steering + "\n");
    for (String v : pathwaysAndHeights) {
      String[] p = v.split(":");
      s.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(Integer.parseInt(p[1]) * 2000).append(",RESOLUTION=640x").append(p[1])
          .append(",CODECS=\"avc1.4d401f\",STABLE-VARIANT-ID=\"v").append(p[1]).append('"')
          .append(p[0].isEmpty() ? "" : ",PATHWAY-ID=\"" + p[0] + "\"").append('\n')
          .append("https://").append(p[0].isEmpty() ? "cdn" : p[0].toLowerCase()).append(".example.com/").append(p[1]).append(".m3u8\n");
    }
    return s.toString();
  }

  private static String tag(String attributes) {
    return "#EXT-X-CONTENT-STEERING:" + attributes;
  }

  private static String two() {
    return master(tag("SERVER-URI=\"" + SERVER + "\",PATHWAY-ID=\"CDN-A\""), "CDN-A:360", "CDN-A:720", "CDN-B:360", "CDN-B:720");
  }

  private List<Finding> findings(String master) throws Exception {
    net.ok(MASTER, master);
    for (String host : List.of("cdn", "cdn-a", "cdn-b")) {
      net.ok("https://" + host + ".example.com/360.m3u8", VOD).ok("https://" + host + ".example.com/720.m3u8", VOD);
    }
    return new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0), null)
        .analyze(URI.create(MASTER)).findings();
  }

  private static List<String> codes(List<Finding> f) {
    return f.stream().map(Finding::code).toList();
  }

  private List<Finding> manifest(String json) throws Exception {
    net.ok(SERVER, json);
    return findings(two());
  }

  @Test
  void aCorrectSetup() throws Exception {
    assertEquals(List.of(), manifest(GOOD));
    assertEquals(1, net.calls().stream().filter(c -> c.uri().toString().equals(SERVER)).count());
  }

  @Test
  void withoutSteeringNothingIsRequested() throws Exception {
    assertEquals(List.of(), findings(master("#EXT-X-VERSION:3", ":360", ":720")));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "PATHWAY-ID=\"CDN-A\" | requires SERVER-URI",
      "SERVER-URI=\"\",PATHWAY-ID=\"CDN-A\" | requires SERVER-URI",
      "SERVER-URI=\"https://exa mple.com/\" | not a valid URI"})
  void anInvalidTag(String attributes, String message) throws Exception {
    List<Finding> f = findings(master(tag(attributes), "CDN-A:360", "CDN-B:360"));
    assertEquals(List.of("STEERING_INVALID"), codes(f));
    assertTrue(f.get(0).message().contains(message), f.toString());
    assertEquals(2, f.get(0).line());
  }

  @Test
  void twoTags() throws Exception {
    net.ok(SERVER, GOOD);
    List<Finding> f = findings(two() + tag("SERVER-URI=\"" + SERVER + "\"") + "\n");
    assertEquals(List.of("STEERING_INVALID"), codes(f));
  }

  @Test
  void theFirstPathwayMustExist() throws Exception {
    net.ok(SERVER, GOOD);
    List<Finding> f = findings(two().replace("\",PATHWAY-ID=\"CDN-A\"\n#EXT-X-STREAM", "\",PATHWAY-ID=\"cdn-a\"\n#EXT-X-STREAM"));
    assertEquals(List.of("STEERING_PATHWAY_UNKNOWN"), codes(f));
    assertTrue(f.get(0).message().contains("The variants are in \"CDN-A\", \"CDN-B\""), f.toString());
  }

  @Test
  void variantsWithoutAPathwayAreInTheDefaultOne() throws Exception {
    net.ok(SERVER, "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\".\"]}");
    assertEquals(List.of("STEERING_ONE_PATHWAY"),
        codes(findings(master(tag("SERVER-URI=\"" + SERVER + "\",PATHWAY-ID=\".\""), ":360", ":720"))));
  }

  @Test
  void aPathwayThatLacksAVariant() throws Exception {
    List<Finding> f = findings(master("", "CDN-A:360", "CDN-A:720", "CDN-B:360"));
    assertEquals(List.of("STEERING_PATHWAYS_DIFFER"), codes(f));
    assertTrue(f.get(0).message().contains("\"CDN-B\" lacks 1 of the 2 variants of \"CDN-A\" (640x720 avc1)"), f.toString());
  }

  @Test
  void aServerThatDoesNotAnswer() throws Exception {
    net.status(SERVER, 503);
    List<Finding> f = findings(two());
    assertEquals(List.of("STEERING_SERVER_UNREACHABLE"), codes(f));
    assertTrue(f.get(0).message().contains("HTTP 503"), f.toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "<html>", "[]", "null", "{\"VERSION\":1}", "{\"PATHWAY-PRIORITY\":[\"CDN-A\"]}",
      "{\"VERSION\":2,\"PATHWAY-PRIORITY\":[\"CDN-A\"]}", "{\"VERSION\":\"1\",\"PATHWAY-PRIORITY\":[\"CDN-A\"]}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[]}", "{\"VERSION\":1,\"PATHWAY-PRIORITY\":\"CDN-A\"}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\",\"CDN-A\"]}", "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN A\"]}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[1]}", "{\"VERSION\":1,\"TTL\":0,\"PATHWAY-PRIORITY\":[\"CDN-A\"]}",
      "{\"VERSION\":1,\"TTL\":\"300\",\"PATHWAY-PRIORITY\":[\"CDN-A\"]}",
      "{\"VERSION\":1,\"RELOAD-URI\":5,\"PATHWAY-PRIORITY\":[\"CDN-A\"]}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"],\"PATHWAY-CLONES\":{}}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"],\"PATHWAY-CLONES\":[{\"ID\":\"X\"}]}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"],\"PATHWAY-CLONES\":[{\"ID\":\"X\",\"BASE-ID\":\"Y\",\"URI-REPLACEMENT\":{}}]}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"],\"PATHWAY-CLONES\":[{\"ID\":\"CDN-B\",\"BASE-ID\":\"CDN-A\",\"URI-REPLACEMENT\":{}}]}",
      "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-A\"],\"PATHWAY-CLONES\":[{\"ID\":\"X\",\"BASE-ID\":\"CDN-A\",\"URI-REPLACEMENT\":{\"HOST\":\"a b\"}}]}"})
  void anInvalidManifest(String json) throws Exception {
    List<Finding> f = manifest(json);
    assertEquals(List.of("STEERING_MANIFEST_INVALID"), codes(f), json);
    assertEquals(SERVER, f.get(0).source());
  }

  @Test
  void prioritiesThatThePlaylistDoesNotHave() throws Exception {
    List<Finding> some = manifest("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-C\",\"CDN-A\"]}");
    assertEquals(List.of("STEERING_PRIORITY_UNKNOWN"), codes(some));
    assertEquals(Severity.WARNING, some.get(0).severity());
    List<Finding> all = manifest("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-C\",\"CDN-D\"]}");
    assertEquals(Severity.ERROR, all.get(0).severity());
    assertTrue(all.get(0).message().contains("has no effect"), all.toString());
  }

  private static String clone(String replacement) {
    return "{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-C\",\"CDN-A\"],\"PATHWAY-CLONES\":[{\"ID\":\"CDN-C\",\"BASE-ID\":\"CDN-A\","
        + "\"URI-REPLACEMENT\":" + replacement + "}]}";
  }

  @Test
  void clonesAreTried() throws Exception {
    net.ok("https://cdn-c.example.com/360.m3u8?t=a%20b&x=1", VOD);
    assertEquals(List.of(), manifest(clone("{\"HOST\":\"cdn-c.example.com\",\"PARAMS\":{\"t\":\"a b\",\"x\":1}}")));
    net.ok("https://other.example.com/low.m3u8", VOD);
    assertEquals(List.of(), manifest(clone("{\"HOST\":\"nowhere.example.com\",\"PER-VARIANT-URIS\":{\"v360\":"
        + "\"https://other.example.com/low.m3u8\"}}")));
    List<Finding> broken = manifest(clone("{\"HOST\":\"nowhere.example.com\"}"));
    assertEquals(List.of("STEERING_CLONE_UNREACHABLE"), codes(broken));
    assertTrue(broken.get(0).message().contains("https://nowhere.example.com/360.m3u8: HTTP 404"), broken.toString());
  }

  @Test
  void aManifestInThePlaylist() throws Exception {
    String base64 = Base64.getEncoder().encodeToString(GOOD.getBytes(StandardCharsets.UTF_8));
    assertEquals(List.of(), findings(two().replace(SERVER, "data:application/json;base64," + base64)));
    assertEquals(List.of(), findings(two().replace(SERVER,
        "data:application/json,%7B%22VERSION%22:1,%22PATHWAY-PRIORITY%22:%5B%22CDN-A%22%5D%7D")));
    assertEquals(List.of("STEERING_MANIFEST_INVALID"), codes(findings(two().replace(SERVER, "data:application/json;base64,!!!")))
        .stream().filter(c -> c.startsWith("STEERING_M")).toList());
  }

  @Test
  void codecsThatAreOnlyDots() throws Exception {
    String odd = master(tag("SERVER-URI=\"" + SERVER + "\",PATHWAY-ID=\"CDN-A\""), "CDN-A:360", "CDN-B:360")
        .replaceFirst("CODECS=\"[^\",]*", "CODECS=\"..");
    assertTrue(odd.contains("CODECS=\".."), odd);
    assertDoesNotThrow(() -> findings(odd));
  }
}
