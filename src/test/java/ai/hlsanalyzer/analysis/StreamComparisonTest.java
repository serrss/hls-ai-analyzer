package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.StreamComparison.Change;
import ai.hlsanalyzer.analysis.StreamComparison.Difference;
import ai.hlsanalyzer.analysis.StreamComparison.Mistake;
import ai.hlsanalyzer.analysis.StreamComparison.Result;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What counts as a difference between two streams, what it is called, and that odd playlists don't break it. */
class StreamComparisonTest {

  private static final String REFERENCE = "https://prod.example.com/a/master.m3u8";
  private static final String STREAM = "https://staging.example.com/b/c/index.m3u8";

  private static final String H264 = "CODECS=\"avc1.640028,mp4a.40.2\"";
  private static final String HEVC = "CODECS=\"hvc1.2.4.L123.B0,mp4a.40.2\"";
  private static final String HIGH = quality("BANDWIDTH=6000000,RESOLUTION=1920x1080," + H264, "high.m3u8");
  private static final String MIDDLE = quality("BANDWIDTH=3000000,RESOLUTION=1280x720," + H264, "middle.m3u8");
  private static final String LOW = quality("BANDWIDTH=800000,RESOLUTION=640x360," + H264, "low.m3u8");
  private static final String ENGLISH = "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",URI=\"en.m3u8\"\n";
  private static final String SPANISH = "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Español\",LANGUAGE=\"es\",URI=\"es.m3u8\"\n";

  private static final String FIRST = "Many players start with the one that is listed first.";
  private static final String DRIFT = "From there on, the two can't replace each other segment by segment.";
  private static final String CHOICE = "No longer there for viewers to choose.";

  // ---------------------------------------------------------------- helpers

  private static String quality(String attributes, String uri) {
    return "#EXT-X-STREAM-INF:" + attributes + "\n" + uri + "\n";
  }

  private static String master(String... parts) {
    return "#EXTM3U\n" + String.join("", parts);
  }

  /** A VOD playlist with these segment durations. */
  private static String vod(double... durations) {
    return "#EXTM3U\n#EXT-X-TARGETDURATION:6\n" + segments(durations) + "#EXT-X-ENDLIST\n";
  }

  private static String segments(double... durations) {
    StringBuilder s = new StringBuilder();
    for (int i = 0; i < durations.length; i++) {
      s.append("#EXTINF:").append(durations[i]).append(",\n").append(i).append(".ts\n");
    }
    return s.toString();
  }

  /** A live playlist of 6 second segments that starts at this time, or has no time. */
  private static String live(String start, int count) {
    double[] all = new double[count];
    Arrays.fill(all, 6);
    return "#EXTM3U\n#EXT-X-TARGETDURATION:6\n" + (start == null ? "" : "#EXT-X-PROGRAM-DATE-TIME:" + start + "\n") + segments(all);
  }

  /** A master playlist and its media playlists as name, text, name, text. One without a text couldn't be loaded. */
  private static List<Document> stream(String url, String top, String... files) {
    List<Document> all = new ArrayList<>(List.of(new Document(URI.create(url), top)));
    for (int i = 0; i < files.length; i += 2) {
      URI uri = Uris.resolve(URI.create(url), files[i]);
      all.add(new Document(uri, uri, files[i + 1], files[i + 1] == null ? "HTTP 404" : null));
    }
    return all;
  }

  private static Result compare(List<Document> reference, List<Document> stream) {
    return StreamComparison.compare(reference, List.of(), stream, List.of());
  }

  private static Result compare(String before, String after) {
    return compare(stream(REFERENCE, before), stream(STREAM, after));
  }

  /** Each difference as people read it: what it is about, what happened, what it means. */
  private static List<String> words(Result r) {
    return r.differences().stream().map(d -> d.subject() + " " + d.text() + (d.effect() == null ? "" : ". " + d.effect())).toList();
  }

  private static List<String> differences(String before, String after) {
    return words(compare(before, after));
  }

  /** The qualities and languages that only one of them has. */
  private static List<String> names(Result r, Change change) {
    return r.differences().stream().filter(d -> d.change() == change).flatMap(d -> d.where().stream().map(w -> d.area() + " " + w))
        .sorted().toList();
  }

  private static void assertMirrored(List<Document> a, List<Document> b) {
    Result there = compare(a, b);
    Result back = compare(b, a);
    assertEquals(names(there, Change.ADDED), names(back, Change.REMOVED), () -> a + "\n" + b);
    assertEquals(names(there, Change.REMOVED), names(back, Change.ADDED), () -> a + "\n" + b);
  }

  // ---------------------------------------------------------------- what makes no difference

  @Nested
  class Alike {

    private final String top = master("#EXT-X-VERSION:6\n", ENGLISH, HIGH, MIDDLE);

    @Test
    void theSameStream() {
      String[] files = {"high.m3u8", vod(6, 6, 3), "middle.m3u8", vod(6, 6, 3), "en.m3u8", vod(6, 6, 3)};
      Result r = compare(stream(REFERENCE, top, files), stream(REFERENCE, top, files));
      assertEquals(new Result(REFERENCE, 3, List.of(), List.of(), List.of()), r);
      assertEquals("No differences", r.headline());
    }

    @Test
    void otherAddresses() {
      String moved = top.replace("high.m3u8", "https://cdn2.example.com/v/9f3.m3u8?token=abc").replace("middle.m3u8", "../x/17.m3u8")
          .replace("en.m3u8", "/sound/1.m3u8?sig=1");
      String segments = vod(6, 6, 3).replace("0.ts", "https://cdn3.example.com/q/first.ts?token=1");
      Result r = compare(stream(REFERENCE, top, "high.m3u8", vod(6, 6, 3), "middle.m3u8", vod(6, 6, 3), "en.m3u8", vod(6, 6, 3)),
          stream(STREAM, moved, "https://cdn2.example.com/v/9f3.m3u8?token=abc", segments, "../x/17.m3u8", segments, "/sound/1.m3u8?sig=1",
              segments));
      assertEquals(new Result(REFERENCE, 3, List.of(), List.of(), List.of()), r);
    }

    @Test
    void theWayThatItIsWritten() {
      String same = "\uFEFF#EXTM3U\r\n\r\n# a comment\r\n#EXT-X-VERSION:6\r\n" + ENGLISH.replace("\n", "\r\n") + HIGH
          + "#EXT-X-STREAM-INF:CODECS=\"mp4a.40.2,avc1.640028\",RESOLUTION=1280x720,BANDWIDTH=3000000\nmiddle.m3u8";
      assertEquals(List.of(), differences(top, same));
    }

    @Test
    void theOrderAfterTheFirstQuality() {
      assertEquals(List.of(), differences(master(HIGH, MIDDLE, LOW), master(HIGH, LOW, MIDDLE)));
    }

    @Test
    void defaultsThatAreWrittenOut() {
      assertEquals(List.of(), differences(master(ENGLISH, HIGH),
          master(ENGLISH.replace("URI=", "DEFAULT=NO,AUTOSELECT=NO,FORCED=NO,URI="),
              HIGH.replace("BANDWIDTH=", "VIDEO-RANGE=SDR,HDCP-LEVEL=NONE,BANDWIDTH="))));
    }

    @Test
    void otherGroupNames() {
      String uses = HIGH.replace("BANDWIDTH=", "AUDIO=\"a\",BANDWIDTH=");
      assertEquals(List.of(), differences(master(ENGLISH, SPANISH, uses),
          master(SPANISH, ENGLISH, uses).replace("GROUP-ID=\"a\"", "GROUP-ID=\"sound\"").replace("AUDIO=\"a\"", "AUDIO=\"sound\"")));
    }

