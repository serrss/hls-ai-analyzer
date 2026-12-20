package ai.hlsanalyzer.validate;

import static ai.hlsanalyzer.testutil.AppleStream.AUDIO;
import static ai.hlsanalyzer.testutil.AppleStream.PICTURES;
import static ai.hlsanalyzer.testutil.AppleStream.PICTURES_HIGH;
import static ai.hlsanalyzer.testutil.AppleStream.SUBTITLES;
import static ai.hlsanalyzer.testutil.AppleStream.V1080;
import static ai.hlsanalyzer.testutil.AppleStream.V1080_HIGH;
import static ai.hlsanalyzer.testutil.AppleStream.V234;
import static ai.hlsanalyzer.testutil.AppleStream.V540;
import static ai.hlsanalyzer.testutil.AppleStream.apple;
import static ai.hlsanalyzer.testutil.AppleStream.problems;
import static ai.hlsanalyzer.testutil.AppleStream.variant;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.AppleStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Each rule for one playlist: what breaks it, and what only just doesn't. */
class AppleRulesTest {

  private static final String MASTER = new AppleStream().text("master.m3u8");
  private static final String HDR_540 = hdr(V540);

  private static Playlist parse(String text) {
    return PlaylistParser.parse(text, URI.create(AppleStream.BASE + "master.m3u8"));
  }

  private static List<String> master(String text) {
    return problems(AppleRules.master(parse(text)));
  }

  /** The correct master playlist with one change. */
  private static List<String> with(String from, String to) {
    assertTrue(MASTER.contains(from), from);
    return master(MASTER.replace(from, to));
  }

  /** The correct master playlist with other variants. */
  private static List<String> variants(String... variants) {
    return master(AppleStream.master(AUDIO, SUBTITLES, String.join("\n", variants), PICTURES, PICTURES_HIGH));
  }

  private static String hdr(String line) {
    return line.replace("RESOLUTION=", "VIDEO-RANGE=PQ,RESOLUTION=");
  }

  private static String sdr(String line) {
    return line.replace("RESOLUTION=", "VIDEO-RANGE=SDR,RESOLUTION=");
  }

  /** @param expected SEVERITY CODE, or empty when nothing is wrong */
  private static void assertProblems(String expected, List<String> actual) {
    assertEquals(expected == null || expected.isEmpty() ? List.of() : List.of(expected.split(" \\+ ")), actual);
  }

  @Test
  void aCorrectMasterPlaylist() {
    assertEquals(List.of(), master(MASTER));
  }

  @Test
  void theSourceAndTheDocumentHaveTheSameCodes() throws IOException {
    Set<String> source = new TreeSet<>();
    for (String file : List.of("validate/AppleRules", "analysis/AppleChecker")) {
      Matcher m = Pattern.compile("\"(APPLE_[A-Z0-9_]+)\"").matcher(Files.readString(Path.of("src/main/java/ai/hlsanalyzer/" + file
          + ".java")));
      while (m.find()) {
        source.add(m.group(1));
      }
    }
    assertEquals(53, source.size(), source.toString());
    assertEquals(source, new TreeSet<>(CheckCatalog.get().all().stream().map(CheckCatalog.Check::code)
        .filter(c -> c.startsWith("APPLE_")).toList()));
  }

  @Nested
  class Variants {

    @Test
    void oneBitrate() {
      assertProblems("ERROR APPLE_ONE_BITRATE", variants(V234));
      assertProblems("ERROR APPLE_ONE_BITRATE", variants(V234, V234.replace("\"aac\"", "\"other\"")));
      assertProblems("", variants(V540, V234));
    }

    @ParameterizedTest
    @CsvSource({"1280x720, WARNING APPLE_TOP_RESOLUTION_ONCE", "1278x719, ''"})
    void theTopResolutionOfHdNeedsTwoVariants(String top, String expected) {
      assertProblems(expected, variants(V540, V234, variant(3_000_000, "avc1.64001f,mp4a.40.2", top, "top.m3u8")));
    }

    @ParameterizedTest
    @CsvSource({"1.0 is 16:9, 960x540, ''", "2.3% off, 960x528, ''", "2.7% off, 960x526, ''", "3.1% off, 960x524, WARNING APPLE_ASPECT_RATIOS_DIFFER",
        "4:3, 720x540, WARNING APPLE_ASPECT_RATIOS_DIFFER", "no size at all, 0x0, ''"})
    void aspectRatios(String what, String resolution, String expected) {
      assertProblems(expected, variants(V540.replace("960x540", resolution), V234, V1080, V1080_HIGH));
    }

