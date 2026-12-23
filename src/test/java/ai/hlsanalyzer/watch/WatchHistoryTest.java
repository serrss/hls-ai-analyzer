package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.watch.LiveWatcherTest.window;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.testutil.Timeline;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** What the report tells about the course of a watch: beginnings and ends, in order, with their times. */
@Timeout(20)
class WatchHistoryTest {

  private static final String BASE = "https://example.com/live/";
  private static final URI URL = URI.create(BASE + "a.m3u8");
  private static final String END = "#EXT-X-ENDLIST\n";

  private final AtomicLong clock = new AtomicLong();
  private final List<String> progress = Collections.synchronizedList(new ArrayList<>());

  /** A new segment every six seconds, up to the moment {@code now}. */
  private static String live(long now) {
    return window(100 + now / 6000, 6, 6, 6.0);
  }

  private static Response answer(URI uri, Object what) throws FetchException {
    if (what instanceof FetchException e) {
      throw e;
    }
    return new Response(uri, uri, what instanceof Integer s ? s : 200, what instanceof String s ? s.getBytes(StandardCharsets.UTF_8)
        : new byte[0], "application/vnd.apple.mpegurl", 1, false);
  }

  private LiveWatcher.Result watch(int seconds, LongFunction<Object> server) {
    return new LiveWatcher((uri, range, max) -> answer(uri, server.apply(clock.get())), progress::add, clock::addAndGet, clock::get)
        .watch(URL, Duration.ofSeconds(seconds));
  }

  /** "second code", with a plus before what is over. */
  private static List<String> brief(List<WatchEvent> events) {
    return events.stream().map(e -> e.time().getEpochSecond() + " " + (e.over() ? "+" : "") + e.code()).toList();
  }

  @Test
  void aHealthyStreamHasNoHistory() {
    assertEquals(List.of(), watch(60, WatchHistoryTest::live).events());
  }

  @Test
  void eachStallHasABeginningAndAnEnd() {
    // Nothing new from 30 to 60, and from 90 to 120.
    LiveWatcher.Result r = watch(150, now -> live(now < 30_000 ? now : now < 60_000 ? 24_000 : now < 90_000 ? now : now < 120_000 ? 84_000 : now));
    assertEquals(List.of("45 STREAM_STALLED", "60 +STREAM_STALLED", "105 STREAM_STALLED", "120 +STREAM_STALLED"), brief(r.events()));
    assertEquals(List.of("STREAM_STALLED"), codes(r.findings()), "one finding, however often it happens");
    WatchEvent end = r.events().get(1);
    assertEquals("New segments again after 36s.", end.message());
    assertEquals(36.0, end.seconds());
    assertTrue(r.events().get(2).message().endsWith("again."), r.events().get(2).message());
    assertEquals(21.0, r.events().get(0).seconds());
    assertEquals(URL.toString(), end.uri());
    assertEquals("the stream", end.playlist());
  }

  @Test
  void aStallThatEndsWithTheStream() {
    LiveWatcher.Result r = watch(60, now -> now < 30_000 ? live(0) : live(0) + END);
    assertEquals(List.of("21 STREAM_STALLED", "30 STREAM_ENDED", "30 +STREAM_STALLED"), brief(r.events()));
    assertEquals("The stream ended after 30s without a new segment.", r.events().get(2).message());
  }

  @Test
  void aStallThatGoesOnHasNoEnd() {
    assertEquals(List.of("21 STREAM_STALLED"), brief(watch(60, now -> live(0)).events()));
  }

  @Test
  void failedReloadsAndRecovery() {
    LiveWatcher.Result r = watch(40, now -> now >= 12_000 && now < 18_000 ? (Object) 502
        : now >= 24_000 && now < 30_000 ? new FetchException(URL, "timed out", null, null) : live(now));
    assertEquals(List.of("12 PLAYLIST_RELOAD_FAILED", "18 +PLAYLIST_RELOAD_FAILED", "24 PLAYLIST_RELOAD_FAILED", "30 +PLAYLIST_RELOAD_FAILED"),
        brief(r.events()));
    assertEquals("The playlist couldn't be loaded: HTTP 502.", r.events().get(0).message());
    assertEquals("The playlist loads again after 6s.", r.events().get(1).message());
    assertEquals(6.0, r.events().get(1).seconds());
    assertEquals("The playlist couldn't be loaded: timed out.", r.events().get(2).message());
    assertTrue(r.findings().get(0).message().startsWith("4 of "), r.findings().toString());
  }

