package ai.hlsanalyzer.players;

import static ai.hlsanalyzer.players.SmallStream.COMMON;
import static ai.hlsanalyzer.players.SmallStream.quality;
import static ai.hlsanalyzer.players.SmallStream.rendition;
import static ai.hlsanalyzer.players.SmallStream.segment;
import static ai.hlsanalyzer.players.SmallStream.segments;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.players.PlayerReport.Kind;
import ai.hlsanalyzer.players.PlayerReport.Plays;
import ai.hlsanalyzer.players.Players.Wanted;
import ai.hlsanalyzer.probe.Captions;
import ai.hlsanalyzer.probe.Container;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --players}: which players are asked, and how the answers about the parts of a stream become one. The rules are in {@link KnownPlayersTest}. */
class PlayersTest {

  private static final String HEVC = "hvc1.2.4.L123.B0";
  private static final String KEY = "#EXT-X-KEY:METHOD=";
  private static final String WIDEVINE = KEY + "SAMPLE-AES,URI=\"data:text/plain;base64,AAAA\",KEYFORMAT=\"com.widevine\"";
  private static final String FAIRPLAY = KEY + "SAMPLE-AES,URI=\"skd://key\",KEYFORMAT=\"com.apple.streamingkeydelivery\"";
  private static final String PLAYREADY = KEY + "SAMPLE-AES,URI=\"data:text/plain;base64,AAAA\",KEYFORMAT=\"com.microsoft.playready\"";
  private static final String OTHER = KEY + "SAMPLE-AES,URI=\"key\",KEYFORMAT=\"com.example.drm\"";

  // ---------------------------------------------------------------- which players

  @Nested
  class Choosing {

    private static String ids(String list) {
      return Players.wanted(list).stream().map(w -> w.id() + (w.year() == null ? "" : ":" + w.year()) + (w.required() ? "!" : "")).collect(Collectors.joining(" "));
    }

    /** In the order of the list. The exclamation mark says that it is a mistake when that player can't play the stream. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        hls.js                       | hls.js!
        tizen,hls.js                 | tizen! hls.js!
        ' HLS.js , Apple,tizen:2019' | hls.js! apple! tizen:2019!
        webos:2014,tizen:2015        | webos:2014! tizen:2015!
        webos:2026,tizen:2026        | webos:2026! tizen:2026!
        hls.js,hls.js,HLS.JS         | hls.js!
        all                          | hls.js shaka video.js apple android cast webos tizen
        ALL,all                      | hls.js shaka video.js apple android cast webos tizen
        all,tizen:2019               | hls.js shaka video.js apple android cast webos tizen:2019!
        apple,all,webos              | hls.js shaka video.js apple! android cast webos! tizen
        """)
    void byName(String list, String wanted) {
      assertEquals(wanted, ids(list));
    }

    /** A model year is the oldest that has to play it, so with two of them both have to. */
    @ParameterizedTest
    @ValueSource(strings = {"tizen:2019,tizen:2022", "tizen:2022,tizen:2019", "tizen,tizen:2019", "tizen:2019,tizen", "all,tizen:2019,tizen:2022"})
    void aTvWithTwoYears(String list) {
      assertTrue(Players.wanted(list).contains(new Wanted("tizen", 2019, true)), ids(list));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
        vlc           | there is no player "vlc". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all
        hlsjs         | there is no player "hlsjs". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all
        ~~            | there is no player "". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all
        hls.js,       | there is no player "". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all
        hls.js apple  | there is no player "hls.js apple". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all
        all:2019      | there is no player "all". Known are hls.js, shaka, video.js, apple, android, cast, webos, tizen and all
        hls.js:1.7    | hls.js has no model years. Only webos and tizen have them
        android:2020  | android has no model years. Only webos and tizen have them
        tizen:        | the model year of tizen has to be from 2015 to 2026
        tizen:2014    | the model year of tizen has to be from 2015 to 2026
        tizen:2027    | the model year of tizen has to be from 2015 to 2026
        tizen:5.0     | the model year of tizen has to be from 2015 to 2026
        tizen:-2019   | the model year of tizen has to be from 2015 to 2026
        tizen:20190   | the model year of tizen has to be from 2015 to 2026
        tizen:2019:1  | the model year of tizen has to be from 2015 to 2026
        webos:2013    | the model year of webos has to be from 2014 to 2026
        webos:2027    | the model year of webos has to be from 2014 to 2026
        """)
    void whatIsNoPlayer(String list, String message) {
      assertEquals(message, assertThrows(IllegalArgumentException.class, () -> Players.wanted(list)).getMessage());
    }

    @Test
    void theReportsAreInTheOrderOfTheList() {
      List<PlayerReport> reports = SmallStream.of("ts", COMMON).ask("webos:2020,shaka,tizen");
      assertEquals(List.of("webos", "shaka", "tizen"), reports.stream().map(PlayerReport::id).toList());
      assertEquals(List.of("LG webOS TV (2020)", "Shaka Player 5.4", "Samsung Tizen TV"), Players.rows(reports).stream().map(r -> r.get(0)).toList());
      assertEquals(List.of("yes", "yes", "yes, from 2015"), Players.rows(reports).stream().map(r -> r.get(1)).toList());
    }
  }

  // ---------------------------------------------------------------- several qualities

  @Nested
  class SeveralQualities {

    /** With sound that Video.js doesn't play in one, two or all of three. */
    private static SmallStream dolby(int... withIt) {
      List<Integer> dolby = IntStream.of(withIt).boxed().toList();
      String[] qualities = IntStream.rangeClosed(1, 3).mapToObj(i -> quality("avc1.64001f," + (dolby.contains(i) ? "ec-3" : "mp4a.40.2"), i + ".m3u8"))
          .toArray(String[]::new);
      return SmallStream.master(qualities).with("1.m3u8", segments("ts")).with("2.m3u8", segments("ts")).with("3.m3u8", segments("ts"));
    }

    @Test
    void someOfThemDontPlay() {
      assertEquals("yes", dolby().answer("video.js"));
      assertEquals("partly", dolby(3).answer("video.js"));
      assertEquals(List.of("1 of 3 qualities doesn't play: E-AC-3 in MPEG-TS isn't supported."), dolby(3).points("video.js"));
      assertEquals("partly", dolby(1, 3).answer("video.js"));
      assertEquals(List.of("2 of 3 qualities don't play: E-AC-3 in MPEG-TS isn't supported."), dolby(1, 3).points("video.js"));
      assertEquals("no", dolby(1, 2, 3).answer("video.js"));
      assertEquals(List.of("E-AC-3 in MPEG-TS isn't supported."), dolby(1, 2, 3).points("video.js"));
    }

    @Test
    void someOfThemDependOnTheDevice() {
      assertEquals("yes", dolby(3).answer("android"), "two of them play for sure");
      assertEquals(List.of("E-AC-3 depends on the device (1 of 3 qualities)."), dolby(3).points("android"));
      assertEquals("maybe", dolby(1, 2, 3).answer("android"));
      assertEquals(List.of("E-AC-3 depends on the device."), dolby(1, 2, 3).points("android"));
    }

    /** Somebody who corrects one of them wants to know the next. */
    @Test
    void allReasonsAreNamed() {
      SmallStream s = SmallStream.of("ts", HEVC + ",ec-3", "#EXT-X-MAP:URI=\"init.ts\"", KEY + "SAMPLE-AES,URI=\"key\"");
      assertEquals(List.of("HEVC in MPEG-TS isn't supported.", "E-AC-3 in MPEG-TS isn't supported.", "SAMPLE-AES with an identity key isn't supported.",
          "EXT-X-MAP with MPEG-TS isn't supported."), s.points("video.js"));
    }

    /** Nobody can use advice about a stream that doesn't play. */
    @Test
    void nothingElseIsSaidWhenItDoesntPlay() {
      SmallStream s = SmallStream.master("#EXT-X-VERSION:12", "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1000,URI=\"i.m3u8\"", "#EXT-X-START:TIME-OFFSET=2",
          quality("dvh1.05.03", "video.m3u8"))
          .with("video.m3u8", segments("m4s"));
      assertEquals(List.of("HLS version 12 isn't supported, only versions up to 10."), s.points("tizen"));
    }

    /** A playlist that couldn't be loaded isn't known, but CODECS still says something about it. */
    @Test
    void aPlaylistThatIsMissing() {
      SmallStream s = SmallStream.master(quality(HEVC, "video.m3u8"));
      assertEquals("maybe maybe maybe yes maybe maybe 2015 2015", s.answers());
      assertEquals("maybe maybe maybe maybe maybe maybe maybe-2014 maybe-2015", SmallStream.master(quality("mhm1.0x0D", "sound.m3u8")).answers());
      assertEquals("yes yes yes yes yes yes 2014 2015", SmallStream.master(quality(COMMON, "http://[")).answers());
    }

    @Test
    void theSamePlaylistTwice() {
      SmallStream s = SmallStream.master(quality(COMMON, "video.m3u8"), quality(HEVC, "video.m3u8")).with("video.m3u8", segments("ts"));
      assertEquals(List.of("1 of 2 qualities doesn't play: HEVC in MPEG-TS isn't supported."), s.points("apple"));
    }

    @Test
    void aMediaPlaylistAlone() {
      SegmentReport common = segment("mpegts", List.of("h264", "aac"));
      assertEquals("yes yes yes yes yes yes 2014 2015", SmallStream.alone(segments("ts")).read("master.m3u8", common).answers());
      assertEquals("maybe maybe maybe maybe maybe maybe maybe-2014 maybe-2015", SmallStream.alone(segments("ts")).answers(), "it can have any codec");
      assertEquals("maybe maybe maybe maybe maybe maybe maybe-2020 no", SmallStream.alone(segments("m4s", KEY + "AES-128,URI=\"key\"")).answers());
      assertEquals(List.of("HEVC in MPEG-TS isn't supported."), SmallStream.alone(segments("ts")).read("master.m3u8", segment("mpegts", List.of("hevc", "aac")))
          .points("cast"));
    }

    /** A segment that isn't there needs nothing. */
    @Test
    void segmentsThatAreMissingOnPurpose() {
      SmallStream s = SmallStream.of("ts", COMMON).with("video.m3u8", "#EXTINF:6,", "1.ts", "#EXT-X-GAP", "#EXTINF:0.01,", "missing.mp4", "#EXTINF:6,", "2.ts");
      assertEquals("yes yes yes yes yes yes 2014 2015", s.answers());
    }
  }

  // ---------------------------------------------------------------- several keys

  @Nested
  class SeveralKeys {

    /** Each segment has a key for each system, and a player needs one of them. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        Widevine and FairPlay  | yes yes yes yes yes yes no 2017
        FairPlay and PlayReady | maybe maybe maybe yes maybe no no 2017
        Widevine and PlayReady | maybe maybe maybe no yes yes no 2017
        all three              | yes yes yes yes yes yes no 2017
        """)
    void ofSeveralSystems(String systems, String answers) {
      List<String> keys = systems.equals("all three") ? List.of(PLAYREADY, FAIRPLAY, WIDEVINE)
          : List.of(systems.split(" and ")).stream().map(s -> s.equals("Widevine") ? WIDEVINE : s.equals("FairPlay") ? FAIRPLAY : PLAYREADY).toList();
      assertEquals(answers, SmallStream.of("m4s", COMMON, keys.toArray(String[]::new)).answers());
    }

