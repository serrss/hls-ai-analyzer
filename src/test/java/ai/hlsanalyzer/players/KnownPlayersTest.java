package ai.hlsanalyzer.players;

import static ai.hlsanalyzer.players.SmallStream.COMMON;
import static ai.hlsanalyzer.players.SmallStream.quality;
import static ai.hlsanalyzer.players.SmallStream.rendition;
import static ai.hlsanalyzer.players.SmallStream.segments;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.players.PlayerReport.Kind;
import ai.hlsanalyzer.players.Players.Known;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * What the makers of the players write about them, as in {@code docs/players.md}: each rule with a stream that needs it. The answers are in the
 * order of the reports: hls.js, Shaka Player, Video.js, Apple, Android, Google Cast, LG and Samsung. Those of the TVs begin with a model year.
 */
class KnownPlayersTest {

  private static final String EVERYWHERE = "yes yes yes yes yes yes 2014 2015";
  private static final String EVERYWHERE_IN_MP4 = "yes yes yes yes yes yes 2020 2017";

  private static String key(String kind) {
    return "#EXT-X-KEY:" + switch (kind) {
      case "AES-128", "AES-256", "AES-256-CTR", "AES-256-GCM", "SAMPLE-AES", "SAMPLE-AES-CTR" -> "METHOD=" + kind + ",URI=\"key.bin\"";
      case "Widevine" -> "METHOD=SAMPLE-AES-CTR,URI=\"data:text/plain;base64,AAAA\",KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"";
      case "FairPlay" -> "METHOD=SAMPLE-AES,URI=\"skd://key\",KEYFORMAT=\"com.apple.streamingkeydelivery\"";
      case "PlayReady" -> "METHOD=SAMPLE-AES-CTR,URI=\"data:text/plain;base64,AAAA\",KEYFORMAT=\"com.microsoft.playready\"";
      case "ClearKey" -> "METHOD=SAMPLE-AES-CTR,URI=\"data:text/plain;base64,AAAA\",KEYFORMAT=\"org.w3.clearkey\"";
      default -> throw new IllegalArgumentException(kind);
    };
  }

