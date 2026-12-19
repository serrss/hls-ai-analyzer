package ai.hlsanalyzer.fetch;

import java.net.URI;

/** A recording doesn't have this resource, because the player didn't ask for it. That isn't a problem of the stream. */
public final class NotRecordedException extends FetchException {

  public NotRecordedException(URI uri) {
    super(uri, "not in the recording", null, null);
  }
}