    @ParameterizedTest
    @CsvSource({"192000, ''", "192001, INFO APPLE_CELLULAR_VARIANT_MISSING"})
    void aVariantForCellularNetworks(String bandwidth, String expected) {
      assertProblems(expected, with("BANDWIDTH=180000,AVERAGE", "BANDWIDTH=" + bandwidth + ",AVERAGE"));
    }

    @Test
    void audioOnlyVariants() {
      String audio = "#EXT-X-STREAM-INF:BANDWIDTH=128000,AVERAGE-BANDWIDTH=128000,CODECS=\"mp4a.40.2\",AUDIO=\"aac\"\naudio.m3u8";
      assertProblems("WARNING APPLE_AUDIO_ONLY_VARIANT", variants(V540, V234, V1080, V1080_HIGH, audio));
      assertEquals(List.of(), master(AppleStream.master(AUDIO, audio)), "a stream without video, such as radio");
    }

    @Test
    void missingAttributes() {
      assertProblems("ERROR APPLE_ATTRIBUTE_MISSING", with("AVERAGE-BANDWIDTH=2028000,", ""));
      assertProblems("ERROR APPLE_ATTRIBUTE_MISSING", variants(V540.replace("FRAME-RATE=30.000,", ""), V234, V1080, V1080_HIGH));
      List<Finding> both = apple(AppleRules.master(parse(MASTER.replaceAll("AVERAGE-BANDWIDTH=\\d+,|FRAME-RATE=30.000,", ""))));
      assertEquals(List.of("AVERAGE-BANDWIDTH is missing on 4 of 4 variants. Apple requires it.",
          "FRAME-RATE is missing on 4 of 4 variants. Apple requires it."), both.stream().map(Finding::message).toList());
      assertEquals(6, both.get(0).line(), "the first variant");
    }

    @Test
    void scoreOnSomeVariants() {
      assertProblems("ERROR APPLE_SCORE_PARTIAL", variants(V540.replace("BANDWIDTH=2028000,A", "SCORE=2.0,BANDWIDTH=2028000,A"), V234,
          V1080, V1080_HIGH));
      assertEquals(List.of(), master(MASTER.replace("STREAM-INF:BANDWIDTH", "STREAM-INF:SCORE=1.0,BANDWIDTH")));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"59.94 | ''", "60 | ''", "60.000 | ''", "60.001 | ERROR APPLE_FRAME_RATE_TOO_HIGH",
        "120.000 | ERROR APPLE_FRAME_RATE_TOO_HIGH", "90,REQ-VIDEO-LAYOUT=\"CH-STEREO/PROJ-AIV\" | ''",
        "90,REQ-VIDEO-LAYOUT=\"CH-STEREO\" | ERROR APPLE_FRAME_RATE_TOO_HIGH"})
    void frameRates(String rate, String expected) {
      assertProblems(expected, variants(V540.replace("30.000", rate), V234, V1080, V1080_HIGH));
    }

    @ParameterizedTest
    @CsvSource({"3840x2160, 15000000, ''", "3840x2160, 15000001, WARNING APPLE_UHD_BITRATE", "3838x2160, 15000001, ''",
        "3840x1600, 16000000, WARNING APPLE_UHD_BITRATE + WARNING APPLE_ASPECT_RATIOS_DIFFER"})
    void oneUhdVariantForMoreDevices(String resolution, long rate, String expected) {
      List<String> found = variants(V540, V234, variant(rate, "avc1.640033,mp4a.40.2", resolution, "uhd.m3u8"),
          variant(20_000_000, "avc1.640033,mp4a.40.2", resolution, "uhd-high.m3u8"));
      assertEquals(expected == null ? Set.of() : Set.of(expected.split(" \\+ ")).stream().filter(s -> !s.isEmpty())
          .collect(java.util.stream.Collectors.toSet()), Set.copyOf(found));
    }

    @ParameterizedTest
    @CsvSource({"1000000, ''", "999999, INFO APPLE_FIRST_VARIANT", "4000000, ''", "4000001, INFO APPLE_FIRST_VARIANT"})
    void theFirstVariant(long rate, String expected) {
      assertProblems(expected, variants(variant(rate, "avc1.64001f,mp4a.40.2", "768x432", "first.m3u8"), V540, V234));
    }