    @Test
    void noneOfThemIsKnown() {
      SmallStream s = SmallStream.of("m4s", COMMON, WIDEVINE, FAIRPLAY, PLAYREADY);
      assertEquals(List.of("None of the key systems is supported (Widevine, FairPlay, PlayReady)."), s.points("webos", Kind.NOT_PLAYED));
      assertEquals(List.of("None of the key systems is supported (FairPlay, PlayReady)."), SmallStream.of("m4s", COMMON, FAIRPLAY, PLAYREADY).points("cast"));
    }

    /** A player leaves out what it doesn't know, so that only matters when there is nothing else. */
    @Test
    void aSystemThatNobodyKnows() {
      assertEquals(SmallStream.of("m4s", COMMON, WIDEVINE).answers(), SmallStream.of("m4s", COMMON, OTHER, WIDEVINE).answers());
      assertEquals(SmallStream.of("m4s", COMMON, WIDEVINE).points("webos"), SmallStream.of("m4s", COMMON, WIDEVINE, OTHER).points("webos"));
      SmallStream alone = SmallStream.of("m4s", COMMON, OTHER);
      assertEquals("maybe maybe maybe maybe maybe maybe maybe-2020 maybe-2017", alone.answers());
      assertEquals(List.of("Its documentation on HLS doesn't mention the key format com.example.drm in fMP4."), alone.points("apple"));
    }

    /** Some segments with one key and others with another: a player needs both. */
    @Test
    void anotherKindInTheMiddle() {
      String aes = KEY + "AES-128,URI=\"key\"";
      SmallStream s = SmallStream.of("ts", COMMON).with("video.m3u8", aes, "#EXTINF:6,", "1.ts", KEY + "NONE", "#EXTINF:6,", "2.ts", KEY + "SAMPLE-AES,URI=\"key\"",
          "#EXTINF:6,", "3.ts");
      assertEquals("yes no no maybe no maybe no 2017", s.answers());
      assertEquals(List.of("SAMPLE-AES with an identity key isn't supported."), s.points("android"));
    }

