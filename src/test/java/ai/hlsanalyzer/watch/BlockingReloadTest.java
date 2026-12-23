package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.PlaylistParser;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongPredicate;
import org.junit.jupiter.api.Test;

/** Blocking playlist reloads (RFC 8216bis §6.2.5.2) against a simulated Low-Latency server. */
class BlockingReloadTest {

  private static final URI URL = URI.create("https://example.com/live/index.m3u8?token=x");
  private static final int PARTS = 4; // of one second, in segments of four

  /** Time passes when the watcher sleeps or the server holds back an answer. */
  private final AtomicLong clock = new AtomicLong(1_000_000);
  private final List<String> queries = new ArrayList<>();

  /** The playlist {@code parts} parts after the start, with ten segments of history. */
  private static String playlist(long parts, boolean withParts, String extra) {
    long complete = 10 + parts / PARTS;
    StringBuilder p = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:9\n#EXT-X-TARGETDURATION:4\n"
        + "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3\n");
    p.append(withParts ? "#EXT-X-PART-INF:PART-TARGET=1\n" : "").append("#EXT-X-MEDIA-SEQUENCE:").append(complete - 10)
        .append("\n#EXT-X-MAP:URI=\"init.mp4\"\n");
    for (long s = complete - 10; s <= complete; s++) {
      for (int i = 0; withParts && s >= complete - 2 && i < (s == complete ? parts % PARTS : PARTS); i++) {
        p.append("#EXT-X-PART:DURATION=1,URI=\"").append(s).append('.').append(i).append(".m4s\"\n");
      }
      p.append(s == complete ? "" : "#EXTINF:4,\n" + s + ".m4s\n");
    }
    return p.append(extra).toString();
  }

  private LiveWatcher.Result watch(boolean withParts, boolean holds, int status, LongPredicate ended) {
    long start = clock.get();
    return new LiveWatcher((uri, range, max) -> {
      String query = uri.getRawQuery();
      queries.add(query);
      if (query.contains("_HLS_msn=")) {
        if (status != 200) {
          return new Response(uri, uri, status, new byte[0], null, 1, false);
        }
        long msn = Long.parseLong(query.replaceAll(".*_HLS_msn=(\\d+).*", "$1"));
        long part = withParts ? Long.parseLong(query.replaceAll(".*_HLS_part=(\\d+).*", "$1")) : PARTS - 1;
        long ready = start + ((msn - 10) * PARTS + part + 1) * 1000;
        if (holds && clock.get() < ready) {
          clock.set(ready);
        }
      }
      long parts = (clock.get() - start) / 1000;
      return new Response(uri, uri, 200, playlist(parts, withParts, ended.test(parts) ? "#EXT-X-ENDLIST\n" : "")
          .getBytes(StandardCharsets.UTF_8), "application/vnd.apple.mpegurl", 1, false);
    }, null, clock::addAndGet, clock::get).watch(URL, Duration.ofSeconds(21));
  }

  @Test
  void partsAreRequestedOneByOne() {
    LiveWatcher.Result r = watch(true, true, 200, p -> false);
    assertTrue(r.findings().isEmpty(), describe(r.findings()));
    assertEquals(List.of("token=x", "token=x&_HLS_msn=10&_HLS_part=0", "token=x&_HLS_msn=10&_HLS_part=1",
        "token=x&_HLS_msn=10&_HLS_part=2", "token=x&_HLS_msn=10&_HLS_part=3", "token=x&_HLS_msn=11&_HLS_part=0"),
        queries.subList(0, 6));
    assertEquals(5, r.summary().newSegments());
    assertEquals(1.0, r.summary().averageUpdateSeconds(), 0.01);
    assertTrue(r.note().contains("22 reloads (21 blocking)"), r.note());
  }

  @Test
  void withoutPartsTheNextSegmentIsRequested() {
    LiveWatcher.Result r = watch(false, true, 200, p -> false);
    assertTrue(r.findings().isEmpty(), describe(r.findings()));
    assertEquals(List.of("token=x", "token=x&_HLS_msn=10", "token=x&_HLS_msn=11"), queries.subList(0, 3));
  }

  @Test
  void aServerThatAnswersTooEarlyIsReportedOnceAndThenPolled() {
    LiveWatcher.Result r = watch(true, false, 200, p -> false);
    assertTrue(single(r.findings(), "BLOCKING_RELOAD_IGNORED").message().contains("media sequence 10, part 0"));
    assertEquals(1, r.findings().size(), describe(r.findings()));
    assertEquals(1, queries.stream().filter(q -> q.contains("_HLS_")).count(), queries.toString());
  }

  @Test
  void aServerThatRefusesIsReportedOnceAndThenPolled() {
    LiveWatcher.Result r = watch(true, true, 400, p -> false);
    assertTrue(single(r.findings(), "BLOCKING_RELOAD_FAILED").message().contains("HTTP 400"));
    assertEquals(1, queries.stream().filter(q -> q.contains("_HLS_")).count(), queries.toString());
    assertTrue(r.summary().newSegments() > 0, "goes on at intervals");
  }

  /** "A Server MUST ignore _HLS_msn and _HLS_part if the Playlist contains an EXT-X-ENDLIST tag." */
  @Test
  void theEndOfTheStreamIsNoEarlyAnswer() {
    assertEquals(List.of("STREAM_ENDED"), codes(watch(true, true, 200, p -> p >= 6).findings()));
  }

  @Test
  void aTimeoutSaysNothingAboutTheServer() {
    LiveWatcher.Result r = new LiveWatcher((uri, range, max) -> {
      if (uri.getRawQuery().contains("_HLS_")) {
        throw new FetchException(uri, "timed out after 15s", null, null);
      }
      return new Response(uri, uri, 200, playlist(0, true, "").getBytes(StandardCharsets.UTF_8), null, 1, false);
    }, null, clock::addAndGet, clock::get).watch(URL, Duration.ofSeconds(8));
    assertEquals(List.of("PLAYLIST_RELOAD_FAILED"), codes(r.findings()));
  }

  @Test
  void whatCountsAsHavingThePart() {
    LiveTrack.Next next = new LiveTrack.Next(11, 1);
    for (int parts = 0; parts < 12; parts++) { // segment 11, part 1 is the sixth part
      assertEquals(parts >= 6, next.isIn(PlaylistParser.parse(playlist(parts, true, ""), URL)), parts + " parts");
    }
  }
}
