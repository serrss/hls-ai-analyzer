package ai.hlsanalyzer.cli;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import ai.hlsanalyzer.watch.WatchListener;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** Everything that hears about a stream while {@code --watch} runs: {@code --events}, {@code --metrics} and {@code --webhook}. */
record Monitoring(EventLog events, MetricsFile metrics, Webhook webhook) implements AutoCloseable {

  /** @param stream the name in a list, or null when there is one stream */
  WatchListener of(String stream, String url) {
    List<WatchListener> all = Stream.of(events == null ? null : (WatchListener) events.of(stream)::accept,
        metrics == null ? null : metrics.of(stream == null ? url : stream), webhook == null ? null : webhook.of(stream)).filter(Objects::nonNull).toList();
    return new WatchListener() {
      @Override
      public void event(WatchEvent e) {
        all.forEach(l -> l.event(e));
      }

      @Override
      public void loaded(State s) {
        all.forEach(l -> l.loaded(s));
      }

      @Override
      public void checked(AnalysisReport report) {
        all.forEach(l -> l.checked(report));
      }
    };
  }

  @Override
  public void close() throws IOException {
    if (webhook != null) {
      webhook.close();
    }
    if (metrics != null) {
      metrics.close();
    }
    if (events != null) {
      events.close();
    }
  }
}
