package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.AppleStream.AUDIO;
import static ai.hlsanalyzer.testutil.AppleStream.BASE;
import static ai.hlsanalyzer.testutil.AppleStream.SUBTITLES;
import static ai.hlsanalyzer.testutil.AppleStream.V1080;
import static ai.hlsanalyzer.testutil.AppleStream.V234;
import static ai.hlsanalyzer.testutil.AppleStream.V540;
import static ai.hlsanalyzer.testutil.AppleStream.options;
import static ai.hlsanalyzer.testutil.AppleStream.problems;
import static ai.hlsanalyzer.testutil.AppleStream.ranges;
import static ai.hlsanalyzer.testutil.AppleStream.vod;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions.Profile;
import ai.hlsanalyzer.analysis.AnalysisOptions.VariantMode;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.AppleStream;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --profile apple} over a whole stream: what only shows when the playlists are compared. */
class AppleCheckerTest {

  private static final String FAIRPLAY = "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://key\",KEYFORMAT=\"com.apple.streamingkeydelivery\","
      + "KEYFORMATVERSIONS=\"1\"\n";

  private final AppleStream stream = new AppleStream();

  private static AnalysisReport analyze(MapFetcher net, String name, AnalysisOptions options) throws Exception {
    return new Analyzer(net, new SegmentChecker(net, null), options, null).analyze(URI.create(BASE + name));
  }

  private void assertProblems(String... expected) throws Exception {
    assertEquals(List.of(expected), stream.problems());
  }

  private Finding only(String code) throws Exception {
    return Fixtures.single(stream.analyze(options(0)).findings(), code);
  }

  // ---------------------------------------------------------------- correct streams, and the option

  @Test
  void aCorrectStreamHasNoFindingsAtAll() throws Exception {
    AnalysisReport r = stream.analyze(options(0));
    assertEquals(List.of(), r.findings(), Fixtures.describe(r.findings()));
    assertTrue(r.notes().toString().contains("Apple's HLS authoring specification"), r.notes().toString());
  }

  @Test
  void aCorrectLiveStream() throws Exception {
    String live = "#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:7\n"
        + "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n" + "#EXTINF:6,\na.ts\n".repeat(150);
    stream.files().keySet().stream().filter(n -> !n.equals("master.m3u8")).toList().forEach(n -> stream.file(n, n.startsWith("pictures")
        ? live.replace("#EXT-X-MEDIA-", "#EXT-X-I-FRAMES-ONLY\n#EXT-X-MEDIA-") : live));
    assertProblems();
  }

  @Test
  void withoutTheProfileNothingIsSaid() throws Exception {
    stream.file("master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3000000,CODECS=\"vp09.00.10.08\",RESOLUTION=1280x720\n540.m3u8\n");
    for (AnalysisOptions o : List.of(AnalysisOptions.defaults(), new AnalysisOptions(VariantMode.ALL, 0), new AnalysisOptions(VariantMode.ALL, 0,
        1, 0, Profile.NONE))) {
      AnalysisReport r = stream.analyze(o);
      assertEquals(List.of(), problems(r.findings()));
      assertFalse(r.notes().toString().contains("Apple"), r.notes().toString());
    }
    assertTrue(stream.problems().contains("ERROR APPLE_VIDEO_CODEC"));
  }

  @ParameterizedTest
  @EnumSource(VariantMode.class)
  void theProfileLoadsNoOtherPlaylists(VariantMode variants) throws Exception {
    MapFetcher with = stream.net();
    MapFetcher without = stream.net();
    analyze(with, "master.m3u8", new AnalysisOptions(variants, 0, 1, 0, Profile.APPLE));
    analyze(without, "master.m3u8", new AnalysisOptions(variants, 0, 1, 0));
    assertEquals(without.calledUris(), with.calledUris());
  }

  /** What wasn't loaded can't be judged. */
  @ParameterizedTest
  @EnumSource(VariantMode.class)
  void aCorrectStreamIsCorrectInEveryMode(VariantMode variants) throws Exception {
    assertEquals(List.of(), problems(stream.analyze(new AnalysisOptions(variants, 0, 4, 0, Profile.APPLE)).findings()));
  }

