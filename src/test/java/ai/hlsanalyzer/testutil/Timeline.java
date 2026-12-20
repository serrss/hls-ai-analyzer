package ai.hlsanalyzer.testutil;

import java.util.Comparator;
import java.util.PriorityQueue;

/**
 * One clock for several threads. It stands still while one of them works, and when all of them sleep it jumps to the moment when
 * the first one wakes up. So minutes pass in milliseconds, only one thread runs at a time, and each run is the same.
 */
public final class Timeline {

  private record Sleeper(long until, long order) {}

  private final PriorityQueue<Sleeper> sleeping = new PriorityQueue<>(Comparator.comparingLong(Sleeper::until).thenComparing(Sleeper::order));
  private final long end;
  private int working;
  private long now;
  private long order;

  /**
   * @param threads how many threads use this clock
   * @param end     in milliseconds. Nobody sleeps longer, because the threads are done then and don't come back
   */
  public Timeline(int threads, long end) {
    this.working = threads;
    this.end = end;
  }

  public synchronized long now() {
    return now;
  }

  public synchronized void sleep(long millis) throws InterruptedException {
    Sleeper me = new Sleeper(Math.min(end, now + millis), order++);
    sleeping.add(me);
    working--;
    next();
    while (sleeping.contains(me)) {
      wait();
    }
  }

  /** The thread that calls it works on, but doesn't sleep again. The others don't wait for it. */
  public synchronized void leave() {
    working--;
    next();
  }

  private void next() {
    while (!sleeping.isEmpty() && (working <= 0 || now >= end)) {
      now = sleeping.poll().until();
      working++;
    }
    notifyAll();
  }
}
