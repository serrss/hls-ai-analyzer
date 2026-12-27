package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions.VariantMode;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Date Range Schedules: files with the ad breaks of an evening. */
class ScheduleLoaderTest {

  private static final String MAIN = "https://example.com/v/index.m3u8";
  private static final String FILE = "https://ads.example.com/evening/schedule.json";
  private static final String AD = "https://ads.example.com/ad1.m3u8";
  private static final String BREAK = "\"CLASS\":\"com.apple.hls.interstitial\",\"DURATION\":10,\"X-RESUME-OFFSET\":0,\"X-ASSET-URI\":\"" + AD + "\"";

  private final MapFetcher net = new MapFetcher().ok(AD, "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nad.ts\n#EXT-X-ENDLIST\n");

  private static String tag(String id, String attributes) {
    return "#EXT-X-DATERANGE:ID=\"" + id + "\",CLASS=\"com.apple.hls.daterange-schedule\",START-DATE=\"2026-01-01T00:00:04Z\"," + attributes + "\n";
  }

  private static String content(String tags) {
    return "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n" + tags
        + "#EXTINF:10,\na.ts\n#EXTINF:10,\nb.ts\n#EXTINF:10,\nc.ts\n#EXT-X-ENDLIST\n";
  }

  private static String ranges(String... objects) {
    return "{\"DATERANGES\":[{" + String.join("},{", objects) + "}]}";
  }

  private static String nested(String id, String uri) {
    return "\"ID\":\"" + id + "\",\"CLASS\":\"com.apple.hls.daterange-schedule\",\"X-SCHEDULE-OFFSET\":0,\"X-URI\":\"" + uri + "\"";
  }

  private MapFetcher json(String uri, String body) {
    return net.ok(uri, body.getBytes(StandardCharsets.UTF_8), "application/json");
  }

