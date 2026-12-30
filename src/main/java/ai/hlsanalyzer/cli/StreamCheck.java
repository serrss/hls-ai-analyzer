package ai.hlsanalyzer.cli;

import ai.hlsanalyzer.Version;
import ai.hlsanalyzer.analysis.AnalysisOptions;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Analyzer;
import ai.hlsanalyzer.analysis.MoreChecks;
import ai.hlsanalyzer.analysis.Simulator;
import ai.hlsanalyzer.analysis.StreamComparison;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.HttpFetcher;
import ai.hlsanalyzer.fetch.NetworkPolicy;
import ai.hlsanalyzer.fetch.RequestHeaders;
import ai.hlsanalyzer.packager.Packagers;
import ai.hlsanalyzer.play.Network;
import ai.hlsanalyzer.probe.Ffmpeg;
import ai.hlsanalyzer.probe.Ffprobe;
import ai.hlsanalyzer.probe.MediaFiles;
import ai.hlsanalyzer.probe.QualityMeter;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.report.CorrectedPlaylists;
import ai.hlsanalyzer.validate.Baseline;
import ai.hlsanalyzer.validate.IgnoreRules;
import ai.hlsanalyzer.watch.LiveWatcher;
import ai.hlsanalyzer.watch.WatchListener;
import ai.hlsanalyzer.watch.RecordedStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;

/**
 * Everything that happens to one stream, from its address to the report, except for the AI review. One stream on the command
 * line and each stream of a list ({@code --streams}) go through this.
 *
 * @param ffprobe  null when segments aren't probed
 * @param decoder  null without {@code --content}
 * @param meter    null without {@code --quality}
 * @param watchFor null without {@code --watch}
 * @param networks for {@code --simulate}, empty without it
 * @param requests how many segments the simulation asks about at the same time
 * @param more     the checks with an option of their own
 * @param packagers whose settings the report shows for what was found
 */
record StreamCheck(Duration timeout, AnalysisOptions options, SegmentChecker.Sample sample, Ffprobe ffprobe, Ffmpeg decoder,
                   QualityMeter meter, Duration watchFor, List<Network> networks, int requests, MoreChecks more, IgnoreRules ignored,
                   Packagers.Wanted packagers, Path workingDir) {

  /**
   * One stream.
   *
   * @param recorded  the recording it comes from, or null
   * @param reference the stream to compare it with, or null
   * @param fix       where corrected playlists go, or null
   * @param known     the findings of an earlier run, or null
   */
  record Target(URI uri, RecordedStream recorded, URI reference, RequestHeaders headers, Path fix, Baseline known) {}

  /** {@code --fix} couldn't write its files. */
  static final class NotWritten extends Exception {
    private static final long serialVersionUID = 1L;

    NotWritten(IOException cause) {
      super(cause);
    }

    @Override
    public synchronized IOException getCause() {
      return (IOException) super.getCause();
    }
  }

  /** @param listener gets what happens with {@code --watch}, the moment it does, or null */
  AnalysisReport run(Target t, Consumer<String> progress, WatchListener listener) throws FetchException, NotWritten, InterruptedException {
    Fetcher fetcher = t.recorded() != null ? t.recorded().recording() : fetcher(t.uri(), t.headers());
    Analyzer analyzer = analyzer(fetcher, progress);
    Analyzer other = null;
    FutureTask<AnalysisReport> reference = null;
    if (t.reference() != null) {
      // The headers only go to the host they are for, so they are sent here when both streams are there.
      Analyzer a = analyzer(fetcher(t.reference(), t.headers()), progress);
      reference = new FutureTask<>(() -> a.analyze(t.reference()));
      other = a;
      Thread both = new Thread(reference, "compare"); // at the same time, because a live stream goes on
      both.setDaemon(true);
      both.start();
    }

    AnalysisReport report = analyzer.analyze(t.uri());
    if (reference != null) {
      AnalysisReport of = result(reference); // waits for it, so this comes before its documents
      report = report.withComparison(StreamComparison.compare(other.documents(), of.without(ignored).findings(),
          analyzer.documents(), report.without(ignored).findings()));
    }
    if (t.recorded() != null) {
      report = t.recorded().check(report);
    }
    if (!networks.isEmpty()) {
      report = new Simulator(fetcher, requests, progress).simulate(report, analyzer.documents(), networks);
    }
    report = more.run(report, analyzer.documents(), fetcher, progress, t.recorded() != null);
    if (watchFor != null && t.recorded() == null) {
      if (listener != null) {
        listener.checked(report.without(ignored));
      }
      report = new LiveWatcher(fetcher, progress, listener == null ? null : new WatchListener() {
        @Override
        public void event(AnalysisReport.WatchEvent e) {
          if (!ignored.ignores(e.finding())) {
            listener.event(e);
          }
        }

        @Override
        public void loaded(State s) {
          listener.loaded(s);
        }
      }).watch(report, watchFor);
    }
    if (t.fix() != null) {
      report = corrected(report, analyzer, t.fix());
    }
    if (!t.headers().isEmpty()) {
      report = report.withExtra(List.of(), List.of("Sent with every request to " + t.headers().host() + " and no other "
          + "host: " + String.join(", ", t.headers().names()) + " (--header)."), null);
    }
    report = report.without(ignored);
    return Packagers.describe(t.known() == null ? report : report.without(t.known()), analyzer.documents(), packagers);
  }

  /**
   * file: URIs are only followed when the input itself is a local file, and a public input can't send requests to private or
   * loopback addresses.
   */
  private Fetcher fetcher(URI input, RequestHeaders headers) {
    return new HttpFetcher(timeout, "hls-analyzer/" + Version.get(), "file".equalsIgnoreCase(input.getScheme()),
        NetworkPolicy.forInput(input), headers);
  }

  private Analyzer analyzer(Fetcher fetcher, Consumer<String> progress) {
    return new Analyzer(fetcher, new SegmentChecker(fetcher, ffprobe, sample, decoder, meter == null ? null : new MediaFiles()), options, progress, meter);
  }

  private static AnalysisReport result(FutureTask<AnalysisReport> task) throws FetchException, InterruptedException {
    try {
      return task.get();
    } catch (ExecutionException e) {
      if (e.getCause() instanceof FetchException f) {
        throw f;
      }
      throw new IllegalStateException(e.getCause());
    }
  }

  private AnalysisReport corrected(AnalysisReport report, Analyzer analyzer, Path folder) throws NotWritten {
    List<AnalysisReport.Corrected> fixes;
    try {
      fixes = new CorrectedPlaylists(workingDir, folder).write(analyzer.playlists());
    } catch (IOException e) {
      throw new NotWritten(e);
    }
    int changes = fixes.stream().mapToInt(f -> f.changes().size()).sum();
    return report.withFixes(fixes, fixes.isEmpty() ? "--fix: no file was written, because no mistake here has only one sensible correction."
        : "--fix: " + changes + " line(s) corrected in " + fixes.size() + " playlist(s), written to " + folder + ". The findings "
            + "are those of the originals.");
  }
}
