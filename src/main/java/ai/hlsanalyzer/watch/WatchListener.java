package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import java.time.Instant;

/** Hears about a live stream while it is watched, from several threads. */
@FunctionalInterface
public interface WatchListener {

  /** Something happened, or is over. */
  void event(WatchEvent e);

  /** A playlist was loaded, or could not be. */
  default void loaded(State s) {}

  /** What the check before the watch found. */
  default void checked(AnalysisReport report) {}

  /**
   * Where one playlist is after a reload.
   *
   * @param playlist       its name, such as the resolution
   * @param reloads        how many there were, also failed ones
   * @param newSegments    how many were published since the start
   * @param newSeconds     how long they are together
   * @param mediaSequence  the first number in the last playlist, or null before the first one
   * @param targetDuration in seconds, or null when it isn't known
   * @param lastSegment    when a new segment was last seen
   * @param failing        whether the last load failed
   * @param stalled        whether new segments are overdue
   */
  record State(Instant time, String playlist, String uri, int reloads, int failedReloads, int newSegments, double newSeconds,
               Long mediaSequence, Long targetDuration, Instant lastSegment, boolean failing, boolean stalled, boolean ended) {}
}
