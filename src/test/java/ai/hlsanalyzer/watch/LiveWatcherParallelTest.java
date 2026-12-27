package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fixtures.withCode;
import static ai.hlsanalyzer.watch.LiveWatcherTest.window;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.AnalysisReport.WatchSummary;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.report.ReportRenderer;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.testutil.Timeline;
import ai.hlsanalyzer.validate.Finding;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** All live playlists of a stream at the same time. The threads are real, their clock isn't. */
@Timeout(20)
class LiveWatcherParallelTest {

  private static final String BASE = "https://example.com/live/";
  private static final String END = "#EXT-X-ENDLIST\n";
  private static final PlaylistReport LOW = media("variant", "360p");
  private static final PlaylistReport HIGH = media("variant", "720p");
  private static final PlaylistReport AUDIO = media("audio", "English");

  /** What the server has at a moment: a playlist, an HTTP status or an exception. */
  private final Map<String, LongFunction<Object>> server = new ConcurrentHashMap<>();
  private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
  private final List<String> progress = Collections.synchronizedList(new ArrayList<>());
  private final Set<Thread> threads = ConcurrentHashMap.newKeySet();
  private Timeline clock;

  private static PlaylistReport media(String role, String label) {
    return media(role, label, true);
  }

  private static PlaylistReport media(String role, String label, Boolean live) {
    return new PlaylistReport(role, BASE + label + ".m3u8", label, "media", 3, 6L, 6, 36.0, live, null, null, null, null, null);
  }

  /** A new segment every 6 seconds. */
  private static String live(long now) {
    return window(100 + now / 6000, 6, 6, 6.0);
  }

  private Object get(URI uri) {
    threads.add(Thread.currentThread());
    requests.add(uri.toString());
    return server.getOrDefault(uri.toString(), LiveWatcherParallelTest::live).apply(clock.now());
  }

  private static Response answer(URI uri, Object what) {
    byte[] body = what instanceof String s ? s.getBytes(StandardCharsets.UTF_8) : new byte[0];
    return new Response(uri, uri, what instanceof Integer status ? status : 200, body, "application/vnd.apple.mpegurl", 1, false);
  }

  private Response load(URI uri, String range, long max) throws FetchException {
    Object what = get(uri);
    if (what instanceof FetchException e) {
      throw e;
    }
    if (what instanceof RuntimeException || what instanceof String s && s.endsWith(END)) {
      clock.leave(); // this thread doesn't come back
    }
    if (what instanceof RuntimeException e) {
      throw e;
    }
    return answer(uri, what);
  }

  private static AnalysisReport report(PlaylistReport... playlists) {
    return Reports.report(List.of(), List.of(playlists), null, List.of());
  }

  private AnalysisReport watch(int seconds, PlaylistReport... playlists) {
    return watch(this::load, seconds, playlists);
  }

  private AnalysisReport watch(Fetcher fetcher, int seconds, PlaylistReport... playlists) {
    long count = Arrays.stream(playlists).filter(p -> Boolean.TRUE.equals(p.live()) && !p.role().equals("iframe")).map(PlaylistReport::uri).distinct().count();
    clock = new Timeline((int) Math.min(16, count), seconds * 1000L);
    return new LiveWatcher(fetcher, progress::add, clock::sleep, clock::now).watch(report(playlists), Duration.ofSeconds(seconds));
  }

  private long loads(PlaylistReport p) {
    return requests.stream().filter(p.uri()::equals).count();
  }

  /** The threads of the watcher, but not the one of the test. */
  private void noThreadIsLeft() throws InterruptedException {
    Thread.interrupted();
    for (Thread t : threads) {
      if (t != Thread.currentThread()) {
        assertTrue(t.isDaemon(), t.getName());
        t.join(10_000);
        assertFalse(t.isAlive(), t.getName() + " still runs");
      }
    }
  }

  @AfterEach
  void clearInterrupt() {
    Thread.interrupted();
  }

  // ---------------------------------------------------------------- what is watched

