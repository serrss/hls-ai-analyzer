package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.PlaylistValidator;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Reloads a live media playlist for a while and checks that it changes the way RFC 8216 §6.2.2
 * allows: segments are only appended at the end and removed from the start, existing segments keep
 * their URI and duration, sequence numbers never go backwards, and the target duration stays put.
 */
public final class LiveWatcher {

  /** Sleeps; replaceable in tests. */
  public interface Sleeper {
    void sleep(long millis) throws InterruptedException;
  }

  private static final double STALL_FACTOR = 3.0;

  private final Fetcher fetcher;
  private final Consumer<String> progress;
  private final Sleeper sleeper;
  private final LongSupplier clockMillis;

  public LiveWatcher(Fetcher fetcher, Consumer<String> progress) {
    this(fetcher, progress, Thread::sleep, System::currentTimeMillis);
  }

  public LiveWatcher(Fetcher fetcher, Consumer<String> progress, Sleeper sleeper, LongSupplier clockMillis) {
    this.fetcher = fetcher;
    this.progress = progress == null ? s -> { } : progress;
    this.sleeper = sleeper;
    this.clockMillis = clockMillis;
  }

  /** Watches the live media playlist behind {@code report} and returns the report with what was found. */
  public AnalysisReport watch(AnalysisReport report, Duration duration) {
    String target = pickPlaylist(report);
    if (target == null) {
      return report.withExtra(List.of(), List.of("--watch: no live media playlist to watch (the stream is VOD or no "
          + "media playlist could be fetched)."), null);
    }
    Result r = watch(URI.create(target), duration);
    return report.withExtra(r.findings(), List.of(r.note()), r.summary());
  }

  /** Outcome of watching one playlist. */
  public record Result(List<Finding> findings, AnalysisReport.WatchSummary summary, String note) {}

