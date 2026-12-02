package ai.hlsanalyzer.playlist;

import java.net.URI;

/** An EXT-X-I-FRAME-STREAM-INF tag (RFC 8216 §4.3.4.3). */
public record IFrameVariant(AttributeList attributes, int line, URI resolvedUri) {}