  @Test
  void allLivePlaylists() throws Exception {
    PlaylistReport iframes = media("iframe", "iframes");
    PlaylistReport vod = media("variant", "vod", false);
    PlaylistReport gone = media("variant", "gone", null);
    AnalysisReport r = watch(60, Reports.master(), iframes, vod, gone, AUDIO, LOW, HIGH, media("subtitles", "Deutsch"));

    assertEquals(List.of(), r.findings(), describe(r.findings()));
    assertEquals(LOW.uri(), r.watch().uri(), "the first variant is the main one");
    assertEquals(List.of(AUDIO.uri(), HIGH.uri(), BASE + "Deutsch.m3u8"), r.watch().others().stream().map(WatchSummary::uri).toList());
    List<WatchSummary> all = new ArrayList<>(r.watch().others());
    all.add(r.watch());
    for (WatchSummary s : all) {
      assertEquals(new WatchSummary(s.uri(), 60, 11, 0, 10, 100L, 110L, 6.0, false, 60.0, s.others()), s);
    }
    assertEquals(Set.of(LOW.uri(), HIGH.uri(), AUDIO.uri(), BASE + "Deutsch.m3u8"), Set.copyOf(requests));
    assertEquals(2, r.notes().size());
    assertTrue(r.notes().get(0).startsWith("Watched " + LOW.uri() + " for 60s: 11 reloads, 10 new segment(s)"), r.notes().get(0));
    assertEquals("The other 3 live playlists were watched at the same time.", r.notes().get(1));
    assertEquals(List.of("Watching " + LOW.uri() + " and 3 more for 60s"), progress);
    noThreadIsLeft();
  }

  @Test
  void two() {
    AnalysisReport r = watch(12, HIGH, AUDIO);
    assertEquals("The other live playlist was watched at the same time.", r.notes().get(1));
    assertEquals(1, r.watch().others().size());
    assertNull(r.watch().others().get(0).others());
  }

  @Test
  void onlyOne() {
    AnalysisReport r = watch(12, HIGH);
    assertNull(r.watch().others());
    assertEquals(12.0, r.watch().newSeconds());
    assertEquals(1, r.notes().size(), r.notes().toString());
    assertEquals(Set.of(Thread.currentThread()), threads);
  }

  @Test
  void sixteenAtMost() {
    PlaylistReport[] all = new PlaylistReport[20];
    for (int i = 0; i < 20; i++) {
      all[i] = media("variant", "v" + i);
    }
    AnalysisReport r = watch(12, all);
    assertEquals(15, r.watch().others().size());
    assertEquals(16, Set.copyOf(requests).size());
    assertEquals(0, loads(all[16]));
  }

  @Test
  void theSameAddressTwice() {
    AnalysisReport r = watch(12, HIGH, AUDIO, media("variant", "720p"), AUDIO, LOW);
    assertEquals(List.of(AUDIO.uri(), LOW.uri()), r.watch().others().stream().map(WatchSummary::uri).toList());
    assertEquals(3, loads(HIGH));
    assertEquals(3, loads(AUDIO));
  }

  // ---------------------------------------------------------------- what is found

  private static String time(long seconds) {
    return DateTimeFormatter.ofPattern("HH:mm:ss").format(Instant.ofEpochSecond(seconds).atZone(ZoneId.systemDefault()));
  }

  @Test
  void oneStops() {
    server.put(HIGH.uri(), now -> live(Math.min(now, 12_000)));
    AnalysisReport r = watch(60, LOW, HIGH, AUDIO);
    assertEquals(Set.of("PLAYLIST_FALLS_BEHIND", "STREAM_STALLED"), Set.copyOf(codes(r.findings())), describe(r.findings()));
    assertEquals(2, r.findings().size());
    for (Finding f : r.findings()) {
      assertEquals(HIGH.uri(), f.source());
    }
    assertEquals(2, r.watch().others().get(0).newSegments());
    assertEquals(10, r.watch().newSegments());

    List<String> said = progress.subList(1, progress.size());
    assertEquals(2, said.size(), said.toString());
    Finding behind = single(r.findings(), "PLAYLIST_FALLS_BEHIND");
    assertTrue(said.stream().anyMatch(s -> s.matches("\\d\\d:\\d\\d:\\d\\d ERROR PLAYLIST_FALLS_BEHIND, 720p: .*") && s.endsWith(behind.message())), said.toString());
    assertTrue(said.contains(time(33) + " WARNING STREAM_STALLED, 720p: " + single(r.findings(), "STREAM_STALLED").message()), said.toString());
  }

  @Test
  void aPlaylistWithoutALabel() {
    server.put(AUDIO.uri(), now -> live(0));
    watch(30, HIGH, Reports.liveMedia(AUDIO.uri(), "audio"));
    assertTrue(progress.stream().anyMatch(s -> s.contains(" WARNING STREAM_STALLED, the audio playlist: ")), progress.toString());
  }

