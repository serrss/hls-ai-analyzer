package ai.hlsanalyzer.players;

import static ai.hlsanalyzer.players.SmallStream.COMMON;
import static ai.hlsanalyzer.players.SmallStream.segment;
import static ai.hlsanalyzer.players.SmallStream.segments;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.probe.ProbeResult.StreamInfo;
import ai.hlsanalyzer.testutil.Fixtures;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** How {@code --players} reads what a stream is made of: names of files, items of CODECS, what ffprobe says, and keys. */
class StreamNeedsTest {

  // ---------------------------------------------------------------- codecs

  @ParameterizedTest
  @CsvSource({"avc1.64001f, H.264", "avc3.42E01E, H.264", "AVC1.64001F, H.264", "hvc1.1.6.L93.B0, HEVC", "hev1.1.6.L93.B0, HEVC as hev1", "dvh1.05.06, Dolby Vision",
      "dvhe.08.07, Dolby Vision", "dva1.09.05, Dolby Vision", "dvav.09.05, Dolby Vision", "dav1.10.09, Dolby Vision", "av01.0.08M.10, AV1", "vp09.02.10.10, VP9",
      "vp9, VP9", "mp4a.40.2, AAC", "mp4a.40.5, AAC", "mp4a.40.29, AAC", "mp4a.67, AAC", "mp4a.40.42, xHE-AAC", "mp4a.40.34, MP3", "mp4a.6B, MP3", "mp4a.69, MP3",
      "ac-3, AC-3", "mp4a.a5, AC-3", "ec-3, E-AC-3", "mp4a.A6, E-AC-3", "ac-4.02.01.03, AC-4", "dtsc, DTS", "dtse, DTS", "dtsh, DTS", "dtsl, DTS", "dtsx, DTS",
      "fLaC, FLAC", "Opus, Opus", "alac, ALAC", "mhm1.0x0D, mhm1", "s263.0.1, s263", "theirowncodec.1, theirownco…"})
  void anItemOfCodecs(String item, String name) {
    assertEquals(name, Codec.of(item).label());
  }

  /** Subtitles and captions of their own are in CODECS, too, and nobody decodes them. */
  @ParameterizedTest
  @ValueSource(strings = {"stpp", "stpp.ttml.im1t", "stpp.ttml.im2t", "wvtt", "tx3g", "c608", "c708", "", " ", "."})
  void anItemThatIsNoPictureAndNoSound(String item) {
    assertNull(Codec.of(item));
  }

  @ParameterizedTest
  @CsvSource({"video, h264, H.264", "video, hevc, HEVC", "video, av1, AV1", "video, vp9, VP9", "audio, aac, AAC", "audio, mp3, MP3", "audio, ac3, AC-3",
      "audio, eac3, E-AC-3", "audio, ac4, AC-4", "audio, dts, DTS", "audio, flac, FLAC", "audio, opus, Opus", "audio, alac, ALAC"})
  void whatFfprobeCallsIt(String type, String name, String codec) {
    assertEquals(codec, Codec.of(new StreamInfo(type, name, null, null, null, null, null, null)).label());
  }

  @ParameterizedTest
  @CsvSource({"data, timed_id3", "data, bin_data", "subtitle, eia_608", "video, mjpeg", "video, png", "video,", ", h264"})
  void whatFfprobeFindsAndNobodyPlays(String type, String name) {
    assertNull(Codec.of(new StreamInfo(type, name, null, null, null, null, null, null)));
  }

  /** Old channels have MPEG-2 video. No player here names it, and in CODECS it would be a codec that isn't documented. */
  @Test
  void picturesThatNoPlayerNames() {
    SmallStream declared = SmallStream.of("ts", "mp4v.61,mp4a.40.2");
    assertEquals("maybe maybe maybe maybe maybe maybe maybe-2014 maybe-2015", declared.answers());
    assertEquals(declared.answers(), SmallStream.of("ts", null).read("video.m3u8", segment("mpegts", List.of("mpeg2video", "aac"))).answers());
  }

  // ---------------------------------------------------------------- names of files

  private static MediaSegment file(String name, String... before) {
    return Fixtures.parse(("#EXTM3U\n#EXT-X-TARGETDURATION:6\n" + String.join("\n", before) + (before.length == 0 ? "" : "\n") + "#EXTINF:6,\n" + name).split("\n"))
        .segments().get(0);
  }