    /** With the best of what the documentation says, as for the codecs of such a file. */
    @Test
    void inAContainerThatNobodyKnows() {
      SmallStream s = SmallStream.of("bin", COMMON, KEY + "AES-128,URI=\"key\"");
      assertEquals("yes yes yes yes yes yes 2014 2015", s.answers());
      assertEquals(List.of(), s.points("tizen", Kind.NOT_PLAYED), "nothing says that these files are fMP4");
      assertEquals(List.of(), SmallStream.of("bin", COMMON, KEY + "SAMPLE-AES,URI=\"key\"").points("hls.js", Kind.NOT_PLAYED));
      assertEquals("yes, from 2017", SmallStream.of("bin", COMMON, WIDEVINE).one("tizen").verdict());
      assertEquals("yes", SmallStream.of("bin", COMMON, WIDEVINE, FAIRPLAY).answer("hls.js"));
      assertEquals(List.of("FairPlay isn't supported."), SmallStream.of("bin", COMMON, FAIRPLAY).points("tizen"));
      assertEquals(List.of("None of the key systems is supported (Widevine, PlayReady)."), SmallStream.of("bin", COMMON, WIDEVINE, PLAYREADY).points("webos"));
      assertEquals(List.of("Its documentation on HLS doesn't mention the key format com.example.drm."), SmallStream.of("bin", COMMON, OTHER).points("apple"));
    }
  }

  // ---------------------------------------------------------------- sound

  @Nested
  class Sound {

    private static final String VIDEO = "avc1.64001f";

