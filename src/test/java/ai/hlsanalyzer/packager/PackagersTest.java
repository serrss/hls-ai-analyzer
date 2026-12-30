package ai.hlsanalyzer.packager;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.analysis.Table;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.probe.Maker;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.IgnoreRules;
import ai.hlsanalyzer.validate.Severity;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Who made a stream, and what to change there. That the settings of FFmpeg really help is in {@link FfmpegSettingsTest}. */
class PackagersTest {

  private static final Path GUIDE = Path.of("docs/packagers.md");
  private static final String MEDIACONVERT = "AWS Elemental MediaConvert";
  private static final List<String> NAMES = List.of("FFmpeg", "Shaka Packager", "Bento4", MEDIACONVERT);
  private static final String SHAKA = "## Generated with https://github.com/shaka-project/shaka-packager version v3.9.3-0a8ba4f-release";
  private static final String OLD_SHAKA = "## Generated with https://github.com/google/shaka-packager version v2.3.0-5bf8ad5-release";
  private static final String COMMENT = "a comment in the playlist";
  private static final String INIT = "the initialization section";

  private static final Maker FFMPEG = new Maker("ffmpeg", "61.7.100", false);

  // ---------------------------------------------------------------- examples

  /** A stream in which these checks found something, and whose segments name these programs. A null has no name. */
  private static AnalysisReport report(List<String> codes, Maker... makers) {
    List<Finding> findings = codes.stream().map(c -> new Finding(Severity.WARNING, c, "m", Reports.URL, 1, null)).toList();
    PlaylistReport unchecked = Reports.variant("v1.m3u8");
    PlaylistReport checked = new PlaylistReport("variant", "http://example.com/stream/v2.m3u8", null, "media", 3, 6L, makers.length, 6.0, false,
        "VOD", null, null, Arrays.stream(makers).map(PackagersTest::segment).toList(), null);
    return Reports.report(findings, List.of(Reports.master(), unchecked, checked), null, List.of("a note"));
  }

  private static SegmentReport segment(Maker maker) {
    return new SegmentReport(0, "http://example.com/stream/0.m4s", 200, 1L, 6.0, null, false, null, null, null, null, null, null, null, null, null,
        null, maker);
  }

  /** Playlists that begin with these lines. */
  private static List<Document> playlists(String... comments) {
    return Arrays.stream(comments).map(c -> new Document(URI.create(Reports.URL), "#EXTM3U\n" + c + "\n#EXT-X-VERSION:6\n")).toList();
  }

  private static AnalysisReport auto(AnalysisReport r, String... comments) {
    return Packagers.describe(r, playlists(comments), Packagers.AUTO);
  }

  /** What was found out about the only program. */
  private static PackagerReport only(AnalysisReport r) {
    assertEquals(1, r.packagers().size());
    return r.packagers().get(0);
  }

  private static String text(String program, String code) {
    return Packagers.settings(code).get(program);
  }

  // ---------------------------------------------------------------- the guide

  @Nested
  class Guide {

    private static Map<String, List<Setting>> guide() throws Exception {
      return Packagers.parse(Files.readString(GUIDE));
    }

    @Test
    void allFourProgramsHaveSettings() throws Exception {
      assertEquals(NAMES, List.copyOf(guide().keySet()));
      guide().forEach((program, settings) -> assertTrue(settings.size() > 10, program));
    }

    @Test
    void theProgramHasTheSameSettings() throws Exception {
      try (InputStream in = CheckCatalog.class.getResourceAsStream("packagers.md")) {
        assertEquals(Files.readString(GUIDE), new String(in.readAllBytes(), StandardCharsets.UTF_8));
      }
      for (Map.Entry<String, List<Setting>> e : guide().entrySet()) {
        e.getValue().forEach(s -> s.codes().forEach(code -> assertEquals(s.text(), text(e.getKey(), code), code)));
      }
    }