    @Test
    void variablesWithTheSameValue() {
      String defined = "#EXT-X-VERSION:8\n#EXT-X-DEFINE:NAME=\"d\",VALUE=\"6.0\"\n";
      String imports = "#EXTM3U\n#EXT-X-DEFINE:IMPORT=\"d\"\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n{$d}.ts\n#EXT-X-ENDLIST\n";
      Result r = compare(stream(REFERENCE, master(defined, HIGH), "high.m3u8", imports),
          stream(STREAM, master(defined, HIGH.replace("high.m3u8", "{$d}.m3u8")), "6.0.m3u8", imports));
      assertEquals(List.of(), words(r));
      assertEquals(1, r.playlists());
    }
  }

  // ---------------------------------------------------------------- qualities

  @Nested
  class Qualities {

    private final String all = master(HIGH, MIDDLE, LOW);

    @Test
    void theLowestIsMissing() {
      assertEquals(List.of("640x360 removed. Connections slower than 3 Mbps have no quality that fits."),
          differences(all, master(HIGH, MIDDLE)));
    }

    @Test
    void theLowestIsMissingButTheNextIsAlmostTheSame() {
      String next = quality("BANDWIDTH=880000,RESOLUTION=768x432," + H264, "next.m3u8");
      assertEquals(List.of("640x360 removed"), differences(master(HIGH, next, LOW), master(HIGH, next)));
    }

    @Test
    void theHighestIsMissing() {
      assertEquals(List.of("1920x1080 removed. The largest picture is now 1280x720."), differences(master(LOW, MIDDLE, HIGH),
          master(LOW, MIDDLE)));
    }

    @Test
    void theFirstIsMissing() {
      assertEquals(List.of("stream First quality: 1920x1080 → 1280x720. " + FIRST,
          "1920x1080 removed. The largest picture is now 1280x720."), differences(all, master(MIDDLE, LOW)));
    }

    @Test
    void oneInTheMiddleIsMissing() {
      assertEquals(List.of("1280x720 removed"), differences(all, master(HIGH, LOW)));
    }

    @Test
    void severalWithTheSameEffectAreOneRow() {
      String lowest = quality("BANDWIDTH=400000,RESOLUTION=426x240," + H264, "lowest.m3u8");
      Result r = compare(master(HIGH, MIDDLE, LOW, lowest), master(HIGH, MIDDLE));
      assertEquals(List.of("640x360; 426x240 removed. Connections slower than 3 Mbps have no quality that fits."), words(r));
      assertFalse(r.differences().get(0).everywhere());
    }

    @Test
    void thereIsANewOne() {
      assertEquals(List.of("1920x1080 added"), differences(master(MIDDLE, LOW), master(MIDDLE, LOW, HIGH)));
    }

    @Test
    void oneIsReplacedByAnother() {
      String other = quality("BANDWIDTH=3000000,RESOLUTION=1024x576," + H264, "other.m3u8");
      assertEquals(List.of("1280x720 removed", "1024x576 added"), differences(all, master(HIGH, other, LOW)));
    }

    @Test
    void anotherOneIsFirst() {
      assertEquals(List.of("stream First quality: 1920x1080 → 640x360. " + FIRST), differences(all, master(LOW, MIDDLE, HIGH)));
    }

    /** Up to five percent of the larger one is nothing. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"1000000,950000,-,-", "950000,1000000,-,-", "1000000,949999,1 Mbps,950 kbps", "949999,1000000,950 kbps,1 Mbps",
        "1000000,1052631,-,-", "1000000,1052632,1 Mbps,1.05 Mbps", "6200000,5400000,6.2 Mbps,5.4 Mbps", "0,1000,0 kbps,1 kbps", "0,0,-,-"})
    void bandwidth(long before, long after, String from, String to) {
      for (String name : List.of("BANDWIDTH", "AVERAGE-BANDWIDTH")) {
        List<String> found = differences(master(quality(name + "=" + before + ",RESOLUTION=1280x720", "a.m3u8")),
            master(quality(name + "=" + after + ",RESOLUTION=1280x720", "a.m3u8")));
        String label = name.equals("BANDWIDTH") ? "Bandwidth" : "Average bandwidth";
        assertEquals(from == null ? List.of() : List.of("1280x720 " + label + ": " + from + " → " + to), found);
      }
    }

    @Test
    void theAverageIsOnlyWorthARowWhenThePeakIsTheSame() {
      String before = master(quality("BANDWIDTH=3000000,AVERAGE-BANDWIDTH=2000000,RESOLUTION=1280x720", "a.m3u8"));
      assertEquals(List.of("1280x720 Bandwidth: 3 Mbps → 5 Mbps"), differences(before,
          before.replace("BANDWIDTH=3000000", "BANDWIDTH=5000000").replace("=2000000", "=4000000")));
      assertEquals(List.of("1280x720 Average bandwidth: 2 Mbps → 1 Mbps"), differences(before, before.replace("=2000000", "=1000000")));
      assertEquals(List.of("1280x720 Average bandwidth: 2 Mbps → not given"), differences(before,
          before.replace("AVERAGE-BANDWIDTH=2000000,", "")));
    }

    @Test
    void anotherCodecProfile() {
      assertEquals(List.of("1920x1080 Codecs: avc1.640028,mp4a.40.2 → avc1.64002a,mp4a.40.2"),
          differences(all, all.replaceFirst("avc1.640028", "avc1.64002a")));
    }

    @Test
    void anotherCodecEverywhere() {
      String effect = ". Devices that can only play H.264 have nothing to play.";
      assertEquals(List.of("stream Video codecs: H.264 → HEVC" + effect,
          "all qualities Codecs: avc1.640028,mp4a.40.2 → hvc1.2.4.L123.B0,mp4a.40.2"), differences(all, all.replace(H264, HEVC)));
      assertEquals(List.of("stream Audio codecs: AAC → E-AC-3", "all qualities Codecs: avc1.640028,mp4a.40.2 → avc1.640028,ec-3"),
          differences(all, all.replace("mp4a.40.2", "ec-3")));
    }

    @Test
    void codecsThatAreNotGiven() {
      assertEquals(List.of("stream Video codecs: H.264 → not given", "stream Audio codecs: AAC → not given",
          "all qualities Codecs: avc1.640028,mp4a.40.2 → not given"), differences(all, all.replace("," + H264, "")));
    }

    /** A second ladder in another codec is an addition and doesn't change the first one. */
    @Test
    void theSameResolutionsInTwoCodecs() {
      String hevc = (HIGH + MIDDLE).replace(H264, HEVC).replace("=6000000", "=4000000").replace("=3000000", "=2000000").replace(".m3u8",
          "-hevc.m3u8");
      assertEquals(List.of("stream Video codecs: H.264 → H.264, HEVC", "1920x1080, HEVC; 1280x720, HEVC added"),
          differences(all, all + hevc));
      assertEquals(List.of("stream Video codecs: H.264, HEVC → H.264. Devices that can only play HEVC have nothing to play.",
          "1920x1080, HEVC; 1280x720, HEVC removed"), differences(all + hevc, all));
    }