  private AnalysisReport analyze(int interstitials) throws Exception {
    return new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(VariantMode.ALL, 0, 1, interstitials), null).analyze(URI.create(MAIN));
  }

  private List<Finding> tags(String tags) throws Exception {
    net.ok(MAIN, content(tags));
    List<Finding> f = analyze(5).findings();
    f.forEach(x -> assertTrue(CheckCatalog.get().find(x.code()).isPresent(), x.code()));
    return f;
  }

  /** The findings when {@code schedule} is the schedule of the playlist. */
  private List<Finding> schedule(String schedule) throws Exception {
    json(FILE, schedule);
    return tags(tag("evening", "DURATION=20,X-URI=\"" + FILE + "\""));
  }

  private static void assertOnly(String code, Severity severity, String part, List<Finding> f) {
    assertEquals(List.of(code), Fixtures.codes(f), Fixtures.describe(f));
    assertEquals(severity, f.get(0).severity());
    assertTrue(f.get(0).message().contains(part), f.get(0).message());
  }

  @Test
  void theAdsInItAreLoaded() throws Exception {
    assertEquals(List.of(), schedule(ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":0," + BREAK, "\"ID\":\"b\",\"START-DATE\":\"2026-01-01T00:00:14Z\"," + BREAK)));
    assertEquals(1, net.callsTo(AD));
    assertEquals(List.of(AD), analyze(5).playlists().stream().filter(p -> p.role().equals("interstitial")).map(PlaylistReport::uri).toList());
  }

  @Test
  void mistakesInAnAdNameTheSchedule() throws Exception {
    List<Finding> f = schedule(ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":0," + BREAK.replace(":10,", ":30,")));
    assertOnly("INTERSTITIAL_DURATION_MISMATCH", Severity.WARNING, "DURATION is 30.0s", f);
    assertEquals(FILE, f.get(0).source());
  }

  @Test
  void otherClassesAndAnyValues() throws Exception {
    assertEquals(List.of(), schedule(ranges("\"ID\":\"a\",\"CLASS\":\"com.example.x\",\"X-SCHEDULE-OFFSET\":1.5,\"X-COM-EXAMPLE\":{\"a\":[1,true,null]}")));
    assertEquals(List.of(), schedule("{\"DATERANGES\":[],\"more\":1}"));
  }

  /** A schedule is relative to its container, which is the playlist or another schedule. */
  @Test
  void relativeAddresses() throws Exception {
    json("https://example.com/v/s/one.json", ranges(nested("two", "deep/two.json")));
    json("https://example.com/v/s/deep/two.json", ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":0,\"CLASS\":\"com.apple.hls.interstitial\",\"DURATION\":10,"
        + "\"X-RESUME-OFFSET\":0,\"X-ASSET-LIST\":\"list.json\""));
    json("https://example.com/v/s/deep/list.json", "{\"ASSETS\":[{\"URI\":\"" + AD + "\",\"DURATION\":10}]}");
    assertEquals(List.of(), tags(tag("one", "X-URI=\"s/one.json\"")));
    assertEquals(1, net.callsTo(AD));
  }

  @Test
  void anAdNeedsAnAbsoluteAddressInAScheduleToo() throws Exception {
    List<Finding> f = schedule(ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":0," + BREAK.replace(AD, "ad1.m3u8")));
    assertEquals(1, f.size(), Fixtures.describe(f));
    assertTrue(f.get(0).message().startsWith("Date range \"a\": ") && f.get(0).message().contains("absolute"), f.get(0).message());
    assertEquals(FILE, f.get(0).source());
  }

  // ---------------------------------------------------------------- mistakes

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
      "<html>made-up-secret</html> | not a JSON object",
      "`` | not a JSON object",
      "[] | not a JSON object",
      "{\"DATERANGES\":[]} x | not a JSON object",
      "{\"dateranges\":[]} | case-sensitive",
      "{\"DATERANGES\":{}} | no \"DATERANGES\" array",
      "{\"DATERANGES\":[1]} | Date range 1 of the schedule is not a JSON object",
      "{\"DATERANGES\":[{\"ID\":\"a\",\"START-DATE\":\"2026-01-01T00:00:05Z\"}]} | has no \"CLASS\"",
      "{\"DATERANGES\":[{\"ID\":\"a\",\"CLASS\":\"x\"}]} | has neither \"START-DATE\" nor \"X-SCHEDULE-OFFSET\"",
      "{\"DATERANGES\":[{\"ID\":\"a\",\"CLASS\":\"x\",\"START-DATE\":\"2026-01-01T00:00:05Z\",\"X-SCHEDULE-OFFSET\":1}]} | must not be together",
      "{\"DATERANGES\":[{\"ID\":\"a\",\"CLASS\":\"x\",\"X-SCHEDULE-OFFSET\":\"1\"}]} | isn't a number of seconds",
      "{\"DATERANGES\":[{\"ID\":\"a\",\"CLASS\":\"x\",\"X-SCHEDULE-OFFSET\":-1}]} | isn't a number of seconds"})
  void unusable(String body, String part) throws Exception {
    List<Finding> f = schedule(body);
    assertOnly("SCHEDULE_INVALID", Severity.ERROR, part, f);
    assertEquals(FILE, f.get(0).source());
    assertFalse(f.get(0).message().contains("made-up-secret"), "the body may come from some other service");
  }

  @Test
  void unreachable() throws Exception {
    List<Finding> f = tags(tag("evening", "X-URI=\"" + FILE + "\""));
    assertOnly("SCHEDULE_UNREACHABLE", Severity.ERROR, FILE + ": HTTP 404", f);
    assertEquals(MAIN, f.get(0).source());
    assertEquals(4, f.get(0).line());
    net.fail(FILE, "timed out");
    assertOnly("SCHEDULE_UNREACHABLE", Severity.ERROR, "timed out", tags(tag("evening", "X-URI=\"" + FILE + "\"")));
  }

  @Test
  void idsMustBeUnique() throws Exception {
    String a = "\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":0," + BREAK;
    assertOnly("SCHEDULE_DUPLICATE_ID", Severity.ERROR, "\"a\"", schedule(ranges(a, a)));
    assertOnly("SCHEDULE_DUPLICATE_ID", Severity.ERROR, "\"evening\"", schedule(ranges(a.replace("\"a\"", "\"evening\""))));
  }

  /** only the playlist and one schedule with its nested ones were compared. */
  @Test
  void idsMustBeUniqueInAllSchedulesOfAPlaylist() throws Exception {
    String a = ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":0," + BREAK);
    json(FILE, a).ok("https://ads.example.com/night.json", a.getBytes(StandardCharsets.UTF_8), "application/json");
    assertOnly("SCHEDULE_DUPLICATE_ID", Severity.ERROR, "\"a\"", tags(tag("one", "DURATION=5,X-URI=\"" + FILE + "\"")
        + tag("two", "DURATION=5,X-URI=\"https://ads.example.com/night.json\"")));
  }

  @Test
  void beforeAndAfterTheContent() throws Exception {
    String pre = ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":0,\"CUE\":\"PRE\"," + BREAK);
    assertOnly("SCHEDULE_CUE_MISMATCH", Severity.ERROR, "has CUE=PRE, but the schedule itself doesn't", schedule(pre));
    assertEquals(List.of(), tags(tag("evening", "CUE=\"PRE\",X-URI=\"" + FILE + "\"")));
    json(FILE, ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":0," + BREAK));
    assertOnly("SCHEDULE_CUE_MISMATCH", Severity.ERROR, "doesn't have CUE=POST", tags(tag("evening", "CUE=\"POST\",X-URI=\"" + FILE + "\"")));
    json(FILE, pre.replace("PRE", "POST"));
    assertEquals(List.of(), tags(tag("evening", "CUE=\"POST\",X-URI=\"" + FILE + "\"")));
  }

  @Test
  void outsideOfItsSchedule() throws Exception {
    assertOnly("SCHEDULE_OUTSIDE", Severity.WARNING, "after its schedule ends", schedule(ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":21," + BREAK)));
    assertOnly("SCHEDULE_OUTSIDE", Severity.WARNING, "before its schedule starts", schedule(ranges("\"ID\":\"a\",\"START-DATE\":\"2026-01-01T00:00:03Z\"," + BREAK)));
    assertEquals(List.of(), schedule(ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":20," + BREAK)));
    assertEquals(List.of(), tags(tag("evening", "X-URI=\"" + FILE + "\"")), "a schedule without an end is open");
  }

  /** a schedule in another one ends with it at the latest, and what is after that is ignored. */
  @Test
  void aNestedScheduleEndsWithItsParent() throws Exception {
    json("https://ads.example.com/evening/two.json", ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":25," + BREAK));
    assertOnly("SCHEDULE_OUTSIDE", Severity.WARNING, "\"a\" starts after", schedule(ranges(nested("two", "two.json"))));
  }

  // ---------------------------------------------------------------- hostile files

  @Test
  void schedulesThatPointToEachOther() throws Exception {
    String other = "https://ads.example.com/evening/other.json";
    json(other, ranges(nested("three", FILE)));
    assertEquals(List.of(), schedule(ranges(nested("one", FILE), nested("two", "other.json"))));
    assertEquals(1, net.callsTo(FILE));
    assertEquals(1, net.callsTo(other));
  }

  @Test
  void tooDeep() throws Exception {
    for (int i = 1; i < 9; i++) {
      json("https://ads.example.com/evening/" + i + ".json", ranges(nested("s" + i, i + 1 + ".json")));
    }
    assertOnly("SCHEDULE_NESTED_TOO_DEEP", Severity.WARNING, "4th schedule", schedule(ranges(nested("s0", "1.json"))));
    assertEquals(0, net.callsTo("https://ads.example.com/evening/3.json"));
  }

  @Test
  void notMoreFilesThanInterstitials() throws Exception {
    StringBuilder all = new StringBuilder("{\"DATERANGES\":[");
    for (int i = 0; i < 100; i++) {
      json("https://ads.example.com/evening/" + i + ".json", "{\"DATERANGES\":[]}");
      all.append(i == 0 ? "{" : ",{").append(nested("s" + i, i + ".json")).append('}');
    }
    schedule(all + "]}");
    assertEquals(1 + 5, net.calls().size(), "the playlist and 5 schedules");
    analyze(0);
    assertEquals(1 + 5 + 1, net.calls().size(), "none with --interstitials 0");
  }

  @Test
  void aLongSchedule() throws Exception {
    StringBuilder all = new StringBuilder("{\"DATERANGES\":[");
    for (int i = 0; i < 50_000; i++) {
      all.append(i == 0 ? "" : ",").append("{}");
    }
    net.respond(FILE, c -> new ai.hlsanalyzer.fetch.Response(c.uri(), c.uri(), 200, (all + "]}").getBytes(StandardCharsets.UTF_8), "application/json", 1, false));
    List<Finding> f = tags(tag("evening", "X-URI=\"" + FILE + "\""));
    assertEquals(2, Fixtures.withCode(f, "SCHEDULE_LONG").size(), Fixtures.describe(f));
    assertTrue(f.size() <= 12, f.size() + " findings");
    net.respond(FILE, c -> new ai.hlsanalyzer.fetch.Response(c.uri(), c.uri(), 200, new byte[9], "application/json", 1, true));
    assertOnly("SCHEDULE_LONG", Severity.INFO, "larger than 1 MB", tags(tag("evening", "X-URI=\"" + FILE + "\"")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"1e999999999", "1e-999999999", "99999999999999999999999999", "0.00000000000000000000000001", "1E+400"})
  void strangeNumbers(String number) {
    assertTimeoutPreemptively(TimeLimit.seconds(10), () -> {
      schedule(ranges("\"ID\":" + number + ",\"X-SCHEDULE-OFFSET\":" + number + "," + BREAK, "\"ID\":\"b\",\"X-SCHEDULE-OFFSET\":0,\"PLANNED-DURATION\":" + number
          + "," + BREAK.replace("10", number)));
    });
  }

  /** it vanished without a word, although nothing in it is ever played. */
  @Test
  void anOffsetOfThousandYears() throws Exception {
    assertOnly("SCHEDULE_OUTSIDE", Severity.WARNING, "after its schedule ends", schedule(ranges("\"ID\":\"a\",\"X-SCHEDULE-OFFSET\":31557600000," + BREAK)));
  }

  @Test
  void deepJson() {
    assertTimeoutPreemptively(TimeLimit.seconds(10), () -> {
      for (String part : List.of("[", "{\"DATERANGES\":", "{\"DATERANGES\":[{\"CLASS\":")) {
        assertEquals(List.of("SCHEDULE_INVALID"), Fixtures.codes(schedule(part.repeat(100_000))));
      }
    });
  }
}
