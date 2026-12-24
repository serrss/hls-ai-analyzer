package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.fetch.Recording;
import ai.hlsanalyzer.fetch.Recording.Exchange;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Uris;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

/**
 * Finds the ads and other interstitials in a recording. They belong to the stream that schedules them: in the playlist
 * itself, in the asset list of an ad server, or in a Date Range Schedule.
 */
final class RecordedInterstitials {

  /** Schedules inside of schedules, as deep as they are checked. */
  private static final int MAX_DEPTH = 3;
  /** Longer files aren't checked either. */
  private static final int MAX_BYTES = 1024 * 1024;
  private static final ObjectMapper JSON = new ObjectMapper();

  private final Recording recording;
  private final Set<URI> playlists = new HashSet<>();
  /** The asset lists and schedules that were read. */
  private final Set<URI> files = new HashSet<>();

  RecordedInterstitials(Recording recording) {
    this.recording = recording;
  }

  /** The playlists that were scheduled, whether or not the player loaded them. */
  Set<URI> playlists() {
    return playlists;
  }

  /** Adds what a media playlist schedules. */
  void add(Playlist media) {
    DateRange.of(media).forEach(r -> add(r::get, media.uri(), 0));
  }

  /** @param range gives the value of an attribute of the date range, or null */
  private void add(UnaryOperator<String> range, URI base, int depth) {
    String type = range.apply("CLASS");
    if (DateRange.INTERSTITIAL_CLASS.equals(type)) {
      addAsset(base, range.apply("X-ASSET-URI"));
      read(Uris.resolve(base, range.apply("X-ASSET-LIST")), (list, at) ->
          list.path("ASSETS").forEach(a -> addAsset(at, a.path("URI").textValue())));
    } else if (DateRange.SCHEDULE_CLASS.equals(type) && depth < MAX_DEPTH) {
      read(Uris.resolve(base, range.apply("X-URI")), (schedule, at) ->
          schedule.path("DATERANGES").forEach(r -> add(name -> r.path(name).textValue(), at, depth + 1)));
    }
  }

  /** The address must be absolute. The check of the stream reports one that isn't, and some players load it anyway. */
  private void addAsset(URI base, String address) {
    URI uri = Uris.resolve(base, address);
    if (uri != null && uri.getHost() != null) {
      playlists.add(uri);
    }
  }

  /** Reads all answers that the player got for a file: an ad server gives each request other ads. */
  private void read(URI file, BiConsumer<JsonNode, URI> reader) {
    if (file == null || file.getHost() == null || !files.add(file)) {
      return;
    }
    for (Exchange e : recording.exchanges(file)) {
      if (e.failed() || !e.hasContent() || e.response().body().length > MAX_BYTES) {
        continue;
      }
      try {
        JsonNode root = JSON.readTree(e.response().body());
        if (root != null) {
          reader.accept(root, e.response().finalUri());
        }
      } catch (IOException notJson) {
        // the check of the stream reports it
      }
    }
  }
}
