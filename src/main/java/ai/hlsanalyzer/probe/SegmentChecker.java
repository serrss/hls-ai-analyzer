package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.InitSection;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Downloads the first N segments of a media playlist and checks them against what the playlists
 * declare: reachability, MPEG-TS structure, duration, codecs, resolution and peak bitrate.
 */
public final class SegmentChecker {

  /** Result for one media playlist. */
  public record Result(List<SegmentReport> segments, List<Finding> findings) {}

  private static final long MAX_SEGMENT_BYTES = 64L * 1024 * 1024;
  private static final double BANDWIDTH_TOLERANCE = 1.10;

  private final Fetcher fetcher;
  private final Ffprobe ffprobe; // null when unavailable

  public SegmentChecker(Fetcher fetcher, Ffprobe ffprobe) {
    this.fetcher = fetcher;
    this.ffprobe = ffprobe;
  }

  public boolean canProbe() {
    return ffprobe != null;
  }

  /**
   * @param media   the media playlist
   * @param variant the master playlist variant that points at it, or null
   * @param count   how many segments to check from the start of the playlist
   */
  public Result check(Playlist media, Variant variant, int count) {
    List<SegmentReport> reports = new ArrayList<>();
    List<Finding> findings = new ArrayList<>();
    if (count <= 0 || media.segments().isEmpty()) {
      return new Result(reports, findings);
    }
    Map<String, byte[]> initCache = new HashMap<>();
    boolean reportedEncrypted = false;
    int checked = 0;
    for (MediaSegment s : media.segments()) {
      if (checked >= count) {
        break;
      }
      if (s.gap() || s.resolvedUri() == null) {
        continue;
      }
      checked++;
      String uri = s.resolvedUri().toString();
      if (s.encrypted()) {
        reports.add(new SegmentReport(s.sequence(), uri, null, null, s.duration(), null, true, null,
            "encrypted (" + s.key().method() + "); not downloaded"));
        if (!reportedEncrypted) {
          findings.add(finding(Severity.INFO, "SEGMENT_ENCRYPTED", "Segments are encrypted with "
              + s.key().method() + "; media checks were skipped for them.", uri, null, null));
          reportedEncrypted = true;
        }
        continue;
      }
      reports.add(checkOne(s, variant, initCache, findings));
    }
    return new Result(reports, findings);
  }

