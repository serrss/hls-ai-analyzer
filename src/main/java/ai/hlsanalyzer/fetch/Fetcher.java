package ai.hlsanalyzer.fetch;

import java.net.URI;
import java.time.Instant;
import java.util.List;

/** Fetches playlists and segments. */
public interface Fetcher {

  /**
   * Fetches {@code uri}. Non-2xx responses are returned, not thrown, so callers can report them;
   * only transport failures (DNS, timeout, refused connection, unreadable file) throw.
   *
   * @param range    HTTP Range header value such as {@code bytes=0-999}, or null
   * @param maxBytes stop reading after this many bytes
   */
  Response get(URI uri, String range, long maxBytes) throws FetchException;

  default Response get(URI uri) throws FetchException {
    return get(uri, null, 16L * 1024 * 1024);
  }

  /** Whether it makes sense to ask for this. A recording only has what the player asked for. */
  default boolean has(URI uri, String range) {
    return true;
  }

  /**
   * Whether everything comes from a recording. Then playlists were loaded when the player needed them, not all at about
   * the same time.
   */
  default boolean isRecorded() {
    return false;
  }

  /** The known versions of a playlist that changes. Only a recording has more than the current one. */
  default List<Response> versions(URI uri) {
    return List.of();
  }

  /** Whether the server compresses {@code uri} for a client that accepts gzip, or null when that can't be told. */
  default Boolean compresses(URI uri) throws FetchException {
    return null;
  }

  /** How many bytes {@code uri} has, without loading it, or null when the server doesn't say. */
  default Long size(URI uri) throws FetchException {
    return null;
  }

  /**
   * How the server answers a web page on another site, without loading the content.
   *
   * @param origin of the page, such as {@code https://www.example.com}, or null for a request that isn't from a page
   * @return null when that can't be told, such as for a file or a recording
   */
  default CrossOrigin crossOrigin(URI uri, String range, String origin) throws FetchException {
    return null;
  }

  /** The time to compare expiry dates with. */
  default Instant now() {
    return Instant.now();
  }

  /** Whether requests to {@code uri} carry headers that other people don't have ({@code --header}). */
  default boolean sendsOwnHeadersTo(URI uri) {
    return false;
  }

  /** Whether such headers were sent to get {@code r}, before or after a redirect. */
  default boolean sentOwnHeaders(Response r) {
    return sendsOwnHeadersTo(r.requested()) || sendsOwnHeadersTo(r.finalUri());
  }
}