    @Test
    void everyCodeExistsAndIsThereOnce() throws Exception {
      guide().forEach((program, settings) -> {
        Set<String> seen = new HashSet<>();
        for (Setting s : settings) {
          for (String code : s.codes()) {
            assertTrue(CheckCatalog.get().find(code).isPresent(), program + " has " + code + ", which no check has");
            assertTrue(seen.add(code), program + " has " + code + " twice");
          }
        }
      });
    }

    /** The reports don't show Markdown, except for code. */
    @Test
    void theTextsOnlyHaveCode() throws Exception {
      guide().forEach((program, settings) -> settings.forEach(s -> {
        String about = program + ": " + s.text();
        assertEquals(0, s.text().chars().filter(c -> c == '`').count() % 2, about);
        assertFalse(s.text().matches("(?s).*(<[a-zA-Z/]|\\*\\*|]\\(|\\\\\\|).*"), about);
        assertEquals(s.text().strip(), s.text());
        assertTrue(s.text().length() > 10, about);
      }));
    }

    /** Every row with a code in its first cell is read, so none has a mistake in its form. */
    @Test
    void noRowIsLeftOut() throws Exception {
      long rows = Files.readAllLines(GUIDE).stream().filter(l -> l.matches("\\| `[A-Z0-9]+_[A-Z0-9_]+`.*")).peek(l -> assertTrue(l.matches(
          "\\| (`[A-Z0-9_]+`(, )?)+(?<! ) \\| .+ \\|"), l)).count();
      assertEquals(rows, guide().values().stream().mapToLong(List::size).sum());
    }

    @Test
    void parse() {
      assertEquals(Map.of("A b", List.of(new Setting(List.of("X_1", "Y_2"), "`-a x|y` or z")), "C", List.of(new Setting(List.of("X_1"), "t"))),
          Packagers.parse("# T\n| `X_0` | no program |\n## A b \r\n| Finding | What |\r\n|---|---|\r\n| `X_1`, `Y_2` | `-a x\\|y` or z |\r\n"
              + "| `NAME` | no code |\n### more\n| `ffmpeg` | no code |\n## C\n| `X_1` | t |\n").entrySet().stream()
              .filter(e -> !e.getKey().isEmpty()).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
      assertEquals(Map.of(), Packagers.parse(""));
    }

    @Test
    void settingsOfOneCheck() {
      assertEquals(List.of("FFmpeg"), List.copyOf(Packagers.settings("CODECS_MISSING").keySet()));
      assertEquals(NAMES, List.copyOf(Packagers.settings("APPLE_IFRAMES_MISSING").keySet()));
      assertEquals(Map.of(), Packagers.settings("SEGMENT_EMPTY"));
      assertEquals(Map.of(), Packagers.settings("NO_SUCH_CHECK"));
    }

    /** The two findings in the example at the beginning, and what the report says about them. */
    @Test
    void theReportAtTheBeginning() throws Exception {
      String guide = Files.readString(GUIDE);
      int from = guide.indexOf("```text\n") + 8;
      List<String> block = guide.substring(from, guide.indexOf("\n```", from)).lines().toList();
      AnalysisReport r = auto(report(List.of("FMP4_SDTP_EMPTY", "CODECS_MISSING"), FFMPEG));
      assertEquals(Packagers.madeWith(r), block.get(0));
      List<String> findings = block.subList(block.indexOf("Findings") + 1, block.indexOf("What to change in FFmpeg")).stream()
          .filter(l -> l.matches(" {2}[A-Z]+ .*")).map(l -> l.strip().split(" +")[0] + " " + l.strip().split(" +")[1]).toList();
      assertEquals(List.of("ERROR FMP4_SDTP_EMPTY", "WARNING CODECS_MISSING"), findings);
      for (String f : findings) {
        assertTrue(CheckCatalog.get().find(f.split(" ")[1]).orElseThrow().severity().contains(f.split(" ")[0]), f);
      }
      // a setting begins with its code, and its other lines are further right
      List<String> settings = List.of(String.join("\n", block.subList(block.indexOf("What to change in FFmpeg") + 1, block.size()))
          .replaceAll("\n {10,}", " ").split("\n"));
      assertEquals(only(r).settings().stream().map(s -> String.join(" ", s.codes()) + " " + s.text().replace("`", "")).toList(),
          settings.stream().map(l -> l.strip().replaceAll(" {2,}", " ")).toList());
    }
  }

