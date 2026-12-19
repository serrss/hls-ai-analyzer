package ai.hlsanalyzer.validate;

import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * One problem found in a stream.
 *
 * @param severity  how serious it is
 * @param code      stable machine-readable identifier, e.g. {@code EXTINF_EXCEEDS_TARGET}
 * @param message   human-readable explanation
 * @param source    the playlist or segment URI the finding is about
 * @param line      1-based line in {@code source}, when it applies to a line
 * @param reference spec section, e.g. {@code RFC 8216 §4.3.3.1}
 * @param alsoIn    other sources with the same problem, when several findings were merged into this one
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Finding(Severity severity, String code, String message, String source, Integer line, String reference,
                      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> alsoIn) {

  /** Messages quote the playlist, and a hostile one can have an attribute name of a megabyte. */
  private static final int MAX_MESSAGE = 2_000;
  /** Room for what {@link #mergedFor} adds, so that a shortened message isn't shortened again. */
  private static final int SLACK = 200;

  public Finding {
    alsoIn = alsoIn == null ? List.of() : List.copyOf(alsoIn);
    if (message != null && message.length() > MAX_MESSAGE + (alsoIn.isEmpty() ? SLACK : 2 * SLACK)) {
      message = Secrets.redact(message); // a credential that loses its end can't be recognized any more
    }
    if (message != null && message.length() > MAX_MESSAGE + (alsoIn.isEmpty() ? SLACK : 2 * SLACK)) {
      int end = Character.isHighSurrogate(message.charAt(MAX_MESSAGE - 1)) ? MAX_MESSAGE - 1 : MAX_MESSAGE;
      message = message.substring(0, end) + "… (" + (message.length() - end) + " more characters)";
    }
  }

  public Finding(Severity severity, String code, String message, String source, Integer line, String reference) {
    this(severity, code, message, source, line, reference, List.of());
  }

  /** The finding for several sources that say the same: the first is the source, the message counts the others. */
  public Finding mergedFor(List<String> sources) {
    String base = ownMessage();
    return new Finding(severity, code, sources.size() > 1
        ? base + " Also seen in " + (sources.size() - 1) + " other place(s)." : base,
        sources.get(0), line, reference, sources.subList(1, sources.size()));
  }

  /** The message without the count of other places. */
  public String ownMessage() {
    String count = " Also seen in " + alsoIn.size() + " other place(s).";
    return !alsoIn.isEmpty() && message.endsWith(count) ? message.substring(0, message.length() - count.length())
        : message;
  }

  public Finding withSource(String newSource) {
    return new Finding(severity, code, message, newSource, line, reference, alsoIn);
  }
}
