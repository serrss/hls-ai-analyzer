package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Segments with nothing but audio frames: AAC with ADTS headers, MP3, AC-3 or E-AC-3 (RFC 8216 §3.4). */
final class PackedAudio {

  static final String OWNER = "com.apple.streaming.transportStreamTimestamp";
  private static final String HLS = "RFC 8216 §3.4";

  private PackedAudio() {}

  /** Whether a segment begins with an ID3 tag or an audio frame. */
  static boolean looksLike(byte[] b) {
    return b.length >= 10 && (id3(b, 0) || adts(b, 0) || (b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0 && (b[1] & 0x06) != 0
        || b[0] == 0x0B && b[1] == 0x77);
  }

  static List<Finding> check(byte[] b, String uri) {
    List<Finding> out = new ArrayList<>();
    int at = 0;
    byte[] time = null;
    while (id3(b, at)) {
      int end = at + 10 + synchsafe(b, at + 6);
      time = time == null ? timestamp(b, at, Math.min(end, b.length)) : time;
      at = end + ((b[at + 5] & 0x10) != 0 ? 10 : 0); // a footer
    }
    if (time == null) {
      out.add(new Finding(Severity.WARNING, "AUDIO_TIMESTAMP_MISSING", "The audio segment doesn't begin with an ID3 tag that says when it "
          + "plays (" + OWNER + "). Players can't match it with the video, and shouldn't play it.", uri, null, HLS));
    } else if (time.length != 8 || time[0] != 0 || time[1] != 0 || time[2] != 0 || (time[3] & 0xFE) != 0) {
      out.add(new Finding(Severity.ERROR, "AUDIO_TIMESTAMP_INVALID", "The timestamp in the ID3 tag of the audio segment "
          + (time.length != 8 ? "has " + time.length + " bytes instead of 8" : "has more than 33 bits") + ".", uri, null, HLS));
    }
    if (adts(b, at)) {
      frames(b, at, uri, out);
    }
    return out;
  }

  /** ADTS frames say how long they are, so one must follow the other to the end. */
  private static void frames(byte[] b, int start, String uri, List<Finding> out) {
    int at = start;
    while (at < b.length) {
      if (id3(b, at)) {
        at += 10 + synchsafe(b, at + 6);
        continue;
      }
      int length = adts(b, at) ? (b[at + 3] & 3) << 11 | (b[at + 4] & 0xFF) << 3 | (b[at + 5] & 0xE0) >> 5 : 0;
      if (length < 7 || at + length > b.length) {
        out.add(new Finding(Severity.WARNING, "AUDIO_FRAMES_BROKEN", length >= 7 || b.length - at < 7
            ? "The audio segment ends in the middle of a frame. Listeners hear a click before the next one."
            : "After " + at + " of " + b.length + " bytes, the audio segment has something that isn't an AAC frame.", uri, null, HLS));
        return;
      }
      at += length;
    }
  }

  private static boolean adts(byte[] b, int at) {
    return at + 7 <= b.length && (b[at] & 0xFF) == 0xFF && (b[at + 1] & 0xF6) == 0xF0;
  }

  private static boolean id3(byte[] b, int at) {
    return at >= 0 && at + 10 <= b.length && b[at] == 'I' && b[at + 1] == 'D' && b[at + 2] == '3' && (b[at + 6] | b[at + 7] | b[at + 8] | b[at + 9]) >= 0;
  }

  /** What the PRIV frame of Apple has, or null without one. */
  private static byte[] timestamp(byte[] b, int tag, int end) {
    int version = b[tag + 3];
    int at = tag + 10;
    if ((b[tag + 5] & 0x40) != 0 && at + 4 <= end) { // an extended header
      at += version == 4 ? synchsafe(b, at) : 4 + u32(b, at);
    }
    while (version >= 3 && at >= tag + 10 && at <= end - 10 && b[at] != 0) {
      int length = version == 4 ? synchsafe(b, at + 4) : u32(b, at + 4);
      int from = at + 10;
      if (length < 0 || length > end - from) {
        return null;
      }
      int to = from + length;
      if (new String(b, at, 4, StandardCharsets.ISO_8859_1).equals("PRIV") && length > OWNER.length()
          && new String(b, from, OWNER.length() + 1, StandardCharsets.ISO_8859_1).equals(OWNER + "\0")) {
        return java.util.Arrays.copyOfRange(b, from + OWNER.length() + 1, to);
      }
      at = to;
    }
    return null;
  }

  private static int synchsafe(byte[] b, int at) {
    return (b[at] & 0x7F) << 21 | (b[at + 1] & 0x7F) << 14 | (b[at + 2] & 0x7F) << 7 | b[at + 3] & 0x7F;
  }

  private static int u32(byte[] b, int at) {
    return (b[at] & 0xFF) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | b[at + 3] & 0xFF;
  }
}
