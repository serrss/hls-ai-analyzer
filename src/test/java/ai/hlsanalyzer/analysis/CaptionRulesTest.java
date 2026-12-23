package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.CaptionMedia.analogText;
import static ai.hlsanalyzer.testutil.CaptionMedia.imsc;
import static ai.hlsanalyzer.testutil.CaptionMedia.imscInit;
import static ai.hlsanalyzer.testutil.CaptionMedia.picture;
import static ai.hlsanalyzer.testutil.CaptionMedia.plain;
import static ai.hlsanalyzer.testutil.CaptionMedia.silence;
import static ai.hlsanalyzer.testutil.CaptionMedia.ts;
import static ai.hlsanalyzer.testutil.CaptionMedia.ttml;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions.VariantMode;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a master playlist promises about captions and subtitles, compared with the segments. */
class CaptionRulesTest {

  private static final String BASE = "https://example.com/v/";
  private static final byte[] NONE = ts(false, plain(false));
  private static final byte[] EMPTY = ts(false, picture(false, silence()));
  private static final byte[] CC1 = ts(false, picture(false, analogText(1)));
  private static final byte[] CC3 = ts(false, picture(false, analogText(3)));

  private final MapFetcher net = new MapFetcher();
  private String codecs = "avc1.64001f";

  private static String captions(String channel) {
    return "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"" + channel + "\",LANGUAGE=\"en\",INSTREAM-ID=\"" + channel + "\"\n";
  }

  /** A stream with one quality for each list of segments. @param attributes of each quality */
  private void stream(String media, String attributes, byte[]... qualities) {
    StringBuilder master = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n" + media);
    for (int q = 0; q < qualities.length; q++) {
      master.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(q + 1).append("000000,CODECS=\"").append(codecs).append("\",RESOLUTION=640x").append(360 + q).append(attributes)
          .append('\n').append(q).append(".m3u8\n");
      StringBuilder p = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
      for (int i = 0; i < 4; i++) {
        p.append("#EXTINF:6,\n").append(q).append('-').append(i).append(".ts\n");
        net.ok(BASE + q + "-" + i + ".ts", qualities[q], "video/mp2t");
      }
      net.ok(BASE + q + ".m3u8", p + "#EXT-X-ENDLIST\n");
    }
    net.ok(BASE + "master.m3u8", master.toString());
  }

