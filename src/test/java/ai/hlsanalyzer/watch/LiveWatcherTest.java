package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fixtures.withCode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.testutil.Splices;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class LiveWatcherTest {

  private static final String URL = "http://example.com/live/index.m3u8";
  private static final URI BASE = URI.create(URL);

  /** A live playlist window: media sequence {@code first}, {@code count} segments of {@code dur} seconds. */
  static String window(long first, int count, int target, double dur, String... extraHeader) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:" + target,
        "#EXT-X-MEDIA-SEQUENCE:" + first));
    l.addAll(List.of(extraHeader));
    for (long s = first; s < first + count; s++) {
      l.add("#EXTINF:" + dur + ",");
      l.add("seg" + s + ".ts");
    }
    return lines(l.toArray(String[]::new));
  }

  static Playlist parse(String text) {
    return PlaylistParser.parse(text, BASE);
  }

  // ------------------------------------------------------------------ compare()

  @Nested
  class Compare {

    private final List<Finding> findings = new ArrayList<>();
    private final Set<String> reported = new HashSet<>();

    private int compare(String prev, String cur) {
      return LiveWatcher.compare(parse(prev), parse(cur), URL, findings, reported);
    }

    @Test
    void normalSlidingWindowAppendsAndIsClean() {
      assertEquals(2, compare(window(10, 4, 6, 6.0), window(12, 4, 6, 6.0)));
      assertTrue(findings.isEmpty(), describe(findings));
    }

    @Test
    void unchangedPlaylistAppendsNothing() {
      assertEquals(0, compare(window(10, 4, 6, 6.0), window(10, 4, 6, 6.0)));
      assertTrue(findings.isEmpty());
    }

    @Test
    void mediaSequenceRegressionStopsTheComparison() {
      assertEquals(0, compare(window(10, 4, 6, 6.0), window(8, 6, 7, 6.0)));
      Finding f = single(findings, "MEDIA_SEQUENCE_REGRESSED");
      assertEquals(Severity.ERROR, f.severity());
      assertEquals("RFC 8216 §6.2.2", f.reference());
      assertTrue(f.message().contains("from 10 to 8"), f.message());
      assertEquals(1, findings.size(), "nothing else is compared after a regression");
    }

    @Test
    void targetDurationChanged() {
      compare(window(10, 4, 6, 6.0), window(11, 4, 8, 6.0));
      assertTrue(single(findings, "TARGETDURATION_CHANGED").message().contains("from 6 to 8"));
    }

    @Test
    void segmentUriChanged() {
      String cur = window(10, 4, 6, 6.0).replace("seg11.ts", "other11.ts");
      compare(window(10, 4, 6, 6.0), cur);
      Finding f = single(findings, "SEGMENT_CHANGED");
      assertTrue(f.message().contains("seg11.ts -> other11.ts"), f.message());
      assertEquals(8, f.line(), "line of the changed segment in the new snapshot");
    }

    @Test
    void segmentDurationChangedButTinyDifferencesAreIgnored() {
      compare(window(10, 4, 6, 6.0), window(10, 4, 6, 6.0002));
      assertTrue(findings.isEmpty(), "sub-millisecond rounding is not a change");
      compare(window(10, 4, 6, 6.0), window(10, 4, 6, 5.5));
      assertTrue(single(findings, "SEGMENT_CHANGED").message().contains("6.0s -> 5.5s"));
    }

    @Test
    void segmentRemovedFromTheMiddleIsDetectedAsAChangedSegment() {
      // Sequence numbers are positional, so dropping seg12 shifts seg13 into sequence number 12.
      String cur = window(10, 4, 6, 6.0).replace("#EXTINF:6.0,\nseg12.ts\n", "");
      compare(window(10, 4, 6, 6.0), cur);
      assertTrue(single(findings, "SEGMENT_CHANGED").message().contains("seg12.ts -> seg13.ts"), describe(findings));
      assertEquals(1, withCode(findings, "SEGMENTS_REMOVED_FROM_END").size(), describe(findings));
    }

    /**
     * APP BUG (low): SEGMENT_REMOVED_OUT_OF_ORDER can never fire. MediaSegment.sequence() is
     * mediaSequence + index, so the "present" set is always the contiguous range
     * [curFirst, curLast] that the loop iterates over. Middle removals surface as SEGMENT_CHANGED.
     */
    @Test
    void segmentRemovedFromTheMiddleHasItsOwnCode() {
      String cur = window(10, 4, 6, 6.0).replace("#EXTINF:6.0,\nseg12.ts\n", "");
      compare(window(10, 4, 6, 6.0), cur);
      assertEquals(1, withCode(findings, "SEGMENT_REMOVED_OUT_OF_ORDER").size(), describe(findings));
    }

    @Test
    void segmentsRemovedFromTheEnd() {
      compare(window(10, 4, 6, 6.0), window(10, 2, 6, 6.0));
      assertTrue(single(findings, "SEGMENTS_REMOVED_FROM_END").message().contains("13 -> 11"));
    }

    @Test
    void shorterPlaylistWithEndlistIsNotRemovalFromTheEnd() {
      compare(window(10, 4, 6, 6.0), window(10, 2, 6, 6.0) + "#EXT-X-ENDLIST\n");
      assertTrue(withCode(findings, "SEGMENTS_REMOVED_FROM_END").isEmpty());
    }

    @Test
    void discontinuitySequenceMustGrowByRemovedDiscontinuities() {
      String prev = window(10, 4, 6, 6.0).replace("#EXTINF:6.0,\nseg11.ts", "#EXT-X-DISCONTINUITY\n#EXTINF:6.0,\nseg11.ts");
      String curOk = window(12, 4, 6, 6.0, "#EXT-X-DISCONTINUITY-SEQUENCE:1");
      assertEquals(2, compare(prev, curOk));
      assertTrue(findings.isEmpty(), describe(findings));

      String curWrong = window(12, 4, 6, 6.0);
      compare(prev, curWrong);
      Finding f = single(findings, "DISCONTINUITY_SEQUENCE_WRONG");
      assertTrue(f.message().contains("should be 1"), f.message());
      assertEquals("RFC 8216 §4.3.3.3", f.reference());
    }

    @Test
    void discontinuitySequenceRegressed() {
      compare(window(10, 4, 6, 6.0, "#EXT-X-DISCONTINUITY-SEQUENCE:5"), window(11, 4, 6, 6.0,
          "#EXT-X-DISCONTINUITY-SEQUENCE:4"));
      assertTrue(single(findings, "DISCONTINUITY_SEQUENCE_REGRESSED").message().contains("from 5 to 4"));
    }

    @Test
    void nonOverlappingWindowsSkipTheDiscontinuityCheck() {
      String prev = window(10, 2, 6, 6.0).replace("#EXTINF:6.0,\nseg10.ts", "#EXT-X-DISCONTINUITY\n#EXTINF:6.0,\nseg10.ts");
      assertEquals(9, compare(prev, window(20, 1, 6, 6.0)));
      assertTrue(findings.isEmpty(), "a gap of unseen segments: removed discontinuities are unknown");
    }

    @Test
    void eachProblemIsReportedOnce() {
      compare(window(10, 4, 6, 6.0), window(10, 4, 8, 6.0));
      compare(window(10, 4, 6, 6.0), window(10, 4, 9, 6.0));
      assertEquals(1, withCode(findings, "TARGETDURATION_CHANGED").size());
    }
  }

  // ------------------------------------------------------------------ the watch loop

  /** Serves scripted responses in order (the last one repeats) and counts calls. */
  static final class ScriptedFetcher implements Fetcher {
    private final List<Object> script;
    final AtomicInteger calls = new AtomicInteger();

    ScriptedFetcher(Object... script) {
      this.script = List.of(script);
    }

    @Override
    public Response get(URI uri, String range, long maxBytes) throws FetchException {
      Object next = script.get(Math.min(calls.getAndIncrement(), script.size() - 1));
      if (next instanceof Integer status) {
        return new Response(uri, uri, status, new byte[0], null, 0, false);
      }
      if (next instanceof FetchException e) {
        throw e;
      }
      return new Response(uri, uri, 200, ((String) next).getBytes(StandardCharsets.UTF_8), "application/x-mpegurl",
          0, false);
    }
  }

  @Nested
  class WatchLoop {

    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final List<Long> sleeps = new ArrayList<>();
    private final List<String> progress = new ArrayList<>();

    private LiveWatcher watcher(Fetcher f) {
      return new LiveWatcher(f, progress::add, ms -> {
        sleeps.add(ms);
        clock.addAndGet(ms);
      }, clock::get);
    }

    @AfterEach
    void clearInterrupt() {
      Thread.interrupted();
    }

    @Test
    void healthyLiveStream() {
      ScriptedFetcher f = new ScriptedFetcher(window(0, 3, 6, 6.0), window(1, 3, 6, 6.0), window(2, 3, 6, 6.0));
      LiveWatcher.Result r = watcher(f).watch(BASE, Duration.ofSeconds(20));

      assertTrue(r.findings().isEmpty(), describe(r.findings()));
      AnalysisReport.WatchSummary s = r.summary();
      assertEquals(URL, s.uri());
      assertEquals(f.calls.get(), s.reloads());
      assertEquals(0, s.failedReloads());
      assertEquals(2, s.newSegments());
      assertEquals(0L, s.firstMediaSequence());
      assertEquals(2L, s.lastMediaSequence());
      assertFalse(s.ended());
      assertEquals(20.0, s.seconds(), 1e-9, "the loop runs until the deadline on the injected clock");
      assertEquals(20_000L, sleeps.stream().mapToLong(Long::longValue).sum());
      assertTrue(r.note().contains("media sequence 0 -> 2"), r.note());
      assertTrue(progress.get(0).startsWith("Watching " + URL), progress.toString());
    }

    @Test
    void reloadIntervalFollowsTargetDurationAndChanges() {
      ScriptedFetcher f = new ScriptedFetcher(window(0, 3, 6, 6.0), window(1, 3, 6, 6.0));
      watcher(f).watch(BASE, Duration.ofSeconds(20));
      // after a changed reload: a full target duration; after an unchanged one: half of it
      assertEquals(6_000L, sleeps.get(1), sleeps.toString());
      assertEquals(3_000L, sleeps.get(2), sleeps.toString());
      assertTrue(sleeps.stream().allMatch(ms -> ms >= 1 && ms <= 6_000), sleeps.toString());
    }

    /**
     * APP BUG (low): RFC 8216 §6.3.4 says that after loading a playlist for the first time the client
     * must wait at least one target duration before reloading; LiveWatcher's own comment cites
     * §6.3.4. The first wait is half a target duration because no change has been seen yet.
     */
    @Test
    void firstReloadWaitsAFullTargetDuration() {
      watcher(new ScriptedFetcher(window(0, 3, 6, 6.0))).watch(BASE, Duration.ofSeconds(20));
      assertEquals(6_000L, sleeps.get(0), sleeps.toString());
    }

    @Test
    void minimumWaitIsOneSecondAndSleepsNeverPassTheDeadline() {
      watcher(new ScriptedFetcher(window(0, 3, 1, 1.0))).watch(BASE, Duration.ofMillis(2_500));
      assertEquals(List.of(1_000L, 1_000L, 500L), sleeps);
    }

    @Test
    void defaultTargetDurationIsUsedBeforeAnyPlaylistLoads() {
      watcher(new ScriptedFetcher(503)).watch(BASE, Duration.ofSeconds(10));
      assertEquals(3_000L, sleeps.get(0), "half of the 6s fallback");
    }

    @Test
    void streamEnding() {
      ScriptedFetcher f = new ScriptedFetcher(window(0, 3, 6, 6.0), window(1, 3, 6, 6.0) + "#EXT-X-ENDLIST\n");
      LiveWatcher.Result r = watcher(f).watch(BASE, Duration.ofMinutes(5));
      Finding e = single(r.findings(), "STREAM_ENDED");
      assertEquals(Severity.INFO, e.severity());
      assertTrue(r.summary().ended());
      assertEquals(2, f.calls.get(), "watching stops at EXT-X-ENDLIST");
      assertTrue(withCode(r.findings(), "WATCH_NOT_LIVE").isEmpty());
    }

    /**
     * APP BUG (low): WATCH_NOT_LIVE ("The playlist has EXT-X-ENDLIST, so there was nothing to
     * watch") is unreachable: a playlist with EXT-X-ENDLIST always sets ended=true first, so a VOD
     * playlist is reported as STREAM_ENDED "appeared while watching" instead.
     */
    @Test
    void watchingAVodPlaylistSaysThereWasNothingToWatch() {
      LiveWatcher.Result r = watcher(new ScriptedFetcher(window(0, 3, 6, 6.0) + "#EXT-X-ENDLIST\n"))
          .watch(BASE, Duration.ofSeconds(30));
      assertEquals(List.of("WATCH_NOT_LIVE"), codes(r.findings()));
    }

    @Test
    void stalledStreamIsReportedOnce() {
      LiveWatcher.Result r = watcher(new ScriptedFetcher(window(0, 3, 4, 4.0))).watch(BASE, Duration.ofSeconds(60));
      Finding s = single(r.findings(), "STREAM_STALLED");
      assertEquals(Severity.WARNING, s.severity());
      assertTrue(s.message().contains("4s target duration"), s.message());
      assertEquals(0, r.summary().newSegments());
      assertNull(r.summary().averageUpdateSeconds(), "never changed");
    }

    @Test
    void failedReloadsAreCounted() {
      ScriptedFetcher f = new ScriptedFetcher(window(0, 3, 6, 6.0), 500,
          new FetchException(BASE, "timed out", null, null), window(1, 3, 6, 6.0));
      LiveWatcher.Result r = watcher(f).watch(BASE, Duration.ofSeconds(12));
      Finding fail = single(r.findings(), "PLAYLIST_RELOAD_FAILED");
      assertEquals(Severity.WARNING, fail.severity());
      assertTrue(fail.message().startsWith("2 of " + r.summary().reloads() + " reloads failed"), fail.message());
      assertEquals(2, r.summary().failedReloads());
      assertEquals(1, r.summary().newSegments());
    }

    @Test
    void newValidatorProblemsAreReportedOnceAsAppeared() {
      ScriptedFetcher f = new ScriptedFetcher(window(0, 3, 6, 6.0), window(1, 3, 6, 6.0).replace(
          "#EXTINF:6.0,\nseg3.ts", "#EXTINF:9.0,\nseg3.ts"), window(2, 3, 6, 6.0).replace("#EXTINF:6.0,\nseg3.ts",
          "#EXTINF:9.0,\nseg3.ts"));
      LiveWatcher.Result r = watcher(f).watch(BASE, Duration.ofSeconds(30));
      Finding a = single(r.findings(), "EXTINF_EXCEEDS_TARGET");
      assertTrue(a.message().startsWith("Appeared while watching: "), a.message());
      assertEquals(URL, a.source());
    }

    /** A window with a date range before segment 2 whose SCTE35-OUT has the message for the end. */
    private static String wrongSplice(long first) {
      return window(first, 3, 6, 6.0, "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:0" + 6 * first % 10 + "Z").replace(
          "#EXTINF:6.0,\nseg2.ts", "#EXT-X-DATERANGE:ID=\"a\",START-DATE=\"2026-01-01T00:00:12Z\",SCTE35-OUT="
          + Splices.insert(1, false, null) + "\n#EXTINF:6.0,\nseg2.ts");
    }

    @Test
    void aSpliceProblemThatMovesWithTheWindowIsNotRepeated() {
      LiveWatcher.Result r = watcher(new ScriptedFetcher(wrongSplice(0), wrongSplice(1))).watch(BASE, Duration.ofSeconds(9));
      assertEquals(List.of(), codes(r.findings()), describe(r.findings()));
    }

    @Test
    void aSpliceProblemThatAppearsIsReported() {
      LiveWatcher.Result r = watcher(new ScriptedFetcher(window(0, 2, 6, 6.0), wrongSplice(0))).watch(BASE, Duration.ofSeconds(9));
      Finding f = single(r.findings(), "SCTE35_WRONG_DIRECTION");
      assertTrue(f.message().startsWith("Appeared while watching: SCTE35-OUT"), f.message());
    }

    @Test
    void problemsPresentFromTheStartAreNotRepeated() {
      String alwaysBad = window(0, 3, 6, 6.0).replace("#EXTINF:6.0,\nseg1.ts", "#EXTINF:9.0,\nseg1.ts");
      LiveWatcher.Result r = watcher(new ScriptedFetcher(alwaysBad)).watch(BASE, Duration.ofSeconds(10));
      assertTrue(withCode(r.findings(), "EXTINF_EXCEEDS_TARGET").isEmpty(), describe(r.findings()));
    }

    @Test
    void comparisonFindingsSurfaceDuringTheWatch() {
      ScriptedFetcher f = new ScriptedFetcher(window(5, 3, 6, 6.0), window(3, 3, 6, 6.0));
      LiveWatcher.Result r = watcher(f).watch(BASE, Duration.ofSeconds(20));
      assertEquals(1, withCode(r.findings(), "MEDIA_SEQUENCE_REGRESSED").size(), "reported once across reloads");
    }

    @Test
    void averageUpdateInterval() {
      ScriptedFetcher f = new ScriptedFetcher(window(0, 3, 6, 6.0), window(1, 3, 6, 6.0), window(1, 3, 6, 6.0),
          window(2, 3, 6, 6.0));
      LiveWatcher.Result r = watcher(f).watch(BASE, Duration.ofSeconds(14));
      // RFC 8216 §6.3.4 schedule: loads at t=0 (first, wait 6), 6 (changed, wait 6), 12 (same, wait 3,
      // cut to 2 by the deadline), 14 (changed): updates seen after 6s and 8s
      assertEquals(7.0, r.summary().averageUpdateSeconds(), 1e-9);
      assertTrue(r.note().contains("updated every"), r.note());
    }

    @Test
    void interruptedSleepStopsTheWatch() {
      ScriptedFetcher f = new ScriptedFetcher(window(0, 3, 6, 6.0));
      LiveWatcher w = new LiveWatcher(f, null, ms -> {
        throw new InterruptedException();
      }, clock::get);
      LiveWatcher.Result r = w.watch(BASE, Duration.ofMinutes(5));
      assertEquals(1, f.calls.get());
      assertTrue(Thread.currentThread().isInterrupted(), "the interrupt flag is restored");
      assertEquals(1, r.summary().reloads());
    }

    @Test
    void nonMediaResponsesAreIgnored() {
      ScriptedFetcher f = new ScriptedFetcher(lines("#EXTM3U", "#EXT-X-STREAM-INF:BANDWIDTH=1", "v.m3u8"));
      LiveWatcher.Result r = watcher(f).watch(BASE, Duration.ofSeconds(5));
      assertNull(r.summary().firstMediaSequence());
      assertFalse(r.note().contains("media sequence"), r.note());
    }
  }

  // ------------------------------------------------------------------ watch(report)

  @Nested
  class WatchReport {

    private final AtomicLong clock = new AtomicLong();

    @Test
    void noLivePlaylistAddsANote() {
      AnalysisReport base = Reports.report();
      ScriptedFetcher f = new ScriptedFetcher(window(0, 3, 6, 6.0));
      AnalysisReport r = new LiveWatcher(f, null, ms -> clock.addAndGet(ms), clock::get)
          .watch(base, Duration.ofSeconds(10));
      assertEquals(0, f.calls.get());
      assertTrue(r.notes().get(r.notes().size() - 1).startsWith("--watch: no live media playlist"), r.notes().toString());
      assertNull(r.watch());
    }

    @Test
    void watchesTheFirstLiveVariantAndMergesTheResult() {
      String live = "http://example.com/stream/live.m3u8";
      AnalysisReport base = Reports.report(List.of(), List.of(Reports.master(), Reports.liveMedia(live, "variant")),
          null, List.of());
      ScriptedFetcher f = new ScriptedFetcher(window(0, 3, 6, 6.0), window(1, 3, 6, 6.0) + "#EXT-X-ENDLIST\n");
      AnalysisReport r = new LiveWatcher(f, null, ms -> clock.addAndGet(ms), clock::get)
          .watch(base, Duration.ofSeconds(30));
      assertEquals(live, r.watch().uri());
      assertEquals(List.of("STREAM_ENDED"), codes(r.findings()));
      assertEquals(new AnalysisReport.Counts(0, 0, 1), r.counts());
      assertTrue(r.notes().get(0).startsWith("Watched " + live), r.notes().toString());
    }

    @Test
    void pickPlaylistPrefersLiveMediaOrVariantRoles() {
      PlaylistReport audio = Reports.liveMedia("http://example.com/a.m3u8", "audio");
      PlaylistReport vod = Reports.variant("vod.m3u8");
      PlaylistReport error = new PlaylistReport("variant", "http://example.com/x.m3u8", null, null, null, null, null,
          null, null, null, null, null, null, "HTTP 404");
      PlaylistReport media = Reports.liveMedia("http://example.com/m.m3u8", "media");
      assertEquals("http://example.com/m.m3u8", LiveWatcher.pickPlaylist(
          Reports.report(List.of(), List.of(audio, vod, error, media), null, List.of())));
      assertNull(LiveWatcher.pickPlaylist(Reports.report(List.of(), List.of(audio, vod, error), null, List.of())));
    }
  }
}
