package ai.hlsanalyzer.drm;

import static ai.hlsanalyzer.testutil.DrmMedia.COMMON;
import static ai.hlsanalyzer.testutil.DrmMedia.KEY_A;
import static ai.hlsanalyzer.testutil.DrmMedia.KEY_B;
import static ai.hlsanalyzer.testutil.DrmMedia.PLAYREADY;
import static ai.hlsanalyzer.testutil.DrmMedia.base64;
import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.clearVideo;
import static ai.hlsanalyzer.testutil.DrmMedia.cut;
import static ai.hlsanalyzer.testutil.DrmMedia.data;
import static ai.hlsanalyzer.testutil.DrmMedia.encryptedAudio;
import static ai.hlsanalyzer.testutil.DrmMedia.encryptedVideo;
import static ai.hlsanalyzer.testutil.DrmMedia.entry;
import static ai.hlsanalyzer.testutil.DrmMedia.fairPlayKey;
import static ai.hlsanalyzer.testutil.DrmMedia.init;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.keyIdAttribute;
import static ai.hlsanalyzer.testutil.DrmMedia.playReady;
import static ai.hlsanalyzer.testutil.DrmMedia.playReadyKey;
import static ai.hlsanalyzer.testutil.DrmMedia.pssh;
import static ai.hlsanalyzer.testutil.DrmMedia.track;
import static ai.hlsanalyzer.testutil.DrmMedia.ts;
import static ai.hlsanalyzer.testutil.DrmMedia.widevine;
import static ai.hlsanalyzer.testutil.DrmMedia.widevineKey;
import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.drm.DrmInspector.Inspection;
import ai.hlsanalyzer.drm.DrmInspector.KeyTag;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class DrmInspectorTest {

  private static final String AES = "SAMPLE-AES";
  private static final String KEYS = lines(fairPlayKey(AES), widevineKey(AES, widevine("cbcs", KEY_A)),
      playReadyKey(AES, playReady("AESCBC", KEY_A)));
  private static final String MAP = "#EXT-X-MAP:URI=\"init.mp4\"";
  private static final String SEGMENT = "#EXTINF:6,\na.m4s";

  private static byte[] video(String keyId) {
    return init(track(1, "vide", encryptedVideo("cbcs", keyId)));
  }

  private static String widevineFor(String keyId) {
    return widevineKey(AES, widevine("cbcs", keyId));
  }

  private static void clean(Inspection i) {
    assertEquals(List.of(), i.findings(), describe(i.findings()));
    assertNull(i.problem());
  }

  @Nested
  class KeyTags {

    @Test
    void eachTagIsExplained() {
      Inspection i = DrmInspector.inspect(KEYS, null);
      clean(i);
      assertEquals(List.of(), i.drm());
      assertEquals(List.of(), i.tracks());
      assertEquals(List.of("FairPlay", "Widevine", "PlayReady"), i.keys().stream().map(KeyTag::system).toList());
      assertEquals(new KeyTag(1, "EXT-X-KEY", AES, "cbcs", "FairPlay", "com.apple.streamingkeydelivery", "skd://key", null, null, null),
          i.keys().get(0));
      KeyTag w = i.keys().get(1);
      assertEquals(2, w.line());
      assertNull(w.uri(), "its data is shown instead");
      assertEquals(List.of(KEY_A), w.data().keyIds());
    }

    @Test
    void theStreamsOwnKey() {
      assertEquals(new KeyTag(1, "EXT-X-KEY", "AES-128", null, null, "identity", "k.bin", null, null, null),
          DrmInspector.inspect("#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"", null).keys().get(0));
      KeyTag none = DrmInspector.inspect("#EXT-X-KEY:METHOD=NONE", null).keys().get(0);
      assertEquals("NONE", none.method());
      assertNull(none.uri());
    }

    @Test
    void keyIdAttributeAndProblemOfTheData() {
      KeyTag k = DrmInspector.inspect(widevineKey(AES, new byte[2]) + "," + keyIdAttribute(KEY_B), null).keys().get(0);
      assertEquals(KEY_B, k.keyId());
      assertNull(k.data());
      assertEquals("is neither a pssh box nor a PlayReady Object", k.problem());
    }

    /** Without segments, the tags are for the same ones. */
    @Test
    void tagsAloneAreCompared() {
      Inspection i = DrmInspector.inspect("\n  " + widevineFor(KEY_A) + "\n" + playReadyKey(AES, playReady("AESCBC", KEY_B)) + "\n\n", null);
      assertEquals(List.of("DRM_KEY_IDS_DIFFER"), codes(i.findings()), describe(i.findings()));
      assertEquals(2, i.findings().get(0).line());
      assertEquals(List.of(), DrmInspector.inspect(widevineKey("SAMPLE-AES-CTR", widevine("cenc", KEY_A)), null).findings(),
          "nothing says that these segments aren't fMP4");
    }

    @Test
    void aWholePlaylist() {
      Inspection i = DrmInspector.inspect(lines("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-KEY:METHOD=SAMPLE-AES-CTR,URI=\"k\"",
          SEGMENT, "#EXT-X-KEY:METHOD=NONE", SEGMENT, widevineFor(KEY_A), SEGMENT), null);
      assertEquals(List.of("DRM_CTR_NEEDS_FMP4"), codes(i.findings()), describe(i.findings()));
      assertEquals(List.of(3, 6, 9), i.keys().stream().map(KeyTag::line).toList());
    }

    @Test
    void sessionKeys() {
      Inspection i = DrmInspector.inspect(KEYS.replace("EXT-X-KEY", "EXT-X-SESSION-KEY"), null);
      clean(i);
      assertEquals(List.of("EXT-X-SESSION-KEY"), i.keys().stream().map(KeyTag::tag).distinct().toList());
    }

    @Test
    void playlistWithoutKeys() {
      Inspection i = DrmInspector.inspect(lines("#EXTM3U", SEGMENT), null);
      assertEquals("There is no EXT-X-KEY in this text.", i.problem());
      assertEquals(List.of(), i.keys());
    }
  }

  @Nested
  class DataAlone {

    @Test
    void base64AndHexadecimalDigits() {
      byte[] b = widevine("cbcs", KEY_A);
      String hex = HexFormat.of().formatHex(b);
      for (String text : List.of(base64(b), "  \"" + base64(b) + "\"\n", base64(b).substring(0, 9) + "\r\n\t" + base64(b).substring(9),
          data(b), hex, "0x" + hex.toUpperCase(java.util.Locale.ROOT), hex.replaceAll("..", "$0 "))) {
        Inspection i = DrmInspector.inspect(text, null);
        clean(i);
        assertEquals(List.of(List.of(KEY_A)), i.drm().stream().map(DrmData::keyIds).toList(), text);
      }
    }

    @Test
    void playReadyObject() {
      assertEquals("PlayReady Object, header 4.3.0.0", DrmInspector.inspect(base64(playReady("AESCTR", KEY_A)), null).drm().get(0).format());
    }

    @Test
    void severalBoxesInARow() {
      Inspection i = DrmInspector.inspect(base64(join(widevine("cbcs", KEY_A), pssh(PLAYREADY, playReady("AESCBC", KEY_A)),
          pssh(COMMON, new byte[0], KEY_A))), null);
      clean(i);
      assertEquals(List.of("Widevine", "PlayReady", "W3C common"), i.drm().stream().map(DrmData::system).toList());
    }

    /** Streams with many qualities have a key for each. None of these boxes is wrong. */
    @Test
    void fortyBoxesInARow() {
      byte[] all = new byte[0];
      for (int i = 0; i < 40; i++) {
        all = join(all, widevine("cbcs", KEY_A));
      }
      assertNull(DrmInspector.inspect(base64(all), null).problem());
    }

    @Test
    void whatCannotBeRead() {
      assertEquals("This text is neither a key tag of a playlist nor Base64.", DrmInspector.inspect("hello, world!", null).problem());
      assertEquals("This text is neither a pssh box nor a PlayReady Object.", DrmInspector.inspect("AAAA", null).problem());
      assertEquals("This text is a pssh box of 56 bytes, but has 55.", DrmInspector.inspect(base64(cut(widevine("cbcs", KEY_A), 55)), null)
          .problem());
      assertEquals("This text is neither a pssh box nor a PlayReady Object.",
          DrmInspector.inspect(base64(join(widevine("cbcs", KEY_A), new byte[3])), null).problem());
      assertEquals("This text is empty.", DrmInspector.inspect("\"\"", null).problem());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " \n\t"})
    void nothing(String text) {
      assertEquals(new Inspection(List.of(), List.of(), List.of(), List.of(), null), DrmInspector.inspect(text, null));
    }
  }

  @Nested
  class Files {

    private static final String NO_MEDIA = "There is no audio, video or DRM data in this file. It should be an initialization section of "
        + "fMP4, the file in EXT-X-MAP, or an MPEG-TS segment.";

    @Test
    void initializationSection() {
      byte[] file = join(init(track(1, "vide", encryptedVideo("cbcs", KEY_A)), track(2, "soun", encryptedAudio("cbcs", KEY_B))),
          widevine("cbcs", KEY_A));
      Inspection i = DrmInspector.inspect(null, file);
      clean(i);
      assertEquals(List.of(KEY_A, KEY_B), i.tracks().stream().map(Protection.Track::keyId).toList());
      assertEquals("Widevine", i.drm().get(0).system());
    }

    @Test
    void transportStream() {
      Inspection i = DrmInspector.inspect("", ts(0xDB, 0xCF));
      clean(i);
      assertEquals(List.of("H.264", "AAC"), i.tracks().stream().map(Protection.Track::format).toList());
    }

    @Test
    void dataOfDrmSystems() {
      assertEquals("pssh box, version 0", DrmInspector.inspect(null, widevine("cbcs", KEY_A)).drm().get(0).format());
      assertEquals(2, DrmInspector.inspect(null, join(widevine("cbcs", KEY_A), widevine("cbcs", KEY_B))).drm().size());
      assertEquals("PlayReady Object, header 4.3.0.0", DrmInspector.inspect(null, playReady("AESCBC", KEY_A)).drm().get(0).format());
    }

    @Test
    void whatHasNoMedia() {
      for (byte[] b : List.of(new byte[0], new byte[500], ts(0x15), init(track(1, "text", entry("text", "wvtt"))),
          "#EXTM3U".getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
        assertEquals(NO_MEDIA, DrmInspector.inspect(null, b).problem());
      }
    }
  }

  /** The keys of a text with the tracks of a file. */
  @Nested
  class Together {

    private List<String> found(String text, byte[] file) {
      Inspection i = DrmInspector.inspect(text, file);
      assertNull(i.problem());
      return codes(i.findings());
    }

    @Test
    void whatFits() {
      assertEquals(List.of(), found(KEYS, video(KEY_A)));
      assertEquals(List.of(), found(KEYS.replace("EXT-X-KEY", "EXT-X-SESSION-KEY"), video(KEY_A)));
      assertEquals(List.of(), found(KEYS, ts(0xDB, 0xCF)));
      assertEquals(List.of(), found("#EXT-X-KEY:METHOD=NONE", init(track(1, "vide", clearVideo()))));
    }

    @Test
    void whatDoesNotFit() {
      assertEquals(List.of("DRM_KEY_ID_MISMATCH"), found(KEYS, video(KEY_B)));
      assertEquals(List.of("DRM_SCHEME_MISMATCH"), found(KEYS, init(track(1, "vide", encryptedVideo("cenc", KEY_A)))));
      assertEquals(List.of("DRM_MEDIA_NOT_ENCRYPTED"), found(KEYS, init(track(1, "vide", clearVideo()))));
      assertEquals(List.of("DRM_MEDIA_NOT_ENCRYPTED"), found(KEYS, ts(0x1B, 0x0F)));
      assertEquals(List.of("DRM_KEY_MISSING"), found("#EXT-X-KEY:METHOD=NONE", video(KEY_A)));
      assertNull(DrmInspector.inspect(KEYS, video(KEY_B)).findings().get(0).source());
    }

    /** It has an entry for the clear lead, which comes first in this file, and one for the rest. */
    @Test
    void clearLead() {
      assertEquals(List.of(), found(KEYS, init(track(1, "vide", clearVideo(), encryptedVideo("cbcs", KEY_A)))));
      assertEquals(List.of(), found(KEYS, init(track(1, "vide", encryptedVideo("cbcs", KEY_A), clearVideo()))));
    }

    /** The second key replaces the first, because it has the same KEYFORMAT. */
    @Test
    void theKeysOfTheLastSegmentCount() {
      assertEquals(List.of(), found(lines("#EXTM3U", MAP, widevineFor(KEY_A), SEGMENT, widevineFor(KEY_B), SEGMENT), video(KEY_B)));
    }

    @Test
    void keysBeforeMethodNoneDoNotCount() {
      assertEquals(List.of(), found(lines("#EXTM3U", MAP, widevineFor(KEY_A), SEGMENT, "#EXT-X-KEY:METHOD=NONE", SEGMENT,
          widevineFor(KEY_B), SEGMENT), video(KEY_B)));
    }

    /** A master playlist names the keys of all qualities. */
    @Test
    void allSessionKeysCount() {
      String master = lines("#EXTM3U", widevineFor(KEY_A), widevineFor(KEY_B), "#EXT-X-STREAM-INF:BANDWIDTH=1", "v.m3u8")
          .replace("EXT-X-KEY", "EXT-X-SESSION-KEY");
      assertEquals(List.of(), found(master, video(KEY_A)));
      assertEquals(List.of(), found(master, video(KEY_B)));
    }
  }

  @Nested
  class Robustness {

    private final byte[] file = join(init(track(1, "vide", encryptedVideo("cbcs", KEY_A), clearVideo())), widevine("cbcs", KEY_A));

    private void soon(String text, byte[] bytes) {
      long start = System.nanoTime();
      Inspection i = DrmInspector.inspect(text, bytes);
      long millis = (System.nanoTime() - start) / 1_000_000;
      assertTrue(millis < TimeLimit.millis(2000), millis + " ms for " + text);
      i.findings().forEach(f -> assertFalse(f.message().isBlank()));
      i.drm().forEach(d -> assertNotNull(d.system()));
    }

    @Test
    void everyCut() {
      String text = KEYS + widevineFor(KEY_B) + "," + keyIdAttribute(KEY_A);
      for (int n = 0; n <= text.length(); n++) {
        soon(text.substring(0, n), n % 10 == 0 ? file : null);
      }
      String data = base64(join(widevine("cbcs", KEY_A), playReady("AESCBC", KEY_A)));
      for (int n = 0; n <= data.length(); n++) {
        soon(data.substring(0, n), null);
      }
      for (byte[] b : List.of(file, ts(0xDB, 0xCF), playReady("AESCBC", KEY_A))) {
        for (int n = 0; n <= b.length; n++) {
          soon(KEYS, cut(b, n));
        }
      }
    }

    @Test
    void changedCharactersAndBytes() {
      Random random = new Random(20261220);
      String letters = "\n\r ,:;=\"#/+-_%0x1AaZz\u0000é\uD83C";
      byte[] transport = ts(0xDB, 0xCF);
      for (int i = 0; i < 5000; i++) {
        StringBuilder text = new StringBuilder(i % 2 == 0 ? KEYS : base64(widevine("cbcs", KEY_A)));
        byte[] b = (i % 3 == 0 ? transport : file).clone();
        for (int k = random.nextInt(4); k >= 0; k--) {
          text.setCharAt(random.nextInt(text.length()), letters.charAt(random.nextInt(letters.length())));
          b[random.nextInt(b.length)] = (byte) random.nextInt(256);
        }
        soon(text.toString(), b);
      }
    }

    @Test
    void largeInput() {
      soon("A".repeat(4_000_000), null);
      soon("#EXT-X-KEY:" + ",".repeat(4_000_000), null);
      soon(null, new byte[8 * 1024 * 1024]);
      soon(null, box("pssh", new byte[8 * 1024 * 1024]));
    }
  }
}
