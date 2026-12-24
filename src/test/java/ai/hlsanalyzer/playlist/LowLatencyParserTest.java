package ai.hlsanalyzer.playlist;

import static ai.hlsanalyzer.testutil.Fixtures.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Fixtures;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Parsing of the Low-Latency HLS tags: EXT-X-PART, EXT-X-PART-INF, EXT-X-SKIP, hints and reports. */
class LowLatencyParserTest {

  private static Playlist fixture(String resource) {
    return PlaylistParser.parse(Fixtures.text(resource), Fixtures.uri(resource));
  }

  private static List<Integer> parents(Playlist p) {
    return p.parts().stream().map(Part::parentIndex).toList();
  }

  private static List<Long> sequences(Playlist p) {
    return p.segments().stream().map(MediaSegment::sequence).toList();
  }

  @Nested
  class Parts {

    @Test
    void parentIndexIsTheIndexOfTheFollowingSegmentUri() {
      Playlist p = fixture("llhls/valid-llhls.m3u8");
      assertEquals(10, p.parts().size());
      assertEquals(Arrays.asList(3, 3, 3, 3, 4, 4, 4, 4, null, null), parents(p));
      // An index into segments(), not a media sequence number.
      assertEquals("seg103.ts", p.segments().get(3).uri());
      assertEquals(103L, p.segments().get(3).sequence());
      assertEquals(List.of(14, 15, 16, 17, 20, 21, 22, 23, 26, 27), p.parts().stream().map(Part::line).toList());
    }