  public Result watch(URI uri, Duration duration) {
    List<Finding> findings = new ArrayList<>();
    Set<String> reported = new HashSet<>();
    String source = uri.toString();
    long start = clockMillis.getAsLong();
    long deadline = start + duration.toMillis();

    Playlist prev = null;
    int reloads = 0;
    int failed = 0;
    int newSegments = 0;
    Long firstSeq = null;
    Long lastSeq = null;
    long lastChange = start;
    long lastNewSegment = start;
    List<Long> updateGaps = new ArrayList<>();
    boolean ended = false;
    boolean notLive = false;
    boolean stallReported = false;
    Set<String> initialFindingKeys = null;

    progress.accept("Watching " + uri + " for " + duration.toSeconds() + "s");
    while (true) {
      long now = clockMillis.getAsLong();
      Playlist cur = null;
      boolean changedThisRound = false;
      try {
        Response resp = fetcher.get(uri);
        reloads++;
        if (resp.ok()) {
          cur = PlaylistParser.parse(resp.text(), resp.finalUri());
        } else {
          failed++;
        }
      } catch (FetchException e) {
        reloads++;
        failed++;
      }

      if (cur != null && cur.isMedia()) {
        if (prev == null && cur.hasEndList()) {
          notLive = true; // VOD from the first load: nothing to watch
          prev = cur;
          break;
        }
        // RFC 8216 §6.3.4: a first load, or a reload that changed, waits a full target duration.
        changedThisRound = prev == null || !sameContent(prev, cur);
        if (firstSeq == null) {
          firstSeq = cur.mediaSequence();
        }
        lastSeq = cur.mediaSequence();
        // New validator findings that were not present at the start.
        Set<String> keys = new HashSet<>();
        for (Finding f : PlaylistValidator.validate(cur)) {
          String key = f.code() + "|" + f.message();
          keys.add(key);
          if (initialFindingKeys != null && !initialFindingKeys.contains(key) && reported.add("validator|" + f.code())) {
            findings.add(new Finding(f.severity(), f.code(), "Appeared while watching: " + f.message(), source,
                f.line(), f.reference()));
          }
        }
        if (initialFindingKeys == null) {
          initialFindingKeys = keys;
        }

        if (prev != null) {
          int appended = compare(prev, cur, source, findings, reported);
          if (appended > 0) {
            newSegments += appended;
            lastNewSegment = now;
          }
          if (!sameContent(prev, cur)) {
            updateGaps.add(now - lastChange);
            lastChange = now;
          }
        }
        if (cur.hasEndList()) {
          ended = true;
          findings.add(new Finding(Severity.INFO, "STREAM_ENDED", "EXT-X-ENDLIST appeared while watching; the stream "
              + "ended.", source, null, "RFC 8216 §4.3.3.4"));
          prev = cur;
          break;
        }
        Long td = cur.targetDuration();
        if (!stallReported && td != null && now - lastNewSegment > STALL_FACTOR * td * 1000) {
          stallReported = true;
          findings.add(new Finding(Severity.WARNING, "STREAM_STALLED", String.format("No new segment for %.0fs "
              + "(more than %.0f x the %ds target duration).", (now - lastNewSegment) / 1000.0, STALL_FACTOR, td),
              source, null, null));
        }
        prev = cur;
      }

      long remaining = deadline - clockMillis.getAsLong();
      if (remaining <= 0) {
        break;
      }
      // RFC 8216 §6.3.4: after a first load or a change, wait one target duration; when the
      // playlist hasn't changed (or couldn't be loaded), retry after half of it.
      long td = prev != null && prev.targetDuration() != null ? prev.targetDuration() : 6;
      long wait = Math.max(1000, changedThisRound ? td * 1000 : td * 500);
      try {
        sleeper.sleep(Math.min(wait, remaining));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      }
    }

    if (failed > 0) {
      findings.add(new Finding(Severity.WARNING, "PLAYLIST_RELOAD_FAILED", failed + " of " + reloads
          + " reloads failed.", source, null, null));
    }
    if (notLive) {
      findings.add(new Finding(Severity.INFO, "WATCH_NOT_LIVE", "The playlist has EXT-X-ENDLIST, so there was "
          + "nothing to watch.", source, null, null));
    }
    double seconds = (clockMillis.getAsLong() - start) / 1000.0;
    Double avg = updateGaps.isEmpty() ? null : updateGaps.stream().mapToLong(Long::longValue).average().orElse(0) / 1000.0;
    AnalysisReport.WatchSummary summary = new AnalysisReport.WatchSummary(source, seconds, reloads, failed, newSegments,
        firstSeq, lastSeq, avg, ended);
    String note = String.format("Watched %s for %.0fs: %d reloads, %d new segment(s)%s%s.", source, seconds, reloads,
        newSegments, firstSeq != null && lastSeq != null ? ", media sequence " + firstSeq + " -> " + lastSeq : "",
        avg != null ? String.format(", updated every %.1fs on average", avg) : "");
    return new Result(findings, summary, note);
  }