  // ---------------------------------------------------------------- --packager

  @Nested
  class Wanted {

    @ParameterizedTest
    @ValueSource(strings = {"auto", "AUTO", " auto ", "Auto"})
    void theOneThatTheStreamNames(String names) {
      assertSame(Packagers.AUTO, Packagers.wanted(names));
      assertNull(Packagers.AUTO.ids());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', ignoreLeadingAndTrailingWhitespace = false, value = {"none|", "NONE|", " None |", "ffmpeg|ffmpeg", "FFmpeg|ffmpeg",
        "shaka|shaka-packager", "SHAKA-Packager|shaka-packager", "shaka,ffmpeg|shaka-packager ffmpeg", " ffmpeg , shaka |ffmpeg shaka-packager",
        "shaka,shaka-packager,Shaka|shaka-packager", "mediaconvert,bento4,ffmpeg,bento4|mediaconvert bento4 ffmpeg"})
    void names(String names, String ids) {
      assertEquals(ids == null ? List.of() : List.of(ids.split(" ")), Packagers.wanted(names).ids());
    }

    /** Programs are named in reports that have no settings here. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', ignoreLeadingAndTrailingWhitespace = false, value = {"nginx|nginx", "''|''", "' '|''", "ffmpeg,|''",
        "ffmpeg,,shaka|''", "ffmpeg, Nginx |Nginx", "unified-streaming|unified-streaming", "elemental|elemental",
        "mediafilesegmenter|mediafilesegmenter", "ffmpeg shaka|ffmpeg shaka"})
    void unknown(String names, String wrong) {
      assertEquals("'" + (wrong == null ? "" : wrong) + "' isn't one of auto, none, ffmpeg, shaka-packager, bento4, mediaconvert",
          assertThrows(IllegalArgumentException.class, () -> Packagers.wanted(names)).getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"auto,ffmpeg", "ffmpeg,auto", "none,ffmpeg", "ffmpeg,none", "auto,none", "auto,auto"})
    void autoAndNoneStandAlone(String names) {
      assertThrows(IllegalArgumentException.class, () -> Packagers.wanted(names));
    }

    /** "'auto' isn't one of auto, none, ..." would only be confusing. */
    @Test
    void whyAutoStandsAlone() {
      String message = assertThrows(IllegalArgumentException.class, () -> Packagers.wanted("auto,ffmpeg")).getMessage();
      assertFalse(message.startsWith("'auto' isn't one of auto,"), message);
    }
  }

  // ---------------------------------------------------------------- who made it

