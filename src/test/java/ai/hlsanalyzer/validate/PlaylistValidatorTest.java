package ai.hlsanalyzer.validate;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fixtures.withCode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.Fixtures;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** One focused test (or a few) per rule family; every rule asserts its code, severity and line. */
class PlaylistValidatorTest {

  private static final String SRC = Fixtures.BASE.toString();

  static List<Finding> validate(String... lines) {
    return PlaylistValidator.validate(Fixtures.parse(lines));
  }

  /** A clean media playlist (version 7, VOD) wrapped around {@code body}. */
  static String[] media(String... body) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-TARGETDURATION:10"));
    l.addAll(Arrays.asList(body));
    l.add("#EXT-X-ENDLIST");
    return l.toArray(String[]::new);
  }

  /** A clean master playlist (version 7) wrapped around {@code body}. */
  static String[] master(String... body) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:7"));
    l.addAll(Arrays.asList(body));
    return l.toArray(String[]::new);
  }

  static final String VARIANT = "#EXT-X-STREAM-INF:BANDWIDTH=1280000,CODECS=\"avc1.64001f,mp4a.40.2\","
      + "RESOLUTION=1280x720";

  static void assertNone(List<Finding> findings, String code) {
    assertTrue(withCode(findings, code).isEmpty(), "unexpected " + code + " in " + describe(findings));
  }

  static Finding assertOne(List<Finding> findings, String code, Severity severity, Integer line) {
    Finding f = single(findings, code);
    assertEquals(severity, f.severity(), code + " severity");
    assertEquals(line, f.line(), code + " line");
    assertTrue(f.reference().startsWith("RFC 8216 §"), f.reference());
    assertEquals(SRC, f.source());
    return f;
  }

  // ------------------------------------------------------------------ baselines

  @Nested
  class Baselines {

    @Test
    void cleanMediaPlaylistHasNoFindings() {
      List<Finding> f = validate(media("#EXTINF:9.5,", "a.ts", "#EXTINF:10,", "b.ts"));
      assertTrue(f.isEmpty(), describe(f));
    }

    @Test
    void cleanMasterPlaylistHasNoFindings() {
      List<Finding> f = validate(master(
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,AUTOSELECT=YES,"
              + "URI=\"audio/en.m3u8\"",
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Deutsch\",LANGUAGE=\"de\",URI=\"audio/de.m3u8\"",
          "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\",FORCED=NO,URI=\"subs/en.m3u8\"",
          "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"CC1\",INSTREAM-ID=\"CC1\"",
          VARIANT + ",AUDIO=\"aud\",SUBTITLES=\"subs\",CLOSED-CAPTIONS=\"cc\",FRAME-RATE=29.970,HDCP-LEVEL=NONE",
          "hi/index.m3u8",
          "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=100000,URI=\"hi/iframes.m3u8\""));
      assertTrue(f.isEmpty(), describe(f));
    }

    @Test
    void fixturesThatShouldBeClean() {
      for (String resource : List.of("media/valid-media.m3u8", "media/valid-master.m3u8", "fmp4/index.m3u8")) {
        List<Finding> f = PlaylistValidator.validate(PlaylistParser.parse(Fixtures.text(resource),
            Fixtures.uri(resource)));
        assertTrue(f.isEmpty(), resource + " " + describe(f));
      }
    }

    @Test
    void resultIsImmutableAndSourceFallsBackToInput() {
      List<Finding> f = PlaylistValidator.validate(PlaylistParser.parse("#EXTM3U\n", null));
      assertThrows(UnsupportedOperationException.class, () -> f.add(null));
      assertEquals("(input)", f.get(0).source());
    }
  }

  // ------------------------------------------------------------------ file level (§4.1, §4.3.1.1)

  @Nested
  class FileLevel {

    @Test
    void bom() {
      List<Finding> f = PlaylistValidator.validate(PlaylistParser.parse(
          "﻿" + Fixtures.lines(media("#EXTINF:10,", "a.ts")), Fixtures.BASE));
      Finding bom = assertOne(f, "BOM", Severity.ERROR, 1);
      assertEquals("RFC 8216 §4.1", bom.reference());
      assertNone(f, "MISSING_EXTM3U");
    }

    @Test
    void missingExtM3u() {
      Finding m = assertOne(validate("#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "a.ts"), "MISSING_EXTM3U",
          Severity.ERROR, 1);
      assertEquals("RFC 8216 §4.3.1.1", m.reference());
    }

    @Test
    void controlCharactersListLines() {
      Finding c = assertOne(validate(media("#EXTINF:10,\u0001", "a.ts", "#EXTINF:10,", "b\u001b.ts")),
          "CONTROL_CHARACTERS", Severity.ERROR, 4);
      assertTrue(c.message().contains("lines 4, 7"), c.message());
    }

    @Test
    void controlCharacterSummaryIsCapped() {
      List<String> body = new ArrayList<>();
      for (int i = 0; i < 7; i++) {
        body.add("#EXTINF:1,\u0002");
        body.add("s" + i + ".ts");
      }
      Finding c = single(validate(media(body.toArray(String[]::new))), "CONTROL_CHARACTERS");
      assertTrue(c.message().contains("and 2 more"), c.message());
    }

    @Test
    void tabIsInfoWithoutLineSoItMergesAcrossPlaylists() {
      Finding t = single(validate(media("#EXTINF:10,\t", "a.ts")), "TAB_CHARACTER");
      assertEquals(Severity.INFO, t.severity());
      assertNull(t.line());
      assertNone(validate(media("#EXTINF:10,\t", "a.ts")), "CONTROL_CHARACTERS");
    }

    @Test
    void whitespace() {
      Finding w = assertOne(validate(media("#EXTINF:10,", "a.ts ")), "WHITESPACE", Severity.WARNING, 5);
      assertTrue(w.message().contains("line 5"), w.message());
    }

    @Test
    void invalidUriPerLine() {
      List<Finding> f = validate(media("#EXTINF:10,", "seg 1.ts", "#EXTINF:10,", "seg 2.ts"));
      assertEquals(List.of(5, 7), withCode(f, "INVALID_URI").stream().map(Finding::line).toList());
      assertEquals(Severity.ERROR, withCode(f, "INVALID_URI").get(0).severity());
    }
  }

  // ------------------------------------------------------------------ attribute lists (§4.2)

  @Nested
  class AttributeLists {

    @Test
    void malformedAttributeListOnAttributeTags() {
      List<Finding> f = validate(master("#EXT-X-STREAM-INF:BANDWIDTH=1,BANDWIDTH=2,CODECS=\"mp4a.40.2\"", "a.m3u8"));
      Finding m = assertOne(f, "ATTRIBUTE_LIST_MALFORMED", Severity.ERROR, 3);
      assertTrue(m.message().contains("BANDWIDTH appears more than once"), m.message());
    }

    @Test
    void nonAttributeTagsAreNotParsedAsAttributeLists() {
      assertNone(validate(media("#EXTINF:10,a=b=c,lower", "a.ts")), "ATTRIBUTE_LIST_MALFORMED");
    }

    @Test
    void quotedStringAttributesMustBeQuoted() {
      List<Finding> f = validate(media("#EXT-X-KEY:METHOD=AES-128,URI=key.bin", "#EXTINF:10,", "a.ts"));
      Finding n = assertOne(f, "ATTRIBUTE_NOT_QUOTED", Severity.ERROR, 4);
      assertTrue(n.message().contains("URI must be a quoted-string"), n.message());
      assertOne(validate(master("#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS=avc1.64001f,RESOLUTION=2x2", "a.m3u8")),
          "ATTRIBUTE_NOT_QUOTED", Severity.ERROR, 3);
    }

    @Test
    void dateRangeValueIsExemptButSessionDataValueIsNot() {
      List<Finding> dr = validate(media("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z",
          "#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T00:00:00Z\",VALUE=1", "#EXTINF:10,", "a.ts"));
      assertNone(dr, "ATTRIBUTE_NOT_QUOTED");
      assertOne(validate(master("#EXT-X-SESSION-DATA:DATA-ID=\"com.example.t\",VALUE=1", VARIANT, "a.m3u8")),
          "ATTRIBUTE_NOT_QUOTED", Severity.ERROR, 3);
    }

    @Test
    void enumeratedStringsMustNotBeQuoted() {
      List<Finding> f = validate(master(
          "#EXT-X-MEDIA:TYPE=\"AUDIO\",GROUP-ID=\"a\",NAME=\"x\",DEFAULT=\"YES\",URI=\"a.m3u8\"", VARIANT, "v.m3u8"));
      List<Finding> quoted = withCode(f, "ATTRIBUTE_QUOTED");
      assertEquals(2, quoted.size(), describe(f));
      assertTrue(quoted.stream().allMatch(q -> q.line() == 3 && q.severity() == Severity.ERROR));
      assertOne(validate(media("#EXT-X-KEY:METHOD=\"NONE\"", "#EXTINF:10,", "a.ts")), "ATTRIBUTE_QUOTED",
          Severity.ERROR, 4);
    }

    /**
     * RFC 8216 §4.3.4.2 says CLOSED-CAPTIONS is "either a quoted-string or an
     * enumerated-string with the value NONE". An unquoted group name is accepted silently.
     */
    @Test
    void unquotedClosedCaptionsGroupIsRejected() {
      List<Finding> f = validate(master(
          "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"CC1\",INSTREAM-ID=\"CC1\"",
          VARIANT + ",CLOSED-CAPTIONS=cc", "v.m3u8"));
      assertFalse(f.isEmpty(), "CLOSED-CAPTIONS=cc (unquoted, not NONE) must be reported");
    }
  }

  // ------------------------------------------------------------------ version (§4.3.1.2, §7)

  @Nested
  class Version {

    @Test
    void duplicateVersion() {
      assertOne(validate("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:10",
          "#EXTINF:10,", "a.ts", "#EXT-X-ENDLIST"), "VERSION_DUPLICATE", Severity.ERROR, 3);
    }

    @Test
    void invalidVersion() {
      assertOne(validate("#EXTM3U", "#EXT-X-VERSION:three", "#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "a.ts",
          "#EXT-X-ENDLIST"), "VERSION_INVALID", Severity.ERROR, 2);
    }

    static Stream<Arguments> features() {
      return Stream.of(
          Arguments.of("IV attribute", 2, List.of(
              "#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0x00000000000000000000000000000001", "#EXTINF:10,", "a.ts")),
          Arguments.of("floating-point EXTINF", 3, List.of("#EXTINF:9.5,", "a.ts")),
          Arguments.of("EXT-X-BYTERANGE", 4, List.of("#EXT-X-BYTERANGE:100@0", "#EXTINF:10,", "a.ts")),
          Arguments.of("EXT-X-I-FRAMES-ONLY", 4, List.of("#EXT-X-I-FRAMES-ONLY", "#EXTINF:10,", "a.ts")),
          Arguments.of("KEYFORMAT", 5, List.of(
              "#EXT-X-KEY:METHOD=AES-128,URI=\"k\",KEYFORMAT=\"identity\"", "#EXTINF:10,", "a.ts")),
          Arguments.of("EXT-X-MAP with I-frames only", 5, List.of(
              "#EXT-X-I-FRAMES-ONLY", "#EXT-X-MAP:URI=\"init.mp4\"", "#EXTINF:10,", "a.m4s")),
          Arguments.of("EXT-X-MAP", 6, List.of("#EXT-X-MAP:URI=\"init.mp4\"", "#EXTINF:10,", "a.m4s")));
    }

    @ParameterizedTest(name = "{0} needs version {1}")
    @MethodSource("features")
    void featureRequiresMinimumVersion(String feature, int required, List<String> body) {
      List<String> low = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:" + (required - 1),
          "#EXT-X-TARGETDURATION:10"));
      low.addAll(body);
      low.add("#EXT-X-ENDLIST");
      Finding f = assertOne(validate(low.toArray(String[]::new)), "VERSION_TOO_LOW", Severity.ERROR, 2);
      assertTrue(f.message().contains("need EXT-X-VERSION " + required), f.message());
      assertEquals("RFC 8216 §7", f.reference());

      low.set(1, "#EXT-X-VERSION:" + required);
      assertNone(validate(low.toArray(String[]::new)), "VERSION_TOO_LOW");
    }

    @Test
    void instreamIdServiceNeedsVersion7() {
      List<Finding> f = validate("#EXTM3U", "#EXT-X-VERSION:6",
          "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"S1\",INSTREAM-ID=\"SERVICE1\"",
          VARIANT + ",CLOSED-CAPTIONS=\"cc\"", "v.m3u8");
      assertTrue(single(f, "VERSION_TOO_LOW").message().contains("need EXT-X-VERSION 7"));
    }

    @Test
    void missingVersionMeansVersion1AndPointsAtLine1() {
      Finding f = assertOne(validate("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXTINF:9.5,", "a.ts",
          "#EXT-X-ENDLIST"), "VERSION_TOO_LOW", Severity.ERROR, 1);
      assertTrue(f.message().contains("declares none (version 1)"), f.message());
    }

    @Test
    void reasonsOnlyListFeaturesAboveTheDeclaredVersion() {
      Finding f = single(validate("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:10",
          "#EXT-X-MAP:URI=\"init.mp4\"", "#EXT-X-BYTERANGE:10@0", "#EXTINF:9.5,", "a.m4s", "#EXT-X-ENDLIST"),
          "VERSION_TOO_LOW");
      assertTrue(f.message().contains("need EXT-X-VERSION 6 but declares 3"), f.message());
      assertTrue(f.message().contains("EXT-X-BYTERANGE"), f.message());
      assertTrue(f.message().contains("EXT-X-MAP"), f.message());
      assertFalse(f.message().contains("floating-point"), f.message());
    }

    @Test
    void programIdRemovedInVersion6() {
      assertOne(validate(master("#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=1,CODECS=\"mp4a.40.2\"", "a.m3u8")),
          "PROGRAM_ID_REMOVED", Severity.WARNING, 3);
      assertNone(validate("#EXTM3U", "#EXT-X-VERSION:5",
          "#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=1,CODECS=\"mp4a.40.2\"", "a.m3u8"), "PROGRAM_ID_REMOVED");
    }

    @Test
    void allowCacheIsDeprecatedNotUnknown() {
      List<Finding> v7 = validate(media("#EXT-X-ALLOW-CACHE:YES", "#EXTINF:10,", "a.ts"));
      assertOne(v7, "DEPRECATED_TAG", Severity.WARNING, 4);
      assertNone(v7, "UNKNOWN_TAG");
      Finding v3 = single(validate("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:10", "#EXT-X-ALLOW-CACHE:NO",
          "#EXTINF:10,", "a.ts", "#EXT-X-ENDLIST"), "DEPRECATED_TAG");
      assertEquals(Severity.INFO, v3.severity());
    }
  }

  // ------------------------------------------------------------------ EXT-X-START (§4.3.5.2)

  @Nested
  class Start {

    @Test
    void missingTimeOffset() {
      assertOne(validate(media("#EXT-X-START:PRECISE=YES", "#EXTINF:10,", "a.ts")), "START_MISSING_TIME_OFFSET",
          Severity.ERROR, 4);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "1e3", "+5", "--1"})
    void invalidTimeOffset(String offset) {
      assertOne(validate(media("#EXT-X-START:TIME-OFFSET=" + offset, "#EXTINF:10,", "a.ts")),
          "START_INVALID_TIME_OFFSET", Severity.ERROR, 4);
    }

    @Test
    void negativeDecimalOffsetIsValid() {
      assertTrue(validate(media("#EXT-X-START:TIME-OFFSET=-10.5,PRECISE=YES", "#EXTINF:10,", "a.ts")).isEmpty());
    }

    @Test
    void invalidPrecise() {
      assertOne(validate(media("#EXT-X-START:TIME-OFFSET=0,PRECISE=MAYBE", "#EXTINF:10,", "a.ts")),
          "START_INVALID_PRECISE", Severity.ERROR, 4);
    }
  }

  // ------------------------------------------------------------------ unknown tags, type

  @Nested
  class TagsAndType {

    @Test
    void unknownTagsAreCountedOncePerName() {
      Finding u = assertOne(validate(media("#EXT-X-CUSTOM:1", "#EXTINF:10,", "a.ts", "#EXT-X-CUSTOM:2")),
          "UNKNOWN_TAG", Severity.INFO, 4);
      assertTrue(u.message().contains("EXT-X-CUSTOM (2x)"), u.message());
    }

    @Test
    void knownNewerTagsAreNotUnknown() {
      assertNone(validate(media("#EXT-X-DEFINE:NAME=\"x\",VALUE=\"1\"", "#EXT-X-PART-INF:PART-TARGET=1.0",
          "#EXTINF:10,", "a.ts")), "UNKNOWN_TAG");
    }

    @Test
    void mixedPlaylist() {
      assertOne(validate(master(VARIANT, "a.m3u8", "#EXT-X-TARGETDURATION:10")), "MIXED_PLAYLIST", Severity.ERROR,
          null);
    }

    @Test
    void notAPlaylist() {
      assertOne(validate("#EXTM3U"), "NOT_A_PLAYLIST", Severity.ERROR, null);
      List<Finding> empty = PlaylistValidator.validate(PlaylistParser.parse("", Fixtures.BASE));
      assertEquals(Set.of("MISSING_EXTM3U", "NOT_A_PLAYLIST"), Set.copyOf(codes(empty)));
    }
  }

  // ------------------------------------------------------------------ target duration, EXTINF (§4.3.2.1, §4.3.3.1)

  @Nested
  class TargetDurationAndExtinf {

    @Test
    void missingTargetDuration() {
      assertOne(validate("#EXTM3U", "#EXTINF:10,", "a.ts", "#EXT-X-ENDLIST"), "TARGETDURATION_MISSING",
          Severity.ERROR, null);
    }

    @Test
    void duplicateTargetDuration() {
      assertOne(validate(media("#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "a.ts")), "TARGETDURATION_DUPLICATE",
          Severity.ERROR, 4);
    }

    @Test
    void invalidTargetDuration() {
      assertOne(validate("#EXTM3U", "#EXT-X-TARGETDURATION:6.5", "#EXTINF:6,", "a.ts", "#EXT-X-ENDLIST"),
          "TARGETDURATION_INVALID", Severity.ERROR, 2);
    }

    @Test
    void extinfRoundedAboveTargetIsOneSummarizedFinding() {
      List<Finding> f = validate("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6",
          "#EXTINF:6.49,", "a.ts", "#EXTINF:6.5,", "b.ts", "#EXTINF:7.2,", "c.ts", "#EXT-X-ENDLIST");
      Finding e = assertOne(f, "EXTINF_EXCEEDS_TARGET", Severity.ERROR, 6);
      assertTrue(e.message().startsWith("2 segment(s)"), e.message());
      assertTrue(e.message().contains("first: 6.5s at line 6"), e.message());
      assertTrue(e.message().contains("longest: 7.2s"), e.message());
      assertEquals("RFC 8216 §4.3.3.1", e.reference());
    }

    @Test
    void extinfEqualToTargetIsFine() {
      assertNone(validate(media("#EXTINF:10.4,", "a.ts", "#EXTINF:10,", "b.ts")), "EXTINF_EXCEEDS_TARGET");
    }

    @Test
    void danglingExtinf() {
      assertOne(validate(media("#EXTINF:10,", "a.ts", "#EXTINF:10,")), "EXTINF_WITHOUT_URI", Severity.ERROR, 6);
    }

    @Test
    void missingExtinf() {
      Finding m = assertOne(validate(media("#EXTINF:10,", "a.ts", "b.ts")), "EXTINF_MISSING", Severity.ERROR, 6);
      assertTrue(m.message().contains("b.ts"), m.message());
    }

    @Test
    void invalidExtinf() {
      Finding m = assertOne(validate(media("#EXTINF:abc,", "a.ts")), "EXTINF_INVALID", Severity.ERROR, 4);
      assertTrue(m.message().contains("'abc'"), m.message());
    }

    @Test
    void brokenMediaFixture() {
      List<Finding> f = PlaylistValidator.validate(PlaylistParser.parse(Fixtures.text("playlists/media-broken.m3u8"),
          Fixtures.uri("playlists/media-broken.m3u8")));
      assertTrue(codes(f).containsAll(List.of("EXTINF_EXCEEDS_TARGET", "EXTINF_MISSING", "EXTINF_INVALID",
          "MEDIA_SEQUENCE_AFTER_SEGMENT", "KEY_MISSING_URI", "VERSION_TOO_LOW")), describe(f));
    }
  }

  // ------------------------------------------------------------------ playlist type, endlist, live window

  @Nested
  class PlaylistTypeAndLiveWindow {

    @Test
    void duplicatePlaylistType() {
      assertOne(validate(media("#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-PLAYLIST-TYPE:VOD", "#EXTINF:10,", "a.ts")),
          "PLAYLIST_TYPE_DUPLICATE", Severity.ERROR, 5);
    }

    @Test
    void invalidPlaylistType() {
      Finding f = assertOne(validate(media("#EXT-X-PLAYLIST-TYPE:LIVE", "#EXTINF:10,", "a.ts")),
          "PLAYLIST_TYPE_INVALID", Severity.ERROR, 4);
      assertTrue(f.message().contains("'LIVE'"), f.message());
    }

    /** In a live playlist, where the type decides whether EXT-X-START is too near to the end. */
    @Test
    void playlistTypeWithoutValue() {
      Finding f = assertOne(validate("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXT-X-PLAYLIST-TYPE", "#EXT-X-START:TIME-OFFSET=-20", "#EXTINF:6,", "a.ts",
          "#EXTINF:6,", "b.ts", "#EXTINF:6,", "c.ts", "#EXTINF:6,", "d.ts"), "PLAYLIST_TYPE_INVALID", Severity.ERROR, 3);
      assertTrue(f.message().contains("has no value"), f.message());
    }

    @Test
    void vodWithoutEndlist() {
      assertOne(validate("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXT-X-PLAYLIST-TYPE:VOD",
          "#EXTINF:10,", "a.ts", "#EXTINF:10,", "b.ts", "#EXTINF:10,", "c.ts"), "VOD_WITHOUT_ENDLIST",
          Severity.WARNING, 3);
    }

    @Test
    void duplicateEndlist() {
      assertOne(validate(media("#EXTINF:10,", "a.ts", "#EXT-X-ENDLIST")), "ENDLIST_DUPLICATE", Severity.WARNING, 7);
    }

    @Test
    void noSegments() {
      assertOne(validate(media()), "NO_SEGMENTS", Severity.WARNING, null);
    }

    @Test
    void liveWindowShorterThanThreeTargetDurations() {
      Finding f = assertOne(validate("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "a.ts",
          "#EXTINF:10,", "b.ts"), "LIVE_WINDOW_TOO_SHORT", Severity.WARNING, null);
      assertTrue(f.message().contains("(30s)"), f.message());
    }

    @Test
    void liveWindowOfExactlyThreeTargetDurationsIsFine() {
      assertNone(validate("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "a.ts", "#EXTINF:10,", "b.ts",
          "#EXTINF:10,", "c.ts"), "LIVE_WINDOW_TOO_SHORT");
      assertNone(validate(media("#EXTINF:10,", "a.ts")), "LIVE_WINDOW_TOO_SHORT");
    }

    /**
     * APP BUG (low): RFC 8216 §6.2.2 forbids a server to *remove* segments so that a live playlist
     * drops below 3 target durations. An EVENT playlist never removes segments, so a short one (the
     * event just started) is valid, yet it is warned about.
     */
    @Test
    void shortEventPlaylistIsNotAShrunkLiveWindow() {
      assertNone(validate("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXT-X-PLAYLIST-TYPE:EVENT", "#EXTINF:10,",
          "a.ts"), "LIVE_WINDOW_TOO_SHORT");
    }
  }

  // ------------------------------------------------------------------ sequence tags (§4.3.3.2, §4.3.3.3)

  @Nested
  class SequenceTags {

    @Test
    void duplicateMediaSequence() {
      assertOne(validate(media("#EXT-X-MEDIA-SEQUENCE:1", "#EXT-X-MEDIA-SEQUENCE:1", "#EXTINF:10,", "a.ts")),
          "MEDIA_SEQUENCE_DUPLICATE", Severity.ERROR, 5);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "1.5", "x", "99999999999999999999"})
    void invalidMediaSequence(String value) {
      assertOne(validate(media("#EXT-X-MEDIA-SEQUENCE:" + value, "#EXTINF:10,", "a.ts")), "MEDIA_SEQUENCE_INVALID",
          Severity.ERROR, 4);
    }

    @Test
    void mediaSequenceAfterFirstSegment() {
      assertOne(validate(media("#EXTINF:10,", "a.ts", "#EXT-X-MEDIA-SEQUENCE:1")), "MEDIA_SEQUENCE_AFTER_SEGMENT",
          Severity.ERROR, 6);
    }

    @Test
    void duplicateDiscontinuitySequence() {
      assertOne(validate(media("#EXT-X-DISCONTINUITY-SEQUENCE:1", "#EXT-X-DISCONTINUITY-SEQUENCE:1", "#EXTINF:10,",
          "a.ts")), "DISCONTINUITY_SEQUENCE_DUPLICATE", Severity.ERROR, 5);
    }

    @Test
    void invalidDiscontinuitySequence() {
      assertOne(validate(media("#EXT-X-DISCONTINUITY-SEQUENCE:x", "#EXTINF:10,", "a.ts")),
          "DISCONTINUITY_SEQUENCE_INVALID", Severity.ERROR, 4);
    }

    @Test
    void discontinuitySequenceAfterSegmentOrDiscontinuity() {
      assertOne(validate(media("#EXTINF:10,", "a.ts", "#EXT-X-DISCONTINUITY-SEQUENCE:1")),
          "DISCONTINUITY_SEQUENCE_MISPLACED", Severity.ERROR, 6);
      assertOne(validate(media("#EXT-X-DISCONTINUITY", "#EXT-X-DISCONTINUITY-SEQUENCE:1", "#EXTINF:10,", "a.ts")),
          "DISCONTINUITY_SEQUENCE_MISPLACED", Severity.ERROR, 5);
    }
  }

  // ------------------------------------------------------------------ keys (§4.3.2.4, §4.3.4.5)

  @Nested
  class Keys {

    @Test
    void missingMethod() {
      Finding f = assertOne(validate(media("#EXT-X-KEY:URI=\"k\"", "#EXTINF:10,", "a.ts")), "KEY_MISSING_METHOD",
          Severity.ERROR, 4);
      assertEquals("RFC 8216 §4.3.2.4", f.reference());
    }

    @Test
    void invalidMethodAlsoNeedsUri() {
      List<Finding> f = validate(media("#EXT-X-KEY:METHOD=AES-256", "#EXTINF:10,", "a.ts"));
      assertTrue(single(f, "KEY_INVALID_METHOD").message().contains("'AES-256'"));
      assertOne(f, "KEY_MISSING_URI", Severity.ERROR, 4);
    }

    @Test
    void noneMustNotHaveOtherAttributes() {
      assertOne(validate(media("#EXT-X-KEY:METHOD=NONE,URI=\"k\"", "#EXTINF:10,", "a.ts")), "KEY_NONE_WITH_ATTRIBUTES",
          Severity.ERROR, 4);
      assertTrue(validate(media("#EXT-X-KEY:METHOD=NONE", "#EXTINF:10,", "a.ts")).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AES-128", "SAMPLE-AES"})
    void encryptionNeedsUri(String method) {
      assertOne(validate(media("#EXT-X-KEY:METHOD=" + method, "#EXTINF:10,", "a.ts")), "KEY_MISSING_URI",
          Severity.ERROR, 4);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0x1234", "00000000000000000000000000000001", "0x0000000000000000000000000000000G",
        "0x000000000000000000000000000000001"})
    void invalidIv(String iv) {
      assertOne(validate(media("#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=" + iv, "#EXTINF:10,", "a.ts")),
          "KEY_INVALID_IV", Severity.ERROR, 4);
    }

    @Test
    void validIv() {
      assertTrue(validate(media("#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0X0123456789abcdef0123456789ABCDEF",
          "#EXTINF:10,", "a.ts")).isEmpty());
    }

    @Test
    void sessionKeyRules() {
      Finding none = assertOne(validate(master("#EXT-X-SESSION-KEY:METHOD=NONE", VARIANT, "v.m3u8")),
          "SESSION_KEY_METHOD_NONE", Severity.ERROR, 3);
      assertEquals("RFC 8216 §4.3.4.5", none.reference());
      Finding uri = assertOne(validate(master("#EXT-X-SESSION-KEY:METHOD=AES-128", VARIANT, "v.m3u8")),
          "KEY_MISSING_URI", Severity.ERROR, 3);
      assertTrue(uri.message().startsWith("EXT-X-SESSION-KEY"), uri.message());
    }

    @ParameterizedTest
    @ValueSource(strings = {"SAMPLE-AES-CTR", "AES-256-GCM"})
    void rfc8216bisMethodsAreAccepted(String method) {
      List<Finding> key = validate(media("#EXT-X-KEY:METHOD=" + method + ",URI=\"k\"", "#EXTINF:10,", "a.ts"));
      assertTrue(key.isEmpty(), describe(key));
      List<Finding> withKeyFormat = validate(media("#EXT-X-KEY:METHOD=" + method + ",URI=\"skd://k\","
          + "KEYFORMAT=\"com.example.drm\",KEYFORMATVERSIONS=\"1\"", "#EXTINF:10,", "a.ts"));
      assertTrue(withKeyFormat.isEmpty(), describe(withKeyFormat));
      List<Finding> session = validate(master("#EXT-X-SESSION-KEY:METHOD=" + method + ",URI=\"k\"", VARIANT,
          "v.m3u8"));
      assertTrue(session.isEmpty(), describe(session));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SAMPLE-AES-CTR", "AES-256-GCM"})
    void rfc8216bisMethodsStillNeedUri(String method) {
      List<Finding> f = validate(media("#EXT-X-KEY:METHOD=" + method, "#EXTINF:10,", "a.ts"));
      assertEquals(List.of("KEY_MISSING_URI"), codes(f), describe(f));
      assertOne(f, "KEY_MISSING_URI", Severity.ERROR, 4);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SAMPLE-AES-CTR", "AES-256-GCM"})
    void rfc8216bisMethodsMustNotHaveAnIv(String method) {
      List<Finding> key = validate(media("#EXT-X-KEY:METHOD=" + method + ",URI=\"k\","
          + "IV=0x0123456789ABCDEF0123456789ABCDEF", "#EXTINF:10,", "a.ts"));
      assertEquals(List.of("KEY_IV_NOT_ALLOWED"), codes(key), describe(key));
      Finding k = key.get(0);
      assertEquals(Severity.ERROR, k.severity());
      assertEquals(4, k.line());
      assertEquals("RFC 8216bis, EXT-X-KEY", k.reference());
      assertEquals(SRC, k.source());
      assertEquals("EXT-X-KEY with METHOD " + method + " must not have an IV attribute.", k.message());

      List<Finding> session = validate(master("#EXT-X-SESSION-KEY:METHOD=" + method + ",URI=\"k\","
          + "IV=0x0123456789ABCDEF0123456789ABCDEF", VARIANT, "v.m3u8"));
      assertEquals(List.of("KEY_IV_NOT_ALLOWED"), codes(session), describe(session));
      Finding s = session.get(0);
      assertEquals(Severity.ERROR, s.severity());
      assertEquals(3, s.line());
      assertEquals("RFC 8216bis, EXT-X-KEY", s.reference());
      assertEquals("EXT-X-SESSION-KEY with METHOD " + method + " must not have an IV attribute.", s.message());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AES-128", "SAMPLE-AES"})
    void ivIsStillAllowedForRfc8216Methods(String method) {
      List<Finding> f = validate(media("#EXT-X-KEY:METHOD=" + method + ",URI=\"k\","
          + "IV=0x0123456789ABCDEF0123456789ABCDEF", "#EXTINF:10,", "a.ts"));
      assertTrue(f.isEmpty(), describe(f));
    }

    @Test
    void invalidMethodMessageMentionsTheRfc8216bisMethods() {
      Finding key = assertOne(validate(media("#EXT-X-KEY:METHOD=AES-256,URI=\"k\"", "#EXTINF:10,", "a.ts")),
          "KEY_INVALID_METHOD", Severity.ERROR, 4);
      assertEquals("EXT-X-KEY METHOD must be NONE, AES-128 or SAMPLE-AES (or SAMPLE-AES-CTR or AES-256-GCM from "
          + "RFC 8216bis), got 'AES-256'.", key.message());
      assertEquals("RFC 8216 §4.3.2.4", key.reference());

      Finding session = assertOne(validate(master("#EXT-X-SESSION-KEY:METHOD=AES-256-CBC,URI=\"k\"", VARIANT,
          "v.m3u8")), "KEY_INVALID_METHOD", Severity.ERROR, 3);
      assertEquals("EXT-X-SESSION-KEY METHOD must be NONE, AES-128 or SAMPLE-AES (or SAMPLE-AES-CTR or AES-256-GCM "
          + "from RFC 8216bis), got 'AES-256-CBC'.", session.message());
      assertEquals("RFC 8216 §4.3.4.5", session.reference());
    }

    @Test
    void rfc8216bisMethodNamesAreCaseSensitive() {
      List<Finding> f = validate(media("#EXT-X-KEY:METHOD=sample-aes-ctr,URI=\"k\",IV=0x0123456789ABCDEF0123456789ABCDEF",
          "#EXTINF:10,", "a.ts"));
      assertTrue(single(f, "KEY_INVALID_METHOD").message().contains("'sample-aes-ctr'"));
      assertNone(f, "KEY_IV_NOT_ALLOWED");
    }
  }

  // ------------------------------------------------------------------ EXT-X-MAP, EXT-X-BYTERANGE

  @Nested
  class MapsAndByteRanges {

    @Test
    void mapMissingUri() {
      assertOne(validate(media("#EXT-X-MAP:BYTERANGE=\"100@0\"", "#EXTINF:10,", "a.m4s")), "MAP_MISSING_URI",
          Severity.ERROR, 4);
    }

    @Test
    void mapInvalidByteRange() {
      assertOne(validate(media("#EXT-X-MAP:URI=\"i.mp4\",BYTERANGE=\"abc\"", "#EXTINF:10,", "a.m4s")),
          "MAP_INVALID_BYTERANGE", Severity.ERROR, 4);
      assertTrue(validate(media("#EXT-X-MAP:URI=\"i.mp4\",BYTERANGE=\"100@0\"", "#EXTINF:10,", "a.m4s")).isEmpty());
    }

    @Test
    void invalidByteRange() {
      assertOne(validate(media("#EXT-X-BYTERANGE:abc", "#EXTINF:10,", "a.ts")), "BYTERANGE_INVALID", Severity.ERROR,
          4);
    }

    @Test
    void byteRangeWithoutOffsetNeedsPreviousSubRange() {
      assertOne(validate(media("#EXT-X-BYTERANGE:100", "#EXTINF:10,", "a.ts")), "BYTERANGE_MISSING_OFFSET",
          Severity.ERROR, 6);
      assertTrue(validate(media("#EXT-X-BYTERANGE:100@0", "#EXTINF:10,", "a.ts", "#EXT-X-BYTERANGE:100",
          "#EXTINF:10,", "a.ts")).isEmpty());
    }

    @Test
    void byteRangeAfterTheLastSegment() {
      List<Finding> f = validate(media("#EXTINF:10,", "a.ts", "#EXT-X-BYTERANGE:100@0"));
      assertOne(f, "BYTERANGE_WITHOUT_URI", Severity.WARNING, 6);
      assertEquals(1, f.size(), describe(f));
      // Both tags wait for the same URI, so that is one mistake, in either order.
      for (String[] tags : List.of(new String[] {"#EXTINF:10,", "#EXT-X-BYTERANGE:100@0"},
          new String[] {"#EXT-X-BYTERANGE:100@0", "#EXTINF:10,"})) {
        assertEquals(List.of("EXTINF_WITHOUT_URI"), codes(validate(media("#EXTINF:10,", "a.ts", tags[0], tags[1]))));
      }
      List<Finding> before = validate(media("#EXTINF:10,", "#EXT-X-BYTERANGE:100@0", "a.ts"));
      assertTrue(before.isEmpty(), describe(before));
    }

    /** 62,500,000 bytes in a second are 500 Mbit/s. */
    @ParameterizedTest
    @CsvSource({"62500000, 1, false", "62500001, 1, true", "625000000, 10, false", "625000001, 10, true", "62500001, 0.999, false",
        "62500001, 0, false"})
    void byteRangeWithAnImplausibleBitrate(long bytes, String seconds, boolean odd) {
      String[] segment = {"#EXTINF:" + seconds + ",", "#EXT-X-BYTERANGE:" + bytes + "@0", "a.ts"};
      List<Finding> f = validate(media(segment));
      if (odd) {
        assertOne(f, "VALUE_IMPLAUSIBLE", Severity.WARNING, 6);
      } else {
        assertNone(f, "VALUE_IMPLAUSIBLE");
      }
      assertNone(validate(media("#EXT-X-I-FRAMES-ONLY", segment[0], segment[1], segment[2])), "VALUE_IMPLAUSIBLE");
    }

    @Test
    void implausibleByteRangesAreReportedOnce() {
      assertOne(validate(media("#EXTINF:10,", "#EXT-X-BYTERANGE:1000@0", "a.ts", "#EXTINF:10,", "#EXT-X-BYTERANGE:900000000@1000",
          "a.ts", "#EXTINF:10,", "#EXT-X-BYTERANGE:900000000@900001000", "a.ts")), "VALUE_IMPLAUSIBLE", Severity.WARNING, 9);
    }
  }

  // ------------------------------------------------------------------ program date time, date range

  @Nested
  class Dates {

    @ParameterizedTest
    @ValueSource(strings = {"yesterday", "2026-01-01T00:00:00", "2026-13-01T00:00:00Z"})
    void invalidProgramDateTime(String value) {
      assertOne(validate(media("#EXT-X-PROGRAM-DATE-TIME:" + value, "#EXTINF:10,", "a.ts")),
          "PROGRAM_DATE_TIME_INVALID", Severity.WARNING, 4);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-01-01T00:00:00Z", "2026-01-01T00:00:00.123Z", "2026-01-01T00:00:00+02:00",
        "2010-02-19T14:54:23.031+0800"})
    void validProgramDateTimeFormats(String value) {
      assertNotNull(PlaylistValidator.parseDateTime(value));
      assertNone(validate(media("#EXT-X-PROGRAM-DATE-TIME:" + value, "#EXTINF:10,", "a.ts")),
          "PROGRAM_DATE_TIME_INVALID");
    }

    @Test
    void parseDateTimeOfNull() {
      assertNull(PlaylistValidator.parseDateTime(null));
    }

    @Test
    void programDateTimeDriftFixtureHasExactlyOneJumpBeforeTheDiscontinuity() {
      List<Finding> f = PlaylistValidator.validate(PlaylistParser.parse(Fixtures.text("playlists/pdt-drift.m3u8"),
          Fixtures.uri("playlists/pdt-drift.m3u8")));
      Finding d = single(f, "PROGRAM_DATE_TIME_DRIFT");
      assertEquals(Severity.WARNING, d.severity());
      assertNull(d.reference(), "heuristic, not an RFC rule");
      assertEquals(13, d.line(), "points at the URI line of the segment whose date-time jumped (c.ts)");
      assertTrue(d.message().contains("1 time(s)"), d.message());
      assertTrue(d.message().contains(String.format("%.1fs", 8.0)), d.message());
    }

    @Test
    void programDateTimeWithinOneSecondIsNotDrift() {
      assertNone(validate(media("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z", "#EXTINF:10,", "a.ts",
          "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:10.900Z", "#EXTINF:10,", "b.ts")), "PROGRAM_DATE_TIME_DRIFT");
    }

    @Test
    void programDateTimeJumpAcrossDiscontinuityIsNotDrift() {
      assertNone(validate(media("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z", "#EXTINF:10,", "a.ts",
          "#EXT-X-DISCONTINUITY", "#EXT-X-PROGRAM-DATE-TIME:2026-06-01T00:00:00Z", "#EXTINF:10,", "b.ts")),
          "PROGRAM_DATE_TIME_DRIFT");
    }

    @Test
    void programDateTimeDriftSumsSegmentsWithoutTheirOwnDateTime() {
      assertNone(validate(media("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z", "#EXTINF:10,", "a.ts",
          "#EXTINF:10,", "b.ts", "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:20Z", "#EXTINF:10,", "c.ts")),
          "PROGRAM_DATE_TIME_DRIFT");
      Finding back = single(validate(media("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:30Z", "#EXTINF:10,", "a.ts",
          "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z", "#EXTINF:10,", "b.ts")), "PROGRAM_DATE_TIME_DRIFT");
      assertTrue(back.message().contains(String.format("%.1fs", 40.0)), "backwards jumps count too: " + back.message());
    }

    @Test
    void hugeDateTimeGapDoesNotOverflow() {
      Finding f = single(validate(media("#EXT-X-PROGRAM-DATE-TIME:0001-01-01T00:00:00Z", "#EXTINF:10,", "a.ts",
          "#EXT-X-PROGRAM-DATE-TIME:9999-01-01T00:00:00Z", "#EXTINF:10,", "b.ts")), "PROGRAM_DATE_TIME_DRIFT");
      assertEquals(Severity.WARNING, f.severity());
    }

    private static final String PDT = "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z";

    @Test
    void dateRangeNeedsProgramDateTime() {
      assertOne(validate(media("#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T00:00:00Z\"", "#EXTINF:10,",
          "a.ts")), "DATERANGE_WITHOUT_PROGRAM_DATE_TIME", Severity.ERROR, 4);
    }

    @Test
    void dateRangeRequiredAttributes() {
      List<Finding> f = validate(media(PDT, "#EXT-X-DATERANGE:CLASS=\"x\"", "#EXTINF:10,", "a.ts"));
      assertOne(f, "DATERANGE_MISSING_ID", Severity.ERROR, 5);
      assertOne(f, "DATERANGE_MISSING_START_DATE", Severity.ERROR, 5);
    }

    @Test
    void dateRangeEndBeforeStart() {
      assertOne(validate(media(PDT, "#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T00:01:00Z\","
          + "END-DATE=\"2026-01-01T00:00:00Z\"", "#EXTINF:10,", "a.ts")), "DATERANGE_END_BEFORE_START",
          Severity.ERROR, 5);
    }

    @Test
    void dateRangeInvalidDuration() {
      assertOne(validate(media(PDT, "#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T00:00:00Z\",DURATION=-5",
          "#EXTINF:10,", "a.ts")), "DATERANGE_INVALID_DURATION", Severity.ERROR, 5);
    }

    @Test
    void endOnNextNeedsClass() {
      assertOne(validate(media(PDT, "#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T00:00:00Z\",END-ON-NEXT=YES",
          "#EXTINF:10,", "a.ts")), "DATERANGE_END_ON_NEXT_WITHOUT_CLASS", Severity.ERROR, 5);
    }

    @Test
    void validDateRange() {
      assertTrue(validate(media(PDT, "#EXT-X-DATERANGE:ID=\"ad-1\",CLASS=\"com.example.ad\","
          + "START-DATE=\"2026-01-01T00:00:00Z\",END-DATE=\"2026-01-01T00:00:30Z\",DURATION=30.0", "#EXTINF:10,",
          "a.ts")).isEmpty());
    }
  }

  // ------------------------------------------------------------------ master: structure and variants (§4.3.4.2)

  @Nested
  class Variants {

    @Test
    void streamInfWithoutUri() {
      assertOne(validate(master(VARIANT, "a.m3u8", VARIANT)), "STREAM_INF_WITHOUT_URI", Severity.ERROR, 5);
    }

    @Test
    void strayUri() {
      assertOne(validate(master("stray.m3u8", VARIANT, "a.m3u8")), "STRAY_URI", Severity.ERROR, 3);
    }

    @Test
    void noVariants() {
      assertOne(validate(master("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",URI=\"a.m3u8\"")), "NO_VARIANTS",
          Severity.WARNING, null);
    }

    @Test
    void tagsBetweenStreamInfAndUri() {
      assertOne(validate(master(VARIANT, "#EXT-X-INDEPENDENT-SEGMENTS", "a.m3u8")), "STREAM_INF_TAGS_BEFORE_URI",
          Severity.WARNING, 3);
    }

    @Test
    void bandwidthMissingOrInvalid() {
      assertOne(validate(master("#EXT-X-STREAM-INF:CODECS=\"mp4a.40.2\"", "a.m3u8")), "BANDWIDTH_MISSING",
          Severity.ERROR, 3);
      assertOne(validate(master("#EXT-X-STREAM-INF:BANDWIDTH=abc,CODECS=\"mp4a.40.2\"", "a.m3u8")),
          "BANDWIDTH_INVALID", Severity.ERROR, 3);
    }

    @Test
    void averageBandwidth() {
      assertOne(validate(master(VARIANT + ",AVERAGE-BANDWIDTH=x", "a.m3u8")), "AVERAGE_BANDWIDTH_INVALID",
          Severity.ERROR, 3);
      Finding above = assertOne(validate(master(VARIANT + ",AVERAGE-BANDWIDTH=2000000", "a.m3u8")),
          "AVERAGE_BANDWIDTH_ABOVE_PEAK", Severity.WARNING, 3);
      assertTrue(above.message().contains("2000000") && above.message().contains("1280000"), above.message());
    }

    @Test
    void codecsMissing() {
      assertOne(validate(master("#EXT-X-STREAM-INF:BANDWIDTH=1", "a.m3u8")), "CODECS_MISSING", Severity.WARNING, 3);
    }

    @Test
    void resolutionInvalidOrMissingForVideo() {
      assertOne(validate(master("#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS=\"avc1.64001f\",RESOLUTION=1280*720",
          "a.m3u8")), "RESOLUTION_INVALID", Severity.ERROR, 3);
      assertOne(validate(master("#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS=\"avc1.64001f,mp4a.40.2\"", "a.m3u8")),
          "RESOLUTION_MISSING", Severity.WARNING, 3);
      assertNone(validate(master("#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS=\"mp4a.40.2\"", "a.m3u8")),
          "RESOLUTION_MISSING");
    }

    @Test
    void frameRate() {
      assertOne(validate(master(VARIANT + ",FRAME-RATE=fast", "a.m3u8")), "FRAME_RATE_INVALID", Severity.ERROR, 3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"TYPE-0", "TYPE-1", "NONE"})
    void validHdcpLevels(String level) {
      assertNone(validate(master(VARIANT + ",HDCP-LEVEL=" + level, "a.m3u8")), "HDCP_LEVEL_INVALID");
    }

    @Test
    void invalidHdcpLevel() {
      assertOne(validate(master(VARIANT + ",HDCP-LEVEL=TYPE-2", "a.m3u8")), "HDCP_LEVEL_INVALID", Severity.ERROR, 3);
    }

    @Test
    void groupReferencesMustMatchRenditionOfSameType() {
      Finding missing = assertOne(validate(master(VARIANT + ",AUDIO=\"aud\"", "a.m3u8")), "GROUP_NOT_FOUND",
          Severity.ERROR, 3);
      assertTrue(missing.message().contains("AUDIO=\"aud\""), missing.message());

      List<Finding> wrongType = validate(master(
          "#EXT-X-MEDIA:TYPE=VIDEO,GROUP-ID=\"aud\",NAME=\"Main\",URI=\"v.m3u8\"", VARIANT + ",AUDIO=\"aud\"",
          "a.m3u8"));
      assertOne(wrongType, "GROUP_NOT_FOUND", Severity.ERROR, 4);

      assertNone(validate(master("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"x\",URI=\"x.m3u8\"",
          VARIANT + ",AUDIO=\"aud\"", "a.m3u8")), "GROUP_NOT_FOUND");
    }

    @Test
    void closedCaptionsNoneMustBeUsedOnAllVariants() {
      assertTrue(validate(master(VARIANT + ",CLOSED-CAPTIONS=NONE", "a.m3u8", VARIANT + ",CLOSED-CAPTIONS=NONE",
          "b.m3u8")).isEmpty());
      assertOne(validate(master(VARIANT + ",CLOSED-CAPTIONS=NONE", "a.m3u8", VARIANT, "b.m3u8")),
          "CLOSED_CAPTIONS_NONE_INCONSISTENT", Severity.ERROR, null);
    }

    @Test
    void quotedNoneIsAGroupName() {
      assertOne(validate(master(VARIANT + ",CLOSED-CAPTIONS=\"NONE\"", "a.m3u8")), "GROUP_NOT_FOUND", Severity.ERROR,
          3);
    }

    @Test
    void brokenMasterFixture() {
      List<Finding> f = PlaylistValidator.validate(PlaylistParser.parse(Fixtures.text("playlists/master-broken.m3u8"),
          Fixtures.uri("playlists/master-broken.m3u8")));
      assertTrue(codes(f).containsAll(List.of("MEDIA_DEFAULT_WITHOUT_AUTOSELECT", "MEDIA_DUPLICATE_NAME",
          "MEDIA_MULTIPLE_DEFAULTS", "MEDIA_CLOSED_CAPTIONS_WITH_URI", "MEDIA_MISSING_INSTREAM_ID",
          "BANDWIDTH_MISSING", "BANDWIDTH_INVALID", "GROUP_NOT_FOUND", "ATTRIBUTE_NOT_QUOTED",
          "STREAM_INF_WITHOUT_URI")), describe(f));
    }
  }

  // ------------------------------------------------------------------ renditions (§4.3.4.1, §4.3.4.1.1)

  @Nested
  class Renditions {

    private List<Finding> rendition(String attributes) {
      return validate(master("#EXT-X-MEDIA:" + attributes, VARIANT, "v.m3u8"));
    }

    @Test
    void requiredAttributes() {
      List<Finding> f = rendition("URI=\"a.m3u8\"");
      assertOne(f, "MEDIA_MISSING_TYPE", Severity.ERROR, 3);
      assertOne(f, "MEDIA_MISSING_GROUP_ID", Severity.ERROR, 3);
      assertOne(f, "MEDIA_MISSING_NAME", Severity.ERROR, 3);
    }

    @Test
    void invalidType() {
      assertTrue(single(rendition("TYPE=TEXT,GROUP-ID=\"g\",NAME=\"n\",URI=\"a.m3u8\""), "MEDIA_INVALID_TYPE")
          .message().contains("'TEXT'"));
    }

    @Test
    void subtitlesNeedUri() {
      assertOne(rendition("TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"n\""), "MEDIA_SUBTITLES_WITHOUT_URI", Severity.ERROR,
          3);
    }

    @Test
    void closedCaptionsRules() {
      assertOne(rendition("TYPE=CLOSED-CAPTIONS,GROUP-ID=\"c\",NAME=\"n\",INSTREAM-ID=\"CC1\",URI=\"c.m3u8\""),
          "MEDIA_CLOSED_CAPTIONS_WITH_URI", Severity.ERROR, 3);
      assertOne(rendition("TYPE=CLOSED-CAPTIONS,GROUP-ID=\"c\",NAME=\"n\""), "MEDIA_MISSING_INSTREAM_ID",
          Severity.ERROR, 3);
      assertOne(rendition("TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"n\",INSTREAM-ID=\"CC1\",URI=\"a.m3u8\""),
          "MEDIA_INSTREAM_ID_NOT_CC", Severity.ERROR, 3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CC0", "CC5", "SERVICE0", "SERVICE64", "cc1", "SERVICE"})
    void invalidInstreamId(String id) {
      assertOne(rendition("TYPE=CLOSED-CAPTIONS,GROUP-ID=\"c\",NAME=\"n\",INSTREAM-ID=\"" + id + "\""),
          "MEDIA_INVALID_INSTREAM_ID", Severity.ERROR, 3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CC1", "CC4", "SERVICE1", "SERVICE9", "SERVICE10", "SERVICE59", "SERVICE63"})
    void validInstreamId(String id) {
      assertNone(rendition("TYPE=CLOSED-CAPTIONS,GROUP-ID=\"c\",NAME=\"n\",INSTREAM-ID=\"" + id + "\""),
          "MEDIA_INVALID_INSTREAM_ID");
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEFAULT", "AUTOSELECT", "FORCED"})
    void yesNoAttributes(String attr) {
      Finding f = assertOne(rendition("TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"n\",URI=\"s.m3u8\"," + attr + "=TRUE"),
          "MEDIA_INVALID_" + attr, Severity.ERROR, 3);
      assertTrue(f.message().contains("'TRUE'"), f.message());
    }

    @Test
    void defaultYesNeedsAutoselectYes() {
      assertOne(rendition("TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"n\",DEFAULT=YES,AUTOSELECT=NO,URI=\"a.m3u8\""),
          "MEDIA_DEFAULT_WITHOUT_AUTOSELECT", Severity.ERROR, 3);
    }

    @Test
    void forcedOnlyForSubtitles() {
      assertOne(rendition("TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"n\",FORCED=NO,URI=\"a.m3u8\""),
          "MEDIA_FORCED_NOT_SUBTITLES", Severity.ERROR, 3);
    }

    @Test
    void namesMustBeUniqueWithinAGroupOnly() {
      Finding dup = assertOne(validate(master(
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",URI=\"1.m3u8\"",
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",URI=\"2.m3u8\"",
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"b\",NAME=\"English\",URI=\"3.m3u8\"",
          VARIANT, "v.m3u8")), "MEDIA_DUPLICATE_NAME", Severity.ERROR, 3);
      assertTrue(dup.message().contains("AUDIO/a"), dup.message());
    }

    @Test
    void atMostOneDefaultPerGroup() {
      Finding f = assertOne(validate(master(
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"one\",DEFAULT=YES,URI=\"1.m3u8\"",
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"two\",DEFAULT=YES,URI=\"2.m3u8\"",
          VARIANT, "v.m3u8")), "MEDIA_MULTIPLE_DEFAULTS", Severity.ERROR, 3);
      assertTrue(f.message().contains("2 members"), f.message());
    }
  }

  // ------------------------------------------------------------------ I-frames and session data

  @Nested
  class IFramesAndSessionData {

    @Test
    void iFrameStreamInfRequirements() {
      List<Finding> f = validate(master("#EXT-X-I-FRAME-STREAM-INF:CODECS=\"avc1.64001f\"", VARIANT, "v.m3u8"));
      assertOne(f, "IFRAME_BANDWIDTH_MISSING", Severity.ERROR, 3);
      assertOne(f, "IFRAME_URI_MISSING", Severity.ERROR, 3);
    }

    /** The highest variant in 1280x720 has 2,000,000 bits a second, the one in 1920x1080 has 6,000,000. */
    @ParameterizedTest
    @CsvSource({"'BANDWIDTH=20000000,RESOLUTION=1280x720', false", "'BANDWIDTH=20000010,RESOLUTION=1280x720', true",
        "'BANDWIDTH=20000010,RESOLUTION=1920x1080', false", "'BANDWIDTH=20000010,RESOLUTION=960x540', false",
        "BANDWIDTH=20000010, false", "'BANDWIDTH=200000,RESOLUTION=1280x720', false",
        "'BANDWIDTH=90000000000,RESOLUTION=1280x720', true"})
    void iFramesWithMoreBitsThanTheVideo(String attributes, boolean odd) {
      List<Finding> f = validate(master(VARIANT, "low.m3u8", VARIANT.replace("1280000", "2000000"), "high.m3u8",
          VARIANT.replace("1280000", "6000000").replace("1280x720", "1920x1080"), "full.m3u8",
          "#EXT-X-I-FRAME-STREAM-INF:" + attributes + ",URI=\"i.m3u8\""));
      if (odd) {
        assertOne(f, "VALUE_IMPLAUSIBLE", Severity.WARNING, 9);
        assertEquals(1, f.size(), describe(f));
      } else {
        assertTrue(f.isEmpty(), describe(f));
      }
    }

    @Test
    void sessionDataRequirements() {
      assertOne(validate(master("#EXT-X-SESSION-DATA:VALUE=\"x\"", VARIANT, "v.m3u8")), "SESSION_DATA_MISSING_DATA_ID",
          Severity.ERROR, 3);
      assertOne(validate(master("#EXT-X-SESSION-DATA:DATA-ID=\"com.example.a\",VALUE=\"x\",URI=\"d.json\"", VARIANT,
          "v.m3u8")), "SESSION_DATA_VALUE_XOR_URI", Severity.ERROR, 3);
      assertOne(validate(master("#EXT-X-SESSION-DATA:DATA-ID=\"com.example.a\"", VARIANT, "v.m3u8")),
          "SESSION_DATA_VALUE_XOR_URI", Severity.ERROR, 3);
    }
  }

  // ------------------------------------------------------------------ helpers, Severity, Finding

  @Nested
  class Helpers {

    @ParameterizedTest
    @ValueSource(strings = {"avc1.64001f", "AVC1.4d401e", "avc3.640028", "hvc1.1.6.L93.B0", "hev1.1.6.L93.B0",
        "dvh1.05.06", "av01.0.04M.08", "vp09.00.10.08", "vp08"})
    void videoCodecs(String codec) {
      assertTrue(PlaylistValidator.isVideoCodec(codec));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mp4a.40.2", "ec-3", "ac-3", "opus", "stpp.ttml.im1t", "wvtt"})
    void nonVideoCodecs(String codec) {
      assertFalse(PlaylistValidator.isVideoCodec(codec));
    }

    @Test
    void severityOrdering() {
      assertTrue(Severity.ERROR.atLeast(Severity.ERROR));
      assertTrue(Severity.ERROR.atLeast(Severity.INFO));
      assertTrue(Severity.WARNING.atLeast(Severity.WARNING));
      assertFalse(Severity.WARNING.atLeast(Severity.ERROR));
      assertFalse(Severity.INFO.atLeast(Severity.WARNING));
      assertTrue(Severity.INFO.atLeast(Severity.INFO));
    }

    @Test
    void findingWithSource() {
      Finding f = new Finding(Severity.ERROR, "X", "m", "a", 3, "RFC 8216 §4");
      Finding g = f.withSource("b");
      assertEquals("b", g.source());
      assertEquals(new Finding(Severity.ERROR, "X", "m", "b", 3, "RFC 8216 §4"), g);
    }
  }

  @Nested
  class Characteristics {

    private List<Finding> check(String characteristics) {
      return withCode(validate(master("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\",LANGUAGE=\"en\",AUTOSELECT=YES,CHARACTERISTICS=\"" + characteristics
          + "\",URI=\"en.m3u8\"", VARIANT + ",SUBTITLES=\"subs\"", "v.m3u8")), "CHARACTERISTIC_UNKNOWN");
    }

    @ParameterizedTest
    @ValueSource(strings = {"public.accessibility.transcribes-spoken-dialog,public.accessibility.describes-music-and-sound",
        "public.accessibility.transcribes-spoken-dialog, public.accessibility.describes-music-and-sound", "public.accessibility.describes-video",
        "public.accessibility.enhances-speech-intelligibility", "public.easy-to-read,public.machine-generated", "com.example.home", ""})
    void knownNamesAndNamesOfOthers(String characteristics) {
      assertEquals(List.of(), check(characteristics));
    }

    @ParameterizedTest
    @ValueSource(strings = {"public.accessibility.describes-music-and-sounds", "public.accessibility.transcribes-spoken-dialogue", "Public.accessibility.describes-video",
        "public.accessibilty.describes-video"})
    void mistypedNames(String characteristics) {
      List<Finding> f = check("public.accessibility.transcribes-spoken-dialog," + characteristics);
      assertEquals(1, f.size(), describe(f));
      assertEquals(Severity.WARNING, f.get(0).severity());
      assertEquals(3, f.get(0).line());
      assertTrue(f.get(0).message().contains("'" + characteristics + "'"), f.get(0).message());
    }
  }
}