  @Test
  void oneMediaPlaylist() throws Exception {
    assertEquals(List.of(), problems(analyze(stream.net(), "540.m3u8", options(0)).findings()));
    stream.change("540.m3u8", "#EXT-X-PLAYLIST-TYPE:VOD\n", "").change("540.m3u8", "TARGETDURATION:6", "TARGETDURATION:10");
    assertEquals(List.of("WARNING APPLE_PLAYLIST_TYPE_MISSING", "WARNING APPLE_TARGET_DURATION"), problems(analyze(stream.net(), "540.m3u8",
        options(0)).findings()).stream().sorted().toList());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "#EXTM3U", "#EXTM3U\n", "<html></html>", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n", "#EXTM3U\n#EXT-X-STREAM-INF:\n",
      "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n540.m3u8\n#EXTINF:6,\na.ts\n"})
  void inputsWithoutContent(String text) throws Exception {
    stream.file("master.m3u8", text);
    assertTrue(stream.analyze(options(1)).status() != null);
  }

  // ---------------------------------------------------------------- target durations

  @Test
  void targetDurations() throws Exception {
    stream.changeMedia("TARGETDURATION:6\n", "TARGETDURATION:10\n");
    assertProblems("WARNING APPLE_TARGET_DURATION");
    stream.change("540.m3u8", "TARGETDURATION:10\n", "TARGETDURATION:6\n");
    assertProblems("ERROR APPLE_TARGET_DURATIONS_DIFFER", "WARNING APPLE_TARGET_DURATION");
    assertTrue(only("APPLE_TARGET_DURATIONS_DIFFER").message().contains("6s, 10s"));
  }

  @Test
  void aMissingTargetDurationIsPassedOver() throws Exception {
    stream.changeMedia("TARGETDURATION:6\n", "TARGETDURATION:10\n");
    for (String name : List.of("540.m3u8", "audio.m3u8")) {
      stream.change(name, "#EXT-X-TARGETDURATION:10\n", "");
    }
    assertTrue(stream.problems().contains("WARNING APPLE_TARGET_DURATION"), stream.problems().toString());
  }

  @Test
  void audioMustHaveTheTargetDurationOfTheVideo() throws Exception {
    stream.change("audio.m3u8", "TARGETDURATION:6\n", "TARGETDURATION:7\n");
    assertProblems("ERROR APPLE_TARGET_DURATIONS_DIFFER", "WARNING APPLE_TARGET_DURATION");
  }

  /** In a recording, subtitles may have longer segments. In a live stream they may not. */
  @Test
  void subtitlesOfALiveStream() throws Exception {
    String live = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n" + "#EXTINF:6,\na.ts\n".repeat(150);
    stream.files().keySet().stream().filter(n -> !n.equals("master.m3u8")).toList().forEach(n -> stream.file(n, live));
    assertProblems();
    stream.change("subs.m3u8", "TARGETDURATION:6", "TARGETDURATION:12");
    assertProblems("ERROR APPLE_TARGET_DURATIONS_DIFFER");
    assertTrue(only("APPLE_TARGET_DURATIONS_DIFFER").reference().endsWith("5.6 and 6.11"));
  }

  // ---------------------------------------------------------------- independent segments

  @Test
  void independentSegments() throws Exception {
    stream.change("master.m3u8", "#EXT-X-INDEPENDENT-SEGMENTS\n", "");
    assertProblems("ERROR APPLE_INDEPENDENT_SEGMENTS_MISSING");
    stream.changeMedia("#EXT-X-PLAYLIST-TYPE", "#EXT-X-INDEPENDENT-SEGMENTS\n#EXT-X-PLAYLIST-TYPE");
    assertProblems("WARNING APPLE_INDEPENDENT_SEGMENTS_MISSING");
    stream.change("234.m3u8", "#EXT-X-INDEPENDENT-SEGMENTS\n", "");
    assertProblems("ERROR APPLE_INDEPENDENT_SEGMENTS_MISSING");
    stream.change("234.m3u8", "#EXT-X-PLAYLIST-TYPE", "#EXT-X-INDEPENDENT-SEGMENTS\n#EXT-X-PLAYLIST-TYPE")
        .change("audio.m3u8", "#EXT-X-INDEPENDENT-SEGMENTS\n", "");
    assertProblems("WARNING APPLE_INDEPENDENT_SEGMENTS_MISSING");
  }

  // ---------------------------------------------------------------- bitrates

  @Nested
  class Bitrates {

    @ParameterizedTest
    @CsvSource({"AVERAGE-BANDWIDTH, 1843636, ''", "AVERAGE-BANDWIDTH, 1843637, ''", "AVERAGE-BANDWIDTH, 1843000, 1.26", "AVERAGE-BANDWIDTH, 2253333, ''",
        "AVERAGE-BANDWIDTH, 2253400, 1.26", "BANDWIDTH, 1843000, 1.27", "BANDWIDTH, 2253333, ''", "BANDWIDTH, 2253400, 1.27"})
    void tenPercent(String attribute, long declared, String rule) throws Exception {
      String separator = attribute.equals("BANDWIDTH") ? ":" : ",";
      // 1843636.4 and 2253333.3 are exactly 10% away from the real 2028000
      stream.change("master.m3u8", separator + attribute + "=2028000", separator + attribute + "=" + declared);
      List<Finding> f = AppleStream.apple(stream.analyze(options(0)).findings());
      if (declared == 1843636 || rule == null || rule.isEmpty()) {
        assertEquals(declared == 1843636 ? 1 : 0, f.size(), Fixtures.describe(f));
      } else {
        assertEquals(List.of("ERROR APPLE_BANDWIDTH_INACCURATE"), problems(f));
        assertTrue(f.get(0).reference().endsWith(" " + rule), f.get(0).reference());
        assertTrue(f.get(0).message().startsWith(attribute + " is more than 10% off on 1 of 4 variants."), f.get(0).message());
        assertEquals(6, f.get(0).line());
      }
    }

    /** The first segment has three times the bitrate of the others, so the peak is twice the average. */
    @ParameterizedTest
    @CsvSource({"4000000, ''", "4000001, WARNING APPLE_PEAK_TOO_HIGH"})
    void twiceTheAverage(long bandwidth, String expected) throws Exception {
      stream.file("540.m3u8", ranges(6, 1_404_000, 1_404_000 + 1_458_000, 1_404_000, 1_404_000 - 1_458_000 + 1_458_000))
          .change("master.m3u8", "BANDWIDTH=2028000,AVERAGE-BANDWIDTH=2028000", "BANDWIDTH=" + bandwidth + ",AVERAGE-BANDWIDTH=2000000");
      List<String> found = stream.problems();
      assertEquals(expected == null || expected.isEmpty() ? 0 : 1, found.stream().filter("WARNING APPLE_PEAK_TOO_HIGH"::equals).count(), found.toString());
    }

    @Test
    void aPeakIsFoundInTheMiddle() throws Exception {
      stream.file("540.m3u8", ranges(6, 1_000_000, 2_700_000, 1_000_000, 1_000_000));
      assertProblems("ERROR APPLE_BANDWIDTH_INACCURATE");
      assertTrue(only("APPLE_BANDWIDTH_INACCURATE").message().contains("a peak of 3728 kbit/s"), only("APPLE_BANDWIDTH_INACCURATE").message());
      stream.change("master.m3u8", "BANDWIDTH=2028000,A", "BANDWIDTH=3728000,A");
      assertProblems();
    }

    /** The rendition without a URI is in the video already, and nobody plays two renditions at once. */
    @Test
    void audioInsideTheVideoIsNotAddedAgain() throws Exception {
      stream.change("master.m3u8", AUDIO, AUDIO.replace(",URI=\"audio.m3u8\"", "") + "\n" + AUDIO.replace("English", "Deutsch")
          .replace("\"en\"", "\"de\"").replace("DEFAULT=YES", "DEFAULT=NO"));
      for (long rate : List.of(2_028_000, 180_000, 4_128_000, 6_128_000)) {
        stream.file(List.of("540.m3u8", "234.m3u8", "1080.m3u8", "1080-high.m3u8").get(List.of(2_028_000L, 180_000L, 4_128_000L, 6_128_000L)
            .indexOf(rate)), vod(rate));
      }
      assertProblems();
    }

    @Test
    void theMostDemandingRenditionCounts() throws Exception {
      stream.change("master.m3u8", AUDIO, AUDIO + "\n" + AUDIO.replace("English", "Deutsch").replace("\"en\"", "\"de\"").replace("DEFAULT=YES",
          "DEFAULT=NO").replace("audio.m3u8", "audio-de.m3u8")).file("audio-de.m3u8", vod(64_000));
      assertProblems();
      stream.file("audio-de.m3u8", vod(1_128_000));
      List<String> found = stream.problems();
      assertEquals(List.of("ERROR APPLE_BANDWIDTH_INACCURATE", "ERROR APPLE_BANDWIDTH_INACCURATE"), found);
    }

    @ParameterizedTest
    @ValueSource(strings = {"540.m3u8", "audio.m3u8"})
    void unknownSizes(String name) throws Exception {
      stream.change("master.m3u8", "=2028000", "=900000").change(name, stream.text(name), stream.text(name).replaceAll("#EXT-X-BYTERANGE.*\n", ""));
      assertEquals(List.of(), stream.problems(), "900 kbit/s is wrong, but that can't be seen");
    }

    @Test
    void audioThatCouldNotBeLoaded() throws Exception {
      stream.change("master.m3u8", "=2028000", "=900000").files().remove("audio.m3u8");
      assertProblems();
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-PLAYLIST-TYPE:EVENT\n", ""})
    void eventsAndLiveStreamsAreNotJudged(String type) throws Exception {
      stream.change("master.m3u8", "BANDWIDTH=2028000,AVERAGE-BANDWIDTH=2028000", "BANDWIDTH=5000000,AVERAGE-BANDWIDTH=900000");
      stream.changeMedia("#EXT-X-PLAYLIST-TYPE:VOD\n", type).changeMedia("#EXT-X-ENDLIST\n", "");
      assertTrue(stream.problems().stream().noneMatch(p -> p.contains("BANDWIDTH") || p.contains("PEAK")), stream.problems().toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"BANDWIDTH=0,AVERAGE-BANDWIDTH=0", "BANDWIDTH=99999999999999999999,AVERAGE-BANDWIDTH=abc", "BANDWIDTH=,AVERAGE-BANDWIDTH="})
    void unusableValues(String attributes) throws Exception {
      stream.change("master.m3u8", "BANDWIDTH=2028000,AVERAGE-BANDWIDTH=2028000", attributes);
      assertTrue(stream.problems().stream().noneMatch(p -> p.contains("INACCURATE") || p.contains("PEAK")), stream.problems().toString());
    }
  }

  // ---------------------------------------------------------------- copy protection

  /** @param level the HDCP-LEVEL of the variant with {@code resolution}, or empty */
  @ParameterizedTest
  @CsvSource({"960x540, '', ''", "1278x719, '', ''", "1280x720, '', WARNING", "1280x720, NONE, WARNING", "1280x720, TYPE-0, ''", "1920x1080, TYPE-0, ''",
      "1920x1080, TYPE-1, ''", "1924x1082, TYPE-0, WARNING", "3840x2160, TYPE-0, WARNING", "3840x2160, TYPE-1, ''", "3840x2160, '', WARNING"})
  void hdcpLevels(String resolution, String level, String expected) throws Exception {
    String variant = V540.replace("960x540", resolution + (level == null || level.isEmpty() ? "" : ",HDCP-LEVEL=" + level));
    stream.change("master.m3u8", "\n" + V1080 + "\n", "\n").change("master.m3u8", AppleStream.V1080_HIGH + "\n", "").change("master.m3u8", V540, variant);
    assertEquals(0, hdcp().size(), "not protected");
    stream.change("540.m3u8", "#EXTINF", FAIRPLAY + "#EXTINF");
    assertEquals(expected == null || expected.isEmpty() ? List.of() : List.of("WARNING APPLE_HDCP_LEVEL"), hdcp());
  }

  private List<String> hdcp() throws Exception {
    return stream.problems().stream().filter(p -> p.contains("HDCP")).toList();
  }

  @Test
  void fairPlayInASessionKey() throws Exception {
    stream.change("master.m3u8", AUDIO, FAIRPLAY.replace("EXT-X-KEY", "EXT-X-SESSION-KEY") + AUDIO);
    assertEquals(List.of("WARNING APPLE_HDCP_LEVEL"), hdcp());
    assertTrue(only("APPLE_HDCP_LEVEL").message().startsWith("2 protected variants have"), only("APPLE_HDCP_LEVEL").message());
  }

  // ---------------------------------------------------------------- containers

  @Test
  void codecsForFragmentedMp4() throws Exception {
    stream.change("master.m3u8", "avc1.640028,mp4a.40.2", "hvc1.2.4.L120.B0,mp4a.40.2");
    assertProblems("ERROR APPLE_FMP4_REQUIRED");
    Finding f = only("APPLE_FMP4_REQUIRED");
    assertEquals(BASE + "1080.m3u8", f.source());
    assertEquals(List.of(BASE + "1080-high.m3u8"), f.alsoIn());
  }

  /** The audio codec of a variant is the one in its audio playlist, not in the video. */
  @Test
  void audioCodecsForFragmentedMp4() throws Exception {
    String lossless = AUDIO.replace("\"aac\"", "\"flac\"").replace("audio.m3u8", "flac.m3u8");
    stream.change("master.m3u8", AUDIO, AUDIO + "\n" + lossless).change("master.m3u8", V540, V540.replace("mp4a.40.2", "fLaC").replace("\"aac\"",
        "\"flac\"")).file("flac.m3u8", vod(128_000));
    assertProblems("ERROR APPLE_FMP4_REQUIRED");
    assertEquals(BASE + "flac.m3u8", only("APPLE_FMP4_REQUIRED").source());
    stream.change("flac.m3u8", "#EXT-X-PLAYLIST-TYPE", "#EXT-X-MAP:URI=\"init.mp4\"\n#EXT-X-PLAYLIST-TYPE");
    assertProblems();
  }

  @Test
  void losslessAudioInsideTheVideo() throws Exception {
    stream.change("master.m3u8", V540, V540.replace("mp4a.40.2", "fLaC").replace(",AUDIO=\"aac\"", "")).file("540.m3u8", vod(2_028_000));
    assertProblems("ERROR APPLE_FMP4_REQUIRED");
  }

  // ---------------------------------------------------------------- size

  @Test
  void thousandsOfVariantsAndRenditions() throws Exception {
    StringBuilder s = new StringBuilder("#EXTM3U\n");
    for (int i = 0; i < 20_000; i++) {
      s.append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"g").append(i).append("\",NAME=\"n").append(i).append("\",URI=\"a").append(i).append(".m3u8\"\n")
          .append("#EXT-X-STREAM-INF:BANDWIDTH=").append(100_000 + i).append(",RESOLUTION=").append(100 + i).append("x100,CODECS=\"hvc1.2.4.L")
          .append(i % 200).append(",c").append(i).append("\",AUDIO=\"g").append(i).append("\"\nv").append(i).append(".m3u8\n")
          .append("#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,URI=\"i").append(i).append(".m3u8\"\n");
    }
    stream.file("master.m3u8", s.toString());
    for (int i = 0; i < 500; i++) {
      stream.file("v" + i + ".m3u8", vod(100_000));
    }
    List<Finding> f = assertTimeoutPreemptively(TimeLimit.seconds(30), () -> stream.analyze(options(0)).findings());
    assertTrue(problems(f).contains("ERROR APPLE_LANGUAGE_MISSING"));
    f.forEach(x -> assertTrue(x.message().length() < 2_500, x.code()));
  }

  @Test
  void aCodecsAttributeOfAMegabyte() throws Exception {
    stream.change("master.m3u8", "avc1.64001f,mp4a.40.2", "avc1.64001f,".repeat(90_000) + "mp4a.40.2");
    assertTimeoutPreemptively(TimeLimit.seconds(30), () -> assertProblems());
  }

  @Test
  void variantsInAnyOrderGiveTheSameFindings() throws Exception {
    stream.file("master.m3u8", AppleStream.master(V1080, V234, SUBTITLES, V540, AUDIO));
    assertProblems("ERROR APPLE_IFRAMES_MISSING", "WARNING APPLE_TOP_RESOLUTION_ONCE", "INFO APPLE_FIRST_VARIANT");
  }
}
