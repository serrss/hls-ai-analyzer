package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.probe.Mp4File.Box;
import ai.hlsanalyzer.probe.Mp4File.Entry;
import ai.hlsanalyzer.probe.Mp4File.Fragment;
import ai.hlsanalyzer.probe.Mp4File.Part;
import ai.hlsanalyzer.probe.Mp4File.Run;
import ai.hlsanalyzer.probe.Mp4File.Sample;
import ai.hlsanalyzer.probe.Mp4File.Track;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What every fMP4 segment needs, whatever it was made with: RFC 8216 §3.3, the byte stream format that browsers accept
 * (W3C "ISO BMFF Byte Stream Format"), and the parts of ISO/IEC 14496-12 and 14496-15 that players depend on.
 */
final class Mp4Rules {

  private static final String HLS = "RFC 8216 §3.3";
  private static final String NAL = "ISO/IEC 14496-15";
  /** iso6 or a later version, or a brand that includes one. Apple marks its own examples with nothing but hlsf. */
  private static final Set<String> NEW_BRANDS = Set.of("iso6", "iso7", "iso8", "iso9", "isoa", "isob", "isoc", "cmfc", "cmf2", "hlsf");
  private static final Set<String> AVC = Set.of("avc1", "avc2", "avc3", "avc4", "dva1", "dvav");
  private static final Set<String> HEVC = Set.of("hvc1", "hev1", "dvh1", "dvhe");
  /** Their parameter sets may be in the samples. */
  private static final Set<String> IN_BAND = Set.of("avc3", "avc4", "hev1", "dvav", "dvhe");
  /** Timestamps are rounded to the timescale, and each sample a little. */
  static final double ROUNDING = 0.002;
  private static final int MAX_PICTURES = 2_000;

  private Mp4Rules() {}

  // ---------------------------------------------------------------- the initialization section

  static List<Finding> init(Mp4File init, String uri) {
    List<Finding> out = new ArrayList<>();
    if (init.broken() != null) {
      out.add(broken(init, "The initialization section", uri));
    }
    if (init.movies == 0) {
      out.add(new Finding(Severity.ERROR, "FMP4_INIT_INVALID", "The initialization section has no 'moov' box, so players don't "
          + "know what is in the segments.", uri, null, HLS));
      return out;
    }
    List<String> problems = new ArrayList<>();
    if (init.tracks.isEmpty()) {
      problems.add("it describes no track");
    }
    if (!init.fragmented) {
      problems.add("it has no 'mvex' box, which says that the samples come in fragments");
    } else {
      init.tracks.stream().filter(t -> t.defaults == null).findFirst()
          .ifPresent(t -> problems.add("track " + t.id + " has no 'trex' box"));
    }
    List<String> filled = init.tracks.stream().flatMap(t -> t.filled.stream()).distinct().toList();
    if (!filled.isEmpty()) {
      problems.add("it lists samples of its own ('" + String.join("', '", filled) + "'), which belong into the segments");
    } else if (!init.fragments.isEmpty()) {
      problems.add("it contains a fragment, which belongs into a segment");
    }
    if (init.tracks.stream().anyMatch(t -> t.externalData)) {
      problems.add("it refers to media in another file ('dref')");
    }
    long ids = init.tracks.stream().map(t -> t.id).distinct().count();
    if (ids < init.tracks.size()) {
      problems.add("two tracks have the same ID");
    }
    for (String p : problems) {
      out.add(new Finding(Severity.ERROR, "FMP4_INIT_INVALID", "The initialization section can't be used as it is: " + p
          + ". Browsers refuse it.", uri, null, HLS));
    }
    // FFmpeg's commit 4b6f6af384a7 describes it. The fix is in 8.0, 7.1.6, 6.1.7, 5.1.11 and 4.4.9.
    if (emptySdtp(init)) {
      out.add(new Finding(Severity.ERROR, "FMP4_SDTP_EMPTY", "The initialization section has an 'sdtp' box without entries. Neither "
          + "Safari nor an app on an Apple device opens the stream because of it. FFmpeg writes it for HEVC from x265; versions 8.0 and 7.1.6 have the fix.",
          uri, null, "AVPlayer, macOS 26.5"));
    }
    if (init.brands == null || init.brands.stream().noneMatch(NEW_BRANDS::contains)) {
      out.add(new Finding(Severity.WARNING, "FMP4_BRAND_MISSING", init.brands == null
          ? "The initialization section has no 'ftyp' box, which must be its first one."
          : "The 'ftyp' box has only the brands " + String.join(", ", init.brands) + ". HLS needs 'iso6' or a later one, because "
          + "earlier versions of the format don't have everything that its fragments use.", uri, null, HLS));
    }
    if (init.movieDuration != 0 || init.tracks.stream().anyMatch(t -> t.duration != 0)) {
      out.add(new Finding(Severity.INFO, "FMP4_DURATION_NOT_ZERO", "The initialization section gives a duration in 'mvhd' or "
          + "'tkhd'. It must be 0, because the segments aren't known there.", uri, null, HLS));
    }
    return out;
  }

