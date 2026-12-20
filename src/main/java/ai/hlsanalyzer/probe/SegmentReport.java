package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.drm.Protection;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What was learned about one downloaded segment.
 *
 * @param bitrateKbps segment bytes * 8 / EXTINF duration, in kbit/s
 * @param error       why the segment could not be checked, or null
 * @param contentType the Content-Type it was served with, or null
 * @param redirectedTo the URL that really served it, or null when there was no redirect
 * @param cues the subtitles in it, or null
 * @param protection how it is encrypted, when its container says so, or null
 * @param content what it shows and how loud it is, or null when it was not decoded
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SegmentReport(long sequence, String uri, Integer httpStatus, Long bytes, Double extinf,
                            Double bitrateKbps, boolean encrypted, ProbeResult probe, String error, String contentType,
                            String redirectedTo, WebVtt.Cues cues, Protection protection, Content content) {

  public SegmentReport(long sequence, String uri, Integer httpStatus, Long bytes, Double extinf, Double bitrateKbps,
                       boolean encrypted, ProbeResult probe, String error, String contentType, String redirectedTo,
                       WebVtt.Cues cues, Protection protection) {
    this(sequence, uri, httpStatus, bytes, extinf, bitrateKbps, encrypted, probe, error, contentType, redirectedTo, cues,
        protection, null);
  }

  public SegmentReport(long sequence, String uri, Integer httpStatus, Long bytes, Double extinf, Double bitrateKbps,
                       boolean encrypted, ProbeResult probe, String error) {
    this(sequence, uri, httpStatus, bytes, extinf, bitrateKbps, encrypted, probe, error, null, null, null, null);
  }

  public SegmentReport(long sequence, String uri, Integer httpStatus, Long bytes, Double extinf, Double bitrateKbps,
                       boolean encrypted, ProbeResult probe, String error, String contentType, String redirectedTo,
                       WebVtt.Cues cues) {
    this(sequence, uri, httpStatus, bytes, extinf, bitrateKbps, encrypted, probe, error, contentType, redirectedTo, cues, null);
  }

  /** The same report with how the server delivered the segment. */
  SegmentReport servedBy(Response r) {
    return r == null ? this : new SegmentReport(sequence, uri, httpStatus, bytes, extinf, bitrateKbps, encrypted, probe, error,
        r.contentType(), r.finalUri().equals(r.requested()) ? null : r.finalUri().toString(), cues, protection, content);
  }

  SegmentReport with(WebVtt.Cues found) {
    return new SegmentReport(sequence, uri, httpStatus, bytes, extinf, bitrateKbps, encrypted, probe, error, contentType,
        redirectedTo, found, protection, content);
  }

  SegmentReport with(Protection found) {
    return new SegmentReport(sequence, uri, httpStatus, bytes, extinf, bitrateKbps, encrypted, probe, error, contentType,
        redirectedTo, cues, found, content);
  }

  SegmentReport with(Content found) {
    return new SegmentReport(sequence, uri, httpStatus, bytes, extinf, bitrateKbps, encrypted, probe, error, contentType,
        redirectedTo, cues, protection, found);
  }

  /** The same report with the credentials in its URLs hidden. */
  public SegmentReport redacted() {
    return new SegmentReport(sequence, Secrets.redact(uri), httpStatus, bytes, extinf, bitrateKbps, encrypted, probe,
        Secrets.redact(error), contentType, Secrets.redact(redirectedTo), cues, protection == null ? null : protection.redacted(), content);
  }
}