  @Test
  void theEndOfAllIsSaidOnce() {
    for (PlaylistReport p : List.of(LOW, HIGH, AUDIO)) {
      server.put(p.uri(), now -> live(now) + (now >= 30_000 ? END : ""));
    }
    AnalysisReport r = watch(600, LOW, HIGH, AUDIO);
    assertEquals(List.of("STREAM_ENDED"), codes(r.findings()), describe(r.findings()));
    assertTrue(r.watch().ended() && r.watch().others().stream().allMatch(WatchSummary::ended));
    assertEquals(6, loads(HIGH));
  }

  @Test
  void someEndAndTheMainOneGoesOn() {
    for (PlaylistReport p : List.of(HIGH, AUDIO)) {
      server.put(p.uri(), now -> live(now) + (now >= 12_000 ? END : ""));
    }
    AnalysisReport r = watch(60, LOW, HIGH, AUDIO);
    Finding f = single(r.findings(), "STREAM_ENDED");
    assertEquals(1, f.alsoIn().size(), describe(r.findings()));
    assertEquals(List.of("STREAM_ENDED"), codes(r.findings()), "nothing is wrong with the one that goes on");
    assertEquals(11, loads(LOW));
  }

  /** What is found with the last load of a playlist is told at once too. The others may go on for hours. */
  @Test
  void theLastLoadIsTold() {
    server.put(HIGH.uri(), now -> now < 12_000 ? live(now) : live(now).replace("seg104.ts", "other.ts") + END);
    AnalysisReport r = watch(60, LOW, HIGH);
    assertEquals(Set.of("SEGMENT_CHANGED", "STREAM_ENDED"), Set.copyOf(codes(r.findings())), describe(r.findings()));
    for (String code : List.of("SEGMENT_CHANGED", "STREAM_ENDED")) {
      assertEquals(1, progress.stream().filter(s -> s.contains(" " + code + ", 720p: ")).count(), code + " in " + progress);
    }
  }

  @Test
  void theSameMistakeInAllIsOneFinding() {
    for (PlaylistReport p : List.of(LOW, HIGH, AUDIO)) {
      server.put(p.uri(), now -> now < 12_000 ? live(now) : live(now).replace("DURATION:6", "DURATION:8"));
    }
    AnalysisReport r = watch(30, LOW, HIGH, AUDIO);
    Finding f = single(r.findings(), "TARGETDURATION_CHANGED");
    assertEquals(LOW.uri(), f.source());
    assertEquals(Set.of(HIGH.uri(), AUDIO.uri()), Set.copyOf(f.alsoIn()), describe(r.findings()));
    assertEquals(3, progress.stream().filter(s -> s.contains("TARGETDURATION_CHANGED")).count(), "it happened three times");
  }

  @Test
  void theReportAsJson() throws Exception {
    JsonNode watch = new ObjectMapper().readTree(ReportRenderer.of(ReportRenderer.Format.JSON, false, Path.of(".")).render(watch(12, HIGH, AUDIO))).get("watch");
    assertEquals(HIGH.uri(), watch.get("uri").asText());
    assertEquals(12.0, watch.get("newSeconds").asDouble());
    assertEquals(1, watch.get("others").size());
    assertEquals(AUDIO.uri(), watch.get("others").get(0).get("uri").asText());
    assertEquals(2, watch.get("others").get(0).get("newSegments").asInt());
    assertFalse(watch.get("others").get(0).has("others"));
  }

  // ---------------------------------------------------------------- what goes wrong

  @Test
  void aPlaylistThatCannotBeLoaded() {
    server.put(AUDIO.uri(), now -> now % 2000 == 0 ? 503 : new FetchException(URI.create(AUDIO.uri()), "timed out", null, null));
    AnalysisReport r = watch(60, HIGH, AUDIO, LOW);
    assertEquals(List.of("PLAYLIST_RELOAD_FAILED"), codes(r.findings()), describe(r.findings()));
    assertEquals(AUDIO.uri(), r.findings().get(0).source());
    WatchSummary audio = r.watch().others().get(0);
    assertEquals(audio.reloads(), audio.failedReloads());
    assertNull(audio.firstMediaSequence());
    assertEquals(0.0, audio.newSeconds());
    assertEquals(10, r.watch().newSegments());
  }

  /** A server that needs a while for its first answer. After that it has the same segments as the others. */
  @Test
  void aPlaylistThatCannotBeLoadedAtFirst() {
    server.put(AUDIO.uri(), now -> now < 24_000 ? 503 : live(now));
    AnalysisReport r = watch(60, HIGH, AUDIO);
    assertEquals(List.of("PLAYLIST_RELOAD_FAILED"), codes(r.findings()), describe(r.findings()));
  }