  static boolean emptySdtp(Mp4File init) {
    return init.tracks.stream().anyMatch(t -> t.emptySdtp);
  }

  private static Finding broken(Mp4File f, String what, String uri) {
    Box b = f.broken();
    String problem = b.type().isEmpty() ? "after " + b.start() + " of " + f.data.length + " bytes, there is something that isn't a box"
        : "the '" + b.type() + "' box at byte " + b.start() + " says that it has " + b.size() + " bytes, but there are only "
        + (b.to() - b.start());
    return new Finding(Severity.ERROR, "FMP4_BOX_BROKEN", what + " is broken or cut off: " + problem + ".", uri, null,
        "ISO/IEC 14496-12 §4.2");
  }

  // ---------------------------------------------------------------- segments

  /** @param init null when the initialization section couldn't be loaded */
  static List<Finding> segment(Mp4File init, Mp4File s, String uri) {
    List<Finding> out = new ArrayList<>();
    if (s.broken() != null) {
      out.add(broken(s, "The segment", uri));
    }
    if (s.limited()) {
      return out;
    }
    if (s.fragments.isEmpty()) {
      if (s.broken() == null) {
        out.add(new Finding(Severity.ERROR, "FMP4_NO_FRAGMENT", s.movies > 0
            ? "The segment is a whole MP4 file and not a fragment of one: it has 'moov', but no 'moof'."
            : "The segment has no 'moof' box, so there is nothing to play in it.", uri, null, HLS));
      }
      return out;
    }
    if (init == null || init.movies == 0) {
      return out;
    }
    tracks(init, s, uri, out);
    addressing(s, uri, out);
    times(init, s, uri, out);
    if (s.broken() == null) { // otherwise the rest follows from it
      encryption(init, s, uri, out);
    }
    if (s.broken() != null || data(s, uri, out)) {
      pictures(init, s, uri, out);
    }
    return out;
  }

  private static void tracks(Mp4File init, Mp4File s, String uri, List<Finding> out) {
    if (s.broken() == null && s.fragments.stream().anyMatch(f -> f.parts.isEmpty())) {
      out.add(new Finding(Severity.ERROR, "FMP4_NO_FRAGMENT", "A 'moof' box of the segment has no 'traf' box, so it belongs to no "
          + "track.", uri, null, HLS));
    }
    List<Part> parts = parts(s);
    parts.stream().filter(p -> p.header && init.track(p.trackId) == null).findFirst().ifPresent(p -> out.add(new Finding(Severity.ERROR,
        "FMP4_TRACK_UNKNOWN", "The segment has samples for track " + p.trackId + ", but the initialization section describes "
        + (init.tracks.size() == 1 ? "only track " + init.tracks.get(0).id : init.tracks.size() + " others")
        + ". Players can't use them. It may be the initialization section of another quality.", uri, null, HLS)));
    if (s.broken() == null && parts.stream().anyMatch(p -> p.time == null)) {
      out.add(new Finding(Severity.ERROR, "FMP4_TIME_MISSING", "A fragment has no 'tfdt' box, which says when it plays. Players can't "
          + "place it after a seek or a change of the quality.", uri, null, HLS));
    }
  }

  static List<Part> parts(Mp4File s) {
    return s.fragments.stream().flatMap(f -> f.parts.stream()).toList();
  }