    @Test
    void frameRate() {
      String before = master(HIGH, MIDDLE.replace("BANDWIDTH=", "FRAME-RATE=25.000,BANDWIDTH="));
      assertEquals(List.of(), differences(before, before.replace("25.000", "25")));
      assertEquals(List.of(), differences(before.replace("25.000", "29.97"), before.replace("25.000", "29.970")));
      assertEquals(List.of("1280x720 Frame rate: 25 → 50"), differences(before, before.replace("25.000", "50")));
      assertEquals(List.of("1280x720 Frame rate: 25 → not given"), differences(before, before.replace("FRAME-RATE=25.000,", "")));
    }

    @Test
    void dynamicRangeAndCopyProtection() {
      String hdr = all.replaceFirst("BANDWIDTH=", "VIDEO-RANGE=PQ,HDCP-LEVEL=TYPE-1,BANDWIDTH=");
      assertEquals(List.of("1920x1080 Dynamic range: PQ → SDR", "1920x1080 HDCP level: TYPE-1 → NONE"), differences(hdr, all));
    }

    @Test
    void hdrAndSdrOfTheSameResolution() {
      String hdr = HIGH.replace("BANDWIDTH=6000000", "VIDEO-RANGE=PQ,BANDWIDTH=6100000").replace("high", "hdr");
      assertEquals(List.of("1920x1080, PQ removed"), differences(master(HIGH, hdr, LOW), master(HIGH, LOW)));
    }

    @Test
    void whereTheAudioIs() {
      String uses = HIGH.replace("BANDWIDTH=", "AUDIO=\"a\",BANDWIDTH=");
      assertEquals(List.of("1920x1080 Audio: in its own playlist → with the video", "audio English removed. " + CHOICE),
          differences(master(ENGLISH, uses), master(HIGH)).stream().sorted().toList());
      assertEquals(List.of(), differences(master(HIGH), master("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\"\n", uses)).stream()
          .filter(s -> s.contains("Audio: ")).toList(), "a rendition without an address is the one in the video");
    }

    @Test
    void whatIsSaidAboutTheWholeStream() {
      String before = master("#EXT-X-VERSION:6\n#EXT-X-INDEPENDENT-SEGMENTS\n#EXT-X-CONTENT-STEERING:SERVER-URI=\"s.json\"\n",
          "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,URI=\"i.m3u8\"\n", HIGH);
      assertEquals(List.of("stream I-frame playlists: 1 → 0. Players that use them have no preview pictures for seeking.",
          "stream Content steering: yes → no", "stream Independent segments: yes → no", "stream Version: 6 → 1"),
          differences(before, master(HIGH)));
      assertEquals(List.of("stream I-frame playlists: 0 → 1", "stream Content steering: no → yes", "stream Independent segments: no → yes",
          "stream Version: 1 → 6"), differences(master(HIGH), before));
    }

    /** An encoder that numbers its files can start at the other end. */
    @Test
    void theResolutionSaysMoreThanTheFileName() {
      String before = master(HIGH, MIDDLE, LOW).replace("high", "1").replace("middle", "2").replace("low", "3");
      String after = master(HIGH, MIDDLE, LOW).replace("high", "3").replace("middle", "2").replace("low", "1").replace(H264, HEVC);
      assertEquals(List.of("stream Video codecs: H.264 → HEVC. Devices that can only play H.264 have nothing to play.",
          "all qualities Codecs: avc1.640028,mp4a.40.2 → hvc1.2.4.L123.B0,mp4a.40.2"), differences(before, after));
    }
  }

  // ---------------------------------------------------------------- rows for several qualities

  @Nested
  class Places {

    private String ladder(int count, String more) {
      return master(IntStream.range(1, count + 1).mapToObj(i -> quality("BANDWIDTH=" + i + "000000,RESOLUTION=" + i * 160 + "x" + i * 90
          + (i <= 5 ? more : ""), i + ".m3u8")).toArray(String[]::new));
    }

    @Test
    void allOfThem() {
      Difference d = compare(ladder(4, ""), ladder(4, ",FRAME-RATE=50")).differences().get(0);
      assertEquals(new Difference(Change.CHANGED, "quality", List.of("160x90", "320x180", "480x270", "640x360"), true, "Frame rate", "not given",
          "50", null), d);
      assertEquals("all qualities", d.subject());
    }

    @Test
    void someOfThem() {
      Difference d = compare(ladder(6, ""), ladder(6, ",FRAME-RATE=50")).differences().get(0);
      assertFalse(d.everywhere());
      assertEquals(5, d.where().size());
      assertEquals("160x90; 320x180; 480x270 and 2 more", d.subject());
    }

    @Test
    void theOnlyOneHasAName() {
      Difference d = compare(ladder(1, ""), ladder(1, ",FRAME-RATE=50")).differences().get(0);
      assertFalse(d.everywhere());
      assertEquals("160x90", d.subject());
    }

    /** Those that were added or removed can't differ, so they don't count. */
    @Test
    void allThatBothHave() {
      assertEquals(List.of("1920x1080 added", "all qualities Frame rate: not given → 50"),
          differences(ladder(2, ""), ladder(2, ",FRAME-RATE=50") + HIGH.replace("," + H264, "")));
    }

    @Test
    void mediaPlaylistsOnlyCountWhenTheyWereLoaded() {
      String top = master(ENGLISH, HIGH, MIDDLE, LOW);
      String[] before = {"high.m3u8", vod(6, 6), "middle.m3u8", vod(6, 6), "low.m3u8", vod(6, 6), "en.m3u8", vod(6, 6)};
      String[] after = {"high.m3u8", vod(4, 4, 4), "middle.m3u8", vod(4, 4, 4), "low.m3u8", null, "en.m3u8", vod(4, 4, 4)};
      Result r = compare(stream(REFERENCE, top, before), stream(STREAM, top, after));
      assertEquals(List.of("all qualities Segment duration: 6 s → 4 s", "audio English Segment duration: 6 s → 4 s"), words(r));
      assertEquals(3, r.playlists());
      assertEquals(List.of("1 of 4 media playlists were not loaded from both, so their segments are not compared."), r.notes());
    }

    @Test
    void qualitiesThatDifferInDifferentWays() {
      String top = master(HIGH, MIDDLE);
      assertEquals(List.of("1920x1080 Length: 12 s → 6 s", "1280x720 Length: 12 s → 9 s"), words(compare(
          stream(REFERENCE, top, "high.m3u8", vod(6, 6), "middle.m3u8", vod(6, 6)),
          stream(STREAM, top, "high.m3u8", vod(6), "middle.m3u8", vod(6, 3)))).stream().filter(s -> s.contains("Length")).toList());
    }
  }

  // ---------------------------------------------------------------- audio, subtitles and captions

  @Nested
  class Languages {

    private final String both = master(ENGLISH, SPANISH, HIGH);

    @Test
    void oneIsMissing() {
      assertEquals(List.of("audio Español removed. " + CHOICE), differences(both, master(ENGLISH, HIGH)));
    }

    @Test
    void oneIsNew() {
      assertEquals(List.of("audio Español added"), differences(master(ENGLISH, HIGH), both));
    }

    @Test
    void anotherNameForTheSameLanguage() {
      assertEquals(List.of("audio Spanish Name: Español → Spanish"), differences(both, both.replace("Español", "Spanish").replace("es.m3u8",
          "x.m3u8")));
    }

    @Test
    void anotherCodeForTheSameAddress() {
      assertEquals(List.of("audio Español Language: es → es-MX"), differences(both, both.replace("\"es\"", "\"es-MX\"")));
    }

