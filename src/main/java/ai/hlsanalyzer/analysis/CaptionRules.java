package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.probe.Captions;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Whether the subtitles and captions that a master playlist promises are there. Closed captions are inside the video, where
 * nothing in a playlist shows that a transcoder lost them.
 */
final class CaptionRules {

  /** Fewer segments can be a moment without any text. */
  private static final int ENOUGH = 3;
  private static final String REFERENCE = "RFC 8216 §4.3.4.2";

  /** A variant and what is known about its segments. */
  record Quality(String name, Variant variant, List<SegmentReport> segments) {

    List<SegmentReport> readable() {
      return segments.stream().filter(s -> s.captions() != null).toList();
    }

    boolean has() {
      return readable().stream().anyMatch(s -> s.captions().present());
    }

    Set<String> channels() {
      Set<String> out = new TreeSet<>();
      readable().forEach(s -> out.addAll(s.captions().channels()));
      return out;
    }
  }

  private CaptionRules() {}

  /** @param subtitles what the checked subtitle playlists have, by the rendition */
  static List<Finding> check(Playlist master, List<Quality> qualities, Map<Rendition, List<SegmentReport>> subtitles) {
    List<Finding> out = new ArrayList<>();
    String source = master.uri() == null ? "(input)" : master.uri().toString();
    codecs(master, subtitles, source, out);
    List<Quality> known = qualities.stream().filter(q -> !q.readable().isEmpty()).toList();
    if (!known.isEmpty()) {
      missing(master, known, source, out);
      undeclared(master, known, source, out);
      partly(known, source, out);
    }
    return out;
  }

  private static List<Rendition> declared(Playlist master, Variant v) {
    String group = v.attributes().getOrNull("CLOSED-CAPTIONS");
    return group == null ? List.of() : master.renditions().stream().filter(r -> "CLOSED-CAPTIONS".equals(r.type()) && group.equals(r.groupId())).toList();
  }

  private static void missing(Playlist master, List<Quality> known, String source, List<Finding> out) {
    List<Quality> promised = known.stream().filter(q -> !declared(master, q.variant()).isEmpty()).toList();
    if (promised.isEmpty()) {
      return;
    }
    List<Quality> without = promised.stream().filter(q -> !q.has()).toList();
    int most = promised.stream().mapToInt(q -> q.readable().size()).max().orElse(0);
    if (without.size() == promised.size()) {
      boolean sure = most >= ENOUGH;
      out.add(new Finding(sure ? Severity.WARNING : Severity.INFO, "CAPTIONS_MISSING", "The playlist promises closed captions ("
          + String.join(", ", names(declared(master, promised.get(0).variant()))) + "), but there are none in the checked segments. "
          + (sure ? "Viewers can turn them on and see nothing." : "To be sure, check more of them with --segments 5 --sample spread."), source,
          promised.get(0).variant().line(), REFERENCE));
    } else if (without.isEmpty() && most >= ENOUGH && promised.stream().allMatch(q -> q.channels().isEmpty())) {
      out.add(new Finding(Severity.INFO, "CAPTIONS_EMPTY", "The video has caption data, but no text in any of the checked segments. If people speak in them, "
          + "the captions got lost before the encoder.", source, promised.get(0).variant().line(), null));
    }
  }

  private static List<String> names(List<Rendition> captions) {
    return captions.stream().map(r -> r.attributes().get("INSTREAM-ID").orElse("?") + (r.attributes().has("LANGUAGE") ? " " + r.attributes().getOrNull("LANGUAGE")
        : "")).distinct().toList();
  }

