package ai.hlsanalyzer.validate;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * One problem found in a stream.
 *
 * @param severity  how serious it is
 * @param code      stable machine-readable identifier, e.g. {@code EXTINF_EXCEEDS_TARGET}
 * @param message   human-readable explanation
 * @param source    the playlist or segment URI the finding is about
 * @param line      1-based line in {@code source}, when it applies to a line
 * @param reference spec section, e.g. {@code RFC 8216 §4.3.3.1}
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Finding(Severity severity, String code, String message, String source, Integer line, String reference) {

  public Finding withSource(String newSource) {
    return new Finding(severity, code, message, newSource, line, reference);
  }
}
