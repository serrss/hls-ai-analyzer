package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.AppleChecker.Loaded;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.probe.ProbeResult.StreamInfo;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compares what the master playlist says about picture and sound with what is in the segments: VIDEO-RANGE, FRAME-RATE and
 * CHANNELS. A player chooses by them, before it has seen any media.
 */
final class DeclaredRules {

  /** 25 and 24, or 30 and 29.97, are no different capability of a device. 25 and 30 are. */
  private static final double RATE_TOLERANCE = 0.1;
  /** RFC 8216 §4.3.4.2: FRAME-RATE should be there above this. */
  private static final double USUAL_RATE = 30.5;

  private static final Set<String> SDR = Set.of("bt709", "smpte170m", "iec61966-2-1", "iec61966-2.1");
  /** Also SDR, but HLG video may say so for old TVs and give the right one in a message that isn't always read. */
  private static final Set<String> WIDE = Set.of("bt2020-10", "bt2020-12");
  private static final Pattern DOLBY_VISION = Pattern.compile("dv(h1|he|a1|av)\\..*|dav1\\..*");
  private static final Pattern COUNT = Pattern.compile("(\\d{1,3})(?:/([^/]*+)(?:/.*)?)?");
  /** What a device has to be capable of, from the least to the most. */
  private static final List<String> RANGES = List.of("SDR", "WIDE", "HLG", "PQ");

  private static final String VARIANT = "RFC 8216bis, EXT-X-STREAM-INF";
  private static final String MEDIA = "RFC 8216bis, EXT-X-MEDIA";

  private DeclaredRules() {}

  static List<Finding> check(Playlist master, List<Loaded> loaded) {
    List<Finding> out = new ArrayList<>();
    for (Loaded l : loaded) {
      if (l.segments() == null || l.playlist().uri() == null) {
        continue;
      }
      URI uri = l.response().requested();
      Set<String> groups = new HashSet<>();
      // More than one line of the master playlist can lead to the same media.
      for (Variant v : l.role().equals("variant") ? master.variants() : List.<Variant>of()) {
        if (uri.equals(v.resolvedUri())) {
          range(v, l, out);
          rate(v, l, out);
          v.attributes().get("AUDIO").ifPresent(groups::add);
        }
      }
      if (l.role().equals("variant") || l.role().equals("audio")) {
        for (Rendition r : master.renditions()) {
          // Without a playlist of its own, a rendition is the sound in the variants of its group.
          if ("AUDIO".equals(r.type()) && (r.attributes().has("URI") ? uri.equals(r.resolvedUri()) : groups.contains(r.groupId()))) {
            channels(r, l, out);
          }
        }
      }
    }
    return out;
  }

  /**
   * True when everything in the playlist is like the checked segments. Other parts, such as ads or an earlier program of a
   * channel, can be the reason for what is declared: it is the highest value of all of them.
   */
  private static boolean uniform(Playlist p) {
    return p.hasEndList() && p.segments().stream().skip(1).noneMatch(MediaSegment::discontinuity);
  }

  private static List<StreamInfo> streams(Loaded l, String type) {
    return l.segments().stream().filter(s -> s.probe() != null).map(s -> s.probe().ofType(type)).filter(s -> !s.isEmpty())
        .map(s -> s.get(0)).toList();
  }

  private static String where(Loaded l, String type, StreamInfo which) {
    return l.segments().stream().filter(s -> s.probe() != null && s.probe().ofType(type).stream().findFirst().orElse(null) == which)
        .map(SegmentReport::uri).findFirst().orElse(l.playlist().uri().toString());
  }

  // ---------------------------------------------------------------- picture

  private static String range(StreamInfo v) {
    String t = v.transfer() == null ? "" : v.transfer();
    return t.equals("smpte2084") ? "PQ" : t.equals("arib-std-b67") ? "HLG" : SDR.contains(t) ? "SDR" : WIDE.contains(t) ? "WIDE" : null;
  }

  private static void range(Variant v, Loaded l, List<Finding> out) {
    String said = v.attributes().getOrNull("VIDEO-RANGE");
    String declared = said == null ? "SDR" : said;
    if (!Set.of("SDR", "PQ", "HLG").contains(declared)) {
      return; // PlaylistValidator reports it
    }
    boolean dolbyVision = v.codecs().stream().anyMatch(c -> DOLBY_VISION.matcher(c.toLowerCase(Locale.ROOT)).matches());
    // PQ and HLG are also right for video that is only partly in them.
    StreamInfo highest = streams(l, "video").stream().filter(s -> range(s) != null)
        .reduce((a, b) -> RANGES.indexOf(range(b)) > RANGES.indexOf(range(a)) ? b : a).orElse(null);
    String real = highest == null ? declared : range(highest);
    if (real.equals(declared)) {
      return;
    }
    String where = where(l, "video", highest);
    if (real.equals("PQ") || real.equals("HLG") && declared.equals("SDR")) {
      out.add(new Finding(Severity.ERROR, "VIDEO_RANGE_MISMATCH", "The video is HDR (" + real + "), but the variant "
          + (said == null ? "has no VIDEO-RANGE, which means SDR" : "declares VIDEO-RANGE=" + declared) + ". "
          + (declared.equals("SDR") ? "Players also choose it for screens without HDR, where the colors look pale" : "Players "
          + "that can only show " + declared + " choose it") + ". It must be VIDEO-RANGE=" + real + ".", where, null, VARIANT));
    } else if (uniform(l.playlist()) && (real.equals("HLG") || !dolbyVision && !(real.equals("WIDE") && declared.equals("HLG"))
        && !declared.equals("SDR"))) {
      out.add(new Finding(Severity.WARNING, "VIDEO_RANGE_MISMATCH", "The variant declares VIDEO-RANGE=" + declared
          + ", but the video is " + (real.equals("HLG") ? "HLG" : "SDR (" + highest.transfer() + ")") + ". Players choose it for HDR, "
          + (real.equals("HLG") ? "and those that only know HLG leave it out." : "and those without HDR leave it out."), where,
          null, VARIANT));
    }
  }