  private SegmentReport checkOne(MediaSegment s, Variant variant, Map<String, byte[]> initCache,
                                 List<Finding> findings) {
    String uri = s.resolvedUri().toString();
    String range = s.byteRange() == null ? null : s.byteRange().httpRange();
    Response resp;
    try {
      resp = fetcher.get(s.resolvedUri(), range, MAX_SEGMENT_BYTES);
    } catch (FetchException e) {
      findings.add(finding(Severity.ERROR, "SEGMENT_UNREACHABLE", "Could not download segment: " + e.getMessage()
          + ".", uri, null, null));
      return new SegmentReport(s.sequence(), uri, null, null, s.duration(), null, false, null, e.getMessage());
    }
    if (!resp.ok()) {
      findings.add(finding(Severity.ERROR, "SEGMENT_UNREACHABLE", "Segment returned HTTP " + resp.status() + ".",
          uri, null, null));
      return new SegmentReport(s.sequence(), uri, resp.status(), null, s.duration(), null, false, null,
          "HTTP " + resp.status());
    }
    byte[] data = resp.body();
    if (data.length == 0) {
      findings.add(finding(Severity.ERROR, "SEGMENT_EMPTY", "Segment is empty (0 bytes).", uri, null, null));
      return new SegmentReport(s.sequence(), uri, resp.status(), 0L, s.duration(), null, false, null, "empty");
    }
    if (range != null && resp.status() == 200 && s.byteRange() != null && data.length > s.byteRange().length()) {
      findings.add(finding(Severity.WARNING, "BYTERANGE_IGNORED", "Server ignored the Range request (returned "
          + "the whole resource with HTTP 200); byte-range playlists need servers that honour Range.", uri, null,
          "RFC 8216 §4.3.2.2"));
    }

    Double bitrateKbps = s.duration() != null && s.duration() > 0 ? data.length * 8.0 / s.duration() / 1000.0 : null;
    if (variant != null && variant.bandwidth() != null && bitrateKbps != null && s.byteRange() == null
        && bitrateKbps * 1000 > variant.bandwidth() * BANDWIDTH_TOLERANCE) {
      findings.add(finding(Severity.WARNING, "BANDWIDTH_EXCEEDED", String.format(
          "Segment bitrate %.0f kbit/s is more than 10%% above the variant's BANDWIDTH %d kbit/s; BANDWIDTH must be "
              + "the peak segment bitrate.", bitrateKbps, variant.bandwidth() / 1000), uri, null, "RFC 8216 §4.3.4.2"));
    }

    InitSection map = s.map();
    byte[] init = null;
    if (map != null && map.resolvedUri() != null) {
      init = initCache.computeIfAbsent(map.resolvedUri() + "#" + (map.byteRange() == null ? "" : map.byteRange().raw()),
          k -> fetchInit(map, findings));
    } else if (looksLikeTs(s)) {
      checkTsStructure(data, uri, findings);
    }

    ProbeResult probe = null;
    String error = null;
    if (ffprobe != null) {
      Path tmp = null;
      try {
        tmp = Files.createTempFile("hls-analyzer-segment", suffix(s));
        if (init != null) {
          Files.write(tmp, init);
          Files.write(tmp, data, java.nio.file.StandardOpenOption.APPEND);
        } else {
          Files.write(tmp, data);
        }
        probe = ffprobe.probe(tmp);
        compare(s, variant, probe, uri, findings);
      } catch (Ffprobe.ProbeException e) {
        error = e.getMessage();
        findings.add(finding(Severity.WARNING, "PROBE_FAILED", "ffprobe could not read the segment: " + e.getMessage()
            + ".", uri, null, null));
      } catch (IOException e) {
        error = e.getMessage();
      } finally {
        if (tmp != null) {
          try {
            Files.deleteIfExists(tmp);
          } catch (IOException ignored) {
            // best effort
          }
        }
      }
    }
    return new SegmentReport(s.sequence(), uri, resp.status(), (long) data.length, s.duration(), bitrateKbps, false,
        probe, error);
  }

  private byte[] fetchInit(InitSection map, List<Finding> findings) {
    URI u = map.resolvedUri();
    try {
      Response r = fetcher.get(u, map.byteRange() == null ? null : map.byteRange().httpRange(), MAX_SEGMENT_BYTES);
      if (!r.ok() || r.body().length == 0) {
        findings.add(finding(Severity.ERROR, "INIT_SEGMENT_UNREACHABLE", "EXT-X-MAP init section returned HTTP "
            + r.status() + (r.body().length == 0 ? " with no data" : "") + ".", u.toString(), null, "RFC 8216 §4.3.2.5"));
        return null;
      }
      return r.body();
    } catch (FetchException e) {
      findings.add(finding(Severity.ERROR, "INIT_SEGMENT_UNREACHABLE", "Could not download EXT-X-MAP init section: "
          + e.getMessage() + ".", u.toString(), null, "RFC 8216 §4.3.2.5"));
      return null;
    }
  }

  /**
   * RFC 8216 §3.2: an MPEG-TS segment without EXT-X-MAP MUST contain a PAT and PMT, and its first two
   * packets SHOULD be the PAT and PMT. Packets are 188 bytes, each starting with sync byte 0x47.
   */
  static void checkTsStructure(byte[] data, String uri, List<Finding> findings) {
    if (data.length < 188 || data[0] != 0x47 || (data.length >= 376 && data[188] != 0x47)) {
      findings.add(finding(Severity.ERROR, "TS_SYNC_LOST", "Segment does not look like MPEG-TS: packets must be 188 "
          + "bytes, each starting with sync byte 0x47.", uri, null, "RFC 8216 §3.2"));
      return;
    }
    boolean hasPat = false;
    for (int off = 0; off + 188 <= data.length; off += 188) {
      if (data[off] == 0x47 && pid(data, off) == 0) {
        hasPat = true;
        break;
      }
    }
    if (!hasPat) {
      findings.add(finding(Severity.ERROR, "TS_NO_PAT", "Segment contains no PAT (PID 0); every MPEG-TS segment "
          + "without EXT-X-MAP must carry a PAT and PMT.", uri, null, "RFC 8216 §3.2"));
      return;
    }
    int first = pid(data, 0);
    if (first != 0) {
      findings.add(finding(Severity.WARNING, "TS_PAT_NOT_FIRST", String.format("The first TS packet is PID 0x%04X%s, "
          + "not the PAT; the first two packets should be the PAT and PMT so the segment can be decoded on its own.",
          first, pidName(first)), uri, null, "RFC 8216 §3.2"));
    }
  }

