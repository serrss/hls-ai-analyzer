package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.probe.Mp4File.Edit;
import ai.hlsanalyzer.probe.Mp4File.Entry;
import ai.hlsanalyzer.probe.Mp4File.Fragment;
import ai.hlsanalyzer.probe.Mp4File.Part;
import ai.hlsanalyzer.probe.Mp4File.Run;
import ai.hlsanalyzer.probe.Mp4File.Sample;
import ai.hlsanalyzer.probe.Mp4File.Track;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The Common Media Application Format (ISO/IEC 23000-19), which allows less than fMP4 does so that one set of files works in HLS
 * and DASH. Only for streams that say that they follow it, or when somebody asks for it.
 */
final class CmafRules {

  private static final String CMAF = "ISO/IEC 23000-19 §";

  private CmafRules() {}

  /** The structural brand that an initialization section names, {@code cmf2} or {@code cmfc}, or null. */
  static String brand(Mp4File init) {
    return init == null || init.brands == null ? null : init.brands.contains("cmf2") ? "cmf2" : init.brands.contains("cmfc") ? "cmfc" : null;
  }

  static List<Finding> init(Mp4File init, String uri) {
    List<Finding> out = new ArrayList<>();
    String brand = brand(init);
    if (brand == null) {
      out.add(new Finding(Severity.WARNING, "CMAF_BRAND_MISSING", "The initialization section doesn't say that it is CMAF: 'ftyp' has "
          + "neither the brand 'cmfc' nor 'cmf2'" + (init.brands == null ? "" : ", but " + String.join(", ", init.brands)) + ".", uri, null,
          CMAF + "7.2"));
    }
    if (init.movies == 0) {
      return out; // FMP4_INIT_INVALID
    }
    if (init.tracks.size() > 1) {
      out.add(new Finding(Severity.ERROR, "CMAF_SEVERAL_TRACKS", "The segments have " + init.tracks.size() + " tracks ("
          + String.join(", ", init.tracks.stream().map(CmafRules::name).toList()) + "). CMAF has one in each file"
          + (init.tracks.stream().anyMatch(Track::video) && init.tracks.stream().anyMatch(Track::audio)
          ? ": audio belongs into a playlist of its own, named with EXT-X-MEDIA." : "."), uri, null, CMAF + "7.3.2"));
    }
    if (!init.top.isEmpty() && init.brands != null && !init.top.get(0).type().equals("ftyp")) {
      header(out, "'ftyp' must be the first box", "7.3.2", uri);
    }
    if (init.movies > 1) {
      header(out, "it has more than one 'moov' box", "7.3.2", uri);
    }
    if (!init.movieHeaderFirst) {
      header(out, "'mvhd' must be the first box in 'moov'", "7.3.2", uri);
    }
    if (init.has("meta") || init.has("udta")) {
      header(out, "metadata ('meta' or 'udta') must be inside 'moov' or a track, not beside it", "7.5.2", uri);
    }
    for (Track t : init.tracks) {
      edits(t, "cmf2".equals(brand), uri, out);
      for (Entry e : t.entries) {
        if (e.scheme() != null && !e.scheme().equals("cenc") && !e.scheme().equals("cbcs")) {
          out.add(new Finding(Severity.ERROR, "CMAF_ENCRYPTION_INVALID", "The " + name(t) + " track is encrypted with '" + e.scheme()
              + "'. CMAF allows 'cenc' and 'cbcs'.", uri, null, CMAF + "8.2"));
          break;
        }
      }
    }
    return out;
  }

  private static void header(List<Finding> out, String problem, String clause, String uri) {
    out.add(new Finding(Severity.ERROR, "CMAF_HEADER_INVALID", "The initialization section isn't a CMAF header: " + problem + ".", uri,
        null, CMAF + clause));
  }

  private static String name(Track t) {
    return t.video() ? "video" : t.audio() ? "audio" : t.handler.equals("text") || t.handler.equals("subt") ? "subtitles" : t.handler.equals("clcp") ? "captions"
        : "'" + t.handler + "'";
  }

  private static void edits(Track t, boolean strict, String uri, List<Finding> out) {
    if (t.editLists == 0) {
      return;
    }
    if (strict && t.video()) {
      out.add(new Finding(Severity.ERROR, "CMAF_EDIT_LIST_INVALID", "The video has an edit list, which the brand 'cmf2' doesn't allow. "
          + "Negative composition offsets in 'trun' do the same.", uri, null, CMAF + "7.7.2"));
      return;
    }
    Edit e = t.edits.isEmpty() ? null : t.edits.get(0);
    String problem = t.editLists > 1 || t.edits.size() != 1 ? "it has " + (t.editLists > 1 ? "several lists" : t.edits.size() + " entries") + ", and only one is allowed" : e.rate() != 0x10000
        ? "its rate must be 1" : e.duration() != 0 ? "its duration must be 0, because it is for the whole stream" : null;
    if (problem != null) {
      out.add(new Finding(Severity.WARNING, "CMAF_EDIT_LIST_INVALID", "The edit list of the " + name(t) + " isn't one of CMAF: " + problem
          + ". Players may shift this track against the others.", uri, null, CMAF + "7.5.13"));
    }
  }