  @Nested
  class Recognized {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "## Generated with https://github.com/google/shaka-packager version v2.3.0-5bf8ad5-release | shaka-packager | v2.3.0-5bf8ad5-release",
        "## Generated with https://github.com/shaka-project/shaka-packager version v3.9.3-0a8ba4f-release | shaka-packager | v3.9.3-0a8ba4f-release",
        "# Created with Bento4 mp4-dash.py, VERSION=2.0.0-637 | bento4 | mp4-dash.py 2.0.0-637",
        "# Created with Bento4 mp4-hls.py version 1.2.0r639 | bento4 | mp4-hls.py 1.2.0r639",
        "## Created with Unified Streaming Platform (version=1.15.16-32383) | unified-streaming | 1.15.16-32383",
        "## Created with Unified Streaming Platform(version=1.6.7) | unified-streaming | 1.6.7"})
    void commentsInPlaylists(String comment, String id, String version) {
      PackagerReport p = only(auto(report(List.of()), comment));
      assertEquals(List.of(id, version, COMMENT), List.of(p.id(), p.version(), p.namedIn()));
      assertEquals(p, only(auto(report(List.of()), comment + "\r")), "with the line ends of Windows");
    }

    /** Someone else may have written the master playlist. */
    @Test
    void onlyInAMediaPlaylist() {
      assertEquals("shaka-packager", only(auto(report(List.of()), "", "#EXT-X-TARGETDURATION:6\n" + SHAKA)).id());
      List<Document> notLoaded = List.of(new Document(URI.create(Reports.URL), URI.create(Reports.URL), null, "HTTP 404"), playlists(SHAKA).get(0));
      assertEquals("shaka-packager", only(Packagers.describe(report(List.of()), notLoaded, Packagers.AUTO)).id());
    }

    @ParameterizedTest
    @ValueSource(strings = {"# Tested with https://github.com/shaka-project/shaka-packager",
        "# Tested with https://github.com/shaka-project/shaka-packager version v3.9.3-0a8ba4f-release",
        "#EXTINF:6,Generated with https://github.com/shaka-project/shaka-packager version v3.9.3-0a8ba4f-release",
        "#EXTINF:6,Created with Bento4 mp4-hls.py version 1.2.0r639", "Generated with https://github.com/google/shaka-packager version v2.3.0",
        "# Not Created with Bento4 mp4-hls.py version 1.2.0r639", "# Created with Bento4",
        "## Generated with https://github.com/example/shaka-packager version v1"})
    void namesThatAreNotEnough(String line) {
      AnalysisReport r = report(List.of("CODECS_MISSING"));
      assertSame(r, auto(r, line));
    }

    @Test
    void aCommentFarBehindTheBeginning() {
      AnalysisReport r = report(List.of());
      assertSame(r, auto(r, "#EXTINF:6,\na.ts\n".repeat(1000) + SHAKA));
    }

    /** The media was written before the playlist. */
    @Test
    void theCommentCountsMoreThanTheMedia() {
      PackagerReport p = only(auto(report(List.of("CODECS_MISSING"), FFMPEG), SHAKA));
      assertEquals(new PackagerReport("shaka-packager", "Shaka Packager", "v3.9.3-0a8ba4f-release", COMMENT,
          "https://shaka-project.github.io/shaka-packager/html/tutorials/hls.html", null), p);
    }

    @Test
    void theNameInTheMedia() {
      PackagerReport p = only(auto(report(List.of(), null, FFMPEG, new Maker("bento4", null, false))));
      assertEquals(new PackagerReport("ffmpeg", "FFmpeg", "7.1 (libavformat 61.7.100)", INIT, "https://ffmpeg.org/ffmpeg-formats.html#hls-2", null),
          p);
      assertEquals("the service information in the segments", only(auto(report(List.of(), new Maker("ffmpeg", null, true)))).namedIn());
      assertNull(only(auto(report(List.of(), new Maker("ffmpeg", null, true)))).version());
    }

    @Test
    void nobodyNamesIt() {
      AnalysisReport r = report(List.of("CODECS_MISSING"), null, null);
      assertSame(r, auto(r, ""));
      assertNull(r.packagers());
      assertNull(Packagers.madeWith(r));
      assertEquals(List.of(), Packagers.tables(r));
    }

    @Test
    void versionsOfFfmpeg() {
      assertEquals("7.1 (libavformat 61.7.100)", Packagers.ffmpeg("61.7.100"));
      assertEquals("8.1 (libavformat 62.12.100)", Packagers.ffmpeg("62.12.100"));
      assertEquals("4.2 (libavformat 58.29.100)", Packagers.ffmpeg("58.29.100"));
      assertEquals("(libavformat 58.32.104)", Packagers.ffmpeg("58.32.104"), "between two releases");
      assertNull(Packagers.ffmpeg(null));
    }
  }

  // ---------------------------------------------------------------- what to change

  @Nested
  class Settings {

    private static final String TAGS = "APPLE_ATTRIBUTE_MISSING";

    @Test
    void groupedByTheTextInTheOrderOfTheFindings() {
      AnalysisReport r = auto(report(List.of("DEPRECATED_TAG", "APPLE_KEY_FRAMES_RARE", "CODECS_MISSING", "APPLE_KEY_FRAMES_RARE", "SEGMENT_EMPTY",
          "APPLE_TARGET_DURATION"), FFMPEG));
      assertEquals(List.of(new Setting(List.of("DEPRECATED_TAG"), text("FFmpeg", "DEPRECATED_TAG")),
          new Setting(List.of("APPLE_KEY_FRAMES_RARE", "APPLE_TARGET_DURATION"), text("FFmpeg", "APPLE_TARGET_DURATION")),
          new Setting(List.of("CODECS_MISSING"), text("FFmpeg", "CODECS_MISSING"))), only(r).settings());
      assertEquals(List.of("a note"), r.notes());
    }

    /** A setting that somebody doesn't want to hear about, because the finding was left out before. */
    @Test
    void noAdviceForWhatIsIgnored() {
      AnalysisReport r = report(List.of("DEPRECATED_TAG", "CODECS_MISSING"), FFMPEG);
      AnalysisReport some = auto(r.without(IgnoreRules.parse(List.of("CODECS_MISSING"))));
      assertEquals(List.of(List.of("DEPRECATED_TAG")), only(some).settings().stream().map(Setting::codes).toList());
      AnalysisReport all = auto(r.without(IgnoreRules.parse(List.of("*"))));
      assertNull(only(all).settings());
      assertEquals("Made with FFmpeg 7.1 (libavformat 61.7.100), says the initialization section.", Packagers.madeWith(all));
      assertEquals(List.of(), Packagers.tables(all));
      assertEquals(1, all.notes().stream().filter(n -> !n.equals("a note")).count(), "only the one about --ignore");
    }

    @Test
    void noneChangesNothing() {
      AnalysisReport r = report(List.of("CODECS_MISSING"), FFMPEG);
      assertSame(r, Packagers.describe(r, playlists(SHAKA), Packagers.wanted("none")));
    }

    @Test
    void namedPrograms() {
      AnalysisReport r = Packagers.describe(report(List.of("APPLE_IFRAMES_MISSING"), FFMPEG), playlists(""), Packagers.wanted("mediaconvert,ffmpeg"));
      assertEquals(List.of("mediaconvert", "ffmpeg"), r.packagers().stream().map(PackagerReport::id).toList());
      assertEquals(new PackagerReport("mediaconvert", MEDIACONVERT, null, null,
          "https://docs.aws.amazon.com/mediaconvert/latest/apireference/jobs.html",
          List.of(new Setting(List.of("APPLE_IFRAMES_MISSING"), text(MEDIACONVERT, "APPLE_IFRAMES_MISSING")))), r.packagers().get(0));
      assertEquals(INIT, r.packagers().get(1).namedIn(), "the stream names it, too");
      assertEquals(List.of("a note"), r.notes());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        bento4                     | Bento4
        bento4,mediaconvert        | Bento4 or AWS Elemental MediaConvert
        shaka,ffmpeg,bento4        | Shaka Packager or Bento4
        """)
    void withoutASetting(String names, String without) {
      AnalysisReport r = Packagers.describe(report(List.of("CODECS_MISSING")), playlists(""), Packagers.wanted(names));
      assertEquals(List.of("a note", "No setting of " + without + " is known for what was found (--packager)."), r.notes());
      assertEquals(1, r.findings().size());
      assertEquals(names.split(",").length, r.packagers().size());
    }

    /** Nobody asked for these, or there is nothing to change. */
    @Test
    void noNoteWithoutAReason() {
      assertEquals(List.of("a note"), auto(report(List.of("CODECS_MISSING")), SHAKA).notes());
      assertEquals(List.of("a note"), Packagers.describe(report(List.of()), playlists(""), Packagers.wanted("bento4")).notes());
      assertEquals(List.of("a note"), Packagers.describe(report(List.of("CODECS_MISSING")), playlists(""), Packagers.wanted("ffmpeg")).notes());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "null", textBlock = """
        v2.3.0-5bf8ad5-release      | Version 2.5.0 or later. It writes x. | false
        v2.4.1-c731217-release      | Version 2.5.0 or later. It writes x. | false
        v2.5.0-9f11077-release      | Version 2.5.0 or later. It writes x. | true
        v3.9.3-0a8ba4f-release      | Version 2.5.0 or later. It writes x. | true
        v10.0.0-0a8ba4f-release     | Version 2.5.0 or later. It writes x. | true
        8.1 (libavformat 62.12.100) | Version 8.0 or later, or an update.  | true
        8.0 (libavformat 62.3.100)  | Version 8.0 or later, or an update.  | true
        7.1 (libavformat 61.7.100)  | Version 8.0 or later, or an update.  | false
        (libavformat 62.3.100)      | Version 8.0 or later, or an update.  | false
        84764e8-debug               | Version 2.5.0 or later. It writes x. | false
        ab4cb8c-debug               | Version 2.5.0 or later. It writes x. | false
        mp4-hls.py 1.2.0r639        | Version 1.0.0 or later. It writes x. | false
        null                        | Version 2.5.0 or later. It writes x. | false
        v3.9.3-0a8ba4f-release      | `--x`, from version 2.5.0.           | false
        """)
    void anUpdateThatIsThere(String version, String setting, boolean has) {
      assertEquals(has, Packagers.has(version, setting));
    }

    /** A build of a developer has the beginning of a commit as its version, which can begin with digits. */
    @Test
    void adviceForABuildWithoutAVersion() {
      AnalysisReport r = auto(report(List.of(TAGS), new Maker("shaka-packager", "84764e8-debug", false)));
      assertEquals("Made with Shaka Packager 84764e8-debug, says the initialization section.", Packagers.madeWith(r));
      assertNotNull(only(r).settings(), "nobody knows whether this one is new enough");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "v", ".", "v.", "1.", "99999999999999999999.9999999999", "v1.2.3.4.5.6.7.8.9", "\u0661.\u0662"})
    void strangeVersions(String version) {
      assertDoesNotThrow(() -> Packagers.has(version, "Version 2.5.0 or later."));
    }

    /** Rows that begin with a version. */
    @Test
    void noAdviceToUpdateWhatIsNewEnough() {
      assertEquals(List.of(TAGS), only(auto(report(List.of(TAGS)), OLD_SHAKA)).settings().get(0).codes());
      assertNull(only(auto(report(List.of(TAGS)), SHAKA)).settings());
      assertEquals(1, only(auto(report(List.of("FMP4_SDTP_EMPTY"), FFMPEG))).settings().size());
      assertNull(only(auto(report(List.of("FMP4_SDTP_EMPTY"), new Maker("ffmpeg", "62.12.100", false)))).settings());
      assertEquals(1, only(auto(report(List.of("APPLE_BANDWIDTH_INACCURATE"), new Maker("ffmpeg", "61.1.100", false)))).settings().size(), "7.0");
      assertEquals(1, only(Packagers.describe(report(List.of(TAGS)), playlists(""), Packagers.wanted("shaka"))).settings().size(),
          "nobody knows the version");
    }
  }

  // ---------------------------------------------------------------- the reports

  @Nested
  class Shown {

    @Test
    void madeWith() {
      assertEquals("Made with Shaka Packager v3.9.3-0a8ba4f-release, says a comment in the playlist.",
          Packagers.madeWith(auto(report(List.of()), SHAKA)));
      assertEquals("Made with FFmpeg 7.1 (libavformat 61.7.100), says the initialization section.",
          Packagers.madeWith(auto(report(List.of(), FFMPEG))));
      assertEquals("Made with FFmpeg, says the service information in the segments.",
          Packagers.madeWith(auto(report(List.of(), new Maker("ffmpeg", null, true)))));
      assertEquals("Made with Bento4, says the initialization section.",
          Packagers.madeWith(auto(report(List.of(), new Maker("bento4", null, false)))));
      assertEquals("Made with Apple's mediafilesegmenter 1.22, says the initialization section.",
          Packagers.madeWith(auto(report(List.of(), new Maker("mediafilesegmenter", "1.22", false)))));
      assertEquals("Made with Unified Streaming Platform 1.6.7, says a comment in the playlist.",
          Packagers.madeWith(auto(report(List.of()), "## Created with Unified Streaming Platform(version=1.6.7)")));
    }

    @Test
    void namedByTheUser() {
      AnalysisReport r = report(List.of("APPLE_IFRAMES_MISSING"));
      assertNull(Packagers.madeWith(Packagers.describe(r, playlists(""), Packagers.wanted("ffmpeg,shaka"))));
      assertNull(Packagers.madeWith(Packagers.describe(r, playlists(SHAKA), Packagers.wanted("ffmpeg"))), "it is about another one");
      assertEquals("Made with Shaka Packager v3.9.3-0a8ba4f-release, says a comment in the playlist.",
          Packagers.madeWith(Packagers.describe(r, playlists(SHAKA), Packagers.wanted("ffmpeg,shaka"))));
    }

    /** Several services encode with the same program, and only one of them has settings here. */
    @Test
    void anEncoderOfAwsElemental() {
      Maker maker = new Maker("elemental", null, false);
      String made = "Made with an encoder of AWS Elemental, says the initialization section.";
      AnalysisReport r = auto(report(List.of("APPLE_IFRAMES_MISSING"), maker));
      assertEquals(made + " If that was MediaConvert, --packager mediaconvert shows what to change.", Packagers.madeWith(r));
      assertEquals(new PackagerReport("elemental", "an encoder of AWS Elemental", null, INIT, null, null), only(r));
      assertEquals(List.of(), Packagers.tables(r));
      assertEquals(made, Packagers.madeWith(auto(report(List.of("CODECS_MISSING"), maker))), "MediaConvert has no setting for this");
      assertEquals(made, Packagers.madeWith(auto(report(List.of(), maker))));
    }

    @Test
    void tables() throws Exception {
      AnalysisReport r = auto(report(List.of("APPLE_KEY_FRAMES_RARE", "APPLE_TARGET_DURATION", "CODECS_MISSING"), FFMPEG));
      String more = " More: https://hls-ai-analyzer.com/docs/packagers#";
      String explained = "Each of them was tried with FFmpeg 7.1.1, except for updates. "
          + "If another program wrote the playlists, name it with --packager.";
      assertEquals(List.of(new Table("What to change in FFmpeg", explained + more + "ffmpeg", List.of("Finding", "What to change"),
          List.of(List.of("`APPLE_KEY_FRAMES_RARE`\n`APPLE_TARGET_DURATION`", text("FFmpeg", "APPLE_TARGET_DURATION")),
              List.of("`CODECS_MISSING`", text("FFmpeg", "CODECS_MISSING"))), true)), Packagers.tables(r));

      List<Table> named = Packagers.tables(Packagers.describe(report(List.of("APPLE_IFRAMES_MISSING"), FFMPEG), playlists(""),
          Packagers.wanted("ffmpeg,shaka,bento4,mediaconvert")));
      assertEquals(NAMES.stream().map(n -> "What to change in " + n).toList(), named.stream().map(Table::title).toList());
      List<String> headings = Files.readAllLines(GUIDE).stream().filter(l -> l.startsWith("## "))
          .map(l -> l.substring(3).toLowerCase(Locale.ROOT).replace(' ', '-')).toList();
      for (Table t : named) {
        assertFalse(t.explained().contains("--packager"), "the user has named them: " + t.explained());
        assertTrue(headings.contains(t.explained().substring(t.explained().indexOf(more) + more.length())), t.explained());
      }
      assertEquals(List.of("not tried here", "not tried here", "not tried here"), named.subList(1, 4).stream().map(t -> t.explained().replaceAll(
          ".*(not tried here).*", "$1")).toList());
    }

    /** The user is the only one who says that it was FFmpeg. */
    @Test
    void theHintAboutAnotherProgram() {
      AnalysisReport r = Packagers.describe(report(List.of("CODECS_MISSING")), playlists(""), Packagers.wanted("ffmpeg"));
      assertFalse(Packagers.tables(r).get(0).explained().contains("another program"));
      for (Maker m : List.of(FFMPEG, new Maker("ffmpeg", null, true))) {
        String explained = Packagers.tables(auto(report(List.of("CODECS_MISSING"), m))).get(0).explained();
        assertTrue(explained.contains("If another program wrote the playlists"), explained);
      }
    }
  }
}
