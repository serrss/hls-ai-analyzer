package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Recording;
import ai.hlsanalyzer.playlist.Uris;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * One stream in a recording.
 *
 * @param others the other streams in it
 */
public record RecordedStream(Recording recording, URI uri, List<URI> others) {

  private static final int MAX_OTHERS = 5;

  public static boolean isRecording(URI input) {
    return "file".equalsIgnoreCase(input.getScheme()) && input.getPath() != null
        && input.getPath().toLowerCase(Locale.ROOT).endsWith(".har");
  }

  /**
   * Opens the stream with {@code text} in its URL, or the one with the most requests that isn't an ad in another one.
   *
   * @throws IOException    when the file can't be read or isn't a recording
   * @throws FetchException when the stream isn't in it
   */
  public static RecordedStream open(URI file, String text) throws IOException, FetchException {
    Path path;
    try {
      path = Path.of(file);
    } catch (IllegalArgumentException | FileSystemNotFoundException e) {
      throw new IOException("give the path of the file instead of this URL", e);
    }
    Recording recording = Recording.read(path);
    List<URI> streams = RecordingChecker.streams(recording).stream().map(RecordingChecker.Stream::uri).toList();
    if (streams.isEmpty()) {
      throw new FetchException(file, noStream(recording), null, null);
    }
    URI chosen = streams.stream().filter(s -> text == null || s.toString().contains(text)).findFirst().orElseThrow(
        () -> new FetchException(file, "no stream in the recording has this text in its URL", null, null));
    RecordingChecker.usedLoad(recording, chosen).ifPresent(recording::prefer);
    return new RecordedStream(recording, chosen, streams.stream().filter(s -> !s.equals(chosen)).toList());
  }

  private static String noStream(Recording recording) {
    if (recording.unsupportedPlaylist() != null) {
      return "the address of the playlist in the recording isn't valid: " + recording.unsupportedPlaylist();
    }
    return recording.exchanges().stream().filter(e -> e.failed() && e.uri().getPath() != null
            && e.uri().getPath().toLowerCase(Locale.ROOT).endsWith(".m3u8")).findFirst()
        .map(e -> "the player never got the playlist " + e.uri() + ": " + (e.error() != null ? e.error()
            : "HTTP " + e.response().status()))
        .orElse("there is no HLS playlist in the recording. Export it with the content of the responses, and start "
            + "recording before the player starts");
  }

  /** Adds what the recording shows about the stream to its report. */
  public AnalysisReport check(AnalysisReport report) {
    AnalysisReport r = RecordingChecker.check(recording, uri, report);
    Set<String> checked = report.playlists().stream().map(p -> Uris.resolve(null, p.uri())).filter(Objects::nonNull)
        .map(Recording::key).collect(Collectors.toSet());
    List<URI> left = others.stream().filter(u -> !checked.contains(Recording.key(u))).toList(); // ads are checked with their stream
    return left.isEmpty() ? r : r.withExtra(List.of(), List.of("The recording also has " + left.size()
        + " other stream(s); --stream TEXT checks one of them: " + left.stream().limit(MAX_OTHERS).map(URI::toString)
        .collect(Collectors.joining(", ")) + (left.size() > MAX_OTHERS ? ", …" : "") + "."), null);
  }
}
