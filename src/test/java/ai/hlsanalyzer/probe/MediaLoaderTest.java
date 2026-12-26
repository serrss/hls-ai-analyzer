package ai.hlsanalyzer.probe;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.MapFetcher;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Segments as a player gets them, decrypted, and why there is nothing when there is nothing. */
class MediaLoaderTest {

  private static final String BASE = "https://example.com/v/";
  private static final byte[] KEY = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] TEXT = "what is in the segment, of any length".getBytes(StandardCharsets.UTF_8);

  private final MapFetcher net = new MapFetcher();
  private final MediaLoader loader = new MediaLoader(net, 1000);

  /** @param lines between the header and {@code #EXT-X-ENDLIST} */
  private static Playlist playlist(String... lines) {
    return PlaylistParser.parse("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n" + String.join("\n", lines) + "\n#EXT-X-ENDLIST\n", URI.create(BASE
        + "a.m3u8"));
  }

  private byte[] first(String... lines) throws MediaLoader.NotReadable {
    Playlist p = playlist(lines);
    return loader.segment(p, p.segments().get(0));
  }

  private static String why(MediaLoader loader, Playlist p) {
    return assertThrows(MediaLoader.NotReadable.class, () -> loader.segment(p, p.segments().get(0))).getMessage();
  }

  private String why(String... lines) {
    return why(loader, playlist(lines));
  }

  private byte[] section(String... lines) throws MediaLoader.NotReadable {
    return loader.section(playlist(lines).segments().get(0));
  }

  private static byte[] encrypted(byte[] text, byte[] iv) throws Exception {
    Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
    c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"), new IvParameterSpec(iv));
    return c.doFinal(text);
  }

  /** What stands for a segment number when the key has no IV. */
  private static byte[] number(int n) {
    byte[] iv = new byte[16];
    iv[15] = (byte) n;
    iv[14] = (byte) (n >> 8);
    return iv;
  }

  // ---------------------------------------------------------------- segments

  @Nested
  class Segments {

    @Test
    void aWholeFile() throws Exception {
      net.ok(BASE + "1.ts", TEXT, "video/mp2t");
      assertArrayEquals(TEXT, first("#EXTINF:6,", "1.ts"));
      assertArrayEquals(TEXT, first("#EXT-X-KEY:METHOD=NONE", "#EXTINF:6,", "1.ts"));
    }

    @Test
    void aPartOfAFile() throws Exception {
      net.respond(BASE + "all.ts", c -> new Response(c.uri(), c.uri(), 206, Arrays.copyOfRange(TEXT, 5, 9), "video/mp2t", 1, false));
      assertEquals("is i", new String(first("#EXT-X-BYTERANGE:4@5", "#EXTINF:6,", "all.ts"), StandardCharsets.UTF_8));
      assertEquals("bytes=5-8", net.calls().get(0).range());
    }

    /** Servers may ignore the request for a part. */
    @ParameterizedTest
    @CsvSource({"4@5,is i", "4@0,what", "20@30,' length'", "4@500,''"})
    void theServerSendsTheWholeFile(String range, String expected) throws Exception {
      net.ok(BASE + "all.ts", TEXT, "video/mp2t");
      assertEquals(expected, new String(first("#EXT-X-BYTERANGE:" + range, "#EXTINF:6,", "all.ts"), StandardCharsets.UTF_8));
    }

    @Test
    void whatIsMissing() {
      net.fail(BASE + "slow.ts", "timed out");
      net.status(BASE + "403.ts", 403);
      assertEquals("a file returned HTTP 404", why("#EXTINF:6,", "none.ts"));
      assertEquals("a file returned HTTP 403", why("#EXTINF:6,", "403.ts"));
      assertEquals("a file could not be loaded (timed out)", why("#EXTINF:6,", "slow.ts"));
      assertEquals("a segment is missing", why("#EXT-X-GAP", "#EXTINF:6,", "1.ts"));
      assertEquals("a segment is missing", why("#EXTINF:6,", "http://[1.ts"));
      assertEquals(0, net.callsTo(BASE + "1.ts"), "nobody asks for a gap");
    }

    @Test
    void aFileThatIsTooLarge() {
      long max = 3L * 1024 * 1024;
      net.respond(BASE + "1.ts", c -> new Response(c.uri(), c.uri(), 200, new byte[10], "video/mp2t", 1, c.maxBytes() == max));
      assertEquals("a file is larger than 3 MB", why(new MediaLoader(net, max), playlist("#EXTINF:6,", "1.ts")));
    }
  }

  // ---------------------------------------------------------------- AES-128

  @Nested
  class Encryption {

    private static final String AES = "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"";

    @Test
    void theNumberOfTheSegmentIsTheVector() throws Exception {
      net.ok(BASE + "k.bin", KEY, null).ok(BASE + "1.ts", encrypted(TEXT, number(700)), "video/mp2t").ok(BASE + "2.ts", encrypted(TEXT, number(701)), "video/mp2t");
      Playlist p = playlist("#EXT-X-MEDIA-SEQUENCE:700", AES, "#EXTINF:6,", "1.ts", "#EXTINF:6,", "2.ts");
      for (MediaSegment s : p.segments()) {
        assertArrayEquals(TEXT, loader.segment(p, s));
      }
      assertEquals(1, net.callsTo(BASE + "k.bin"), "the key is loaded once");
    }

    @ParameterizedTest
    @ValueSource(strings = {"IV=0x000102030405060708090A0B0C0D0E0F", "IV=0X000102030405060708090a0b0c0d0e0f,KEYFORMAT=\"identity\"",
        "IV=0x000102030405060708090A0B0C0D0E0F,KEYFORMAT=\"identity\",KEYFORMATVERSIONS=\"1\""})
    void theVectorIsInThePlaylist(String attributes) throws Exception {
      byte[] iv = new byte[16];
      for (int i = 0; i < 16; i++) {
        iv[i] = (byte) i;
      }
      net.ok(BASE + "k.bin", KEY, null).ok(BASE + "1.ts", encrypted(TEXT, iv), "video/mp2t");
      assertArrayEquals(TEXT, first(AES + "," + attributes, "#EXTINF:6,", "1.ts"));
    }

    /** Each segment has the key that comes before it. */
    @Test
    void theKeyChanges() throws Exception {
      net.ok(BASE + "k.bin", KEY, null).ok(BASE + "1.ts", TEXT, "video/mp2t").ok(BASE + "2.ts", encrypted(TEXT, number(1)), "video/mp2t").ok(BASE + "3.ts", TEXT,
          "video/mp2t");
      Playlist p = playlist("#EXTINF:6,", "1.ts", AES, "#EXTINF:6,", "2.ts", "#EXT-X-KEY:METHOD=NONE", "#EXTINF:6,", "3.ts");
      for (MediaSegment s : p.segments()) {
        assertArrayEquals(TEXT, loader.segment(p, s), s.uri());
      }
    }

    @Test
    void aKeyThatDoesNotFit() throws Exception {
      net.ok(BASE + "1.ts", encrypted(TEXT, number(0)), "video/mp2t");
      for (String key : List.of("fedcba9876543210", "0123456789abcde", "", "a page that says that the session is over")) {
        net.ok(BASE + "k.bin", key.getBytes(StandardCharsets.US_ASCII), "text/html");
        assertEquals("it can't be decrypted with its key", why(new MediaLoader(net, 1000), playlist(AES, "#EXTINF:6,", "1.ts")), key);
      }
      net.ok(BASE + "k.bin", KEY, null).ok(BASE + "1.ts", TEXT, "video/mp2t");
      assertEquals("it can't be decrypted with its key", why(AES, "#EXTINF:6,", "1.ts"), "it isn't encrypted at all");
      assertEquals("it can't be decrypted with its key", why(AES + ",IV=0xthis-is-not-hexadecimal-digits!", "#EXTINF:6,", "1.ts"));
    }

    @Test
    void aKeyThatIsNotThere() throws Exception {
      net.ok(BASE + "1.ts", encrypted(TEXT, number(0)), "video/mp2t").status(BASE + "k.bin", 401);
      assertEquals("a file returned HTTP 401", why(AES, "#EXTINF:6,", "1.ts"));
      assertEquals("its key has no valid address", why("#EXT-X-KEY:METHOD=AES-128", "#EXTINF:6,", "1.ts"));
      assertEquals("its key has no valid address", why("#EXT-X-KEY:METHOD=AES-128,URI=\"http://[\"", "#EXTINF:6,", "1.ts"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"METHOD=SAMPLE-AES,URI=\"skd://1\",KEYFORMAT=\"com.apple.streamingkeydelivery\"", "METHOD=SAMPLE-AES,URI=\"k.bin\"",
        "METHOD=SAMPLE-AES-CTR,URI=\"k.bin\"", "METHOD=AES-128,URI=\"k.bin\",KEYFORMAT=\"com.example.drm\""})
    void whatOnlyADrmSystemCanDecrypt(String key) {
      net.ok(BASE + "1.ts", TEXT, "video/mp2t").ok(BASE + "k.bin", KEY, null);
      assertEquals("it is protected, and only a player with a license can decrypt it", why("#EXT-X-KEY:" + key, "#EXTINF:6,", "1.ts"));
      assertEquals(List.of(), net.calls(), "it is known before anything is loaded");
    }

    @Test
    void whatIsNotSupported() {
      assertEquals("it is encrypted in a way that isn't supported here (AES-256)", why("#EXT-X-KEY:METHOD=AES-256,URI=\"k.bin\"", "#EXTINF:6,", "1.ts"));
      assertEquals("it is encrypted in a way that isn't supported here (AES-128 with EXT-X-BYTERANGE)", why(AES, "#EXT-X-BYTERANGE:16@0", "#EXTINF:6,", "1.ts"));
    }
  }

  // ---------------------------------------------------------------- initialization sections

  @Nested
  class Sections {

    @Test
    void oneForManySegments() throws Exception {
      net.ok(BASE + "init.mp4", TEXT, "video/mp4");
      Playlist p = playlist("#EXT-X-MAP:URI=\"init.mp4\"", "#EXTINF:6,", "1.m4s", "#EXTINF:6,", "2.m4s");
      for (MediaSegment s : p.segments()) {
        assertArrayEquals(TEXT, loader.section(s));
      }
      assertEquals(1, net.callsTo(BASE + "init.mp4"));
      assertEquals(MediaLoader.sectionOf(p.segments().get(0)), MediaLoader.sectionOf(p.segments().get(1)));
    }

    @Test
    void aSegmentWithoutOne() throws Exception {
      assertEquals(0, section("#EXTINF:6,", "1.ts").length);
      assertEquals(0, section("#EXT-X-MAP:URI=\"http://[\"", "#EXTINF:6,", "1.m4s").length);
      assertEquals("", MediaLoader.sectionOf(playlist("#EXTINF:6,", "1.ts").segments().get(0)));
      assertEquals(List.of(), net.calls());
    }

    /** Two parts of one file aren't the same section. */
    @Test
    void sectionsInOneFile() throws Exception {
      net.ok(BASE + "all.mp4", TEXT, "video/mp4");
      Playlist p = playlist("#EXT-X-MAP:URI=\"all.mp4\",BYTERANGE=\"4@0\"", "#EXTINF:6,", "1.m4s", "#EXT-X-MAP:URI=\"all.mp4\",BYTERANGE=\"4@5\"", "#EXTINF:6,",
          "2.m4s");
      assertEquals("what", new String(loader.section(p.segments().get(0)), StandardCharsets.UTF_8));
      assertEquals("is i", new String(loader.section(p.segments().get(1)), StandardCharsets.UTF_8));
      assertNotEquals(MediaLoader.sectionOf(p.segments().get(0)), MediaLoader.sectionOf(p.segments().get(1)));
    }

    /** Then the whole file would have to be decrypted, and not only the samples. */
    @Test
    void anEncryptedSection() throws Exception {
      net.ok(BASE + "init.mp4", TEXT, "video/mp4");
      String map = "#EXT-X-MAP:URI=\"init.mp4\"";
      String key = "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\",IV=0x000102030405060708090A0B0C0D0E0F";
      MediaLoader.NotReadable e = assertThrows(MediaLoader.NotReadable.class, () -> section(key, map, "#EXTINF:6,", "1.m4s"));
      assertEquals("its initialization section is encrypted", e.getMessage());
      assertArrayEquals(TEXT, section(map, "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"", "#EXTINF:6,", "1.m4s"), "a key behind it is only for the segments");
      assertArrayEquals(TEXT, section("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://1\"", map, "#EXTINF:6,", "1.m4s"), "SAMPLE-AES leaves it as it is");
    }

    @Test
    void aSectionThatIsMissing() {
      assertEquals("a file returned HTTP 404", assertThrows(MediaLoader.NotReadable.class, () -> section("#EXT-X-MAP:URI=\"init.mp4\"", "#EXTINF:6,", "1.m4s"))
          .getMessage());
    }
  }
}