  // ---------------------------------------------------------------- segments

  static List<Finding> segment(Mp4File init, Mp4File s, String uri) {
    List<Finding> out = new ArrayList<>();
    if (init == null || init.movies == 0 || s.fragments.isEmpty()) {
      return out; // reported by Mp4Rules
    }
    String structure = structure(init, s);
    if (structure != null) {
      out.add(new Finding(Severity.ERROR, "CMAF_FRAGMENT_INVALID", "The segment has a fragment that isn't allowed in CMAF: " + structure + ".",
          uri, null, CMAF + "7.5"));
    }
    Part part = s.fragments.get(0).parts.isEmpty() ? null : s.fragments.get(0).parts.get(0);
    Track t = part == null ? null : init.track(part.trackId);
    if (t == null) {
      return out;
    }
    Sample first = part.first();
    if (t.video() && first != null && !first.sync()) {
      out.add(new Finding(Severity.ERROR, "CMAF_SEGMENT_NO_KEY_FRAME", "The segment doesn't start with a key frame, or it isn't marked as "
          + "one. In CMAF, every segment begins a new fragment that can be decoded on its own.", uri, null, CMAF + "9.2.8"));
    }
    composition(t, part, "cmf2".equals(brand(init)), uri, out);
    s.events.stream().filter(e -> t.timescale != 0 && e.timescale() != t.timescale).findFirst().ifPresent(e -> out.add(new Finding(
        Severity.WARNING, "CMAF_EVENT_TIMESCALE", "An event message ('emsg') counts " + e.timescale() + " units per second, and the track "
        + t.timescale + ". They must be the same.", uri, null, CMAF + "7.4.5")));
    return out;
  }

  private static String structure(Mp4File init, Mp4File s) {
    for (Fragment f : s.fragments) {
      if (f.parts.size() > 1 && init.tracks.size() == 1) {
        return "it has " + f.parts.size() + " 'traf' boxes for one track";
      }
      if (f.dataBoxes != 1) {
        return f.dataBoxes == 0 ? "there is no 'mdat' box behind 'moof'" : "there are " + f.dataBoxes + " 'mdat' boxes behind 'moof', "
            + "and one is allowed";
      }
      for (Part p : f.parts) {
        if ((p.flags & 0x20000) == 0) {
          return "'tfhd' lacks the flag default-base-is-moof";
        }
        for (Run r : p.runs) {
          if (!r.dataOffset) {
            return "'trun' doesn't say where its samples are (data-offset-present)";
          }
          if (r.version != 0 && r.version != 1) {
            return "'trun' has version " + r.version;
          }
        }
      }
    }
    return null;
  }

  /** The first picture of a fragment to be shown must be shown at the time of the fragment. */
  private static void composition(Track t, Part p, boolean strict, String uri, List<Finding> out) {
    if (!t.video() || p.runs.isEmpty() || t.timescale == 0) {
      return;
    }
    if (strict && p.runs.get(0).version != 1) {
      out.add(new Finding(Severity.ERROR, "CMAF_COMPOSITION_INVALID", "'trun' of the video has version 0. The brand 'cmf2' needs version 1.",
          uri, null, CMAF + "7.7.3"));
      return;
    }
    if (p.runs.get(0).version != 1 || t.editLists > 0) {
      return;
    }
    long time = 0;
    long earliest = Long.MAX_VALUE;
    for (Run r : p.runs) {
      for (Sample s : r.samples) {
        earliest = Math.min(earliest, time + s.offset());
        time += s.duration();
      }
    }
    if (earliest != Long.MAX_VALUE && Math.abs(earliest) > Mp4Rules.ROUNDING * t.timescale) {
      out.add(new Finding(Severity.WARNING, "CMAF_COMPOSITION_INVALID", String.format(Locale.ROOT, "The first picture is shown %.3fs %s the "
          + "time of its fragment ('tfdt'). In CMAF, they are the same, so that the picture matches the sound without an edit list.",
          Math.abs(earliest) / (double) t.timescale, earliest > 0 ? "after" : "before"), uri, null, CMAF + "7.5.17"));
    }
  }
}
