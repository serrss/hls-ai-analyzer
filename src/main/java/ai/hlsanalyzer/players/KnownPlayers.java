package ai.hlsanalyzer.players;

import static ai.hlsanalyzer.players.Cipher.AES_128;
import static ai.hlsanalyzer.players.Cipher.AES_256;
import static ai.hlsanalyzer.players.Cipher.CLEAR_KEY;
import static ai.hlsanalyzer.players.Cipher.FAIRPLAY;
import static ai.hlsanalyzer.players.Cipher.PLAYREADY;
import static ai.hlsanalyzer.players.Cipher.SAMPLE_AES;
import static ai.hlsanalyzer.players.Cipher.SAMPLE_AES_CTR;
import static ai.hlsanalyzer.players.Cipher.WIDEVINE;
import static ai.hlsanalyzer.players.Codec.AAC;
import static ai.hlsanalyzer.players.Codec.AC3;
import static ai.hlsanalyzer.players.Codec.AC4;
import static ai.hlsanalyzer.players.Codec.ALAC;
import static ai.hlsanalyzer.players.Codec.AV1;
import static ai.hlsanalyzer.players.Codec.DOLBY_VISION;
import static ai.hlsanalyzer.players.Codec.DTS;
import static ai.hlsanalyzer.players.Codec.EAC3;
import static ai.hlsanalyzer.players.Codec.FLAC;
import static ai.hlsanalyzer.players.Codec.H264;
import static ai.hlsanalyzer.players.Codec.HEV1;
import static ai.hlsanalyzer.players.Codec.HEVC;
import static ai.hlsanalyzer.players.Codec.MP3;
import static ai.hlsanalyzer.players.Codec.OPUS;
import static ai.hlsanalyzer.players.Codec.VP9;
import static ai.hlsanalyzer.players.Codec.XHE_AAC;
import static ai.hlsanalyzer.players.Feature.BYTE_RANGES;
import static ai.hlsanalyzer.players.Feature.CAPTIONS;
import static ai.hlsanalyzer.players.Feature.CONTAINER_CHANGES;
import static ai.hlsanalyzer.players.Feature.DISCONTINUITY;
import static ai.hlsanalyzer.players.Feature.EMPTY_SDTP;
import static ai.hlsanalyzer.players.Feature.GAPS;
import static ai.hlsanalyzer.players.Feature.INTERSTITIALS;
import static ai.hlsanalyzer.players.Feature.I_FRAMES;
import static ai.hlsanalyzer.players.Feature.LIVE_SUBTITLES;
import static ai.hlsanalyzer.players.Feature.LOW_LATENCY;
import static ai.hlsanalyzer.players.Feature.OTHER_LENGTHS;
import static ai.hlsanalyzer.players.Feature.SOUND_APART;
import static ai.hlsanalyzer.players.Feature.START;
import static ai.hlsanalyzer.players.Feature.STEERING;
import static ai.hlsanalyzer.players.Feature.TINY_SEGMENTS;
import static ai.hlsanalyzer.players.Feature.TS_WITH_MAP;
import static ai.hlsanalyzer.players.Feature.VARIABLES;
import static ai.hlsanalyzer.players.Packed.FMP4;
import static ai.hlsanalyzer.players.Packed.TS;
import static ai.hlsanalyzer.players.Packed.WEBVTT;

import ai.hlsanalyzer.players.Docs.Level;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * What the makers of the players write about them, read on 26 December 2026. {@code docs/players.md} has the same in words. When
 * something here changes, the date and the versions have to change as well.
 */
final class KnownPlayers {

  private static final Set<Packed> ANY = EnumSet.allOf(Packed.class);
  private static final Set<Packed> NO_MP4 = EnumSet.complementOf(EnumSet.of(FMP4));
  private static final Set<Packed> NO_TS = EnumSet.complementOf(EnumSet.of(TS));
  private static final Set<Packed> MP4 = EnumSet.of(FMP4);
  private static final Set<Packed> ONLY_TS = EnumSet.of(TS);
  private static final String BROWSER = "the browser";
  private static final String DEVICE = "the device";
  private static final String PASSED_ON = "is only passed on, so the TV or the receiver has to play it";
  private static final String SAY_SOUND = "The app has to say what the sound is packed in (hlsSegmentFormat).";