  // ---------------------------------------------------------------- containers and codecs

  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      ts  | avc1.64001f,mp4a.40.2  | yes yes yes yes yes yes 2014 2015
      ts  | avc3.64001f,mp4a.40.5  | yes yes yes yes yes yes 2014 2015
      ts  | avc1.64001f,mp4a.40.34 | yes yes no yes yes yes 2014 2015
      ts  | hvc1.2.4.L123.B0       | maybe maybe no no maybe no 2015 2015
      ts  | hev1.2.4.L123.B0       | maybe maybe no no maybe no 2015 2015
      ts  | avc1.64001f,ac-3       | maybe maybe no yes maybe maybe 2014 2015
      ts  | avc1.64001f,ec-3       | no maybe no yes maybe maybe 2014 2015
      ts  | dvh1.05.03             | maybe maybe maybe no maybe maybe maybe-2014 maybe-2015
      ts  | av01.0.05M.08          | maybe maybe maybe no maybe maybe maybe-2014 maybe-2015
      ts  | avc1.64001f,fLaC       | maybe maybe maybe no maybe maybe maybe-2014 maybe-2015
      ts  | avc1.64001f,alac       | maybe maybe maybe no maybe maybe maybe-2014 maybe-2015
      ts  | avc1.64001f,Opus       | maybe maybe maybe maybe maybe maybe maybe-2014 maybe-2015
      m4s | avc1.64001f,mp4a.40.2  | yes yes yes yes yes yes 2020 2017
      m4s | hvc1.2.4.L123.B0       | maybe maybe maybe yes maybe maybe 2020 2017
      m4s | hev1.2.4.L123.B0       | maybe maybe maybe maybe maybe maybe 2020 2017
      m4s | dvh1.05.03             | maybe maybe maybe maybe maybe maybe maybe-2020 maybe-2017
      m4s | av01.0.05M.08          | maybe maybe maybe maybe maybe maybe 2020 2020
      m4s | vp09.00.10.08          | maybe maybe maybe maybe maybe maybe maybe-2020 maybe-2017
      m4s | avc1.64001f,mp4a.40.42 | maybe maybe maybe yes maybe maybe maybe-2020 maybe-2017
      m4s | avc1.64001f,mp4a.40.34 | maybe maybe maybe maybe maybe yes 2020 2017
      m4s | avc1.64001f,ac-3       | maybe maybe maybe yes maybe maybe 2020 2017
      m4s | avc1.64001f,ec-3       | maybe maybe maybe yes maybe maybe 2020 2017
      m4s | avc1.64001f,ac-4       | maybe maybe maybe maybe maybe maybe maybe-2020 maybe-2017
      m4s | avc1.64001f,dtsc       | maybe maybe maybe maybe maybe maybe maybe-2020 maybe-2017
      m4s | avc1.64001f,fLaC       | maybe maybe maybe yes maybe maybe maybe-2020 maybe-2017
      m4s | avc1.64001f,alac       | maybe maybe maybe yes maybe maybe maybe-2020 maybe-2017
      m4s | avc1.64001f,Opus       | maybe maybe maybe maybe maybe maybe maybe-2020 maybe-2017
      aac |                        | yes yes yes yes yes yes maybe-2014 maybe-2015
      mp3 |                        | yes yes no yes yes yes maybe-2014 maybe-2015
      ac3 |                        | maybe maybe no yes maybe maybe maybe-2014 maybe-2015
      ec3 |                        | no maybe no yes maybe maybe maybe-2014 maybe-2015
      """)
  void containersAndCodecs(String extension, String codecs, String answers) {
    assertEquals(answers, SmallStream.of(extension, codecs).answers());
  }

  // ---------------------------------------------------------------- encryption

  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      ts  | AES-128        | yes yes yes yes yes yes 2014 2015
      ts  | AES-256        | yes yes maybe maybe maybe maybe maybe-2014 maybe-2015
      ts  | SAMPLE-AES     | yes no no maybe no maybe no 2017
      ts  | SAMPLE-AES-CTR | maybe no maybe no no maybe no maybe-2015
      ts  | Widevine       | no maybe maybe no no maybe no no
      ts  | PlayReady      | no maybe maybe no no maybe no no
      ts  | FairPlay       | no maybe maybe yes no no no no
      ts  | ClearKey       | maybe maybe maybe no maybe maybe no 2016
      m4s | AES-128        | yes yes yes yes yes yes 2020 no
      m4s | AES-256        | yes yes maybe maybe maybe maybe maybe-2020 maybe-2017
      m4s | AES-256-CTR    | yes yes maybe maybe maybe maybe maybe-2020 maybe-2017
      m4s | AES-256-GCM    | yes yes maybe maybe maybe maybe maybe-2020 maybe-2017
      m4s | SAMPLE-AES     | no maybe no maybe no maybe no no
      m4s | SAMPLE-AES-CTR | maybe maybe maybe no no maybe no maybe-2017
      m4s | Widevine       | maybe maybe maybe no yes yes no 2017
      m4s | PlayReady      | maybe maybe maybe no maybe maybe no 2017
      m4s | FairPlay       | maybe maybe maybe yes no no no no
      m4s | ClearKey       | maybe maybe maybe no maybe maybe no no
      aac | AES-128        | yes yes yes yes yes yes maybe-2014 maybe-2015
      aac | SAMPLE-AES     | no no no maybe no maybe no maybe-2015
      """)
  void encryption(String extension, String kind, String answers) {
    assertEquals(answers, SmallStream.of(extension, extension.equals("aac") ? null : COMMON, key(kind)).answers());
  }

  /** METHOD=NONE ends the encryption, so it needs nothing. */
  @Test
  void noEncryption() {
    assertEquals(EVERYWHERE, SmallStream.of("ts", COMMON, "#EXT-X-KEY:METHOD=NONE").answers());
    assertEquals(EVERYWHERE_IN_MP4, SmallStream.of("m4s", COMMON, key("Widevine"), "#EXT-X-KEY:METHOD=NONE").answers());
  }

  // ---------------------------------------------------------------- versions of TVs

  /** RFC 8216 §6.3.1: a player must not play what it doesn't know. The other players have no such limit. */
  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      1  | 2014 | 2015
      3  | 2014 | 2015
      4  | 2018 | 2016
      5  | 2018 | 2016
      6  | 2020 | 2016
      7  | 2020 | 2016
      8  | no   | 2024
      10 | no   | 2024
      11 | no   | no
      """)
  void versionsOfHls(int version, String webos, String tizen) {
    assertEquals("yes yes yes yes yes yes " + webos + " " + tizen, SmallStream.of("ts", COMMON, "#EXT-X-VERSION:" + version).answers());
    assertEquals("yes yes yes yes yes yes " + webos + " " + tizen,
        SmallStream.master("#EXT-X-VERSION:" + version, quality(COMMON, "video.m3u8")).with("video.m3u8", segments("ts", "#EXT-X-VERSION:3")).answers());
  }

  /** Low-Latency HLS needs a higher version than others, and a TV that knows its tags knows that version, too. */
  @Test
  void theVersionForLowLatency() {
    String[] parts = {"#EXT-X-VERSION:9", "#EXT-X-PART-INF:PART-TARGET=1", "#EXT-X-PART:DURATION=1,URI=\"1.1.ts\""};
    assertEquals("yes yes yes yes yes yes no 2021", SmallStream.of("ts", COMMON, parts).answers());
    assertEquals("yes yes yes yes yes yes no 2024", SmallStream.of("ts", COMMON, "#EXT-X-VERSION:9").answers());
  }

  @Test
  void theModelYears() {
    assertEquals(List.of("webOS TV 4.0", "webOS TV 5.0"), List.of(SmallStream.of("ts", COMMON, "#EXT-X-VERSION:4").one("webos").since(),
        SmallStream.of("m4s", COMMON).one("webos").since()));
    assertEquals(List.of("Tizen 2.4", "Tizen 3.0", "Tizen 5.5", "Tizen 8.0"), List.of(SmallStream.of("ts", COMMON, "#EXT-X-VERSION:4").one("tizen").since(),
        SmallStream.of("m4s", COMMON).one("tizen").since(), SmallStream.of("m4s", "av01.0.05M.08").one("tizen").since(),
        SmallStream.of("ts", COMMON, "#EXT-X-VERSION:8").one("tizen").since()));
  }

  // ---------------------------------------------------------------- tags without which nothing plays

  @Nested
  class WhatHasToBeKnown {

    @Test
    void discontinuities() {
      String[] lines = {"#EXTINF:6,", "1.ts", "#EXT-X-DISCONTINUITY", "#EXTINF:6,", "2.ts"};
      SmallStream s = SmallStream.of("ts", COMMON).with("video.m3u8", lines);
      assertEquals("yes yes yes yes yes yes maybe-2018 2015", s.answers());
      assertEquals(List.of("EXT-X-DISCONTINUITY needs webOS TV 4.0 (2018).", "It plays a discontinuity only when nothing but the timestamps changes."),
          s.points("webos"));
      lines[2] = "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:06Z";
      assertEquals(EVERYWHERE, s.with("video.m3u8", lines).answers());
    }

    /** There is nothing before the first segment that could change. */
    @Test
    void aDiscontinuityAtTheBeginning() {
      assertEquals(EVERYWHERE, SmallStream.of("ts", COMMON, "#EXT-X-DISCONTINUITY").answers());
    }

    @Test
    void byteRanges() {
      SmallStream s = SmallStream.of("ts", COMMON).with("video.m3u8", "#EXTINF:6,", "#EXT-X-BYTERANGE:1000@0", "film.ts", "#EXTINF:6,", "#EXT-X-BYTERANGE:1000",
          "film.ts");
      assertEquals("yes yes yes yes yes yes 2018 2016", s.answers());
      assertEquals(List.of("EXT-X-BYTERANGE needs webOS TV 4.0 (2018)."), s.points("webos"));
      assertEquals(List.of("EXT-X-BYTERANGE needs Tizen 2.4 (2016)."), s.points("tizen"));
    }

    @Test
    void soundInAPlaylistOfItsOwn() {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "sound.m3u8"), quality(COMMON, "video.m3u8", "AUDIO=\"a\""))
          .with("video.m3u8", segments("ts")).with("sound.m3u8", segments("ts"));
      assertEquals("yes yes yes yes yes yes 2018 2017", s.answers());
      assertEquals(List.of("Sound in a playlist of its own needs Tizen 3.0 (2017)."), s.points("tizen"));
    }

    /** The makers of LG TVs want the sound to be cut like the video. Half a second more or less is what an encoder can't avoid. */
    @ParameterizedTest
    @CsvSource({"6, 2018", "6.4, 2018", "5.5, 2018", "6.6, no", "5.4, no", "2, no"})
    void soundThatIsCutInAnotherWay(double seconds, String webos) {
      SmallStream s = SmallStream.master(rendition("AUDIO", "a", "English", "sound.m3u8"), quality(COMMON, "video.m3u8", "AUDIO=\"a\""))
          .with("video.m3u8", segments("ts")).with("sound.m3u8", "#EXTINF:" + seconds + ",", "1.ts", "#EXTINF:" + seconds + ",", "2.ts", "#EXTINF:1,", "3.ts");
      assertEquals("yes yes yes yes yes yes " + webos + " 2017", s.answers());
      assertEquals(webos.equals("no") ? List.of("Sound in segments of another length than the video isn't supported.") : List.of(),
          s.points("webos", Kind.NOT_PLAYED));
    }

    @Test
    void anInitializationSectionForTs() {
      SmallStream s = SmallStream.of("ts", COMMON, "#EXT-X-MAP:URI=\"init.ts\"");
      assertEquals("yes yes no yes yes yes 2014 no", s.answers());
      assertEquals(List.of("EXT-X-MAP with MPEG-TS isn't supported."), s.points("video.js"));
      assertEquals(EVERYWHERE, SmallStream.of("ts", COMMON).answers());
    }

    @ParameterizedTest
    @CsvSource({"0.05, maybe", "0.099, maybe", "0.1, yes", "1, yes"})
    void verySmallSegments(String seconds, String cast) {
      SmallStream s = SmallStream.of("ts", COMMON).with("video.m3u8", "#EXTINF:6,", "1.ts", "#EXTINF:" + seconds + ",", "2.ts");
      assertEquals("yes yes yes yes yes " + cast + " 2014 2015", s.answers());
      assertEquals(cast.equals("yes") ? List.of() : List.of("Segments shorter than 0.1 seconds aren't supported, and this stream has some."), s.points("cast"));
    }

    @Test
    void ofAnotherContainer() {
      String[] lines = {"#EXTINF:6,", "1.ts", "#EXT-X-DISCONTINUITY", "#EXT-X-MAP:URI=\"init.mp4\"", "#EXTINF:6,", "2.m4s"};
      SmallStream s = SmallStream.of("ts", COMMON).with("video.m3u8", lines);
      assertEquals("yes yes yes yes yes yes no 2017", s.answers());
      assertEquals(List.of("A change of the container isn't supported."), s.points("webos"));
    }

    @Test
    void variables() {
      String define = "#EXT-X-DEFINE:NAME=\"name\",VALUE=\"1\"";
      SmallStream s = SmallStream.of("ts", COMMON).with("video.m3u8", define, "#EXTINF:6,", "{$name}.ts");
      assertEquals("yes yes maybe yes yes maybe maybe-2014 no", s.answers());
      assertEquals(List.of("EXT-X-DEFINE isn't supported."), s.points("tizen"));
      assertEquals(EVERYWHERE, s.with("video.m3u8", define, "#EXTINF:6,", "1.ts").answers(), "defined, but not used");
      assertEquals("yes yes maybe yes yes maybe maybe-2014 no", SmallStream.master(define, quality(COMMON, "{$name}.m3u8")).with("1.m3u8", segments("ts"))
          .answers());
    }

    /** Not from the documentation of Apple, but tried. On the web, it is Safari that doesn't open the stream. */
    @Test
    void aBoxWithoutEntries() {
      SmallStream s = SmallStream.of("m4s", COMMON).read("video.m3u8", SmallStream.segment("fmp4", List.of("h264", "aac"), true, null));
      assertEquals("maybe maybe maybe no yes yes 2020 2017", s.answers());
      assertEquals(List.of("An 'sdtp' box without entries keeps the stream from opening (FMP4_SDTP_EMPTY)."), s.points("apple"));
      for (String player : List.of("hls.js", "shaka", "video.js")) {
        assertEquals(List.of("An 'sdtp' box without entries keeps Safari from opening the stream (FMP4_SDTP_EMPTY)."), s.points(player));
      }
      for (String player : List.of("android", "cast", "webos", "tizen")) {
        assertTrue(s.points(player).stream().noneMatch(p -> p.contains("sdtp")), player);
      }
      assertEquals(EVERYWHERE_IN_MP4, s.read("video.m3u8", SmallStream.segment("fmp4", List.of("h264", "aac"))).answers());
    }
  }

  // ---------------------------------------------------------------- tags that a player can leave out

  /** What a player says about one of them: "yes", "ignored", "?" when its documentation doesn't mention it, "app", or the first model year. */
  private static String about(PlayerReport r, String label) {
    return r.points().stream().filter(p -> p.text().contains(label)).findFirst().map(p -> switch (p.kind()) {
      case IGNORED -> "ignored";
      case NOT_DOCUMENTED -> "?";
      case APP -> "app";
      case NEWER -> p.text().replaceAll(".*\\((\\d+)\\).*", "$1");
      default -> p.toString();
    }).orElse("yes");
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      EXT-X-PART             | yes yes yes yes yes ? ? 2021
      EXT-X-CONTENT-STEERING | yes yes yes yes yes ? ? ignored
      interstitials          | yes yes ? yes app ? ignored ?
      EXT-X-GAP              | yes yes ? yes yes ? ? ignored
      EXT-X-START            | yes yes yes yes yes ? ? ignored
      I-frame playlists      | yes yes ignored yes ? ignored ignored 2016
      closed captions        | yes yes yes yes yes yes ? yes
      """)
  void whatAPlayerCanLeaveOut(String label, String answers) {
    String captions = rendition("CLOSED-CAPTIONS", "c", "English", null) + ",INSTREAM-ID=\"CC1\"";
    SmallStream s = SmallStream.of("ts", COMMON);
    assertEquals("yes yes yes yes yes yes yes yes", String.join(" ", s.ask("all").stream().map(r -> about(r, label)).toList()), "without it");
    s = switch (label) {
      case "EXT-X-PART" -> SmallStream.of("ts", COMMON, "#EXT-X-PART-INF:PART-TARGET=1", "#EXT-X-PART:DURATION=1,URI=\"1.1.ts\"");
      case "interstitials" -> SmallStream.of("ts", COMMON, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z",
          "#EXT-X-DATERANGE:ID=\"1\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T00:00:06Z\",X-ASSET-URI=\"ad.m3u8\"");
      case "EXT-X-GAP" -> SmallStream.of("ts", COMMON, "#EXT-X-GAP");
      case "EXT-X-START" -> SmallStream.of("ts", COMMON, "#EXT-X-START:TIME-OFFSET=2");
      case "EXT-X-CONTENT-STEERING" -> SmallStream.master("#EXT-X-CONTENT-STEERING:SERVER-URI=\"steering.json\"", quality(COMMON, "video.m3u8"))
          .with("video.m3u8", segments("ts"));
      case "I-frame playlists" -> SmallStream.master("#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1000,URI=\"i.m3u8\"", quality(COMMON, "video.m3u8"))
          .with("video.m3u8", segments("ts"));
      case "closed captions" -> SmallStream.master(captions, quality(COMMON, "video.m3u8", "CLOSED-CAPTIONS=\"c\"")).with("video.m3u8", segments("ts"));
      default -> throw new IllegalArgumentException(label);
    };
    assertEquals(answers, String.join(" ", s.ask("all").stream().map(r -> about(r, label)).toList()));
    assertEquals(EVERYWHERE, s.answers(), "it plays all the same");
  }

  /** What is missing then, once for each kind. */
  @Test
  void whatIsMissingWithoutThem() {
    SmallStream s = SmallStream.master("#EXT-X-CONTENT-STEERING:SERVER-URI=\"steering.json\"", "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1000,URI=\"i.m3u8\"",
        "#EXT-X-START:TIME-OFFSET=2", quality(COMMON, "video.m3u8")).with("video.m3u8", segments("ts", "#EXT-X-GAP"));
    assertEquals(List.of("It ignores EXT-X-CONTENT-STEERING (it doesn't change to another CDN), EXT-X-GAP (it asks for files that aren't there) and "
        + "EXT-X-START (it starts at its usual place)."), s.points("tizen", Kind.IGNORED));
    assertEquals(List.of("It ignores I-frame playlists (there are no pictures while seeking)."), s.points("video.js", Kind.IGNORED));
    assertEquals(List.of("Its documentation on HLS doesn't mention EXT-X-CONTENT-STEERING, EXT-X-GAP, EXT-X-START."), s.points("cast", Kind.NOT_DOCUMENTED));
    SmallStream ads = SmallStream.of("ts", COMMON,
        "#EXT-X-DATERANGE:ID=\"1\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T00:00:00Z\",X-ASSET-URI=\"ad.m3u8\"");
    assertEquals(List.of("It ignores interstitials (viewers don't see them)."), ads.points("webos"));
    assertEquals(List.of("The app has to use HlsInterstitialsAdsLoader, or the interstitials aren't played."), ads.points("android"));
    SmallStream live = SmallStream.of("ts", COMMON, "#EXT-X-PART-INF:PART-TARGET=1", "#EXT-X-PART:DURATION=1,URI=\"1.1.ts\"");
    assertEquals(List.of("It ignores EXT-X-PART (viewers are further behind the live moment)."), live.points("tizen:2020"));
    assertEquals(List.of("EXT-X-PART needs Tizen 6.0 (2021)."), live.points("tizen"));
    assertEquals(List.of(), live.points("tizen:2021"));
  }

  /** Only LG writes that its TVs know one subtitle track in a live stream. */
  @Test
  void severalSubtitlesInALiveStream() {
    String[] master = {rendition("SUBTITLES", "s", "English", "en.m3u8"), rendition("SUBTITLES", "s", "Deutsch", "de.m3u8"),
        quality(COMMON, "video.m3u8", "SUBTITLES=\"s\"")};
    SmallStream live = SmallStream.master(master).live("video.m3u8", segments("ts")).live("en.m3u8", segments("vtt")).live("de.m3u8", segments("vtt"));
    String ignored = "It ignores several subtitle tracks in a live stream (viewers don't see them).";
    assertEquals(List.of(ignored), live.points("webos:2026"));
    for (String player : List.of("hls.js", "shaka", "video.js", "apple", "android", "cast", "tizen:2026")) {
      assertEquals(List.of(), live.points(player), player);
    }
    assertEquals(List.of(), SmallStream.master(master).with("video.m3u8", segments("ts")).with("en.m3u8", segments("vtt")).with("de.m3u8", segments("vtt"))
        .points("webos:2026"));
    assertEquals(List.of(), SmallStream.master(master[0], master[2]).live("video.m3u8", segments("ts")).live("en.m3u8", segments("vtt")).points("webos:2026"));
  }

  // ---------------------------------------------------------------- subtitles

  /** TVs show WebVTT later than they play HLS. Nobody writes that IMSC isn't shown, but only three write that it is. */
  @Test
  void subtitles() {
    String[] master = {rendition("SUBTITLES", "s", "English", "en.m3u8"), quality(COMMON, "video.m3u8", "SUBTITLES=\"s\"")};
    SmallStream s = SmallStream.master(master).with("video.m3u8", segments("ts")).with("en.m3u8", segments("vtt"));
    assertEquals(EVERYWHERE, s.answers());
    for (String player : List.of("hls.js", "shaka", "video.js", "apple", "android", "cast", "webos:2018", "tizen:2017")) {
      assertEquals(List.of(), s.points(player), player);
    }
    assertEquals(List.of("WebVTT needs webOS TV 4.0 (2018)."), s.points("webos:2017"));
    assertEquals(List.of("WebVTT needs Tizen 3.0 (2017)."), s.points("tizen:2016"));
    assertEquals("partly", s.answer("tizen:2016"));

    s.with("en.m3u8", segments("m4s"));
    for (String player : List.of("hls.js", "shaka", "apple")) {
      assertEquals(List.of(), s.points(player), player);
    }
    for (String player : List.of("video.js", "android", "cast", "webos:2026", "tizen:2026")) {
      assertEquals(List.of("Its documentation on HLS doesn't mention IMSC (TTML in fMP4)."), s.points(player), player);
    }
  }

  // ---------------------------------------------------------------- the reasons

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
      hls.js   | m4s | hvc1.2.4.L123.B0       |                | HEVC depends on the browser.
      hls.js   | ts  | avc1.64001f,ec-3       |                | E-AC-3 in MPEG-TS isn't supported.
      hls.js   | ec3 |                        |                | Packed E-AC-3 isn't supported.
      hls.js   | m4s | avc1.64001f            | SAMPLE-AES     | SAMPLE-AES with an identity key in fMP4 isn't supported.
      hls.js   | m4s | avc1.64001f            | Widevine       | Widevine doesn't work in Safari.
      shaka    | m4s | avc1.64001f            | FairPlay       | FairPlay works only in Safari.
      shaka    | m4s | avc1.64001f            | SAMPLE-AES-CTR | SAMPLE-AES-CTR with an identity key needs a browser with ClearKey.
      video.js | m4s | avc1.64001f            | PlayReady      | PlayReady works only in Edge.
      video.js | ts  | avc1.64001f            | SAMPLE-AES     | SAMPLE-AES with an identity key isn't supported.
      video.js | mp3 |                        |                | Packed MP3 isn't supported.
      apple    | ts  | hvc1.2.4.L123.B0       |                | HEVC in MPEG-TS isn't supported.
      apple    | m4s | hev1.2.4.L123.B0       |                | HEVC as hev1 has no picture on some devices, which need hvc1.
      apple    | m4s | av01.0.05M.08          |                | AV1 depends on the device.
      apple    | m4s | avc1.64001f            | Widevine       | Widevine isn't supported.
      apple    | m4s | avc1.64001f,ac-4       |                | Its documentation on HLS doesn't mention AC-4.
      apple    | ts  | avc1.64001f,Opus       |                | Its documentation on HLS doesn't mention Opus in MPEG-TS.
      android  | m4s | hvc1.2.4.L123.B0       |                | HEVC depends on the device.
      android  | m4s | avc1.64001f            | PlayReady      | PlayReady works only on Android TV.
      cast     | ts  | avc1.64001f,ac-3       |                | AC-3 is only passed on, so the TV or the receiver has to play it.
      cast     | m4s | hvc1.2.4.L123.B0       |                | HEVC needs a Chromecast Ultra, a Chromecast with Google TV or a Google TV Streamer.
      cast     | m4s | av01.0.05M.08          |                | AV1 needs a Google TV Streamer.
      cast     | m4s | avc1.64001f            |                | The app has to say that the segments are fMP4 (hlsSegmentFormat, hlsVideoSegmentFormat).
      cast     | aac |                        |                | The app has to say what the sound is packed in (hlsSegmentFormat).
      cast     | mp3 |                        |                | The app has to say what the sound is packed in (hlsSegmentFormat).
      cast     | ac3 |                        |                | The app has to say what the sound is packed in (hlsSegmentFormat).
      cast     | ec3 |                        |                | The app has to say what the sound is packed in (hlsSegmentFormat).
      webos    | ts  | hvc1.2.4.L123.B0       |                | HEVC needs webOS TV 2.0 (2015).
      webos    | m4s | avc1.64001f            |                | fMP4 needs webOS TV 5.0 (2020).
      webos    | m4s | av01.0.05M.08          |                | fMP4 and AV1 need webOS TV 5.0 (2020).
      webos    | aac |                        |                | Its documentation on HLS doesn't mention packed AAC.
      webos    | ts  | avc1.64001f            | Widevine       | Widevine isn't supported.
      tizen    | m4s | avc1.64001f            | AES-128        | AES-128 in fMP4 isn't supported.
      tizen    | m4s | avc1.64001f            | Widevine       | fMP4 and Widevine need Tizen 3.0 (2017).
      tizen    | ts  | avc1.64001f            | PlayReady      | PlayReady in MPEG-TS isn't supported.
      tizen    | ts  | avc1.64001f            | ClearKey       | ClearKey needs Tizen 2.4 (2016).
      """)
  void whatTheReasonIs(String player, String extension, String codecs, String encryption, String reason) {
    SmallStream s = encryption == null ? SmallStream.of(extension, codecs) : SmallStream.of(extension, codecs, key(encryption));
    assertTrue(s.points(player).contains(reason), s.points(player).toString());
  }

  @Test
  void aStreamThatNeedsNothingSpecial() {
    for (PlayerReport r : SmallStream.of("ts", COMMON).ask("all")) {
      assertEquals(List.of(), r.points(), r.name());
    }
  }

  // ---------------------------------------------------------------- the guide

  /** When a player here changes, its guide has to change as well. */
  @Test
  void theGuideNamesThemAll() throws IOException {
    String guide = Files.readString(Path.of("docs/players.md"));
    for (Docs d : KnownPlayers.ALL) {
      String row = guide.lines().filter(l -> l.startsWith("| `" + d.id + "` | ")).findFirst().orElseThrow(() -> new AssertionError(d.id));
      for (String source : d.sources) {
        assertTrue(guide.contains("](" + source + ")"), source);
      }
      if (d.tv()) {
        assertTrue(row.contains("from " + d.release(d.oldest()).version() + " (" + d.oldest() + ") to " + d.version.replaceAll(".* ", "") + " (" + d.newest() + ")"),
            row);
      } else if (d.version != null) {
        assertTrue(row.contains(" " + d.version), row);
      }
    }
    assertEquals(List.of("hls.js", "shaka", "video.js", "apple", "android", "cast", "webos", "tizen"), Players.names());
    assertEquals(new Known("tizen", "Samsung Tizen TV", "2.3 to 10.0", 2015, 2026), Players.known().get(7));
    assertEquals(new Known("apple", "Apple devices and Safari", null, null, null), Players.known().get(3));
  }
}
