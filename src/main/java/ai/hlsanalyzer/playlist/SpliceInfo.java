package ai.hlsanalyzer.playlist;

import java.util.ArrayList;
import java.util.List;

/**
 * An SCTE-35 message, the signal that broadcasters use for ad breaks. EXT-X-DATERANGE carries it as a
 * hexadecimal number. Only what can be compared with the playlist is read.
 *
 * @param command    splice_command_type: 5 is splice_insert, 6 is time_signal
 * @param checksumOk whether CRC_32 fits the rest of the message
 * @param encrypted  the command can't be read without a key
 * @param canceled   the message withdraws an earlier one
 * @param starts     the IDs of the ad breaks that it starts
 * @param ends       the IDs of the ad breaks that it ends. A time_signal can end one ad and start the next
 * @param durations  how long the started breaks are meant to last, in seconds; empty when the message doesn't say it for
 *                   each of them
 */
public record SpliceInfo(int command, boolean checksumOk, boolean encrypted, boolean canceled,
                         List<Long> starts, List<Long> ends, List<Double> durations) {

  public static final int SPLICE_INSERT = 5;
  public static final int TIME_SIGNAL = 6;

  private static final int TABLE_ID = 0xFC;
  /** Up to and including splice_command_type. */
  private static final int HEADER = 14;
  private static final int CHECKSUM = 4;
  /** Old encoders write this when they don't count the length of the command. */
  private static final int UNKNOWN_LENGTH = 0xFFF;
  private static final int SEGMENTATION = 2;
  private static final long CUEI = 0x43554549L;
  private static final double CLOCK = 90_000;

  /**
   * Reads a hexadecimal number such as {@code 0xFC30…}.
   *
   * @throws IllegalArgumentException when it isn't a complete message; the text says what is wrong
   */
  public static SpliceInfo parse(String hex) {
    if (!AttributeList.isHexSequence(hex)) {
      throw new IllegalArgumentException(hex.startsWith("/D") ? "it is Base64, not a hexadecimal number that starts with 0x"
          : "it is not a hexadecimal number that starts with 0x");
    }
    if (hex.length() % 2 != 0) {
      throw new IllegalArgumentException("it has an odd number of digits, so a part of a byte is missing");
    }
    if (hex.length() > 2 * (0xFFF + 3 + 1)) {
      throw new IllegalArgumentException("it is longer than a message can be");
    }
    byte[] bytes = new byte[hex.length() / 2 - 1];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = (byte) (Character.digit(hex.charAt(2 * i + 2), 16) << 4 | Character.digit(hex.charAt(2 * i + 3), 16));
    }
    return new Reader(bytes).message();
  }

  private static final class Reader {
    private final byte[] b;
    private int at;
    private int end;

    Reader(byte[] b) {
      this.b = b;
      this.end = b.length;
    }

    SpliceInfo message() {
      if (b.length == 0 || (b[0] & 0xFF) != TABLE_ID) {
        throw new IllegalArgumentException("it does not start with FC, as every splice_info_section does");
      }
      int length = b.length < 3 ? -1 : ((b[1] & 0x0F) << 8 | b[2] & 0xFF) + 3;
      if (length != b.length) {
        throw new IllegalArgumentException(length < 0 ? "it ends too early"
            : "it has " + b.length + " bytes, but its header says " + length);
      }
      if (length < HEADER + 2 + CHECKSUM) {
        throw new IllegalArgumentException("it is too short for a splice_info_section");
      }
      boolean checksumOk = crc(b) == 0;
      if ((b[4] & 0x80) != 0) {
        return new SpliceInfo(-1, checksumOk, true, false, List.of(), List.of(), List.of());
      }
      int commandLength = (b[11] & 0x0F) << 8 | b[12] & 0xFF;
      int command = b[13] & 0xFF;
      at = HEADER;
      end = b.length - CHECKSUM;
      List<Long> starts = new ArrayList<>();
      List<Long> ends = new ArrayList<>();
      List<Double> durations = new ArrayList<>();
      boolean canceled = false;
      if (command == SPLICE_INSERT) {
        long event = number(4);
        canceled = flag(number(1), 0x80);
        if (!canceled) {
          long flags = number(1);
          (flag(flags, 0x80) ? starts : ends).add(event); // out_of_network_indicator
          boolean immediate = flag(flags, 0x10);
          if (flag(flags, 0x40)) { // the whole program at once
            if (!immediate) {
              spliceTime();
            }
          } else {
            for (long components = number(1); components > 0; components--) {
              number(1);
              if (!immediate) {
                spliceTime();
              }
            }
          }
          long duration = flag(flags, 0x20) ? number(5) & 0x1_FFFF_FFFFL : 0;
          if (duration > 0 && !starts.isEmpty()) {
            durations.add(duration / CLOCK);
          }
          number(4); // unique_program_id, avail_num, avails_expected
        }
      } else if (command == TIME_SIGNAL) {
        spliceTime();
      }
      boolean known = command == SPLICE_INSERT || command == TIME_SIGNAL;
      if (commandLength == UNKNOWN_LENGTH) {
        if (!known) {
          return new SpliceInfo(command, checksumOk, false, false, List.of(), List.of(), List.of());
        }
      } else if (known && at != HEADER + commandLength) {
        throw new IllegalArgumentException("its command has " + (at - HEADER) + " bytes, but the header says "
            + commandLength);
      } else {
        at = HEADER;
        skip(commandLength);
      }
      int descriptors = (int) number(2);
      int last = at + descriptors;
      if (last > end) {
        throw new IllegalArgumentException("it ends before its last descriptor does");
      }
      end = last; // what may follow is stuffing
      int segmentations = 0;
      int withdrawn = 0;
      while (at < last) {
        int tag = (int) number(1);
        int length1 = (int) number(1);
        int next = at + length1;
        if (next > last) {
          throw new IllegalArgumentException("it ends before its last descriptor does");
        }
        if (tag == SEGMENTATION && command == TIME_SIGNAL && length1 >= 4 && number(4) == CUEI) {
          end = next;
          segmentations++;
          long event = number(4);
          if (flag(number(1), 0x80)) {
            withdrawn++;
          } else {
            long flags = number(1);
            if (!flag(flags, 0x80)) {
              skip((int) number(1) * 6); // components
            }
            long duration = flag(flags, 0x40) ? number(5) : 0;
            number(1); // segmentation_upid_type
            skip((int) number(1));
            int type = (int) number(1);
            if (isAdBreak(type)) {
              (type % 2 == 0 ? starts : ends).add(event);
              if (type % 2 == 0 && duration > 0) {
                durations.add(duration / CLOCK);
              }
            }
          }
          end = last;
        }
        at = next;
      }
      canceled |= withdrawn > 0 && withdrawn == segmentations;
      return new SpliceInfo(command, checksumOk, false, canceled, List.copyOf(starts), List.copyOf(ends),
          durations.size() < starts.size() ? List.of() : List.copyOf(durations));
    }

    /**
     * The segmentation types for breaks, ads, promos and placement opportunities. Even ones start, the next odd
     * one ends. Others, such as programs and chapters, don't say whether an ad break begins or ends.
     */
    private static boolean isAdBreak(int type) {
      return type == 0x22 || type == 0x23 || type >= 0x30 && type <= 0x3F || type >= 0x44 && type <= 0x47;
    }

    private void spliceTime() {
      if (flag(number(1), 0x80)) {
        number(4);
      }
    }

    private static boolean flag(long value, int mask) {
      return (value & mask) != 0;
    }

    private long number(int bytes) {
      int from = at;
      skip(bytes);
      long n = 0;
      for (int i = from; i < at; i++) {
        n = n << 8 | b[i] & 0xFF;
      }
      return n;
    }

    private void skip(int bytes) {
      if (bytes > end - at) {
        throw new IllegalArgumentException("it ends in the middle of a field");
      }
      at += bytes;
    }

    /** CRC-32 as in MPEG-2. Zero over a message that includes its own checksum. */
    private static int crc(byte[] bytes) {
      int crc = -1;
      for (byte x : bytes) {
        crc ^= x << 24;
        for (int i = 0; i < 8; i++) {
          crc = crc < 0 ? crc << 1 ^ 0x04C11DB7 : crc << 1;
        }
      }
      return crc;
    }
  }
}