    @Test
    void trailingPartsBelongToTheSegmentStillBeingProduced() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXTINF:4.0,", "a.ts",
          "#EXT-X-PART:DURATION=1.0,URI=\"b.0.ts\"", "#EXT-X-PART:DURATION=1.0,URI=\"b.1.ts\"");
      assertEquals(Arrays.asList(null, null), parents(p));
      assertEquals(1, p.segments().size());
    }

    @Test
    void partsBetweenExtinfAndUriBelongToThatSegment() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXTINF:1.0,", "#EXT-X-PART:DURATION=1.0,URI=\"a.0.ts\"",
          "a.ts");
      assertEquals(List.of(0), parents(p));
    }

    @Test
    void onlyPlaylistWithPartsBeforeEverySegment() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-PART:DURATION=2.0,URI=\"a.0.ts\"",
          "#EXT-X-PART:DURATION=2.0,URI=\"a.1.ts\"", "#EXTINF:4.0,", "a.ts", "#EXT-X-PART:DURATION=2.0,URI=\"b.0.ts\"",
          "#EXTINF:2.0,", "b.ts", "#EXT-X-PART:DURATION=2.0,URI=\"c.0.ts\"");
      assertEquals(Arrays.asList(0, 0, 1, null), parents(p));
    }

    @Test
    void partAttributes() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4",
          "#EXT-X-PART:DURATION=0.5,URI=\"parts/a.0.mp4\",INDEPENDENT=YES,GAP=YES,BYTERANGE=\"100@0\"",
          "#EXT-X-PART:DURATION=1,URI=\"a.1.mp4\"", "#EXTINF:1.5,", "a.mp4");
      Part first = p.parts().get(0);
      assertEquals(3, first.line());
      assertEquals("parts/a.0.mp4", first.uri());
      assertEquals(URI.create("http://example.com/live/parts/a.0.mp4"), first.resolvedUri());
      assertEquals(0.5, first.duration());
      assertTrue(first.independent());
      assertTrue(first.gap());
      assertEquals("100@0", first.attributes().getOrNull("BYTERANGE"));
      assertEquals(0, first.parentIndex());
      Part second = p.parts().get(1);
      assertEquals(1.0, second.duration(), "a decimal-integer DURATION is accepted");
      assertFalse(second.independent());
      assertFalse(second.gap());
    }

    @ParameterizedTest
    @ValueSource(strings = {"URI=\"p.ts\"", "DURATION=abc,URI=\"p.ts\"", "DURATION=-1.0,URI=\"p.ts\"",
        "DURATION=.5,URI=\"p.ts\"", "DURATION=1.0s,URI=\"p.ts\"", "DURATION=,URI=\"p.ts\""})
    void missingOrMalformedDurationIsNull(String attributes) {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-PART:" + attributes);
      assertNull(p.parts().get(0).duration());
    }

    @Test
    void flagsAreOnlySetByYes() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-PART:DURATION=1.0,URI=\"a.ts\",INDEPENDENT=NO,"
          + "GAP=yes", "#EXT-X-PART:DURATION=1.0,URI=\"b.ts\",INDEPENDENT=\"YES\"");
      assertFalse(p.parts().get(0).independent());
      assertFalse(p.parts().get(0).gap());
      assertTrue(p.parts().get(1).independent(), "a quoted YES still reads as YES (the validator flags the quotes)");
    }

    @Test
    void missingUri() {
      Part part = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-PART:DURATION=1.0").parts().get(0);
      assertNull(part.uri());
      assertNull(part.resolvedUri());
    }

    @Test
    void invalidPartUriIsKeptButNotResolved() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-PART:DURATION=1.0,URI=\"p 1.ts\"");
      assertEquals("p 1.ts", p.parts().get(0).uri());
      assertNull(p.parts().get(0).resolvedUri());
      assertEquals(List.of(3), p.invalidUriLines());
    }

    @Test
    void partsListIsUnmodifiable() {
      Playlist p = fixture("llhls/valid-llhls.m3u8");
      assertThrows(UnsupportedOperationException.class, () -> p.parts().clear());
    }

    @Test
    void withParentCopiesEverythingButTheParent() {
      Part part = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-PART:DURATION=1.0,URI=\"a.ts\",INDEPENDENT=YES")
          .parts().get(0);
      Part moved = part.withParent(7);
      assertNotSame(part, moved);
      assertEquals(7, moved.parentIndex());
      assertNull(part.parentIndex(), "the original is unchanged");
      assertEquals(new Part(part.attributes(), part.line(), part.uri(), part.resolvedUri(), part.duration(),
          part.independent(), part.gap(), 7), moved);
    }

    @Test
    void regularPlaylistsHaveNoParts() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXTINF:4,", "a.ts", "#EXT-X-ENDLIST");
      assertTrue(p.parts().isEmpty());
      assertEquals(0, p.skippedSegments());
    }
  }

  @Nested
  class MasterPlaylists {

    @Test
    void partsAreClearedForMasterPlaylists() {
      Playlist p = parse("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1000", "v.m3u8",
          "#EXT-X-PART:DURATION=1.0,URI=\"a.0.ts\"", "#EXTINF:1.0,", "a.ts", "#EXT-X-PART:DURATION=1.0,URI=\"b.0.ts\"");
      assertEquals(Playlist.Type.MASTER, p.type());
      assertTrue(p.isMixed());
      assertTrue(p.parts().isEmpty(), "neither parented nor trailing parts survive");
      assertTrue(p.segments().isEmpty());
      assertFalse(p.isLowLatency());
    }
  }

  @Nested
  class DeltaUpdates {

    @Test
    void skippedSegmentsAdvanceTheMediaSequenceOfTheSegmentsThatFollow() {
      Playlist p = fixture("llhls/delta-update.m3u8");
      assertEquals(10, p.skippedSegments());
      assertEquals(50, p.mediaSequence(), "EXT-X-MEDIA-SEQUENCE itself is unchanged");
      assertEquals(List.of("seg60.ts", "seg61.ts", "seg62.ts", "seg63.ts", "seg64.ts", "seg65.ts"),
          p.segments().stream().map(MediaSegment::uri).toList());
      assertEquals(List.of(60L, 61L, 62L, 63L, 64L, 65L), sequences(p));
    }

    @Test
    void withoutMediaSequenceTheSkipCountsFromZero() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-SKIP:SKIPPED-SEGMENTS=3", "#EXTINF:4,",
          "a.ts");
      assertEquals(List.of(3L), sequences(p));
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-SKIP:SKIPPED-SEGMENTS=x", "#EXT-X-SKIP:SKIPPED-SEGMENTS=-1",
        "#EXT-X-SKIP:SKIPPED-SEGMENTS=1.5", "#EXT-X-SKIP:SKIPPED-SEGMENTS=99999999999999999999", "#EXT-X-SKIP:",
        "#EXT-X-SKIP"})
    void invalidSkipDoesNotAdvanceNumbering(String skip) {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-MEDIA-SEQUENCE:50", skip, "#EXTINF:4,", "a.ts");
      assertEquals(0, p.skippedSegments());
      assertEquals(List.of(50L), sequences(p));
    }

    @Test
    void zeroSkippedSegments() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-MEDIA-SEQUENCE:50",
          "#EXT-X-SKIP:SKIPPED-SEGMENTS=0", "#EXTINF:4,", "a.ts");
      assertEquals(0, p.skippedSegments());
      assertEquals(List.of(50L), sequences(p));
    }

    @Test
    void multipleSkipsAccumulate() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-MEDIA-SEQUENCE:50",
          "#EXT-X-SKIP:SKIPPED-SEGMENTS=2", "#EXT-X-SKIP:SKIPPED-SEGMENTS=3", "#EXTINF:4,", "a.ts");
      assertEquals(5, p.skippedSegments());
      assertEquals(List.of(55L), sequences(p));
    }

    @Test
    void misplacedSkipOnlyAdvancesTheSegmentsAfterIt() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-MEDIA-SEQUENCE:50", "#EXTINF:4,", "a.ts",
          "#EXT-X-SKIP:SKIPPED-SEGMENTS=4", "#EXTINF:4,", "b.ts", "#EXTINF:4,", "c.ts");
      assertEquals(List.of(50L, 55L, 56L), sequences(p));
    }

    @Test
    void partParentIsAListIndexEvenAfterASkip() {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-MEDIA-SEQUENCE:50",
          "#EXT-X-SKIP:SKIPPED-SEGMENTS=10", "#EXT-X-PART:DURATION=1.0,URI=\"p60.0.ts\"", "#EXTINF:1.0,", "seg60.ts");
      assertEquals(List.of(0), parents(p));
      assertEquals(60L, p.segments().get(0).sequence());
    }
  }

  @Nested
  class HintsAndReports {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"h 1.ts\" | true",
        "#EXT-X-RENDITION-REPORT:URI=\"r 1.m3u8\",LAST-MSN=1 | true",
        "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"part105.2.ts\" | false",
        "#EXT-X-RENDITION-REPORT:URI=\"../audio/live.m3u8\",LAST-MSN=1 | false",
        "#EXT-X-PRELOAD-HINT:TYPE=PART | false",
        "#EXT-X-RENDITION-REPORT:LAST-MSN=1 | false"})
    void invalidHintAndReportUrisAreRecorded(String tag, boolean invalid) {
      Playlist p = parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXTINF:4,", "a.ts", tag);
      assertEquals(invalid ? List.of(5) : List.of(), p.invalidUriLines());
    }
  }

  @Nested
  class Accessors {

    @Test
    void partTarget() {
      assertEquals(1.0, fixture("llhls/valid-llhls.m3u8").partTarget());
      assertEquals(0.334, parse("#EXTM3U", "#EXT-X-PART-INF:PART-TARGET=0.334").partTarget());
      assertEquals(2.0, parse("#EXTM3U", "#EXT-X-PART-INF:PART-TARGET=2").partTarget());
      assertNull(parse("#EXTM3U", "#EXT-X-TARGETDURATION:4").partTarget());
      assertNull(parse("#EXTM3U", "#EXT-X-PART-INF:PART-TARGET=abc").partTarget());
      assertNull(parse("#EXTM3U", "#EXT-X-PART-INF").partTarget());
      assertEquals(0.5, parse("#EXTM3U", "#EXT-X-PART-INF:PART-TARGET=0.5", "#EXT-X-PART-INF:PART-TARGET=1.0")
          .partTarget(), "the first EXT-X-PART-INF wins");
    }

    @Test
    void isLowLatency() {
      assertTrue(fixture("llhls/valid-llhls.m3u8").isLowLatency());
      assertTrue(fixture("llhls/delta-update.m3u8").isLowLatency(), "EXT-X-PART-INF without parts");
      assertTrue(fixture("llhls/parts-without-info.m3u8").isLowLatency(), "parts without EXT-X-PART-INF");
      assertFalse(parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES",
          "#EXTINF:4,", "a.ts").isLowLatency(), "server control alone is not LL-HLS");
      assertFalse(parse("#EXTM3U", "#EXT-X-TARGETDURATION:4", "#EXTINF:4,", "a.ts").isLowLatency());
    }

    /**
     * {@link Playlist#partTarget()} is documented as "null when absent or malformed", but
     * uses Double.parseDouble, so values that are not an RFC 8216 decimal-floating-point are returned
     * as numbers.
     */
    @ParameterizedTest
    @ValueSource(strings = {"NaN", "-1.0", "Infinity", "1e0", "1.0f", "0x1p0"})
    void malformedPartTargetIsNull(String value) {
      assertNull(parse("#EXTM3U", "#EXT-X-PART-INF:PART-TARGET=" + value).partTarget());
    }
  }
}