    @Test
    void subtitlesAndCaptions() {
      String subtitles = ENGLISH.replace("TYPE=AUDIO,GROUP-ID=\"a\"", "TYPE=SUBTITLES,GROUP-ID=\"s\"").replace("en.m3u8", "text.m3u8");
      String captions = "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"c\",NAME=\"CC\",LANGUAGE=\"en\",INSTREAM-ID=\"CC1\"\n";
      String angle = "#EXT-X-MEDIA:TYPE=VIDEO,GROUP-ID=\"v\",NAME=\"Goal\",URI=\"goal.m3u8\"\n";
      assertEquals(List.of("subtitles English removed. " + CHOICE, "captions CC removed. " + CHOICE, "video Goal removed. " + CHOICE),
          differences(master(ENGLISH, subtitles, captions, angle, HIGH), master(ENGLISH, HIGH)));
    }

    @Test
    void properties() {
      String after = ENGLISH.replace("URI=", "DEFAULT=YES,AUTOSELECT=YES,FORCED=YES,CHANNELS=\"6\",CHARACTERISTICS=\"public.easy-to-read\",URI=");
      assertEquals(List.of("audio English Channels: not given → 6", "audio English Default: NO → YES", "audio English Autoselect: NO → YES",
          "audio English Forced: NO → YES", "audio English Characteristics: none → public.easy-to-read"),
          differences(master(ENGLISH, HIGH), master(after, HIGH)));
    }

    @Test
    void stereoAndSurroundOfTheSameLanguage() {
      String stereo = ENGLISH.replace("URI=", "CHANNELS=\"2\",URI=");
      String surround = ENGLISH.replace("\"a\"", "\"b\"").replace("URI=\"en", "CHANNELS=\"6\",URI=\"en6");
      assertEquals(List.of("audio English, 6 channels removed"), differences(master(stereo, surround, HIGH), master(stereo, HIGH)),
          "English is still there");
      assertEquals(List.of(), differences(master(stereo, surround, HIGH), master(surround, stereo, HIGH)));
    }

    @Test
    void theSameLanguageInEachGroup() {
      String second = (ENGLISH + SPANISH).replace("\"a\"", "\"b\"").replace(".m3u8", "-b.m3u8");
      assertEquals(List.of("all audio Channels: not given → 2"), differences(both + second,
          (both + second).replace("URI=", "CHANNELS=\"2\",URI=")));
    }

    /** LANGUAGE is optional. Two names without it have nothing in common. */
    @Test
    void otherNamesWithoutALanguage() {
      String german = ENGLISH.replace("English", "Deutsch").replace("en.m3u8", "de.m3u8");
      String french = ENGLISH.replace("English", "Français").replace("en.m3u8", "fr.m3u8");
      assertEquals(List.of("audio Deutsch removed. " + CHOICE, "audio Français added"), differences(
          master(ENGLISH, german, HIGH).replace(",LANGUAGE=\"en\"", ""), master(ENGLISH, french, HIGH).replace(",LANGUAGE=\"en\"", "")));
    }

    @Test
    void theirSegmentsAreComparedToo() {
      String top = master(ENGLISH, SPANISH, HIGH);
      assertEquals(List.of("audio English Encryption: none → AES-128"), words(compare(
          stream(REFERENCE, top, "high.m3u8", vod(6), "en.m3u8", vod(6), "es.m3u8", vod(6)), stream(STREAM, top, "high.m3u8", vod(6),
              "en.m3u8", vod(6).replace("#EXTINF", "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF"), "es.m3u8", vod(6)))));
    }
  }

  // ---------------------------------------------------------------- DRM

  @Nested
  class Drm {

    private static final String FAIRPLAY = "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://k\",KEYFORMAT=\"com.apple.streamingkeydelivery\"\n";
    private static final String WIDEVINE = "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"data:,\",KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"\n";
    private static final String PLAYREADY = "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"data:,\",KEYFORMAT=\"com.microsoft.playready\"\n";

    private static String with(String... keys) {
      return vod(6, 6).replaceFirst("#EXTINF", String.join("", keys) + "#EXTINF");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "FairPlay|Widevine|Safari, iPhone and Apple TV need FairPlay.",
        "Widevine|FairPlay|Chrome, Firefox and Android need Widevine.",
        "PlayReady|FairPlay|Xbox and many TVs need PlayReady.",
        "FairPlay, PlayReady|Widevine|Safari, iPhone and Apple TV need FairPlay. Xbox and many TVs need PlayReady."})
    void aSystemIsMissing(String before, String after, String effect) {
      Map<String, String> keys = Map.of("FairPlay", FAIRPLAY, "Widevine", WIDEVINE, "PlayReady", PLAYREADY);
      String[] a = Arrays.stream(before.split(", ")).map(keys::get).toArray(String[]::new);
      assertEquals(List.of("stream DRM: " + before + " → " + after + ". " + effect), differences(with(a), with(keys.get(after))));
    }

    @Test
    void allAreMissing() {
      assertEquals(List.of("stream DRM: FairPlay, Widevine → none. No key in the playlists is for a DRM system any more.",
          "stream Encryption: SAMPLE-AES → none. Anybody can play it without a key."), differences(with(FAIRPLAY, WIDEVINE), with()));
      assertEquals(List.of("stream DRM: none → FairPlay, Widevine", "stream Encryption: none → SAMPLE-AES"),
          differences(with(), with(FAIRPLAY, WIDEVINE)));
    }

    @Test
    void inTheMasterPlaylistOrInOneOfTheOthers() {
      String session = FAIRPLAY.replace("EXT-X-KEY", "EXT-X-SESSION-KEY");
      String top = master(HIGH, MIDDLE);
      assertEquals(List.of("stream DRM: FairPlay → FairPlay, Widevine", "1280x720 Encryption: none → SAMPLE-AES"), words(compare(
          stream(REFERENCE, master(session, HIGH, MIDDLE), "high.m3u8", vod(6, 6), "middle.m3u8", vod(6, 6)),
          stream(STREAM, master(session, HIGH, MIDDLE), "high.m3u8", vod(6, 6), "middle.m3u8", with(WIDEVINE)))));
      assertEquals(List.of(), words(compare(stream(REFERENCE, top, "high.m3u8", with(FAIRPLAY), "middle.m3u8", with(FAIRPLAY)),
          stream(STREAM, top, "high.m3u8", with(FAIRPLAY), "middle.m3u8", with(FAIRPLAY)))));
    }

