package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.CaptionMedia.imsc;
import static ai.hlsanalyzer.testutil.CaptionMedia.imscInit;
import static ai.hlsanalyzer.testutil.CaptionMedia.ttml;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import ai.hlsanalyzer.probe.SubtitleText.Cue;
import ai.hlsanalyzer.testutil.CaptionMedia;
import ai.hlsanalyzer.testutil.CaptionMedia.Sample;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a viewer reads in a subtitle segment, and when. */
class SubtitleTextTest {

  private static final byte[] NOTHING = new byte[0];

  private static byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static SubtitleText webVtt(String file) {
    return SubtitleText.of(bytes(file), NOTHING);
  }

  /** The text of a cue with these lines. */
  private static List<String> shown(String lines) {
    return texts(webVtt("WEBVTT\n\n00:01.000 --> 00:02.000\n" + lines + "\n"));
  }

  private static List<String> texts(SubtitleText text) {
    return text.cues().stream().map(Cue::text).toList();
  }

  // ---------------------------------------------------------------- WebVTT

  @Nested
  class WebVttFiles {

    /** The times of video and audio, and where 0 of this file is in them. */
    @Test
    void timesOfTheMedia() {
      SubtitleText t = webVtt("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n\n00:01.000 --> 00:02.500\nOne\n\n01:00:03.000 --> 01:00:04.000\ntwo\n");
      assertEquals(new SubtitleText(10.0, List.of(new Cue(11, 12.5, "One"), new Cue(3613, 3614, "two")), null), t);
      assertEquals(1.5, t.cues().get(0).seconds());
      assertEquals(new SubtitleText(-3600.0, List.of(new Cue(5, 6, "One")), null), webVtt("WEBVTT\nX-TIMESTAMP-MAP=LOCAL:01:00:00.000,MPEGTS:0\n\n01:00:05.000 "
          + "--> 01:00:06.000\nOne\n"));
    }

    @Test
    void withoutAMapNobodyKnowsWhereZeroIs() {
      assertEquals(new SubtitleText(null, List.of(new Cue(1, 2, "One")), null), webVtt("WEBVTT\n\n00:01.000 --> 00:02.000\nOne\n"));
      assertNull(webVtt("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:-1,LOCAL:0\n\n00:01.000 --> 00:02.000\nOne\n").zero());
    }

    /** A segment without any text still says where its zero is. */
    @Test
    void anEmptySegment() {
      assertEquals(new SubtitleText(10.0, List.of(), null), webVtt("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n"));
      assertEquals(new SubtitleText(null, List.of(), null), webVtt("WEBVTT"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "00:01.000 --> 00:02.000\nOne\n", "1\n00:00:01,000 --> 00:00:02,000\nOne\n", "<html>404</html>",
        "WEBVTTx\n\n00:01.000 --> 00:02.000\nOne\n", "\u0000\u0001\u0002"})
    void whatIsNoWebVttHasNoText(String file) {
      assertEquals(new SubtitleText(null, List.of(), file.isEmpty() ? null : SubtitleText.SOMETHING_ELSE), webVtt(file));
    }

    /** The header can be in the file of EXT-X-MAP. */
    @Test
    void headerInTheInitSection() {
      byte[] init = bytes("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n\n");
      assertEquals(new SubtitleText(10.0, List.of(new Cue(11, 12, "One")), null), SubtitleText.of(bytes("00:01.000 --> 00:02.000\nOne\n"), init));
      assertEquals(new SubtitleText(null, List.of(new Cue(1, 2, "One")), null), SubtitleText.of(bytes("WEBVTT\n\n00:01.000 --> 00:02.000\nOne\n"), init),
          "a header of its own wins");
    }

    @Test
    void lineEndingsAndByteOrderMark() {
      String file = "\uFEFFWEBVTT\n\n00:01.000 --> 00:02.000\nOne\ntwo\n\n00:03.000 --> 00:04.000\nthree";
      for (String end : List.of("\n", "\r\n", "\r")) {
        assertEquals(List.of("One\ntwo", "three"), texts(webVtt(file.replace("\n", end))));
      }
    }

    /** Names, notes, colors and the place on the screen aren't text. */
    @Test
    void whatBelongsToTheFormat() {
      assertEquals(List.of("One", "two"), texts(webVtt("WEBVTT - A film\nKind: captions\nLanguage: en\n\nSTYLE\n::cue {\n  color: "
          + "red;\n}\n\nREGION\nid:top\nwidth:40%\n\nNOTE who said this?\n00:05\n\nintro\n00:01.000 --> 00:02.000 align:start position:10%,line-left "
          + "line:0 region:top\nOne\n\nNOTE\nend of the scene\n\n2\n00:03.000 --> 00:04.000\ntwo\n\nNOTE bye\n")));
    }

    /** One that players drop, and one without an empty line before it. */
    @Test
    void otherCues() {
      assertEquals(List.of("three", "four"), texts(webVtt("WEBVTT\n\n00:02.000 --> 00:01.000\nends before it begins\n\n00:02.000 --> 00:02.000\nno "
          + "time\n\n00:00:01,000 --> 00:00:02,000\ncommas\n\n00:03.000 --> 00:04.000\nthree\n00:04.000 --> 00:05.000\nfour\n")));
      assertEquals(List.of(), shown(""));
      assertEquals(List.of(), shown("<i></i>"));
      assertEquals(List.of(), shown("&nbsp;"));
    }

    /** Tags that a player knows, and those that it leaves out. */
    @ParameterizedTest
    @ValueSource(strings = {"<i>Come in</i>", "<b><u>Come</u> in</b>", "<c.yellow.bg_black>Come in</c>", "<v Mary Smith>Come in</v>", "<v.loud Mary>Come in",
        "<lang en-GB>Come in</lang>", "Come <00:00:01.500>in", "<00:00:01.000><c>Come</c><00:00:01.500><c> in</c>", "<font color=\"#ffff00\">Come in</font>",
        "<>Come in</>", "  Come in  ", "Come&nbsp;in",
        "&lrm;Come in&rlm;"})
    void withoutFormatting(String line) {
      assertEquals(List.of("Come in"), shown(line));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"I <3 you|I <3 you", "1 < 2 and 3 > 2|1 < 2 and 3 > 2", "Tom &amp; Jerry|Tom & Jerry", "R&D|R&D", "&lt;i&gt;|<i>",
        "&amp;lt;|&lt;", "- Yes. - No.|- Yes. - No.", "{smiles}|{smiles}", "a -> b|a -> b"})
    void charactersThatStay(String line, String text) {
      assertEquals(List.of(text), shown(line));
    }