  /** Compares two snapshots; returns how many segments were appended. */
  static int compare(Playlist prev, Playlist cur, String source, List<Finding> findings, Set<String> reported) {
    long prevFirst = prev.mediaSequence();
    long curFirst = cur.mediaSequence();
    if (curFirst < prevFirst) {
      once(findings, reported, "MEDIA_SEQUENCE_REGRESSED", new Finding(Severity.ERROR, "MEDIA_SEQUENCE_REGRESSED",
          "EXT-X-MEDIA-SEQUENCE went backwards from " + prevFirst + " to " + curFirst + ".", source, null,
          "RFC 8216 §6.2.2"));
      return 0;
    }
    if (prev.targetDuration() != null && cur.targetDuration() != null
        && !prev.targetDuration().equals(cur.targetDuration())) {
      once(findings, reported, "TARGETDURATION_CHANGED", new Finding(Severity.ERROR, "TARGETDURATION_CHANGED",
          "EXT-X-TARGETDURATION changed from " + prev.targetDuration() + " to " + cur.targetDuration()
              + " in a live playlist.", source, null, "RFC 8216 §6.2.2"));
    }

    Map<Long, MediaSegment> before = new HashMap<>();
    prev.segments().forEach(s -> before.put(s.sequence(), s));
    long prevLast = prev.segments().isEmpty() ? prevFirst - 1 : prev.segments().get(prev.segments().size() - 1).sequence();
    long curLast = cur.segments().isEmpty() ? curFirst - 1 : cur.segments().get(cur.segments().size() - 1).sequence();

    for (MediaSegment s : cur.segments()) {
      MediaSegment old = before.get(s.sequence());
      if (old == null) {
        continue;
      }
      boolean uriChanged = !old.uri().equals(s.uri());
      boolean durationChanged = old.duration() != null && s.duration() != null
          && Math.abs(old.duration() - s.duration()) > 0.0005;
      if (uriChanged || durationChanged) {
        once(findings, reported, "SEGMENT_CHANGED", new Finding(Severity.ERROR, "SEGMENT_CHANGED", "Segment with media "
            + "sequence " + s.sequence() + " changed between reloads (" + (uriChanged ? old.uri() + " -> " + s.uri()
            : old.duration() + "s -> " + s.duration() + "s") + "); published segments must not change.", source,
            s.line(), "RFC 8216 §6.2.2"));
      }
    }
    // Segments may only disappear from the start. Sequence numbers are positional, so a removal from
    // the middle is found by segment identity (URI + byte range): a segment of the previous snapshot
    // that is gone while an earlier and a later one are both still there.
    Set<String> curIds = new HashSet<>();
    cur.segments().forEach(s -> curIds.add(identity(s)));
    List<MediaSegment> ps = prev.segments();
    int firstPresent = -1;
    int lastPresent = -1;
    for (int i = 0; i < ps.size(); i++) {
      if (curIds.contains(identity(ps.get(i)))) {
        if (firstPresent < 0) {
          firstPresent = i;
        }
        lastPresent = i;
      }
    }
    for (int i = firstPresent + 1; firstPresent >= 0 && i < lastPresent; i++) {
      if (!curIds.contains(identity(ps.get(i)))) {
        once(findings, reported, "SEGMENT_REMOVED_OUT_OF_ORDER", new Finding(Severity.ERROR,
            "SEGMENT_REMOVED_OUT_OF_ORDER", "Segment " + ps.get(i).uri() + " (media sequence " + ps.get(i).sequence()
            + ") disappeared from the middle of the playlist; segments may only be removed from the start.", source,
            null, "RFC 8216 §6.2.2"));
        break;
      }
    }
    if (curLast < prevLast && !cur.hasEndList()) {
      once(findings, reported, "SEGMENTS_REMOVED_FROM_END", new Finding(Severity.ERROR, "SEGMENTS_REMOVED_FROM_END",
          "The playlist got shorter at the end (last sequence " + prevLast + " -> " + curLast + ").", source, null,
          "RFC 8216 §6.2.2"));
    }

    // EXT-X-DISCONTINUITY-SEQUENCE must grow by the number of discontinuities removed (§4.3.3.3, §6.2.2).
    if (curFirst <= prevLast + 1) {
      long removedDiscontinuities = prev.segments().stream()
          .filter(s -> s.sequence() < curFirst && s.discontinuity()).count();
      long expected = prev.discontinuitySequence() + removedDiscontinuities;
      if (cur.discontinuitySequence() < prev.discontinuitySequence()) {
        once(findings, reported, "DISCONTINUITY_SEQUENCE_REGRESSED", new Finding(Severity.ERROR,
            "DISCONTINUITY_SEQUENCE_REGRESSED", "EXT-X-DISCONTINUITY-SEQUENCE went backwards from "
            + prev.discontinuitySequence() + " to " + cur.discontinuitySequence() + ".", source, null,
            "RFC 8216 §4.3.3.3"));
      } else if (cur.discontinuitySequence() != expected) {
        once(findings, reported, "DISCONTINUITY_SEQUENCE_WRONG", new Finding(Severity.ERROR,
            "DISCONTINUITY_SEQUENCE_WRONG", "EXT-X-DISCONTINUITY-SEQUENCE is " + cur.discontinuitySequence()
            + " but " + removedDiscontinuities + " discontinuity tag(s) were removed since it was "
            + prev.discontinuitySequence() + ", so it should be " + expected + ".", source, null,
            "RFC 8216 §4.3.3.3"));
      }
    }
    return (int) Math.min(Integer.MAX_VALUE, Math.max(0, curLast - prevLast));
  }

  private static String identity(MediaSegment s) {
    return s.uri() + "|" + (s.byteRange() == null ? "" : s.byteRange().raw());
  }

  private static boolean sameContent(Playlist a, Playlist b) {
    return a.lines().equals(b.lines());
  }

  private static void once(List<Finding> findings, Set<String> reported, String key, Finding f) {
    if (reported.add(key)) {
      findings.add(f);
    }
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
