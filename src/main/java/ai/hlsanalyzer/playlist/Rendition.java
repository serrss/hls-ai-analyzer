package ai.hlsanalyzer.playlist;

import java.net.URI;

/** An EXT-X-MEDIA rendition (RFC 8216 §4.3.4.1). {@code resolvedUri} is null when it has no URI. */
public record Rendition(AttributeList attributes, int line, URI resolvedUri) {

  public String type() {
    return attributes.getOrNull("TYPE");
  }

  public String groupId() {
    return attributes.getOrNull("GROUP-ID");
  }

  public String name() {
    return attributes.getOrNull("NAME");
  }
}
