package ai.hlsanalyzer.playlist;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Small value types: Variant, Key, MediaSegment, Rendition, Tag. */
class PlaylistModelTest {

  private static Variant variant(String attributes) {
    return new Variant(AttributeList.parse(attributes), 2, "v.m3u8", URI.create("http://example.com/v.m3u8"), 3, false);
  }

  @Test
  void variantParsesNumbersCodecsAndResolution() {
    Variant v = variant("BANDWIDTH=2500000,AVERAGE-BANDWIDTH=2000000,CODECS=\"avc1.64001f, mp4a.40.2,\","
        + "RESOLUTION=1280x720");
    assertEquals(2_500_000L, v.bandwidth());
    assertEquals(2_000_000L, v.averageBandwidth());
    assertEquals(List.of("avc1.64001f", "mp4a.40.2"), v.codecs(), "entries are trimmed and empty ones dropped");
    assertArrayEquals(new int[] {1280, 720}, v.resolution());
    assertEquals("1280x720 " + String.format("%.2f Mbps", 2.5), v.label());
  }

  @Test
  void variantWithoutOptionalAttributes() {
    Variant v = variant("BANDWIDTH=abc");
    assertNull(v.bandwidth());
    assertNull(v.averageBandwidth());
    assertEquals(List.of(), v.codecs());
    assertNull(v.resolution());
    assertEquals("", v.label());
    assertEquals(String.format("%.2f Mbps", 0.5), variant("BANDWIDTH=500000").label());
  }

  @Test
  void keyAccessorsAndEncryption() {
    Key aes = new Key(AttributeList.parse("METHOD=AES-128,URI=\"k.bin\""), 4);
    assertEquals("AES-128", aes.method());
    assertEquals("k.bin", aes.uri());
    assertTrue(segment(aes).encrypted());
    assertTrue(segment(new Key(AttributeList.parse("METHOD=SAMPLE-AES,URI=\"k\""), 1)).encrypted());
    assertFalse(segment(new Key(AttributeList.parse("METHOD=NONE"), 1)).encrypted());
    assertFalse(segment(null).encrypted());
    assertNull(new Key(AttributeList.empty(), 1).method());
  }

  @Test
  void aSegmentWithOneKeyHasItInItsList() {
    Key aes = new Key(AttributeList.parse("METHOD=AES-128,URI=\"k.bin\""), 4);
    assertEquals(List.of(aes), segment(aes).keys());
    assertEquals(List.of(), segment(new Key(AttributeList.parse("METHOD=NONE"), 1)).keys());
    assertEquals(List.of(), segment(null).keys());
  }

  @Test
  void renditionAccessors() {
    Rendition r = new Rendition(AttributeList.parse("TYPE=AUDIO,GROUP-ID=\"g\",NAME=\"n\""), 1, null);
    assertEquals("AUDIO", r.type());
    assertEquals("g", r.groupId());
    assertEquals("n", r.name());
    assertNull(new Rendition(AttributeList.empty(), 1, null).type());
  }

  @Test
  void tagAttributes() {
    Tag t = new Tag("EXT-X-KEY", "METHOD=NONE", 3);
    assertEquals("NONE", t.attributes().getOrNull("METHOD"));
    assertTrue(t.hasValue());
    assertTrue(new Tag("EXT-X-ENDLIST", null, 9).attributes().asMap().isEmpty());
  }

  private static MediaSegment segment(Key key) {
    return new MediaSegment(0, 1, "a.ts", URI.create("http://example.com/a.ts"), 2.0, "2", 1, "", null, false, false,
        key, null, null);
  }
}