  private static void addressing(Mp4File s, String uri, List<Finding> out) {
    String problem = null;
    for (Fragment f : s.fragments) {
      if (f.parts.stream().anyMatch(p -> (p.flags & 1) != 0)) {
        problem = "'tfhd' has a base-data-offset, a position in a file that players don't have as a whole";
      } else if (f.parts.size() > 1 && f.parts.stream().anyMatch(p -> (p.flags & 0x20000) == 0)) {
        problem = "a fragment has several tracks, but their positions don't count from its beginning (default-base-is-moof)";
      }
    }
    if (problem != null) {
      out.add(new Finding(Severity.ERROR, "FMP4_ADDRESSING_INVALID", "The positions of the samples must be relative to their fragment: "
          + problem + ". Browsers refuse such segments.", uri, null, HLS));
    }
  }

  /** Whether all samples are in the media data of the segment, as they must be. */
  private static boolean data(Mp4File s, String uri, List<Finding> out) {
    List<Box> media = s.top.stream().filter(b -> b.type().equals("mdat")).toList();
    for (Fragment f : s.fragments) {
      for (Part p : f.parts) {
        for (Run r : p.runs) {
          long from = r.at;
          long to = r.at + r.bytes;
          if (r.at != Mp4File.ELSEWHERE && r.bytes > 0 && media.stream().noneMatch(m -> m.from() <= from && to <= m.to())) {
            out.add(new Finding(Severity.ERROR, "FMP4_SAMPLES_OUTSIDE", String.format("The samples of track %d are said to be at bytes "
                + "%d to %d, but the segment has %s there. Its end is missing, or the positions are wrong.", p.trackId, from, to,
                media.isEmpty() ? "no media data ('mdat')" : "no media data ('mdat'), or not all of it"), uri, null,
                "ISO/IEC 14496-12 §8.8.8"));
            return false;
          }
        }
      }
    }
    return true;
  }

  /** The fragments of a segment must follow each other. */
  private static void times(Mp4File init, Mp4File s, String uri, List<Finding> out) {
    Map<Long, Long> ends = new HashMap<>();
    for (Part p : parts(s)) {
      Track t = init.track(p.trackId);
      if (t == null || p.time == null || t.timescale == 0 || !t.video() && !t.audio()) {
        continue;
      }
      Long end = ends.get(p.trackId);
      double gap = end == null ? 0 : (double) (p.time - end) / t.timescale;
      if (Math.abs(gap) > ROUNDING) {
        out.add(gap(gap, t.video() ? "video" : "audio", "A fragment inside this segment", uri));
        return;
      }
      Long duration = p.duration();
      ends.put(p.trackId, duration == null ? null : (Long) (p.time + duration));
    }
  }

  static Finding gap(double seconds, String type, String what, String uri) {
    return new Finding(Severity.WARNING, "FMP4_TIME_GAP", String.format(Locale.ROOT, "%s starts %.3fs %s the %s before it ends "
        + "('tfdt' and the durations of the samples don't add up). Players can stall there, or sound and picture drift apart.", what,
        Math.abs(seconds), seconds > 0 ? "after" : "before", type), uri, null, "RFC 8216 §3");
  }

  private static void encryption(Mp4File init, Mp4File s, String uri, List<Finding> out) {
    for (Part p : parts(s)) {
      Track t = init.track(p.trackId);
      Entry e = t == null ? null : entry(t, p);
      if (e != null && e.isProtected() && e.ivSize() > 0 && !t.keyGroups && !p.keyGroups && p.first() != null && !p.senc
          && !(p.saiz && p.saio)) {
        out.add(new Finding(Severity.ERROR, "FMP4_ENCRYPTION_DATA_MISSING", "The samples of track " + t.id + " are encrypted, but the "
            + "segment has neither a 'senc' box nor 'saiz' and 'saio' with their initialization vectors. They can't be decrypted, "
            + "even with the right key.", uri, null, "ISO/IEC 23001-7 §7"));
        return;
      }
    }
  }

  static Entry entry(Track t, Part p) {
    return p.description >= 1 && p.description <= t.entries.size() ? t.entries.get((int) p.description - 1) : null;
  }

  // ---------------------------------------------------------------- pictures

  /** What the first bytes of a picture say. */
  private record Picture(boolean readable, boolean key, boolean intra, boolean sequence) {}