  @Test
  void anErrorInAnotherThread() throws Exception {
    RuntimeException bug = new IllegalArgumentException("a bug");
    server.put(AUDIO.uri(), now -> now < 12_000 ? live(now) : bug);
    assertSame(bug, assertThrows(IllegalStateException.class, () -> watch(60, HIGH, AUDIO, LOW)).getCause());
    noThreadIsLeft();
  }

  @Test
  void anErrorInTheMainThreadStopsTheOthers() throws Exception {
    RuntimeException bug = new IllegalArgumentException("a bug");
    server.put(HIGH.uri(), now -> now < 12_000 ? live(now) : bug);
    assertSame(bug, assertThrows(IllegalArgumentException.class, () -> watch(3600, HIGH, AUDIO, LOW)));
    noThreadIsLeft();
    assertTrue(loads(AUDIO) < 600, "they don't go on for an hour");
  }

  /** Whether it returns a report or not, it must stop soon and leave nothing behind. */
  @Test
  void anInterruption() throws Exception {
    Thread me = Thread.currentThread();
    server.put(AUDIO.uri(), now -> {
      if (now >= 12_000) {
        me.interrupt();
      }
      return live(now);
    });
    try {
      AnalysisReport r = watch(36_000, HIGH, AUDIO, LOW);
      assertTrue(r.watch().seconds() < 36_000);
    } catch (IllegalStateException e) {
      assertEquals("interrupted", e.getMessage());
    }
    assertTrue(Thread.interrupted(), "whoever interrupted it can see that");
    noThreadIsLeft();
  }

  /** The audio server accepts the request and says nothing, until the others are at the end. */
  @Test
  void aServerThatDoesNotAnswer() throws Exception {
    CountDownLatch done = new CountDownLatch(1);
    Fetcher slow = (uri, range, max) -> {
      if (uri.toString().equals(AUDIO.uri()) && clock.now() >= 12_000) {
        clock.leave();
        try {
          assertTrue(done.await(10, TimeUnit.SECONDS), "the others waited for it");
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      } else if (clock.now() >= 60_000) {
        done.countDown();
      }
      return load(uri, range, max);
    };
    AnalysisReport r = watch(slow, 60, HIGH, AUDIO);
    assertEquals(11, loads(HIGH));
    assertEquals(10, r.watch().newSegments());
    assertEquals(10, r.watch().others().get(0).newSegments(), "its last answer counts");
    noThreadIsLeft();
  }

  /** Two Low-Latency playlists. Each answer is held back until its segment is there, and that must not hold back the other. */
  @Test
  void blockingReloadsOfTwoPlaylists() {
    Fetcher blocking = (uri, range, max) -> {
      String address = uri.toString();
      int at = address.indexOf("_HLS_msn=");
      if (at > 0) {
        try {
          clock.sleep((Long.parseLong(address.substring(at + 9)) - 105) * 6000 - clock.now());
        } catch (InterruptedException e) {
          throw new FetchException(uri, "interrupted", null, e);
        }
      }
      requests.add(address);
      return answer(uri, live(clock.now()).replace("#EXT-X-VERSION:3", "#EXT-X-VERSION:9\n#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES"));
    };
    AnalysisReport r = watch(blocking, 60, HIGH, LOW);
    assertEquals(List.of(), r.findings(), describe(r.findings()));
    assertEquals(10, r.watch().newSegments());
    assertEquals(10, r.watch().others().get(0).newSegments());
    assertEquals(20, requests.stream().filter(s -> s.contains("_HLS_msn=")).count());
    assertTrue(r.notes().get(0).contains("(10 blocking)"), r.notes().get(0));
  }

  /** With the real clock and the real sleep. */
  @Test
  void aShortWatch() throws Exception {
    Fetcher fetcher = (uri, range, max) -> {
      threads.add(Thread.currentThread());
      return answer(uri, live(0));
    };
    AnalysisReport r = new LiveWatcher(fetcher, null).watch(report(LOW, HIGH, AUDIO), Duration.ofMillis(50));
    assertEquals(List.of(), withCode(r.findings(), "PLAYLIST_FALLS_BEHIND"));
    assertEquals(2, r.watch().others().size());
    assertEquals(2, r.watch().reloads(), "at the start and at the end");
    assertEquals(3, threads.size());
    noThreadIsLeft();
  }
}
