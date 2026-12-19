package ai.hlsanalyzer.testutil;

import java.util.HexFormat;

/** Builds SCTE-35 messages with a correct length and checksum. */
public final class Splices {

  private Splices() {}

  /** A splice_insert that starts or ends an ad break. {@code seconds} may be null. */
  public static String insert(int event, boolean out, Double seconds) {
    String command = String.format("%08X7F%02X%s00010101", event, (out ? 0x80 : 0) | (seconds == null ? 0 : 0x20) | 0x5F,
        seconds == null ? "" : String.format("FE%08X", Math.round(seconds * 90_000)));
    return message(5, command, "");
  }

  /** A splice_insert that withdraws an ad break. */
  public static String cancel(int event) {
    return message(5, String.format("%08XFF", event), "");
  }

  /** A time_signal with any number of {@link #segmentation} descriptors. */
  public static String signal(String... descriptors) {
    return message(6, "FE00000000", String.join("", descriptors));
  }

  public static String segmentation(int event, int type, Double seconds) {
    String body = String.format("43554549%08X7F%02X%s0000%02X0101", event, seconds == null ? 0xBF : 0xFF,
        seconds == null ? "" : String.format("%010X", Math.round(seconds * 90_000)), type);
    return String.format("02%02X%s", body.length() / 2, body);
  }

  /** A splice_info_section around a command and its descriptors, both in hexadecimal digits. */
  public static String message(int type, String command, String descriptors) {
    String rest = String.format("00" + "0000000000" + "00" + "FFF%03X%02X%s%04X%s", command.length() / 2, type, command,
        descriptors.length() / 2, descriptors);
    return withChecksum(String.format("FC3%03X%s", rest.length() / 2 + 4, rest));
  }

  public static String withChecksum(String hex) {
    int crc = -1;
    for (byte b : HexFormat.of().parseHex(hex)) {
      for (int bit = 7; bit >= 0; bit--) {
        boolean xor = crc < 0 ^ (b >> bit & 1) == 1;
        crc = xor ? crc << 1 ^ 0x04C11DB7 : crc << 1;
      }
    }
    return "0x" + hex + String.format("%08X", crc);
  }
}