  private List<Finding> check(int segments) throws Exception {
    List<Finding> all = new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(VariantMode.ALL, segments), null)
        .analyze(URI.create(BASE + "master.m3u8")).findings();
    List<Finding> f = all.stream().filter(x -> x.code().startsWith("CAPTIONS") || x.code().startsWith("IMSC")).toList();
    f.forEach(x -> assertTrue(CheckCatalog.get().find(x.code()).isPresent(), x.code()));
    return f;
  }

  private static void assertOnly(String code, Severity severity, String part, List<Finding> f) {
    assertEquals(List.of(code), Fixtures.codes(f), Fixtures.describe(f));
    assertEquals(severity, f.get(0).severity());
    assertTrue(f.get(0).message().contains(part), f.get(0).message());
    assertEquals(BASE + "master.m3u8", f.get(0).source());
  }

  // ---------------------------------------------------------------- closed captions

  @Test
  void captionsThatAreThere() throws Exception {
    stream(captions("CC1"), ",CLOSED-CAPTIONS=\"cc\"", CC1, CC1);
    assertEquals(List.of(), check(3));
    stream("", ",CLOSED-CAPTIONS=NONE", NONE, NONE);
    assertEquals(List.of(), check(3));
    stream("", "", EMPTY, EMPTY);
    assertEquals(List.of(), check(3), "many encoders send empty data");
  }

  @Test
  void lostCaptions() throws Exception {
    stream(captions("CC1"), ",CLOSED-CAPTIONS=\"cc\"", NONE, NONE);
    assertOnly("CAPTIONS_MISSING", Severity.WARNING, "promises closed captions (CC1 en), but there are none", check(3));
    assertOnly("CAPTIONS_MISSING", Severity.INFO, "--segments 5 --sample spread", check(2));
    assertEquals(List.of(), check(0), "nothing was looked at");
  }

  @Test
  void captionsWithoutText() throws Exception {
    stream(captions("CC1"), ",CLOSED-CAPTIONS=\"cc\"", EMPTY, EMPTY);
    assertOnly("CAPTIONS_EMPTY", Severity.INFO, "no text in any", check(3));
    assertEquals(List.of(), check(2), "perhaps nobody speaks");
  }

  @Test
  void captionsThatPlayersDontOffer() throws Exception {
    stream("", ",CLOSED-CAPTIONS=NONE", CC1);
    assertOnly("CAPTIONS_NOT_DECLARED", Severity.WARNING, "(CC1), but the playlist says CLOSED-CAPTIONS=NONE", check(1));
    stream("", "", CC1);
    assertOnly("CAPTIONS_NOT_DECLARED", Severity.WARNING, "INSTREAM-ID=\"CC1\"", check(1));
    stream(captions("CC1"), ",CLOSED-CAPTIONS=\"cc\"", CC3);
    assertOnly("CAPTIONS_NOT_DECLARED", Severity.WARNING, "(CC3) that the playlist doesn't declare, although it declares others", check(1));
  }

  /** Encoders put the same captions into both standards, and a playlist names one of them. */
  @ParameterizedTest
  @CsvSource({"SERVICE1, 1", "SERVICE2, 3", "SERVICE2, 2", "CC1, 1"})
  void theNameInTheOtherStandard(String declared, int channel) throws Exception {
    stream(captions(declared), ",CLOSED-CAPTIONS=\"cc\"", ts(false, picture(false, analogText(channel))));
    assertEquals(List.of(), check(3));
  }

  @Test
  void captionsInSomeQualities() throws Exception {
    stream(captions("CC1"), ",CLOSED-CAPTIONS=\"cc\"", CC1, NONE, CC1);
    assertOnly("CAPTIONS_NOT_IN_ALL_QUALITIES", Severity.WARNING, "missing in this quality: 640x361", check(1));
    stream("", "", NONE, EMPTY);
    assertOnly("CAPTIONS_NOT_IN_ALL_QUALITIES", Severity.WARNING, "640x360", check(1));
  }

  @Test
  void aSegmentThatCantBeLoadedSaysNothing() throws Exception {
    stream(captions("CC1"), ",CLOSED-CAPTIONS=\"cc\"", CC1, CC1);
    for (int i = 0; i < 4; i++) {
      net.status(BASE + "1-" + i + ".ts", 404);
    }
    assertEquals(List.of(), check(3));
  }

  // ---------------------------------------------------------------- IMSC

  private void subtitles(String video, String... documents) {
    codecs = video;
    stream("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,AUTOSELECT=YES,URI=\"subs.m3u8\"\n",
        ",SUBTITLES=\"subs\"", NONE, NONE);
    StringBuilder p = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n#EXT-X-MAP:URI=\"subs.mp4\"\n");
    for (int i = 0; i < documents.length; i++) {
      p.append("#EXTINF:6,\nsubs").append(i).append(".m4s\n");
      net.ok(BASE + "subs" + i + ".m4s", imsc(i * 6, 6, documents[i]), "video/mp4");
    }
    net.ok(BASE + "subs.mp4", imscInit(), "video/mp4").ok(BASE + "subs.m3u8", p + "#EXT-X-ENDLIST\n");
  }

  private static final String HELLO = ttml("", "<p>Hello</p>");
  private static final String SILENT = ttml("", "");

  @Test
  void imscThatCodecsDontName() throws Exception {
    subtitles("avc1.64001f", HELLO, HELLO);
    assertOnly("IMSC_CODECS_MISSING", Severity.WARNING, "CODECS doesn't say so in any variant. Add stpp.ttml.im1t", check(2));
  }

  @ParameterizedTest
  @ValueSource(strings = {"avc1.64001f,stpp.ttml.im1t", "stpp,avc1.64001f"})
  void imscThatCodecsName(String names) throws Exception {
    subtitles(names, HELLO, HELLO);
    assertEquals(List.of(), check(2));
  }

  /** nothing was said, because a program seldom starts with text and only the first segment is checked by default. */
  @Test
  void imscWithoutTextIsImscToo() throws Exception {
    subtitles("avc1.64001f", SILENT, SILENT);
    assertOnly("IMSC_CODECS_MISSING", Severity.WARNING, "any variant", check(2));
  }

  @Test
  void imscWithAnotherMistakeIsImscToo() throws Exception {
    subtitles("avc1.64001f", ttml("", "<p begin=\"500s\" end=\"501s\">Hello</p>"));
    assertEquals(List.of("IMSC_CODECS_MISSING", "IMSC_TIMES_OUTSIDE"), Fixtures.codes(check(1)).stream().sorted().toList());
  }
}
