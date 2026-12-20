package ai.hlsanalyzer.playlist;

import static ai.hlsanalyzer.testutil.Fixtures.BASE;
import static ai.hlsanalyzer.testutil.Fixtures.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Fixtures;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PlaylistParserTest {

  @Nested
  class TypeDetection {

    @Test
    void mediaPlaylist() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXTINF:10,", "a.ts", "#EXT-X-ENDLIST");
      assertEquals(Playlist.Type.MEDIA, p.type());
      assertTrue(p.isMedia());
      assertFalse(p.isMaster());
      assertFalse(p.isMixed());
    }

    @Test
    void masterPlaylist() {
      Playlist p = parse("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1000", "v.m3u8");
      assertEquals(Playlist.Type.MASTER, p.type());
      assertTrue(p.isMaster());
      assertFalse(p.isMixed());
      assertTrue(p.segments().isEmpty());
    }

    @Test
    void uriLinesWithoutTagsAreMedia() {
      assertEquals(Playlist.Type.MEDIA, parse("#EXTM3U", "a.ts").type());
    }

    @Test
    void nothingRecognizableIsUnknown() {
      assertEquals(Playlist.Type.UNKNOWN, parse("#EXTM3U").type());
      assertEquals(Playlist.Type.UNKNOWN, PlaylistParser.parse("", BASE).type());
      assertEquals(Playlist.Type.UNKNOWN, PlaylistParser.parse(null, BASE).type());
      assertTrue(PlaylistParser.parse(null, BASE).lines().isEmpty());
    }

    @Test
    void masterAndMediaTagsTogetherIsMixedMasterWithStrayUris() {
      Playlist p = parse("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1000", "v.m3u8", "#EXTINF:10,", "a.ts");
      assertEquals(Playlist.Type.MASTER, p.type());
      assertTrue(p.isMixed());
      assertTrue(p.segments().isEmpty(), "segments are not kept in a master playlist");
      assertEquals(List.of(5), p.strayUriLines());
      assertTrue(p.firstSegmentLine().isEmpty());
    }

    @Test
    void keyTagInMasterMakesItMixed() {
      assertTrue(parse("#EXTM3U", "#EXT-X-KEY:METHOD=NONE", "#EXT-X-STREAM-INF:BANDWIDTH=1", "v.m3u8").isMixed());
    }

    @Test
    void commonTagsDoNotDecideTheType() {
      Playlist p = parse("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-INDEPENDENT-SEGMENTS", "#EXT-X-START:TIME-OFFSET=0");
      assertEquals(Playlist.Type.UNKNOWN, p.type());
    }
  }

  @Nested
  class FileLevel {

    @Test
    void byteOrderMarkIsDetectedAndStripped() {
      Playlist p = PlaylistParser.parse("﻿#EXTM3U\n#EXT-X-TARGETDURATION:2\n", BASE);
      assertTrue(p.hasBom());
      assertTrue(p.startsWithExtM3u());
      assertEquals("#EXTM3U", p.lines().get(0));
    }

    @Test
    void noBom() {
      assertFalse(parse("#EXTM3U").hasBom());
    }

    @Test
    void extM3uMustBeTheFirstLine() {
      assertFalse(parse("#EXT-X-VERSION:3", "#EXTM3U").startsWithExtM3u());
      assertFalse(parse("", "#EXTM3U").startsWithExtM3u());
      assertTrue(parse("#EXTM3U").startsWithExtM3u());
    }

    @Test
    void crlfLineEndingsAreSplitCleanly() {
      Playlist p = PlaylistParser.parse("#EXTM3U\r\n#EXT-X-TARGETDURATION:2\r\n#EXTINF:2,\r\na.ts\r\n", BASE);
      assertEquals(List.of("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,", "a.ts"), p.lines());
      assertTrue(p.controlCharLines().isEmpty());
      assertEquals("a.ts", p.segments().get(0).uri());
    }

    @Test
    void trailingNewlineIsOptional() {
      assertEquals(2, PlaylistParser.parse("#EXTM3U\na.ts", BASE).lines().size());
      assertEquals(2, PlaylistParser.parse("#EXTM3U\na.ts\n", BASE).lines().size());
    }

    @Test
    void controlCharactersAreRecordedPerLineButTabIsSeparate() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2", "#EXTINF:2,\u0001", "a.ts", "#EXTINF:2,\tx",
          "b\u007F.ts", "#EXTINF:2,\u0085", "c.ts");
      assertEquals(List.of(3, 6, 7), p.controlCharLines());
      assertEquals(List.of(5), p.tabLines());
    }

    @Test
    void leadingAndTrailingSpacesAreRecordedButBlankLinesAreNot() {
      Playlist p = parse("#EXTM3U", " #EXT-X-TARGETDURATION:2", "", "   ", "#EXTINF:2,", "a.ts  ");
      assertEquals(List.of(2, 6), p.whitespaceLines());
      assertEquals(2L, p.targetDuration(), "the tag is still parsed after stripping");
      assertEquals("a.ts", p.segments().get(0).uri());
    }

    @Test
    void tabOnlyLineCountsAsTabButIsSkipped() {
      Playlist p = parse("#EXTM3U", "\t", "a.ts");
      assertEquals(List.of(2), p.tabLines());
      assertEquals(1, p.segments().size());
    }

    @Test
    void commentsAreIgnoredButExtPrefixedLinesAreTags() {
      Playlist p = parse("#EXTM3U", "# a comment", "#EXT-X-CUSTOM:1", "#EXT-X-ENDLIST");
      assertEquals(List.of("EXTM3U", "EXT-X-CUSTOM", "EXT-X-ENDLIST"), p.tags().stream().map(Tag::name).toList());
      Tag custom = p.first("EXT-X-CUSTOM").orElseThrow();
      assertEquals("1", custom.value());
      assertEquals(3, custom.line());
      assertTrue(custom.hasValue());
      assertFalse(p.first("EXT-X-ENDLIST").orElseThrow().hasValue());
    }
  }

  @Nested
  class Segments {

    @Test
    void sequenceNumbersStartAtMediaSequence() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:10", "#EXT-X-MEDIA-SEQUENCE:100",
          "#EXTINF:9.5,first", "a.ts", "#EXTINF:10,", "b.ts", "#EXTINF:8,", "c.ts");
      List<MediaSegment> s = p.segments();
      assertEquals(List.of(100L, 101L, 102L), s.stream().map(MediaSegment::sequence).toList());
      MediaSegment a = s.get(0);
      assertEquals("a.ts", a.uri());
      assertEquals(URI.create("http://example.com/live/a.ts"), a.resolvedUri());
      assertEquals(9.5, a.duration());
      assertEquals("9.5", a.durationText());
      assertEquals("first", a.title());
      assertEquals(4, a.extinfLine());
      assertEquals(5, a.line());
      assertEquals("", s.get(1).title());
      assertEquals(Integer.valueOf(5), p.firstSegmentLine().orElseThrow());
      assertEquals(27.5, p.totalDuration(), 1e-9);
    }

    @Test
    void mediaSequenceIsPreScannedEvenWhenItComesLate() {
      Playlist p = parse("#EXTM3U", "#EXTINF:1,", "a.ts", "#EXT-X-MEDIA-SEQUENCE:7");
      assertEquals(7L, p.segments().get(0).sequence());
    }

    @Test
    void titleMayContainCommas() {
      Playlist p = parse("#EXTM3U", "#EXTINF:10.0,Title, with comma", "a.ts");
      assertEquals("Title, with comma", p.segments().get(0).title());
      assertEquals(10.0, p.segments().get(0).duration());
    }

    @Test
    void malformedOrMissingExtinfValues() {
      Playlist p = parse("#EXTM3U", "#EXTINF:abc,", "a.ts", "#EXTINF", "b.ts", "c.ts", "#EXTINF: 3 ,", "d.ts");
      MediaSegment a = p.segments().get(0);
      assertNull(a.duration());
      assertEquals("abc", a.durationText());
      MediaSegment b = p.segments().get(1);
      assertNull(b.duration());
      assertEquals("", b.durationText());
      assertNull(b.title());
      MediaSegment c = p.segments().get(2);
      assertNull(c.extinfLine());
      assertNull(c.durationText());
      assertEquals(3.0, p.segments().get(3).duration(), "duration is stripped of spaces");
    }

    @ParameterizedTest
    @ValueSource(strings = {"10", "9.97", "0", "0.000"})
    void parseDurationAcceptsDecimals(String text) {
      assertNotNull(PlaylistParser.parseDuration(text));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"-1", "1e3", ".5", "10.", "abc", "1,5"})
    void parseDurationRejectsOtherForms(String text) {
      assertNull(PlaylistParser.parseDuration(text));
    }

    @Test
    void perSegmentTagsApplyToTheNextSegmentOnly() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-DISCONTINUITY", "#EXT-X-GAP", "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z",
          "#EXTINF:2,", "a.ts", "#EXTINF:2,", "b.ts");
      MediaSegment a = p.segments().get(0);
      MediaSegment b = p.segments().get(1);
      assertTrue(a.discontinuity());
      assertTrue(a.gap());
      assertEquals("2026-01-01T00:00:00Z", a.programDateTime());
      assertFalse(b.discontinuity());
      assertFalse(b.gap());
      assertNull(b.programDateTime());
    }

    @Test
    void keyStaysInEffectUntilReplaced() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-KEY:METHOD=AES-128,URI=\"k1.bin\"", "#EXTINF:2,", "a.ts", "#EXTINF:2,", "b.ts",
          "#EXT-X-KEY:METHOD=NONE", "#EXTINF:2,", "c.ts");
      List<MediaSegment> s = p.segments();
      assertEquals("AES-128", s.get(0).key().method());
      assertEquals("k1.bin", s.get(0).key().uri());
      assertEquals(3, s.get(0).key().line());
      assertSame(s.get(0).key(), s.get(1).key());
      assertTrue(s.get(0).encrypted());
      assertTrue(s.get(1).encrypted());
      assertEquals("NONE", s.get(2).key().method());
      assertFalse(s.get(2).encrypted());
    }

    @Test
    void mapStaysInEffectUntilReplaced() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-MAP:URI=\"init1.mp4\",BYTERANGE=\"720\"", "#EXTINF:2,", "a.m4s", "#EXTINF:2,", "b.m4s",
          "#EXT-X-MAP:URI=\"init2.mp4\"", "#EXTINF:2,", "c.m4s");
      List<MediaSegment> s = p.segments();
      InitSection m1 = s.get(0).map();
      assertEquals("init1.mp4", m1.uri());
      assertEquals(URI.create("http://example.com/live/init1.mp4"), m1.resolvedUri());
      assertEquals(0L, m1.byteRange().resolvedOffset(), "a MAP byte range without offset starts at 0");
      assertEquals("bytes=0-719", m1.byteRange().httpRange());
      assertSame(m1, s.get(1).map());
      assertEquals("init2.mp4", s.get(2).map().uri());
      assertNull(s.get(2).map().byteRange());
    }

    @Test
    void mapWithInvalidUriIsRecorded() {
      Playlist p = parse("#EXTM3U", "#EXT-X-MAP:URI=\"bad init.mp4\"", "#EXTINF:2,", "a.m4s");
      assertEquals(List.of(2), p.invalidUriLines());
      assertNull(p.segments().get(0).map().resolvedUri());
    }

    @Test
    void byteRangeOffsetsContinueWithinTheSameResource() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:2",
          "#EXT-X-BYTERANGE:100@0", "#EXTINF:2,", "all.ts",
          "#EXT-X-BYTERANGE:200", "#EXTINF:2,", "all.ts",
          "#EXT-X-BYTERANGE:50", "#EXTINF:2,", "all.ts",
          "#EXT-X-BYTERANGE:10", "#EXTINF:2,", "other.ts",
          "#EXTINF:2,", "plain.ts",
          "#EXT-X-BYTERANGE:10", "#EXTINF:2,", "plain.ts",
          "#EXT-X-BYTERANGE:5@1000", "#EXTINF:2,", "x.ts");
      List<MediaSegment> s = p.segments();
      assertEquals(0L, s.get(0).byteRange().resolvedOffset());
      assertEquals(100L, s.get(1).byteRange().resolvedOffset());
      assertEquals(300L, s.get(2).byteRange().resolvedOffset());
      assertNull(s.get(3).byteRange().resolvedOffset(), "different resource: offset cannot be inferred");
      assertNull(s.get(4).byteRange());
      assertNull(s.get(5).byteRange().resolvedOffset(), "previous segment was not a sub-range");
      assertEquals(1000L, s.get(6).byteRange().resolvedOffset());
    }

    @Test
    void invalidByteRangeIsDropped() {
      Playlist p = parse("#EXTM3U", "#EXT-X-BYTERANGE:abc", "#EXTINF:2,", "a.ts");
      assertNull(p.segments().get(0).byteRange());
    }

    @Test
    void danglingExtinfIsRecorded() {
      Playlist p = parse("#EXTM3U", "#EXTINF:2,", "#EXTINF:2,", "a.ts", "#EXTINF:2,");
      assertEquals(List.of(2, 5), p.danglingExtinfLines());
      assertEquals(3, p.segments().get(0).extinfLine());
    }

    @Test
    void invalidSegmentUriIsRecordedButKept() {
      Playlist p = parse("#EXTM3U", "#EXTINF:2,", "seg 1.ts");
      assertEquals(List.of(3), p.invalidUriLines());
      assertEquals(1, p.segments().size());
      assertNull(p.segments().get(0).resolvedUri());
    }
  }

  /** RFC 8216 §4.3.2.4: one key for each KEYFORMAT, until the next with the same KEYFORMAT or METHOD=NONE. */
  @Nested
  class KeysInEffect {

    private static final String SEGMENT = "#EXTINF:2,\na.ts";

    private static String key(String uri, String format) {
      return "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"" + uri + "\"" + (format == null ? "" : ",KEYFORMAT=\"" + format + "\"");
    }

    /** The URIs of the keys of each segment. */
    private static List<List<String>> uris(String... lines) {
      return parse(lines).segments().stream().map(s -> s.keys().stream().map(Key::uri).toList()).toList();
    }

    @Test
    void noneWithoutAKey() {
      assertEquals(List.of(List.of()), uris("#EXTM3U", SEGMENT));
    }

    @Test
    void oneForEachKeyFormat() {
      Playlist p = parse("#EXTM3U", key("w", "com.widevine"), key("p", "com.microsoft.playready"), key("i", null), SEGMENT, SEGMENT);
      for (MediaSegment s : p.segments()) {
        assertEquals(List.of("w", "p", "i"), s.keys().stream().map(Key::uri).toList());
        assertEquals(List.of(2, 3, 4), s.keys().stream().map(Key::line).toList());
        assertSame(s.keys().get(2), s.key(), "the last one");
      }
    }

    @Test
    void theNextWithTheSameKeyFormatReplacesOnlyThatOne() {
      assertEquals(List.of(List.of("w1", "p1"), List.of("p1", "w2"), List.of("w2", "p2")), uris("#EXTM3U", key("w1", "com.widevine"),
          key("p1", "com.microsoft.playready"), SEGMENT, key("w2", "com.widevine"), SEGMENT, key("p2", "com.microsoft.playready"),
          SEGMENT));
    }

    @Test
    void replacedBeforeItsFirstSegment() {
      assertEquals(List.of(List.of("w2")), uris("#EXTM3U", key("w1", "com.widevine"), key("w2", "com.widevine"), SEGMENT));
    }

    /** The format is "identity" when the attribute is missing. */
    @Test
    void identityIsTheDefault() {
      assertEquals(List.of(List.of("b")), uris("#EXTM3U", key("a", null), key("b", "identity"), SEGMENT));
      assertEquals(List.of(List.of("b")), uris("#EXTM3U", key("a", "identity"), key("b", null), SEGMENT));
    }

    @Test
    void noneEndsAllOfThem() {
      assertEquals(List.of(List.of("w", "i"), List.of(), List.of("p")), uris("#EXTM3U", key("w", "com.widevine"), key("i", null),
          SEGMENT, "#EXT-X-KEY:METHOD=NONE", SEGMENT, key("p", "com.microsoft.playready"), SEGMENT));
    }

    @Test
    void theListCannotBeChanged() {
      MediaSegment s = parse("#EXTM3U", key("w", "com.widevine"), SEGMENT).segments().get(0);
      assertThrows(UnsupportedOperationException.class, () -> s.keys().clear());
    }
  }

  @Nested
  class Master {

    @Test
    void variantsKeepTheirAttributesAndUriLine() {
      Playlist p = parse("#EXTM3U",
          "#EXT-X-STREAM-INF:BANDWIDTH=1280000,RESOLUTION=1280x720",
          "# a comment does not count as a tag",
          "hi/index.m3u8",
          "#EXT-X-STREAM-INF:BANDWIDTH=640000",
          "#EXT-X-SESSION-DATA:DATA-ID=\"com.example.x\",VALUE=\"1\"",
          "lo/index.m3u8");
      Variant hi = p.variants().get(0);
      assertEquals(2, hi.line());
      assertEquals("hi/index.m3u8", hi.uri());
      assertEquals(URI.create("http://example.com/live/hi/index.m3u8"), hi.resolvedUri());
      assertEquals(4, hi.uriLine());
      assertFalse(hi.tagsBetween());
      assertEquals(1280000L, hi.bandwidth());
      assertTrue(p.variants().get(1).tagsBetween());
    }

    @Test
    void danglingStreamInf() {
      Playlist p = parse("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1", "#EXT-X-STREAM-INF:BANDWIDTH=2", "v.m3u8",
          "#EXT-X-STREAM-INF:BANDWIDTH=3");
      assertEquals(List.of(2, 5), p.danglingStreamInfLines());
      assertEquals(1, p.variants().size());
      assertEquals(2L, p.variants().get(0).bandwidth());
    }

    @Test
    void strayUriLines() {
      Playlist p = parse("#EXTM3U", "stray.m3u8", "#EXT-X-STREAM-INF:BANDWIDTH=1", "v.m3u8", "also-stray.m3u8");
      assertEquals(List.of(2, 5), p.strayUriLines());
    }

    @Test
    void renditionsIFramesAndSessionKeys() {
      Playlist p = parse("#EXTM3U",
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"English\",URI=\"audio/en.m3u8\"",
          "#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"CC1\",INSTREAM-ID=\"CC1\"",
          "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"sub\",NAME=\"Bad\",URI=\"bad uri.m3u8\"",
          "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1000,URI=\"iframe.m3u8\"",
          "#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"key.bin\"",
          "#EXT-X-STREAM-INF:BANDWIDTH=1",
          "v.m3u8");
      Rendition audio = p.renditions().get(0);
      assertEquals("AUDIO", audio.type());
      assertEquals("aud", audio.groupId());
      assertEquals("English", audio.name());
      assertEquals(URI.create("http://example.com/live/audio/en.m3u8"), audio.resolvedUri());
      assertNull(p.renditions().get(1).resolvedUri(), "no URI attribute");
      assertNull(p.renditions().get(2).resolvedUri());
      assertEquals(List.of(4), p.invalidUriLines());
      assertEquals(URI.create("http://example.com/live/iframe.m3u8"), p.iFrameVariants().get(0).resolvedUri());
      assertEquals(5, p.iFrameVariants().get(0).line());
      assertEquals("AES-128", p.sessionKeys().get(0).method());
    }
  }

  @Nested
  class Accessors {

    @Test
    void versionAndDefaults() {
      Playlist p = parse("#EXTM3U", "#EXT-X-VERSION:6", "#EXT-X-TARGETDURATION:6",
          "#EXT-X-DISCONTINUITY-SEQUENCE:3", "#EXT-X-PLAYLIST-TYPE:EVENT", "#EXT-X-I-FRAMES-ONLY", "#EXTINF:1,", "a.ts");
      assertEquals(6, p.version());
      assertEquals(6, p.effectiveVersion());
      assertEquals(6L, p.targetDuration());
      assertEquals(0L, p.mediaSequence());
      assertEquals(3L, p.discontinuitySequence());
      assertEquals("EVENT", p.playlistType());
      assertTrue(p.iFramesOnly());
      assertFalse(p.hasEndList());
      assertTrue(p.isLive());
      assertEquals(BASE, p.uri());
    }

    @Test
    void absentOrMalformedValues() {
      Playlist p = parse("#EXTM3U", "#EXT-X-VERSION:x", "#EXT-X-TARGETDURATION:6.5", "#EXT-X-MEDIA-SEQUENCE:-1",
          "#EXTINF:1,", "a.ts", "#EXT-X-ENDLIST");
      assertNull(p.version());
      assertEquals(1, p.effectiveVersion());
      assertNull(p.targetDuration());
      assertEquals(0L, p.mediaSequence());
      assertFalse(p.isLive());
      assertNull(parse("#EXTM3U").version());
      assertEquals(1, parse("#EXTM3U").effectiveVersion());
    }

    @Test
    void masterIsNeverLive() {
      assertFalse(parse("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1", "v.m3u8").isLive());
    }

    @Test
    void tagQueries() {
      Playlist p = parse("#EXTM3U", "#EXT-X-CUSTOM:1", "#EXT-X-CUSTOM:2");
      assertEquals(2, p.count("EXT-X-CUSTOM"));
      assertEquals(2, p.tags("EXT-X-CUSTOM").size());
      assertTrue(p.has("EXT-X-CUSTOM"));
      assertFalse(p.has("EXT-X-OTHER"));
      assertEquals("1", p.first("EXT-X-CUSTOM").orElseThrow().value());
      assertTrue(p.first("EXT-X-OTHER").isEmpty());
    }

    @Test
    void excerptIsClamped() {
      Playlist p = parse("#EXTM3U", "a", "b");
      assertEquals(List.of("#EXTM3U", "a"), p.excerpt(2));
      assertEquals(3, p.excerpt(100).size());
    }

    @Test
    void totalDurationSkipsUnknownDurations() {
      assertEquals(2.0, parse("#EXTM3U", "#EXTINF:2,", "a.ts", "#EXTINF:x,", "b.ts").totalDuration(), 1e-9);
    }

    @Test
    void listsAreReadOnly() {
      Playlist p = parse("#EXTM3U", "#EXTINF:2,", "a.ts");
      assertThrows(UnsupportedOperationException.class, () -> p.segments().clear());
      assertThrows(UnsupportedOperationException.class, () -> p.tags().clear());
      assertThrows(UnsupportedOperationException.class, () -> p.lines().clear());
    }

    @Test
    void nullBaseKeepsRelativeUris() {
      Playlist p = PlaylistParser.parse(Fixtures.lines("#EXTM3U", "#EXTINF:2,", "a.ts"), null);
      assertEquals(URI.create("a.ts"), p.segments().get(0).resolvedUri());
      assertNull(p.uri());
    }
  }
}