  /** In the order of the reports: web, phones and boxes, TVs. */
  static final List<Docs> ALL = List.of(hlsJs(), shaka(), videoJs(), apple(), android(), cast(), webOs(), tizen());

  private KnownPlayers() {}

  private static Docs web(String id, String name, String version, String... sources) {
    return new Docs(id, name, version, true, sources)
        .plays(FMP4, H264, AAC)
        .depends(BROWSER, FMP4, HEVC, HEV1, DOLBY_VISION, AV1, VP9, XHE_AAC, MP3, AC3, EAC3, FLAC, OPUS, ALAC)
        .opens(0, ANY, AES_128)
        // The order is the choice of a page that has several of them.
        .opens(Level.MAYBE, "doesn't work in Safari", MP4, WIDEVINE)
        .opens(Level.MAYBE, "works only in Safari", MP4, FAIRPLAY)
        .opens(Level.MAYBE, "works only in Edge", MP4, PLAYREADY)
        .shows(0, WEBVTT)
        .knows(CAPTIONS, STEERING, START)
        .says(Level.MAYBE, 0, EMPTY_SDTP, "an 'sdtp' box without entries keeps Safari from opening the stream (FMP4_SDTP_EMPTY)");
  }

  private static Docs hlsJs() {
    return web("hls.js", "hls.js", "1.7", "https://github.com/video-dev/hls.js/blob/v1.7.5/README.md")
        .plays(TS, H264, AAC, MP3)
        .depends(BROWSER, TS, HEVC, HEV1, AC3)
        .never(TS, EAC3)
        .plays(Packed.AAC, AAC)
        .plays(Packed.MP3, MP3)
        .depends(BROWSER, Packed.AC3, AC3)
        .never(Packed.EAC3, EAC3)
        .opens(0, ANY, AES_256)
        .opens(0, ONLY_TS, SAMPLE_AES)
        .neverOpens(NO_TS, SAMPLE_AES)
        .neverOpens(ONLY_TS, WIDEVINE, FAIRPLAY, PLAYREADY)
        .shows(0, FMP4)
        .needsSubtitles() // tried with 1.7.5 in Chrome
        .knows(LOW_LATENCY, INTERSTITIALS, GAPS, I_FRAMES, VARIABLES);
  }

  private static Docs shaka() {
    return web("shaka", "Shaka Player", "5.4", "https://github.com/shaka-project/shaka-player/blob/v5.4.0/README.md")
        .plays(TS, H264, AAC, MP3)
        .depends(BROWSER, TS, HEVC, HEV1, AC3, EAC3, OPUS)
        .plays(Packed.AAC, AAC)
        .plays(Packed.MP3, MP3)
        .depends(BROWSER, Packed.AC3, AC3)
        .depends(BROWSER, Packed.EAC3, EAC3)
        .opens(0, ANY, AES_256)
        .opens(Level.MAYBE, "needs a browser with ClearKey", MP4, SAMPLE_AES, SAMPLE_AES_CTR, CLEAR_KEY)
        .neverOpens(NO_MP4, SAMPLE_AES, SAMPLE_AES_CTR)
        .shows(0, FMP4)
        .knows(LOW_LATENCY, INTERSTITIALS, GAPS, I_FRAMES, VARIABLES);
  }

  private static Docs videoJs() {
    return web("video.js", "Video.js", "8", "https://github.com/videojs/http-streaming/blob/v3.17.6/docs/supported-features.md",
        "https://github.com/videojs/http-streaming/blob/v3.17.6/CHANGELOG.md")
        .plays(TS, H264, AAC)
        .never(TS, HEVC, HEV1, MP3, AC3, EAC3)
        .plays(Packed.AAC, AAC)
        .never(Packed.MP3, MP3)
        .never(Packed.AC3, AC3)
        .never(Packed.EAC3, EAC3)
        .neverOpens(ANY, SAMPLE_AES)
        .knows(LOW_LATENCY)
        .lacks(I_FRAMES, TS_WITH_MAP);
  }