  /** How many pictures there really are, or null when it can't be told. */
  private static Double rate(StreamInfo v) {
    // The two fields of an interlaced picture can be packets of their own.
    boolean progressive = "progressive".equals(v.fieldOrder()) || v.fieldOrder() == null && !"h264".equals(v.codec());
    return progressive ? v.picturesPerSecond() : null;
  }

  private static void rate(Variant v, Loaded l, List<Finding> out) {
    boolean said = v.attributes().has("FRAME-RATE");
    double declared = v.attributes().decimal("FRAME-RATE").orElse(0.0);
    List<StreamInfo> all = streams(l, "video");
    List<StreamInfo> measured = all.stream().filter(s -> rate(s) != null).toList();
    if (measured.isEmpty() || said && declared <= 0) {
      return;
    }
    StreamInfo fastest = measured.stream().reduce((a, b) -> rate(b) > rate(a) ? b : a).get();
    double real = rate(fastest);
    // Both must agree. ffprobe's average can be wrong for MPEG-TS, and where a part is missing.
    double least = Math.min(real, QualityRules.rate(fastest));
    double most = Math.max(real, QualityRules.rate(fastest));
    if (!said) {
      if (least > USUAL_RATE) {
        out.add(new Finding(Severity.WARNING, "FRAME_RATE_MISSING", "The video has " + number(real) + " pictures per second, but the "
            + "variant has no FRAME-RATE. Above 30 it should be there, because not every device can play that many.",
            where(l, "video", fastest), null, "RFC 8216 §4.3.4.2"));
      }
    } else if (least > declared * (1 + RATE_TOLERANCE)) {
      out.add(new Finding(Severity.WARNING, "FRAME_RATE_MISMATCH", "The video has " + number(real) + " pictures per second, but the "
          + "variant declares FRAME-RATE=" + v.attributes().getOrNull("FRAME-RATE") + ". It must be the highest rate in the variant. "
          + "Devices that can't play that many choose it, too.", where(l, "video", fastest), null, "RFC 8216 §4.3.4.2"));
    } else if (most < declared * (1 - RATE_TOLERANCE) && measured.size() == all.size() && uniform(l.playlist())) {
      out.add(new Finding(Severity.INFO, "FRAME_RATE_MISMATCH", "The variant declares FRAME-RATE="
          + v.attributes().getOrNull("FRAME-RATE") + ", but the video has " + number(real) + " pictures per second. Devices that "
          + "can't play the declared rate leave it out for no reason.", where(l, "video", fastest), null, "RFC 8216 §4.3.4.2"));
    }
  }

  private static String number(double d) {
    String s = String.format(Locale.ROOT, "%.2f", d);
    return s.endsWith(".00") ? s.substring(0, s.length() - 3) : s;
  }

  // ---------------------------------------------------------------- sound

  private static void channels(Rendition r, Loaded l, List<Finding> out) {
    Matcher m = COUNT.matcher(r.attributes().get("CHANNELS").orElse(""));
    if (!m.matches()) {
      return; // not declared, or PlaylistValidator reports it
    }
    int declared = Integer.parseInt(m.group(1));
    boolean spatial = m.group(2) != null && !m.group(2).isBlank() && !m.group(2).equals("-");
    List<StreamInfo> all = streams(l, "audio").stream().filter(s -> s.channels() != null && s.channels() > 0).toList();
    // The count of spatial sound is for its objects, and a decoder without it finds the plain channels.
    if (all.isEmpty() || declared == 0 || spatial || all.stream().anyMatch(s -> "ac4".equals(s.codec()))) {
      return;
    }
    StreamInfo most = all.stream().reduce((a, b) -> b.channels() > a.channels() ? b : a).get();
    int real = most.channels();
    String where = where(l, "audio", most);
    if (real > declared && !parametric(most, declared, real)) {
      out.add(new Finding(Severity.WARNING, "CHANNELS_MISMATCH", "The sound has " + channels(real) + ", but the rendition declares "
          + "CHANNELS=\"" + declared + "\". It must be the highest number in it. Players choose it where they need " + channels(declared)
          + ".", where, null, MEDIA));
    } else if (real < declared && uniform(l.playlist()) && !parametric(most, real, declared) && !(more(most) && declared > 6 && real == 6)
        && l.segments().stream().noneMatch(SegmentReport::encrypted)) {
      out.add(new Finding(Severity.WARNING, "CHANNELS_MISMATCH", "The rendition declares CHANNELS=\"" + declared + "\", but the sound "
          + "has " + channels(real) + ". " + (declared > 2 ? "Players prefer it on surround speakers, and viewers" : "Viewers") + " don't get what they expect.", where,
          null, MEDIA));
    }
  }

  private static String channels(int n) {
    return n == 1 ? "1 channel" : n + " channels";
  }

  /**
   * HE-AAC v2 is mono with a description of the difference, and it depends on the decoder whether that counts as two. When ffprobe finds
   * two, it can't be told from stereo: in MPEG-TS, it even calls it LC.
   */
  private static boolean parametric(StreamInfo s, int fewer, int more) {
    return "aac".equals(s.codec()) && fewer == 1 && more == 2 && (s.channels() == 2 || !"LC".equals(s.profile()));
  }

  /** Dolby Digital Plus keeps the channels after the sixth in a part of its own that not every decoder reads. */
  private static boolean more(StreamInfo s) {
    return "eac3".equals(s.codec());
  }
}
