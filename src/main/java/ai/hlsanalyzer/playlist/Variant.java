package ai.hlsanalyzer.playlist;

import java.net.URI;
import java.util.Arrays;
import java.util.List;

/**
 * An EXT-X-STREAM-INF variant and the URI line that follows it.
 *
 * @param uri          URI line, or null when the tag is not followed by one
 * @param uriLine      line of the URI, or null
 * @param tagsBetween  true when other tags appear between EXT-X-STREAM-INF and its URI
 */
public record Variant(AttributeList attributes, int line, String uri, URI resolvedUri, Integer uriLine, boolean tagsBetween) {

  public Long bandwidth() {
    return attributes.integer("BANDWIDTH").orElse(null);
  }

  public Long averageBandwidth() {
    return attributes.integer("AVERAGE-BANDWIDTH").orElse(null);
  }

  public List<String> codecs() {
    return attributes.get("CODECS")
        .map(c -> Arrays.stream(c.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList())
        .orElse(List.of());
  }

  /** {width, height} or null. */
  public int[] resolution() {
    return attributes.resolution("RESOLUTION").orElse(null);
  }

  /** Short human label, e.g. "1280x720 2.5 Mbps". */
  public String label() {
    StringBuilder sb = new StringBuilder();
    int[] res = resolution();
    if (res != null) {
      sb.append(res[0]).append('x').append(res[1]).append(' ');
    }
    Long bw = bandwidth();
    if (bw != null) {
      sb.append(String.format("%.2f Mbps", bw / 1_000_000.0));
    }
    return sb.toString().trim();
  }
}