  private static int pid(byte[] data, int offset) {
    return ((data[offset + 1] & 0x1F) << 8) | (data[offset + 2] & 0xFF);
  }

  private static String pidName(int pid) {
    return switch (pid) {
      case 0x0001 -> " (CAT)";
      case 0x0011 -> " (SDT)";
      case 0x0012 -> " (EIT)";
      case 0x1FFF -> " (null packet)";
      default -> "";
    };
  }

  private static void compare(MediaSegment s, Variant variant, ProbeResult probe, String uri, List<Finding> findings) {
    Double media = mediaDuration(s, probe);
    if (s.duration() != null && media != null && s.duration() > 0) {
      double diff = Math.abs(media - s.duration());
      if (diff > Math.max(0.5, s.duration() * 0.1)) {
        findings.add(finding(Severity.WARNING, "SEGMENT_DURATION_MISMATCH", String.format(
            "EXTINF says %.3fs but the media lasts %.3fs.", s.duration(), media), uri, null,
            "RFC 8216 §4.3.2.1"));
      }
    }
    if (variant == null) {
      return;
    }
    List<String> declared = variant.codecs();
    if (!declared.isEmpty()) {
      for (ProbeResult.StreamInfo st : probe.streams()) {
        if (("video".equals(st.type()) || "audio".equals(st.type())) && st.codec() != null
            && CodecFamilies.known(st.codec()) && !CodecFamilies.declared(st.codec(), declared)) {
          findings.add(finding(Severity.WARNING, "CODECS_MISMATCH", "Segment contains " + st.codec() + " " + st.type()
              + " but the variant's CODECS (" + String.join(",", declared) + ") does not declare it.", uri, null,
              "RFC 8216 §4.3.4.2"));
        }
      }
    }
    int[] res = variant.resolution();
    if (res != null) {
      probe.ofType("video").stream().filter(v -> v.width() != null && v.height() != null).findFirst().ifPresent(v -> {
        if (v.width() != res[0] || v.height() != res[1]) {
          findings.add(finding(Severity.WARNING, "RESOLUTION_MISMATCH", "Variant declares RESOLUTION=" + res[0] + "x"
              + res[1] + " but the video is " + v.width() + "x" + v.height() + ".", uri, null, "RFC 8216 §4.3.4.2"));
        }
      });
    }
  }

  /**
   * How long the segment's media lasts. For fragmented MP4, ffprobe reports the fragment's end time
   * (its decode time offset plus its length) as "duration", so the start time is subtracted.
   * For MPEG-TS, ffprobe already reports the span.
   */
  static Double mediaDuration(MediaSegment s, ProbeResult probe) {
    Double d = probe.duration();
    if (d == null) {
      return null;
    }
    Double start = probe.startTime();
    if (s.map() != null && start != null && start > 0 && d > start) {
      return d - start;
    }
    return d;
  }

  private static boolean looksLikeTs(MediaSegment s) {
    String path = s.resolvedUri().getPath();
    return path != null && path.toLowerCase().endsWith(".ts");
  }

  private static String suffix(MediaSegment s) {
    String path = s.resolvedUri().getPath();
    if (path != null) {
      int dot = path.lastIndexOf('.');
      if (dot >= 0 && path.length() - dot <= 6) {
        return path.substring(dot);
      }
    }
    return ".seg";
  }

  private static Finding finding(Severity severity, String code, String message, String source, Integer line,
                                 String reference) {
    return new Finding(severity, code, message, source, line, reference);
  }
}
