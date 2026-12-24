package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The structure of an MPEG-TS segment: RFC 8216 §3.2, and what ISO/IEC 13818-1 requires of packets, tables and clocks as far as
 * players depend on it. Broadcast limits, such as a clock reference every 40 ms, mean nothing for files and aren't checked.
 */
final class TsRules {

  private static final String HLS = "RFC 8216 §3.2";
  private static final String TS = "ISO/IEC 13818-1 ";
  private static final int PACKET = 188;
  private static final int NULL_PACKET = 0x1FFF;
  private static final long WRAP = 1L << 33;
  private static final Set<Integer> VIDEO = Set.of(0x01, 0x02, 0x10, 0x1B, 0x24, 0x33, 0xDB);
  private static final Set<Integer> AUDIO = Set.of(0x03, 0x04, 0x0F, 0x11, 0x81, 0x87, 0xC1, 0xC2, 0xCF);

  /** What is known about the packets with one number. */
  private static final class Stream {
    int last = -1;
    boolean repeated;
    int packets;
    int lost;
    boolean scrambled;
    boolean clock;
    /** Whether an audio or video packet of MPEG starts in it. */
    boolean media;
    long decoded = -1;
    int backwards;
    double worst;
  }

  /** A table that may continue in further packets. */
  private static final class Table {
    byte[] bytes = new byte[0];
    boolean open;
  }

  private final byte[] b;
  private final Map<Integer, Stream> streams = new LinkedHashMap<>();
  private final Map<Integer, Table> tables = new LinkedHashMap<>();
  private final Map<Integer, Integer> types = new LinkedHashMap<>();
  private final List<Integer> maps = new ArrayList<>();
  private final List<String> wrongSums = new ArrayList<>();
  private boolean announced;
  private boolean mapped;
  private int clockPid = NULL_PACKET;
  private int damaged;
  private int lostAt = -1;

  private TsRules(byte[] data) {
    b = data;
    int at = 0;
    for (; at + PACKET <= b.length; at += PACKET) {
      if (b[at] != 0x47) {
        lostAt = at;
        return;
      }
      packet(at);
    }
  }

  /** @param data a segment that begins with a packet */
  static List<Finding> check(byte[] data, String uri) {
    return new TsRules(data).findings(uri);
  }

  private void packet(int at) {
    int pid = (b[at + 1] & 0x1F) << 8 | b[at + 2] & 0xFF;
    if ((b[at + 1] & 0x80) != 0) {
      damaged++;
      streams.values().forEach(s -> s.last = -1); // nothing in it can be trusted, not even which stream it belongs to
      return;
    }
    if (pid == NULL_PACKET) {
      return;
    }
    Stream s = streams.computeIfAbsent(pid, p -> new Stream());
    s.packets++;
    int control = b[at + 3] >> 4 & 3;
    int counter = b[at + 3] & 0xF;
    int extra = (control & 2) != 0 ? 1 + (b[at + 4] & 0xFF) : 0;
    int flags = extra > 1 ? b[at + 5] & 0xFF : 0;
    s.scrambled |= (b[at + 3] & 0xC0) != 0;
    s.clock |= (flags & 0x10) != 0;
    if ((control & 1) == 0) {
      s.last = (flags & 0x80) != 0 ? -1 : s.last; // the counter may start anew after an announced discontinuity
      return; // no payload, and the counter stays
    }
    if (s.last >= 0 && (flags & 0x80) == 0 && counter != (s.last + 1 & 0xF)) {
      if (counter == s.last && !s.repeated) {
        s.repeated = true; // sending a packet twice is allowed
        return;
      }
      s.lost++;
    }
    s.repeated = false;
    s.last = counter;
    int from = at + 4 + extra;
    int to = at + PACKET;
    boolean starts = (b[at + 1] & 0x40) != 0;
    if (from >= to) {
      return;
    }
    if (pid == 0 || maps.contains(pid)) {
      table(pid, from, to, starts);
    } else if (starts && !s.scrambled) {
      times(s, from, to);
    }
  }

  // ---------------------------------------------------------------- tables

