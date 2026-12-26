package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The playlists that the analysis has loaded, and those that a check needs besides. */
final class Loaded {

  private final Fetcher fetcher;
  private final Playlist top;
  private final Map<URI, Playlist> known = new ConcurrentHashMap<>();

  /** @param playlists those of the analysis, the one that a player opens first */
  Loaded(Fetcher fetcher, List<Document> playlists) {
    this.fetcher = fetcher;
    Document first = playlists.get(0);
    top = PlaylistParser.parse(first.text() == null ? "" : first.text(), first.uri());
    for (Document d : playlists.subList(1, playlists.size())) {
      if (d.text() != null) {
        known.putIfAbsent(d.requested(), PlaylistParser.parse(d.text(), d.uri(), top.variables()));
      }
    }
  }

  /** The playlist that a player opens. */
  Playlist top() {
    return top;
  }

  /** A playlist of this stream, or null when it can't be loaded. Other checks say so. */
  Playlist get(URI uri) {
    return get(uri, top.variables());
  }

  /** A playlist that isn't part of this stream, such as that of an ad. */
  Playlist other(URI uri) {
    return get(uri, Map.of());
  }

  private Playlist get(URI uri, Map<String, String> variables) {
    Playlist p = uri == null ? null : known.get(uri);
    if (p == null && uri != null) {
      try {
        Response r = fetcher.get(uri);
        p = r.ok() ? PlaylistParser.parse(r.text(), r.finalUri(), variables) : null;
      } catch (FetchException e) {
        return null;
      }
      if (p != null) {
        known.put(uri, p);
      }
    }
    return p;
  }
}
