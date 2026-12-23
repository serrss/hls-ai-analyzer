package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.watch.LiveWatcherTest.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** Whether the next key is the one that EXT-X-PRELOAD-HINT announced. */
class KeyHintsTest {

  private static final String URL = "http://example.com/live/index.m3u8";
  private static final String K1 = "METHOD=AES-128,URI=\"k1\"";
  private static final String K2 = "METHOD=AES-128,URI=\"k2\"";

  /** Segments of 4 seconds, with their keys. */
  private static String playlist(String... parts) {
    return "#EXTM3U\n#EXT-X-VERSION:10\n#EXT-X-TARGETDURATION:4\n" + String.join("", parts);
  }

  private static String from(long sequence) {
    return "#EXT-X-MEDIA-SEQUENCE:" + sequence + "\n";
  }

  private static String key(String attributes) {
    return "#EXT-X-KEY:" + attributes + "\n";
  }

  private static String segments(long first, long last) {
    return LongStream.rangeClosed(first, last).mapToObj(s -> "#EXTINF:4.0,\nseg" + s + ".ts\n").collect(Collectors.joining());
  }

  private static String hint(String attributes) {
    return "#EXT-X-PRELOAD-HINT:TYPE=KEY," + attributes + "\n";
  }

  /** What is found when these playlists are loaded one after the other. */
  private static List<Finding> load(String... playlists) {
    LiveTrack track = new LiveTrack(URL, 0);
    for (int i = 0; i < playlists.length; i++) {
      track.load(parse(playlists[i]), i * 4000L);
    }
    return track.findings();
  }

  private static void assertWrong(String part, String... playlists) {
    List<Finding> f = load(playlists);
    assertEquals(List.of("KEY_HINT_WRONG"), codes(f), f.toString());
    assertTrue(f.get(0).message().contains(part), f.get(0).message());
    assertTrue(CheckCatalog.get().find("KEY_HINT_WRONG").isPresent());
  }

  @Test
  void aNormalRotation() {
    assertEquals(List.of(), load(
        playlist(from(1), key(K1), segments(1, 3)),
        playlist(from(2), key(K1), segments(2, 4), hint(K2)),
        playlist(from(3), key(K1), segments(3, 5), hint(K2)),
        playlist(from(4), key(K1), segments(4, 5), key(K2), segments(6, 6)),
        playlist(from(5), key(K1), segments(5, 5), key(K2), segments(6, 7), hint(K1.replace("k1", "k3"))),
        playlist(from(6), key(K2), segments(6, 7), key(K1.replace("k1", "k3")), segments(8, 8))));
  }

  @Test
  void anotherKey() {
    assertWrong("another key than the one that came (k2, then k9)", playlist(from(1), key(K1), segments(1, 3), hint(K2)),
        playlist(from(2), key(K1), segments(2, 3), key(K1.replace("k1", "k9")), segments(4, 4)));
  }

  @Test
  void anotherMethod() {
    assertWrong("a key with METHOD=AES-128, and it came with METHOD=SAMPLE-AES", playlist(from(1), key(K1), segments(1, 3), hint(K2)),
        playlist(from(2), key(K1), segments(2, 3), key(K2.replace("AES-128", "SAMPLE-AES")), segments(4, 4)));
  }

  @Test
  void itIsToldOnce() {
    String[] playlists = new String[6];
    for (int i = 0; i < playlists.length; i++) {
      playlists[i] = playlist(from(i + 1), key(K1.replace("k1", "k" + i)), segments(i + 1, i + 1), hint(K2.replace("k2", "other" + i)));
    }
    assertWrong("other0, then k1", playlists);
  }

  @Test
  void whatIsNoNewKey() {
    String before = playlist(from(1), key(K1), segments(1, 3), hint(K2));
    assertEquals(List.of(), load(before, playlist(from(2), key(K1), segments(2, 3), key(K1 + ",IV=0x00000000000000000000000000000001"), segments(4, 4))), "only a new IV");
    assertEquals(List.of(), load(before, playlist(from(2), key(K1), segments(2, 3), key("METHOD=NONE"), segments(4, 4))), "an ad that isn't encrypted");
    assertEquals(List.of(), load(before, playlist(from(4), key(K1), segments(4, 6))), "the same key for all");
    assertEquals(List.of(), load(playlist(from(1), segments(1, 3)), playlist(from(2), segments(2, 3), key(K2), segments(4, 4))), "no hint");
  }

  /** After a long pause, the announced key may have come and gone. */
  @Test
  void whatNobodySaw() {
    assertEquals(List.of(), load(playlist(from(1), key(K1), segments(1, 3), hint(K2)), playlist(from(9), key(K1.replace("k1", "k9")), segments(9, 11))));
  }

  @Test
  void eachDrmSystem() {
    String a = ",KEYFORMAT=\"com.apple.streamingkeydelivery\"";
    String b = ",KEYFORMAT=\"com.microsoft.playready\"";
    String k1 = "METHOD=SAMPLE-AES,URI=\"k1\"";
    String k2 = "METHOD=SAMPLE-AES,URI=\"k2\"";
    String before = playlist(from(1), key(k1 + a), key(k1 + b), segments(1, 3), hint(k2 + b));
    assertEquals(List.of(), load(before, playlist(from(2), key(k1 + a), key(k1 + b), segments(2, 3), key(k2.replace("k2", "k7") + a), key(k2 + b), segments(4, 4))),
        "only the key of the other system was announced");
    assertWrong("k2, then k7", before, playlist(from(2), key(k1 + a), key(k1 + b), segments(2, 3), key(k2 + a), key(k2.replace("k2", "k7") + b), segments(4, 4)));
  }

  @Test
  void theSameAddressWrittenInAnotherWay() {
    String before = playlist(from(1), key(K1), segments(1, 3), hint(K2.replace("k2", "http://example.com/live/k2")));
    assertEquals(List.of(), load(before, playlist(from(2), key(K1), segments(2, 3), key(K2), segments(4, 4))));
    before = playlist(from(1), key(K1), segments(1, 3), hint(K2.replace("k2", "k2?token=" + "made" + "-up-1")));
    assertEquals(List.of(), load(before, playlist(from(2), key(K1), segments(2, 3), key(K2.replace("k2", "k2?token=" + "made" + "-up-2")), segments(4, 4))), "signed again");
  }

  /** In low latency, the new key is there with the first part of its segment. */
  @Test
  void aKeyInFrontOfParts() {
    String info = "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0\n#EXT-X-PART-INF:PART-TARGET=1.0\n";
    String part = "#EXT-X-PART:DURATION=1.0,URI=\"p4.0.ts\"\n";
    String next = "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"p4.";
    String before = playlist(info, from(1), key(K1), segments(1, 3), next + "0.ts\"\n", hint(K2));
    String right = playlist(info, from(1), key(K1), segments(1, 3), key(K2), part, next + "1.ts\"\n");
    assertEquals(List.of(), load(before, right, playlist(info, from(1), key(K1), segments(1, 3), key(K2), part, part.replace("p4.0", "p4.1"), next + "2.ts\"\n")));
    assertWrong("k2, then k9", before, right.replace("k2", "k9"));
  }
}
