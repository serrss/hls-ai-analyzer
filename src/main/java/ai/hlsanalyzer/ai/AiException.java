package ai.hlsanalyzer.ai;

/** The AI step failed (network, HTTP error, refusal, or unreadable response). */
public class AiException extends Exception {
  public AiException(String message, Throwable cause) {
    super(message, cause);
  }
}