  private void table(int pid, int from, int to, boolean starts) {
    Table t = tables.computeIfAbsent(pid, p -> new Table());
    int at = from;
    if (starts) {
      at = Math.min(to, from + 1 + (b[from] & 0xFF));
      more(pid, t, from + 1, at); // the end of the table before
      t.bytes = new byte[0];
      t.open = true;
    }
    more(pid, t, at, to);
  }

  private void more(int pid, Table t, int at, int to) {
    if (!t.open || at >= to) {
      return;
    }
    byte[] all = java.util.Arrays.copyOf(t.bytes, t.bytes.length + to - at);
    System.arraycopy(b, at, all, t.bytes.length, to - at);
    t.bytes = all;
    int length = all.length < 3 ? Integer.MAX_VALUE : 3 + ((all[1] & 0x0F) << 8 | all[2] & 0xFF);
    if (all.length < length) {
      return;
    }
    t.open = false;
    if (length < 12 || (all[0] & 0xFF) != (pid == 0 ? 0 : 2)) {
      return;
    }
    if (crc(all, length) != 0) {
      String name = pid == 0 ? "PAT" : "PMT";
      if (!wrongSums.contains(name)) {
        wrongSums.add(name);
      }
    }
    if (pid == 0 && !announced) {
      announced = true;
      for (int i = 8; i + 4 <= length - 4; i += 4) {
        if ((all[i] | all[i + 1]) != 0) { // program 0 is the network information
          maps.add((all[i + 2] & 0x1F) << 8 | all[i + 3] & 0xFF);
        }
      }
    } else if (pid != 0 && !mapped) {
      mapped = true;
      clockPid = (all[8] & 0x1F) << 8 | all[9] & 0xFF;
      for (int i = 12 + ((all[10] & 0x0F) << 8 | all[11] & 0xFF); i + 5 <= length - 4; i += 5 + ((all[i + 3] & 0x0F) << 8 | all[i + 4] & 0xFF)) {
        types.put((all[i + 1] & 0x1F) << 8 | all[i + 2] & 0xFF, all[i] & 0xFF);
      }
    }
  }

  /** 0 when the checksum at the end of a table is right. */
  private static int crc(byte[] t, int length) {
    int crc = -1;
    for (int i = 0; i < length; i++) {
      crc ^= t[i] << 24;
      for (int bit = 0; bit < 8; bit++) {
        crc = crc < 0 ? crc << 1 ^ 0x04C11DB7 : crc << 1;
      }
    }
    return crc;
  }

  // ---------------------------------------------------------------- timestamps

  private void times(Stream s, int from, int to) {
    if (to - from < 14 || b[from] != 0 || b[from + 1] != 0 || b[from + 2] != 1) {
      return;
    }
    int id = b[from + 3] & 0xFF;
    if ((id < 0xC0 || id > 0xEF) && id != 0xBD && id != 0xFD) {
      return;
    }
    s.media = true;
    int which = b[from + 7] >> 6 & 3;
    int at = from + (which == 3 ? 14 : 9);
    if (which < 2 || at + 5 > to) {
      return;
    }
    long time = (long) (b[at] & 0x0E) << 29 | (b[at + 1] & 0xFF) << 22 | (b[at + 2] & 0xFE) << 14 | (b[at + 3] & 0xFF) << 7 | (b[at + 4] & 0xFE) >> 1;
    if (s.decoded >= 0) {
      long step = (time - s.decoded + WRAP + WRAP / 2) % WRAP - WRAP / 2;
      if (step < 0) {
        s.backwards++;
        s.worst = Math.max(s.worst, -step / 90_000.0);
      }
    }
    s.decoded = time;
  }

  // ---------------------------------------------------------------- findings

  private static String name(int type) {
    return VIDEO.contains(type) ? "video" : AUDIO.contains(type) ? "audio" : null;
  }

