package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.drm.DrmRules;
import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.security.Secrets;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.PlaylistValidator;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.URI;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What is different between two streams that should be alike: staging and production, before and after a change of the encoder,
 * or the same stream from two CDNs. Qualities and languages are matched by what they are and not by their address, so other file
 * names make no difference. Needs only the text of the playlists.
 */
public final class StreamComparison {

  public enum Change { ADDED, REMOVED, CHANGED }

  /**
   * One difference, from the reference to the stream.
   *
   * @param change     ADDED when only the stream has it, REMOVED when only the reference has it
   * @param area       stream, quality, audio, subtitles, captions or video
   * @param where      the qualities or languages that it is about; empty for the whole stream
   * @param everywhere whether these are all that could be compared
   * @param what       the property that changed, or null when a quality or language was added or removed
   * @param effect     what it means for players and viewers, or null when there is nothing to add
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Difference(Change change, String area, List<String> where, boolean everywhere, String what, String before,
                           String after, String effect) {

    private static final int MAX_PLACES = 3;

    /** What it is about, in words: {@code 1280x720}, {@code all qualities} or {@code audio English}. */
    @JsonIgnore
    public String subject() {
      if (where.isEmpty()) {
        return "stream";
      }
      if (everywhere) {
        return area.equals("quality") ? "all qualities" : "all " + area;
      }
      String names = where.size() <= MAX_PLACES ? String.join("; ", where)
          : String.join("; ", where.subList(0, MAX_PLACES)) + " and " + (where.size() - MAX_PLACES) + " more";
      return area.equals("quality") ? names : area + " " + names;
    }