  private static Docs apple() {
    return new Docs("apple", "Apple devices and Safari", null, false,
        "https://developer.apple.com/documentation/http-live-streaming/hls-authoring-specification-for-apple-devices")
        .plays(TS, H264, AAC, MP3, AC3, EAC3)
        .never(TS, HEVC, HEV1, DOLBY_VISION, AV1, FLAC, ALAC)
        .plays(FMP4, H264, HEVC, AAC, XHE_AAC, AC3, EAC3, FLAC, ALAC)
        .depends(DEVICE, FMP4, DOLBY_VISION, AV1)
        .says(Level.MAYBE, "has no picture on some devices, which need hvc1", FMP4, HEV1)
        .plays(Packed.AAC, AAC)
        .plays(Packed.MP3, MP3)
        .plays(Packed.AC3, AC3)
        .plays(Packed.EAC3, EAC3)
        .opens(0, ANY, AES_128, FAIRPLAY)
        .neverOpens(ANY, WIDEVINE, PLAYREADY, CLEAR_KEY, SAMPLE_AES_CTR)
        .shows(0, WEBVTT, FMP4)
        .knows(Feature.values())
        // Not from the documentation, but tried with macOS 26.5: AVPlayer refuses it, and so does Media Source in Safari.
        .says(Level.NO, 0, EMPTY_SDTP, "an 'sdtp' box without entries keeps the stream from opening (FMP4_SDTP_EMPTY)");
  }

  private static Docs android() {
    return new Docs("android", "Android (Media3)", "1.11", false, "https://developer.android.com/media/media3/exoplayer/hls",
        "https://developer.android.com/media/media3/exoplayer/drm", "https://github.com/androidx/media/blob/1.11.2/RELEASENOTES.md")
        .plays(TS, H264, AAC, MP3)
        .depends(DEVICE, TS, HEVC, HEV1, AC3, EAC3, AC4, DTS)
        .plays(FMP4, H264, AAC)
        .depends(DEVICE, FMP4, HEVC, HEV1, DOLBY_VISION, AV1, VP9, XHE_AAC, MP3, AC3, EAC3, AC4, DTS, FLAC, OPUS, ALAC)
        .plays(Packed.AAC, AAC)
        .plays(Packed.MP3, MP3)
        .depends(DEVICE, Packed.AC3, AC3)
        .depends(DEVICE, Packed.EAC3, EAC3)
        .opens(0, ANY, AES_128)
        .neverOpens(ANY, SAMPLE_AES, SAMPLE_AES_CTR, FAIRPLAY)
        .opens(0, MP4, WIDEVINE)
        .opens(Level.MAYBE, "works only on Android TV", MP4, PLAYREADY)
        .neverOpens(ONLY_TS, WIDEVINE, PLAYREADY)
        .shows(0, WEBVTT)
        .knows(CAPTIONS, LOW_LATENCY, STEERING, INTERSTITIALS, GAPS, START, VARIABLES)
        .step(INTERSTITIALS, "The app has to use HlsInterstitialsAdsLoader, or the interstitials aren't played.");
  }

  private static Docs cast() {
    return new Docs("cast", "Google Cast", null, false, "https://developers.google.com/cast/docs/media/streaming_protocols",
        "https://developers.google.com/cast/docs/media")
        .plays(TS, H264, AAC, MP3)
        .never(TS, HEVC, HEV1)
        .says(Level.MAYBE, PASSED_ON, TS, AC3, EAC3)
        .plays(FMP4, H264, AAC, MP3)
        .says(Level.MAYBE, "needs a Chromecast Ultra, a Chromecast with Google TV or a Google TV Streamer", FMP4, HEVC, HEV1)
        .says(Level.MAYBE, "needs a Google TV Streamer", FMP4, AV1)
        .depends(DEVICE, FMP4, DOLBY_VISION, VP9, FLAC, OPUS)
        .says(Level.MAYBE, PASSED_ON, FMP4, AC3, EAC3)
        .plays(Packed.AAC, AAC)
        .plays(Packed.MP3, MP3)
        .says(Level.MAYBE, PASSED_ON, Packed.AC3, AC3)
        .says(Level.MAYBE, PASSED_ON, Packed.EAC3, EAC3)
        .opens(0, ANY, AES_128)
        .opens(0, MP4, WIDEVINE)
        .neverOpens(ANY, FAIRPLAY)
        .shows(0, WEBVTT)
        .knows(CAPTIONS)
        .says(Level.MAYBE, 0, TINY_SEGMENTS, "segments shorter than 0.1 seconds aren't supported, and this stream has some")
        .lacks(I_FRAMES)
        .step(FMP4, "The app has to say that the segments are fMP4 (hlsSegmentFormat, hlsVideoSegmentFormat).")
        .step(Packed.AAC, SAY_SOUND).step(Packed.MP3, SAY_SOUND).step(Packed.AC3, SAY_SOUND).step(Packed.EAC3, SAY_SOUND);
  }

