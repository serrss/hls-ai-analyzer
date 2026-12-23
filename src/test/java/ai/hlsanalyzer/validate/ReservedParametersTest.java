package ai.hlsanalyzer.validate;

import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fixtures.withCode;
import static ai.hlsanalyzer.validate.PlaylistValidatorTest.master;
import static ai.hlsanalyzer.validate.PlaylistValidatorTest.media;
import static ai.hlsanalyzer.validate.PlaylistValidatorTest.validate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Query parameters that begin with _HLS_ in the addresses of a playlist. */
class ReservedParametersTest {

  private static final String CODE = "RESERVED_QUERY_PARAMETER";

  private static void none(String... playlist) {
    List<Finding> f = validate(playlist);
    assertEquals(List.of(), withCode(f, CODE), () -> describe(f));
  }

  private static Finding one(int line, String... playlist) {
    Finding f = single(validate(playlist), CODE);
    assertEquals(Severity.WARNING, f.severity());
    assertEquals(line, f.line(), f.message());
    assertEquals("RFC 8216bis, Delivery Directives Interface", f.reference());
    return f;
  }

  @ParameterizedTest
  @ValueSource(strings = {"a.ts?_HLS_session=1", "a.ts?t=1&_HLS_session=1", "https://example.com/a.ts?_HLS_session", "a.ts?_HLS_msn=1&_HLS_session=1",
      "a.ts?_HLS_session=1#t"})
  void aSegment(String uri) {
    assertTrue(one(5, media("#EXTINF:6,", uri)).message().contains("parameter _HLS_session."));
  }

  /** The names are case-sensitive. */
  @Test
  void almostADefinedName() {
    assertTrue(one(5, media("#EXTINF:6,", "a.ts?_HLS_MSN=1")).message().contains("_HLS_MSN"));
    assertTrue(one(5, media("#EXTINF:6,", "a.ts?_HLS_msn2=1")).message().contains("_HLS_msn2"));
  }

  @Test
  void attributes() {
    one(4, media("#EXT-X-MAP:URI=\"init.mp4?_HLS_x=1\"", "#EXTINF:6,", "a.m4s"));
    one(4, media("#EXT-X-KEY:METHOD=AES-128,URI=\"key?_HLS_x=1\"", "#EXTINF:6,", "a.ts"));
    one(5, media("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z", "#EXT-X-DATERANGE:ID=\"a\",CLASS=\"com.apple.hls.interstitial\","
        + "START-DATE=\"2026-01-01T00:00:00Z\",DURATION=6,X-ASSET-URI=\"https://example.com/ad.m3u8?_HLS_x=1\"", "#EXTINF:6,", "a.ts"));
    one(3, master("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"A\",URI=\"a.m3u8?_HLS_x=1\"",
        PlaylistValidatorTest.VARIANT + ",AUDIO=\"a\"", "v.m3u8"));
  }

  /** The line is that of its EXT-X-STREAM-INF. */
  @Test
  void aVariant() {
    one(3, master(PlaylistValidatorTest.VARIANT, "v.m3u8?_HLS_x=1"));
  }

  @Test
  void oneFindingForAll() {
    String[] body = IntStream.range(0, 200).boxed().flatMap(n -> java.util.stream.Stream.of("#EXTINF:6,", "a.ts?_HLS_x" + n + "=1&_HLS_"
        + "y".repeat(500) + n + "=2")).toArray(String[]::new);
    Finding f = one(5, media(body));
    assertTrue(f.message().contains("parameters _HLS_x0, "), f.message());
    assertTrue(f.message().length() < 500, f.message());
  }

  @ParameterizedTest
  @ValueSource(strings = {"_HLS_msn=1", "_HLS_msn=1&_HLS_part=2", "_HLS_skip=YES", "_HLS_skip=v2", "_HLS_pathway=a", "_HLS_throughput=1", "_HLS_interstitial_id=a",
      "_HLS_primary_id=a", "_HLS_start_offset=1.5", "a_HLS_x=1", "x=_HLS_y", "_hls_x=1", "HLS_x=1", "_HLS=1"})
  void whatIsFine(String query) {
    none(media("#EXTINF:6,", "a.ts?" + query));
    none(master(PlaylistValidatorTest.VARIANT, "v.m3u8?" + query));
  }

  /** An ampersand is allowed in a path, and a question mark in a query or a fragment. */
  @ParameterizedTest
  @ValueSource(strings = {"_HLS_x/a.ts", "https://example.com/_HLS_x/a.ts?t=1", "live&_HLS_x=1/a.ts", "a.ts#?_HLS_x=1", "a.ts?t=1#&_HLS_x=1",
      "a.ts?from=/b.ts?_HLS_x=1"})
  void notAParameter(String uri) {
    none(media("#EXTINF:6,", uri));
  }

  @Test
  void textThatIsNoAddress() {
    none(media("#EXTINF:6,What is this?_HLS_x", "a.ts", "# see a.ts?_HLS_x=1"));
  }
}
