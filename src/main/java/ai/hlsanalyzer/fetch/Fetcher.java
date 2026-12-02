package ai.hlsanalyzer.fetch;

import java.net.URI;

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
}
