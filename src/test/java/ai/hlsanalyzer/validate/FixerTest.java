package ai.hlsanalyzer.validate;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.validate.Fixer.Change;
import ai.hlsanalyzer.validate.Fixer.Result;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link Fixer}: what it corrects, what it leaves to people, and what it promises about every playlist. */
class FixerTest {

  /** A playlist with one kind of mistake, and the same playlist without it. */
  private record Case(String code, String before, String after) {
    @Override
    public String toString() {
      return code;
    }
  }

  // ------------------------------------------------------------------ playlists

  /** A playlist on demand without mistakes, with {@code extra} lines before its segment. */
  private static String vod(String... extra) {
    return playlist(List.of("#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-TARGETDURATION:6"), extra,
        List.of("#EXTINF:6.0,", "a.ts", "#EXT-X-ENDLIST"));
  }

  /** A master playlist without mistakes, with {@code extra} lines before its variant. */
  private static String master(String... extra) {
    return playlist(List.of("#EXTM3U", "#EXT-X-VERSION:7"), extra,
        List.of("#EXT-X-STREAM-INF:BANDWIDTH=1000,CODECS=\"mp4a.40.2\"", "v.m3u8"));
  }

  private static String playlist(List<String> head, String[] extra, List<String> tail) {
    List<String> all = new ArrayList<>(head);
    all.addAll(List.of(extra));
    all.addAll(tail);
    return lines(all.toArray(String[]::new));
  }

  private static Result fix(String text) {
    return Fixer.fix(text, Fixtures.BASE);
  }

  private static Playlist parse(String text) {
    return PlaylistParser.parse(text, Fixtures.BASE);
  }

  /** How often each error and warning occurs. */
  private static Map<String, Integer> problems(String text) {
    Map<String, Integer> out = new TreeMap<>();
    for (Finding f : PlaylistValidator.validate(parse(text))) {
      if (f.severity() != Severity.INFO) {
        out.merge(f.code(), 1, Integer::sum);
      }
    }
    return out;
  }

  // ------------------------------------------------------------------ what it promises

  /** The text of each line, without the line ends. */
  private static List<String> content(String text) {
    List<String> out = new ArrayList<>(Arrays.asList(text.split("\r?\n", -1)));
    if (out.get(out.size() - 1).isEmpty()) {
      out.remove(out.size() - 1);
    }
    return out;
  }

  /**
   * The corrected lines, put together from the original and the list of changes. It only comes out right when every line and
   * new line number is right, and when every line that isn't in the list is in the result as it was, in the same order.
   */
  private static List<String> rebuild(String original, List<Change> changes) {
    List<String> before = content(original);
    List<String> untouched = new ArrayList<>();
    Map<Integer, Change> byLine = new TreeMap<>();
    for (Change c : changes) {
      assertTrue(c.line() != null || c.newLine() != null, c.toString());
      assertEquals(c.line() == null, c.before() == null, c.toString());
      assertEquals(c.newLine() == null, c.after() == null, c.toString());
      assertFalse(c.codes().isEmpty(), c.toString());
      if (c.line() != null) {
        assertEquals(before.get(c.line() - 1), c.before(), "line " + c.line());
        assertEquals(null, byLine.put(c.line(), c), "line " + c.line() + " is listed twice");
      }
    }
    for (int i = 0; i < before.size(); i++) {
      if (!byLine.containsKey(i + 1)) {
        untouched.add(before.get(i));
      }
    }
    Map<Integer, String> placed = new TreeMap<>();
    changes.stream().filter(c -> c.newLine() != null)
        .forEach(c -> assertEquals(null, placed.put(c.newLine(), c.after()), "new line " + c.newLine() + " is listed twice"));
    List<String> out = new ArrayList<>();
    int next = 0;
    for (int number = 1; number <= untouched.size() + placed.size(); number++) {
      String text = placed.containsKey(number) ? placed.get(number) : next < untouched.size() ? untouched.get(next++) : null;
      assertNotNull(text, "no line " + number + " in " + changes);
      out.add(text);
    }
    return out;
  }

  private static List<String> durations(String text) {
    return parse(text).segments().stream().map(MediaSegment::durationText).toList();
  }

  /** The promises that don't depend on what was wrong. */
  private static void assertOnlyWhatIsListedChanged(String original, Result r) {
    if (r.changes().isEmpty()) {
      assertEquals(original, r.text());
    }
    assertEquals(content(r.text()), rebuild(original, r.changes()), original);
    assertEquals(durations(original), durations(r.text()), "segments and their EXTINF: " + original);
    for (Change c : r.changes()) {
      assertTrue(Fixer.CODES.containsAll(c.codes()), c.toString());
    }
    Result again = fix(r.text());
    assertEquals(List.of(), again.changes(), "a second time, after " + original);
    assertEquals(r.text(), again.text());
  }

  private static void assertNothingNewIsWrong(String original, Result r) {
    Map<String, Integer> before = problems(original);
    problems(r.text()).forEach((code, n) -> assertTrue(n <= before.getOrDefault(code, 0),
        code + " occurs " + n + " time(s) now, after " + before.getOrDefault(code, 0) + " in\n" + original + "\ncorrected to\n"
            + r.text()));
  }

  private static void assertUnchanged(String text) {
    Result r = fix(text);
    assertEquals(List.of(), r.changes());
    assertEquals(text, r.text());
  }

  // ------------------------------------------------------------------ one mistake each

  private static Case inVod(String code, String before, String after) {
    return new Case(code, vod(before), vod(after));
  }

  private static Case inMaster(String code, String before, String after) {
    return new Case(code, master(before), master(after));
  }

