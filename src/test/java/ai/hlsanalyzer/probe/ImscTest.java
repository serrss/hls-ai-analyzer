package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.CaptionMedia.imsc;
import static ai.hlsanalyzer.testutil.CaptionMedia.imscInit;
import static ai.hlsanalyzer.testutil.CaptionMedia.ttml;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.CaptionMedia;
import ai.hlsanalyzer.testutil.CaptionMedia.Sample;
import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** IMSC subtitles in fMP4. The segment plays from 100 s to 106 s unless a test says otherwise. */
class ImscTest {

  private static final String URI_1 = "https://example.com/subs/1.m4s";

  private final List<Finding> findings = new ArrayList<>();

  private WebVtt.Cues check(byte[] segment) {
    findings.clear();
    WebVtt.Cues cues = Imsc.check(imscInit(), segment, URI_1, findings);
    findings.forEach(f -> assertTrue(CheckCatalog.get().find(f.code()).isPresent(), f.code()));
    return cues;
  }

  private WebVtt.Cues check(String document) {
    return check(imsc(100, 6, document));
  }

  private void assertOnly(String code, Severity severity, String part) {
    assertEquals(List.of(code), Fixtures.codes(findings), Fixtures.describe(findings));
    assertEquals(severity, findings.get(0).severity());
    assertEquals(URI_1, findings.get(0).source());
    assertTrue(findings.get(0).message().contains(part), findings.get(0).message());
  }

  private static String p(String begin, String end) {
    return "<p region=\"r1\" style=\"s1\" begin=\"" + begin + "\" end=\"" + end + "\">Hello</p>";
  }

  // ---------------------------------------------------------------- subtitles without mistakes

  @Test
  void goodSubtitles() {
    WebVtt.Cues cues = check(ttml("", p("00:01:41.500", "00:01:43") + p("104s", "105.5s")));
    assertEquals(List.of(), findings);
    assertEquals(new WebVtt.Cues(2, 101.5, 105.5, "imsc"), cues);
  }

  @ParameterizedTest
  @CsvSource({"00:01:41.500", "00:01:41:15", "101.5s", "101500ms", "3045f", "1015t", "0.0281944h"})
  void allWaysToWriteATime(String time) {
    WebVtt.Cues cues = check(ttml("ttp:frameRate=\"30\" ttp:tickRate=\"10\"", p(time, "105s")));
    assertEquals(List.of(), findings);
    assertEquals(101.5, cues.start(), 0.001);
  }

  @Test
  void framesOfAmericanTelevision() {
    WebVtt.Cues cues = check(ttml("ttp:frameRate=\"30\" ttp:frameRateMultiplier=\"1000 1001\"", p("3030f", "105s")));
    assertEquals(3030 * 1001 / 30_000.0, cues.start(), 0.001);
  }

  @Test
  void timesCountFromTheElementAround() {
    WebVtt.Cues cues = check(ttml("", "<p begin=\"101s\" dur=\"4s\"><span begin=\"1s\" end=\"2s\">Hello</span></p>"));
    assertEquals(List.of(), findings);
    assertEquals(new WebVtt.Cues(1, 102, 103, "imsc"), cues);
  }

  @Test
  void textWithoutTimesPlaysAsLongAsItsSegment() {
    assertEquals(new WebVtt.Cues(1, 100, 106, "imsc"), check(ttml("", "<p>Hello</p>")));
    assertEquals(List.of(), findings);
  }

  /** A cue that is longer than a segment is in each of them, with its whole time. */
  @Test
  void aCueAcrossSegments() {
    assertEquals(new WebVtt.Cues(1, 100, 106, "imsc"), check(ttml("", p("90s", "200s"))));
    assertEquals(List.of(), findings);
  }

  @Test
  void nobodySpeaks() {
    assertNull(check(ttml("", "")));
    assertNull(check(ttml("", "<p begin=\"0s\" end=\"1s\"> \n </p>")));
    assertEquals(List.of(), findings);
  }

  @Test
  void severalDocumentsInOneSegment() {
    long second = CaptionMedia.TIMESCALE;
    byte[] a = ttml("", p("1s", "2s")).getBytes(StandardCharsets.UTF_8);
    byte[] b = ttml("", p("4s", "5s")).getBytes(StandardCharsets.UTF_8);
    assertEquals(new WebVtt.Cues(2, 1, 5, "imsc"), check(CaptionMedia.segment(new Sample[] {new Sample(0, 0, 3 * second, a),
        new Sample(3 * second, 3 * second, 3 * second, b)})));
    assertEquals(List.of(), findings);
  }

  @Test
  void otherTracksAreNoSubtitles() {
    assertNotNull(Imsc.track(imscInit()));
    assertNull(Imsc.track(null));
    assertNull(Imsc.track(DrmMedia.init(CaptionMedia.track(1, "text", "wvtt"))));
  }

