package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.play.Ladder;
import ai.hlsanalyzer.play.Network;
import ai.hlsanalyzer.play.Simulation;
import ai.hlsanalyzer.playlist.MediaSegment;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Plays an analyzed stream on simulated connections. Segments aren't downloaded, only their sizes are asked for. */
public final class Simulator {

  /** A server that answered none of the first requests with a size won't do it later either. */
  private static final int GIVE_UP_AFTER = 8;
  /** And one that did doesn't have to after so many in a row without one. */
  private static final int GIVE_UP_LATER = 32;

  private final Fetcher fetcher;
  private final int jobs;
  private final Consumer<String> progress;

  public Simulator(Fetcher fetcher, int jobs, Consumer<String> progress) {
    this.fetcher = fetcher;
    this.jobs = jobs;
    this.progress = progress == null ? s -> { } : progress;
  }

  /** @param playlists those of the analysis, the one to play first */
  public AnalysisReport simulate(AnalysisReport report, List<Document> playlists, List<Network> networks) {
    Ladder ladder = TextAnalysis.ladder(playlists, u -> null);
    if (!ladder.unknown().isEmpty()) {
      progress.accept("Asking for the size of " + ladder.unknown().size() + " segments");
      Map<URI, Long> sizes = sizes(ladder.unknown().stream().map(MediaSegment::resolvedUri).distinct().toList());
      ladder = TextAnalysis.ladder(playlists, sizes::get);
    }
    Simulation s = Simulation.of(ladder, networks, report.url());
    return report.withExtra(s.findings(), s.notes(), null).withSimulation(s.connections().isEmpty() ? null : s);
  }

  private Map<URI, Long> sizes(List<URI> uris) {
    Map<URI, Long> sizes = new ConcurrentHashMap<>();
    AtomicInteger failed = new AtomicInteger();
    ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(jobs, uris.size())), r -> {
      Thread t = new Thread(r, "sizes");
      t.setDaemon(true);
      return t;
    });
    try {
      for (URI uri : uris) {
        pool.execute(() -> {
          if (failed.get() >= (sizes.isEmpty() ? GIVE_UP_AFTER : GIVE_UP_LATER)) {
            return;
          }
          Long size = null;
          try {
            size = fetcher.size(uri);
          } catch (FetchException e) {
            // unknown, like an answer without a size
          }
          if (size != null && size > 0) {
            sizes.put(uri, size);
            failed.set(0);
          } else {
            failed.incrementAndGet();
          }
        });
      }
      pool.shutdown();
      pool.awaitTermination(1, TimeUnit.HOURS); // each request has its own time limit
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      pool.shutdownNow();
    }
    return sizes;
  }
}
