package ai.hlsanalyzer.playlist;

import java.net.URI;

/**
 * An EXT-X-MAP media initialization section (RFC 8216 §4.3.2.5).
 *
 * @param key the EXT-X-KEY in effect where the EXT-X-MAP appears (the init section may be encrypted), or null
 */
public record InitSection(AttributeList attributes, String uri, URI resolvedUri, ByteRange byteRange, int line,
                          Key key) {

  public InitSection(AttributeList attributes, String uri, URI resolvedUri, ByteRange byteRange, int line) {
    this(attributes, uri, resolvedUri, byteRange, line, null);
  }

  public boolean encrypted() {
    return key != null && !"NONE".equals(key.method());
  }
}