  @ParameterizedTest
  @CsvSource({"1.ts, MPEG-TS", "1.TS, MPEG-TS", "1.m2ts, MPEG-TS", "1.ts?token=a.mp4, MPEG-TS", "v.mp4/1.ts, MPEG-TS", "1.mp4, fMP4", "1.m4s, fMP4", "1.m4v, fMP4",
      "1.m4a, fMP4", "1.m4f, fMP4", "1.cmfv, fMP4", "1.cmfa, fMP4", "1.cmft, fMP4", "1.aac, packed AAC", "1.adts, packed AAC", "1.mp3, packed MP3",
      "1.ac3, packed AC-3", "1.ec3, packed E-AC-3", "1.eac3, packed E-AC-3", "1.vtt, WebVTT", "1.webvtt, WebVTT",
      "https://cdn.example.com/a.b/1.ts#t=1, MPEG-TS"})
  void theNameOfAFile(String name, String packed) {
    assertEquals(packed, Packed.of(file(name)).label());
  }

  @ParameterizedTest
  @ValueSource(strings = {"1", "segment/1", "1.", "1.bin", "a.ts/1", "1.jpg", "data:video/mp2t;base64,AAAA", "https://example.com", "http://["})
  void aNameThatSaysNothing(String name) {
    assertNull(Packed.of(file(name)));
  }

  /** Only fMP4 needs an initialization section, but it can also belong to MPEG-TS. */
  @Test
  void anInitializationSection() {
    assertEquals(Packed.FMP4, Packed.of(file("1", "#EXT-X-MAP:URI=\"init\"")));
    assertEquals(Packed.FMP4, Packed.of(file("1.mp4", "#EXT-X-MAP:URI=\"init.mp4\"")));
    assertEquals(Packed.TS, Packed.of(file("1.ts", "#EXT-X-MAP:URI=\"init.ts\"")));
  }

  // ---------------------------------------------------------------- keys

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
      METHOD=AES-128,URI="k"                                                                         | AES-128
      METHOD=AES-128,URI="k",KEYFORMAT="identity"                                                    | AES-128
      METHOD=AES-256,URI="k"                                                                         | AES-256
      METHOD=SAMPLE-AES,URI="k",KEYFORMAT="identity",KEYFORMATVERSIONS="1"                           | SAMPLE-AES with an identity key
      METHOD=SAMPLE-AES-CTR,URI="k"                                                                  | SAMPLE-AES-CTR with an identity key
      METHOD=SAMPLE-AES,URI="skd://k",KEYFORMAT="com.apple.streamingkeydelivery"                     | FairPlay
      METHOD=SAMPLE-AES-CTR,URI="data:,x",KEYFORMAT="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"  | Widevine
      METHOD=SAMPLE-AES-CTR,URI="data:,x",KEYFORMAT="urn:uuid:EDEF8BA9-79D6-4ACE-A3C8-27DCD51D21ED"  | Widevine
      METHOD=SAMPLE-AES-CTR,URI="data:,x",KEYFORMAT="com.widevine"                                   | Widevine
      METHOD=SAMPLE-AES,URI="data:,x",KEYFORMAT="com.microsoft.playready"                            | PlayReady
      METHOD=SAMPLE-AES,URI="data:,x",KEYFORMAT="urn:uuid:9a04f079-9840-4286-ab92-e65be0885f95"      | PlayReady
      METHOD=SAMPLE-AES-CTR,URI="data:,x",KEYFORMAT="org.w3.clearkey"                                | ClearKey
      METHOD=SAMPLE-AES,URI="k",KEYFORMAT="com.example.drm"                                          | the key format com.example.drm
      METHOD=SAMPLE-AES,URI="k",KEYFORMAT="urn:uuid:00000000-0000-0000-0000-000000000000-and-longer" | the key format urn:uuid:00000000-0000-0000-0000-0000000…
      METHOD=ROT-13,URI="k"                                                                          | this METHOD of encryption
      URI="k"                                                                                        | this METHOD of encryption
      """)
  void aKey(String attributes, String kind) {
    assertEquals(List.of(kind), Cipher.of(file("1.ts", "#EXT-X-KEY:" + attributes).keys()).stream().map(Cipher::label).toList());
  }

  /** A stream with other names than usual is still the same stream. */
  @Test
  void theWholeStream() {
    SmallStream s = SmallStream.of("cmfv", COMMON, "#EXT-X-MAP:URI=\"init.cmfv\"");
    assertEquals("yes yes yes yes yes yes 2020 2017", s.answers());
    assertEquals("yes yes yes yes yes yes 2014 2015", s.with("video.m3u8", segments("m2ts")).answers());
  }
}