  @Test
  void onlyTheFirstEventsAreKept() {
    List<WatchEvent> all = new ArrayList<>();
    AnalysisReport[] report = new AnalysisReport[1];
    int[] load = {0};
    report[0] = new LiveWatcher((uri, range, max) -> answer(uri, load[0]++ % 2 == 0 ? (Object) live(clock.get()) : 500),
        s -> { }, clock::addAndGet, clock::get).watch(report("a"), Duration.ofSeconds(1500));
    all.addAll(report[0].watch().events());
    assertEquals(LiveWatcher.MAX_EVENTS, all.size());
    assertEquals(all.stream().sorted(Comparator.comparing(WatchEvent::time)).toList(), all);
    int failed = report[0].watch().failedReloads();
    assertTrue(failed > 100, failed + " failed");
    String note = report[0].notes().stream().filter(n -> n.contains("--events FILE")).findFirst().orElseThrow();
    long more = Long.parseLong(note.replaceAll(".*, and (\\d+) more.*", "$1"));
    assertTrue(more == 2L * failed - 200 || more == 2L * failed - 201, note + " after " + failed + " failures");
  }

  @Test
  void anInterruptedWatchKeepsItsHistory() {
    LiveWatcher.Result r;
    try {
      r = new LiveWatcher((uri, range, max) -> answer(uri, clock.get() < 20_000 ? live(0) : live(6_000)), null, ms -> {
        if (clock.addAndGet(ms) >= 30_000) {
          throw new InterruptedException();
        }
      }, clock::get).watch(URL, Duration.ofSeconds(600));
    } finally {
      assertTrue(Thread.interrupted());
    }
    assertEquals(List.of(), r.events());
    clock.set(0);
    try {
      r = new LiveWatcher((uri, range, max) -> answer(uri, live(0)), null, ms -> {
        if (clock.addAndGet(ms) >= 30_000) {
          throw new InterruptedException();
        }
      }, clock::get).watch(URL, Duration.ofSeconds(600));
    } finally {
      assertTrue(Thread.interrupted());
    }
    assertEquals(List.of("21 STREAM_STALLED"), brief(r.events()));
  }

  // ---------------------------------------------------------------- several playlists

  private static AnalysisReport report(String... names) {
    return Reports.report(List.of(), Arrays.stream(names).map(n -> new PlaylistReport("variant", BASE + n + ".m3u8", n, "media", 3, 6L, 6,
        36.0, true, null, null, null, null, null)).toList(), null, List.of());
  }

  private AnalysisReport watch(int seconds, Map<String, LongFunction<Object>> server, String... names) {
    Timeline time = new Timeline(names.length, seconds * 1000L);
    return new LiveWatcher((uri, range, max) -> {
      Object what = server.getOrDefault(uri.toString().replaceAll(".*/|\\.m3u8", ""), WatchHistoryTest::live).apply(time.now());
      if (what instanceof String s && s.endsWith(END)) {
        time.leave();
      }
      return answer(uri, what);
    }, progress::add, time::sleep, time::now).watch(report(names), Duration.ofSeconds(seconds));
  }

  @Test
  void theEventsOfAllPlaylistsInTheOrderOfTheirTimes() {
    Map<String, LongFunction<Object>> server = new HashMap<>();
    server.put("a", now -> now >= 18_000 && now < 24_000 ? (Object) 500 : live(now));
    server.put("b", now -> now >= 6_000 && now < 12_000 ? (Object) 404 : live(now));
    AnalysisReport r = watch(40, server, "a", "b", "c");
    assertEquals(List.of("6 b", "12 b", "18 a", "24 a"), r.watch().events().stream().map(e -> e.time().getEpochSecond() + " " + e.playlist()).toList());
    assertTrue(r.watch().others().stream().allMatch(o -> o.events() == null), "all are in one list");
    assertEquals(4, progress.stream().filter(s -> s.contains("PLAYLIST_RELOAD_FAILED")).count(), progress.toString());
  }

  @Test
  void oneEndOfTheStreamIsEnough() {
    LongFunction<Object> ends = now -> now < 18_000 ? live(now) : live(now) + END;
    AnalysisReport r = watch(40, Map.of("a", ends, "b", ends), "a", "b");
    assertEquals(List.of("18 STREAM_ENDED"), brief(r.watch().events()));
  }

  @Test
  void noHistoryInAReportWithoutEvents() {
    AnalysisReport r = watch(20, Map.of(), "a", "b");
    assertNull(r.watch().events());
    assertFalse(r.notes().stream().anyMatch(n -> n.contains("history")), r.notes().toString());
  }
}
