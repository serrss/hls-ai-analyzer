package ai.hlsanalyzer.playlist;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An EXT-X-BYTERANGE / BYTERANGE value: {@code length[@offset]} (RFC 8216 §4.3.2.2).
 *
 * @param length      number of bytes
 * @param offset      explicit offset, or null when it continues from the previous sub-range
 * @param resolvedOffset the effective offset once a missing offset is filled in from the previous
 *                    segment; null when it cannot be determined
 */
public record ByteRange(long length, Long offset, Long resolvedOffset, String raw) {

  private static final Pattern FORMAT = Pattern.compile("(\\d{1,19})(?:@(\\d{1,19}))?");

  public static Optional<ByteRange> parse(String raw) {
    if (raw == null) {
      return Optional.empty();
    }
    Matcher m = FORMAT.matcher(Text.trim(raw));
    if (!m.matches()) {
      return Optional.empty();
    }
    try {
      long length = Long.parseLong(m.group(1));
      Long offset = m.group(2) == null ? null : Long.parseLong(m.group(2));
      return Optional.of(new ByteRange(length, offset, offset, raw));
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
  }

  public ByteRange withResolvedOffset(Long resolved) {
    return new ByteRange(length, offset, resolved, raw);
  }

  /** HTTP Range header value, or null when the offset is unknown. */
  public String httpRange() {
    if (resolvedOffset == null) {
      return null;
    }
    return "bytes=" + resolvedOffset + "-" + (resolvedOffset + length - 1);
  }
}
