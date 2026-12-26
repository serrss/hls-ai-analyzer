package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.playlist.PlaylistParser;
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

/** The files of EXT-X-SESSION-DATA, above all the two for the menu for audio and subtitles. */
class SessionDataCheckerTest {

  private static final String MASTER = "https://example.com/v/master.m3u8";
  private static final String FILE = "https://example.com/v/data.json";
  private static final String NAMES = "_hls.localized-rendition-names";
  private static final String SETTINGS = "_hls.media-presentation-settings";

  private final MapFetcher net = new MapFetcher();

  private static String data(String id, String more) {
    return "#EXT-X-SESSION-DATA:DATA-ID=\"" + id + "\"," + more + "\n";
  }

  private static String audio(String name, String characteristics) {
    return "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"" + name + "\",CHARACTERISTICS=\"" + characteristics + "\"\n";
  }

  private List<Finding> check(String tags) {
    List<Finding> f = new SessionDataChecker(net, s -> { }, PlaylistParser.parse("#EXTM3U\n" + tags, URI.create(MASTER))).check();
    f.forEach(x -> assertTrue(CheckCatalog.get().find(x.code()).isPresent(), x.code()));
    return f;
  }

  private List<Finding> check(String id, String json) {
    net.ok(FILE, json.getBytes(StandardCharsets.UTF_8), "application/json");
    return check(audio("Director's commentary", "com.example.home,com.example.tv") + audio("Deutsch", "com.example.away") + data(id, "URI=\"data.json\""));
  }

  private static void assertOnly(String code, Severity severity, String part, List<Finding> f) {
    assertEquals(List.of(code), Fixtures.codes(f), Fixtures.describe(f));
    assertEquals(severity, f.get(0).severity());
    assertTrue(f.get(0).message().contains(part), f.get(0).message());
  }

  // ---------------------------------------------------------------- any file

  @Test
  void whichFilesAreLoaded() {
    net.ok(FILE, "{}");
    assertEquals(List.of(), check(data("com.example.a", "VALUE=\"x\"") + data("com.example.b", "URI=\"image.png\",FORMAT=RAW") + data("com.example.c", "URI=\"data.json\"")
        + data("com.example.c", "URI=\"data.json\",LANGUAGE=\"de\"") + data("com.example.d", "URI=\"data.json\",FORMAT=JSON")));
    assertEquals(List.of(FILE), net.calledUris());
  }

  @Test
  void notMoreThanAFewFiles() {
    StringBuilder tags = new StringBuilder();
    for (int i = 0; i < 100; i++) {
      net.ok("https://example.com/v/" + i, "{}");
      tags.append(data("com.example.n" + i, "URI=\"" + i + "\""));
    }
    assertEquals(List.of(), check(tags.toString()));
    assertEquals(SessionDataChecker.MAX_FILES, net.calls().size());
  }

  @Test
  void unreachable() {
    List<Finding> f = check(data("com.example.a", "URI=\"data.json\""));
    assertOnly("SESSION_DATA_UNREACHABLE", Severity.WARNING, "\"com.example.a\", " + FILE + ": HTTP 404.", f);
    assertEquals(MASTER, f.get(0).source());
    assertEquals(2, f.get(0).line());
    net.fail(FILE, "timed out");
    assertOnly("SESSION_DATA_UNREACHABLE", Severity.WARNING, "timed out. Viewers see the names", check(data(NAMES, "URI=\"data.json\"")));
  }

  @ParameterizedTest
  @CsvSource(quoteCharacter = '`', delimiter = '|', value = {"<html>made-up-secret</html>", "``", "{} {}", "{\"a\":}", "{'a':1}"})
  void notJson(String body) {
    List<Finding> f = check("com.example.a", body);
    assertOnly("SESSION_DATA_NOT_JSON", Severity.ERROR, "\"com.example.a\" isn't JSON", f);
    assertEquals(FILE, f.get(0).source());
    assertFalse(f.toString().contains("made-up-secret"), "the body may come from some other service");
  }

  // ---------------------------------------------------------------- translated names

  @Test
  void goodNames() {
    assertEquals(List.of(), check(NAMES, "{\"Director's commentary\":{\"en\":\"Director's commentary\",\"de\":\"Kommentar des Regisseurs\"}}"));
    assertEquals(List.of(), check(NAMES, "{}"));
  }

  @Test
  void namesThatNoRenditionHas() {
    assertOnly("RENDITION_NAMES_UNUSED", Severity.WARNING, "\"Directors commentary\", but no EXT-X-MEDIA has this NAME", check(NAMES,
        "{\"Directors commentary\":{\"en\":\"x\"}}"));
    assertOnly("RENDITION_NAMES_UNUSED", Severity.WARNING, "\"1\", \"2\", \"3\", \"4\", \"5\" and 1 more, but no EXT-X-MEDIA has these NAMEs", check(NAMES,
        "{\"1\":{\"en\":\"x\"},\"2\":{\"en\":\"x\"},\"3\":{\"en\":\"x\"},\"4\":{\"en\":\"x\"},\"5\":{\"en\":\"x\"},\"6\":{\"en\":\"x\"}}"));
  }

