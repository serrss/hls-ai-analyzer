package ai.hlsanalyzer.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.ai.AiSummary;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.drm.Protection;
import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Fixer.Change;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReportRendererTest {

  private static final String NL = System.lineSeparator();
  private static final String ESC = "\u001b";
  private static final String INJECTED = "\u001b]0;owned\u0007\u001b[2J";
  private static final String INJECTED_SHOWN = "\\x1b]0;owned\\x07\\x1b[2J";

  private static final Finding ERROR = new Finding(Severity.ERROR, "EXTINF_EXCEEDS_TARGET",
      "1 segment(s) are longer.", "http://example.com/stream/v1/index.m3u8", 7, "RFC 8216 §4.3.3.1");
  private static final Finding INFO = new Finding(Severity.INFO, "UNKNOWN_TAG", "Unrecognized tag X (1x).",
      Reports.URL, null, null);

  private static AnalysisReport sample(AiSummary ai, List<String> notes) {
    return Reports.report(List.of(ERROR, INFO), List.of(Reports.master(), Reports.variant("v1/index.m3u8")), ai,
        notes);
  }

  private static AiSummary twoIssues() {
    return new AiSummary("m", "FAIL", "s", List.of(new AiSummary.Issue("error", "A", "E", "R", List.of("E1", "W1")),
        new AiSummary.Issue("info", "B", "E", " ")), 1);
  }

  /** A report where every playlist-, server- and AI-derived string carries terminal escapes. */
  private static AnalysisReport hostile() {
    Finding f = new Finding(Severity.WARNING, "UNKNOWN_TAG", "Unrecognized tag EXT-X-" + INJECTED + " (1x).",
        "http://example.com/stream/" + INJECTED + ".m3u8", 3, "RFC 8216 §4.1");
    PlaylistReport p = new PlaylistReport("audio", "http://example.com/stream/a" + INJECTED + ".m3u8",
        "Eng" + INJECTED, "media", 3, 6L, 1, 6.0, false, null, null, null, null, null);
    PlaylistReport failed = new PlaylistReport("variant", "http://example.com/stream/x.m3u8", null, null, null, null,
        null, null, null, null, null, null, null, "server said " + INJECTED);
    AiSummary ai = new AiSummary("model" + INJECTED, "WARN" + INJECTED, "Summary " + INJECTED,
        List.of(new AiSummary.Issue("warning" + INJECTED, "Title" + INJECTED, "Explanation " + INJECTED,
            "Fix " + INJECTED, List.of("CODE" + INJECTED))), 1);
    return Reports.report(List.of(f), List.of(Reports.master(), p, failed), ai, List.of("AI review failed: " + INJECTED));
  }

  @Nested
  class Text {

    private final String out = new TextRenderer(false).render(sample(null, List.of("ffprobe was not found.")));

    @Test
    void headerOverviewAndPlaylists() {
      assertTrue(out.startsWith("hls-analyzer test  " + Reports.URL + NL), out);
      assertTrue(out.contains("Master playlist with 2 variant(s) and 1 rendition(s). Checked 2 playlist(s) and 0 "
          + "segment(s)"), out);
      assertTrue(out.contains("Playlists" + NL), out);
      assertTrue(out.contains("  master    master.m3u8" + NL), out);
      assertTrue(out.contains("  variant   v1/index.m3u8" + NL), out);
      assertTrue(out.contains("1280x720 2.50 Mbps · v3 · VOD · 10 segments · "), out);
      assertTrue(out.contains(" · target 6s"), out);
    }

    @Test
    void findingsAndResult() {
      assertTrue(out.contains("  ERROR    EXTINF_EXCEEDS_TARGET  v1/index.m3u8:7" + NL), out);
      assertTrue(out.contains("           1 segment(s) are longer. (RFC 8216 §4.3.3.1)" + NL), out);
      assertTrue(out.contains("  INFO     UNKNOWN_TAG  master.m3u8" + NL), out);
      assertTrue(out.contains("Result: FAIL — 1 error(s), 0 warning(s), 1 info"), out);
      assertTrue(out.contains("note: ffprobe was not found."), out);
      assertFalse(out.contains(ESC), "no colour codes when colour is off");
    }

    @Test
    void emptyReport() {
      String text = new TextRenderer(false).render(Reports.report(List.of(),
          List.of(Reports.liveMedia(Reports.URL, "media")), null, List.of()));
      assertTrue(text.contains("No problems found."), text);
      assertTrue(text.contains("Media playlist (live)."), text);
      assertTrue(text.contains("Result: OK — 0 error(s), 0 warning(s), 0 info"), text);
      assertFalse(text.contains("Playlists"), "a single playlist without segments has no playlist section");
    }

    @Test
    void aiSection() {
      String text = new TextRenderer(false).render(sample(Reports.ai("A short summary."), List.of()));
      assertTrue(text.contains("AI review (test-model): WARN"), text);
      assertTrue(text.contains("  A short summary." + NL), text);
      assertTrue(text.contains("  1. [warning] Short title" + NL), text);
      assertTrue(text.contains("     An explanation." + NL), text);
      assertTrue(text.contains("     Fix: A recommendation." + NL), text);

      AiSummary noFix = new AiSummary("m", "OK", "", List.of(new AiSummary.Issue("info", "T", "E", " ")), null);
      String bare = new TextRenderer(false).render(sample(noFix, List.of()));
      assertFalse(bare.contains("Fix:"), bare);
    }

    @Test
    void whatAnIssueIsBasedOn() {
      String text = new TextRenderer(false).render(sample(twoIssues(), List.of()));
      assertTrue(text.contains("     Fix: R" + NL + "     Based on E1, W1" + NL), text);
      assertTrue(text.contains("     An observation of the model that no check confirms." + NL), text);
    }

    @Test
    void colourUsesAnsiCodes() {
      String coloured = new TextRenderer(true).render(sample(Reports.ai("s"), List.of()));
      assertTrue(coloured.contains(ESC + "[1mhls-analyzer test" + ESC + "[0m"), coloured);
      assertTrue(coloured.contains(ESC + "[31mERROR   " + ESC + "[0m"), coloured);
      assertTrue(coloured.contains(ESC + "[31m" + ESC + "[1mFAIL" + ESC + "[0m"), coloured);
    }

    @Test
    void detailsVariants() {
      assertEquals("not fetched: HTTP 404", TextRenderer.details(new PlaylistReport("variant", "u", null, null, null,
          null, null, null, null, null, null, null, null, "HTTP 404")));
      String event = TextRenderer.details(new PlaylistReport("variant", "u", null, "media", null, 6L, 2, 12.0, false,
          "EVENT", null, null, null, null));
      assertTrue(event.startsWith("EVENT · 2 segments"), event);
      String live = TextRenderer.details(Reports.liveMedia("u", "media"));
      assertTrue(live.startsWith("v3 · live · 3 segments"), live);
      ProbeResult probe = new ProbeResult("mpegts", 2.0, 0.0, List.of(
          new ProbeResult.StreamInfo("video", "h264", null, 160, 90, null, null, null),
          new ProbeResult.StreamInfo("audio", "aac", null, null, null, null, 2, 48000),
          new ProbeResult.StreamInfo("data", null, null, null, null, null, null, null)));
      String probed = TextRenderer.details(new PlaylistReport("media", "u", null, "media", 3, 2L, 1, 2.0, false, "VOD",
          null, null, List.of(new SegmentReport(0, "s", 200, 36848L, 2.0, 147.4, false, probe, null)), null));
      assertTrue(probed.contains("probed: h264+aac"), probed);
      assertTrue(probed.contains(String.format("%.0f kbit/s", 147.4)), probed);
    }

    private String details(List<String> drm, Protection protection) {
      SegmentReport s = new SegmentReport(0, "s", 200, 750_000L, 6.0, 1000.0, true, null, null, null, null, null, protection);
      return TextRenderer.details(new PlaylistReport("media", "u", null, "media", 6, 6L, 1, null, false, "VOD", null, null,
          List.of(s), null, null, drm));
    }

    private Protection.Track track(String type, String scheme, Boolean encrypted) {
      return new Protection.Track(type, "x", scheme, null, null, encrypted);
    }

    @Test
    void detailsNameTheDrmSystemsAndTheEncryption() {
      Protection cbcs = new Protection(List.of(track("video", "cbcs", true), track("audio", "cbcs", true)), List.of());
      assertEquals("v6 · VOD · 1 segments · target 6s · FairPlay+PlayReady+Widevine · cbcs encryption · 1000 kbit/s",
          details(List.of("FairPlay", "PlayReady", "Widevine"), cbcs));
      assertEquals("v6 · VOD · 1 segments · target 6s · cbcs encryption · 1000 kbit/s", details(null, cbcs));
      assertEquals("v6 · VOD · 1 segments · target 6s · Widevine · 1000 kbit/s", details(List.of("Widevine"), null));
      assertTrue(details(null, new Protection(List.of(track("video", "cenc", true), track("audio", "cbcs", true)), List.of()))
          .contains(" · cenc+cbcs encryption · "));
      assertTrue(details(null, new Protection(List.of(track("video", "cbcs", true), track("audio", null, false)), List.of()))
          .contains(" · cbcs encryption · "), "clear audio has no scheme");
    }

    /** A scheme that isn't used, or that can't be told, isn't "encryption". */
    @Test
    void detailsOnlyCallEncryptedWhatIsEncrypted() {
      for (Protection p : List.of(new Protection(List.of(track("video", "cenc", false)), List.of()),
          new Protection(List.of(track("video", "cenc", null)), List.of()), new Protection(List.of(), List.of()))) {
        assertEquals("v6 · VOD · 1 segments · target 6s · 1000 kbit/s", details(null, p));
      }
    }

    @Test
    void detailsOfAMasterPlaylistNameTheDrmSystems() {
      assertEquals("v6 · FairPlay+Widevine", TextRenderer.details(new PlaylistReport("master", "u", null, "master", 6, null, null, null,
          null, null, 2, 0, null, null, null, List.of("FairPlay", "Widevine"))));
    }

    @Test
    void overviewForInputThatIsNotAPlaylist() {
      PlaylistReport input = new PlaylistReport("input", Reports.URL, null, null, null, null, null, null, null, null,
          null, null, null, "not an HLS playlist (no #EXTM3U)");
      AnalysisReport r = new AnalysisReport("hls-analyzer", "test", Reports.URL, "unknown", Reports.STARTED, 0,
          AnalysisReport.Status.FAIL, new AnalysisReport.Counts(1, 0, 0), List.of(input), List.of(), null, null,
          List.of(), java.util.Map.of());
      assertTrue(TextRenderer.overview(r).startsWith("Playlist type: unknown."), TextRenderer.overview(r));
    }

    @Test
    void wrapKeepsLinesWithinWidth() {
      String words = "word ".repeat(60).trim();
      String wrapped = TextRenderer.wrap(words, "    ");
      for (String line : wrapped.split(NL)) {
        assertTrue(line.length() <= 96, line.length() + ": " + line);
        assertTrue(line.startsWith("    word"), line);
      }
      assertTrue(wrapped.split(NL).length > 2);
      String longWord = "x".repeat(150);
      assertEquals("  " + longWord, TextRenderer.wrap(longWord, "  "), "a single long word is not split");
    }

    @Test
    void longLinesAreWrappedInATerminalOnly() {
      String words = "word ".repeat(40).trim();
      AnalysisReport r = Reports.report(List.of(new Finding(Severity.ERROR, "X", words, Reports.URL, 3, "RFC 8216 §4.3.3.1")),
          List.of(Reports.master()), null, List.of("note " + words));
      String whole = new TextRenderer(false).render(r);
      assertTrue(whole.contains("           " + words + " (RFC 8216 §4.3.3.1)" + NL), whole);
      assertTrue(whole.contains("note: note " + words + NL), whole);
      String coloured = new TextRenderer(true).render(r);
      assertTrue(coloured.contains(" " + ESC + "[2m(RFC 8216 §4.3.3.1)" + ESC + "[0m" + NL), "the reference stays in one piece");
      String seen = coloured.replaceAll("\u001b\\[[0-9;]*m", "");
      seen.lines().forEach(l -> assertTrue(l.length() <= 96, l));
      assertEquals(whole.replaceAll("\\s+", " "), seen.replaceAll("\\s+", " "));
    }

    @Test
    void hostileStringsNeverReachTheTerminalRaw() {
      String plain = new TextRenderer(false).render(hostile());
      assertFalse(plain.contains(ESC), plain);
      assertFalse(plain.contains("\u0007"), plain);
      assertTrue(plain.contains(INJECTED_SHOWN), plain);
      assertTrue(plain.contains("Title" + INJECTED_SHOWN), plain);
      assertTrue(plain.contains("Based on CODE" + INJECTED_SHOWN), plain);
      assertTrue(plain.contains("note: AI review failed: " + INJECTED_SHOWN), plain);
      assertTrue(plain.contains("not fetched: server said " + INJECTED_SHOWN), plain);

      String coloured = new TextRenderer(true).render(hostile());
      String withoutOwnColours = coloured.replaceAll("\u001b\\[[0-9;]*m", "");
      assertFalse(withoutOwnColours.contains(ESC), "only the renderer's own SGR colour codes may remain");
      assertFalse(coloured.contains("\u0007"));
    }
  }

  @Nested
  class Markdown {

    private final String md = new MarkdownRenderer().render(sample(Reports.ai("Summary."), List.of("a note")));

    @Test
    void structure() {
      assertTrue(md.startsWith("# HLS analysis: FAIL\n\n`" + Reports.URL + "`\n\n"), md);
      assertTrue(md.contains("**1** error(s), **0** warning(s), 1 info."), md);
      assertTrue(md.contains("## Playlists\n\n| Role | Playlist | Details |\n|---|---|---|\n"), md);
      assertTrue(md.contains("| variant | `v1/index.m3u8` | 1280x720 2.50 Mbps · v3 · VOD · 10 segments"), md);
      assertTrue(md.contains("| ERROR | `EXTINF_EXCEEDS_TARGET` | `v1/index.m3u8:7` | 1 segment(s) are longer. "
          + "(RFC 8216 §4.3.3.1) |\n"), md);
      assertTrue(md.contains("| INFO | `UNKNOWN_TAG` | `master.m3u8` | Unrecognized tag X (1x). |\n"), md);
      assertTrue(md.contains("## AI review (test-model): WARN\n\nSummary.\n\n"), md);
      assertTrue(md.contains("1. **Short title** _(warning)_  \n   An explanation.  \n   Fix: A recommendation.  \n"
          + "   An observation of the model that no check confirms.\n"), md);
      assertTrue(md.endsWith("\n> a note\n"), md);
    }

    @Test
    void whatAnIssueIsBasedOn() {
      String out = new MarkdownRenderer().render(sample(twoIssues(), List.of()));
      assertTrue(out.contains("   Fix: R  \n   Based on E1, W1\n"), out);
      assertTrue(out.contains("   E  \n   An observation of the model that no check confirms.\n"), out);
    }

    @Test
    void codesCantAddLinksOrHtml() {
      AiSummary ai = new AiSummary("m", "WARN", "s", List.of(new AiSummary.Issue("info", "T", "E", "R",
          List.of("[a](http://evil)", "<img src=x>\n# b"))), 1);
      String out = new MarkdownRenderer().render(sample(ai, List.of()));
      assertTrue(out.contains("Based on [a]\\(http://evil), &lt;img src=x> # b\n"), out);
    }

    @Test
    void emptyFindingsAndSinglePlaylist() {
      String empty = new MarkdownRenderer().render(Reports.report(List.of(),
          List.of(Reports.liveMedia(Reports.URL, "media")), null, List.of()));
      assertTrue(empty.contains("## Findings\n\nNo problems found.\n"), empty);
      assertFalse(empty.contains("## Playlists"), empty);
      assertFalse(empty.contains("## AI review"), empty);
    }

    @Test
    void textFromAPlaylistCantAddLinksImagesOrHtml() {
      Finding f = new Finding(Severity.WARNING, "X", "[a](http://evil) ![b](http://evil/i.png) <img src=x> a <= b \\| c",
          "http://example.com/stream/`a`.m3u8", null, null);
      String out = new MarkdownRenderer().render(Reports.report(f));
      assertTrue(out.contains("| `%60a%60.m3u8` | [a]\\(http://evil) ![b]\\(http://evil/i.png) &lt;img src=x> a <= b "
          + "\\&#124; c |"), out);
    }

    @Test
    void tableCellsEscapePipesAndFlattenNewlines() {
      Finding f = new Finding(Severity.WARNING, "X", "a | b\nc", "http://example.com/stream/a|b.m3u8", null, null);
      String out = new MarkdownRenderer().render(Reports.report(f));
      assertTrue(out.contains("| WARNING | `X` | `a\\|b.m3u8` | a \\| b c |"), out);
    }

    @Test
    void hostileStringsAreNeutralized() {
      String out = new MarkdownRenderer().render(hostile());
      assertFalse(out.contains(ESC), out);
      assertFalse(out.contains("\u0007"), out);
      assertTrue(out.contains("Summary " + INJECTED_SHOWN), out);
      assertTrue(out.contains("Based on CODE" + INJECTED_SHOWN), out);
      assertTrue(out.contains("> AI review failed: " + INJECTED_SHOWN), out);
    }
  }

  @Nested
  class Json {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void fullReportRoundTrips() throws Exception {
      String out = new JsonRenderer().render(sample(Reports.ai("s"), List.of("n")));
      assertTrue(out.endsWith(NL));
      JsonNode j = mapper.readTree(out);
      assertEquals("hls-analyzer", j.path("tool").asText());
      assertEquals("test", j.path("version").asText());
      assertEquals(Reports.URL, j.path("url").asText());
      assertEquals("FAIL", j.path("status").asText());
      assertEquals("2026-01-02T03:04:05Z", j.path("startedAt").asText(), "ISO-8601, not a timestamp number");
      assertEquals(1, j.path("counts").path("errors").asInt());
      assertEquals("EXTINF_EXCEEDS_TARGET", j.path("findings").get(0).path("code").asText());
      assertEquals(7, j.path("findings").get(0).path("line").asInt());
      assertTrue(j.path("findings").get(1).path("line").isMissingNode(), "nulls are omitted");
      assertTrue(j.path("excerpts").isMissingNode(), "excerpts are only for the AI prompt");
      assertTrue(j.path("watch").isMissingNode());
      assertEquals("test-model", j.path("ai").path("model").asText());
      assertEquals("n", j.path("notes").get(0).asText());
      assertEquals("variant", j.path("playlists").get(1).path("role").asText());
    }

    @Test
    void controlCharactersAreEscapedInJson() throws Exception {
      String out = new JsonRenderer().render(hostile());
      assertFalse(out.contains(ESC));
      JsonNode j = mapper.readTree(out);
      assertTrue(j.path("findings").get(0).path("message").asText().contains(INJECTED), "the data itself is intact");
    }
  }

  /** What {@code --fix} wrote. */
  @Nested
  class Corrections {

    private String render(boolean color, String file, List<Change> changes) {
      return new TextRenderer(color).render(sample(null, List.of())
          .withFixes(List.of(new AnalysisReport.Corrected(Reports.URL, file, changes)), "a note"));
    }

    @Test
    void eachKindOfChange() {
      String out = render(false, "out/master.m3u8", List.of(
          new Change(List.of("MISSING_EXTM3U"), null, 1, null, "#EXTM3U"),
          new Change(List.of("MISSING_EXTM3U"), 1, null, "", null),
          new Change(List.of("MEDIA_SEQUENCE_AFTER_SEGMENT"), 9, 2, "#EXT-X-MEDIA-SEQUENCE:5", "#EXT-X-MEDIA-SEQUENCE:5"),
          new Change(List.of("WHITESPACE", "INVALID_URI"), 5, 6, " a b.ts", "a%20b.ts")));
      assertTrue(out.contains(String.join(NL, "Corrected  out/master.m3u8",
          "  new line 1  MISSING_EXTM3U", "    + #EXTM3U",
          "  line 1  MISSING_EXTM3U", "    - (empty line)",
          "  line 9  MEDIA_SEQUENCE_AFTER_SEGMENT", "    #EXT-X-MEDIA-SEQUENCE:5  (moved to line 2)",
          "  line 5  WHITESPACE, INVALID_URI", "    - \" a b.ts\"", "    + a%20b.ts", "")), out);
      assertFalse(out.contains("more lines"), out);
      assertTrue(out.contains("note: a note"), out);
    }

    @ParameterizedTest
    @CsvSource({"8, 8, 0", "9, 8, 1", "500, 8, 492"})
    void onlyTheFirstOfManyLines(int changes, int shown, int more) {
      String out = render(false, "a.m3u8", IntStream.rangeClosed(1, changes)
          .mapToObj(i -> new Change(List.of("WHITESPACE"), i, i, " line", "line")).toList());
      assertEquals(shown, out.lines().filter(l -> l.endsWith("  WHITESPACE")).count(), out);
      assertEquals(more > 0, out.contains("  and " + more + " more line"), out);
    }

    @Test
    void controlCharactersAreShownNotSent() {
      String out = render(false, "out/" + INJECTED + ".m3u8", List.of(
          new Change(List.of("INVALID_URI"), 4, 4, "a " + INJECTED, "a%20" + INJECTED),
          new Change(List.of("MEDIA_SEQUENCE_AFTER_SEGMENT"), 9, 2, "#X:" + INJECTED, "#X:" + INJECTED)));
      assertFalse(out.contains(ESC), out);
      for (String shown : List.of("out/", "- a ", "+ a%20", "#X:")) {
        assertTrue(out.contains(shown + INJECTED_SHOWN), out);
      }
    }

    @Test
    void colourForWhatWasRemovedAndAdded() {
      String out = render(true, "a.m3u8", List.of(new Change(List.of("INVALID_URI"), 4, 4, "a b", "a%20b")));
      assertTrue(out.contains(ESC + "[31m    - a b" + ESC + "[0m"), out);
      assertTrue(out.contains(ESC + "[32m    + a%20b" + ESC + "[0m"), out);
    }

    @Test
    void jsonHasTheFieldOnlyWhenItWasAskedFor() throws Exception {
      JsonNode without = new ObjectMapper().readTree(new JsonRenderer().render(sample(null, List.of())));
      assertTrue(without.path("fixes").isMissingNode(), without.toString());
      JsonNode nothing = new ObjectMapper().readTree(new JsonRenderer().render(sample(null, List.of()).withFixes(List.of(), "n")));
      assertEquals("[]", nothing.path("fixes").toString());
      assertEquals("[\"n\"]", nothing.path("notes").toString());
    }
  }

  @Test
  void factory() {
    assertInstanceOf(TextRenderer.class, ReportRenderer.of(ReportRenderer.Format.TEXT, false, java.nio.file.Path.of(".")));
    assertInstanceOf(JsonRenderer.class, ReportRenderer.of(ReportRenderer.Format.JSON, true, java.nio.file.Path.of(".")));
    assertInstanceOf(MarkdownRenderer.class, ReportRenderer.of(ReportRenderer.Format.MARKDOWN, false, java.nio.file.Path.of(".")));
    assertInstanceOf(HtmlRenderer.class, ReportRenderer.of(ReportRenderer.Format.HTML, true, java.nio.file.Path.of(".")));
    assertInstanceOf(SarifRenderer.class, ReportRenderer.of(ReportRenderer.Format.SARIF, true, java.nio.file.Path.of(".")));
  }

  @ParameterizedTest(name = "{0} vs {1} -> {2}")
  @CsvSource(delimiter = '|', value = {
      "http://example.com/s/master.m3u8      | http://example.com/s/master.m3u8 | master.m3u8",
      "http://example.com/s/v1/index.m3u8    | http://example.com/s/master.m3u8 | v1/index.m3u8",
      "http://cdn.example.com/x/seg.ts       | http://example.com/s/master.m3u8 | http://cdn.example.com/x/seg.ts",
      "file:/tmp/a/v/index.m3u8              | file:///tmp/a/master.m3u8        | v/index.m3u8",
      "file:///tmp/a/v/index.m3u8            | file:/tmp/a/master.m3u8          | v/index.m3u8",
      "file:///tmp/b/x.m3u8                  | file:///tmp/a/master.m3u8        | file:/tmp/b/x.m3u8"})
  void shortSource(String source, String base, String expected) {
    assertEquals(expected, ReportRenderer.shortSource(source, base));
  }

  @Test
  void shortSourceEdgeCases() {
    assertEquals("", ReportRenderer.shortSource(null, Reports.URL));
    assertEquals("http://example.com/x", ReportRenderer.shortSource("http://example.com/x", null));
  }
}