    @Test
    void theFirstVariantIsFineWhenNoneIsCloser() {
      assertProblems("", variants(V234, V1080, V1080_HIGH));
    }
  }

  @Nested
  class Codecs {

    private List<String> codec(String codec) {
      return variants(V540.replace("avc1.64001f", codec), V234, V1080, V1080_HIGH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"vp09.00.10.08", "vp8", "VP09.00.10.08", "mp4v.20.9", "theora", "vvc1.1.L51"})
    void videoThatAppleDevicesDoNotPlay(String codec) {
      assertProblems("ERROR APPLE_VIDEO_CODEC", codec(codec));
    }

    @ParameterizedTest
    @ValueSource(strings = {"avc1.42001e", "avc1.4d401f", "avc1.58001f", "AVC1.64001F", "hvc1.2.4.L120.B0", "hvc1.1.6.L93.B0",
        "av01.0.05M.08", "av01.0.18M.10"})
    void videoThatTheyPlay(String codec) {
      assertProblems("", codec(codec));
    }

    @ParameterizedTest
    @CsvSource({"avc3.64001f, avc1", "hev1.2.4.L120.B0, hvc1"})
    void parameterSetsInTheSamples(String codec, String instead) {
      List<Finding> f = apple(AppleRules.master(parse(MASTER.replace("\"avc1.64001f,mp4a.40.2\"", "\"" + codec + ",mp4a.40.2\""))));
      assertEquals(List.of("WARNING APPLE_PARAMETER_SETS_IN_SAMPLES"), problems(f));
      assertTrue(f.get(0).message().contains("Use " + instead + " instead"), f.get(0).message());
    }

    @Test
    void codecsOfIFramePlaylistsCountToo() {
      assertProblems("ERROR APPLE_VIDEO_CODEC", with(PICTURES, PICTURES.replace("avc1.64001f", "vp09.00.10.08")));
      assertProblems("ERROR APPLE_LEVEL_TOO_HIGH", with(PICTURES, PICTURES.replace("avc1.64001f", "avc1.640035")));
    }

    @ParameterizedTest
    @CsvSource({"avc1.640034, ", "avc1.640035, 'H.264 level 5.3, above 5.2'", "avc1.64003C, 'H.264 level 6.0, above 5.2'",
        "avc1.6E001F, H.264 in a profile above High", "avc1.F4001F, H.264 in a profile above High", "avc1.42C00D, ",
        "hvc1.2.4.L153.B0, ", "hvc1.2.4.H153.B0, ", "hvc1.2.4.L156.B0, 'HEVC level 5.2, above 5.1'",
        "hvc1.2.4.H180, 'HEVC level 6.0, above 5.1'", "hvc1.A2.4.L120, ", "hvc1.4.10.L120.B0, HEVC in a profile above Main 10",
        "hvc1.6.4.L120.B0, ", "dvh1.05.09, ", "dvh1.05.10, 'Dolby Vision level 10, above 9'", "dvhe.05.13, 'Dolby Vision level 13, above 9'",
        "dav1.10.09, ", "av01.0.18M.10, ", "av01.0.19H.10, 'AV1 level 6.3, above 6.2'", "av01.0.23M.10, 'AV1 level 7.3, above 6.2'"})
    void profilesAndLevels(String codec, String expected) {
      assertEquals(expected, AppleRules.tooHigh(codec));
      assertEquals(expected != null, codec(codec).contains("ERROR APPLE_LEVEL_TOO_HIGH"));
    }

    /** They are wrong, but they don't say a level. */
    @ParameterizedTest
    @ValueSource(strings = {"avc1", "avc1.", "avc1.64", "avc1.zz001f", "avc1.66.30", "hvc1", "hvc1.2", "hvc1.2.4", "hvc1.2.4.L", "hvc1.2.4.Lx",
        "hvc1.x.4.L156", "hvc1..4.L156", "hvc1.2.4..B0", "av01", "av01.x", "av01.0", "av01.0.4", "av01.0.xxM", "dvh1", "dvh1.05", "dvh1.05.x", "mp4a", "", ".", "...",
        "avc1.64003C64003C", "hvc1.2.4.L99999999999"})
    void codecsWithoutAReadableLevel(String codec) {
      assertNull(AppleRules.tooHigh(codec));
      codec(codec).forEach(p -> assertTrue(p.equals("ERROR APPLE_VIDEO_CODEC") || !p.startsWith("ERROR")
          || codec.startsWith("dvh1") && p.equals("ERROR APPLE_VIDEO_RANGE_MISSING"), p)); // Dolby Vision is HDR
    }

    @Test
    void h264ForOlderDevices() {
      String hevc = MASTER.replaceAll("avc1\\.\\w+,", "hvc1.2.4.L120.B0,");
      assertProblems("WARNING APPLE_H264_MISSING", master(hevc));
      assertProblems("", master(hevc.replaceFirst("hvc1.2.4.L120.B0", "avc1.64001f")));
      assertProblems("ERROR APPLE_ATTRIBUTE_MISSING", master(hevc.replaceFirst("CODECS=\"[^\"]+\",", "").replace("AVERAGE-BANDWIDTH=180000,", "")));
    }

    @Test
    void h264ForThePicturesOfOlderDevices() {
      String hevc = MASTER.replaceAll("avc1\\.\\w+\"", "hvc1.2.4.L120.B0\"");
      assertProblems("WARNING APPLE_H264_MISSING", master(hevc));
      assertProblems("", master(hevc.replaceFirst("hvc1.2.4.L120.B0", "mjpg")));
      assertProblems("", master(hevc.replaceFirst("hvc1.2.4.L120.B0", "avc1.64001f")));
    }

    @ParameterizedTest
    @CsvSource({"mp4a.40.2, ''", "mp4a.40.02, ''", "mp4a.40.5, ''", "mp4a.40.05, ''", "mp4a.40.29, ''", "MP4A.40.2, ''",
        "mp4a.40.42, ERROR APPLE_STEREO_AAC_MISSING", "mp4a.40.34, ERROR APPLE_STEREO_AAC_MISSING", "ac-3, ERROR APPLE_STEREO_AAC_MISSING",
        "fLaC, ERROR APPLE_STEREO_AAC_MISSING", "Opus, ERROR APPLE_STEREO_AAC_MISSING", "wvtt, ''"})
    void stereoInAac(String codec, String expected) {
      assertProblems(expected, master(MASTER.replace("mp4a.40.2", codec)));
    }

    @Test
    void aacInOneVariantIsEnough() {
      assertProblems("", variants(V540, V234, V1080.replace("mp4a.40.2", "ac-3"), V1080_HIGH.replace("mp4a.40.2", "ac-3")));
    }

    @Test
    void dolbyDigitalForDevicesWithoutThePlus() {
      assertProblems("WARNING APPLE_AC3_MISSING", variants(V540, V234, V1080, V1080_HIGH.replace("mp4a.40.2", "ec-3")));
      assertProblems("", variants(V540, V234, V1080.replace("mp4a.40.2", "ac-3"), V1080_HIGH.replace("mp4a.40.2", "ec-3")));
    }

    @ParameterizedTest
    @CsvSource({"avc1.640029, ''", "avc1.64002a, WARNING APPLE_LEVEL_ONLY_HIGH"})
    void someH264ForEveryDevice(String codec, String expected) {
      assertProblems(expected, master(MASTER.replaceAll("avc1\\.\\w+,", codec + ",")));
    }

    @ParameterizedTest
    @CsvSource({"hvc1.2.4.L120.B0, ''", "hvc1.2.4.L123.B0, WARNING APPLE_LEVEL_ONLY_HIGH", "hvc1.2.4.H120.B0, WARNING APPLE_LEVEL_ONLY_HIGH",
        "hvc1.2.4, ''"})
    void someHevcForEveryDevice(String codec, String expected) {
      assertProblems(expected, variants(V540, V234, V1080.replace("avc1.640028", codec), V1080_HIGH.replace("avc1.640028", codec)));
    }
  }

  @Nested
  class Hdr {

    private static List<String> all(String... lines) {
      return master(AppleStream.master(AUDIO, SUBTITLES, String.join("\n", lines)));
    }

    @Test
    void besideSdr() {
      assertEquals(List.of(), all(sdr(V540), HDR_540.replace("540.m3u8", "540-hdr.m3u8"), sdr(V234), sdr(PICTURES), sdr(PICTURES_HIGH)));
    }

    @Test
    void theRangeMustBeEverywhere() {
      assertProblems("ERROR APPLE_VIDEO_RANGE_MISSING", all(sdr(V540), HDR_540.replace("540.m3u8", "540-hdr.m3u8"), V234, sdr(PICTURES),
          sdr(PICTURES_HIGH)));
      assertProblems("ERROR APPLE_VIDEO_RANGE_MISSING", all(sdr(V540), HDR_540.replace("540.m3u8", "540-hdr.m3u8"), sdr(V234), PICTURES,
          sdr(PICTURES_HIGH)));
    }

    /** Dolby Vision is always HDR, so the attribute is missing on the variant itself. */
    @Test
    void dolbyVisionWithoutARange() {
      assertProblems("ERROR APPLE_VIDEO_RANGE_MISSING", all(sdr(V540), V540.replace("avc1.64001f", "dvh1.05.03").replace("540.m3u8", "dv.m3u8"),
          sdr(V234), sdr(PICTURES), sdr(PICTURES_HIGH)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PQ", "HLG"})
    void onlyHdr(String range) {
      assertProblems("ERROR APPLE_SDR_MISSING", all(HDR_540.replace("PQ", range), hdr(V234).replace("PQ", range), sdr(PICTURES),
          sdr(PICTURES_HIGH)));
    }

    @Test
    void onlyHdrPictures() {
      assertProblems("ERROR APPLE_SDR_MISSING", all(sdr(V540), sdr(V234), hdr(PICTURES), hdr(PICTURES_HIGH)));
      assertProblems("", all(sdr(V540), sdr(V234), hdr(PICTURES), sdr(PICTURES_HIGH)));
    }

    @ParameterizedTest
    @CsvSource({"30, ''", "29.970, ''", "30.001, WARNING APPLE_HDR_FRAME_RATE", "60, WARNING APPLE_HDR_FRAME_RATE"})
    void hdrWithAFrameRateForEveryDevice(String rate, String expected) {
      assertProblems(expected, all(sdr(V540), HDR_540.replace("540.m3u8", "540-hdr.m3u8").replace("30.000", rate), sdr(V234), sdr(PICTURES),
          sdr(PICTURES_HIGH)));
    }
  }

  @Nested
  class Pictures {

    @Test
    void missing() {
      assertProblems("ERROR APPLE_IFRAMES_MISSING", master(AppleStream.master(AUDIO, SUBTITLES, V540, V234)));
      assertProblems("WARNING APPLE_IFRAMES_ONE_BITRATE", master(AppleStream.master(AUDIO, SUBTITLES, V540, V234, PICTURES)));
      assertProblems("WARNING APPLE_IFRAMES_ONE_BITRATE", master(AppleStream.master(AUDIO, SUBTITLES, V540, V234, PICTURES, PICTURES)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"CODECS=\"avc1.640028\",", "RESOLUTION=1920x1080,"})
    void attributes(String attribute) {
      assertProblems("ERROR APPLE_IFRAME_ATTRIBUTE_MISSING", with(PICTURES_HIGH, PICTURES_HIGH.replace(attribute, "")));
    }
  }

  @Nested
  class Renditions {

    @Test
    void captions() {
      assertProblems("WARNING APPLE_CAPTIONS_MISSING", with(SUBTITLES + "\n", ""));
      assertProblems("", with(SUBTITLES, "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"CC\",LANGUAGE=\"en\",INSTREAM-ID=\"CC1\""));
    }

    @Test
    void languages() {
      List<Finding> f = apple(AppleRules.master(parse(MASTER.replace("LANGUAGE=\"en\",", ""))));
      assertProblems("ERROR APPLE_LANGUAGE_MISSING", problems(f));
      assertTrue(f.get(0).message().contains("2 renditions: \"English\""), f.get(0).message());
      assertProblems("", with(AUDIO, AUDIO + "\n#EXT-X-MEDIA:TYPE=VIDEO,GROUP-ID=\"angles\",NAME=\"Side\",URI=\"side.m3u8\""));
    }

    @ParameterizedTest
    @CsvSource({"public.accessibility.transcribes-spoken-dialog, ERROR APPLE_SDH_INCOMPLETE",
        "public.accessibility.describes-music-and-sound, ERROR APPLE_SDH_INCOMPLETE", "public.easy-to-read, ''", "'', ''"})
    void subtitlesForTheDeaf(String characteristics, String expected) {
      assertProblems(expected, with(AppleStream.DEAF, characteristics));
    }

    @Test
    void onlySubtitlesNeedBothCharacteristics() {
      assertProblems("", with(AUDIO, AUDIO.replace("CHANNELS", "CHARACTERISTICS=\"public.accessibility.transcribes-spoken-dialog\",CHANNELS")));
    }

    @Test
    void whatIsMeantForAccessibilityMustBeSelected() {
      String described = AUDIO.replace("CHANNELS", "CHARACTERISTICS=\"public.accessibility.describes-video\",CHANNELS");
      assertProblems("", with(AUDIO, described));
      assertProblems("ERROR APPLE_ACCESSIBILITY_NOT_SELECTED", with(AUDIO, described.replace("AUTOSELECT=YES,", "")));
      assertProblems("ERROR APPLE_ACCESSIBILITY_NOT_SELECTED", with(AUDIO, described.replace("AUTOSELECT=YES,", "AUTOSELECT=NO,")));
      assertProblems("ERROR APPLE_ACCESSIBILITY_NOT_SELECTED", with(SUBTITLES, SUBTITLES.replace("AUTOSELECT=YES,", "")));
      assertProblems("", with(AUDIO, AUDIO.replace("AUTOSELECT=YES,", "")));
    }

    @Test
    void forcedSubtitles() {
      String forced = SUBTITLES.replace("FORCED=NO,CHARACTERISTICS=\"" + AppleStream.DEAF + "\"", "FORCED=YES");
      assertProblems("", with(SUBTITLES, forced));
      assertProblems("WARNING APPLE_FORCED_NOT_SELECTED", with(SUBTITLES, forced.replace("AUTOSELECT=YES,", "")));
      assertProblems("", with(SUBTITLES, forced.replace("AUTOSELECT=YES,", "").replace("FORCED=YES", "FORCED=NO")));
    }
  }

  @Nested
  class Steering {

    private static final String TAG = "#EXT-X-CONTENT-STEERING:SERVER-URI=\"https://steer.example.com/m\",PATHWAY-ID=\"A\"";
    private static final String STABLE = MASTER.replace("STREAM-INF:BANDWIDTH", "STREAM-INF:STABLE-VARIANT-ID=\"v\",BANDWIDTH")
        .replace("#EXT-X-MEDIA:", "#EXT-X-MEDIA:STABLE-RENDITION-ID=\"r\",");

    @Test
    void firstPathway() {
      assertProblems("", master(STABLE + TAG + "\n"));
      assertProblems("WARNING APPLE_STEERING_PATHWAY_MISSING", master(STABLE + TAG.replace(",PATHWAY-ID=\"A\"", "") + "\n"));
    }

    @Test
    void stableIds() {
      assertProblems("INFO APPLE_STABLE_IDS_MISSING", master(MASTER + TAG + "\n"));
      assertProblems("INFO APPLE_STABLE_IDS_MISSING", master(STABLE.replaceFirst("STABLE-RENDITION-ID=\"r\",", "") + TAG + "\n"));
      assertProblems("", master(STABLE + "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"CC\",LANGUAGE=\"en\",INSTREAM-ID=\"CC1\"\n"
          + TAG + "\n"));
    }
  }

  @Nested
  class OneMediaPlaylist {

    private static final String DATE = "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n";

    private static String live(int segments, double seconds, String tags) {
      return "#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:100\n" + tags
          + ("#EXTINF:" + seconds + ",\na.ts\n").repeat(segments);
    }

    private static List<String> media(String text, String role, String codec) {
      return problems(AppleRules.media(parse(text), role, codec));
    }

    private static List<String> media(String text) {
      return media(text, "variant", null);
    }

    @ParameterizedTest
    @CsvSource({"4, 6, ERROR APPLE_LIVE_WINDOW_SHORT", "5, 600, ERROR APPLE_LIVE_WINDOW_SHORT", "6, 6, WARNING APPLE_LIVE_WINDOW_SHORT",
        "149, 6, WARNING APPLE_LIVE_WINDOW_SHORT", "150, 6, ''", "6, 150, ''", "0, 6, ''"})
    void theWindowOfALiveStream(int segments, double seconds, String expected) {
      assertProblems(expected, media(live(segments, seconds, DATE)));
    }

    @Test
    void subtitlesPicturesAndEventsMayBeShort() {
      assertProblems("", media(live(2, 6, DATE), "subtitles", null));
      assertProblems("", media(live(2, 6, DATE), "iframe", null));
      assertProblems("", media(live(2, 6, DATE + "#EXT-X-PLAYLIST-TYPE:EVENT\n")));
      assertProblems("ERROR APPLE_LIVE_WINDOW_SHORT", media(live(2, 6, DATE), "audio", null));
    }

    /** The length of what was skipped isn't known, but the number of segments is. */
    @Test
    void aDeltaUpdate() {
      assertProblems("", media(live(3, 6, DATE + "#EXT-X-SKIP:SKIPPED-SEGMENTS=3\n")));
      assertProblems("ERROR APPLE_LIVE_WINDOW_SHORT", media(live(3, 6, DATE + "#EXT-X-SKIP:SKIPPED-SEGMENTS=2\n")));
    }

    @Test
    void theDateOfALiveStream() {
      assertProblems("ERROR APPLE_LIVE_DATE_MISSING", media(live(150, 6, "")));
      assertProblems("ERROR APPLE_LIVE_DATE_MISSING", media(live(150, 6, ""), "subtitles", null));
      assertProblems("", media(live(150, 6, "#EXT-X-PLAYLIST-TYPE:VOD\n") + "#EXT-X-ENDLIST\n"));
      assertProblems("", media(live(0, 6, "")));
    }

    @Test
    void theTypeOfARecording() {
      assertProblems("WARNING APPLE_PLAYLIST_TYPE_MISSING", media(live(3, 6, "") + "#EXT-X-ENDLIST\n"));
      assertProblems("", media(live(3, 6, "#EXT-X-PLAYLIST-TYPE:EVENT\n") + "#EXT-X-ENDLIST\n"));
      assertProblems("", media(AppleStream.vod(1_000_000)));
    }

    @Test
    void discontinuities() {
      String cut = live(150, 6, DATE).replaceFirst("a.ts\n", "a.ts\n#EXT-X-DISCONTINUITY\n");
      assertProblems("ERROR APPLE_DISCONTINUITY_SEQUENCE_MISSING", media(cut));
      assertProblems("", media(cut.replace(DATE, DATE + "#EXT-X-DISCONTINUITY-SEQUENCE:0\n")));
      assertProblems("", media(cut.replace(DATE, DATE + "#EXT-X-PLAYLIST-TYPE:VOD\n") + "#EXT-X-ENDLIST\n"));
    }

    @Test
    void codecsThatNeedFragmentedMp4() {
      String vod = AppleStream.vod(1_000_000);
      String mapped = vod.replaceFirst("#EXTINF", "#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF");
      assertProblems("ERROR APPLE_FMP4_REQUIRED", media(vod, "variant", "hvc1.2.4.L120.B0"));
      assertProblems("", media(mapped, "variant", "hvc1.2.4.L120.B0"));
      assertProblems("", media(vod, "variant", null));
      assertProblems("ERROR APPLE_FMP4_REQUIRED", media(mapped.replaceFirst("#EXT-X-MAP.*\n", "").replaceFirst("main.ts\n",
          "main.ts\n#EXT-X-MAP:URI=\"init.mp4\"\n"), "audio", "fLaC"));
    }

    @ParameterizedTest
    @CsvSource({"hvc1.2.4.L120, true", "hev1.2.4.L120, true", "dvh1.05.01, true", "dav1.10.01, true", "av01.0.05M.08, true", "fLaC, true", "alac, true",
        "apac.31.00, true", "mp4a.40.42, true", "mp4a.40.2, false", "avc1.64001f, false", "ac-3, false", "ec-3, false"})
    void whichOnesNeedIt(String codec, boolean needed) {
      assertEquals(needed, AppleRules.needsFmp4(codec));
    }

    private static String lowLatency(int segments, String control, String tags) {
      return live(segments, 6, DATE + "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0" + control
          + "\n#EXT-X-PART-INF:PART-TARGET=1.0\n" + tags);
    }

    @Test
    void deltaUpdatesOfLongPlaylists() {
      assertProblems("", media(lowLatency(20, "", "")).stream().filter(p -> !p.contains("WINDOW")).toList());
      assertProblems("WARNING APPLE_DELTA_UPDATES_MISSING", media(lowLatency(150, "", "")));
      assertProblems("", media(lowLatency(150, ",CAN-SKIP-UNTIL=36.0", "")));
      assertProblems("", media(live(150, 6, DATE)));
    }

    @Test
    void deltaUpdatesWithDateRanges() {
      String range = "#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T00:00:00Z\",DURATION=10\n";
      assertProblems("WARNING APPLE_SKIP_DATERANGES_MISSING", media(lowLatency(150, ",CAN-SKIP-UNTIL=36.0", range)));
      assertProblems("", media(lowLatency(150, ",CAN-SKIP-UNTIL=36.0,CAN-SKIP-DATERANGES=YES", range)));
    }
  }

  @Nested
  class Keys {

    private static final String FAIRPLAY = "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://key\",KEYFORMAT=\"com.apple.streamingkeydelivery\","
        + "KEYFORMATVERSIONS=\"1\"";
    private static final String WIDEVINE = "#EXT-X-KEY:METHOD=SAMPLE-AES-CTR,URI=\"data:text/plain;base64,AAAA\","
        + "KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"";

    private static List<String> keys(String... tags) {
      return problems(AppleRules.media(parse(AppleStream.vod(1_000_000).replaceFirst("#EXTINF", String.join("\n", tags) + "\n#EXTINF")),
          "variant", null));
    }

    @Test
    void keysThatAppleDevicesCanUse() {
      assertProblems("", keys(FAIRPLAY));
      assertProblems("", keys(WIDEVINE, FAIRPLAY));
      assertProblems("", keys("#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\""));
      assertProblems("", keys("#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",KEYFORMAT=\"identity\",IV=0x1"));
      assertProblems("", keys("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"key.bin\""));
      assertProblems("", keys("#EXT-X-KEY:METHOD=NONE"));
    }

    @Test
    void noneOfThem() {
      assertProblems("ERROR APPLE_NO_USABLE_KEY", keys(WIDEVINE));
      assertProblems("ERROR APPLE_NO_USABLE_KEY", keys(WIDEVINE.replace("-CTR", "")));
      assertProblems("ERROR APPLE_NO_USABLE_KEY", keys("#EXT-X-KEY:METHOD=SAMPLE-AES-CTR,URI=\"key.bin\""));
    }

    @Test
    void fairPlay() {
      assertProblems("ERROR APPLE_FAIRPLAY_METHOD", keys(FAIRPLAY.replace("SAMPLE-AES", "AES-128"), "#EXT-X-KEY:METHOD=AES-128,URI=\"k\""));
      assertProblems("ERROR APPLE_NO_USABLE_KEY + ERROR APPLE_FAIRPLAY_METHOD", keys(FAIRPLAY.replace("SAMPLE-AES", "SAMPLE-AES-CTR")));
      assertProblems("WARNING APPLE_FAIRPLAY_IV", keys(FAIRPLAY + ",IV=0x00000000000000000000000000000001"));
    }
  }

  /** Values that nobody should write, but somebody does. */
  @ParameterizedTest
  @ValueSource(strings = {"CODECS=\"\"", "CODECS=\",,\"", "CODECS=\"avc1\"", "CODECS=\"hvc1.2\"", "CODECS=\"av01.x\"", "CODECS=avc1.64001f", "CODECS=",
      "RESOLUTION=0x0", "RESOLUTION=0x1080", "RESOLUTION=1920x0", "RESOLUTION=\"1920x1080\"", "RESOLUTION=99999999999x1", "RESOLUTION=2147483647x2147483647",
      "BANDWIDTH=0", "BANDWIDTH=99999999999999999999", "BANDWIDTH=9223372036854775807", "BANDWIDTH=-1", "BANDWIDTH=\"1000\"", "AVERAGE-BANDWIDTH=0",
      "AVERAGE-BANDWIDTH=9223372036854775807", "FRAME-RATE=abc", "FRAME-RATE=0", "FRAME-RATE=99999999999999999999.9", "FRAME-RATE=NaN", "SCORE=", "VIDEO-RANGE=",
      "VIDEO-RANGE=\"PQ\"", "REQ-VIDEO-LAYOUT=", "HDCP-LEVEL="})
  void absurdValuesAreNoCrash(String attribute) {
    String name = attribute.substring(0, attribute.indexOf('='));
    for (String tag : List.of("#EXT-X-STREAM-INF:" + attribute + "\na.m3u8", "#EXT-X-STREAM-INF:BANDWIDTH=1," + attribute + "\na.m3u8\n" + V540,
        "#EXT-X-I-FRAME-STREAM-INF:" + attribute, "#EXT-X-I-FRAME-STREAM-INF:URI=\"i.m3u8\"," + attribute)) {
      assertNotNull(master("#EXTM3U\n" + tag + "\n"));
    }
    assertNotNull(master(MASTER.replaceAll("(?<=[:,])" + name + "=(\"[^\"]*\"|[^,\n]*)", Matcher.quoteReplacement(attribute))));
  }

  @ParameterizedTest
  @ValueSource(strings = {"#EXT-X-MEDIA:", "#EXT-X-MEDIA:TYPE=", "#EXT-X-MEDIA:TYPE=AUDIO", "#EXT-X-MEDIA:TYPE=SUBTITLES,CHARACTERISTICS=,FORCED=YES",
      "#EXT-X-MEDIA:URI=\"::\"", "#EXT-X-CONTENT-STEERING", "#EXT-X-CONTENT-STEERING:", "#EXT-X-STREAM-INF", "#EXT-X-STREAM-INF:",
      "#EXT-X-I-FRAME-STREAM-INF", "#EXT-X-SESSION-KEY:"})
  void emptyTagsAreNoCrash(String tag) {
    assertNotNull(master("#EXTM3U\n" + tag + "\n"));
    assertNotNull(master(MASTER + tag + "\n"));
  }
}
