package ai.hlsanalyzer.validate;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions.Profile;
import ai.hlsanalyzer.analysis.TextAnalysis;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.validate.Examples.Example;
import ai.hlsanalyzer.validate.Examples.Line;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class ExamplesTest {

  private static final URI PLAYLIST = URI.create("https://example.com/stream/playlist.m3u8");
  private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");

  /** The document as it is packed next to the class. */
  private static String document() throws IOException {
    try (InputStream in = Examples.class.getResourceAsStream("EXAMPLES.md")) {
      assertNotNull(in, "EXAMPLES.md is not on the classpath");
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  static Set<String> examples() {
    return Examples.all().keySet();
  }

  private static List<Finding> check(String code, String text) {
    Profile profile = code.startsWith("APPLE_") ? Profile.APPLE : Profile.NONE;
    return TextAnalysis.check(new Document(PLAYLIST, text), List.of(), profile, NOW, "1.0").findings();
  }

  @ParameterizedTest
  @MethodSource("examples")
  void onlyTheWrongPlaylistHasTheMistake(String code) {
    Example e = Examples.of(code).orElseThrow();
    List<Finding> wrong = check(code, e.wrong());
    assertTrue(codes(wrong).contains(code), () -> code + " isn't found in\n" + e.wrong() + "but " + describe(wrong));
    List<Finding> right = check(code, e.right());
    assertTrue(right.isEmpty(), () -> "the corrected playlist for " + code + "\n" + e.right() + "has " + describe(right));
  }

  @Nested
  class Contents {

    @Test
    void everyCodeIsACheck() {
      assertEquals(List.of(), examples().stream().filter(c -> CheckCatalog.get().find(c).isEmpty()).toList());
    }

    @Test
    void theOrderIsThatOfTheChecks() {
      assertEquals(CheckCatalog.get().all().stream().map(CheckCatalog.Check::code).filter(examples()::contains).toList(),
          List.copyOf(examples()));
    }

    @Test
    void asManyAsTheIntroductionSays() throws IOException {
      Matcher total = Pattern.compile("for (\\d+) of the \\[checks]").matcher(document());
      assertTrue(total.find(), "the introduction no longer says how many there are");
      assertEquals(Integer.parseInt(total.group(1)), Examples.all().size());
    }

    @Test
    void everyHeadingHasItsOwnExample() throws IOException {
      assertEquals(document().lines().filter(l -> l.startsWith("### ")).map(l -> l.replaceAll("[#` ]", "")).toList(),
          List.copyOf(examples()));
    }

    @Test
    void everyLineIsMarkedAndSomeLineChanges() {
      Examples.all().forEach((code, e) -> {
        assertEquals(code, e.code());
        assertTrue(e.lines().stream().allMatch(l -> " -+".indexOf(l.mark()) >= 0), () -> code + ":\n" + e);
        assertTrue(e.lines().stream().anyMatch(l -> l.mark() != ' '), () -> code + ":\n" + e);
      });
    }

    @Test
    void allHostsAreMadeUp() {
      Pattern withoutHost = Pattern.compile("\\b(?:urn|skd|data|file):[^\"\\s]*");
      Pattern host = Pattern.compile("//(?:[^/\"\\s]*@)?([^/:\"\\s]*)"
          + "|(?i)(?<![\\w.-])((?:[\\w-]+\\.)+(?:com|net|org|io|tv|dev)|\\d+(?:\\.\\d+){3})(?![\\w.-])");
      List<String> others = new ArrayList<>();
      Examples.all().forEach((code, e) -> e.lines().forEach(l -> {
        for (Matcher m = host.matcher(withoutHost.matcher(l.text()).replaceAll("")); m.find();) {
          String name = m.group(1) == null ? m.group(2) : m.group(1);
          if (!name.matches("(?:[a-z0-9-]+\\.)*example\\.com|192\\.168\\.1\\.20")) {
            others.add(code + ": " + name);
          }
        }
      }));
      assertEquals(List.of(), others);
    }

    @Test
    void theExamplesCannotBeChanged() {
      assertThrows(UnsupportedOperationException.class, () -> Examples.all().clear());
      assertThrows(UnsupportedOperationException.class, () -> Examples.of("WHITESPACE").orElseThrow().lines().clear());
    }

    @Test
    void notEveryCheckHasOne() {
      assertEquals(Optional.empty(), Examples.of("SEGMENT_EMPTY"));
      assertEquals(Optional.empty(), Examples.of("whitespace"));
    }
  }

  @Nested
  class Parsing {

    private static final Example ONE = new Example("ONE", List.of(new Line(' ', "#EXTM3U"), new Line('-', "a.ts"),
        new Line('+', "b.ts")));

    @Test
    void readsBlocksAndSkipsEverythingElse() {
      Map<String, Example> all = Examples.parse(lines("# Examples", "", "Some prose with `CODE`.", "", "## Group", "", "### `ONE`",
          "", "```diff", " #EXTM3U", "-a.ts", "+b.ts", "```", "", "### `TWO`", "```diff", "-#EXTM3U", "```"));
      assertEquals(List.of(ONE, new Example("TWO", List.of(new Line('-', "#EXTM3U")))), List.copyOf(all.values()));
      assertEquals(List.of("ONE", "TWO"), List.copyOf(all.keySet()));
    }

    @Test
    void bothPlaylistsAndTheDiff() {
      assertEquals("#EXTM3U\na.ts\n", ONE.wrong());
      assertEquals("#EXTM3U\nb.ts\n", ONE.right());
      assertEquals("  #EXTM3U\n- a.ts\n+ b.ts", ONE.toString());
    }

    @Test
    void windowsLineEndings() {
      assertEquals(Map.of("ONE", ONE), Examples.parse("### `ONE`\r\n\r\n```diff\r\n #EXTM3U\r\n-a.ts\r\n+b.ts\r\n```\r\n"));
    }

    @Test
    void emptyLinesInABlockBelongToBothPlaylists() {
      Example e = Examples.parse(lines("### `ONE`", "```diff", " #EXTM3U", "", "-a.ts", "+", "```")).get("ONE");
      assertEquals(List.of(new Line(' ', "#EXTM3U"), new Line(' ', ""), new Line('-', "a.ts"), new Line('+', "")), e.lines());
      assertEquals("#EXTM3U\n\na.ts\n", e.wrong());
      assertEquals("#EXTM3U\n\n\n", e.right());
    }

    @Test
    void aBlockWithoutAHeadingIsSkipped() {
      assertEquals(Map.of("ONE", ONE), Examples.parse(lines("```diff", "-x.ts", "```", "### `ONE`", "```diff", " #EXTM3U", "-a.ts",
          "+b.ts", "```")));
    }

    @Test
    void anUnclosedBlockIsSkipped() {
      assertEquals(Map.of("ONE", ONE), Examples.parse(lines("### `ONE`", "```diff", " #EXTM3U", "-a.ts", "+b.ts", "```",
          "### `TWO`", "```diff", "-x.ts")));
    }

    @Test
    void aHeadingWithoutABlockHasNoExample() {
      assertEquals(Map.of("ONE", ONE), Examples.parse(lines("### `NONE`", "", "Nothing to show.", "", "### `ONE`", "```diff",
          " #EXTM3U", "-a.ts", "+b.ts", "```", "### `LAST`")));
    }

    @Test
    void otherBlocksAreNoExamples() {
      assertEquals(Map.of(), Examples.parse(lines("### `ONE`", "```", "-a.ts", "```")));
      assertEquals(Map.of(), Examples.parse(""));
    }
  }
}
