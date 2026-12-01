package ai.hlsanalyzer.fetch;

import java.net.URI;

/** A resource could not be fetched. {@code status} is the HTTP status when there was a response. */
public class FetchException extends Exception {

  private final URI uri;
  private final Integer status;

  public FetchException(URI uri, String message, Integer status, Throwable cause) {
    super(message, cause);
    this.uri = uri;
    this.status = status;
  }

  public URI uri() {
    return uri;
  }

  public Integer status() {
    return status;
  }
}
