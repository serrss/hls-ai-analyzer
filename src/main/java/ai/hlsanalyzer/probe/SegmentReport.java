package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What was learned about one downloaded segment.
 *
 * @param bitrateKbps segment bytes * 8 / EXTINF duration, in kbit/s
 * @param error       why the segment could not be checked, or null
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SegmentReport(long sequence, String uri, Integer httpStatus, Long bytes, Double extinf,
                            Double bitrateKbps, boolean encrypted, ProbeResult probe, String error) {

  /** The same report with the credentials in its URLs hidden. */
  public SegmentReport redacted() {
    return new SegmentReport(sequence, Secrets.redact(uri), httpStatus, bytes, extinf, bitrateKbps, encrypted, probe,
        Secrets.redact(error));
  }
}
