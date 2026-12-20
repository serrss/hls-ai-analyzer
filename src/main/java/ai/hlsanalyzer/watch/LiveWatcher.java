package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Analyzer;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.NotRecordedException;
import ai.hlsanalyzer.fetch.Recording;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Reloads a live media playlist for a while and checks that it changes the way RFC 8216 §6.2.2
 * allows: segments are only appended at the end and removed from the start, existing segments keep
 * their URI and duration, sequence numbers never go backwards, and the target duration stays put.
 *
 * <p>A server that advertises CAN-BLOCK-RELOAD=YES is asked the way Low-Latency players do (RFC 8216bis
 * §6.2.5.2): for the next segment or part, which it must hold back its answer for.
 */
public final class LiveWatcher {

  /** Sleeps; replaceable in tests. */
  public interface Sleeper {
    void sleep(long millis) throws InterruptedException;
  }

  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
  /** Between two blocking reloads. Shorter than any part, so it costs no update. */
  private static final long BLOCKING_PAUSE_MILLIS = 100;

  private final Fetcher fetcher;
  private final Consumer<String> progress;
  private final Sleeper sleeper;
  private final LongSupplier clockMillis;
  /** For a recording: whether it has more reloads. Null when the stream is watched now. */
  private final BooleanSupplier more;

  public LiveWatcher(Fetcher fetcher, Consumer<String> progress) {
    this(fetcher, progress, Thread::sleep, System::currentTimeMillis);
  }

  public LiveWatcher(Fetcher fetcher, Consumer<String> progress, Sleeper sleeper, LongSupplier clockMillis) {
    this(fetcher, progress, sleeper, clockMillis, null);
  }

  private LiveWatcher(Fetcher fetcher, Consumer<String> progress, Sleeper sleeper, LongSupplier clockMillis,
                      BooleanSupplier more) {
    this.more = more;
    this.fetcher = fetcher;
    this.progress = progress == null ? s -> { } : progress;
    this.sleeper = sleeper;
    this.clockMillis = clockMillis;
  }

  /** More would keep more connections open than a server may like. Streams rarely have as many. */
  static final int MAX_PLAYLISTS = 16;