    /** What happened to it: {@code Codecs: avc1 → hvc1}, or {@code removed}. */
    @JsonIgnore
    public String text() {
      return change == Change.CHANGED ? what + ": " + before + " → " + after : change == Change.ADDED ? "added" : "removed";
    }
  }

  /** A check that found something more often in one of them. @param before how often in the reference */
  public record Mistake(Severity severity, String code, int before, int after, String message) {

    /** {@code new}, {@code gone} or both numbers. */
    @JsonIgnore
    public String text() {
      return before == 0 ? "new" : after == 0 ? "gone" : "found " + before + " → " + after + " times";
    }
  }

  /**
   * @param reference what the stream was compared with
   * @param playlists how many media playlists could be compared
   */
  public record Result(String reference, int playlists, List<Difference> differences, List<Mistake> mistakes, List<String> notes) {

    @JsonIgnore
    public String headline() {
      String mistakesToo = mistakes.isEmpty() ? "" : ", and " + mistakes.size() + (mistakes.size() == 1 ? " check that finds" : " checks that find")
          + " something more or less often";
      return differences.isEmpty() ? "No differences" + (mistakes.isEmpty() ? "" : " in the playlists" + mistakesToo)
          : differences.size() + (differences.size() == 1 ? " difference" : " differences") + mistakesToo;
    }

    Result redacted() {
      return new Result(Secrets.redact(reference), playlists, differences.stream().map(d -> new Difference(d.change, d.area,
          d.where.stream().map(Secrets::redact).toList(), d.everywhere, d.what, hide(d.before), hide(d.after), d.effect)).toList(),
          mistakes.stream().map(m -> new Mistake(m.severity, m.code, m.before, m.after, Secrets.redact(m.message))).toList(),
          notes.stream().map(Secrets::redact).toList());
    }

    private static String hide(String s) {
      return s == null ? null : Secrets.redact(s);
    }
  }

  private static final int MAX_DIFFERENCES = 300;
  private static final int MAX_TEXT = 120;
  /** In seconds since 1970. */
  private static final double YEAR_10000 = 253_402_300_800.0;
  /** A day. Nobody has longer segments, so a longer target duration is a mistake that needs no calculation. */
  private static final long MAX_TARGET = 86_400;
  private static final String NOT_GIVEN = "not given";

  private final Side before;
  private final Side after;
  private final Map<List<Object>, Row> rows = new LinkedHashMap<>();
  private final List<String> notes = new ArrayList<>();
  private int compared;

  private StreamComparison(Side before, Side after) {
    this.before = before;
    this.after = after;
  }

  /**
   * @param reference each a list of playlists, first the one that a player opens
   * @param known     what the checks found in the reference
   * @param found     what they found in the stream
   */
  public static Result compare(List<Document> reference, List<Finding> known, List<Document> stream, List<Finding> found) {
    StreamComparison c = new StreamComparison(new Side(reference), new Side(stream));
    c.streams();
    List<Difference> all = c.rows.values().stream().map(Row::difference).sorted(Comparator.comparing(StreamComparison::order)).toList();
    if (all.size() > MAX_DIFFERENCES) {
      c.notes.add("Only the first " + MAX_DIFFERENCES + " of " + all.size() + " differences are listed.");
    }
    return new Result(String.valueOf(reference.get(0).requested()), c.compared, all.stream().limit(MAX_DIFFERENCES).toList(),
        mistakes(known, found), List.copyOf(c.notes));
  }

  /** First what concerns everybody, then what is missing. */
  private static int order(Difference d) {
    return d.area.equals("stream") ? 0 : d.change == Change.REMOVED ? 1 : d.change == Change.ADDED ? 2 : d.everywhere ? 3 : 4;
  }

  // ---------------------------------------------------------------- what is compared

  private static final class Side {
    final Playlist top;
    final Map<URI, Playlist> media = new HashMap<>();

    Side(List<Document> documents) {
      Document first = documents.get(0);
      top = PlaylistParser.parse(first.text() == null ? "" : first.text(), first.uri());
      for (Document d : documents.subList(1, documents.size())) {
        if (d.text() != null) {
          Playlist p = PlaylistParser.parse(d.text(), d.uri(), top.variables());
          if (p.startsWithExtM3u() && p.isMedia()) {
            media.putIfAbsent(d.requested(), p);
          }
        }
      }
    }

    Set<String> drm() {
      Set<String> out = new TreeSet<>();
      for (Playlist p : media.values()) {
        add(out, p);
      }
      add(out, top);
      return out;
    }

    /** Whether something that the other side has, and this one hasn't, is really not there. Maybe its playlist couldn't be loaded. */
    boolean knowsAsMuchAs(Side other) {
      return media.size() >= other.media.size() || Stream.concat(top.variants().stream().map(Variant::resolvedUri),
          top.renditions().stream().map(Rendition::resolvedUri)).filter(Objects::nonNull).allMatch(media::containsKey);
    }

    private static void add(Set<String> out, Playlist p) {
      List<String> systems = DrmRules.systems(p);
      out.addAll(systems == null ? List.of() : systems);
    }
  }

  private record Pair<T>(T before, T after) {}

  /** Differences with the same content become one, for several qualities or languages. */
  private record Row(Change change, String area, String what, String before, String after, String effect, int total,
                     List<String> where) {
    Difference difference() {
      return new Difference(change, area, List.copyOf(where), total > 1 && where.size() == total, what, before, after, effect);
    }
  }

  private void add(Change change, String area, String where, int total, String what, String a, String b, String effect) {
    List<Object> same = new ArrayList<>(List.of(change, area));
    java.util.Collections.addAll(same, what, a, b, effect);
    Row row = rows.computeIfAbsent(same, k -> new Row(change, area, what, cut(a), cut(b), effect, total, new ArrayList<>()));
    if (where != null) {
      row.where.add(cut(where));
    }
  }

  /** Reports a property when its values differ. A null stands for one that isn't given. */
  private boolean changed(Place place, String what, String a, String b, String effect) {
    if (Objects.equals(a, b)) {
      return false;
    }
    add(Change.CHANGED, place.area, place.name, place.total, what, a == null ? NOT_GIVEN : a, b == null ? NOT_GIVEN : b, effect);
    return true;
  }

  /** @param total how many places of this kind are compared */
  private record Place(String area, String name, int total) {}

  private static final Place STREAM = new Place("stream", null, 0);

  // ---------------------------------------------------------------- the stream

  private void streams() {
    if (!before.top.startsWithExtM3u() || !after.top.startsWithExtM3u()) {
      notes.add((before.top.startsWithExtM3u() ? "The stream" : "What it was compared with") + " isn't an HLS playlist: its first "
          + "line is not #EXTM3U.");
      return;
    }
    if (before.top.isMaster() != after.top.isMaster()) {
      changed(STREAM, "Playlist", kind(before.top), kind(after.top), after.top.isMaster() ? null
          : "Players can't adapt to the connection, because there is only one quality.");
      return;
    }
    Set<String> a = before.drm();
    Set<String> b = after.drm();
    if ((a.containsAll(b) || before.knowsAsMuchAs(after)) && (b.containsAll(a) || after.knowsAsMuchAs(before))) {
      changed(STREAM, "DRM", a.isEmpty() ? "none" : String.join(", ", a), b.isEmpty() ? "none" : String.join(", ", b), lostDrm(a, b));
    }
    if (!before.top.isMaster()) {
      compared = 1;
      media(new Place("stream", null, 0), before.top, after.top);
      return;
    }
    master();
  }

  private static String kind(Playlist p) {
    return p.isMaster() ? "a master playlist with " + p.variants().size() + (p.variants().size() == 1 ? " quality" : " qualities")
        : "a single media playlist";
  }

  private static String lostDrm(Set<String> a, Set<String> b) {
    if (b.isEmpty()) {
      return "No key in the playlists is for a DRM system any more.";
    }
    List<String> lost = new ArrayList<>();
    if (a.contains("FairPlay") && !b.contains("FairPlay")) {
      lost.add("Safari, iPhone and Apple TV need FairPlay.");
    }
    if (a.contains("Widevine") && !b.contains("Widevine")) {
      lost.add("Chrome, Firefox and Android need Widevine.");
    }
    if (a.contains("PlayReady") && !b.contains("PlayReady")) {
      lost.add("Xbox and many TVs need PlayReady.");
    }
    return lost.isEmpty() ? null : String.join(" ", lost);
  }

  private void master() {
    Playlist a = before.top;
    Playlist b = after.top;
    Set<String> videoA = families(a, true);
    Set<String> videoB = families(b, true);
    List<String> gone = videoA.stream().filter(f -> !videoB.contains(f)).toList();
    changed(STREAM, "Video codecs", words(videoA), words(videoB), gone.isEmpty() || videoB.isEmpty() ? null
        : "Devices that can only play " + String.join(" or ", gone) + " have nothing to play.");
    changed(STREAM, "Audio codecs", words(families(a, false)), words(families(b, false)), null);

    List<Pair<Variant>> variants = match(a.variants(), b.variants(), VARIANTS);
    Map<Variant, String> namesA = names(a.variants());
    Map<Variant, String> namesB = names(b.variants());
    if (!a.variants().isEmpty() && !b.variants().isEmpty()) {
      Variant first = variants.stream().filter(p -> p.before == a.variants().get(0)).findFirst().orElseThrow().after;
      if (first != b.variants().get(0) && !namesA.get(a.variants().get(0)).equals(namesB.get(b.variants().get(0)))) {
        changed(STREAM, "First quality", namesA.get(a.variants().get(0)), namesB.get(b.variants().get(0)),
            "Many players start with the one that is listed first.");
      }
    }
    int previewsA = a.iFrameVariants().size();
    int previewsB = b.iFrameVariants().size();
    changed(STREAM, "I-frame playlists", String.valueOf(previewsA), String.valueOf(previewsB), previewsB == 0
        ? "Players that use them have no preview pictures for seeking." : null);
    changed(STREAM, "Content steering", yes(a.has("EXT-X-CONTENT-STEERING")), yes(b.has("EXT-X-CONTENT-STEERING")), null);
    changed(STREAM, "Independent segments", yes(a.has("EXT-X-INDEPENDENT-SEGMENTS")), yes(b.has("EXT-X-INDEPENDENT-SEGMENTS")), null);
    changed(STREAM, "Version", String.valueOf(a.effectiveVersion()), String.valueOf(b.effectiveVersion()), null);

    for (Pair<Variant> p : variants) {
      if (p.after == null) {
        add(Change.REMOVED, "quality", namesA.get(p.before), 0, null, null, null, lostQuality(p.before, b.variants()));
      } else if (p.before == null) {
        add(Change.ADDED, "quality", namesB.get(p.after), 0, null, null, null, null);
      }
    }
    int total = (int) variants.stream().filter(p -> p.before != null && p.after != null).count();
    for (Pair<Variant> p : variants) {
      if (p.before != null && p.after != null) {
        quality(new Place("quality", namesB.get(p.after), total), p.before, p.after);
      }
    }
    List<Pair<Rendition>> renditions = match(a.renditions(), b.renditions(), RENDITIONS);
    renditions(renditions);
    media(variants, renditions, namesB);
  }

  private static String lostQuality(Variant lost, List<Variant> left) {
    long pixels = pixels(lost);
    long best = left.stream().mapToLong(StreamComparison::pixels).max().orElse(0);
    if (best > 0 && pixels > best) {
      return "The largest picture is now " + cut(left.stream().filter(v -> pixels(v) == best).findFirst().orElseThrow()
          .attributes().getOrNull("RESOLUTION")) + ".";
    }
    Long least = left.stream().map(Variant::bandwidth).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(null);
    return lost.bandwidth() != null && least != null && lost.bandwidth() < 0.9 * least
        ? "Connections slower than " + bitrate(least) + " have no quality that fits." : null;
  }

  private static long pixels(Variant v) {
    int[] r = v.resolution();
    return r == null ? 0 : (long) r[0] * r[1];
  }

  private void quality(Place place, Variant a, Variant b) {
    AttributeList x = a.attributes();
    AttributeList y = b.attributes();
    changed(place, "Resolution", x.getOrNull("RESOLUTION"), y.getOrNull("RESOLUTION"), null);
    if (!bitrate(place, "Bandwidth", a.bandwidth(), b.bandwidth())) {
      bitrate(place, "Average bandwidth", a.averageBandwidth(), b.averageBandwidth());
    }
    if (!new TreeSet<>(a.codecs()).equals(new TreeSet<>(b.codecs()))) {
      changed(place, "Codecs", a.codecs().isEmpty() ? null : String.join(",", a.codecs()),
          b.codecs().isEmpty() ? null : String.join(",", b.codecs()), null);
    }
    changed(place, "Frame rate", frameRate(a), frameRate(b), null);
    changed(place, "Dynamic range", range(a), range(b), null);
    changed(place, "HDCP level", x.get("HDCP-LEVEL").orElse("NONE"), y.get("HDCP-LEVEL").orElse("NONE"), null);
    changed(place, "Audio", audio(before.top, a), audio(after.top, b), null);
  }

  /** Another container alone makes a difference of two or three percent. */
  private boolean bitrate(Place place, String what, Long a, Long b) {
    return (a == null || b == null || Math.abs(a - b) > 0.05 * Math.max(a, b))
        && changed(place, what, a == null ? null : bitrate(a), b == null ? null : bitrate(b), null);
  }

  /** Whether the audio has playlists of its own. */
  private static String audio(Playlist master, Variant v) {
    String group = v.attributes().getOrNull("AUDIO");
    return group != null && master.renditions().stream().anyMatch(r -> "AUDIO".equals(r.type()) && group.equals(r.groupId())
        && r.resolvedUri() != null) ? "in its own playlist" : "with the video";
  }

  // ---------------------------------------------------------------- audio, subtitles and captions

  private void renditions(List<Pair<Rendition>> pairs) {
    Map<Rendition, String> namesA = renditionNames(before.top.renditions());
    Map<Rendition, String> namesB = renditionNames(after.top.renditions());
    for (Pair<Rendition> p : pairs) {
      if (p.after == null || p.before == null) {
        Rendition r = p.after == null ? p.before : p.after;
        Change change = p.after == null ? Change.REMOVED : Change.ADDED;
        add(change, area(r), (p.after == null ? namesA : namesB).get(r), 0, null, null, null,
            change == Change.REMOVED && !sameLanguage(r, after.top) ? "No longer there for viewers to choose." : null);
      }
    }
    Map<String, Long> totals = pairs.stream().filter(p -> p.before != null && p.after != null)
        .collect(Collectors.groupingBy(p -> area(p.after), Collectors.counting()));
    for (Pair<Rendition> p : pairs) {
      if (p.before == null || p.after == null) {
        continue;
      }
      Place place = new Place(area(p.after), namesB.get(p.after), totals.get(area(p.after)).intValue());
      for (String[] property : RENDITION_PROPERTIES) {
        String otherwise = property.length > 2 ? property[2] : null;
        changed(place, property[1], p.before.attributes().get(property[0]).orElse(otherwise),
            p.after.attributes().get(property[0]).orElse(otherwise), null);
      }
    }
  }

  /** The attribute, what to call it, and its value when it isn't there. */
  private static final String[][] RENDITION_PROPERTIES = {{"NAME", "Name"}, {"LANGUAGE", "Language"}, {"CHANNELS", "Channels"},
      {"DEFAULT", "Default", "NO"}, {"AUTOSELECT", "Autoselect", "NO"}, {"FORCED", "Forced", "NO"},
      {"CHARACTERISTICS", "Characteristics", "none"}};

  private static boolean sameLanguage(Rendition r, Playlist p) {
    return r.attributes().has("LANGUAGE") && p.renditions().stream().anyMatch(o -> Objects.equals(r.type(), o.type())
        && Objects.equals(r.attributes().getOrNull("LANGUAGE"), o.attributes().getOrNull("LANGUAGE"))
        && Objects.equals(r.attributes().getOrNull("CHARACTERISTICS"), o.attributes().getOrNull("CHARACTERISTICS")));
  }

  private static String area(Rendition r) {
    return switch (r.type() == null ? "" : r.type()) {
      case "SUBTITLES" -> "subtitles";
      case "CLOSED-CAPTIONS" -> "captions";
      case "VIDEO" -> "video";
      default -> "audio";
    };
  }

  // ---------------------------------------------------------------- media playlists

  private record Both(Place place, Playlist before, Playlist after) {}

  private void media(List<Pair<Variant>> variants, List<Pair<Rendition>> renditions, Map<Variant, String> names) {
    List<Both> all = new ArrayList<>();
    Set<URI> seen = new LinkedHashSet<>();
    int missing = 0;
    Map<Rendition, String> renditionNames = renditionNames(after.top.renditions());
    for (Pair<Variant> p : variants) {
      if (p.before != null && p.after != null && p.after.resolvedUri() != null && seen.add(p.after.resolvedUri())) {
        missing += both(all, "quality", names.get(p.after), p.before.resolvedUri(), p.after.resolvedUri());
      }
    }
    for (Pair<Rendition> p : renditions) {
      if (p.before != null && p.after != null && p.after.resolvedUri() != null && p.before.resolvedUri() != null
          && seen.add(p.after.resolvedUri())) {
        missing += both(all, area(p.after), renditionNames.get(p.after), p.before.resolvedUri(), p.after.resolvedUri());
      }
    }
    Map<String, Long> totals = all.stream().collect(Collectors.groupingBy(m -> m.place.area, Collectors.counting()));
    all.forEach(m -> media(new Place(m.place.area, m.place.name, totals.get(m.place.area).intValue()), m.before, m.after));
    compared = all.size();
    if (missing > 0) {
      notes.add(missing + " of " + (missing + compared) + " media playlists were not loaded from both, so their segments are not "
          + "compared.");
    }
  }

  private int both(List<Both> all, String area, String name, URI a, URI b) {
    Playlist x = before.media.get(a);
    Playlist y = after.media.get(b);
    if (x == null || y == null) {
      return 1;
    }
    all.add(new Both(new Place(area, name, 0), x, y));
    return 0;
  }

  private void media(Place place, Playlist a, Playlist b) {
    changed(place, "Version", String.valueOf(a.effectiveVersion()), String.valueOf(b.effectiveVersion()), null);
    if (a.segments().isEmpty() || b.segments().isEmpty()) {
      changed(place, "Segments", String.valueOf(a.segments().size()), String.valueOf(b.segments().size()), null);
      return;
    }
    boolean sameKind = !changed(place, "Kind", live(a), live(b), null);
    String containerA = container(a);
    String containerB = container(b);
    if (containerA != null && containerB != null) {
      changed(place, "Container", containerA, containerB, null);
    }
    changed(place, "Encryption", encryption(a), encryption(b), encryption(b).equals("none")
        ? "Anybody can play it without a key." : null);
    changed(place, "Part duration", seconds(a.partTarget()), seconds(b.partTarget()), null);
    changed(place, "Program date and time", yes(a.has("EXT-X-PROGRAM-DATE-TIME")), yes(b.has("EXT-X-PROGRAM-DATE-TIME")), null);
    changed(place, "Byte ranges", yes(a.has("EXT-X-BYTERANGE")), yes(b.has("EXT-X-BYTERANGE")), null);

    double usualA = usual(a);
    double usualB = usual(b);
    boolean sameLength = Math.abs(usualA - usualB) <= Math.max(0.1, 0.02 * Math.max(usualA, usualB));
    if (!sameLength) {
      changed(place, "Segment duration", seconds(usualA), seconds(usualB), null);
    }
    if (sameLength || b.isLive()) { // in a VOD playlist it only follows from the duration of the segments
      changed(place, "Target duration", seconds(a.targetDuration()), seconds(b.targetDuration()), b.isLive() && !b.isLowLatency()
          && plausible(a.targetDuration()) && plausible(b.targetDuration()) ? "Players stay about three of these behind live: "
          + 3 * a.targetDuration() + " s before, " + 3 * b.targetDuration() + " s now." : null);
    }
    if (!sameKind) {
      return;
    }
    if (b.isLive()) {
      window(place, a, b);
    } else {
      onDemand(place, a, b, sameLength);
    }
  }

  private void onDemand(Place place, Playlist a, Playlist b, boolean sameLength) {
    if (Math.abs(a.totalDuration() - b.totalDuration()) > 0.5) {
      changed(place, "Length", time(a.totalDuration(), b.totalDuration()), time(b.totalDuration(), a.totalDuration()), null);
    }
    if (sameLength) {
      List<MediaSegment> x = a.segments();
      List<MediaSegment> y = b.segments();
      double atA = 0;
      double atB = 0;
      for (int i = 0; i < Math.min(x.size(), y.size()); i++) {
        if (Math.abs(atA - atB) > 0.1) {
          changed(place, "Segment " + (i + 1) + " starts at", time(atA, atB), time(atB, atA), "From there on, the two can't replace each other "
              + "segment by segment.");
          break;
        }
        atA += x.get(i).duration() == null ? 0 : x.get(i).duration();
        atB += y.get(i).duration() == null ? 0 : y.get(i).duration();
      }
    }
    changed(place, "Discontinuities", String.valueOf(a.count("EXT-X-DISCONTINUITY")), String.valueOf(b.count("EXT-X-DISCONTINUITY")),
        null);
    changed(place, "Date ranges", String.valueOf(a.count("EXT-X-DATERANGE")), String.valueOf(b.count("EXT-X-DATERANGE")), null);
    changed(place, "Gaps", String.valueOf(a.count("EXT-X-GAP")), String.valueOf(b.count("EXT-X-GAP")), null);
  }

  private static boolean plausible(Long target) {
    return target != null && target <= MAX_TARGET;
  }

  /** A live playlist changes while the other one is loaded, so only what is more than that counts. */
  private void window(Place place, Playlist a, Playlist b) {
    double target = Math.max(a.targetDuration() == null ? 10 : a.targetDuration(), b.targetDuration() == null ? 10 : b.targetDuration());
    if (Math.abs(a.totalDuration() - b.totalDuration()) > 2 * target) {
      changed(place, "Length of the window", time(a.totalDuration(), b.totalDuration()), time(b.totalDuration(), a.totalDuration()), "This is how far viewers can go back.");
    }
    Double endA = end(a);
    Double endB = end(b);
    if (endA != null && endB != null && Math.abs(endA - endB) > Math.max(3 * target, 15)) {
      changed(place, "Newest media", clock(endA), clock(endB), (endB < endA ? "The stream is behind by " : "The stream is ahead by ")
          + time(Math.abs(endA - endB)) + ".");
    }
  }

  /** When the newest segment ends, in seconds since 1970, or null without a date. */
  private static Double end(Playlist p) {
    double later = 0;
    for (int i = p.segments().size() - 1; i >= 0; i--) {
      MediaSegment s = p.segments().get(i);
      later += s.duration() == null ? 0 : s.duration();
      OffsetDateTime date = PlaylistValidator.parseDateTime(s.programDateTime());
      if (date != null) {
        double end = date.toEpochSecond() + date.getNano() / 1e9 + later;
        return end >= 0 && end < YEAR_10000 ? end : null;
      }
      if (s.discontinuity()) {
        return null;
      }
    }
    return null;
  }

  private static String clock(double epoch) {
    OffsetDateTime t = OffsetDateTime.of(1970, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).plusSeconds((long) epoch);
    return t.getYear() + "-" + two(t.getMonthValue()) + "-" + two(t.getDayOfMonth()) + " " + two(t.getHour()) + ":" + two(t.getMinute())
        + ":" + two(t.getSecond()) + " UTC";
  }

  private static String two(int n) {
    return (n < 10 ? "0" : "") + n;
  }

  private static String live(Playlist p) {
    return p.hasEndList() ? "VOD" : "EVENT".equals(p.playlistType()) ? "event" : "live";
  }

  private static double usual(Playlist p) {
    List<Double> all = p.segments().stream().map(MediaSegment::duration).filter(Objects::nonNull).sorted().toList();
    return all.isEmpty() ? 0 : all.get(all.size() / 2);
  }

  private static String container(Playlist p) {
    if (p.segments().stream().anyMatch(s -> s.map() != null)) {
      return "fMP4";
    }
    String path = path(p.segments().get(0).uri()).toLowerCase(Locale.ROOT);
    String end = path.substring(path.lastIndexOf('.') + 1);
    return switch (end) {
      case "ts", "m2ts" -> "MPEG-TS";
      case "vtt", "webvtt" -> "WebVTT";
      case "aac", "mp3", "ac3", "ec3" -> "packed audio";
      default -> null;
    };
  }

  private static String encryption(Playlist p) {
    Set<String> methods = new LinkedHashSet<>();
    for (MediaSegment s : p.segments()) {
      Key k = s.key();
      methods.add(k == null || k.method() == null || k.method().equals("NONE") ? "none" : k.method());
    }
    return methods.stream().sorted().limit(5).collect(Collectors.joining(" and "));
  }

  // ---------------------------------------------------------------- mistakes

  private static List<Mistake> mistakes(List<Finding> known, List<Finding> found) {
    Map<String, Integer> a = count(known);
    Map<String, Integer> b = count(found);
    Set<String> codes = new LinkedHashSet<>(b.keySet());
    codes.addAll(a.keySet());
    List<Mistake> out = new ArrayList<>();
    for (String code : codes) {
      int x = a.getOrDefault(code, 0);
      int y = b.getOrDefault(code, 0);
      if (x != y) {
        Finding f = (y > 0 ? found : known).stream().filter(o -> o.code().equals(code)).findFirst().orElseThrow();
        out.add(new Mistake(f.severity(), code, x, y, f.ownMessage()));
      }
    }
    // What got worse comes first, and the most severe of it.
    out.sort(Comparator.comparing((Mistake m) -> m.after < m.before).thenComparing(Mistake::severity));
    return List.copyOf(out);
  }

  private static Map<String, Integer> count(List<Finding> findings) {
    Map<String, Integer> out = new LinkedHashMap<>();
    findings.forEach(f -> out.merge(f.code(), 1 + f.alsoIn().size(), Integer::sum));
    return out;
  }

  // ---------------------------------------------------------------- what belongs together

  /** Each rule says how far apart two are, or null when they don't belong together. Those that fit a rule are paired, the closest first. */
  private static <T> List<Pair<T>> match(List<T> before, List<T> after, List<BiFunction<T, T, Double>> rules) {
    List<T> a = before.subList(0, Math.min(before.size(), Analyzer.MAX_PLAYLISTS));
    List<T> b = after.subList(0, Math.min(after.size(), Analyzer.MAX_PLAYLISTS));
    int[] of = new int[b.size()];
    java.util.Arrays.fill(of, -1);
    boolean[] taken = new boolean[a.size()];
    for (BiFunction<T, T, Double> rule : rules) {
      List<double[]> candidates = new ArrayList<>();
      for (int i = 0; i < a.size(); i++) {
        for (int k = 0; k < b.size() && !taken[i]; k++) {
          Double distance = of[k] >= 0 ? null : rule.apply(a.get(i), b.get(k));
          if (distance != null) {
            candidates.add(new double[] {distance, Math.abs(i - k), i, k});
          }
        }
      }
      candidates.sort(Comparator.<double[]>comparingDouble(c -> c[0]).thenComparingDouble(c -> c[1]).thenComparingDouble(c -> c[2]));
      for (double[] c : candidates) {
        int i = (int) c[2];
        int k = (int) c[3];
        if (!taken[i] && of[k] < 0) {
          taken[i] = true;
          of[k] = i;
        }
      }
    }
    List<Pair<T>> out = new ArrayList<>();
    for (int k = 0; k < b.size(); k++) {
      out.add(new Pair<>(of[k] < 0 ? null : a.get(of[k]), b.get(k)));
    }
    for (int i = 0; i < a.size(); i++) {
      if (!taken[i]) {
        out.add(new Pair<>(a.get(i), null));
      }
    }
    return out;
  }

  private static final List<BiFunction<Variant, Variant, Double>> VARIANTS = List.of(
      (a, b) -> same(a, b, v -> v.attributes().getOrNull("RESOLUTION")) && same(a, b, v -> families(v, true))
          && same(a, b, StreamComparison::range) && same(a, b, v -> families(v, false)) && same(a, b, StreamComparison::frameRate)
          ? distance(a, b) : null,
      (a, b) -> a.resolution() != null && same(a, b, v -> v.attributes().getOrNull("RESOLUTION")) && same(a, b, v -> families(v, true))
          && same(a, b, StreamComparison::range) ? distance(a, b) : null,
      (a, b) -> a.resolution() != null && same(a, b, v -> v.attributes().getOrNull("RESOLUTION")) ? distance(a, b) : null,
      (a, b) -> a.uri() != null && b.uri() != null && path(a.uri()).equals(path(b.uri())) ? 0.0 : null);

  private static final List<BiFunction<Rendition, Rendition, Double>> RENDITIONS = List.of(
      renditions("GROUP-ID", "LANGUAGE", "NAME"), renditions("LANGUAGE", "NAME", "CHANNELS"), renditions("LANGUAGE", "NAME"),
      (a, b) -> a.attributes().has("LANGUAGE") ? renditions("LANGUAGE", "CHARACTERISTICS").apply(a, b) : null,
      (a, b) -> Objects.equals(a.type(), b.type()) && a.attributes().has("URI") && b.attributes().has("URI")
          && path(a.attributes().getOrNull("URI")).equals(path(b.attributes().getOrNull("URI"))) ? 0.0 : null);

  private static BiFunction<Rendition, Rendition, Double> renditions(String... attributes) {
    return (a, b) -> {
      if (!Objects.equals(a.type(), b.type())) {
        return null;
      }
      for (String name : attributes) {
        if (!Objects.equals(a.attributes().getOrNull(name), b.attributes().getOrNull(name))) {
          return null;
        }
      }
      return 0.0;
    };
  }

  private static <T> boolean same(T a, T b, Function<T, Object> property) {
    return Objects.equals(property.apply(a), property.apply(b));
  }

  private static double distance(Variant a, Variant b) {
    Long x = a.bandwidth();
    Long y = b.bandwidth();
    return x == null || y == null || x <= 0 || y <= 0 ? 0 : Math.abs(Math.log((double) x / y));
  }

  // ---------------------------------------------------------------- names

  /** The resolution, with as much more as it takes to tell them apart. */
  private static Map<Variant, String> names(List<Variant> variants) {
    List<Function<Variant, String>> more = List.of(
        v -> v.resolution() != null ? v.attributes().getOrNull("RESOLUTION") : families(v, true).isEmpty() && !v.codecs().isEmpty()
            ? "audio only" : v.bandwidth() == null ? "unnamed" : bitrate(v.bandwidth()),
        v -> String.join("+", families(v, true)), v -> range(v).equals("SDR") ? "" : range(v),
        v -> v.bandwidth() == null ? "" : bitrate(v.bandwidth()), v -> String.join("+", families(v, false)));
    return names(variants, more);
  }

  private static Map<Rendition, String> renditionNames(List<Rendition> renditions) {
    return names(renditions, List.of(r -> area(r) + "\n" + (r.name() != null ? r.name() : r.attributes().get("LANGUAGE").orElse("unnamed")),
        r -> r.attributes().get("CHANNELS").map(c -> c + " channels").orElse(""), r -> r.groupId() == null ? "" : r.groupId()));
  }

  private static <T> Map<T, String> names(List<T> all, List<Function<T, String>> parts) {
    Map<T, String> out = new java.util.IdentityHashMap<>();
    all.forEach(t -> out.put(t, parts.get(0).apply(t)));
    for (Function<T, String> part : parts.subList(1, parts.size())) {
      Map<String, List<T>> groups = all.stream().collect(Collectors.groupingBy(out::get, LinkedHashMap::new, Collectors.toList()));
      for (List<T> group : groups.values()) {
        if (group.stream().map(part).distinct().count() > 1) {
          group.forEach(t -> out.put(t, out.get(t) + (part.apply(t).isEmpty() ? "" : ", " + part.apply(t))));
        }
      }
    }
    Map<String, Integer> used = new HashMap<>();
    for (T t : all) {
      int n = used.merge(out.get(t), 1, Integer::sum);
      out.put(t, (n == 1 ? out.get(t) : out.get(t) + " (" + n + ")").replaceFirst("^[a-z]+\n", ""));
    }
    return out;
  }

  // ---------------------------------------------------------------- values

  private static Set<String> families(Playlist master, boolean video) {
    Set<String> out = new TreeSet<>();
    master.variants().forEach(v -> out.addAll(families(v, video)));
    return out;
  }

  private static Set<String> families(Variant v, boolean video) {
    Set<String> out = new TreeSet<>();
    for (String codec : v.codecs()) {
      String c = codec.toLowerCase(Locale.ROOT);
      String type = c.contains(".") ? c.substring(0, c.indexOf('.')) : c;
      String picture = switch (type) {
        case "avc1", "avc3" -> "H.264";
        case "hvc1", "hev1" -> "HEVC";
        case "dvh1", "dvhe", "dvav", "dva1", "dav1" -> "Dolby Vision";
        case "av01" -> "AV1";
        case "vp08", "vp09" -> "VP" + type.charAt(3);
        default -> null;
      };
      String sound = switch (type) {
        case "mp4a" -> c.equals("mp4a.40.34") || c.equals("mp4a.6b") || c.equals("mp4a.69") ? "MP3" : c.equals("mp4a.40.42") ? "xHE-AAC" : "AAC";
        case "ac-3" -> "AC-3";
        case "ec-3" -> "E-AC-3";
        case "ac-4" -> "AC-4";
        case "flac" -> "FLAC";
        case "opus" -> "Opus";
        case "alac" -> "ALAC";
        default -> null;
      };
      String name = video ? picture : sound;
      if (name != null) {
        out.add(name);
      }
    }
    return out;
  }

  private static String words(Collection<String> names) {
    return names.isEmpty() ? null : String.join(", ", names);
  }

  private static String range(Variant v) {
    return v.attributes().get("VIDEO-RANGE").orElse("SDR");
  }

  private static String frameRate(Variant v) {
    return v.attributes().decimal("FRAME-RATE").map(f -> number(f, 2)).orElse(null);
  }

  private static String bitrate(long bits) {
    return bits < 1_000_000 ? Math.round(bits / 1000.0) + " kbps" : number(bits / 1_000_000.0, 2) + " Mbps";
  }

  private static String yes(boolean b) {
    return b ? "yes" : "no";
  }

  private static String seconds(Number n) {
    return n == null ? null : number(n.doubleValue(), 2) + " s";
  }

  /** A duration, such as 4.5 s or 1:02:30. */
  private static String time(double seconds) {
    return seconds < 59.95 ? number(seconds, 1) + " s" : minutes(seconds);
  }

  /** @param like a duration next to it, so that both are written the same way */
  private static String time(double seconds, double like) {
    return Math.max(seconds, like) < 59.95 ? time(seconds) : minutes(seconds);
  }

  private static String minutes(double seconds) {
    long all = Math.round(seconds * 10);
    long whole = all / 10;
    String rest = two((int) (whole % 60)) + (all % 10 != 0 ? "." + all % 10 : "");
    return whole < 3600 ? whole / 60 + ":" + rest : whole / 3600 + ":" + two((int) (whole / 60 % 60)) + ":" + rest;
  }

  /** Without zeros at the end. */
  private static String number(double d, int digits) {
    String s = String.format(Locale.ROOT, "%." + digits + "f", d);
    int end = s.length();
    while (s.charAt(end - 1) == '0') {
      end--;
    }
    return s.substring(0, s.charAt(end - 1) == '.' ? end - 1 : end);
  }

  private static String path(String uri) {
    int end = uri.length();
    for (char c : new char[] {'?', '#'}) {
      end = uri.indexOf(c) >= 0 ? Math.min(end, uri.indexOf(c)) : end;
    }
    return uri.substring(0, end);
  }

  private static String cut(String s) {
    if (s == null || s.length() <= MAX_TEXT) {
      return s;
    }
    s = Secrets.redact(s); // a credential that loses its end can't be recognized any more
    if (s.length() <= MAX_TEXT) {
      return s;
    }
    int end = Character.isHighSurrogate(s.charAt(MAX_TEXT - 1)) ? MAX_TEXT - 1 : MAX_TEXT;
    return s.substring(0, end) + "…";
  }
}
