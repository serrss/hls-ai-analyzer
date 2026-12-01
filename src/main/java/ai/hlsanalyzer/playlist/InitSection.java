package ai.hlsanalyzer.playlist;

import java.net.URI;

/** An EXT-X-MAP media initialization section (RFC 8216 §4.3.2.5). */
public record InitSection(AttributeList attributes, String uri, URI resolvedUri, ByteRange byteRange, int line) {}