    /** Two languages in one group: a player needs one of them to play the quality. */
    @Test
    void oneTrackOfSeveral() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "en.m3u8"), rendition("AUDIO", "a", "Deutsch", "de.m3u8"),
          quality(VIDEO, "video.m3u8", "AUDIO=\"a\""))
          .with("video.m3u8", segments("ts")).with("en.m3u8", segments("aac")).with("de.m3u8", segments("ec3"));
      assertEquals("partly", s.answer("hls.js"));
      assertEquals(List.of("1 of 2 sound tracks doesn't play: packed E-AC-3 isn't supported."), s.points("hls.js"));
      assertEquals("yes", s.answer("apple"));
      assertEquals("no", s.with("en.m3u8", segments("ec3")).answer("hls.js"));
      assertEquals(List.of("Packed E-AC-3 isn't supported."), s.points("hls.js"));
    }

    /** Usual: the same pictures with stereo and with surround sound, each as a quality with a group of its own. */
    @Test
    void groupsThatDontPlay() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "stereo", "English", "stereo.m3u8"), rendition("AUDIO", "dolby", "English", "dolby.m3u8"),
          quality(VIDEO + ",mp4a.40.2", "video.m3u8", "AUDIO=\"stereo\""), quality(VIDEO + ",ec-3", "video.m3u8", "AUDIO=\"dolby\""))
          .with("video.m3u8", segments("ts")).with("stereo.m3u8", segments("ts")).with("dolby.m3u8", segments("ts"));
      assertEquals("partly yes partly yes yes yes 2018 2017", s.answers());
      assertEquals(List.of("1 of 2 qualities doesn't play: E-AC-3 in MPEG-TS isn't supported."), s.points("hls.js"));
      assertEquals(List.of("E-AC-3 depends on the browser (1 of 2 qualities)."), s.points("shaka"));
    }

    /** The first track is in the files of the video, so the quality plays without the other one. */
    @Test
    void soundInTheFilesOfTheVideo() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "Stereo", null) + ",DEFAULT=YES", rendition("AUDIO", "a", "Surround", "dolby.m3u8"),
          quality(VIDEO + ",mp4a.40.2,ec-3", "video.m3u8", "AUDIO=\"a\"")).with("video.m3u8", segments("ts")).with("dolby.m3u8", segments("ec3"));
      assertEquals("partly", s.answer("hls.js"), s.points("hls.js").toString());
      assertEquals("yes", SmallStream.master(rendition("AUDIO", "a", "Stereo", null), quality(COMMON, "video.m3u8", "AUDIO=\"a\""))
          .with("video.m3u8", segments("ts")).answer("hls.js"));
    }

    /** CODECS has the sound of both tracks, and only the files tell which one is where. */
    @Test
    void whichSoundIsInTheFilesOfTheVideo() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "Surround", null) + ",DEFAULT=YES", rendition("AUDIO", "a", "Stereo", "en.m3u8"),
          quality(VIDEO + ",mp4a.40.2,ec-3", "video.m3u8", "AUDIO=\"a\"")).with("video.m3u8", segments("ts")).with("en.m3u8", segments("ts"));
      assertEquals(List.of("The codecs of the sound aren't known: the playlists don't say them, and no segment was read with ffprobe."), s.points("hls.js"));
      s.read("video.m3u8", segment("mpegts", List.of("h264", "eac3"))).read("en.m3u8", segment("mpegts", List.of("aac")));
      assertEquals(List.of("E-AC-3 in MPEG-TS isn't supported."), s.points("hls.js"));
    }

    @Test
    void aGroupThatNoQualityHas() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "dolby.m3u8"), quality(COMMON, "video.m3u8"),
          quality(COMMON, "video.m3u8", "AUDIO=\"b\""))
          .with("video.m3u8", segments("ts")).with("dolby.m3u8", segments("ec3"));
      assertEquals("yes", s.answer("hls.js"));
      assertEquals("yes", s.answer("webos:2014"));
    }

    /** CODECS lists the sound of the group as well, which isn't in the files of the video. */
    @Test
    void theSoundOfTheGroupIsNotInTheVideo() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "sound.m3u8"), quality(VIDEO + ",ac-3", "video.m3u8", "AUDIO=\"a\""))
          .with("video.m3u8", segments("ts")).with("sound.m3u8", segments("m4s"));
      assertEquals("maybe", s.answer("video.js"), "AC-3 is in fMP4, and only in MPEG-TS it isn't supported");
      assertEquals("no", SmallStream.master(rendition("AUDIO", "a", "English", "sound.m3u8"), quality(VIDEO + ",ac-3", "video.m3u8", "AUDIO=\"a\""))
          .with("video.m3u8", segments("m4s")).with("sound.m3u8", segments("ts")).answer("video.js"));
    }

    /** The lowest quality often has no pictures, and its files are those of the sound. */
    @Test
    void aQualityWithoutPictures() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "sound.m3u8"), quality(COMMON, "video.m3u8", "AUDIO=\"a\""),
          quality("mp4a.40.2", "sound.m3u8", "AUDIO=\"a\""))
          .with("video.m3u8", segments("ts")).with("sound.m3u8", "#EXTINF:6,", "1.ts");
      assertEquals("yes yes yes yes yes yes 2018 2017", s.answers());
      assertEquals(List.of(), s.points("hls.js"));
    }

    /** One track that is cut like the video is enough for LG. */
    @Test
    void severalLengths() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "en.m3u8"), rendition("AUDIO", "a", "Deutsch", "de.m3u8"),
          quality(COMMON, "video.m3u8", "AUDIO=\"a\""))
          .with("video.m3u8", segments("ts")).with("en.m3u8", "#EXTINF:10,", "1.ts").with("de.m3u8", segments("ts"));
      assertNotEquals("no", s.answer("webos"));
      assertEquals("no", s.with("de.m3u8", "#EXTINF:2,", "1.ts").answer("webos"));
    }

    /** The lengths are in the playlists, whether CODECS is there or not. */
    @ParameterizedTest
    @ValueSource(strings = {COMMON, ""})
    void theLengthsAreKnownWithoutCodecs(String codecs) {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "en.m3u8"),
          quality(codecs.isEmpty() ? null : codecs, "video.m3u8", "RESOLUTION=1280x720", "AUDIO=\"a\""))
          .with("video.m3u8", segments("ts")).with("en.m3u8", "#EXTINF:10,", "1.ts", "#EXTINF:10,", "2.ts");
      assertEquals(List.of("Sound in segments of another length than the video isn't supported."), s.points("webos", Kind.NOT_PLAYED));
    }
  }

  // ---------------------------------------------------------------- subtitles

  @Nested
  class Subtitles {

    private static SmallStream with(String extension, String... more) {
      return SmallStream.master(rendition("SUBTITLES", "s", "English", "en.m3u8"), quality(COMMON, "video.m3u8", "SUBTITLES=\"s\""))
          .with("video.m3u8", segments("ts")).with("en.m3u8", segments(extension, more));
    }

    @Test
    void theyCanBeMissingAndTheStreamStillPlays() {
      assertEquals("partly", with("vtt").answer("webos:2016"));
      assertEquals(List.of("WebVTT needs webOS TV 4.0 (2018)."), with("vtt").points("webos:2016"));
      assertEquals("yes", with("vtt").answer("webos:2018"));
      assertEquals("yes, from 2014", with("vtt").one("webos").verdict());
      assertEquals(List.of("WebVTT needs webOS TV 4.0 (2018): the only subtitle track."), with("vtt").points("webos"));
    }

    /** RFC 8216 §3.5: the header of WebVTT can be in EXT-X-MAP, and the files are still text. */
    @ParameterizedTest
    @ValueSource(strings = {"vtt", "webvtt"})
    void webVttWithItsHeaderInExtXMap(String extension) {
      SmallStream s = with(extension, "#EXT-X-MAP:URI=\"header.vtt\"");
      for (String player : List.of("video.js", "android", "cast", "tizen:2026")) {
        assertEquals(List.of(), s.points(player), player);
      }
    }

    /** Without EXT-X-MAP they can only be text, whatever the files are called. */
    @ParameterizedTest
    @ValueSource(strings = {"bin", "txt", "ts"})
    void webVttWithAnotherName(String extension) {
      assertEquals(List.of("WebVTT needs webOS TV 4.0 (2018)."), with(extension).points("webos:2016"));
    }

    /** From DASH. No documentation has it, and that isn't the same as IMSC. */
    @Test
    void webVttInFmp4() {
      List<String> unknown = List.of("Its documentation on HLS doesn't mention WebVTT in fMP4.");
      SmallStream declared = SmallStream.master(rendition("SUBTITLES", "s", "English", "en.m3u8"), quality(COMMON + ",wvtt", "video.m3u8", "SUBTITLES=\"s\""))
          .with("video.m3u8", segments("ts")).with("en.m3u8", segments("m4s"));
      assertEquals(unknown, declared.points("apple"));
      assertEquals(unknown, with("m4s").read("en.m3u8", segment("fmp4", List.of("wvtt"))).points("hls.js"));
      assertEquals(List.of(), with("m4s").points("apple"), "IMSC, as far as anybody knows");
      assertEquals(List.of(), with("m4s").read("en.m3u8", segment("fmp4", List.of("ttml"))).points("apple"));
    }

    /** CODECS lists the subtitles, too, but they aren't in the files of the video. */
    @Test
    void theirCodecs() {
      for (String codec : List.of("stpp.ttml.im1t", "wvtt", "tx3g", "c608")) {
        assertEquals("yes yes yes yes yes yes 2014 2015", SmallStream.of("ts", COMMON + "," + codec).answers(), codec);
      }
    }

    @Test
    void captionsInThePictures() {
      SmallStream s = SmallStream.of("ts", COMMON).read("video.m3u8", segment("mpegts", List.of("h264", "aac"), false, new Captions(true, List.of("CC1"))));
      assertEquals(List.of("Its documentation on HLS doesn't mention closed captions."), s.points("webos"));
      assertEquals(List.of(), s.points("tizen"));
      assertEquals(List.of(), s.read("video.m3u8", segment("mpegts", List.of("h264", "aac"), false, new Captions(false, List.of()))).points("webos"));
    }
  }

  // ---------------------------------------------------------------- TVs

  @Nested
  class Tvs {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        2015 | no     | fMP4 needs Tizen 3.0 (2017). AV1 needs Tizen 5.5 (2020).
        2016 | no     | fMP4 needs Tizen 3.0 (2017). AV1 needs Tizen 5.5 (2020).
        2017 | no     | AV1 needs Tizen 5.5 (2020).
        2019 | no     | AV1 needs Tizen 5.5 (2020).
        2020 | yes    | ''
        2026 | yes    | ''
        """)
    void ofAModelYear(int year, String answer, String why) {
      SmallStream s = SmallStream.of("m4s", "av01.0.05M.08,mp4a.40.2");
      assertEquals(answer, s.answer("tizen:" + year));
      assertEquals(why, String.join(" ", s.points("tizen:" + year)));
      assertEquals(year, s.one("tizen:" + year).modelYear());
    }

    /** The oldest TV that plays anything counts, and what newer ones play is a point. */
    @Test
    void aBetterQualityForNewerOnes() {
      SmallStream s = SmallStream.master(quality(COMMON, "1.m3u8"), quality("av01.0.05M.08,mp4a.40.2", "2.m3u8")).with("1.m3u8", segments("ts"))
          .with("2.m3u8", segments("m4s"));
      assertEquals("yes, from 2015", s.one("tizen").verdict());
      assertEquals(List.of("AV1 needs Tizen 5.5 (2020): 1 of 2 qualities."), s.points("tizen"));
      assertEquals("partly", s.answer("tizen:2018"));
      assertEquals(List.of("1 of 2 qualities doesn't play: AV1 needs Tizen 5.5 (2020)."), s.points("tizen:2018"));
      assertEquals("yes", s.answer("tizen:2020"));
    }

    /** Somebody who asks for a model year doesn't need to know since when there is something that this TV has. */
    @Test
    void whatTheTvOfThisYearHasNeedsNoWord() {
      SmallStream s = SmallStream.master("#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1000,URI=\"i.m3u8\"", rendition("SUBTITLES", "s", "English", "en.m3u8"),
          quality(HEVC, "video.m3u8", "SUBTITLES=\"s\""))
          .with("video.m3u8", segments("m4s", "#EXT-X-VERSION:7", "#EXT-X-PART-INF:PART-TARGET=1", "#EXT-X-PART:DURATION=1,URI=\"1.1.mp4\""))
          .with("en.m3u8", segments("vtt"));
      assertEquals(List.of(), s.points("tizen:2021"));
    }

    @Test
    void theSoundNeedsANewerOne() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "en.m3u8"), rendition("AUDIO", "a", "Deutsch", "de.m3u8"),
          quality(COMMON, "video.m3u8", "AUDIO=\"a\""))
          .with("video.m3u8", segments("ts")).with("en.m3u8", segments("ts")).with("de.m3u8", segments("m4s"));
      assertEquals("yes, from 2018", s.one("webos").verdict());
      assertEquals(List.of("Sound in a playlist of its own needs webOS TV 4.0 (2018).", "fMP4 needs webOS TV 5.0 (2020): 1 of 2 sound tracks."), s.points("webos"));
    }

    /** A quality in one of several ways, with the codec of its pictures. */
    private static final Map<String, String[]> QUALITIES = new TreeMap<>(Map.ofEntries(
        Map.entry("H.264", new String[] {"avc1.64001f", "ts"}), Map.entry("HEVC", new String[] {HEVC, "ts"}), Map.entry("fMP4", new String[] {"avc1.64001f", "m4s"}),
        Map.entry("AV1", new String[] {"av01.0.05M.08", "m4s"}), Map.entry("VP9", new String[] {"vp09.00.31.08", "m4s"}),
        Map.entry("a discontinuity", new String[] {"avc1.64001f", "ts", "#EXTINF:6,", "0.ts", "#EXT-X-DISCONTINUITY"}),
        Map.entry("AES-128", new String[] {"avc1.64001f", "ts", KEY + "AES-128,URI=\"key\""}),
        Map.entry("SAMPLE-AES", new String[] {"avc1.64001f", "ts", KEY + "SAMPLE-AES,URI=\"key\""}), Map.entry("Widevine", new String[] {HEVC, "m4s", WIDEVINE}),
        Map.entry("version 7", new String[] {"avc1.64001f", "ts", "#EXT-X-VERSION:7"}), Map.entry("version 10", new String[] {"avc1.64001f", "ts", "#EXT-X-VERSION:10"})));

    private static Stream<Arguments> pairs() {
      return QUALITIES.keySet().stream().flatMap(a -> QUALITIES.keySet().stream().filter(b -> a.compareTo(b) <= 0).map(b -> Arguments.of(a, b)));
    }

    /** "yes, from 2020" has to be what somebody hears who asks for a TV of 2020, and older ones can't play it. */
    @ParameterizedTest
    @MethodSource("pairs")
    void theYearIsTheOneFromWhichTheAnswerIsTrue(String first, String second) {
      String[] a = QUALITIES.get(first);
      String[] b = QUALITIES.get(second);
      SmallStream s = SmallStream.master(quality(a[0] + ",mp4a.40.2", "1.m3u8"), quality(b[0] + ",mp4a.40.2", "2.m3u8"))
          .with("1.m3u8", segments(a[1], Arrays.copyOfRange(a, 2, a.length))).with("2.m3u8", segments(b[1], Arrays.copyOfRange(b, 2, b.length)));
      for (Players.Known tv : Players.known().stream().filter(k -> k.oldest() != null).toList()) {
        PlayerReport all = s.one(tv.id());
        for (int year = tv.oldest(); year <= tv.newest(); year++) {
          Plays plays = s.one(tv.id() + ":" + year).plays();
          String about = all.verdict() + ", and " + tv.id() + ":" + year + " " + plays;
          assertEquals(all.plays() == Plays.NO || year < all.year(), plays == Plays.NO, about);
          if (all.year() != null && all.year() == year) {
            assertEquals(all.plays() == Plays.MAYBE, plays == Plays.MAYBE, about);
          }
        }
      }
    }

    @Test
    void neverIsNotAYear() {
      PlayerReport r = SmallStream.of("m4s", COMMON, KEY + "AES-128,URI=\"key\"").one("tizen");
      assertEquals(Plays.NO, r.plays());
      assertEquals("no", r.verdict());
      assertEquals(null, r.since());
      assertEquals(null, r.year());
    }
  }

  // ---------------------------------------------------------------- what the segments say

  /** Names and CODECS can be wrong. What was read in the segments is what a player gets. */
  @Nested
  class WhatTheSegmentsSay {

    private static final String IN_FMP4 = "maybe maybe maybe yes maybe maybe 2020 2017";
    private static final String IN_TS = "maybe maybe no no maybe no 2015 2015";

    @Test
    void theContainerWithoutAUsefulName() {
      assertEquals(IN_FMP4, SmallStream.of("bin", HEVC).read("video.m3u8", segment("fmp4", List.of("hevc"))).answers());
      assertEquals(IN_TS, SmallStream.of("bin", HEVC).read("video.m3u8", segment("mpegts", List.of("hevc"))).answers());
    }

    /** Packagers can write fMP4 to files that are called .ts, and players only look at the bytes. */
    @Test
    void theContainerWithAWrongName() {
      assertEquals(IN_FMP4, SmallStream.of("ts", HEVC, "#EXT-X-MAP:URI=\"init.mp4\"").read("video.m3u8", segment("fmp4", List.of("hevc"))).answers());
      assertEquals(IN_TS, SmallStream.of("m4v", HEVC).read("video.m3u8", segment("mpegts", List.of("hevc"))).answers());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        aac  | yes yes yes yes yes yes maybe-2014 maybe-2015
        mp3  | yes yes no yes yes yes maybe-2014 maybe-2015
        ac3  | maybe maybe no yes maybe maybe maybe-2014 maybe-2015
        eac3 | no maybe no yes maybe maybe maybe-2014 maybe-2015
        """)
    void packedSoundWithoutAUsefulName(String codec, String answers) {
      assertEquals(answers, SmallStream.of("bin", null).read("video.m3u8", segment("packed-audio", List.of(codec))).answers());
    }

    @Test
    void codecsThatThePlaylistDoesntName() {
      assertEquals(IN_TS, SmallStream.of("ts", null).read("video.m3u8", segment("mpegts", List.of("hevc", "aac"))).answers());
      assertEquals(List.of("E-AC-3 in MPEG-TS isn't supported."), SmallStream.of("ts", null).read("video.m3u8", segment("mpegts", List.of("h264", "eac3")))
          .points("hls.js"));
      assertEquals("yes", SmallStream.of("ts", null).read("video.m3u8", segment("mpegts", List.of("h264", "aac", "timed_id3", "mjpeg"))).answer("hls.js"),
          "data and a cover aren't played");
    }

    @Test
    void codecsThatThePlaylistNamesWrongly() {
      SmallStream s = SmallStream.of("ts", COMMON).read("video.m3u8", segment("mpegts", List.of("hevc", "aac")));
      assertEquals(IN_TS, s.answers());
      assertEquals(List.of("HEVC in MPEG-TS isn't supported."), s.points("cast"));
    }

    /** CODECS has the pictures and forgets the sound, which is a common mistake. */
    @Test
    void codecsThatThePlaylistForgets() {
      SmallStream s = SmallStream.of("ts", "avc1.64001f").read("video.m3u8", segment("mpegts", List.of("h264", "eac3")));
      assertEquals(List.of("E-AC-3 in MPEG-TS isn't supported."), s.points("hls.js"));
      assertEquals("no", s.answer("hls.js"));
    }

    /** What a player gets, and what it chooses by. One of the two isn't enough. */
    @Test
    void whenTheyDisagree() {
      SmallStream s = SmallStream.of("m4s", "hvc1.2.4.L123.B0,ac-3").read("video.m3u8", segment("fmp4", List.of("h264", "eac3")));
      assertEquals(List.of("HEVC depends on the browser.", "AC-3 depends on the browser.", "E-AC-3 depends on the browser."), s.points("hls.js"));
      assertEquals("yes", s.answer("apple"));
    }

    /** Neither has a name for it that is known here, so they mean the same. */
    @Test
    void whatHasTwoNames() {
      SmallStream s = SmallStream.of("ts", "mp4v.61,mhm1.0x0D").read("video.m3u8", segment("mpegts", List.of("mpeg2video", "mpegh_3d_audio")));
      assertEquals(List.of("Its documentation on HLS doesn't mention mp4v in MPEG-TS, mhm1 in MPEG-TS."), s.points("apple"));
      assertEquals(List.of("Its documentation on HLS doesn't mention mp2 in MPEG-TS."), SmallStream.of("ts", null).read("video.m3u8", segment("mpegts",
          List.of("h264", "mp2"))).points("apple"));
    }

    /** What is only in the files of the video when there is no playlist for it. */
    @Test
    void soundThatNobodyPlays() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "en.m3u8"), quality(COMMON, "video.m3u8", "AUDIO=\"a\""))
          .with("video.m3u8", segments("ts")).with("en.m3u8", segments("ts")).read("video.m3u8", segment("mpegts", List.of("h264", "eac3")))
          .read("en.m3u8", segment("mpegts", List.of("hevc", "aac")));
      assertEquals("yes", s.answer("hls.js"), "the sound comes from en.m3u8, and nobody looks at the pictures there");
    }

    /** The header of fMP4 has the names of the codecs, so they are known without ffprobe. */
    @Test
    void withoutFfprobe() {
      Map<Long, Container.Times> times = new TreeMap<>(Map.of(1L, new Container.Times("video", "hevc", 0, 6L, 1), 2L, new Container.Times("audio", "ec-3", 0, 6L, 1)));
      SegmentReport s = new SegmentReport(0, "1.m4s", 200, 1L, 6.0, 1.0, false, null, null, "video/mp4", null, null, null, null, null,
          new Container("fmp4", null, null, null, times), null);
      assertEquals(List.of("HEVC depends on the browser.", "E-AC-3 depends on the browser."), SmallStream.of("m4s", null).read("video.m3u8", s).points("shaka"));
    }

    @Test
    void theContainerChanges() {
      SmallStream s = SmallStream.of("bin", COMMON).read("video.m3u8", segment("mpegts", List.of("h264")), segment("fmp4", List.of("h264")));
      assertEquals(List.of("A change of the container isn't supported."), s.points("webos", Kind.NOT_PLAYED));
    }

    /** ffprobe calls both of them hevc, so here the playlist knows more. */
    @Test
    void codecsThatThePlaylistKnowsBetter() {
      SmallStream s = SmallStream.of("m4s", "hev1.2.4.L123.B0,mp4a.40.42").read("video.m3u8", segment("fmp4", List.of("hevc", "aac")));
      assertEquals(List.of("HEVC as hev1 has no picture on some devices, which need hvc1."), s.points("apple"));
      assertTrue(s.points("hls.js").contains("xHE-AAC depends on the browser."), s.points("hls.js").toString());
      assertEquals(List.of("Dolby Vision depends on the device."), SmallStream.of("m4s", "dvh1.05.03").read("video.m3u8", segment("fmp4", List.of("hevc")))
          .points("apple"));
    }

    /** A segment that couldn't be read says nothing, and then the names have to do. */
    @Test
    void segmentsThatCouldNotBeRead() {
      SmallStream s = SmallStream.of("ts", HEVC).read("video.m3u8", segment(null, null));
      assertEquals(IN_TS, s.answers());
      assertEquals(IN_TS, s.read("video.m3u8").answers());
    }

    /** With --segments 0 and without CODECS, nobody knows what the stream has, and "yes" would be a guess. */
    @Test
    void nothingIsKnown() {
      SmallStream s = SmallStream.of("bin", null);
      assertEquals("maybe maybe maybe maybe maybe maybe maybe-2014 maybe-2015", s.answers());
      assertEquals(List.of("The codecs aren't known: the playlists don't say them, and no segment was read with ffprobe."), s.points("apple"));
      SmallStream one = SmallStream.master(quality(COMMON, "1.m3u8"), quality(null, "2.m3u8")).with("1.m3u8", segments("ts")).with("2.m3u8", segments("ts"));
      assertEquals("yes", one.answer("apple"));
      assertEquals(List.of("The codecs aren't known: the playlists don't say them, and no segment was read with ffprobe (1 of 2 qualities)."), one.points("apple"));
    }
  }

  // ---------------------------------------------------------------- on a web page

  @Nested
  class OnAWebPage {

    private static final String WHY = " (CORS_BLOCKED or MIXED_CONTENT_BLOCKED)";
    private static final List<String> WEB = List.of("hls.js", "shaka", "video.js");

    @ParameterizedTest
    @ValueSource(strings = {"playlists", "segments", "initialization sections", "keys"})
    void whatAPageCannotDoWithout(String kind) {
      SmallStream s = SmallStream.of("ts", COMMON).refused("video.m3u8", kind);
      assertEquals("no no no yes yes yes 2014 2015", s.answers());
      for (String player : WEB) {
        assertEquals(List.of("The page can't load the " + kind + WHY + "."), s.points(player), player);
      }
      assertEquals(List.of(), s.points("apple"));
    }

    /** Nobody gets further than to the first playlist. */
    @Test
    void theFirstPlaylist() {
      SmallStream s = SmallStream.of("ts", COMMON).refused(null, "playlists");
      assertEquals("no no no yes yes yes 2014 2015", s.answers());
      assertEquals(List.of("The page can't load the playlists and segments" + WHY + "."), s.refused("video.m3u8", "playlists", "segments").points("video.js"));
      assertEquals(List.of("The page can't load the keys" + WHY + "."), SmallStream.alone(segments("ts")).refused(null, "keys").points("hls.js"));
    }

    @Test
    void oneOfTwoQualities() {
      SmallStream s = SmallStream.master(quality(COMMON, "1.m3u8"), quality(COMMON, "2.m3u8")).with("1.m3u8", segments("ts")).with("2.m3u8", segments("ts"))
          .refused("2.m3u8", "segments");
      assertEquals("partly partly partly yes yes yes 2014 2015", s.answers());
      assertEquals(List.of("1 of 2 qualities doesn't play: the page can't load the segments" + WHY + "."), s.points("hls.js"));
      assertEquals(List.of("1 of 2 qualities doesn't play: the page can't load the segments" + WHY + ".",
          "1 of 2 qualities doesn't play: the page can't load the playlists" + WHY + "."), s.refused("1.m3u8", "playlists").points("shaka").stream().sorted((a, b) -> b.compareTo(a)).toList());
      assertEquals("no", s.answer("shaka"), "each has a reason of its own");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ads", "lists of ads"})
    void theAds(String kind) {
      SmallStream s = SmallStream.of("ts", COMMON).refusedOthers(kind);
      assertEquals("partly partly partly yes yes yes 2014 2015", s.answers());
      assertEquals(List.of("The page can't load the " + kind + WHY + "."), s.points("shaka"));
    }

    /** Without it, the player stays with the server that it has. */
    @Test
    void theSteeringManifest() {
      SmallStream s = SmallStream.of("ts", COMMON).refusedOthers("steering manifest");
      assertEquals("yes yes yes yes yes yes 2014 2015", s.answers());
      assertEquals(List.of("The page can't load the steering manifest" + WHY + ", so the player doesn't change to another CDN."), s.points("hls.js", Kind.IGNORED));
      assertEquals("partly", s.refusedOthers("ads").answer("hls.js"));
      assertEquals(2, s.points("hls.js").size());
    }

    /** They are for a preview, and the film plays without them. */
    @Test
    void picturesForSeeking() {
      SmallStream s = SmallStream.master("#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=100000,URI=\"i.m3u8\"", quality(COMMON, "video.m3u8")).with("video.m3u8", segments("ts"))
          .with("i.m3u8", segments("ts"));
      assertEquals(s.answers(), s.refused("i.m3u8", "playlists", "segments").answers());
    }

    /** The reason of the page comes first, because it is the easiest to correct. */
    @Test
    void severalReasons() {
      SmallStream s = SmallStream.of("ts", "avc1.64001f,ec-3").refused("video.m3u8", "keys", "segments").refusedOthers("ads", "steering manifest");
      assertEquals(List.of("The page can't load the keys and segments" + WHY + ".", "E-AC-3 in MPEG-TS isn't supported."), s.points("hls.js"));
    }

    // ---- sound

    private static SmallStream dubbed(String english, String german) {
      return SmallStream.master(rendition("AUDIO", "a", "English", "en.m3u8") + english, rendition("AUDIO", "a", "Deutsch", "de.m3u8") + german,
          quality(COMMON, "video.m3u8", "AUDIO=\"a\"")).with("video.m3u8", segments("ts")).with("en.m3u8", segments("aac")).with("de.m3u8", segments("aac"));
    }

    /** A player starts with the default, or else with the first one, and doesn't look for another one. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        ,DEFAULT=YES | ,DEFAULT=NO  | en.m3u8 | no     | The page can't load the segments of the default sound track
        ,DEFAULT=YES | ,DEFAULT=NO  | de.m3u8 | partly | 1 of 2 sound tracks doesn't play: the page can't load the segments of the sound
        ,DEFAULT=NO  | ,DEFAULT=YES | en.m3u8 | partly | 1 of 2 sound tracks doesn't play: the page can't load the segments of the sound
        ,DEFAULT=NO  | ,DEFAULT=YES | de.m3u8 | no     | The page can't load the segments of the default sound track
                     |              | en.m3u8 | no     | The page can't load the segments of the sound
                     |              | de.m3u8 | partly | 1 of 2 sound tracks doesn't play: the page can't load the segments of the sound
        ,DEFAULT=YES | ,DEFAULT=YES | en.m3u8 | no     | The page can't load the segments of the default sound track
        """)
    void oneOfTwoSoundTracks(String english, String german, String refused, String answer, String why) {
      SmallStream s = dubbed(english == null ? "" : english, german == null ? "" : german).refused(refused, "segments");
      for (String player : WEB) {
        assertEquals(answer, s.answer(player), player);
        assertEquals(List.of(why + WHY + "."), s.points(player), player);
      }
      assertEquals("yes", s.answer("apple"));
    }

    /** One missing header can be the reason for both. */
    @Test
    void picturesAndSound() {
      SmallStream s = dubbed(",DEFAULT=YES", "").refused("video.m3u8", "segments").refused("en.m3u8", "playlists", "segments").refused("de.m3u8", "segments");
      assertEquals(List.of("The page can't load the segments" + WHY + "."), s.points("hls.js"));
    }

    @Test
    void soundThatOnlyOneQualityHas() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "en.m3u8"), rendition("AUDIO", "b", "English", "better.m3u8"),
          quality(COMMON, "1.m3u8", "AUDIO=\"a\""), quality(COMMON, "2.m3u8", "AUDIO=\"b\"")).with("1.m3u8", segments("ts")).with("2.m3u8", segments("ts"))
          .with("en.m3u8", segments("aac")).with("better.m3u8", segments("aac")).refused("better.m3u8", "segments");
      assertEquals("partly", s.answer("hls.js"));
      assertEquals(List.of("1 of 2 qualities doesn't play: the page can't load the segments of the sound" + WHY + "."), s.points("hls.js"));
    }

    // ---- subtitles

    /** hls.js stops, which nobody expects. Tried with 1.7.5 in Chrome. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        ,DEFAULT=YES | no     | of the default subtitles | , and the player stops there.
        ,DEFAULT=NO  | partly | of the subtitles         | , and the player stops when a viewer turns them on.
                     | partly | of the subtitles         | , and the player stops when a viewer turns them on.
        """)
    void theSubtitles(String attribute, String hlsJs, String whose, String then) {
      for (String[] kinds : new String[][] {{"playlists", "subtitle segments"}, {"subtitle segments"}, {"playlists"}}) {
        SmallStream s = SmallStream.master(rendition("SUBTITLES", "s", "English", "en.m3u8") + (attribute == null ? "" : attribute),
            quality(COMMON, "video.m3u8", "SUBTITLES=\"s\"")).with("video.m3u8", segments("ts")).with("en.m3u8", segments("vtt")).refused("en.m3u8", kinds);
        assertEquals(hlsJs + " partly partly yes yes yes 2014 2015", s.answers());
        String why = "The page can't load the " + String.join(" and ", kinds).replace("subtitle ", "") + " " + whose + WHY;
        assertEquals(List.of(why + then), s.points("hls.js"));
        assertEquals(List.of(why + "."), s.points("shaka"));
        assertEquals(List.of(why + "."), s.points("video.js"));
      }
    }

    @Test
    void someOfTheSubtitles() {
      SmallStream s = SmallStream.master(rendition("SUBTITLES", "s", "English", "en.m3u8") + ",DEFAULT=YES", rendition("SUBTITLES", "s", "Deutsch", "de.m3u8"),
          quality(COMMON, "video.m3u8", "SUBTITLES=\"s\"")).with("video.m3u8", segments("ts")).with("en.m3u8", segments("vtt")).with("de.m3u8", segments("vtt"))
          .refused("de.m3u8", "subtitle segments");
      assertEquals("partly", s.answer("hls.js"));
      assertEquals(List.of("1 of 2 subtitle tracks isn't shown: the page can't load the segments of the subtitles" + WHY
          + ", and the player stops when a viewer turns them on."), s.points("hls.js"));
      assertEquals("no", s.refused("en.m3u8", "subtitle segments").answer("hls.js"));
    }
  }

  // ---------------------------------------------------------------- findings and rows

  @Nested
  class Findings {

    private static final SmallStream FILM = SmallStream.of("m4s", COMMON, KEY + "AES-128,URI=\"key\"");

    private static List<String> texts(List<Finding> findings) {
      return findings.stream().map(f -> f.severity() + " " + f.code() + " " + f.message()).toList();
    }

    @Test
    void aPlayerThatCannotPlayIt() {
      Finding f = FILM.findings("tizen:2019").get(0);
      assertEquals(new Finding(Severity.ERROR, "PLAYER_CANNOT_PLAY", "Samsung Tizen TV (2019) can't play the stream. AES-128 in fMP4 isn't supported.",
          "https://example.com/film/master.m3u8", null, "Documentation of Samsung Tizen TV"), f);
      assertEquals(1, FILM.findings("hls.js,apple,tizen:2019,webos:2020").size());
      assertEquals("Samsung Tizen TV can't play the stream. AES-128 in fMP4 isn't supported.", FILM.findings("tizen").get(0).message());
    }

    @Test
    void aPlayerThatLeavesSomethingOut() {
      SmallStream s = SmallStream.master(quality(COMMON, "1.m3u8"), quality("avc1.64001f,ec-3", "2.m3u8")).with("1.m3u8", segments("ts"))
          .with("2.m3u8", segments("ts"));
      assertEquals(List.of("WARNING PLAYER_LEAVES_OUT hls.js 1.7 plays only a part of the stream. 1 of 2 qualities doesn't play: "
          + "E-AC-3 in MPEG-TS isn't supported."),
          texts(s.findings("hls.js,shaka,apple")));
    }

    /** Nobody wants a stream for all players, so only those that are named can have a finding. */
    @Test
    void onlyAboutPlayersThatAreNamed() {
      SmallStream s = SmallStream.of("ts", "avc1.64001f,ec-3");
      assertEquals(List.of(), s.findings("all"));
      assertEquals(List.of("ERROR PLAYER_CANNOT_PLAY Video.js 8 can't play the stream. E-AC-3 in MPEG-TS isn't supported."), texts(s.findings("all,video.js")));
    }

    /** What depends on the device, or what a player only ignores, is no mistake. */
    @Test
    void whatIsNoMistake() {
      assertEquals(List.of(), SmallStream.of("ts", HEVC).findings("hls.js,android"));
      assertEquals(List.of(), SmallStream.of("ts", COMMON, "#EXT-X-START:TIME-OFFSET=2").findings("tizen,cast"));
      assertEquals(List.of(), SmallStream.of("m4s", COMMON).findings("cast,webos"));
    }

    @Test
    void onlyTheReasonsAreInTheMessage() {
      SmallStream s = SmallStream.master("#EXT-X-START:TIME-OFFSET=2", quality(COMMON, "1.m3u8"), quality("av01.0.05M.08", "2.m3u8")).with("1.m3u8", segments("m4s"))
          .with("2.m3u8", segments("m4s"));
      assertEquals(List.of("WARNING PLAYER_LEAVES_OUT Samsung Tizen TV (2019) plays only a part of the stream. 1 of 2 qualities doesn't play: "
          + "AV1 needs Tizen 5.5 (2020)."),
          texts(s.findings("tizen:2019")));
      assertEquals(2, s.points("tizen:2019").size());
    }

    /** One quality surely doesn't play, whether the browser knows the other one or not. */
    @Test
    void somethingIsLeftOutAndTheRestDepends() {
      SmallStream s = SmallStream.master(quality(HEVC, "1.m3u8"), quality("avc1.64001f,ec-3", "2.m3u8")).with("1.m3u8", segments("ts"))
          .with("2.m3u8", segments("ts"));
      assertEquals(List.of("1 of 2 qualities doesn't play: E-AC-3 in MPEG-TS isn't supported.", "HEVC depends on the browser."), s.points("hls.js"));
      assertEquals("maybe", s.answer("hls.js"));
      assertEquals(List.of("WARNING PLAYER_LEAVES_OUT hls.js 1.7 plays at most a part of the stream. 1 of 2 qualities doesn't play: "
          + "E-AC-3 in MPEG-TS isn't supported."), texts(s.findings("hls.js")));
    }

    @Test
    void aRowForEachPlayer() {
      List<List<String>> rows = Players.rows(SmallStream.of("m4s", HEVC, KEY + "AES-128,URI=\"key\"").ask("cast,tizen,webos:2021"));
      assertEquals(List.of("Google Cast", "maybe", "HEVC needs a Chromecast Ultra, a Chromecast with Google TV or a Google TV Streamer.\n"
          + "The app has to say that the segments are fMP4 (hlsSegmentFormat, hlsVideoSegmentFormat)."), rows.get(0));
      assertEquals(List.of("Samsung Tizen TV", "no", "AES-128 in fMP4 isn't supported."), rows.get(1));
      assertEquals(List.of("LG webOS TV (2021)", "yes", ""), rows.get(2));
    }

    /** A page that is allowed to see the report must not find a password in it. */
    @Test
    void nothingSecretIsInTheReport() {
      String secret = "https://user:pa55word@drm.example.com/?token=t0psecret";
      PlayerReport r = SmallStream.of("m4s", COMMON, KEY + "SAMPLE-AES,URI=\"key\",KEYFORMAT=\"" + secret + "\"").one("apple").redacted();
      assertFalse(r.toString().contains("pa55word"), r.toString());
      assertFalse(r.toString().contains("t0psecret"), r.toString());
    }

    @Test
    void manyThingsThatNobodyKnows() {
      String codecs = IntStream.range(0, 9).mapToObj(i -> "abcdefghijkl" + i).collect(Collectors.joining(",")) + ",xy0,xy1,xy2,xy3,xy4,xy5,xy6,xy7";
      assertEquals(List.of("Its documentation on HLS doesn't mention abcdefghij…, xy0, xy1, xy2, xy3, xy4 and 3 more."), SmallStream.of("m4s", codecs)
          .points("apple"));
    }
  }
}