  @ParameterizedTest
  @CsvSource(quoteCharacter = '`', delimiter = '|', value = {"[] | must be a JSON object", "null | must be a JSON object", "{\"Deutsch\":\"German\"} | \"Deutsch\"",
      "{\"Deutsch\":{}} | \"Deutsch\"", "{\"Deutsch\":{\"en\":1}} | \"Deutsch\""})
  void wrongNames(String body, String part) {
    assertOnly("RENDITION_NAMES_INVALID", Severity.ERROR, part, check(NAMES, body));
  }

  // ---------------------------------------------------------------- choices

  private static String names(String text) {
    return "\"DISPLAY-NAMES\":{\"en\":\"" + text + "\",\"es\":\"" + text + "\"}";
  }

  private static String setting(String characteristic) {
    return "{\"CHARACTERISTIC\":\"" + characteristic + "\"," + names("x") + "}";
  }

  private static String type(String type, String selectors) {
    return "[{\"TYPE\":\"" + type + "\",\"LANGUAGE-DISPLAY\":\"NONE\",\"MEDIA-PRESENTATION-SETTINGS\":[" + selectors + "]}]";
  }

  private static String selector(String name, String settings) {
    return "{\"SELECTOR\":\"" + name + "\"," + names("x") + ",\"SETTINGS\":[" + settings + "]}";
  }

  private static final String TEAM = selector("Team", setting("com.example.home") + "," + setting("com.example.away"));

  @Test
  void goodChoices() {
    assertEquals(List.of(), check(SETTINGS, type("AUDIO", TEAM + "," + selector("Station", setting("com.example.tv")))));
    assertEquals(List.of(), check(SETTINGS, "[]"));
  }

  @ParameterizedTest
  @CsvSource(quoteCharacter = '`', delimiter = '|', value = {"{} | must be a JSON array", "[{}] | entry 1 needs a \"TYPE\"", "[1] | entry 1 needs a \"TYPE\"",
      "[{\"TYPE\":\"audio\"}] | entry 1 needs a \"TYPE\"", "[{\"TYPE\":\"AUDIO\"}] | no \"MEDIA-PRESENTATION-SETTINGS\" array",
      "[{\"TYPE\":\"AUDIO\",\"MEDIA-PRESENTATION-SETTINGS\":[{}]}] | a choice for AUDIO has no \"SELECTOR\"",
      "[{\"TYPE\":\"AUDIO\",\"MEDIA-PRESENTATION-SETTINGS\":[{\"SELECTOR\":\"T\",\"SETTINGS\":[]}]}] | \"T\" has no \"DISPLAY-NAMES\"",
      "[{\"TYPE\":\"AUDIO\",\"MEDIA-PRESENTATION-SETTINGS\":[{\"SELECTOR\":\"T\",\"DISPLAY-NAMES\":{\"en\":\"T\"}}]}] | \"T\" has no \"SETTINGS\" array",
      "[{\"TYPE\":\"AUDIO\",\"MEDIA-PRESENTATION-SETTINGS\":[{\"SELECTOR\":\"T\",\"DISPLAY-NAMES\":{\"en\":\"T\"},\"SETTINGS\":[{}]}]}] | no \"CHARACTERISTIC\""})
  void unusableChoices(String body, String part) {
    assertOnly("MEDIA_SELECTION_INVALID", Severity.ERROR, part, check(SETTINGS, body));
  }

  @Test
  void twoChoicesWithTheSameName() {
    assertOnly("MEDIA_SELECTION_INVALID", Severity.ERROR, "two choices with the name \"Team\" for AUDIO", check(SETTINGS, type("AUDIO", TEAM + "," + TEAM)));
  }

  @Test
  void aChoiceThatChangesNothing() {
    assertOnly("MEDIA_SELECTION_UNUSED", Severity.WARNING, "\"com.example.radio\", but no rendition of that type has this characteristic", check(SETTINGS,
        type("AUDIO", selector("Station", setting("com.example.tv") + "," + setting("com.example.radio")))));
    assertOnly("MEDIA_SELECTION_UNUSED", Severity.WARNING, "these characteristics", check(SETTINGS, type("SUBTITLES", TEAM)));
  }

  @Test
  void aMenuInSeveralLanguages() {
    assertOnly("MEDIA_SELECTION_NOT_TRANSLATED", Severity.WARNING, "\"Team\" has no name in some of the languages that others have (en, es)", check(SETTINGS,
        type("AUDIO", TEAM.replaceFirst(",\"es\":\"x\"", ""))));
  }

  @Test
  void hostileFiles() {
    assertTimeoutPreemptively(TimeLimit.seconds(20), () -> {
      for (String id : List.of(NAMES, SETTINGS)) {
        assertEquals(List.of("SESSION_DATA_NOT_JSON"), Fixtures.codes(check(id, "[".repeat(500_000))));
        assertEquals(1, check(id, "[" + "{},".repeat(200_000) + "{}]").size());
      }
      String many = type("AUDIO", "{},".repeat(200_000) + "{}");
      List<Finding> f = check(SETTINGS, many);
      assertOnly("MEDIA_SELECTION_INVALID", Severity.ERROR, "and 199991 more problems", f);
      assertTrue(f.get(0).message().length() < 2000);
      f = check(NAMES, "{\"" + "x".repeat(500_000) + "\":{\"en\":\"x\"}}");
      assertTrue(f.get(0).message().length() < 400);
    });
  }
}
