package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.Accessibility.Line;
import ai.hlsanalyzer.analysis.AnalysisOptions.VariantMode;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.report.ReportRenderer;
import ai.hlsanalyzer.report.ReportRenderer.Format;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What a stream declares for people who are deaf, hard of hearing or blind, and how the reports show it. */
class AccessibilityTest {

  private static final String URL = "https://example.com/master.m3u8";
  private static final String SDH = "public.accessibility.transcribes-spoken-dialog,public.accessibility.describes-music-and-sound";
  private static final String VARIANT = "#EXT-X-STREAM-INF:BANDWIDTH=1000000\nv.m3u8";

  private static String media(String type, String group, String name, String more) {
    return "#EXT-X-MEDIA:TYPE=" + type + ",GROUP-ID=\"" + group + "\",NAME=\"" + name + "\"" + (type.equals("CLOSED-CAPTIONS") ? "" : ",URI=\"" + group
        + ".m3u8\"") + more;
  }

  private static List<String> lines(String... media) {
    return Accessibility.of(Fixtures.parse("#EXTM3U\n" + String.join("\n", media) + "\n" + VARIANT)).lines().stream().map(Line::text).toList();
  }

  private static AnalysisReport report(String... media) throws Exception {
    MapFetcher net = new MapFetcher().ok(URL, "#EXTM3U\n" + String.join("\n", media) + "\n" + VARIANT + "\n");
    return new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(VariantMode.NONE, 0), null).analyze(URI.create(URL));
  }

  private static String render(Format format, AnalysisReport r) {
    return ReportRenderer.of(format, false, Path.of("/work")).render(r).replace("\r\n", "\n");
  }

  @Test
  void allKinds() {
    assertEquals(List.of("en (CC1)", "en", "de, fr", "en"), lines(
        media("CLOSED-CAPTIONS", "cc", "English", ",LANGUAGE=\"en\",INSTREAM-ID=\"CC1\""),
        media("SUBTITLES", "subs", "English SDH", ",LANGUAGE=\"en\",CHARACTERISTICS=\"" + SDH + "\""),
        media("SUBTITLES", "subs", "Deutsch", ",LANGUAGE=\"de\""),
        media("SUBTITLES", "subs", "Fran\u00e7ais", ",LANGUAGE=\"fr\",CHARACTERISTICS=\"public.accessibility.transcribes-spoken-dialog\""),
        media("SUBTITLES", "subs", "Forced", ",LANGUAGE=\"es\",FORCED=YES,AUTOSELECT=YES"),
        media("AUDIO", "a", "English", ",LANGUAGE=\"en\""),
        media("AUDIO", "a", "Described", ",LANGUAGE=\"en\",CHARACTERISTICS=\"public.accessibility.describes-video\"")));
  }

  @Test
  void nothing() {
    assertEquals(List.of("none", "none", "none", "none"), lines());
  }

  @Test
  void whatElseIsSaid() {
    assertEquals("de (easy to read, made by software), \"No language\", unknown language", lines(
        media("SUBTITLES", "s", "Leicht", ",LANGUAGE=\"de\",CHARACTERISTICS=\"public.easy-to-read, public.machine-generated\""),
        media("SUBTITLES", "s", "No language", ""), "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",URI=\"s.m3u8\"").get(2));
  }

  @Test
  void eachGroupHasTheSameOnes() {
    String cc = ",LANGUAGE=\"en\",INSTREAM-ID=\"CC1\"";
    assertEquals("en (CC1)", lines(media("CLOSED-CAPTIONS", "a", "English", cc), media("CLOSED-CAPTIONS", "b", "English", cc)).get(0));
  }

  @Test
  void aLongList() {
    String[] all = new String[20];
    for (int i = 0; i < all.length; i++) {
      all[i] = media("SUBTITLES", "s", "n" + i, ",LANGUAGE=\"x" + i + "\"");
    }
    assertTrue(lines(all).get(2).endsWith("x11 and 8 more"));
  }

  // ---------------------------------------------------------------- reports

  @Test
  void itIsInTheReportsOfMasterPlaylistsOnly() throws Exception {
    AnalysisReport r = report(media("CLOSED-CAPTIONS", "cc", "English", ",LANGUAGE=\"en\",INSTREAM-ID=\"CC1\""));
    assertTrue(render(Format.TEXT, r).contains("Accessibility\n  Closed captions    en (CC1)\n  SDH subtitles      none\n"), render(Format.TEXT, r));
    assertTrue(render(Format.MARKDOWN, r).contains("## Accessibility\n\n| What | Languages |\n|---|---|\n| Closed captions | en (CC1) |\n"));
    assertTrue(render(Format.HTML, r).contains("<h2>Accessibility</h2>") && render(Format.HTML, r).contains("<td>Closed captions</td><td>en (CC1)</td>"));
    JsonNode offer = new ObjectMapper().readTree(render(Format.JSON, r)).path("accessibility").path("closedCaptions").path(0);
    assertEquals("{\"language\":\"en\",\"name\":\"English\",\"channel\":\"CC1\"}", offer.toString());

    MapFetcher net = new MapFetcher().ok(URL, "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n");
    AnalysisReport media = new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(VariantMode.NONE, 0), null).analyze(URI.create(URL));
    assertNull(media.accessibility());
    for (Format f : Format.values()) {
      assertFalse(render(f, media).toLowerCase(java.util.Locale.ROOT).contains("accessibility"), f.name());
    }
  }

  @Test
  void hostileNames() throws Exception {
    String bad = "<img src=x onerror=alert(1)>|[a](javascript:alert(1))`\u001b[31m&";
    AnalysisReport r = report(media("SUBTITLES", "s", bad, ""), media("CLOSED-CAPTIONS", "c", "x", ",LANGUAGE=\"" + bad + "\",INSTREAM-ID=\"" + bad + "\""));
    String html = render(Format.HTML, r);
    assertFalse(html.contains("<img src=x"), "HTML");
    assertTrue(html.contains("&lt;img src=x onerror=alert(1)&gt;|"));
    String markdown = render(Format.MARKDOWN, r);
    String section = markdown.substring(markdown.indexOf("## Accessibility"));
    assertFalse(section.contains("<img") || section.contains("[a](javascript"), section);
    for (String line : section.lines().filter(l -> l.startsWith("| ")).toList()) {
      assertEquals(3, line.replace("\\|", "").chars().filter(c -> c == '|').count(), line);
    }
    for (Format f : List.of(Format.TEXT, Format.MARKDOWN, Format.HTML)) {
      assertFalse(render(f, r).contains("\u001b"), f.name());
    }
    assertEquals(bad, new ObjectMapper().readTree(render(Format.JSON, r)).path("accessibility").path("subtitles").path(0).path("name").asText());
  }

  @Test
  void credentialsAreHidden() throws Exception {
    String secret = "fake" + "-value-" + "91c2";
    AnalysisReport r = report(media("SUBTITLES", "s", "https://example.com/?token=" + secret, "")).redacted();
    for (Format f : Format.values()) {
      assertFalse(render(f, r).contains(secret), f.name());
    }
    assertEquals(1, r.accessibility().subtitles().size());
  }
}
