package ai.hlsanalyzer.drm;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * How the media of a segment is encrypted, as far as its containers say. This needs no key: Common Encryption (ISO/IEC
 * 23001-7) and Apple's sample encryption leave the containers readable.
 *
 * @param tracks the audio and video in it
 * @param drm    the {@code pssh} boxes of an fMP4 file
 * @param clearPart whether a track isn't encrypted here, but is prepared for other segments that are: a clear beginning
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record Protection(List<Track> tracks, List<DrmData> drm, @JsonIgnore boolean clearPart) {

  public Protection(List<Track> tracks, List<DrmData> drm) {
    this(tracks, drm, false);
  }

  /**
   * One audio or video stream.
   *
   * @param type      {@code video} or {@code audio}
   * @param format    what is in it: {@code avc1}, for example, also when it is encrypted
   * @param scheme    {@code cenc} or {@code cbcs}, for example, {@code SAMPLE-AES} in MPEG-TS, or null when nothing says that
   *                  it is encrypted
   * @param keyId     the key that it needs, or null
   * @param pattern   how many blocks of 16 bytes are encrypted and how many are then left out, such as {@code 1:9}, or null
   * @param encrypted whether the samples of this segment are encrypted, or null when that can't be told
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Track(String type, String format, String scheme, String keyId, String pattern, Boolean encrypted) {}

  private static final int MAX_DEPTH = 12;
  private static final int MAX_PSSH = 256;
  /** PMT stream types of Apple's "MPEG-2 Stream Encryption Format for HTTP Live Streaming". */
  private static final Map<Integer, String> SAMPLE_AES_TYPES = Map.of(0xDB, "H.264", 0xCF, "AAC", 0xC1, "AC-3", 0xC2, "E-AC-3");
  private static final Map<Integer, String> CLEAR_TYPES = Map.of(0x1B, "H.264", 0x24, "HEVC", 0x0F, "AAC", 0x11, "AAC",
      0x81, "AC-3", 0x87, "E-AC-3", 0x03, "MP3", 0x04, "MP3");

  public boolean encrypted() {
    return tracks.stream().anyMatch(t -> Boolean.TRUE.equals(t.encrypted()));
  }

  /** True when there is audio or video, and it is certain that none of it is encrypted. */
  public boolean clear() {
    return !tracks.isEmpty() && tracks.stream().allMatch(t -> Boolean.FALSE.equals(t.encrypted()));
  }

  /** The same with the credentials in the addresses of license servers hidden. */
  public Protection redacted() {
    return new Protection(tracks, drm.stream().map(DrmData::redacted).toList(), clearPart);
  }

  /** @param segment a media segment, or null to read an initialization section alone */
  public static Protection ofMp4(byte[] init, byte[] segment) {
    Reader r = new Reader();
    r.boxes(init, 0, init.length, 0, null);
    if (segment != null) {
      r.boxes(segment, 0, segment.length, 0, null);
    }
    return r.result(segment != null);
  }

  // ---------------------------------------------------------------- fMP4

  private static final class Entry {
    String format;
    String scheme;
    String keyId;
    String pattern;
    /** The name of the entry says it: {@code encv} or {@code enca}. */
    boolean sealed;
    /** What its {@code tenc} box says, or null without one. */
    Boolean isProtected;

    /** Null when it is prepared for encryption, and nothing says whether the samples are encrypted. */
    Boolean encrypted() {
      return isProtected == null ? (sealed ? null : Boolean.FALSE) : (Boolean) (isProtected && (sealed || scheme != null));
    }
  }

  private static final class TrackBox {
    long id;
    String handler = "";
    final List<Entry> entries = new ArrayList<>();
    /** Sample groups of the type {@code seig} have their own keys, which change during the stream. */
    boolean keyGroups;
    final Set<Long> usedEntries = new HashSet<>();
  }

  private static final class Reader {
    final Map<Long, TrackBox> tracks = new HashMap<>();
    final List<TrackBox> order = new ArrayList<>();
    final List<DrmData> drm = new ArrayList<>();
    /** By track, the sample entry that samples use unless their fragment says otherwise, counted from 1. */
    final Map<Long, Long> usualEntries = new HashMap<>();
    TrackBox fragment;

    void boxes(byte[] b, int from, int to, int depth, TrackBox track) {
      int at = from;
      while (to - at >= 8 && depth < MAX_DEPTH) {
        long size = Bytes.u32(b, at);
        int header = 8;
        if (size == 1 && to - at >= 16) {
          size = Bytes.u32(b, at + 8) == 0 ? Bytes.u32(b, at + 12) : Long.MAX_VALUE;
          header = 16;
        } else if (size == 0) {
          size = to - at;
        }
        if (size < header) {
          return;
        }
        int end = size > to - at ? to : at + (int) size; // a segment may have been cut off
        box(Bytes.fourCc(b, at + 4), b, at, at + header, end, depth, track);
        at = end;
      }
    }

    private void box(String type, byte[] b, int start, int at, int end, int depth, TrackBox track) {
      int length = end - at;
      switch (type) {
        case "moov", "mdia", "minf", "stbl", "mvex", "moof" -> boxes(b, at, end, depth + 1, track);
        case "trak" -> {
          TrackBox t = new TrackBox();
          boxes(b, at, end, depth + 1, t);
          if (tracks.putIfAbsent(t.id, t) == null) {
            order.add(t);
          }
        }
        case "traf" -> {
          fragment = null;
          boxes(b, at, end, depth + 1, null);
        }
        case "tkhd" -> {
          int id = length > 0 && b[at] == 1 ? at + 20 : at + 12;
          if (track != null && end - id >= 4) {
            track.id = Bytes.u32(b, id);
          }
        }
        case "hdlr" -> {
          if (track != null && length >= 12) {
            track.handler = Bytes.fourCc(b, at + 8);
          }
        }
        case "stsd" -> {
          if (track != null && length >= 8) {
            entries(b, at + 8, end, track);
          }
        }
        case "trex" -> {
          if (length >= 12) {
            usualEntries.put(Bytes.u32(b, at + 4), Bytes.u32(b, at + 8)); // this box may come before its track
          }
        }
        case "tfhd" -> {
          fragment = length >= 8 ? tracks.get(Bytes.u32(b, at + 4)) : null;
          if (fragment != null) {
            int flags = (int) Bytes.u32(b, at);
            int entry = at + 8 + ((flags & 1) != 0 ? 8 : 0);
            fragment.usedEntries.add((flags & 2) != 0 && end - entry >= 4 ? Bytes.u32(b, entry)
                : usualEntries.getOrDefault(fragment.id, 1L));
          }
        }
        case "sgpd", "sbgp" -> {
          TrackBox t = track != null ? track : fragment;
          if (t != null && length >= 8 && Bytes.fourCc(b, at + 4).equals("seig")) {
            t.keyGroups = true;
          }
        }
        case "pssh" -> {
          try {
            if (drm.size() < MAX_PSSH) {
              drm.add(DrmData.pssh(java.util.Arrays.copyOfRange(b, start, end)));
            }
          } catch (DrmData.Unreadable e) {
            // Players that use this system would notice. The playlist has its own copy, which is checked.
          }
        }
        default -> {
          // not about encryption
        }
      }
    }

    private void entries(byte[] b, int from, int to, TrackBox track) {
      int fields = track.handler.equals("vide") ? 78 : track.handler.equals("soun") ? 28 : 8;
      int at = from;
      while (to - at >= 8) {
        long size = Bytes.u32(b, at);
        if (size < 8 || size > to - at) {
          return;
        }
        Entry e = new Entry();
        e.format = Bytes.fourCc(b, at + 4);
        e.sealed = e.format.startsWith("enc");
        int end = at + (int) size;
        // QuickTime's version 1 and 2 of an audio entry have more fields.
        int version = fields == 28 && size >= 18 ? (b[at + 16] & 0xFF) << 8 | b[at + 17] & 0xFF : 0;
        protection(b, at + 8 + fields + (version == 1 ? 16 : version == 2 ? 36 : 0), end, e, 0);
        track.entries.add(e);
        at = end;
      }
    }

    private void protection(byte[] b, int from, int to, Entry e, int depth) {
      int at = from;
      while (to - at >= 8 && depth < 3) {
        long size = Bytes.u32(b, at);
        if (size < 8 || size > to - at) {
          return;
        }
        int body = at + 8;
        int length = (int) size - 8;
        switch (Bytes.fourCc(b, at + 4)) {
          case "sinf", "schi" -> protection(b, body, body + length, e, depth + 1);
          case "frma" -> e.format = length >= 4 ? Bytes.fourCc(b, body) : e.format;
          case "schm" -> e.scheme = length >= 8 ? Bytes.fourCc(b, body + 4) : e.scheme;
          case "tenc" -> {
            if (length >= 24) {
              e.isProtected = b[body + 6] != 0;
              e.keyId = Bytes.uuid(b, body + 8);
              int blocks = b[body + 5] & 0xFF;
              e.pattern = b[body] == 0 || blocks == 0 ? null : (blocks >> 4) + ":" + (blocks & 0xF);
            }
          }
          default -> {
            // a codec's configuration
          }
        }
        at += (int) size;
      }
    }

    Protection result(boolean withSegment) {
      List<Track> out = new ArrayList<>();
      boolean clearPart = false;
      for (TrackBox t : order) {
        String type = t.handler.equals("vide") ? "video" : t.handler.equals("soun") ? "audio" : null;
        if (type == null || t.entries.isEmpty() || withSegment && t.usedEntries.isEmpty()) {
          continue;
        }
        // Without a segment, it isn't known which entry its samples will use.
        List<Entry> used = !withSegment ? t.entries : t.usedEntries.stream()
            .map(n -> t.entries.get(n >= 1 && n <= t.entries.size() ? n.intValue() - 1 : 0)).distinct().toList();
        Entry e = used.stream().filter(x -> !Boolean.FALSE.equals(x.encrypted())).findFirst().orElse(used.get(0));
        boolean certain = !t.keyGroups && used.stream().allMatch(x -> Objects.equals(x.encrypted(), e.encrypted()));
        boolean hasKey = !t.keyGroups && Boolean.TRUE.equals(e.isProtected);
        out.add(new Track(type, e.format, e.scheme, hasKey ? e.keyId : null, e.pattern, certain ? e.encrypted() : null));
        clearPart |= certain && Boolean.FALSE.equals(e.encrypted()) && t.entries.stream().anyMatch(x -> x.sealed);
      }
      return new Protection(List.copyOf(out), List.copyOf(drm), clearPart);
    }
  }

  // ---------------------------------------------------------------- MPEG-TS

  /** Reads the types of the streams from the first program map table; no tracks when there is none. */
  public static Protection ofTs(byte[] b) {
    int map = -1;
    for (int at = 0; at + 188 <= b.length && b[at] == 0x47; at += 188) {
      int pid = (b[at + 1] & 0x1F) << 8 | b[at + 2] & 0xFF;
      if ((b[at + 1] & 0x40) == 0 || (b[at + 3] & 0x10) == 0 || pid != 0 && pid != map) {
        continue;
      }
      int p = at + 4 + ((b[at + 3] & 0x20) != 0 ? 1 + (b[at + 4] & 0xFF) : 0);
      p += p < at + 188 ? 1 + (b[p] & 0xFF) : 0; // the section starts after the pointer field
      int limit = at + 188;
      if (p + 12 > limit) {
        continue;
      }
      int end = Math.min(p + 3 + ((b[p + 1] & 0x0F) << 8 | b[p + 2] & 0xFF) - 4, limit);
      if (pid == 0 && b[p] == 0) {
        for (int i = p + 8; i + 4 <= end && map < 0; i += 4) {
          boolean program = (b[i] | b[i + 1]) != 0; // program 0 is the network information
          map = program ? (b[i + 2] & 0x1F) << 8 | b[i + 3] & 0xFF : map;
        }
      } else if (pid == map && b[p] == 2) {
        return new Protection(streams(b, p + 12 + ((b[p + 10] & 0x0F) << 8 | b[p + 11] & 0xFF), end), List.of());
      }
    }
    return new Protection(List.of(), List.of());
  }

  private static List<Track> streams(byte[] b, int from, int end) {
    List<Track> out = new ArrayList<>();
    for (int i = from; i + 5 <= end; i += 5 + ((b[i + 3] & 0x0F) << 8 | b[i + 4] & 0xFF)) {
      int type = b[i] & 0xFF;
      String sealed = SAMPLE_AES_TYPES.get(type);
      String open = CLEAR_TYPES.get(type);
      if (sealed != null || open != null) {
        out.add(new Track(type == 0xDB || type == 0x1B || type == 0x24 ? "video" : "audio", sealed != null ? sealed : open,
            sealed != null ? "SAMPLE-AES" : null, null, null, sealed != null));
      }
    }
    return List.copyOf(out);
  }
}