  private static Docs webOs() {
    return new Docs("webos", "LG webOS TV", "1.0 to 26", false, "https://webostv.developer.lge.com/develop/specifications/streaming-protocol-drm",
        "https://webostv.developer.lge.com/develop/specifications/video-audio-260",
        "https://webostv.developer.lge.com/develop/specifications/web-api-and-web-engine")
        .release("webOS TV 1.0", 2014).release("webOS TV 2.0", 2015).release("webOS TV 3.0", 2016).release("webOS TV 3.5", 2017)
        .release("webOS TV 4.0", 2018).release("webOS TV 4.5", 2019).release("webOS TV 5.0", 2020).release("webOS TV 6.0", 2021)
        .release("webOS TV 22", 2022).release("webOS TV 23", 2023).release("webOS TV 24", 2024).release("webOS TV 25", 2025)
        .release("webOS TV 26", 2026)
        .versions(3, 2014).versions(5, 2018).versions(7, 2020)
        .container(FMP4, 2020) // EXT-X-MAP came with version 6
        .plays(TS, H264, AAC, MP3, AC3, EAC3)
        .plays(2015, TS, HEVC, HEV1)
        .plays(FMP4, H264, HEVC, HEV1, AAC, MP3, AC3, EAC3)
        .plays(2020, FMP4, AV1)
        .opens(0, ANY, AES_128)
        .neverOpens(ANY, SAMPLE_AES, SAMPLE_AES_CTR, WIDEVINE, PLAYREADY, FAIRPLAY, CLEAR_KEY)
        .shows(2018, WEBVTT)
        .knows(2018, SOUND_APART, BYTE_RANGES)
        .says(Level.MAYBE, 2018, DISCONTINUITY, "it plays a discontinuity only when nothing but the timestamps changes")
        .lacks(OTHER_LENGTHS, CONTAINER_CHANGES, LIVE_SUBTITLES, I_FRAMES, INTERSTITIALS);
  }

  private static Docs tizen() {
    return new Docs("tizen", "Samsung Tizen TV", "2.3 to 10.0", false, "https://developer.samsung.com/smarttv/develop/specifications/general-specifications.html",
        "https://developer.samsung.com/smarttv/develop/specifications/media-specifications.html")
        .release("Tizen 2.3", 2015).release("Tizen 2.4", 2016).release("Tizen 3.0", 2017).release("Tizen 4.0", 2018).release("Tizen 5.0", 2019)
        .release("Tizen 5.5", 2020).release("Tizen 6.0", 2021).release("Tizen 6.5", 2022).release("Tizen 7.0", 2023).release("Tizen 8.0", 2024)
        .release("Tizen 9.0", 2025).release("Tizen 10.0", 2026)
        .versions(3, 2015).versions(7, 2016).versions(10, 2024)
        .container(FMP4, 2017)
        .plays(TS, H264, HEVC, HEV1, AAC, MP3, AC3, EAC3)
        .plays(FMP4, H264, HEVC, HEV1, AAC, MP3, AC3, EAC3)
        .plays(2020, FMP4, AV1)
        .opens(0, ONLY_TS, AES_128)
        .opens(2016, ONLY_TS, CLEAR_KEY)
        .opens(2017, ONLY_TS, SAMPLE_AES)
        .neverOpens(ONLY_TS, WIDEVINE, PLAYREADY, FAIRPLAY)
        .opens(2017, MP4, WIDEVINE, PLAYREADY)
        .neverOpens(MP4, AES_128, SAMPLE_AES, CLEAR_KEY, FAIRPLAY)
        .shows(2017, WEBVTT)
        .knows(2016, BYTE_RANGES, I_FRAMES)
        .knows(2017, SOUND_APART)
        .knows(2021, LOW_LATENCY)
        .knows(CAPTIONS)
        .lacks(TS_WITH_MAP, VARIABLES, STEERING, START, GAPS);
  }
}