  static List<Case> corrections() {
    String control = "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3";
    String partInf = "#EXT-X-PART-INF:PART-TARGET=1";
    return List.of(
        new Case("BOM", "\uFEFF" + vod(), vod()),
        new Case("WHITESPACE", vod(" #EXTINF:6.0, ", "  b.ts  "), vod("#EXTINF:6.0,", "b.ts")),
        new Case("MISSING_EXTM3U", vod().substring("#EXTM3U\n".length()), vod()),
        new Case("MISSING_EXTM3U", "\n\n" + vod(), vod()),
        new Case("MISSING_EXTM3U", "# a remark\n" + vod(), vod().replace("#EXTM3U\n", "#EXTM3U\n# a remark\n")),

        new Case("VERSION_DUPLICATE", vod("#EXT-X-VERSION:4"), vod()),
        new Case("VERSION_DUPLICATE", vod("#EXT-X-VERSION:8"),
            vod("#EXT-X-VERSION:8").replace("#EXT-X-VERSION:7\n", "")),
        new Case("TARGETDURATION_DUPLICATE", vod("#EXT-X-TARGETDURATION:6"), vod()),
        new Case("PLAYLIST_TYPE_DUPLICATE", vod("#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-PLAYLIST-TYPE:VOD"),
            vod("#EXT-X-PLAYLIST-TYPE:VOD")),
        new Case("MEDIA_SEQUENCE_DUPLICATE", vod("#EXT-X-MEDIA-SEQUENCE:5", "#EXT-X-MEDIA-SEQUENCE:5", "#EXT-X-MEDIA-SEQUENCE:5"),
            vod("#EXT-X-MEDIA-SEQUENCE:5")),
        new Case("DISCONTINUITY_SEQUENCE_DUPLICATE", vod("#EXT-X-DISCONTINUITY-SEQUENCE:1", "#EXT-X-DISCONTINUITY-SEQUENCE:1"),
            vod("#EXT-X-DISCONTINUITY-SEQUENCE:1")),
        new Case("LL_PART_INF_DUPLICATE", vod(control, partInf, partInf), vod(control, partInf)),
        new Case("LL_SERVER_CONTROL_DUPLICATE", vod(control, partInf, control), vod(control, partInf)),
        new Case("ENDLIST_DUPLICATE", vod() + "#EXT-X-ENDLIST\n", vod()),
        new Case("MEDIA_SEQUENCE_AFTER_SEGMENT", vod() + "#EXT-X-MEDIA-SEQUENCE:5\n",
            vod().replace("#EXT-X-VERSION:7\n", "#EXT-X-VERSION:7\n#EXT-X-MEDIA-SEQUENCE:5\n")),
        new Case("DISCONTINUITY_SEQUENCE_MISPLACED", vod("#EXT-X-DISCONTINUITY", "#EXT-X-DISCONTINUITY-SEQUENCE:2"),
            vod("#EXT-X-DISCONTINUITY").replace("#EXT-X-VERSION:7\n", "#EXT-X-VERSION:7\n#EXT-X-DISCONTINUITY-SEQUENCE:2\n")),

        inVod("ATTRIBUTE_NOT_QUOTED", "#EXT-X-KEY:METHOD=AES-128,URI=k.bin", "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\""),
        inVod("ATTRIBUTE_NOT_QUOTED", "#EXT-X-MAP:URI=i.mp4,BYTERANGE=10@0", "#EXT-X-MAP:URI=\"i.mp4\",BYTERANGE=\"10@0\""),
        inMaster("ATTRIBUTE_NOT_QUOTED", "#EXT-X-SESSION-DATA:DATA-ID=com.example.title,VALUE=News",
            "#EXT-X-SESSION-DATA:DATA-ID=\"com.example.title\",VALUE=\"News\""),
        inVod("ATTRIBUTE_QUOTED", "#EXT-X-KEY:METHOD=\"AES-128\",URI=\"k.bin\"", "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\""),
        inMaster("ATTRIBUTE_QUOTED", "#EXT-X-MEDIA:TYPE=\"AUDIO\",GROUP-ID=\"a\",NAME=\"A, B\",DEFAULT=\"YES\"",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"A, B\",DEFAULT=YES"),

        inMaster("MEDIA_INVALID_TYPE", "#EXT-X-MEDIA:TYPE=audio,GROUP-ID=\"a\",NAME=\"x\"",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\""),
        inMaster("MEDIA_INVALID_DEFAULT", "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",DEFAULT=Yes",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",DEFAULT=YES"),
        inMaster("MEDIA_INVALID_AUTOSELECT", "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",AUTOSELECT=no",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",AUTOSELECT=NO"),
        inMaster("MEDIA_INVALID_FORCED", "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"x\",FORCED=yes,URI=\"s.m3u8\"",
            "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"x\",FORCED=YES,URI=\"s.m3u8\""),
        inMaster("MEDIA_DEFAULT_WITHOUT_AUTOSELECT",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",DEFAULT=YES,AUTOSELECT=NO",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",DEFAULT=YES,AUTOSELECT=YES"),
        inMaster("MEDIA_CLOSED_CAPTIONS_WITH_URI",
            "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"x\",URI=\"c.m3u8\",INSTREAM-ID=\"CC1\"",
            "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"x\",INSTREAM-ID=\"CC1\""),
        inVod("KEY_INVALID_METHOD", "#EXT-X-KEY:METHOD=Sample-Aes,URI=\"k.bin\"", "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k.bin\""),
        inVod("KEY_NONE_WITH_ATTRIBUTES", "#EXT-X-KEY:METHOD=NONE,URI=\"k.bin\",KEYFORMAT=\"identity\"", "#EXT-X-KEY:METHOD=NONE"),
        inVod("START_INVALID_PRECISE", "#EXT-X-START:TIME-OFFSET=-2.5,PRECISE=yes", "#EXT-X-START:TIME-OFFSET=-2.5,PRECISE=YES"),
        inMaster("START_INVALID_PRECISE", "#EXT-X-START:TIME-OFFSET=2,PRECISE=No", "#EXT-X-START:TIME-OFFSET=2,PRECISE=NO"),
        inVod("PLAYLIST_TYPE_INVALID", "#EXT-X-PLAYLIST-TYPE:vod", "#EXT-X-PLAYLIST-TYPE:VOD"),
        inVod("PLAYLIST_TYPE_INVALID", "#EXT-X-PLAYLIST-TYPE: Event", "#EXT-X-PLAYLIST-TYPE:EVENT"),
        new Case("INVALID_URI", vod("#EXTINF:6.0,", "my video.ts"), vod("#EXTINF:6.0,", "my%20video.ts")),

        new Case("TARGETDURATION_INVALID", vod().replace("DURATION:6", "DURATION:6.0"), vod()),
        new Case("TARGETDURATION_INVALID", vod().replace("DURATION:6", "DURATION:six"), vod()),
        new Case("TARGETDURATION_MISSING", vod().replace("#EXT-X-TARGETDURATION:6\n", ""), vod()),
        new Case("EXTINF_EXCEEDS_TARGET", vod("#EXTINF:8.5,", "b.ts"),
            vod("#EXTINF:8.5,", "b.ts").replace("DURATION:6", "DURATION:9")),
        new Case("VERSION_INVALID", vod().replace("VERSION:7", "VERSION:three"), vod().replace("VERSION:7", "VERSION:3")),
        new Case("VERSION_TOO_LOW", vod("#EXT-X-MAP:URI=\"i.mp4\"").replace("VERSION:7", "VERSION:3"),
            vod("#EXT-X-MAP:URI=\"i.mp4\"").replace("VERSION:7", "VERSION:6")),
        new Case("VERSION_TOO_LOW", vod().replace("#EXT-X-VERSION:7\n", ""), vod().replace("VERSION:7", "VERSION:3")),
        new Case("PROGRAM_ID_REMOVED", master().replace("INF:", "INF:PROGRAM-ID=1,"), master()),
        new Case("DEPRECATED_TAG", vod("#EXT-X-ALLOW-CACHE:YES"), vod()),
        new Case("VOD_WITHOUT_ENDLIST", vod("#EXT-X-PLAYLIST-TYPE:VOD").replace("#EXT-X-ENDLIST\n", ""),
            vod("#EXT-X-PLAYLIST-TYPE:VOD")));
  }

  @ParameterizedTest
  @MethodSource("corrections")
  void correctsTheMistake(Case c) {
    assertTrue(problems(c.before()).containsKey(c.code()), "not wrong in the first place: " + problems(c.before()));
    Result r = fix(c.before());
    assertEquals(c.after(), r.text());
    assertFalse(problems(r.text()).containsKey(c.code()));
    assertEquals(Set.of(c.code()), r.changes().stream().flatMap(x -> x.codes().stream()).collect(Collectors.toSet()));
    assertOnlyWhatIsListedChanged(c.before(), r);
    assertNothingNewIsWrong(c.before(), r);
  }

  @Test
  void everyCodeHasACorrection() {
    assertEquals(new TreeSet<>(Fixer.CODES), corrections().stream().map(Case::code).collect(Collectors.toCollection(TreeSet::new)));
  }

  @ParameterizedTest
  @MethodSource("corrections")
  void aCorrectPlaylistStaysAsItIs(Case c) {
    assertUnchanged(c.after());
  }

  /** One correction can make the next one possible. */
  @Nested
  class SeveralAtOnce {

    @Test
    void oneLineWithSeveralMistakes() {
      Result r = fix(vod(" #EXT-X-KEY:METHOD=\"none\",URI=my key.bin"));
      assertEquals(vod("#EXT-X-KEY:METHOD=NONE"), r.text());
      assertEquals(1, r.changes().size());
      Change c = r.changes().get(0);
      assertEquals(List.of("WHITESPACE", "ATTRIBUTE_NOT_QUOTED", "ATTRIBUTE_QUOTED", "KEY_INVALID_METHOD", "KEY_NONE_WITH_ATTRIBUTES"),
          c.codes());
      assertEquals(4, c.line());
      assertEquals(4, c.newLine());
    }

    @Test
    void aTypeInLowerCaseAndAMissingEnd() {
      String text = lines("#EXTM3U", "#EXT-X-TARGETDURATION:5", "#EXT-X-PLAYLIST-TYPE:vod", "#EXTINF:6,", "a.ts");
      assertEquals(lines("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-PLAYLIST-TYPE:VOD", "#EXTINF:6,", "a.ts", "#EXT-X-ENDLIST"),
          fix(text).text());
    }

    @Test
    void aHigherVersionDropsWhatItRemoved() {
      Result r = fix(lines("#EXTM3U", "#EXT-X-VERSION:3",
          "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"x\",INSTREAM-ID=\"SERVICE1\"", "#EXT-X-ALLOW-CACHE:NO",
          "#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=1000,CODECS=\"mp4a.40.2\",CLOSED-CAPTIONS=\"cc\"", "v.m3u8"));
      assertEquals(lines("#EXTM3U", "#EXT-X-VERSION:7",
          "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"x\",INSTREAM-ID=\"SERVICE1\"",
          "#EXT-X-STREAM-INF:BANDWIDTH=1000,CODECS=\"mp4a.40.2\",CLOSED-CAPTIONS=\"cc\"", "v.m3u8"), r.text());
      assertEquals(Map.of(), problems(r.text()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"playlists/media-broken.m3u8", "playlists/master-broken.m3u8", "playlists/pdt-drift.m3u8",
        "llhls/broken-llhls.m3u8", "llhls/parts-without-info.m3u8", "llhls/valid-llhls.m3u8", "llhls/delta-update.m3u8",
        "media/valid-media.m3u8", "media/valid-master.m3u8"})
    void thePromisesHoldForTheFixtures(String resource) {
      String text = Fixtures.text(resource);
      Result r = fix(text);
      assertOnlyWhatIsListedChanged(text, r);
      assertNothingNewIsWrong(text, r);
      if (resource.contains("valid")) {
        assertEquals(List.of(), r.changes());
      }
    }
  }

  // ------------------------------------------------------------------ URIs

  @Nested
  class UriEncoding {

    private String encoded(String uri) {
      List<String> all = content(fix(lines("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", uri, "#EXT-X-ENDLIST")).text());
      assertEquals(5, all.size());
      return all.get(3);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '>', value = {
        "a b c.ts > a%20b%20c.ts", "100%.ts > 100%25.ts", "50%zz.ts > 50%25zz.ts", "a%20b c.ts > a%20b%20c.ts",
        "dir\\sub\\a.ts > dir/sub/a.ts", "a[1].ts > a%5B1%5D.ts", "a^b`c{d|e}.ts > a%5Eb%60c%7Bd%7Ce%7D.ts",
        "a.ts?name=x y&t=1#p > a.ts?name=x%20y&t=1#p", "https://example.com/a b.ts > https://example.com/a%20b.ts",
        "http://[2001:db8::1]/a b.ts > http://[2001:db8::1]/a%20b.ts", "vidéo 1.ts > vidéo%201.ts"})
    void encodesOnlyWhatIsNotAllowed(String uri, String expected) {
      assertEquals(expected, encoded(uri));
    }

    @Test
    void quotesAndAngleBrackets() {
      assertEquals("%22a%22%3Cb%3E.ts", encoded("\"a\"<b>.ts"));
    }

    /** A URI that still isn't valid after that stays as it is. */
    @ParameterizedTest
    @ValueSource(strings = {"news 12:30.ts", "a\u00a0b.ts", "http://[2001:db8::zz]/a b.ts"})
    void givesUpWhenEncodingIsNotEnough(String uri) {
      assertEquals(uri, encoded(uri));
    }

    /** The tab isn't part of the URI: players and the parser ignore it. */
    @ParameterizedTest
    @ValueSource(strings = {"\tmy video.ts", "my video.ts\t", "\t my video.ts"})
    void aTabAroundAUriDoesNotBecomePartOfIt(String uri) {
      assertEquals("my%20video.ts", encoded(uri).strip());
    }

    /** Only in a path is a backslash a slash from Windows. In a query, it is a character of a value. */
    @Test
    void aBackslashInAQueryKeepsItsMeaning() {
      String uri = encoded("a.ts?name=x\\y");
      assertTrue(uri.equals("a.ts?name=x%5Cy") || uri.equals("a.ts?name=x\\y"), uri);
    }

    /** No player can open a file on somebody else's disk or find such a host, so a "valid" URI would only hide the mistake. */
    @ParameterizedTest
    @ValueSource(strings = {"C:\\video\\a.ts", "http://exa mple.com/a.ts"})
    void whatCannotWorkStaysWrong(String uri) {
      assertEquals(uri, encoded(uri));
    }

    @Test
    void attributesOfEveryTagWithAUri() {
      String parts = "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3\n#EXT-X-PART-INF:PART-TARGET=1";
      for (String tag : List.of("#EXT-X-MAP:URI=\"%s\"", "#EXT-X-PART:DURATION=1,URI=\"%s\"",
          "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"%s\"", "#EXT-X-RENDITION-REPORT:URI=\"%s\",LAST-MSN=1")) {
        assertEquals(vod(parts, tag.formatted("my%20file")), fix(vod(parts, tag.formatted("my file"))).text());
      }
      for (String tag : List.of("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x y\",URI=\"%s\"",
          "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,URI=\"%s\"")) {
        assertEquals(master(tag.formatted("my%20file")), fix(master(tag.formatted("my file"))).text());
      }
    }
  }

  // ------------------------------------------------------------------ what takes a decision

  @Nested
  class LeavesAlone {

    private String live(String... head) {
      return playlist(List.of(head), new String[0], List.of("#EXTINF:6,", "a.ts", "#EXTINF:8,", "b.ts", "#EXTINF:6,", "c.ts",
          "#EXTINF:6,", "d.ts"));
    }

    @Test
    void theTargetDurationOfALivePlaylist() {
      assertUnchanged(live("#EXTM3U", "#EXT-X-TARGETDURATION:6"));
      assertUnchanged(live("#EXTM3U"));
      assertUnchanged(live("#EXTM3U", "#EXT-X-TARGETDURATION:six"));
      assertUnchanged(live("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-PLAYLIST-TYPE:EVENT"));
    }

    /** 8.0 is written wrong, but players take it for 8, and that doesn't change. */
    @Test
    void theValueOfALiveTargetDurationThatIsWrittenWrong() {
      assertEquals(live("#EXTM3U", "#EXT-X-TARGETDURATION:8"), fix(live("#EXTM3U", "#EXT-X-TARGETDURATION:8.0")).text());
      assertUnchanged(live("#EXTM3U", "#EXT-X-TARGETDURATION:7.5"));
    }

    /** With a segment far above the target duration, the EXTINF may be what is wrong. */
    @Test
    void aTargetDurationThatIsMoreThanTwiceTooLow() {
      assertUnchanged(vod("#EXTINF:13,", "b.ts"));
      assertUnchanged(vod("#EXTINF:12.5,", "b.ts"));
      assertEquals(vod("#EXTINF:12.4,", "b.ts").replace("DURATION:6", "DURATION:12"), fix(vod("#EXTINF:12.4,", "b.ts")).text());
    }

    @Test
    void aTargetDurationWhenADurationIsUnknown() {
      for (String broken : List.of("#EXTINF:abc,\nb.ts", "b.ts", "#EXTINF:-1,\nb.ts")) {
        assertUnchanged(vod("#EXTINF:8,", "c.ts", broken));
        assertUnchanged(vod(broken).replace("#EXT-X-TARGETDURATION:6\n", ""));
      }
      assertUnchanged(lines("#EXTM3U", "#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-ENDLIST"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-MEDIA-SEQUENCE:1\n#EXT-X-MEDIA-SEQUENCE:2", "#EXT-X-TARGETDURATION:7",
        "#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-PLAYLIST-TYPE:EVENT", "#EXT-X-DISCONTINUITY-SEQUENCE:1\n#EXT-X-DISCONTINUITY-SEQUENCE:2",
        "#EXT-X-SERVER-CONTROL:HOLD-BACK=18\n#EXT-X-SERVER-CONTROL:HOLD-BACK=20",
        "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=6\n#EXT-X-PART-INF:PART-TARGET=1\n#EXT-X-PART-INF:PART-TARGET=2"})
    void repeatedTagsWithDifferentValues(String tags) {
      assertTrue(problems(vod(tags)).keySet().stream().anyMatch(c -> c.endsWith("_DUPLICATE")), problems(vod(tags)).toString());
      assertUnchanged(vod(tags));
    }

    /** It was probably cut off there, so an ENDLIST would pass a broken playlist off as complete. */
    @Test
    void aPlaylistOnDemandThatWasCutOff() {
      assertUnchanged(lines("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-PLAYLIST-TYPE:VOD", "#EXTINF:6,", "a.ts", "#EXTINF:6,"));
      assertUnchanged("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:6,\na.ts\n#EXTINF:6,");
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-KEY:METHOD=aes-128,URI=\"{$host}/k.bin\"", "#EXT-X-MAP:URI={$host}/i.mp4",
        "#EXT-X-MAP:URI=\"{$host}/my init.mp4\"", "#EXTINF:6,\n{$host}/my video.ts", "#EXTINF:6,\n{$other}/my video.ts",
        "#EXT-X-KEY:METHOD=NONE,URI=\"{$other}\""})
    void attributesAndUrisWithVariables(String text) {
      String all = vod("#EXT-X-DEFINE:NAME=\"host\",VALUE=\"https://example.com\"", text).replace("VERSION:7", "VERSION:8");
      assertFalse(problems(all).isEmpty(), "it should have a mistake");
      assertUnchanged(all);
    }

    /** The value comes from elsewhere, so a number in its place would be wrong the next time. */
    @ParameterizedTest
    @CsvSource({"#EXT-X-TARGETDURATION:, 4, EXTINF_EXCEEDS_TARGET", "#EXT-X-VERSION:, 2, VERSION_TOO_LOW",
        "#EXT-X-PLAYLIST-TYPE:, vod, PLAYLIST_TYPE_INVALID"})
    void otherTagsWithVariables(String tag, String value, String code) {
      List<String> all = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-DEFINE:NAME=\"v\",VALUE=\"" + value + "\"", tag + "{$v}"));
      for (String other : List.of("#EXT-X-VERSION:8", "#EXT-X-TARGETDURATION:6")) {
        if (!other.startsWith(tag)) {
          all.add(other);
        }
      }
      all.addAll(List.of("#EXTINF:5.5,", "a.ts", "#EXT-X-ENDLIST"));
      String text = lines(all.toArray(String[]::new));
      assertTrue(problems(text).containsKey(code), problems(text).toString());
      assertUnchanged(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-MEDIA:TYPE=audio,GROUP-ID=\"a\",NAME=\"x", "#EXT-X-MEDIA:TYPE=audio,GROUP-ID=\"a\",NAME=\"x\"y",
        "#EXT-X-MEDIA:TYPE=audio,TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\"", "#EXT-X-MEDIA:TYPE=audio,GROUP-ID=a,NAME=x,FOO",
        "#EXT-X-MEDIA:type=AUDIO,GROUP-ID=a,NAME=x", "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,CODECS=avc1.4d401f,mp4a.40.2,URI=\"i.m3u8\""})
    void malformedAttributeLists(String tag) {
      assertTrue(problems(master(tag)).containsKey("ATTRIBUTE_LIST_MALFORMED"), problems(master(tag)).toString());
      assertUnchanged(master(tag));
    }

    @Test
    void valuesThatAreNotJustInTheWrongCase() {
      assertUnchanged(master("#EXT-X-MEDIA:TYPE=SOUND,GROUP-ID=\"a\",NAME=\"x\",DEFAULT=true,AUTOSELECT=1"));
      assertUnchanged(vod("#EXT-X-KEY:METHOD=AES128,URI=\"k.bin\"", "#EXT-X-PLAYLIST-TYPE:LIVE"));
      assertUnchanged(vod("#EXT-X-START:TIME-OFFSET=1,PRECISE=maybe"));
    }

    @Test
    void whatTakesADecision() {
      assertUnchanged(master("#EXT-X-STREAM-INF:CODECS=\"mp4a.40.2\"", "v2.m3u8"));
      assertUnchanged(vod("#EXT-X-KEY:METHOD=AES-128"));
      assertUnchanged(vod("b.ts"));
      assertUnchanged(vod("#EXT-X-ALLOW-CACHE:YES").replace("VERSION:7", "VERSION:6"));
    }

    /** In upper case, these would break another rule. */
    @Test
    void aCorrectionThatBringsANewProblem() {
      assertUnchanged(master("#EXT-X-MEDIA:TYPE=subtitles,GROUP-ID=\"s\",NAME=\"x\""));
      assertUnchanged(master("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",DEFAULT=YES",
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"y\",DEFAULT=yes"));
      assertUnchanged(vod("#EXT-X-KEY:METHOD=sample-aes-ctr,URI=\"k.bin\",IV=0x00000000000000000000000000000001"));
    }

    /** {@code none} is NONE in lower case. As a quoted string, it would be the name of a group that doesn't exist. */
    @Test
    void closedCaptionsNoneIsNotAGroup() {
      String text = fix(master().replace("\"mp4a.40.2\"", "\"mp4a.40.2\",CLOSED-CAPTIONS=none")).text();
      assertFalse(text.contains("CLOSED-CAPTIONS=\"none\""), text);
    }

    /** EXT-X-DEFINE needs version 8, so version 3 would turn a mistake in writing into a wrong version. */
    @ParameterizedTest
    @ValueSource(strings = {" 8", "8.0"})
    void aVersionThatIsWrittenWrongDoesNotBecomeLower(String version) {
      String text = fix(vod("#EXT-X-DEFINE:NAME=\"d\",VALUE=\"x\"", "#EXTINF:6.0,", "{$d}/b.ts").replace("VERSION:7", "VERSION:" + version))
          .text();
      String line = content(text).get(1);
      assertTrue(line.equals("#EXT-X-VERSION:8") || line.equals("#EXT-X-VERSION:" + version), line);
    }
  }

  // ------------------------------------------------------------------ other files

  @Nested
  class NotAPlaylist {

    @Test
    void nothing() {
      assertEquals(new Result("", List.of()), fix(null));
      assertEquals(new Result("", List.of()), fix(""));
      assertEquals(new Result("", List.of()), Fixer.fix(null, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n\r\n", " ", "\uFEFF", "#EXTM3U", "#EXTM3U\n", " #EXTM3U \n", "not found", "a b.ts\n", "\0\1\2",
        "{\"error\": \"no such stream\"}\n", "<!DOCTYPE html>\n<html>\n <body>404 </body>\n</html>\n",
        "<?xml version=\"1.0\"?>\n<Error>\n  <Code>AccessDenied</Code>\n</Error>\n", "# a b\n#EXT-X-VERSION:x\n"})
    void errorPagesAndOtherText(String text) {
      assertUnchanged(text);
    }

    /** A web page that shows a playlist is still a web page. */
    @Test
    void aPageThatShowsAPlaylist() {
      assertUnchanged("<html>\n<pre>\n" + vod() + "</pre>\n</html>\n");
    }

    @Test
    void aPlaylistWithoutUri() {
      assertEquals(vod(), Fixer.fix(vod().replace("#EXTM3U\n", ""), null).text());
    }
  }

  /** {@code #EXTM3U url-tvg="..."} isn't HLS, but some players use the attributes. */
  @Nested
  class ChannelLists {

    private static final String HEADER = "#EXTM3U url-tvg=\"https://example.com/guide.xml\"";

    @ParameterizedTest
    @ValueSource(strings = {HEADER, "#EXTM3U x-tvg-url=\"https://example.com/guide.xml\" cache=500", "#extm3u", "#EXTM3U8"})
    void stayAsTheyAre(String header) {
      assertUnchanged(lines(header, "#EXTINF:-1 tvg-id=\"one\" group-title=\"News\",Channel One", "https://example.com/one.m3u8",
          "#EXTINF:-1 tvg-id=\"two\",Channel Two", "https://example.com/two.m3u8"));
      assertUnchanged(lines(header, "#EXTINF:0,One", "https://example.com/one.ts"));
    }

    /** A player only recognizes the file by its first line. */
    @ParameterizedTest
    @ValueSource(strings = {"#EXTINF:6,\na.ts\n#EXT-X-ENDLIST", "#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-MEDIA-SEQUENCE:5",
        "#EXT-X-TARGETDURATION:6\n#EXT-X-DISCONTINUITY\n#EXT-X-DISCONTINUITY-SEQUENCE:5\n#EXTINF:6,\na.ts",
        "#EXT-X-TARGETDURATION:6\n#EXTINF:5.5, \nmy video.ts"})
    void theirFirstLineStaysTheFirst(String rest) {
      assertEquals(HEADER, content(fix(HEADER + "\n" + rest + "\n").text()).get(0));
    }
  }

  // ------------------------------------------------------------------ lines

  @Nested
  class Lines {

    private final String wrong = lines("#EXT-X-VERSION:7", " #EXT-X-TARGETDURATION:6", "#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-ALLOW-CACHE:YES",
        "#EXTINF:6,", "a.ts", "#EXT-X-MEDIA-SEQUENCE:5", "#EXTINF:6,", "b.ts");

    @Test
    void numbersOfNewMovedChangedAndRemovedLines() {
      Result r = fix(wrong);
      assertEquals(lines("#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-MEDIA-SEQUENCE:5", "#EXT-X-TARGETDURATION:6", "#EXT-X-PLAYLIST-TYPE:VOD",
          "#EXTINF:6,", "a.ts", "#EXTINF:6,", "b.ts", "#EXT-X-ENDLIST"), r.text());
      assertEquals(List.of(
          new Change(List.of("MISSING_EXTM3U"), null, 1, null, "#EXTM3U"),
          new Change(List.of("MEDIA_SEQUENCE_AFTER_SEGMENT"), 7, 3, "#EXT-X-MEDIA-SEQUENCE:5", "#EXT-X-MEDIA-SEQUENCE:5"),
          new Change(List.of("WHITESPACE"), 2, 4, " #EXT-X-TARGETDURATION:6", "#EXT-X-TARGETDURATION:6"),
          new Change(List.of("DEPRECATED_TAG"), 4, null, "#EXT-X-ALLOW-CACHE:YES", null),
          new Change(List.of("VOD_WITHOUT_ENDLIST"), null, 10, null, "#EXT-X-ENDLIST")), r.changes());
    }

    /** New lines end like the others. */
    @Test
    void windowsLineEnds() {
      String text = wrong.replace("\n", "\r\n");
      Result r = fix(text);
      assertEquals(fix(wrong).text().replace("\n", "\r\n"), r.text());
      assertEquals(fix(wrong).changes(), r.changes(), "without the line ends");
    }

    @Test
    void mixedLineEndsStayMixed() {
      assertEquals("#EXTM3U\r\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\r\nmy%20a.ts\n\n#EXT-X-ENDLIST\r\n",
          fix("#EXTM3U\r\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\r\nmy a.ts\n\n#EXT-X-ENDLIST\r\n").text());
    }

    /** The last line may be corrected itself, moved, removed, or not the last one any more. */
    @ParameterizedTest
    @ValueSource(strings = {
        "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nmy a.ts\n#EXT-X-ENDLIST",
        "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST ",
        "#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n#EXT-X-ENDLIST",
        "#EXTINF:6, ",
        "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:6,\na.ts",
        "#EXTM3U\r\n#EXT-X-TARGETDURATION:6\r\n#EXTINF:6,\r\na.ts\r\n#EXT-X-ENDLIST\r\n#EXT-X-MEDIA-SEQUENCE:5",
        "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n#EXT-X-ALLOW-CACHE:NO"})
    void aMissingFinalLineEndStaysMissing(String text) {
      Result r = fix(text);
      assertFalse(r.changes().isEmpty());
      assertOnlyWhatIsListedChanged(text, r);
      assertFalse(r.text().endsWith("\n"), r.text());
    }
  }

  // ------------------------------------------------------------------ promises

  @Nested
  class Promises {

    /** The target duration is valid now, and that shows that the segments are too long for it. */
    @ParameterizedTest
    @ValueSource(strings = {"#EXTINF:7,\na.ts\n#EXTINF:7,\nb.ts\n#EXTINF:7,\nc.ts\n", "#EXTINF:20,\na.ts\n#EXT-X-ENDLIST\n"})
    void noNewProblemFromATargetDurationWithAFraction(String segments) {
      String text = "#EXTM3U\n#EXT-X-TARGETDURATION:6.0\n" + segments;
      assertNothingNewIsWrong(text, fix(text));
    }

    /** It can't get an ENDLIST, because it was cut off. */
    @Test
    void noNewProblemFromAPlaylistType() {
      String text = lines("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-PLAYLIST-TYPE:vod", "#EXTINF:6,", "a.ts", "#EXTINF:6,");
      assertNothingNewIsWrong(text, fix(text));
    }

    /** PROGRAM-ID isn't allowed from version 6 on, but this one is in a line with a variable. */
    @Test
    void noNewProblemFromAHigherVersion() {
      String text = lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-DEFINE:NAME=\"c\",VALUE=\"mp4a.40.2\"",
          "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"x\",INSTREAM-ID=\"SERVICE1\"",
          "#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=1000,CODECS=\"{$c}\",CLOSED-CAPTIONS=\"cc\"", "v.m3u8");
      assertNothingNewIsWrong(text, fix(text));
    }

    private static final List<String> MEDIA_LINES = List.of("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-VERSION:7", "#EXT-X-VERSION:x",
        "#EXT-X-TARGETDURATION:6", "#EXT-X-TARGETDURATION:6.0", "#EXT-X-TARGETDURATION:4", "#EXT-X-PLAYLIST-TYPE:VOD",
        "#EXT-X-PLAYLIST-TYPE:vod", "#EXT-X-PLAYLIST-TYPE:event", "#EXT-X-MEDIA-SEQUENCE:5", "#EXT-X-MEDIA-SEQUENCE:6",
        "#EXT-X-DISCONTINUITY-SEQUENCE:1", "#EXT-X-DISCONTINUITY", "#EXT-X-ALLOW-CACHE:YES", "#EXT-X-KEY:METHOD=none,URI=k.bin",
        "#EXT-X-KEY:METHOD=\"aes-128\",URI=k.bin,IV=0x00000000000000000000000000000001", "#EXT-X-MAP:URI=i.mp4",
        "#EXT-X-MAP:URI=\"my i.mp4\"", "#EXT-X-START:TIME-OFFSET=0,PRECISE=yes", "#EXT-X-ENDLIST", "#EXT-X-PART-INF:PART-TARGET=1",
        "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3", "#EXT-X-PART:DURATION=1,URI=p.mp4", "#EXT-X-BYTERANGE:10@0",
        "#EXTINF:5.5,", "#EXTINF:6,", "#EXTINF:8, ", "a.ts", "my b.ts", " c.ts", "# a remark", "");
    private static final List<String> MASTER_LINES = List.of("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-VERSION:7", "#EXT-X-ALLOW-CACHE:YES",
        "#EXT-X-MEDIA:TYPE=audio,GROUP-ID=a,NAME=x,DEFAULT=yes,AUTOSELECT=no",
        "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"y\",DEFAULT=YES,AUTOSELECT=NO,URI=\"my a.m3u8\"",
        "#EXT-X-MEDIA:TYPE=closed-captions,GROUP-ID=\"cc\",NAME=\"x\",INSTREAM-ID=SERVICE1,URI=\"x.m3u8\"",
        "#EXT-X-MEDIA:TYPE=\"SUBTITLES\",GROUP-ID=\"s\",NAME=\"x\",FORCED=no,URI=\"s.m3u8\"",
        "#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=1000,CODECS=mp4a.40.2,AUDIO=a",
        "#EXT-X-STREAM-INF:BANDWIDTH=2000,CODECS=\"mp4a.40.2\",CLOSED-CAPTIONS=NONE", "v.m3u8", "my v.m3u8", " w.m3u8",
        "#EXT-X-START:TIME-OFFSET=0,PRECISE=yes", "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,URI=i.m3u8", "");

    /** The same playlists in every run, with all kinds of mistakes next to each other. */
    private static List<String> mixtures() {
      Random random = new Random(20_240_117);
      return Stream.generate(() -> {
        List<String> from = random.nextInt(3) == 0 ? MASTER_LINES : MEDIA_LINES;
        StringBuilder text = new StringBuilder(random.nextInt(20) == 0 ? "\uFEFF" : "");
        text.append(random.nextInt(8) == 0 ? "" : "#EXTM3U\n");
        for (int n = 1 + random.nextInt(12); n > 0; n--) {
          text.append(from.get(random.nextInt(from.size()))).append(random.nextInt(12) == 0 ? "\r\n" : "\n");
        }
        return text.toString();
      }).limit(5_000).toList();
    }

    @Test
    void onlyWhatIsListedChangesInAnyMixtureOfMistakes() {
      int corrected = 0;
      for (String text : mixtures()) {
        Result r = fix(text);
        assertOnlyWhatIsListedChanged(text, r);
        corrected += r.changes().isEmpty() ? 0 : 1;
      }
      assertTrue(corrected > 2_500, "only " + corrected + " had something to correct");
    }

    @Test
    void nothingNewIsWrongInAnyMixtureOfMistakes() {
      for (String text : mixtures()) {
        assertNothingNewIsWrong(text, fix(text));
      }
    }

    @Test
    void aHundredThousandLinesWithAMistakeEach() {
      StringBuilder text = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:5\n");
      int n = 100_000;
      for (int i = 0; i < n; i++) {
        text.append(switch (i % 5) {
          case 0 -> "#EXT-X-KEY:METHOD=\"aes-128\",URI=my key.bin";
          case 1 -> "#EXT-X-ALLOW-CACHE:YES";
          case 2 -> "#EXT-X-MEDIA-SEQUENCE:5";
          case 3 -> "#EXTINF:6, ";
          default -> "my " + i + ".ts";
        }).append('\n');
      }
      text.append("#EXT-X-ENDLIST\n");
      Result r = assertTimeout(TimeLimit.seconds(20), () -> fix(text.toString()));
      assertEquals(Map.of(), problems(r.text()));
      assertEquals(n, r.changes().size(), "the target duration, and all of them but the EXT-X-MEDIA-SEQUENCE that stays");
      assertEquals(n / 5, parse(r.text()).segments().size());
    }

    /** Without EXT-X-VERSION, each of these tags makes the validator look for it from the start again. */
    @Test
    void manyDeprecatedTagsWithoutAVersion() {
      String text = "#EXTM3U\n" + "#EXT-X-ALLOW-CACHE:YES\n".repeat(30_000) + "#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n";
      Result r = assertTimeout(TimeLimit.seconds(5), () -> fix(text));
      assertEquals(Set.of("TARGETDURATION_MISSING"), r.changes().stream().flatMap(c -> c.codes().stream()).collect(Collectors.toSet()));
    }
  }

  // ------------------------------------------------------------------ the document

  @Nested
  class Document {

    private String section() throws IOException {
      try (InputStream in = Fixer.class.getResourceAsStream("CHECKS.md")) {
        assertNotNull(in, "CHECKS.md is not on the classpath");
        String document = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        int start = document.indexOf("\n## What `--fix` corrects\n");
        assertTrue(start > 0, "the section is missing");
        int next = document.indexOf("\n## ", start + 1);
        return document.substring(start, next < 0 ? document.length() : next);
      }
    }

    @Test
    void listsExactlyTheCodesThatCanBeCorrected() throws IOException {
      Matcher code = Pattern.compile("`([A-Z][A-Z0-9_]*)`").matcher(section());
      List<String> listed = code.results().map(m -> m.group(1)).toList();
      assertEquals(new ArrayList<>(new TreeSet<>(Fixer.CODES)), listed, "every code once, in alphabetical order");
    }

    @Test
    void everyCodeIsInTheCatalog() {
      assertEquals(List.of(), Fixer.CODES.stream().filter(c -> CheckCatalog.get().find(c).isEmpty()).sorted().toList());
    }

    /** What is only a remark is never corrected. */
    @Test
    void everyCodeIsAnErrorOrAWarning() {
      assertEquals(List.of(), Fixer.CODES.stream().filter(c -> CheckCatalog.get().find(c).orElseThrow().severity().equals("INFO"))
          .sorted().toList());
    }
  }
}