  private static void undeclared(Playlist master, List<Quality> known, String source, List<Finding> out) {
    Set<String> channels = new TreeSet<>();
    int line = 0;
    boolean none = false;
    boolean any = false;
    for (Quality q : known) {
      Set<String> declared = new TreeSet<>();
      declared(master, q.variant()).forEach(r -> declared.add(r.attributes().get("INSTREAM-ID").orElse("")));
      any |= !declared.isEmpty();
      Set<String> found = q.channels();
      boolean analog = found.stream().anyMatch(c -> c.startsWith("CC"));
      for (String c : found) {
        // Encoders put the same captions into both standards, so one of them is enough.
        if (!(analog && c.startsWith("SERVICE")) && !declared.contains(c) && !declared.contains(twin(c))) {
          channels.add(c);
          line = line == 0 ? q.variant().line() : line;
          none |= "NONE".equals(q.variant().attributes().getOrNull("CLOSED-CAPTIONS"));
        }
      }
    }
    if (!channels.isEmpty()) {
      out.add(new Finding(Severity.WARNING, "CAPTIONS_NOT_DECLARED", "The video has closed captions (" + String.join(", ", channels) + ")"
          + (none ? ", but the playlist says CLOSED-CAPTIONS=NONE, so players don't offer them."
          : any ? " that the playlist doesn't declare, although it declares others. Players don't offer them, or can't say in which language they are."
          : ", but the playlist doesn't declare them. Players don't offer them, or can't say in which language they are.")
          + " Add an EXT-X-MEDIA with TYPE=CLOSED-CAPTIONS and INSTREAM-ID=\"" + channels.iterator().next() + "\".", source, line, REFERENCE));
    }
  }

  /** The channel of the other standard that usually has the same captions, or an empty text. */
  private static String twin(String channel) {
    return switch (channel) {
      case "CC1" -> "SERVICE1";
      case "CC2", "CC3" -> "SERVICE2";
      case "SERVICE1" -> "CC1";
      case "SERVICE2" -> "CC3";
      default -> "";
    };
  }

  /** The same moment must have captions in all qualities, or they disappear when the player switches. */
  private static void partly(List<Quality> known, String source, List<Finding> out) {
    Map<Long, Quality> with = new HashMap<>();
    known.forEach(q -> q.readable().stream().filter(s -> s.captions().present()).forEach(s -> with.putIfAbsent(s.sequence(), q)));
    Map<Quality, Quality> without = new LinkedHashMap<>();
    for (Quality q : known) {
      if (!q.has()) {
        q.readable().stream().map(s -> with.get(s.sequence())).filter(o -> o != null).findFirst().ifPresent(o -> without.put(q, o));
      }
    }
    if (!without.isEmpty()) {
      Map.Entry<Quality, Quality> first = without.entrySet().iterator().next();
      out.add(new Finding(Severity.WARNING, "CAPTIONS_NOT_IN_ALL_QUALITIES", "The closed captions are missing in " + (without.size() == 1 ? "this quality"
          : without.size() + " qualities") + ": " + String.join(", ", without.keySet().stream().map(Quality::name).limit(5).toList()) + (without.size() > 5
          ? " and more" : "") + ". In the same segment, " + first.getValue().name() + " has them. They disappear when the player switches.", source,
          first.getKey().variant().line(), REFERENCE));
    }
  }

  // ---------------------------------------------------------------- IMSC

  private static void codecs(Playlist master, Map<Rendition, List<SegmentReport>> subtitles, String source, List<Finding> out) {
    Set<String> groups = new TreeSet<>();
    subtitles.forEach((r, segments) -> {
      if (r.groupId() != null && segments.stream().anyMatch(s -> "stpp".equals(s.textFormat()))) {
        groups.add(r.groupId());
      }
    });
    List<Variant> without = master.variants().stream().filter(v -> groups.contains(v.attributes().get("SUBTITLES").orElse("")) && v.attributes().has("CODECS")
        && !v.attributes().get("CODECS").orElse("").contains("stpp")).toList();
    if (!without.isEmpty()) {
      out.add(new Finding(Severity.WARNING, "IMSC_CODECS_MISSING", "The subtitles are IMSC, but CODECS doesn't say so in " + (without.size() == master.variants()
          .size() ? "any variant" : without.size() + " of " + master.variants().size() + " variants") + ". Add stpp.ttml.im1t, so that players know before they "
          + "load anything whether they can show them.", source, without.get(0).line(), REFERENCE));
    }
  }
}
