package ai.hlsanalyzer.drm;

import static ai.hlsanalyzer.testutil.DrmMedia.COMMON;
import static ai.hlsanalyzer.testutil.DrmMedia.KEY_A;
import static ai.hlsanalyzer.testutil.DrmMedia.KEY_B;
import static ai.hlsanalyzer.testutil.DrmMedia.KEY_C;
import static ai.hlsanalyzer.testutil.DrmMedia.PLAYREADY;
import static ai.hlsanalyzer.testutil.DrmMedia.WIDEVINE;
import static ai.hlsanalyzer.testutil.DrmMedia.clearAudio;
import static ai.hlsanalyzer.testutil.DrmMedia.clearVideo;
import static ai.hlsanalyzer.testutil.DrmMedia.cut;
import static ai.hlsanalyzer.testutil.DrmMedia.encryptedAudio;
import static ai.hlsanalyzer.testutil.DrmMedia.encryptedVideo;
import static ai.hlsanalyzer.testutil.DrmMedia.entry;
import static ai.hlsanalyzer.testutil.DrmMedia.fairPlayKey;
import static ai.hlsanalyzer.testutil.DrmMedia.field;
import static ai.hlsanalyzer.testutil.DrmMedia.header;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.init;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.keyGroups;
import static ai.hlsanalyzer.testutil.DrmMedia.keyIdAttribute;
import static ai.hlsanalyzer.testutil.DrmMedia.kid;
import static ai.hlsanalyzer.testutil.DrmMedia.playReady;
import static ai.hlsanalyzer.testutil.DrmMedia.playReadyKey;
import static ai.hlsanalyzer.testutil.DrmMedia.playReadyObject;
import static ai.hlsanalyzer.testutil.DrmMedia.pssh;
import static ai.hlsanalyzer.testutil.DrmMedia.scheme;
import static ai.hlsanalyzer.testutil.DrmMedia.segment;
import static ai.hlsanalyzer.testutil.DrmMedia.track;
import static ai.hlsanalyzer.testutil.DrmMedia.traf;
import static ai.hlsanalyzer.testutil.DrmMedia.ts;
import static ai.hlsanalyzer.testutil.DrmMedia.widevine;
import static ai.hlsanalyzer.testutil.DrmMedia.widevineKey;
import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class DrmRulesTest {

  private static final String MAP = "#EXT-X-MAP:URI=\"init.mp4\"";
  private static final String SEGMENT = "#EXTINF:6,\na.m4s";
  private static final String NONE = "#EXT-X-KEY:METHOD=NONE";
  private static final String AES = "SAMPLE-AES";
  private static final String CTR = "SAMPLE-AES-CTR";

  /** Keys for FairPlay, Widevine and PlayReady that fit together. */
  private static final String[] GOOD = {fairPlayKey(AES), widevineKey(AES, widevine("cbcs", KEY_A)),
      playReadyKey(AES, playReady("AESCBC", KEY_A))};

  /** The findings, which must be what docs/CHECKS.md says about their codes. */
  private static List<Finding> documented(List<Finding> findings) {
    for (Finding f : findings) {
      CheckCatalog.Check c = CheckCatalog.get().find(f.code()).orElseThrow(() -> new AssertionError(f.code() + " isn't documented"));
      assertEquals(c.severity(), f.severity().name(), f.code());
      assertTrue(List.of(c.reference().split("; ")).contains(f.reference()), f.code() + ": " + f.reference());
    }
    return findings;
  }

  /** The findings about a media playlist whose first line after the header, line 4, is the first one given. */
  private static List<Finding> playlist(String... lines) {
    List<String> all = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-TARGETDURATION:6", MAP));
    all.addAll(Arrays.asList(lines));
    return documented(DrmRules.playlist(parse(all.toArray(String[]::new))));
  }

  private static Finding only(List<Finding> findings, Severity severity, String code, Integer line) {
    assertEquals(List.of(code), codes(findings), describe(findings));
    Finding f = findings.get(0);
    assertEquals(severity, f.severity());
    assertEquals(line, f.line(), f.message());
    return f;
  }

  private static void says(Finding f, String... parts) {
    for (String p : parts) {
      assertTrue(f.message().contains(p), "'" + p + "' in: " + f.message());
    }
  }

  private static void clean(List<Finding> findings) {
    assertEquals(List.of(), findings, describe(findings));
  }

  private static String with(String key, String more) {
    return key + "," + more;
  }

  @Test
  void keysThatFitTogether() {
    clean(playlist(GOOD[0], GOOD[1], GOOD[2], SEGMENT, SEGMENT));
    clean(playlist(widevineKey(CTR, widevine("cenc", KEY_A)), playReadyKey(CTR, playReady("AESCTR", KEY_A)), SEGMENT));
    clean(playlist(SEGMENT));
    clean(playlist("#EXT-X-KEY:METHOD=AES-128,URI=\"k\"", SEGMENT));
    clean(playlist(GOOD));
    clean(DrmRules.playlist(parse("#EXTM3U")));
  }

  @Nested
  class CtrNeedsFmp4 {

    private final String ctr = widevineKey(CTR, widevine("cenc", KEY_A));

    private List<Finding> withoutMap(String... lines) {
      List<String> all = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-TARGETDURATION:6"));
      all.addAll(Arrays.asList(lines));
      return documented(DrmRules.playlist(parse(all.toArray(String[]::new))));
    }

    @Test
    void isReportedOnceAtTheKey() {
      Finding f = only(withoutMap(SEGMENT, ctr, SEGMENT, SEGMENT), Severity.ERROR, "DRM_CTR_NEEDS_FMP4", 5);
      assertEquals(Fixtures.BASE.toString(), f.source());
      assertEquals("RFC 8216bis, EXT-X-KEY", f.reference());
      says(f, "EXT-X-MAP");
    }

    @Test
    void otherSegmentsAreFine() {
      clean(withoutMap(GOOD[1], SEGMENT));
      clean(withoutMap(MAP, ctr, SEGMENT));
      clean(withoutMap(ctr, MAP, SEGMENT));
      clean(withoutMap(ctr, NONE, SEGMENT));
      clean(withoutMap(GOOD[1], SEGMENT, "#EXT-X-DISCONTINUITY", MAP, ctr, SEGMENT));
    }
  }

  @Nested
  class DataInvalid {

    @Test
    void dataThatIsCutOff() {
      Finding f = only(playlist(GOOD[0], widevineKey(AES, cut(widevine("cbcs", KEY_A), 50)), SEGMENT, SEGMENT), Severity.ERROR,
          "DRM_DATA_INVALID", 5);
      says(f, "Widevine", "it is a pssh box of 56 bytes, but has 50.");
      assertEquals("RFC 8216bis, EXT-X-KEY", f.reference());
    }

    @Test
    void brokenBase64AndDataOfAnotherSystem() {
      says(only(playlist(GOOD[1].replace("base64,AAAA", "base64,AA*A"), SEGMENT), Severity.ERROR, "DRM_DATA_INVALID", 4),
          "isn't valid Base64");
      says(only(playlist(widevineKey(AES, pssh(PLAYREADY, playReady("AESCBC", KEY_A))), SEGMENT), Severity.ERROR, "DRM_DATA_INVALID", 4),
          "is for PlayReady, not for Widevine");
      Finding f = only(playlist(playReadyKey(AES, widevine("cbcs", KEY_A)), SEGMENT), Severity.ERROR, "DRM_DATA_INVALID", 4);
      says(f, "is for Widevine, not for PlayReady");
      assertEquals("PlayReady Header Specification", f.reference());
    }

    @Test
    void sessionKeysOfAMasterPlaylist() {
      Playlist p = parse("#EXTM3U", GOOD[1].replace("EXT-X-KEY", "EXT-X-SESSION-KEY"),
          widevineKey(AES, new byte[3]).replace("EXT-X-KEY", "EXT-X-SESSION-KEY"), "#EXT-X-STREAM-INF:BANDWIDTH=1", "v.m3u8");
      only(documented(DrmRules.playlist(p)), Severity.ERROR, "DRM_DATA_INVALID", 3);
    }

    @Test
    void onlyDataOfKnownSystemsIsRead() {
      String broken = "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"data:text/plain;base64,AAAA\"";
      clean(playlist(broken, SEGMENT));
      for (String format : List.of("identity", "com.widevine", "com.example.drm", "com.apple.streamingkeydelivery", "urn:uuid:" + COMMON)) {
        clean(playlist(broken + ",KEYFORMAT=\"" + format + "\"", SEGMENT));
      }
      clean(playlist("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"https://example.com/object\",KEYFORMAT=\"com.microsoft.playready\"", SEGMENT));
      clean(playlist(NONE, SEGMENT));
    }
  }

  @Nested
  class DataScheme {

    @Test
    void dataForAnotherEncryption() {
      Finding w = only(playlist(fairPlayKey(AES), widevineKey(AES, widevine("cenc", KEY_A)), SEGMENT), Severity.WARNING,
          "DRM_DATA_SCHEME_MISMATCH", 5);
      says(w, "METHOD=SAMPLE-AES", "scheme cbcs", "Widevine", "is for cenc");
      Finding p = only(playlist(playReadyKey(CTR, playReady("AESCBC", KEY_A)), SEGMENT), Severity.WARNING, "DRM_DATA_SCHEME_MISMATCH", 4);
      says(p, "METHOD=SAMPLE-AES-CTR", "scheme cenc", "PlayReady", "is for cbcs");
      assertEquals("PlayReady Header Specification", p.reference());
    }

    @Test
    void dataThatFitsOrDoesNotSay() {
      clean(playlist(widevineKey(AES, widevine("cbcs", KEY_A)), SEGMENT));
      clean(playlist(widevineKey(CTR, widevine("cenc", KEY_A)), SEGMENT));
      clean(playlist(widevineKey(AES, widevine(null, KEY_A)), SEGMENT));
      clean(playlist(widevineKey("AES-128", widevine("cenc", KEY_A)), SEGMENT));
      clean(playlist(playReadyKey(AES, playReadyObject(header("4.2.0.0", ""))), SEGMENT));
    }

    /** Widevine's field has the number 0 when it isn't set. */
    @Test
    void aSchemeOfZeroSaysNothing() {
      clean(playlist(widevineKey(AES, pssh(WIDEVINE, join(field(2, hex(KEY_A)), field(9, 0)))), SEGMENT));
    }
  }

  @Nested
  class KeyIdsDiffer {

    private final String playReadyB = playReadyKey(AES, playReady("AESCBC", KEY_B));

    @Test
    void systemsThatAskForDifferentKeys() {
      Finding f = only(playlist(GOOD[0], GOOD[1], playReadyB, SEGMENT, SEGMENT), Severity.ERROR, "DRM_KEY_IDS_DIFFER", 6);
      says(f, "Widevine (line 5) asks for the key " + KEY_A, "PlayReady for " + KEY_B);
    }

    @Test
    void anAttributeThatDiffersFromItsOwnData() {
      Finding f = only(playlist(with(GOOD[1], keyIdAttribute(KEY_C)), SEGMENT), Severity.ERROR, "DRM_KEY_IDS_DIFFER", 4);
      says(f, "KEYID is " + KEY_C, KEY_A);
    }

    @Test
    void anAttributeOfFairPlay() {
      only(playlist(with(GOOD[0], keyIdAttribute(KEY_B)), GOOD[1], SEGMENT), Severity.ERROR, "DRM_KEY_IDS_DIFFER", 5);
      clean(playlist(with(GOOD[0], keyIdAttribute(KEY_A)), GOOD[1], SEGMENT));
    }

    @Test
    void longListsAreShortened() {
      Finding f = only(playlist(GOOD[1], playReadyKey(AES, playReady("AESCBC", KEY_B, KEY_C, "00000000-0000-0000-0000-000000000001",
          "00000000-0000-0000-0000-000000000002", "00000000-0000-0000-0000-000000000003")), SEGMENT), Severity.ERROR,
          "DRM_KEY_IDS_DIFFER", 5);
      says(f, "00000000-0000-0000-0000-000000000001 and 2 more");
    }

    @Test
    void otherKeysInAddition() {
      clean(playlist(widevineKey(AES, widevine("cbcs", KEY_B, KEY_A)), playReadyKey(AES, playReady("AESCBC", KEY_A, KEY_C)), SEGMENT));
      clean(playlist(with(widevineKey(AES, widevine("cbcs", KEY_B, KEY_A)), keyIdAttribute(KEY_A)), GOOD[2], SEGMENT));
    }

    @Test
    void keysThatRotateAreNotCompared() {
      byte[] rotating = pssh(WIDEVINE, join(field(2, hex(KEY_A)), field(7, 3), scheme("cbcs")));
      clean(playlist(with(widevineKey(AES, rotating), keyIdAttribute(KEY_C)), playReadyB, SEGMENT));
      byte[] onDemand = playReadyObject(header("4.0.0.0", "<KID>" + kid(KEY_B) + "</KID><DECRYPTORSETUP>ONDEMAND</DECRYPTORSETUP>"));
      clean(playlist(GOOD[1], playReadyKey(AES, onDemand), SEGMENT));
    }

    @Test
    void systemsThatNameNoKeyAreNotCompared() {
      clean(playlist(GOOD[0], playReadyB, SEGMENT));
      clean(playlist(widevineKey(AES, widevine("cbcs")), playReadyB, SEGMENT));
      clean(playlist("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"," + keyIdAttribute(KEY_A), playReadyB, SEGMENT));
    }

    @Test
    void keysOfDifferentSegmentsAreNotCompared() {
      clean(playlist(GOOD[1], SEGMENT, NONE, SEGMENT, playReadyB, SEGMENT));
      clean(playlist(GOOD[1], NONE, playReadyB, SEGMENT));
      clean(playlist(GOOD[1], GOOD[2], SEGMENT, widevineKey(AES, widevine("cbcs", KEY_B)), playReadyB, SEGMENT));
      clean(playlist(GOOD[1], widevineKey(AES, widevine("cbcs", KEY_B)), playReadyB, SEGMENT));
    }

    /** PlayReady's key still applies after the new one for Widevine. */
    @Test
    void onlyOneSystemGetsANewKey() {
      Finding f = only(playlist(GOOD[1], GOOD[2], SEGMENT, widevineKey(AES, widevine("cbcs", KEY_B)), SEGMENT, SEGMENT),
          Severity.ERROR, "DRM_KEY_IDS_DIFFER", 8);
      says(f, "PlayReady (line 5)", "Widevine for " + KEY_B);
    }
  }

  @Nested
  class MethodsDiffer {

    @Test
    void keysForTheSameSegments() {
      Finding f = only(playlist(GOOD[0], widevineKey(CTR, widevine("cenc", KEY_A)), SEGMENT, SEGMENT), Severity.ERROR,
          "DRM_METHODS_DIFFER", 5);
      says(f, "SAMPLE-AES (line 4) and SAMPLE-AES-CTR");
      only(playlist(GOOD[0], "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"", SEGMENT), Severity.ERROR, "DRM_METHODS_DIFFER", 5);
    }

    @Test
    void keysForDifferentSegments() {
      String ctr = widevineKey(CTR, widevine("cenc", KEY_A));
      clean(playlist(GOOD[0], SEGMENT, NONE, SEGMENT, ctr, SEGMENT));
      clean(playlist(GOOD[1], SEGMENT, ctr, SEGMENT));
      clean(playlist("#EXT-X-KEY:METHOD=AES-128,URI=\"k\"", SEGMENT, "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"identity\"",
          SEGMENT));
    }
  }

  // ---------------------------------------------------------------- the media

  @Nested
  class Media {

    private static final String URI = "https://example.com/a.m4s";

    private final byte[] usual = segment(traf(1, 0), traf(2, 0));
    private final Protection clear = Protection.ofMp4(init(track(1, "vide", clearVideo()), track(2, "soun", clearAudio())), usual);

    private Protection encrypted(String scheme, String video, String audio) {
      return Protection.ofMp4(init(track(1, "vide", encryptedVideo(scheme, video)), track(2, "soun", encryptedAudio(scheme, audio))),
          usual);
    }

    /** The findings about the last segment of a playlist with these keys. */
    private List<Finding> media(Protection p, String... lines) {
      List<String> all = new ArrayList<>(List.of("#EXTM3U", MAP));
      all.addAll(Arrays.asList(lines));
      all.add(SEGMENT);
      return last(p, all);
    }

    private List<Finding> transport(Protection p, String... lines) {
      List<String> all = new ArrayList<>(List.of("#EXTM3U"));
      all.addAll(Arrays.asList(lines));
      all.add(SEGMENT);
      return last(p, all);
    }

    private List<Finding> last(Protection p, List<String> lines) {
      List<MediaSegment> s = parse(lines.toArray(String[]::new)).segments();
      List<Finding> out = documented(DrmRules.media(s.get(s.size() - 1), p, URI));
      out.forEach(f -> assertEquals(URI, f.source()));
      return out;
    }

    @Test
    void mediaThatFits() {
      clean(media(encrypted("cbcs", KEY_A, KEY_A), GOOD));
      clean(media(encrypted("cenc", KEY_A, KEY_A), widevineKey(CTR, widevine("cenc", KEY_A))));
      clean(media(clear));
      clean(transport(Protection.ofTs(ts(0xDB, 0xCF)), GOOD));
      clean(transport(Protection.ofTs(ts(0x1B, 0x0F))));
    }

    @Test
    void keyMissing() {
      says(only(media(encrypted("cbcs", KEY_A, KEY_A)), Severity.ERROR, "DRM_KEY_MISSING", null), "The video is encrypted (cbcs)");
      only(media(encrypted("cbcs", KEY_A, KEY_A), GOOD[1], SEGMENT, NONE), Severity.ERROR, "DRM_KEY_MISSING", null);
      says(only(transport(Protection.ofTs(ts(0x1B, 0xCF))), Severity.ERROR, "DRM_KEY_MISSING", null), "The audio is encrypted (SAMPLE-AES)");
    }

    /** The init section has an entry for the encrypted part, but the segments of the clear lead don't use it. */
    @Test
    void aClearLeadNeedsNoKey() {
      for (int clearEntry : new int[] {1, 2}) {
        byte[] sealed = encryptedVideo("cbcs", KEY_A);
        byte[] init = init(clearEntry == 1 ? track(1, "vide", clearVideo(), sealed) : track(1, "vide", sealed, clearVideo()));
        clean(media(Protection.ofMp4(init, segment(traf(1, clearEntry)))));
        clean(media(Protection.ofMp4(init, segment(traf(1, 3 - clearEntry))), GOOD));
      }
    }

    /** With a "seig" group, the samples can be in the clear although their entry is encrypted, and the other way round. */
    @Test
    void sampleGroupsNeedNoKey() {
      Protection p = Protection.ofMp4(init(track(1, "vide", encryptedVideo("cbcs", KEY_A))), segment(traf(1, 0, keyGroups(KEY_B))));
      clean(media(p));
      clean(media(p, GOOD));
    }

    /** The beginning plays before the license is there. Its initialization section already has an entry for the rest. */
    @Test
    void aClearBeginningIsIntended() {
      byte[] prepared = init(track(1, "vide", clearVideo(), encryptedVideo("cbcs", KEY_A)));
      Protection beginning = Protection.ofMp4(prepared, segment(traf(1, 1)));
      assertTrue(beginning.clear());
      assertTrue(beginning.clearPart());
      clean(media(beginning, GOOD));
      clean(media(Protection.ofMp4(prepared, segment(traf(1, 2))), GOOD));
      assertFalse(clear.clearPart());
    }

    @Test
    void mediaNotEncrypted() {
      says(only(media(clear, GOOD), Severity.WARNING, "DRM_MEDIA_NOT_ENCRYPTED", null), "SAMPLE-AES", "the video and audio isn't encrypted");
      only(media(clear, widevineKey(CTR, widevine("cenc", KEY_A))), Severity.WARNING, "DRM_MEDIA_NOT_ENCRYPTED", null);
      only(transport(Protection.ofTs(ts(0x1B, 0x0F)), GOOD), Severity.WARNING, "DRM_MEDIA_NOT_ENCRYPTED", null);
    }

    @Test
    void mediaThatMayBeClear() {
      clean(media(clear, "#EXT-X-KEY:METHOD=AES-128,URI=\"k\""));
      clean(media(clear, GOOD[1], NONE));
      Protection clearAudio = Protection.ofMp4(init(track(1, "vide", encryptedVideo("cbcs", KEY_A)), track(2, "soun", clearAudio())), usual);
      clean(media(clearAudio, GOOD));
      for (String type : List.of("wvtt", "stpp")) {
        clean(media(Protection.ofMp4(init(track(1, "text", entry("text", type))), segment(traf(1, 0))), GOOD));
      }
      clean(media(new Protection(List.of(), List.of()), GOOD));
    }

    @Test
    void schemeMismatch() {
      says(only(media(encrypted("cenc", KEY_A, KEY_A), GOOD), Severity.ERROR, "DRM_SCHEME_MISMATCH", null), "METHOD=SAMPLE-AES",
          "scheme cbcs", "the video and audio is encrypted with cenc");
      only(media(encrypted("cbcs", KEY_A, KEY_A), widevineKey(CTR, widevine("cenc", KEY_A))), Severity.ERROR, "DRM_SCHEME_MISMATCH", null);
      Protection mixed = Protection.ofMp4(init(track(1, "vide", encryptedVideo("cbcs", KEY_A)), track(2, "soun",
          encryptedAudio("cenc", KEY_A))), usual);
      says(only(media(mixed, GOOD), Severity.ERROR, "DRM_SCHEME_MISMATCH", null), "the audio is encrypted with cenc");
      Protection groups = Protection.ofMp4(init(track(1, "vide", encryptedVideo("cenc", KEY_A))), segment(traf(1, 0, keyGroups(KEY_B))));
      only(media(groups, GOOD), Severity.ERROR, "DRM_SCHEME_MISMATCH", null);
    }

    @Test
    void schemesThatDoNotMatter() {
      Protection unused = new Protection(List.of(new Protection.Track("video", "avc1", "cbcs", KEY_A, null, true),
          new Protection.Track("audio", "mp4a", "cenc", null, null, false)), List.of());
      clean(media(unused, GOOD));
      clean(transport(Protection.ofTs(ts(0xDB)), GOOD[0]));
      clean(media(encrypted("cenc", KEY_A, KEY_A), "#EXT-X-KEY:METHOD=AES-128,URI=\"k\""));
    }

    @Test
    void keyIdMismatch() {
      List<Finding> both = media(encrypted("cbcs", KEY_B, KEY_C), GOOD);
      assertEquals(List.of("DRM_KEY_ID_MISMATCH", "DRM_KEY_ID_MISMATCH"), codes(both), describe(both));
      says(both.get(0), "The video needs the key " + KEY_B, "names " + KEY_A);
      says(both.get(1), "The audio needs the key " + KEY_C);
      says(only(media(encrypted("cbcs", KEY_A, KEY_B), GOOD), Severity.ERROR, "DRM_KEY_ID_MISMATCH", null), "The audio");
      Protection video = Protection.ofMp4(init(track(1, "vide", encryptedVideo("cbcs", KEY_A))), segment(traf(1, 0)));
      only(media(video, with(GOOD[0], keyIdAttribute(KEY_B))), Severity.ERROR, "DRM_KEY_ID_MISMATCH", null);
      only(media(video, GOOD[1], SEGMENT, widevineKey(AES, widevine("cbcs", KEY_B))), Severity.ERROR, "DRM_KEY_ID_MISMATCH", null);
    }

    /** Packagers write zeros when they leave the key to the playlist. */
    @Test
    void aKeyIdOfOnlyZeros() {
      String zeros = "00000000-0000-0000-0000-000000000000";
      assertEquals(zeros, encrypted("cbcs", zeros, KEY_A).tracks().get(0).keyId());
      clean(media(encrypted("cbcs", zeros, zeros), GOOD));
      clean(media(encrypted("cbcs", KEY_A, zeros), GOOD));
      says(only(media(encrypted("cbcs", zeros, KEY_B), GOOD), Severity.ERROR, "DRM_KEY_ID_MISMATCH", null), "The audio needs the key " + KEY_B);
      says(only(media(encrypted("cbcs", KEY_B, zeros), GOOD), Severity.ERROR, "DRM_KEY_ID_MISMATCH", null), "The video needs the key " + KEY_B);
      String almost = "00000000-0000-0000-0000-000000000001";
      only(media(encrypted("cbcs", KEY_A, almost), GOOD), Severity.ERROR, "DRM_KEY_ID_MISMATCH", null);
    }

    @Test
    void keyIdsThatFitOrAreNotKnown() {
      clean(media(encrypted("cbcs", KEY_A, KEY_B), widevineKey(AES, widevine("cbcs", KEY_A, KEY_B, KEY_C))));
      clean(media(encrypted("cbcs", KEY_B, KEY_B), GOOD[0]));
      clean(media(encrypted("cbcs", KEY_B, KEY_B), "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"," + keyIdAttribute(KEY_A)));
      clean(media(encrypted("cbcs", KEY_B, KEY_B), widevineKey(AES, widevine("cbcs", KEY_A)), SEGMENT,
          widevineKey(AES, widevine("cbcs", KEY_B))));
      clean(media(encrypted("cbcs", KEY_B, KEY_B), GOOD[2],
          widevineKey(AES, pssh(WIDEVINE, join(field(2, hex(KEY_A)), field(7, 3), scheme("cbcs"))))));
    }
  }

  // ---------------------------------------------------------------- the names of the systems

  @Nested
  class Systems {

    @Test
    void sortedAndWithoutRepeats() {
      assertEquals(List.of("FairPlay", "PlayReady", "Widevine"), DrmRules.systems(parse("#EXTM3U", GOOD[1], GOOD[2], GOOD[0], SEGMENT,
          NONE, SEGMENT, GOOD[1], SEGMENT)));
      assertEquals(List.of("W3C common", "Widevine"), DrmRules.systems(parse("#EXTM3U", "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\","
          + "KEYFORMAT=\"com.widevine\"", GOOD[1], "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"urn:uuid:" + COMMON + "\"", SEGMENT)));
    }

    @Test
    void sessionKeysOfAMasterPlaylist() {
      assertEquals(List.of("FairPlay", "Widevine"), DrmRules.systems(parse("#EXTM3U", GOOD[1].replace("EXT-X-KEY", "EXT-X-SESSION-KEY"),
          GOOD[0].replace("EXT-X-KEY", "EXT-X-SESSION-KEY"), "#EXT-X-STREAM-INF:BANDWIDTH=1", "v.m3u8")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-VERSION:3", NONE, "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"", "#EXT-X-KEY",
        "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"identity\"", "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"com.example\"",
        "#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"k\""})
    void nullWithoutDrm(String line) {
      assertNull(DrmRules.systems(parse("#EXTM3U", line, SEGMENT)));
    }
  }

  @ParameterizedTest
  @CsvSource({"SAMPLE-AES, true", "SAMPLE-AES-CTR, true", "AES-128, false", "AES-256-GCM, false", "NONE, false", ", false"})
  void methodsThatEncryptSamples(String method, boolean samples) {
    assertEquals(samples, DrmRules.sampleEncryption(method));
  }

  @Test
  void keysWithoutAttributesAreNoProblem() {
    List<Finding> found = playlist("#EXT-X-KEY", SEGMENT, "#EXT-X-KEY:URI=\"k\",KEYFORMAT=\"com.microsoft.playready\"", SEGMENT);
    assertFalse(codes(found).contains("DRM_METHODS_DIFFER"), describe(found));
  }

  /** Every key has its own KEYFORMAT, so all of them apply to the last segment. Twice as many keys must not take four times as long. */
  @Test
  void manyKeyFormats() {
    StringBuilder b = new StringBuilder("#EXTM3U\n" + MAP + "\n");
    for (int i = 0; i < 8000; i++) {
      b.append("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\",KEYFORMAT=\"f").append(i).append("\"\n").append(SEGMENT).append('\n');
    }
    long start = System.nanoTime();
    DrmRules.playlist(parse(b.toString()));
    long millis = (System.nanoTime() - start) / 1_000_000;
    assertTrue(millis < TimeLimit.millis(2000), millis + " ms for " + b.length() / 1024 + " KB");
  }
}