  /** Compares what the container says about the pictures with the pictures themselves, when they aren't encrypted. */
  private static void pictures(Mp4File init, Mp4File s, String uri, List<Finding> out) {
    boolean first = true;
    int wrong = 0;
    int looked = 0;
    for (Part p : parts(s)) {
      Track t = init.track(p.trackId);
      Entry e = t == null || !t.video() ? null : entry(t, p);
      if (e == null || e.scheme() != null || e.isProtected() || e.nalLength() == 0 || !AVC.contains(e.format()) && !HEVC.contains(e.format())) {
        continue;
      }
      boolean hevc = HEVC.contains(e.format());
      for (Run r : p.runs) {
        for (Sample sample : r.samples) {
          if (sample.at() < 0 || sample.size() == 0 || sample.at() + sample.size() > s.data.length || looked++ > MAX_PICTURES) {
            continue;
          }
          Picture picture = look(s, (int) sample.at(), (int) (sample.at() + sample.size()), e.nalLength(), hevc);
          if (!picture.readable()) {
            out.add(new Finding(Severity.ERROR, "FMP4_NAL_LENGTHS_WRONG", "The lengths inside a picture don't add up to its size, so it "
                + "can't be decoded. The stream may still have the start codes of MPEG-TS, or the sizes in 'trun' are wrong.", uri, null, NAL));
            return;
          }
          if (first) {
            first = false;
            if (!e.parameterSets() && !picture.sequence()) {
              out.add(new Finding(Severity.ERROR, "FMP4_PARAMETER_SETS_MISSING", "Neither the initialization section nor the first picture "
                  + "of the segment has the parameter sets of the video (" + e.format() + (IN_BAND.contains(e.format())
                  ? ", which allows them in the pictures" : "") + "). A decoder can't start here.", uri, null, NAL));
            }
            if (picture.key() && !sample.sync()) {
              out.add(new Finding(Severity.WARNING, "FMP4_KEY_FRAME_FLAG_WRONG", "The segment starts with a key frame, but its flags say that "
                  + "it isn't one. Players may not start here or change the quality.", uri, null, "ISO/IEC 14496-12 §8.8.3"));
            }
          }
          wrong += sample.sync() && !picture.key() && !picture.intra() ? 1 : 0;
        }
      }
    }
    if (wrong > 0) {
      out.add(new Finding(Severity.WARNING, "FMP4_KEY_FRAME_FLAG_WRONG", wrong + " picture(s) of the segment are marked as key frames, but "
          + "need others to be decoded. After a seek, players show gray or broken pictures.", uri, null, "ISO/IEC 14496-12 §8.8.3"));
    }
  }

  private static Picture look(Mp4File f, int from, int to, int nalLength, boolean hevc) {
    byte[] b = f.data;
    boolean key = false;
    boolean intra = false;
    boolean sequence = false;
    boolean coded = false;
    int at = from;
    while (at < to) {
      if (to - at < nalLength) {
        return new Picture(false, false, false, false);
      }
      long length = 0;
      for (int i = 0; i < nalLength; i++) {
        length = length << 8 | b[at + i] & 0xFF;
      }
      at += nalLength;
      if (length > to - at) {
        return new Picture(false, false, false, false);
      }
      if (length == 0) {
        continue;
      }
      int type = hevc ? b[at] >> 1 & 0x3F : b[at] & 0x1F;
      sequence |= type == (hevc ? 33 : 7);
      if (!coded && (hevc ? type < 32 : type >= 1 && type <= 5)) {
        coded = true;
        key = hevc ? type >= 16 && type <= 23 : type == 5;
        intra = !hevc && type != 5 && intraSlice(b, at + 1, Math.min(to, at + 12));
      }
      at += (int) length;
    }
    // Without a coded picture, there is nothing to say about it.
    return new Picture(true, key, intra || !coded, sequence);
  }

  /** H.264 streams with open GOPs start at I pictures that aren't IDR. The slice type is the second number. */
  private static boolean intraSlice(byte[] b, int from, int to) {
    int[] bit = {from * 8};
    number(b, bit, to * 8);
    int type = number(b, bit, to * 8);
    return type < 0 || type % 5 == 2 || type % 5 == 4;
  }

  /** An Exp-Golomb number, or -1. */
  private static int number(byte[] b, int[] bit, int end) {
    int zeros = 0;
    while (bit[0] < end && (b[bit[0] >> 3] >> 7 - (bit[0] & 7) & 1) == 0) {
      zeros++;
      bit[0]++;
    }
    if (zeros > 20 || bit[0] + zeros >= end) {
      return -1;
    }
    int v = 0;
    for (int i = 0; i <= zeros; i++, bit[0]++) {
      v = v << 1 | b[bit[0] >> 3] >> 7 - (bit[0] & 7) & 1;
    }
    return v - 1;
  }
}