  private List<Finding> findings(String uri) {
    List<Finding> out = new ArrayList<>();
    if (lostAt > 0) {
      out.add(new Finding(Severity.ERROR, "TS_SYNC_LOST", "After " + lostAt + " of " + b.length + " bytes, the segment isn't MPEG-TS any more: "
          + "each packet has 188 bytes and starts with 0x47.", uri, null, HLS));
    } else if (b.length % PACKET != 0) {
      out.add(new Finding(Severity.WARNING, "TS_CUT_OFF", "The segment has " + b.length + " bytes, which isn't a multiple of 188. It ends in "
          + "the middle of a packet, so its end is probably missing.", uri, null, TS + "§2.4.3.2"));
    }
    if (damaged > 0) {
      out.add(new Finding(Severity.ERROR, "TS_PACKETS_DAMAGED", damaged + " packet(s) of the segment are marked as damaged "
          + "(transport_error_indicator). They were already broken when they reached the packager.", uri, null, TS + "§2.4.3.3"));
    }
    if (!wrongSums.isEmpty()) {
      out.add(new Finding(Severity.WARNING, "TS_TABLE_CRC_WRONG", "The checksum of the " + String.join(" and the ", wrongSums) + " is wrong. "
          + "Players that check it ignore the table and find no media.", uri, null, TS + "§2.4.4"));
    }
    if (maps.size() > 1) {
      out.add(new Finding(Severity.ERROR, "TS_SEVERAL_PROGRAMS", "The PAT lists " + maps.size() + " programs. A segment must have exactly "
          + "one, or players may pick the wrong one.", uri, null, HLS));
    }
    if (!mapped) {
      if (announced && damaged == 0) {
        out.add(new Finding(Severity.ERROR, "TS_NO_PMT", "The segment has a PAT but no PMT, so players don't know which packets are video "
            + "and which are audio.", uri, null, HLS));
      }
      return out;
    }
    media(uri, out);
    return out;
  }

  private void media(String uri, List<Finding> out) {
    int lost = 0;
    int backwards = 0;
    double worst = 0;
    List<String> empty = new ArrayList<>();
    boolean scrambled = false;
    boolean played = false;
    for (Map.Entry<Integer, Integer> e : types.entrySet()) {
      Stream s = streams.get(e.getKey());
      String name = name(e.getValue());
      if (s == null) {
        if (name != null) {
          empty.add(name);
        }
        continue;
      }
      played |= name != null;
      if (name != null) {
        lost += s.lost;
        backwards += s.backwards;
        worst = Math.max(worst, s.worst);
        scrambled |= s.scrambled;
      }
    }
    if (lost > 0) {
      out.add(new Finding(Severity.WARNING, "TS_PACKETS_LOST", "Packets are missing in " + lost + " place(s) of the segment (the "
          + "continuity counter jumps). Viewers see blocks or hear clicks there.", uri, null, TS + "§2.4.3.3"));
    }
    if (scrambled) {
      out.add(new Finding(Severity.ERROR, "TS_SCRAMBLED", "The audio or video is still scrambled by a broadcast system "
          + "(transport_scrambling_control). HLS players have no key for that.", uri, null, TS + "§2.4.3.3"));
    }
    if (backwards > 0) {
      out.add(new Finding(Severity.WARNING, "TS_TIMESTAMPS_BACKWARDS", String.format(Locale.ROOT, "The decoding timestamps go back %d time(s) "
          + "inside the segment, by up to %.3fs. Players drop what comes too late, or stall.", backwards, worst), uri, null, TS + "§2.7.5"));
    }
    if (!empty.isEmpty() && lostAt < 0) {
      out.add(new Finding(Severity.WARNING, "TS_STREAM_EMPTY", "The PMT announces " + String.join(" and ", empty.stream().distinct().toList())
          + " that the segment doesn't have. Some players wait for it.", uri, null, TS + "§2.4.4.8"));
    }
    long unknown = streams.entrySet().stream().filter(e -> e.getValue().media && !types.containsKey(e.getKey())).count();
    if (unknown > 0) {
      out.add(new Finding(Severity.WARNING, "TS_STREAM_NOT_ANNOUNCED", "The segment has " + unknown + " audio or video stream(s) that the PMT "
          + "doesn't list. Players ignore them.", uri, null, TS + "§2.4.4.8"));
    }
    Stream clock = streams.get(clockPid);
    if (played && lostAt < 0 && (clock == null || !clock.clock)) {
      out.add(new Finding(Severity.WARNING, "TS_NO_CLOCK", "The segment has no clock reference (PCR)" + (clockPid == NULL_PACKET ? ""
          : String.format(" in the packets that the PMT names for it (0x%04X)", clockPid)) + ". TVs and set-top boxes need it to keep sound and "
          + "picture together.", uri, null, TS + "§2.7.2"));
    }
  }
}