  // ---------------------------------------------------------------- mistakes

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body> | the XML is broken in line 1",
      "WEBVTT | the XML is broken",
      "<html xmlns=\"http://www.w3.org/1999/xhtml\"/> | the document is not TTML, but <html>",
      "<tt xmlns=\"http://www.w3.org/2006/10/ttaf1\"/> | in another namespace than http://www.w3.org/ns/ttml",
      "<tt/> | in another namespace",
      "<!DOCTYPE tt><tt xmlns=\"http://www.w3.org/ns/ttml\"/> | document type definition"})
  void unreadable(String document, String part) {
    assertNull(check(document));
    assertOnly("IMSC_INVALID", Severity.ERROR, part);
  }

  @Test
  void otherEncodings() {
    String document = ttml("", p("101s", "102s"));
    assertNull(check(imsc(100, 6, document.replace("UTF-8", "UTF-16").getBytes(StandardCharsets.UTF_16))));
    assertOnly("IMSC_INVALID", Severity.ERROR, "not UTF-8");
    assertNull(check(imsc(100, 6, document.replace("UTF-8", "ISO-8859-1").getBytes(StandardCharsets.ISO_8859_1))));
    assertOnly("IMSC_INVALID", Severity.ERROR, "not UTF-8");
    assertNotNull(check(document.replace("UTF-8", "utf-8")));
    assertNotNull(check("\uFEFF" + document));
    assertEquals(List.of(), findings);
  }

  @Test
  void timesOfAnotherPartOfTheStream() {
    check(ttml("", p("1s", "3s")));
    assertOnly("IMSC_TIMES_OUTSIDE", Severity.WARNING, "plays from 100.0s to 106.0s on the media timeline, but the times in it are 1.0s to 3.0s, as if the "
        + "timeline started with the segment");
    check(ttml("", p("500s", "503s")));
    assertOnly("IMSC_TIMES_OUTSIDE", Severity.WARNING, "500.0s to 503.0s. Players");
    check(ttml("", p("99s", "100s")));
    assertEquals(List.of(), findings, "times are rounded");
  }

  @ParameterizedTest
  @ValueSource(strings = {"1:41", "101", "00:01:41,500", "abc", "-1s", ""})
  void timesThatCantBeRead(String time) {
    assertNull(check(ttml("", p(time, "105s"))), "nothing is known");
    assertOnly("IMSC_TIME_INVALID", Severity.WARNING, "\"" + time + "\" is not a time in TTML");
  }

  @Test
  void stylesThatAreMissing() {
    check(ttml("", "<p style=\"s1 s9\" region=\"r9\">Hello</p><p style=\"s9\">You</p>"));
    assertOnly("IMSC_STYLE_UNDEFINED", Severity.WARNING, "2 styles or regions that this segment doesn't define: s9, r9.");
    check(ttml("", "<p style=\"s9\">Hello</p>"));
    assertOnly("IMSC_STYLE_UNDEFINED", Severity.WARNING, "doesn't define: s9.");
  }

  /** the names were cut before they were compared. */
  @Test
  void styleWithALongName() {
    String id = "style-".repeat(12);
    check(ttml("", "<p style=\"" + id + "\">Hello</p>").replace("xml:id=\"s1\"", "xml:id=\"" + id + "\""));
    assertEquals(List.of(), findings, Fixtures.describe(findings));
  }

  @Test
  void pictures() {
    check(ttml("ttp:profile=\"http://www.w3.org/ns/ttml/profile/imsc1/image\"", "<p>x</p>"));
    assertOnly("IMSC_IMAGE_PROFILE", Severity.WARNING, "pictures");
    check(ttml("xmlns:smpte=\"http://www.smpte-ra.org/schemas/2052-1/2010/smpte-tt\"", "<div smpte:backgroundImage=\"1.png\"/>"));
    assertOnly("IMSC_IMAGE_PROFILE", Severity.WARNING, "pictures");
    check(ttml("ttp:profile=\"http://www.w3.org/ns/ttml/profile/imsc1/text\"", "<p>x</p>"));
    assertEquals(List.of(), findings);
  }

  /** the XML parser wrote "[Fatal Error] :-1:-1: Invalid byte 1 of 1-byte UTF-8 sequence." between the lines of the report. */
  @Test
  void nothingIsPrintedAboutABrokenDocument() {
    PrintStream err = System.err;
    ByteArrayOutputStream printed = new ByteArrayOutputStream();
    System.setErr(new PrintStream(printed, true, StandardCharsets.UTF_8));
    try {
      check(imsc(100, 6, ttml("", "<p>caf\u00e9</p>").getBytes(StandardCharsets.ISO_8859_1)));
    } finally {
      System.setErr(err);
    }
    assertOnly("IMSC_INVALID", Severity.ERROR, "not UTF-8");
    assertEquals("", printed.toString(StandardCharsets.UTF_8));
  }

  @Test
  void theSameMistakeIsToldOnce() {
    byte[] bad = "<tt".getBytes(StandardCharsets.UTF_8);
    check(CaptionMedia.segment(CaptionMedia.inOrder(bad, bad, bad)));
    assertOnly("IMSC_INVALID", Severity.ERROR, "broken");
  }

  // ---------------------------------------------------------------- hostile files

  @Test
  void nothingIsLoadedForADocument(@TempDir Path dir) throws IOException {
    Path secret = Files.writeString(dir.resolve("secret.txt"), "made-up-secret");
    try (TestServer server = TestServer.start()) {
      for (String system : List.of(secret.toUri().toString(), server.base() + "/x.dtd")) {
        for (String type : List.of("<!DOCTYPE tt SYSTEM \"" + system + "\">", "<!DOCTYPE tt [<!ENTITY x SYSTEM \"" + system + "\">]>",
            "<!DOCTYPE tt [<!ENTITY % x SYSTEM \"" + system + "\"> %x;]>")) {
          assertNull(check(ttml("", "<p style=\"s9\">&x;</p>").replace("?>\n", "?>\n" + type)));
          assertEquals(List.of("IMSC_INVALID"), Fixtures.codes(findings), type);
          assertFalse(findings.toString().contains("made-up-secret"));
        }
      }
      assertEquals(List.of(), server.requests());
    }
  }

  @Test
  void entitiesThatGrow() {
    StringBuilder type = new StringBuilder("<!DOCTYPE tt [<!ENTITY a0 \"aaaaaaaaaa\">");
    for (int i = 1; i < 12; i++) {
      type.append("<!ENTITY a").append(i).append(" \"").append(("&a" + (i - 1) + ";").repeat(10)).append("\">");
    }
    assertTimeoutPreemptively(Duration.ofSeconds(10), () -> check(ttml("", "<p>&a11;</p>").replace("?>\n", "?>\n" + type + "]>")));
    assertEquals(List.of("IMSC_INVALID"), Fixtures.codes(findings));
  }

  @Test
  void deepAndLongDocuments() {
    assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
      check(ttml("", "<p>" + "<span>".repeat(100_000) + "x" + "</span>".repeat(100_000) + "</p>"));
      check(ttml("", "<p style=\"" + "s9 ".repeat(200_000) + "\">x</p>"));
      check(ttml("", p("101s", "102s").repeat(20_000)));
    });
  }

  @Test
  void filesThatAreCutOffOrDamaged() {
    byte[] document = ttml("ttp:frameRate=\"25\"", p("101s", "102s") + "<p>\u00e9\u4e2d</p>").getBytes(StandardCharsets.UTF_8);
    byte[] segment = imsc(100, 6, document);
    Random r = new Random(3);
    assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
      for (int n = 0; n < document.length; n++) {
        check(imsc(100, 6, Arrays.copyOf(document, n)));
      }
      for (int n = 0; n < segment.length; n++) {
        check(Arrays.copyOf(segment, n));
      }
      for (int i = 0; i < 10_000; i++) {
        check(CaptionsTest.damaged(segment, r));
      }
    });
  }

  // ---------------------------------------------------------------- with the rest of a segment

  /** ffprobe says that a file with nothing but subtitles ends with its last text. */
  @Test
  @DisabledOnOs(OS.WINDOWS) // the stand-in for ffprobe is a shell script
  void theDurationOfSubtitlesIsNotCompared(@TempDir Path dir) throws IOException {
    Path script = Files.writeString(dir.resolve("ffprobe"), "#!/bin/sh\necho '{\"format\":{\"format_name\":\"mov,mp4\",\"start_time\":\"100\",\"duration\":\"1.5\"},"
        + "\"streams\":[{\"index\":0,\"codec_type\":\"subtitle\",\"codec_name\":\"ttml\"}],\"packets\":[]}'\n");
    assertTrue(script.toFile().setExecutable(true));
    MapFetcher net = new MapFetcher().ok("https://example.com/subs/init.mp4", imscInit(), "video/mp4")
        .ok(URI_1, imsc(100, 6, ttml("", p("100s", "101.5s"))), "video/mp4");
    SegmentChecker.Result result = new SegmentChecker(net, new Ffprobe(script.toString(), Duration.ofSeconds(20))).check(PlaylistParser.parse(
        "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:6,\n1.m4s\n#EXT-X-ENDLIST\n", URI.create("https://example.com/subs/i.m3u8")), null, 3);
    assertEquals(List.of(), result.findings(), Fixtures.describe(result.findings()));
    assertEquals(new WebVtt.Cues(1, 100, 101.5, "imsc"), result.segments().get(0).cues());
    assertNull(result.segments().get(0).captions());
  }
}