  /** Watches the live playlists behind {@code report}, all at the same time, and returns the report with what was found. */
  public AnalysisReport watch(AnalysisReport report, Duration duration) {
    String target = pickPlaylist(report);
    if (target == null) {
      return report.withExtra(List.of(), List.of("--watch: no live media playlist to watch (the stream is VOD or no "
          + "media playlist could be fetched)."), null);
    }
    List<PlaylistReport> live = report.playlists().stream().filter(LiveWatcher::live)
        .filter(distinct(new HashSet<>(List.of(target)))).toList();
    List<PlaylistReport> all = live.stream().limit(MAX_PLAYLISTS - 1).toList();
    ExecutorService pool = Executors.newFixedThreadPool(all.size() + 1, r -> {
      Thread t = new Thread(r, "watch");
      t.setDaemon(true);
      return t;
    });
    boolean interrupted = false;
    try {
      progress.accept("Watching " + target + (all.isEmpty() ? "" : " and " + all.size() + " more") + " for " + duration.toSeconds()
          + "s");
      List<Future<Result>> others = new ArrayList<>();
      Pace pace = new Pace();
      for (PlaylistReport p : all) {
        others.add(pool.submit(() -> watch(URI.create(p.uri()), duration, pace, name(p))));
      }
      Result main = watch(URI.create(target), duration, pace, name(of(report, target)));
      List<Finding> findings = new ArrayList<>(main.findings());
      List<AnalysisReport.WatchSummary> summaries = new ArrayList<>();
      for (int i = 0; i < all.size(); i++) {
        Result r = null;
        while (r == null) {
          try {
            r = others.get(i).get();
          } catch (InterruptedException e) { // the others then return what they have so far, like the first one
            interrupted = true;
            pool.shutdownNow();
          }
        }
        // One ENDLIST is news. The same in each of the others is not.
        findings.addAll(r.findings().stream().filter(f -> !f.code().equals("STREAM_ENDED") || !main.summary().ended()).toList());
        summaries.add(r.summary());
      }
      List<String> notes = new ArrayList<>(List.of(main.note()));
      if (!all.isEmpty()) {
        notes.add(all.size() == 1 ? "The other live playlist was watched at the same time." : "The other " + all.size()
            + " live playlists were watched at the same time.");
      }
      if (live.size() > all.size()) {
        notes.add((live.size() - all.size()) + " more live playlists were not watched, because " + MAX_PLAYLISTS + " at a time are the limit.");
      }
      return report.withExtra(Analyzer.mergeRepeats(findings), notes, main.summary().with(summaries));
    } catch (ExecutionException e) {
      throw new IllegalStateException(e.getCause());
    } finally {
      pool.shutdownNow();
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private static PlaylistReport of(AnalysisReport report, String uri) {
    return report.playlists().stream().filter(p -> uri.equals(p.uri())).findFirst().orElseThrow();
  }

  private static Predicate<PlaylistReport> distinct(Set<String> seen) {
    return p -> seen.add(p.uri());
  }

  private static boolean live(PlaylistReport p) {
    return "media".equals(p.type()) && Boolean.TRUE.equals(p.live()) && p.uri() != null && !p.role().equals("iframe");
  }

  private static String name(PlaylistReport p) {
    return p.label() == null || p.label().isBlank() ? "the " + p.role() + " playlist" : p.label();
  }

  /**
   * Checks the reloads of a player that were recorded.
   *
   * @param loads at least one load of the same live playlist, in the order of the answers
   */
  public static Result replay(URI uri, List<Recording.Exchange> loads) {
    Iterator<Recording.Exchange> next = loads.iterator();
    long[] clock = {loads.get(0).answered().toEpochMilli()};
    Fetcher player = (u, range, max) -> {
      if (!next.hasNext()) {
        throw new NotRecordedException(u);
      }
      Recording.Exchange e = next.next();
      clock[0] = e.answered().toEpochMilli();
      if (e.error() != null) {
        throw new FetchException(u, e.error(), null, null);
      }
      return e.response();
    };
    return new LiveWatcher(player, null, ms -> { }, () -> clock[0], next::hasNext).watch(uri, Duration.ZERO);
  }

  /** Outcome of watching one playlist. */
  public record Result(List<Finding> findings, AnalysisReport.WatchSummary summary, String note) {}

  public Result watch(URI uri, Duration duration) {
    progress.accept("Watching " + uri + " for " + duration.toSeconds() + "s");
    return watch(uri, duration, new Pace(), "the stream");
  }

  private Result watch(URI uri, Duration duration, Pace pace, String name) {
    String source = uri.toString();
    long start = clockMillis.getAsLong();
    long deadline = start + duration.toMillis();
    LiveTrack track = new LiveTrack(source, start);
    int reloads = 0;
    int failed = 0;
    LiveTrack.Next next = null; // what to wait for in the next reload, or null to reload at intervals
    boolean blockingWorks = true;
    int blocking = 0;

    int told = 0;
    while (true) {
      Playlist cur = null;
      LiveTrack.Next asked = next;
      next = null;
      long requested = clockMillis.getAsLong();
      try {
        Response resp = fetcher.get(asked == null ? uri : asked.addTo(uri));
        reloads++;
        blocking += asked == null ? 0 : 1;
        if (resp.ok()) {
          cur = PlaylistParser.parse(resp.text(), resp.finalUri());
        } else {
          failed++;
          // After three target durations without news, 503 is the right answer.
          boolean stalled = resp.status() == 503 && track.last() != null
              && LiveTrack.stalled(track.last(), clockMillis.getAsLong() - requested + 1);
          if (asked != null && !stalled) {
            blockingWorks = false;
            track.findings().add(new Finding(Severity.ERROR, "BLOCKING_RELOAD_FAILED", "The playlist has CAN-BLOCK-RELOAD=YES, "
                + "but a blocking reload (for " + asked + ") returned HTTP " + resp.status() + ". Low-latency players "
                + "can't follow the stream.", source, null, "RFC 8216bis, EXT-X-SERVER-CONTROL"));
          }
        }
      } catch (FetchException e) {
        reloads++;
        failed++;
      }
      long now = clockMillis.getAsLong();

      boolean over = false;
      if (cur != null) {
        over = !track.load(cur, now);
        if (!over && cur.isMedia() && cur.skippedSegments() == 0) {
          if (asked != null && cur.startsWithExtM3u() && !asked.isIn(cur)) {
            blockingWorks = false;
            track.findings().add(new Finding(Severity.ERROR, "BLOCKING_RELOAD_IGNORED", "The playlist has CAN-BLOCK-RELOAD=YES, "
                + "but the server answered a blocking reload for " + asked + " after "
                + (now - requested) + " ms with a playlist that doesn't have it yet. It must wait until it does.",
                source, null, "RFC 8216bis, EXT-X-SERVER-CONTROL"));
          }
          if (more == null && blockingWorks && cur.first("EXT-X-SERVER-CONTROL").filter(t ->
              "YES".equals(t.attributes().getOrNull("CAN-BLOCK-RELOAD"))).isPresent()) {
            next = LiveTrack.Next.after(cur);
          }
        }
      }

      if (more != null) {
        if (over || !more.getAsBoolean()) {
          break;
        }
        continue;
      }
      Finding behind = cur != null && cur.isMedia() ? pace.loaded(track.progress(name)) : null;
      if (behind != null) {
        track.findings().add(behind);
      }
      // Watching can take hours, and nobody wants to wait for the report to hear about it.
      for (; told < track.findings().size(); told++) {
        Finding f = track.findings().get(told);
        progress.accept(TIME.format(Instant.ofEpochMilli(now)) + " " + f.severity() + " " + f.code() + ", " + name + ": " + f.message());
      }
      long remaining = deadline - clockMillis.getAsLong();
      if (over || remaining <= 0) {
        break;
      }
      long wait = next != null ? BLOCKING_PAUSE_MILLIS : track.pause(cur == null);
      try {
        sleeper.sleep(Math.min(wait, remaining));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      }
    }

    List<Finding> findings = new ArrayList<>(track.findings());
    if (failed > 0) {
      findings.add(new Finding(Severity.WARNING, "PLAYLIST_RELOAD_FAILED", failed + " of " + reloads
          + " reloads failed.", source, null, null));
    }
    if (track.notLive()) {
      findings.add(new Finding(Severity.INFO, "WATCH_NOT_LIVE", "The playlist has EXT-X-ENDLIST, so there was "
          + "nothing to watch.", source, null, null));
    }
    double seconds = (clockMillis.getAsLong() - start) / 1000.0;
    Long firstSeq = track.firstSequence();
    Long lastSeq = track.lastSequence();
    Double avg = track.averageUpdate();
    AnalysisReport.WatchSummary summary = new AnalysisReport.WatchSummary(source, seconds, reloads, failed, track.newSegments(),
        firstSeq, lastSeq, avg, track.ended(), Math.round(track.newSeconds() * 1000) / 1000.0, null);
    String note = String.format("Watched %s for %.0fs: %d reloads%s, %d new segment(s)%s%s.", source, seconds, reloads,
        blocking > 0 ? " (" + blocking + " blocking)" : "", track.newSegments(),
        firstSeq != null && lastSeq != null ? ", media sequence " + firstSeq + " -> " + lastSeq : "",
        avg != null ? String.format(", updated every %.1fs on average", avg) : "");
    return new Result(findings, summary, note);
  }

  /** The media playlist to watch: the input itself, or the first live variant of a master playlist. */
  static String pickPlaylist(AnalysisReport report) {
    for (PlaylistReport p : report.playlists()) {
      if ("media".equals(p.type()) && Boolean.TRUE.equals(p.live()) && p.uri() != null
          && (p.role().equals("media") || p.role().equals("variant"))) {
        return p.uri();
      }
    }
    return null;
  }
}