    /** The keys are in the playlists that didn't arrive, so nobody knows whether they are gone. */
    @Test
    void playlistsThatWereNotLoadedSayNothingAboutIt() {
      String top = master(HIGH, MIDDLE);
      Result r = compare(stream(REFERENCE, top, "high.m3u8", with(WIDEVINE), "middle.m3u8", with(WIDEVINE)),
          stream(STREAM, top, "high.m3u8", null, "middle.m3u8", null));
      assertEquals(List.of("2 of 2 media playlists were not loaded from both, so their segments are not compared."), r.notes());
      assertEquals(List.of(), words(r));
    }
  }

  // ---------------------------------------------------------------- media playlists

  @Nested
  class Segments {

    @Test
    void container() {
      String mapped = vod(6, 6).replaceFirst("#EXTINF", "#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF").replace(".ts", ".m4s");
      assertEquals(List.of("stream Container: MPEG-TS → fMP4"), differences(vod(6, 6), mapped));
      assertEquals(List.of("stream Container: packed audio → WebVTT"), differences(vod(6).replace(".ts", ".AAC?x=.ts"),
          vod(6).replace(".ts", ".vtt#x")));
      assertEquals(List.of(), differences(vod(6), vod(6).replace("0.ts", "segment/0")), "nobody knows what this is");
    }

    @Test
    void encryption() {
      String key = vod(6, 6).replaceFirst("#EXTINF", "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF");
      assertEquals(List.of("stream Encryption: AES-128 → none. Anybody can play it without a key."), differences(key, vod(6, 6)));
      assertEquals(List.of("stream Encryption: AES-128 → AES-128 and none"), differences(key,
          key.replace("#EXTINF:6.0,\n1.ts", "#EXT-X-KEY:METHOD=NONE\n#EXTINF:6.0,\n1.ts")));
      assertEquals(List.of(), differences(key, key.replace("URI=\"k\"", "URI=\"https://keys.example.com/2\",IV=0x1")));
    }

    /** With other segments, a VOD playlist has to have another target duration. */
    @Test
    void durationOfTheSegments() {
      assertEquals(List.of("stream Segment duration: 6 s → 4 s"), differences(vod(6, 6),
          vod(4, 4, 4).replace("TARGETDURATION:6", "TARGETDURATION:4")));
      assertEquals(List.of("stream Segment duration: 6 s → 4 s",
          "stream Target duration: 6 s → 4 s. Players stay about three of these behind live: 18 s before, 12 s now."),
          differences(live(null, 4), live(null, 6).replace("6.0", "4.0").replace("TARGETDURATION:6", "TARGETDURATION:4")));
    }

    @ParameterizedTest
    @CsvSource({"2,2.09,true", "2,2.11,false", "6,6.12,true", "6,6.13,false", "10,10.2,true", "10,10.21,false", "6.006,6,true"})
    void smallDifferencesOfTheSegments(double before, double after, boolean same) {
      assertEquals(same, differences(vod(before), vod(after)).stream().noneMatch(s -> s.contains("Segment duration")));
    }

    @Test
    void targetDurationAlone() {
      String longer = vod(6, 6).replace("TARGETDURATION:6", "TARGETDURATION:10");
      assertEquals(List.of("stream Target duration: 6 s → 10 s"), differences(vod(6, 6), longer));
      assertEquals(List.of("stream Target duration: 6 s → not given"), differences(vod(6, 6), vod(6, 6).replace("#EXT-X-TARGETDURATION:6\n",
          "")));
    }

    @Test
    void whatIsCounted() {
      String after = vod(6, 6).replace("#EXTINF:6.0,\n1.ts", lines("#EXT-X-DISCONTINUITY", "#EXT-X-DATERANGE:ID=\"1\"",
          "#EXT-X-DATERANGE:ID=\"2\"", "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z", "#EXT-X-GAP", "#EXT-X-BYTERANGE:10@0", "#EXTINF:6.0,")
          + "1.ts");
      assertEquals(List.of("stream Program date and time: no → yes", "stream Byte ranges: no → yes", "stream Discontinuities: 0 → 1",
          "stream Date ranges: 0 → 2", "stream Gaps: 0 → 1"), differences(vod(6, 6), after));
    }

    @Test
    void length() {
      assertEquals(List.of("stream Length: 18 s → 12 s"), differences(vod(6, 6, 6), vod(6, 6)));
      assertEquals(List.of("stream Length: 1:00 → 0:54"), differences(vod(6, 6, 6, 6, 6, 6, 6, 6, 6, 6), vod(6, 6, 6, 6, 6, 6, 6, 6, 6)),
          "both in the same way");
      assertEquals(List.of(), differences(vod(6, 6, 6), vod(6, 6, 5.5)), "the end of the last segment may be rounded");
      double[] hours = new double[1212];
      Arrays.fill(hours, 6);
      assertEquals(List.of("stream Length: 0:06 → 2:01:12"), differences(vod(6), vod(hours)));
    }

    @Test
    void theFirstSegmentThatStartsAtAnotherTime() {
      assertEquals(List.of("stream Segment 3 starts at: 12 s → 11 s. " + DRIFT), differences(vod(6, 6, 6, 6), vod(6, 5, 7, 6)));
      assertEquals(List.of(), differences(vod(6, 6, 6, 6), vod(6, 6.05, 5.95, 6)));
    }

    @Test
    void lowLatency() {
      String parts = live(null, 3) + "#EXT-X-PART-INF:PART-TARGET=0.5\n";
      assertEquals(List.of("stream Part duration: 0.5 s → 1 s"), differences(parts, parts.replace("=0.5", "=1.0")));
      assertEquals(List.of("stream Part duration: 0.5 s → not given"), differences(parts, live(null, 3)));
    }

    @Test
    void aPlaylistWithoutSegments() {
      assertEquals(List.of("stream Segments: 2 → 0"), differences(vod(6, 6), "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-ENDLIST\n"));
      assertEquals(List.of(), differences("#EXTM3U\n#EXT-X-TARGETDURATION:6\n", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n"));
    }
  }

  // ---------------------------------------------------------------- live streams

  @Nested
  class Live {

    private static final String BEHIND = "This is how far viewers can go back.";

    @Test
    void kind() {
      assertEquals(List.of("stream Kind: live → VOD"), differences(live(null, 3), live(null, 3) + "#EXT-X-ENDLIST\n"));
      assertEquals(List.of("stream Kind: live → event"), differences(live(null, 3), live(null, 3) + "#EXT-X-PLAYLIST-TYPE:EVENT\n"));
      assertEquals(List.of("stream Kind: VOD → live"), differences(live(null, 3) + "#EXT-X-ENDLIST\n", live(null, 3)));
    }

    @Test
    void lengthOfTheWindow() {
      assertEquals(List.of("stream Length of the window: 1:00 → 0:18. " + BEHIND), differences(live(null, 10), live(null, 3)));
      assertEquals(List.of(), differences(live(null, 5), live(null, 3)), "two segments came or went meanwhile");
    }

    @Test
    void theNewestMedia() {
      String now = live("2026-01-01T12:00:00Z", 5);
      assertEquals(List.of("stream Newest media: 2026-01-01 12:00:30 UTC → 2026-01-01 11:59:30 UTC. The stream is behind by 1:00."),
          differences(now, live("2026-01-01T11:59:00Z", 5)));
      assertEquals(List.of("stream Newest media: 2026-01-01 12:00:30 UTC → 2026-01-01 12:00:50 UTC. The stream is ahead by 20 s."),
          differences(now, live("2026-01-01T12:00:20.000Z", 5)));
      assertEquals(List.of(), differences(now, live("2026-01-01T12:00:18Z", 5)), "three segments could just have been loaded later");
      assertEquals(List.of(), differences(now, live("2026-01-01T14:00:00+02:00", 5)), "the same moment");
    }

    /** Only the last date counts, and after a discontinuity nothing is known. */
    @Test
    void whichDateCounts() {
      String early = live("2026-01-01T12:00:00Z", 3);
      String date = "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T13:00:00Z\n#EXTINF:6.0,\n9.ts\n";
      assertEquals(List.of("stream Newest media: 2026-01-01 12:00:18 UTC → 2026-01-01 13:00:06 UTC. The stream is ahead by 59:48."),
          differences(early, early + date));
      assertEquals(List.of(), differences(early, early + "#EXT-X-DISCONTINUITY\n#EXTINF:6.0,\n9.ts\n"));
      assertEquals(List.of(), differences(live("not a date", 3), live("2026-01-01T12:00:00Z", 3)));
    }

    /** A segment of three trillion years. The report is about everything else, too. */
    @ParameterizedTest
    @ValueSource(strings = {"99999999999999999999", "31556889864403199", "1e3", "-5", ""})
    void datesWithImpossibleDurations(String duration) {
      String fine = live("2026-01-01T12:00:00Z", 3);
      String broken = fine.replaceFirst("#EXTINF:6.0", "#EXTINF:" + duration);
      assertDoesNotThrow(() -> compare(fine, broken));
      assertDoesNotThrow(() -> compare(broken, fine));
    }

    @Test
    void datesAtTheEndOfTime() {
      String end = live("+999999999-12-31T23:59:59Z", 3);
      assertDoesNotThrow(() -> compare(live("2026-01-01T12:00:00Z", 3), end));
      assertDoesNotThrow(() -> compare(end, live("-999999999-01-01T00:00:00Z", 3)));
    }
  }

  // ---------------------------------------------------------------- what can't be compared

  @Nested
  class OtherKinds {

    @Test
    void aMasterAndAMediaPlaylist() {
      String one = "Players can't adapt to the connection, because there is only one quality.";
      assertEquals(List.of("stream Playlist: a master playlist with 2 qualities → a single media playlist. " + one),
          differences(master(HIGH, LOW), vod(6)));
      assertEquals(List.of("stream Playlist: a single media playlist → a master playlist with 1 quality"), differences(vod(6), master(HIGH)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "<html>\nnot found\n</html>", "#EXTM3U8", "#EXTINF:6,\na.ts"})
    void somethingElse(String text) {
      String end = " isn't an HLS playlist: its first line is not #EXTM3U.";
      Result missing = compare(text, master(HIGH));
      assertEquals(List.of("What it was compared with" + end), missing.notes());
      assertEquals(List.of(), missing.differences());
      assertEquals(0, missing.playlists());
      assertEquals(List.of("The stream" + end), compare(master(HIGH), text).notes());
      assertEquals(1, compare(text, text).notes().size());
    }

    @Test
    void aStreamWithoutText() {
      List<Document> nothing = List.of(new Document(URI.create(REFERENCE), URI.create(REFERENCE), null, "HTTP 404"));
      assertEquals(1, compare(nothing, nothing).notes().size());
    }

    @Test
    void mediaPlaylistsFromOneSideOnly() {
      String top = master(HIGH, MIDDLE, LOW);
      String[] loaded = {"high.m3u8", vod(6), "middle.m3u8", vod(6), "low.m3u8", vod(6)};
      for (String other : new String[] {null, "", "<html></html>", "#EXTM3U", master(HIGH)}) {
        List<Document> partly = stream(STREAM, top, "high.m3u8", vod(6), "low.m3u8", other); // and no middle.m3u8 at all
        for (Result r : List.of(compare(stream(REFERENCE, top, loaded), partly), compare(partly, stream(REFERENCE, top, loaded)))) {
          assertEquals(List.of("2 of 3 media playlists were not loaded from both, so their segments are not compared."), r.notes());
          assertEquals(1, r.playlists());
          assertEquals(List.of(), words(r));
        }
      }
    }
  }

  // ---------------------------------------------------------------- what the checks found

  @Nested
  class Mistakes {

    private Finding finding(Severity severity, String code, int places) {
      return new Finding(severity, code, code + " message", "https://example.com/1.m3u8", null, null).mergedFor(
          IntStream.rangeClosed(1, places).mapToObj(i -> "https://example.com/" + i + ".m3u8").toList());
    }

    private Result result(List<Finding> known, List<Finding> found) {
      return StreamComparison.compare(stream(REFERENCE, vod(6)), known, stream(STREAM, vod(6)), found);
    }

    @Test
    void newGoneAndMoreOften() {
      Result r = result(List.of(finding(Severity.ERROR, "GONE", 1), finding(Severity.INFO, "LESS", 3), finding(Severity.WARNING, "SAME", 2),
          finding(Severity.WARNING, "MORE", 1)), List.of(finding(Severity.INFO, "NEW", 1), finding(Severity.WARNING, "MORE", 4),
          finding(Severity.ERROR, "WORST", 2), finding(Severity.WARNING, "SAME", 1), finding(Severity.WARNING, "SAME", 1),
          finding(Severity.INFO, "LESS", 1)));
      assertEquals(List.of(new Mistake(Severity.ERROR, "WORST", 0, 2, "WORST message"), new Mistake(Severity.WARNING, "MORE", 1, 4, "MORE message"),
          new Mistake(Severity.INFO, "NEW", 0, 1, "NEW message"), new Mistake(Severity.ERROR, "GONE", 1, 0, "GONE message"),
          new Mistake(Severity.INFO, "LESS", 3, 1, "LESS message")), r.mistakes(), "what got worse first, then by severity");
      assertEquals(List.of("new", "found 1 → 4 times", "new", "gone", "found 3 → 1 times"), r.mistakes().stream().map(Mistake::text).toList());
      assertEquals("No differences in the playlists, and 5 checks that find something more or less often", r.headline());
    }

    @Test
    void headlines() {
      List<Finding> one = List.of(finding(Severity.ERROR, "ONE", 1));
      assertEquals("No differences", result(one, one).headline());
      assertEquals("No differences in the playlists, and 1 check that finds something more or less often", result(one, List.of()).headline());
      assertEquals("1 difference, and 1 check that finds something more or less often", StreamComparison.compare(stream(REFERENCE, vod(6)),
          List.of(), stream(STREAM, vod(6) + "#EXT-X-VERSION:4\n"), one).headline());
      assertEquals("2 differences", compare(vod(6), vod(6) + "#EXT-X-VERSION:4\n#EXT-X-DATERANGE:ID=\"1\"\n").headline());
    }
  }

  // ---------------------------------------------------------------- limits

  @Nested
  class Limits {

    /** Each quality changes to another bandwidth, so none of the rows are the same. */
    private String ladder(int count, int factor) {
      return master(IntStream.rangeClosed(1, count).mapToObj(i -> quality("BANDWIDTH=" + (long) i * factor * 100_000 + ",RESOLUTION=" + i + "x"
          + i, i + ".m3u8")).toArray(String[]::new));
    }

    @Test
    void threeHundredDifferences() {
      Result r = compare(ladder(300, 1), ladder(300, 2));
      assertEquals(300, r.differences().size());
      assertFalse(r.notes().stream().anyMatch(n -> n.contains("Only the first")), r.notes().toString());
      r = compare(ladder(310, 1), ladder(310, 2));
      assertEquals(300, r.differences().size());
      assertTrue(r.notes().contains("Only the first 300 of 310 differences are listed."), r.notes().toString());
    }

    @Test
    void longTexts() {
      String before = master(ENGLISH, quality("BANDWIDTH=1,RESOLUTION=1280x720,CODECS=\"" + "a".repeat(120) + "\"", "a.m3u8"));
      String after = master(ENGLISH.replace("English", "E".repeat(5000)), quality("BANDWIDTH=1,RESOLUTION=1280x720,CODECS=\"" + "b".repeat(121)
          + "\"", "a.m3u8"));
      List<Difference> all = compare(before, after).differences();
      Difference codecs = all.get(0);
      assertEquals("a".repeat(120), codecs.before(), "just short enough");
      assertEquals("b".repeat(120) + "…", codecs.after());
      assertEquals(new Difference(Change.CHANGED, "audio", List.of("E".repeat(120) + "…"), false, "Name", "English", "E".repeat(120) + "…", null),
          all.get(1));
    }

    @Test
    void noHalfCharacterAtTheCut() {
      String name = "x".repeat(119) + "😀 and more";
      Difference d = compare(master(ENGLISH, HIGH), master(ENGLISH.replace("English", name), HIGH)).differences().get(0);
      assertEquals("x".repeat(119) + "…", d.after());
    }

    /** Zeros in front are allowed in a number, any number of them. */
    @Test
    void longTextsInTheEffect() {
      String wide = MIDDLE.replace("1280x720", "0".repeat(100_000) + "1280x720");
      for (Difference d : compare(master(wide, HIGH), master(wide)).differences()) {
        assertTrue(d.effect() == null || d.effect().length() < 400, d.change() + " has an effect of " + d.effect().length() + " characters");
      }
    }

    /** More than any real stream has. All of them fit to all others, which is the most work. */
    @Test
    void thousandsOfQualitiesAndLanguages() {
      String many = IntStream.range(0, 3000).mapToObj(i -> quality("BANDWIDTH=" + (1_000_000 + i) + ",RESOLUTION=1280x720," + H264, i + ".m3u8")
          + ENGLISH.replace("English", "English " + i)).collect(Collectors.joining());
      assertTimeout(TimeLimit.seconds(30), () -> compare(master(many), master(many.replace("avc1", "hvc1").replace("English", "Other"))));
    }
  }

  // ---------------------------------------------------------------- credentials

  @Nested
  class Redaction {

    private static final String SECRET = "fake" + "-value-" + "7d1e";

    @Test
    void everyTextThatComesFromAStream() {
      String url = "https://example.com/a?token=" + SECRET;
      Result r = new Result(url, 1, List.of(new Difference(Change.CHANGED, "audio", List.of(url), false, "Name", url, url, "An effect."),
          new Difference(Change.ADDED, "audio", List.of(url, "English"), true, null, null, null, null)),
          List.of(new Mistake(Severity.ERROR, "X", 1, 2, "See " + url)), List.of("Note " + url));
      assertTrue(r.toString().contains(SECRET));
      String clean = "https://example.com/a?token=REDACTED";
      assertEquals(new Result(clean, 1, List.of(new Difference(Change.CHANGED, "audio", List.of(clean), false, "Name", clean, clean, "An effect."),
          new Difference(Change.ADDED, "audio", List.of(clean, "English"), true, null, null, null, null)),
          List.of(new Mistake(Severity.ERROR, "X", 1, 2, "See " + clean)), List.of("Note " + clean)), r.redacted());
    }

    /** The end of a password is what gives it away, and it can be behind the cut. */
    @Test
    void aPasswordThatWasCut() {
      String name = "x".repeat(95) + " https://user:" + SECRET + "-and-more@example.com/";
      Result r = compare(master(ENGLISH, HIGH), master(ENGLISH.replace("English", name), HIGH)).redacted();
      assertFalse(r.toString().contains(SECRET.substring(0, 8)), r.toString());
    }
  }

  // ---------------------------------------------------------------- odd playlists

  @Nested
  class Odd {

    @Test
    void theSameQualityTwice() {
      String twice = master(HIGH, MIDDLE, HIGH.replace("high", "backup/high"), MIDDLE.replace("middle", "backup/middle"));
      assertEquals(List.of(), differences(twice, twice));
      assertEquals(List.of("1920x1080 (2); 1280x720 (2) removed"), differences(twice, master(HIGH, MIDDLE)));
      assertEquals(List.of("1920x1080 (2); 1280x720 (2) added"), differences(master(HIGH, MIDDLE), twice));
    }

    @Test
    void severalBitratesOfTheSameResolution() {
      String before = master(Stream.of(8, 6, 4).map(i -> quality("BANDWIDTH=" + i + "000000,RESOLUTION=1920x1080," + H264, i + ".m3u8"))
          .toArray(String[]::new));
      String after = master(Stream.of(8, 4).map(i -> quality("BANDWIDTH=" + i + "100000,RESOLUTION=1920x1080," + H264, "v" + i + ".m3u8"))
          .toArray(String[]::new));
      assertEquals(List.of("1920x1080, 6 Mbps removed"), differences(before, after));
      assertEquals(List.of("1920x1080, 6 Mbps added"), differences(after, before));
    }

    @Test
    void qualitiesWithoutAttributes() {
      String bare = master(quality("", "a.m3u8"), quality("BANDWIDTH=64000,CODECS=\"mp4a.40.2\"", "b.m3u8"), quality("BANDWIDTH=2000000",
          "c.m3u8"));
      assertEquals(List.of(), differences(bare, bare));
      assertEquals(List.of("unnamed; audio only; 2 Mbps removed"), differences(bare, "#EXTM3U\n#EXT-X-STREAM-INF:\n").stream()
          .filter(s -> s.endsWith("removed")).toList());
    }

    @Test
    void renditionsWithoutAttributes() {
      String bare = master("#EXT-X-MEDIA:\n#EXT-X-MEDIA:TYPE=AUDIO\n#EXT-X-MEDIA:TYPE=SUBTITLES,LANGUAGE=\"en\"\n#EXT-X-MEDIA:TYPE=X,NAME=\"x\"\n",
          HIGH);
      assertEquals(List.of(), differences(bare, bare));
      Result r = compare(bare, master(HIGH));
      assertEquals(List.of("audio unnamed", "audio unnamed (2)", "audio x", "subtitles en"), names(r, Change.REMOVED));
    }

    @Test
    void aMasterPlaylistWithoutQualities() {
      String empty = master(ENGLISH);
      assertEquals(List.of(), differences(empty, empty));
      assertEquals(List.of("quality 1280x720", "quality 1920x1080"), names(compare(master(ENGLISH, HIGH, MIDDLE), empty), Change.REMOVED));
      assertEquals(List.of("quality 1280x720", "quality 1920x1080"), names(compare(empty, master(ENGLISH, HIGH, MIDDLE)), Change.ADDED));
    }

    @Test
    void segmentsWithoutADuration() {
      String none = "#EXTM3U\n#EXT-X-TARGETDURATION:6\na.ts\nb.ts\n#EXT-X-ENDLIST\n";
      assertEquals(List.of(), differences(none, none));
      assertEquals(List.of("stream Segment duration: 6 s → 0 s", "stream Length: 12 s → 0 s"), differences(vod(6, 6), none));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "0", "9223372036854775807", "9223372036854775808", "99999999999999999999", "1.5", "", "NaN", "0x10"})
    void oddNumbers(String number) {
      String top = master("#EXT-X-VERSION:" + number + "\n", HIGH.replace("6000000", number).replace("BANDWIDTH", "AVERAGE-BANDWIDTH=" + number
          + ",FRAME-RATE=" + number + ",BANDWIDTH").replace("1920x1080", number + "x" + number));
      String media = vod(6, 6).replace("TARGETDURATION:6", "TARGETDURATION:" + number).replaceFirst("EXTINF:6.0", "EXTINF:" + number)
          .replace("#EXT-X-ENDLIST", "#EXT-X-PART-INF:PART-TARGET=" + number + "\n#EXT-X-MEDIA-SEQUENCE:" + number);
      List<Document> odd = stream(STREAM, top, "high.m3u8", media);
      assertEquals(List.of(), words(compare(odd, odd)), "the same is never different");
      for (String other : List.of(vod(6, 6), live("2026-01-01T12:00:00Z", 3))) {
        List<Document> fine = stream(REFERENCE, master(HIGH), "high.m3u8", other);
        assertMirrored(fine, odd);
        assertDoesNotThrow(() -> compare(stream(REFERENCE, other), stream(STREAM, media)));
        assertDoesNotThrow(() -> compare(stream(REFERENCE, media), stream(STREAM, other)));
      }
    }

    /** Three times as long as a target duration that barely fits into a number. */
    @Test
    void aHugeTargetDurationHasNoNegativeEffect() {
      String effect = compare(live(null, 3), live(null, 3).replace("TARGETDURATION:6", "TARGETDURATION:4000000000000000000")).differences()
          .get(0).effect();
      assertFalse(effect != null && effect.contains("-"), effect);
    }

    @Test
    void oneMediaPlaylistForSeveralQualities() {
      String top = master(HIGH, HIGH.replace("6000000", "6200000").replace("mp4a.40.2", "ec-3"), MIDDLE);
      Result r = compare(stream(REFERENCE, top, "high.m3u8", vod(6, 6), "middle.m3u8", vod(6, 6)),
          stream(STREAM, top, "high.m3u8", vod(6, 6) + "#EXT-X-DATERANGE:ID=\"1\"\n", "middle.m3u8", vod(6, 6)));
      assertEquals(2, r.playlists(), "each one counts once");
      assertEquals(1, r.differences().size());
      assertEquals(1, r.differences().get(0).where().size());
      assertFalse(r.differences().get(0).everywhere());
    }

    @Test
    void redirects() {
      String top = master(HIGH, MIDDLE);
      URI asked = URI.create("https://go.example.com/m.m3u8");
      URI at = URI.create("https://edge7.example.com/x/y/m.m3u8");
      List<Document> moved = List.of(new Document(asked, at, top, null),
          new Document(URI.create("https://edge7.example.com/x/y/high.m3u8"), URI.create("https://edge9.example.com/1"), vod(6, 6), null),
          new Document(URI.create("https://edge7.example.com/x/y/middle.m3u8"), URI.create("https://edge9.example.com/1"), vod(6, 6), null));
      List<Document> straight = stream(REFERENCE, top, "high.m3u8", vod(6, 6), "middle.m3u8", vod(6, 6));
      assertEquals(new Result(REFERENCE, 2, List.of(), List.of(), List.of()), compare(straight, moved));
      assertEquals(new Result(asked.toString(), 2, List.of(), List.of(), List.of()), compare(moved, straight), "named as it was given");
    }

    @Test
    void theOtherWayRoundAddedIsRemoved() {
      String other = master(SPANISH, ENGLISH.replace("AUDIO", "SUBTITLES"), LOW, quality("BANDWIDTH=9000000,RESOLUTION=3840x2160," + HEVC, "4k.m3u8"),
          MIDDLE.replace("1280x720", "1024x576").replace("middle", "other"));
      assertMirrored(stream(REFERENCE, master(ENGLISH, HIGH, MIDDLE, LOW)), stream(STREAM, other));
      Result r = compare(master(ENGLISH, HIGH, MIDDLE, LOW), other);
      assertEquals(List.of("audio English", "quality 1280x720", "quality 1920x1080"), names(r, Change.REMOVED));
      assertEquals(List.of("audio Español", "quality 1024x576", "quality 3840x2160", "subtitles English"), names(r, Change.ADDED));
    }
  }

  // ---------------------------------------------------------------- broken samples

  private static final Path SAMPLES = Path.of("site", "samples");
  private static final String[] NUMBERS = {"0", "-1", "7", "3.5", "10000000000", "99999999999999999999", "9223372036854775807", ""};

  private static List<Document> sample(String folder) throws IOException {
    String base = "https://cdn.example.com/" + folder + "/";
    List<Document> all = new ArrayList<>(List.of(new Document(URI.create(base + "master.m3u8"), Files.readString(SAMPLES.resolve(folder)
        .resolve("master.m3u8")))));
    try (Stream<Path> files = Files.list(SAMPLES.resolve(folder))) {
      for (Path f : files.filter(f -> f.toString().endsWith(".m3u8") && !f.endsWith("master.m3u8")).sorted().toList()) {
        all.add(new Document(URI.create(base + f.getFileName()), Files.readString(f)));
      }
    }
    return all;
  }

  /** A few lines are missing, moved, doubled, cut off, from another playlist, or have other numbers. */
  private static String broken(String text, List<String> foreign, Random random) {
    List<String> l = new ArrayList<>(Arrays.asList(text.split("\n", -1)));
    for (int k = 1 + random.nextInt(4); k > 0 && !l.isEmpty(); k--) {
      int i = random.nextInt(l.size());
      String line = l.get(i);
      switch (random.nextInt(9)) {
        case 0 -> l.remove(i);
        case 1 -> l.add(i, line);
        case 2 -> Collections.swap(l, i, random.nextInt(l.size()));
        case 3 -> l.set(i, line.substring(0, random.nextInt(line.length() + 1)));
        case 4 -> l.add(i, foreign.get(random.nextInt(foreign.size())));
        case 5 -> l.set(i, line.replaceFirst("[0-9]+(\\.[0-9]+)?", NUMBERS[random.nextInt(NUMBERS.length)]));
        case 6 -> l.set(i, line.replaceFirst("\"", ""));
        case 7 -> l.set(i, line.replaceFirst("[A-Z-]+=[^,]*,", ""));
        default -> l.set(i, line.replace("avc1", "hvc1").replace("\"en\"", "\"fr\"").replace("6.000", "4.000"));
      }
    }
    return String.join("\n", l);
  }

  /** Everything is compared in both directions, also with the original. A failure says which playlists it needs. */
  @Test
  void brokenSamplesInBothDirections() throws IOException {
    List<List<Document>> samples = new ArrayList<>();
    for (String folder : List.of("stream", "compare/encoder/before", "compare/encoder/after", "compare/cdn/before", "compare/cdn/after")) {
      samples.add(sample(folder));
    }
    List<String> foreign = samples.stream().flatMap(List::stream).flatMap(d -> d.text().lines()).distinct().toList();
    Random random = new Random(20260101);
    Map<String, String> failures = new TreeMap<>();
    int different = 0;
    for (int n = 0; n < 1500; n++) {
      List<Document> a = samples.get(n % samples.size());
      List<Document> b = new ArrayList<>(samples.get(random.nextInt(3) > 0 ? n % samples.size() : random.nextInt(samples.size())));
      for (int i = 0; i < b.size(); i++) {
        Document d = b.get(i);
        int how = random.nextInt(12);
        b.set(i, how < 6 ? new Document(d.requested(), broken(d.text(), foreign, random))
            : how == 6 && i > 0 ? new Document(d.requested(), d.uri(), null, "HTTP 404") : d);
      }
      try {
        assertEquals(List.of(), compare(b, b).differences(), "the same is never different");
        assertMirrored(a, b);
        for (Result r : List.of(compare(a, b), compare(b, a))) {
          different += r.differences().isEmpty() ? 0 : 1;
          for (Difference d : r.differences()) {
            Stream.concat(d.where().stream(), Stream.of(String.valueOf(d.before()), String.valueOf(d.after()))).forEach(
                s -> assertTrue(s.length() <= 121, s));
            assertFalse(String.valueOf(d.before()).equals(d.after()), d.toString());
          }
        }
      } catch (RuntimeException | AssertionError e) {
        failures.putIfAbsent(e.getClass().getSimpleName() + " at " + e.getStackTrace()[0], "run " + n + ": " + e.getMessage() + "\n"
            + b.stream().map(d -> d.requested() + "\n" + d.text()).collect(Collectors.joining("\n")));
      }
    }
    assertEquals(Map.of(), failures);
    assertTrue(different > 2000, "only " + different + " of 3000 had differences");
  }
}