    /** A player knows all of those that HTML has (6.4, "HTML character reference in data state"). */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {"Don&#39;t go|Don't go", "Don&#x27;t go|Don't go", "&quot;Stay&quot;|\"Stay\"",
        "Don&apos;t go|Don't go", "caf&eacute;|caf\u00E9", "caf&#233;|caf\u00E9"})
    void otherCharacterReferences(String line, String text) {
      assertEquals(List.of(text), shown(line));
    }

    @Test
    void twoSpeakersAndTwoLines() {
      assertEquals(List.of("- Where are you?\n- Here."), shown("<v Mary>- Where are you?</v>\n<v John>- Here.</v>"));
    }

    /** What can't be read in UTF-8 is there as U+FFFD, as in a player. */
    @Test
    void brokenUtf8() {
      byte[] file = bytes("WEBVTT\n\n00:01.000 --> 00:02.000\ncaf\u00E9\n");
      assertEquals(List.of("caf\uFFFD"), texts(SubtitleText.of(new String(file, StandardCharsets.UTF_8).getBytes(StandardCharsets.ISO_8859_1), NOTHING)));
    }
  }

  // ---------------------------------------------------------------- IMSC

  @Nested
  class ImscSegments {

    private List<Cue> cues(String body) {
      return SubtitleText.of(imsc(100, 6, ttml("", body)), imscInit()).cues();
    }

    private String text(String content) {
      return cues("<p begin=\"101s\" end=\"103s\">" + content + "</p>").get(0).text();
    }

    /** Times are those of the media, and a text ends with its segment at the latest. */
    @Test
    void timesOfTheMedia() {
      assertEquals(List.of(new Cue(101, 103, "One"), new Cue(105, 106, "two")),
          cues("<p begin=\"101s\" end=\"103s\">One</p><p begin=\"105s\" end=\"108s\">two</p><p begin=\"110s\" end=\"112s\">not here</p>"));
      assertEquals(List.of(new Cue(100, 106, "all the time")), cues("<p>all the time</p>"));
      assertEquals(0.0, SubtitleText.of(imsc(100, 6, ttml("", "")), imscInit()).zero());
    }

    @Test
    void severalDocuments() {
      long t = CaptionMedia.TIMESCALE;
      byte[] one = bytes(ttml("", "<p begin=\"0s\" end=\"2s\">One</p>"));
      byte[] two = bytes(ttml("", "<p begin=\"2s\" end=\"4s\">two</p>"));
      byte[] segment = CaptionMedia.segment(new Sample[] {new Sample(0, 0, 2 * t, one), new Sample(2 * t, 2 * t, t, bytes("<tt")), new Sample(3 * t, 3 * t, t,
          two)});
      assertEquals(List.of(new Cue(0, 2, "One"), new Cue(3, 4, "two")), SubtitleText.of(segment, imscInit()).cues(), "without the one that nobody can read");
    }

    @Test
    void linesAndWhiteSpace() {
      assertEquals("One\ntwo", text("One<br/>two"));
      assertEquals("One two\nthree", text("\n      One\n      two <br/>\n      three\n    "));
      assertEquals("Tom & Jerry <3", text("Tom &amp; Jerry &lt;3"));
      assertEquals("One two", text("<![CDATA[One two]]>"));
    }

    @Test
    void stylesInsideOfALine() {
      assertEquals("Good old friend", text("<span style=\"s1\">Good <span>old</span> friend</span>"));
      assertEquals("Good morning", text("<span style=\"s1\">Good </span><span style=\"s1\">morning</span>"));
      assertEquals("- Yes?\n- No.", text("<span style=\"s1\">- Yes?</span><br/><span style=\"s1\">- No.</span>"));
    }

    /** Each speaker has a color, and the space is between the two elements. */
    @ParameterizedTest
    @ValueSource(strings = {"<span style=\"s1\">Good</span> <span style=\"s1\">morning</span>",
        "\n  <span style=\"s1\">Good</span>\n  <span style=\"s1\">morning</span>\n"})
    void aSpaceBetweenTwoSpans(String content) {
      assertEquals("Good morning", text(content));
    }

    @Test
    void nothingToRead() {
      assertEquals(List.of(), cues(""));
      assertEquals(List.of(), cues("<p begin=\"101s\" end=\"103s\"> <br/> </p>"));
      assertEquals(List.of(), SubtitleText.of(NOTHING, imscInit()).cues());
      assertEquals(List.of(), SubtitleText.of(bytes("no segment at all"), imscInit()).cues());
    }
  }
}
