package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.ProbedMedia.TS;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.hlsanalyzer.fetch.Recording;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.ProbedMedia;
import ai.hlsanalyzer.validate.Finding;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Bugs that were fixed in the analyzer in the checks of timestamps and caching. */
@DisabledOnOs(OS.WINDOWS)
class TimestampRegressionTest {

  private static final String END = "#EXT-X-ENDLIST";

  @TempDir
  Path dir;
  private ProbedMedia media;

  @BeforeEach
  void start() throws Exception {
    media = new ProbedMedia(dir);
  }

  /**
   * A live stream that has ended. The last windows of its variants don't start with the same segment: segment 101 starts
   * at 606 s in both. RFC 8216bis §6.2.4 allows that, up to one target duration at the beginning.
   */
  @Test
  void endedLiveStreamsWhoseWindowsDiffer() throws Exception {
    media.segment("a100", TS, 600, 6).segment("a101", TS, 606, 6).segment("b101", TS, 606, 6).segment("b102", TS, 612, 6)
        .playlist("a.m3u8", "#EXT-X-MEDIA-SEQUENCE:100", "#EXTINF:6,", "a100", "#EXTINF:6,", "a101", END)
        .playlist("b.m3u8", "#EXT-X-MEDIA-SEQUENCE:101", "#EXTINF:6,", "b101", "#EXTINF:6,", "b102", END)
        .master("m.m3u8", "a.m3u8", "b.m3u8");
    assertEquals(List.of(), codes(media.findings("m.m3u8", 2)));
  }

  /**
   * The same with the first segment only: b has 2 s less at its beginning, and from 12 s on both are the same. Only with
   * EXT-X-PLAYLIST-TYPE:VOD must the first segments start together (RFC 8216bis §6.2.4).
   */
  @Test
  void aVariantWithLessAtItsBeginning() throws Exception {
    media.segment("a0", TS, 10, 6).segment("a1", TS, 16, 6).segment("b0", TS, 12, 4).segment("b1", TS, 16, 6)
        .playlist("a.m3u8", "#EXTINF:6,", "a0", "#EXTINF:6,", "a1", END).playlist("b.m3u8", "#EXTINF:4,", "b0", "#EXTINF:6,", "b1", END)
        .master("m.m3u8", "a.m3u8", "b.m3u8");
    assertEquals(List.of(), codes(media.findings("m.m3u8", 2)));
  }

  /** Sound and picture are cut 0.8 s apart. Each goes on exactly where it ended, and AV_START_OFFSET allows 1 s. */
  @Test
  void soundThatIsCutEarlier() throws Exception {
    media.segment("0", TS, 10, 6, 10, 5.2).segment("1", TS, 16, 6, 15.2, 6).segment("2", TS, 22, 6, 21.2, 6)
        .playlist("v.m3u8", "#EXTINF:6,", "0", "#EXTINF:6,", "1", "#EXTINF:6,", "2", END);
    assertEquals(List.of(), codes(media.findings("v.m3u8", 3)));
  }

  /** RFC 8216bis §4.4.3.6: such a segment has one frame, here of 0.04 s, and EXTINF is the time until the next one. */
  @Test
  void anIFramePlaylist() throws Exception {
    media.segment("0", TS, 1.48, 0.04).segment("1", TS, 3.48, 0.04).segment("2", TS, 5.48, 0.04)
        .playlist("i.m3u8", "#EXT-X-VERSION:4", "#EXT-X-I-FRAMES-ONLY", "#EXTINF:2,", "0", "#EXTINF:2,", "1", "#EXTINF:2,", "2", END);
    assertEquals(List.of(), codes(media.findings("i.m3u8", 3)));
  }

  /**
   * A still picture: the last frame of each segment stays until the next segment, but MPEG-TS doesn't say how long a frame
   * lasts. The numbers are those of ffprobe for segments that ffmpeg made from such a video. EXTINF is right.
   */
  @Test
  void aPictureThatStandsStill() throws Exception {
    media.segment("0", TS, 1.4, 2.0).segment("1", TS, 5.4, 2.0).segment("2", TS, 9.4, 4.0)
        .playlist("v.m3u8", "#EXTINF:4,", "0", "#EXTINF:4,", "1", "#EXTINF:4,", "2", END);
    assertEquals(List.of(), codes(media.findings("v.m3u8", 3)));
  }

  /** The server ignores Range and sends the whole file each time, which BYTERANGE_IGNORED reports. The media is fine. */
  @Test
  void aServerThatIgnoresRanges() throws Exception {
    media.segment("all", TS, 1.4, 18).playlist("v.m3u8", "#EXT-X-VERSION:4", "#EXTINF:6,", "#EXT-X-BYTERANGE:50@0", "all",
        "#EXTINF:6,", "#EXT-X-BYTERANGE:50@50", "all", "#EXTINF:6,", "#EXT-X-BYTERANGE:50@100", "all", END);
    assertEquals(List.of(), codes(media.findings("v.m3u8", 3)));
  }

  private static final String LIVE = "#EXTM3U\n#EXT-X-VERSION:9\n#EXT-X-TARGETDURATION:4\n"
      + "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3\n#EXT-X-PART-INF:PART-TARGET=1\n#EXT-X-MEDIA-SEQUENCE:100\n"
      + "#EXTINF:4,\n100.ts\n#EXT-X-PART:DURATION=1,URI=\"101.0.ts\"\n#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"101.1.ts\"\n";

  private static List<String> caching(String url, String cacheControl) {
    URI uri = URI.create(url);
    List<Finding> out = new ArrayList<>();
    Analyzer.checkCaching(new Response(uri, uri, 200, new byte[0], null, 1, false, Map.of("cache-control", List.of(cacheControl)),
        null), PlaylistParser.parse(LIVE, uri), out);
    return codes(out);
  }

  /** RFC 8216bis, Appendix B.1: answers to blocking requests should be cached for six target durations. They never change. */
  @Test
  void answersToBlockingRequestsMayBeCached() {
    assertEquals(List.of(), caching("https://example.com/v.m3u8?_HLS_msn=101&_HLS_part=0", "max-age=24"));
  }

  /** The same in a recording that was started while the player was already running. */
  @Test
  void aRecordingThatStartsWithABlockingRequest() throws Exception {
    String url = "https://example.com/v.m3u8";
    Har har = new Har().playlist(url + "?_HLS_msn=101&_HLS_part=0", LIVE.strip().split("\n"));
    ((ArrayNode) har.response().get("headers")).addObject().put("name", "Cache-Control").put("value", "max-age=24");
    Recording r = Recording.read(har.write(dir.resolve("session.har")));
    List<Finding> f = new Analyzer(r, new SegmentChecker(r, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0), null)
        .analyze(URI.create(url)).findings();
    assertEquals(List.of(), codes(f).stream().filter(c -> c.equals("LIVE_PLAYLIST_CACHED")).toList());
  }

  /** RFC 9111 §5.2.2.4: with a field name, no-cache is only about that field, and the playlist is kept for ten minutes. */
  @Test
  void noCacheForOneHeaderOnly() {
    assertEquals(List.of("LIVE_PLAYLIST_CACHED"), caching("https://example.com/v.m3u8", "max-age=600, no-cache=\"set-cookie\""));
  }
}
