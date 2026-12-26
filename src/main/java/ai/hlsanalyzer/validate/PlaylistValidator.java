package ai.hlsanalyzer.validate;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.ByteRange;
import ai.hlsanalyzer.playlist.IFrameVariant;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Part;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Variant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Deterministic RFC 8216 checks on a single parsed playlist. Every rule cites the section it
 * enforces. Checks that need more than one playlist (variants vs. master) or the media itself live
 * in {@code Analyzer} and {@code SegmentChecker}.
 */
public final class PlaylistValidator {

  private static final String RFC = "RFC 8216 ";
  static final Set<String> DEPRECATED_TAGS = Set.of("EXT-X-ALLOW-CACHE");
  /** The newest version that RFC 8216bis describes. */
  private static final int NEWEST_VERSION = 13;
  private static final Set<String> KEY_METHODS = Set.of("NONE", "AES-128", "SAMPLE-AES");
  /** Methods the RFC 8216bis draft adds; clients MAY support them, and they MUST NOT carry an IV. */
  private static final Set<String> BIS_KEY_METHODS = Set.of("SAMPLE-AES-CTR", "AES-256-GCM");
  private static final Set<String> MEDIA_TYPES = Set.of("AUDIO", "VIDEO", "SUBTITLES", "CLOSED-CAPTIONS");
  private static final Set<String> VIDEO_CODEC_PREFIXES = Set.of(
      "avc1", "avc3", "hvc1", "hev1", "dvh1", "dvhe", "av01", "vp09", "vp08");
  private static final Pattern IV = Pattern.compile("0[xX][0-9a-fA-F]{32}");
  private static final Pattern INSTREAM_ID = Pattern.compile("CC[1-4]|SERVICE([1-9]|[1-5][0-9]|6[0-3])");
  private static final Pattern SIGNED_FLOAT = Pattern.compile("-?\\d+(\\.\\d+)?");
  /** RFC 8216 examples also use {@code +0000} and leave the seconds' fraction at any length. */
  private static final DateTimeFormatter COMPACT_OFFSET = new DateTimeFormatterBuilder()
      .append(DateTimeFormatter.ISO_LOCAL_DATE_TIME).appendOffset("+HHmm", "Z").toFormatter(Locale.ROOT);
  private static final Pattern DECIMAL_FLOAT = Pattern.compile("\\d+(\\.\\d+)?");

  private final Playlist p;
  private final String source;
  private final List<Finding> findings = new ArrayList<>();

  private PlaylistValidator(Playlist p) {
    this.p = p;
    this.source = p.uri() == null ? "(input)" : p.uri().toString();
  }

  public static List<Finding> validate(Playlist playlist) {
    PlaylistValidator v = new PlaylistValidator(playlist);
    v.run();
    return List.copyOf(v.findings);
  }

  private void run() {
    checkFileLevel();
    findings.addAll(AttributeRules.check(p, source));
    checkRepeatedTags();
    checkVersion();
    checkStart();
    checkUnknownTags();
    if (p.isMixed()) {
      add(Severity.ERROR, "MIXED_PLAYLIST",
          "Playlist contains both master playlist tags (variants, renditions) and media playlist tags "
              + "(segments, target duration). A playlist must be one or the other.",
          null, "§4.3.3, §4.3.4");
    }
    switch (p.type()) {
      case MEDIA -> checkMedia();
      case MASTER -> checkMaster();
      case UNKNOWN -> add(Severity.ERROR, "NOT_A_PLAYLIST",
          "No master or media playlist tags and no segment URIs were found.", null, "§4");
    }
  }

  // ---------------------------------------------------------------- file level

  private void checkFileLevel() {
    if (p.hasBom()) {
      add(Severity.ERROR, "BOM", "Playlist starts with a byte order mark (BOM); playlists must not contain one.",
          1, "§4.1");
    }
    if (!p.startsWithExtM3u()) {
      add(Severity.ERROR, "MISSING_EXTM3U", "The first line must be #EXTM3U.", 1, "§4.3.1.1");
    }
    if (!p.controlCharLines().isEmpty()) {
      add(Severity.ERROR, "CONTROL_CHARACTERS",
          "Control characters are not allowed in playlists; found on " + lines(p.controlCharLines()) + ".",
          p.controlCharLines().get(0), "§4.1");
    }
    if (!p.tabLines().isEmpty()) {
      // Deliberately line-less and count-less so identical findings across playlists merge into one.
      add(Severity.INFO, "TAB_CHARACTER",
          "Contains tab characters (U+0009), for example as an empty EXTINF title. The RFC disallows control "
              + "characters, but common segmenters write this and players accept it.",
          null, "§4.1");
    }
    if (!p.whitespaceLines().isEmpty()) {
      add(Severity.WARNING, "WHITESPACE",
          "Leading or trailing spaces on " + lines(p.whitespaceLines()) + "; whitespace is only allowed "
              + "where a tag explicitly permits it.",
          p.whitespaceLines().get(0), "§4.1");
    }
    for (int line : p.invalidUriLines()) {
      add(Severity.ERROR, "INVALID_URI", "Not a valid URI (characters such as spaces must be percent-encoded).",
          line, "§4.1");
    }
    checkReservedParameters();
    p.undefinedVariables().forEach((name, at) -> addBis(Severity.ERROR, "UNDEFINED_VARIABLE", "{$" + name + "} is used "
        + "on " + at.size() + " line(s), but no EXT-X-DEFINE before them defines it. Players must refuse the "
        + "playlist.", at.get(0), "EXT-X-DEFINE"));
    p.variableProblems().forEach((line, problem) -> addBis(Severity.ERROR, "UNDEFINED_VARIABLE", problem
        + " Players must refuse the playlist.", line, "EXT-X-DEFINE"));
    p.unavailableVariables().forEach((name, line) -> {
      if (!p.variableProblems().containsKey(line)) {
        addBis(Severity.INFO, "VARIABLE_NOT_AVAILABLE", "The value of {$" + name + "} comes from the master playlist or "
            + "the playlist's URL, which this analysis doesn't have. URIs that use it were not checked.", line,
            "EXT-X-DEFINE");
      }
    });
  }

  /** RFC 8216 §7: the features of the playlist that need a minimum protocol version, by that version. */
  static TreeMap<Integer, List<String>> versionNeeds(Playlist p) {
    TreeMap<Integer, List<String>> needs = new TreeMap<>();
    for (Tag t : p.tags("EXT-X-KEY")) {
      AttributeList a = t.attributes();
      if (a.has("IV")) {
        needs.computeIfAbsent(2, k -> new ArrayList<>()).add("IV attribute (line " + t.line() + ")");
      }
      if (a.has("KEYFORMAT") || a.has("KEYFORMATVERSIONS")) {
        needs.computeIfAbsent(5, k -> new ArrayList<>()).add("KEYFORMAT/KEYFORMATVERSIONS (line " + t.line() + ")");
      }
    }
    p.segments().stream()
        .filter(s -> s.durationText() != null && s.durationText().contains("."))
        .findFirst()
        .ifPresent(s -> needs.computeIfAbsent(3, k -> new ArrayList<>())
            .add("floating-point EXTINF durations (line " + s.extinfLine() + ")"));
    p.first("EXT-X-BYTERANGE").ifPresent(t -> needs.computeIfAbsent(4, k -> new ArrayList<>())
        .add("EXT-X-BYTERANGE (line " + t.line() + ")"));
    p.first("EXT-X-I-FRAMES-ONLY").ifPresent(t -> needs.computeIfAbsent(4, k -> new ArrayList<>())
        .add("EXT-X-I-FRAMES-ONLY (line " + t.line() + ")"));
    p.first("EXT-X-MAP").ifPresent(t -> {
      int v = p.iFramesOnly() ? 5 : 6;
      needs.computeIfAbsent(v, k -> new ArrayList<>()).add("EXT-X-MAP (line " + t.line() + ")");
    });
    for (Rendition r : p.renditions()) {
      String id = r.attributes().getOrNull("INSTREAM-ID");
      if (id != null && id.startsWith("SERVICE")) {
        needs.computeIfAbsent(7, k -> new ArrayList<>()).add("INSTREAM-ID " + id + " (line " + r.line() + ")");
      }
    }
    // Section 8 of RFC 8216bis, which adds these.
    p.first("EXT-X-DEFINE").ifPresent(t -> needs.computeIfAbsent(8, k -> new ArrayList<>()).add("EXT-X-DEFINE (line " + t.line() + ")"));
    p.first("EXT-X-SKIP").ifPresent(t -> {
      boolean dates = t.attributes().has("RECENTLY-REMOVED-DATERANGES");
      needs.computeIfAbsent(dates ? 10 : 9, k -> new ArrayList<>()).add("EXT-X-SKIP" + (dates ? " with RECENTLY-REMOVED-DATERANGES" : "")
          + " (line " + t.line() + ")");
    });
    p.tags("EXT-X-DEFINE").stream().filter(t -> t.attributes().has("QUERYPARAM")).findFirst().ifPresent(t ->
        needs.computeIfAbsent(11, k -> new ArrayList<>()).add("QUERYPARAM (line " + t.line() + ")"));
    // Version 13 is for INSTREAM-ID outside of closed captions, see MEDIA_INSTREAM_ID_NOT_CC.
    p.tags().stream().filter(t -> AttributeRules.hasAttributes(t.name())).forEach(t -> t.attributes().asMap().keySet().stream()
        .filter(name -> name.startsWith("REQ-")).findFirst().ifPresent(name -> {
          if (!needs.containsKey(12)) {
            needs.computeIfAbsent(12, k -> new ArrayList<>()).add(name + " (line " + t.line() + ")");
          }
        }));
    return needs;
  }

  private void checkVersion() {
    List<Tag> versions = p.tags("EXT-X-VERSION");
    if (versions.size() > 1) {
      add(Severity.ERROR, "VERSION_DUPLICATE", "EXT-X-VERSION appears " + versions.size() + " times; at most once "
          + "is allowed.", versions.get(1).line(), "§4.3.1.2");
    }
    if (!versions.isEmpty() && p.version() == null) {
      add(Severity.ERROR, "VERSION_INVALID", "EXT-X-VERSION must be a decimal integer.", versions.get(0).line(),
          "§4.3.1.2");
    }

    if (p.version() != null && p.version() > NEWEST_VERSION) {
      addBis(Severity.WARNING, "VERSION_UNKNOWN", "EXT-X-VERSION is " + p.version() + ", but the newest version is " + NEWEST_VERSION
          + ". Players must not play a version that they don't know.", versions.get(0).line(), "Protocol Version Compatibility");
    }

    TreeMap<Integer, List<String>> needs = versionNeeds(p);
    if (!needs.isEmpty()) {
      int required = needs.lastKey();
      int declared = p.effectiveVersion();
      if (declared < required) {
        List<String> reasons = needs.tailMap(declared + 1).values().stream().flatMap(List::stream).toList();
        Integer line = versions.isEmpty() ? 1 : versions.get(0).line();
        findings.add(new Finding(Severity.ERROR, "VERSION_TOO_LOW",
            "Uses features that need EXT-X-VERSION " + required + " but declares "
                + (p.version() != null ? String.valueOf(declared)
                    : versions.isEmpty() ? "none (version 1)" : "an invalid version (treated as 1)") + ": "
                + String.join(", ", reasons) + ".",
            source, line, required <= 7 ? RFC + "§7" : "RFC 8216bis §8"));
      }
    }

    int effective = p.effectiveVersion();
    if (effective >= 6) {
      for (Variant v : p.variants()) {
        if (v.attributes().has("PROGRAM-ID")) {
          add(Severity.WARNING, "PROGRAM_ID_REMOVED", "PROGRAM-ID was removed in protocol version 6.", v.line(), "§7");
        }
      }
    }
    for (Tag t : p.tags()) {
      if (DEPRECATED_TAGS.contains(t.name())) {
        add(effective >= 7 ? Severity.WARNING : Severity.INFO, "DEPRECATED_TAG",
            t.name() + " was removed in protocol version 7; clients ignore it.", t.line(), "§7");
      }
    }
  }

  private void checkStart() {
    for (Tag t : p.tags("EXT-X-START")) {
      AttributeList a = t.attributes();
      String offset = a.getOrNull("TIME-OFFSET");
      if (offset == null) {
        add(Severity.ERROR, "START_MISSING_TIME_OFFSET", "EXT-X-START requires TIME-OFFSET.", t.line(), "§4.3.5.2");
      } else if (!SIGNED_FLOAT.matcher(offset).matches()) {
        add(Severity.ERROR, "START_INVALID_TIME_OFFSET", "TIME-OFFSET must be a signed decimal number.", t.line(),
            "§4.3.5.2");
      }
      checkStartIsInside(t, offset);
      a.get("PRECISE").filter(v -> !v.equals("YES") && !v.equals("NO")).ifPresent(v ->
          add(Severity.ERROR, "START_INVALID_PRECISE", "PRECISE must be YES or NO.", t.line(), "§4.3.5.2"));
    }
  }

  /** Where to start has to be in the playlist, and not so close to the live edge that there is nothing to load ahead. */
  private void checkStartIsInside(Tag t, String text) {
    Long target = p.targetDuration();
    if (text == null || !SIGNED_FLOAT.matcher(text).matches() || p.segments().isEmpty() || p.skippedSegments() > 0) {
      return;
    }
    double offset = Double.parseDouble(text);
    double total = p.totalDuration();
    if (Math.abs(offset) > total + 1) { // the sum of rounded durations isn't exact
      add(Severity.WARNING, "START_OUTSIDE_PLAYLIST", "TIME-OFFSET is " + trim(offset) + "s, but the playlist lasts only "
          + trim(total) + "s. Players start at the " + (offset > 0 ? "end" : "beginning") + ".", t.line(), "§4.3.5.2");
    } else if (!p.hasEndList() && p.parts().isEmpty() && target != null && !targetTooLong(target)
        && !(isEvent() && offset >= 0)) { // from the beginning of an event is what viewers may want
      double behind = offset < 0 ? -offset : total - offset;
      if (behind < 3.0 * target - EPSILON) {
        add(Severity.WARNING, "START_NEAR_LIVE_EDGE", "TIME-OFFSET starts playback " + trim(behind) + "s before the end of a live "
            + "playlist. It should be at least 3 x the target duration (" + 3 * target + "s), or players stall more easily.", t.line(),
            "§4.3.5.2");
      }
    }
  }

  /** Tags that belong to the whole playlist or to one segment, so there can be only one. Some have their own check. */
  private void checkRepeatedTags() {
    for (String name : List.of("EXT-X-INDEPENDENT-SEGMENTS", "EXT-X-START", "EXT-X-I-FRAMES-ONLY")) {
      List<Tag> tags = p.tags(name);
      if (tags.size() > 1) {
        add(Severity.ERROR, "TAG_DUPLICATE", name + " appears " + tags.size() + " times; at most once is allowed.", tags.get(1).line(),
            name.equals("EXT-X-I-FRAMES-ONLY") ? "§4.3.3" : "§4.3.5");
      }
    }
    List<Tag> starts = p.tags("EXTM3U");
    if (starts.size() > 1) {
      add(Severity.WARNING, "TAG_DUPLICATE", "#EXTM3U, the first line of a playlist, appears " + starts.size() + " times. Are these "
          + "several playlists in one file?", starts.get(1).line(), "§4.3.1.1");
    }
    for (String name : List.of("EXT-X-BYTERANGE", "EXT-X-PROGRAM-DATE-TIME")) {
      int segment = 0;
      int last = -1;
      for (Tag t : p.tags(name)) {
        while (segment < p.segments().size() && p.segments().get(segment).line() < t.line()) {
          segment++;
        }
        if (segment == last) {
          add(Severity.WARNING, "SEGMENT_TAG_DUPLICATE", name + " is there twice for the same segment. Players use one of them.",
              t.line(), name.equals("EXT-X-BYTERANGE") ? "§4.3.2.2" : "§4.3.2.6");
        }
        last = segment;
      }
    }
    Set<String> seen = new HashSet<>();
    for (Tag t : p.tags()) {
      boolean one = t.name().equals("EXT-X-I-FRAME-STREAM-INF") || t.name().equals("EXT-X-RENDITION-REPORT")
          || t.name().equals("EXT-X-PART") && !"YES".equals(t.attributes().getOrNull("GAP")) && t.attributes().get("BYTERANGE").map(b -> b.contains("@")).orElse(true);
      if (one && !seen.add(t.name() + t.value())) {
        add(Severity.WARNING, "TAG_DUPLICATE", "The same " + t.name() + " is there twice.", t.line(), "§4.3");
      }
    }
    Set<String> defined = new HashSet<>();
    for (Tag t : p.tags("EXT-X-DEFINE")) {
      Set<String> names = new java.util.TreeSet<>(); // a tag with two kinds has its own finding
      List.of("NAME", "IMPORT", "QUERYPARAM").forEach(by -> t.attributes().get(by).ifPresent(names::add));
      for (String name : names) {
        if (!defined.add(name)) {
          addBis(Severity.ERROR, "DEFINE_DUPLICATE",
              "The variable " + name + " is defined more than once. Players must refuse the playlist.", t.line(), "EXT-X-DEFINE");
        }
      }
    }
  }

  /** What the specification defines itself. A server may add these, too, for example to the address of an ad. */
  private static final Set<String> DEFINED = Set.of("_HLS_msn", "_HLS_part", "_HLS_skip", "_HLS_pathway", "_HLS_throughput",
      "_HLS_interstitial_id", "_HLS_primary_id", "_HLS_start_offset");

  private void checkReservedParameters() {
    Map<String, Integer> found = new TreeMap<>();
    for (Tag t : p.tags()) {
      if (t.value() != null && t.value().contains("_HLS_")) {
        t.attributes().asMap().forEach((name, value) -> {
          if (name.endsWith("URI") || name.equals("X-ASSET-LIST")) {
            reserved(value.raw(), t.line(), found);
          }
        });
      }
    }
    p.segments().forEach(s -> reserved(s.uri(), s.line(), found));
    p.variants().forEach(v -> reserved(v.uri(), v.line(), found));
    if (!found.isEmpty()) {
      List<String> names = found.keySet().stream().limit(5).map(n -> n.length() <= 40 ? n : n.substring(0, 37) + "...").toList();
      addBis(Severity.WARNING, "RESERVED_QUERY_PARAMETER", "Addresses have the query parameter" + (names.size() > 1 ? "s " : " ")
          + String.join(", ", names) + ". Names that begin with _HLS_ are reserved for the specification, which could give "
          + "them a meaning.", found.values().stream().min(Integer::compare).orElseThrow(), "Delivery Directives Interface");
    }
  }

  private static void reserved(String uri, int line, Map<String, Integer> found) {
    if (uri == null || !uri.contains("_HLS_")) {
      return;
    }
    String address = uri.split("#", 2)[0];
    int query = address.indexOf('?');
    if (query < 0) {
      return;
    }
    for (String parameter : address.substring(query + 1).split("&")) {
      String name = parameter.split("=", 2)[0];
      if (name.startsWith("_HLS_") && !DEFINED.contains(name)) {
        found.merge(name, line, Math::min);
      }
    }
  }

  private void checkUnknownTags() {
    Map<String, List<Integer>> unknown = new LinkedHashMap<>();
    for (Tag t : p.tags()) {
      String n = t.name();
      if (!Playlist.MEDIA_TAGS.contains(n) && !Playlist.MASTER_TAGS.contains(n) && !Playlist.COMMON_TAGS.contains(n)
          && !DEPRECATED_TAGS.contains(n)) {
        unknown.computeIfAbsent(n, k -> new ArrayList<>()).add(t.line());
      }
    }
    unknown.forEach((name, at) -> add(Severity.INFO, "UNKNOWN_TAG",
        "Unrecognized tag " + name + " (" + at.size() + "x); standard clients ignore it.", at.get(0), "§4.1"));
  }

  // ---------------------------------------------------------------- media playlists

  private void checkMedia() {
    List<Tag> targets = p.tags("EXT-X-TARGETDURATION");
    Long target = p.targetDuration();
    if (targets.isEmpty()) {
      add(Severity.ERROR, "TARGETDURATION_MISSING", "Media playlists must contain EXT-X-TARGETDURATION.", null,
          "§4.3.3.1");
    } else {
      if (targets.size() > 1) {
        add(Severity.ERROR, "TARGETDURATION_DUPLICATE", "EXT-X-TARGETDURATION appears " + targets.size()
            + " times; exactly once is required.", targets.get(1).line(), "§4.3.3.1");
      }
      if (target == null) {
        add(Severity.ERROR, "TARGETDURATION_INVALID", "EXT-X-TARGETDURATION must be a decimal integer number of "
            + "seconds.", targets.get(0).line(), "§4.3.3.1");
      }
    }

    checkSegments(target);
    checkTargetIsNeeded(target, targets);
    checkSequenceTags();

    String type = p.playlistType();
    List<Tag> types = p.tags("EXT-X-PLAYLIST-TYPE");
    if (types.size() > 1) {
      add(Severity.ERROR, "PLAYLIST_TYPE_DUPLICATE", "EXT-X-PLAYLIST-TYPE appears more than once.",
          types.get(1).line(), "§4.3.3.5");
    }
    if (!types.isEmpty() && !"VOD".equals(type) && !"EVENT".equals(type)) {
      add(Severity.ERROR, "PLAYLIST_TYPE_INVALID", "EXT-X-PLAYLIST-TYPE must be EVENT or VOD, " + (type == null ? "and has no value." : "got '" + type + "'."),
          types.get(0).line(), "§4.3.3.5");
    }
    if ("VOD".equals(type) && !p.hasEndList()) {
      add(Severity.WARNING, "VOD_WITHOUT_ENDLIST", "EXT-X-PLAYLIST-TYPE is VOD but there is no EXT-X-ENDLIST; "
          + "players will keep reloading it like a live playlist.", types.get(0).line(), "§4.3.3.4, §4.3.3.5");
    }
    if (p.count("EXT-X-ENDLIST") > 1) {
      add(Severity.WARNING, "ENDLIST_DUPLICATE", "EXT-X-ENDLIST appears more than once.",
          p.tags("EXT-X-ENDLIST").get(1).line(), "§4.3.3.4");
    }
    if (p.segments().isEmpty()) {
      add(Severity.WARNING, "NO_SEGMENTS", "Media playlist contains no segments.", null, "§4.3.2");
    } else if (p.isLive() && !"EVENT".equals(type) && p.skippedSegments() == 0 && target != null
        && p.totalDuration() < 3.0 * target && !targetTooLong(target)) {
      add(Severity.WARNING, "LIVE_WINDOW_TOO_SHORT", String.format(
          "Live playlist holds %.1fs of media, less than 3 x target duration (%ds); servers must not shrink a live "
              + "playlist below that.", p.totalDuration(), 3 * target), null, "§6.2.2");
    }

    p.tags("EXT-X-KEY").forEach(t -> checkKey(new Key(t.attributes(), t.line()), false));
    checkMaps();
    checkByteRanges();
    checkProgramDateTimes();
    findings.addAll(DateRangeRules.check(p, source));
    checkLowLatency(target);
  }

  // ---------------------------------------------------------------- Low-Latency HLS (RFC 8216bis)

  private static final double EPSILON = 0.001;

  private void checkLowLatency(Long target) {
    List<Tag> partInfs = p.tags("EXT-X-PART-INF");
    List<Tag> controls = p.tags("EXT-X-SERVER-CONTROL");
    List<Part> parts = p.parts();
    Double partTarget = p.partTarget();

    if (!parts.isEmpty() && partInfs.isEmpty()) {
      addBis(Severity.ERROR, "LL_PART_INF_MISSING", "The playlist has EXT-X-PART tags but no EXT-X-PART-INF; "
          + "it must declare PART-TARGET.", parts.get(0).line(), "EXT-X-PART-INF");
    }
    if (partInfs.size() > 1) {
      addBis(Severity.ERROR, "LL_PART_INF_DUPLICATE", "EXT-X-PART-INF appears more than once.",
          partInfs.get(1).line(), "EXT-X-PART-INF");
    }
    if (!partInfs.isEmpty() && partTarget == null) {
      addBis(Severity.ERROR, "LL_PART_TARGET_INVALID", "EXT-X-PART-INF requires PART-TARGET, a decimal number of "
          + "seconds.", partInfs.get(0).line(), "EXT-X-PART-INF");
    }
    if (partTarget != null && target != null && partTarget >= target) {
      addBis(Severity.WARNING, "LL_PART_TARGET_TOO_LARGE", "PART-TARGET (" + trim(partTarget) + "s) is not shorter "
          + "than EXT-X-TARGETDURATION (" + target + "s); partial segments should be a fraction of a segment.",
          partInfs.get(0).line(), "EXT-X-PART-INF");
    }

    checkParts(parts, partTarget);
    checkServerControl(controls, partInfs, parts, target, partTarget);
    checkLowLatencyDates(partInfs, parts);
    checkSkip(controls, target);
    checkPreloadHints();
    checkRenditionReports();
  }

  private void checkParts(List<Part> parts, Double partTarget) {
    List<Part> overTarget = new ArrayList<>();
    for (Part part : parts) {
      AttributeList a = part.attributes();
      if (part.uri() == null) {
        addBis(Severity.ERROR, "LL_PART_MISSING_URI", "EXT-X-PART requires URI.", part.line(), "EXT-X-PART");
      }
      if (part.duration() == null) {
        addBis(Severity.ERROR, "LL_PART_INVALID_DURATION", "EXT-X-PART requires DURATION, a decimal number of "
            + "seconds.", part.line(), "EXT-X-PART");
      } else if (partTarget != null && part.duration() > partTarget + EPSILON) {
        overTarget.add(part);
      }
      for (String flag : List.of("INDEPENDENT", "GAP")) {
        a.get(flag).filter(v -> !v.equals("YES")).ifPresent(v ->
            addBis(Severity.ERROR, "LL_PART_INVALID_ATTRIBUTE", "EXT-X-PART " + flag + " may only be YES, got '" + v
                + "'.", part.line(), "EXT-X-PART"));
      }
      a.get("BYTERANGE").filter(br -> ByteRange.parse(br).isEmpty()).ifPresent(br ->
          addBis(Severity.ERROR, "LL_PART_INVALID_BYTERANGE", "EXT-X-PART BYTERANGE must be <n>[@<o>].", part.line(),
              "EXT-X-PART"));
    }
    if (!overTarget.isEmpty()) {
      Part first = overTarget.get(0);
      double max = overTarget.stream().mapToDouble(Part::duration).max().orElse(0);
      addBis(Severity.ERROR, "LL_PART_EXCEEDS_TARGET", String.format("%d partial segment(s) are longer than "
          + "PART-TARGET %ss (first at line %d, longest %ss); each part's DURATION must be at most the part target.",
          overTarget.size(), trim(partTarget), first.line(), trim(max)), first.line(), "EXT-X-PART");
    }

    List<Part> empty = parts.stream().filter(x -> x.duration() != null && x.duration() == 0 && !x.gap()).toList();
    if (!empty.isEmpty()) {
      addBis(Severity.WARNING, "LL_PART_TOO_SHORT", empty.size() + " partial segment(s) have a DURATION of 0 (first at line "
          + empty.get(0).line() + "), so they have nothing to play.", empty.get(0).line(), "EXT-X-PART");
    }
    checkPartOrder(parts);

    // Group the parts of each completed parent segment.
    Map<Integer, List<Part>> byParent = new java.util.TreeMap<>();
    for (Part part : parts) {
      if (part.parentIndex() != null) {
        byParent.computeIfAbsent(part.parentIndex(), k -> new ArrayList<>()).add(part);
      }
    }
    List<Part> tooShort = new ArrayList<>();
    boolean oldestGroup = true;
    for (Map.Entry<Integer, List<Part>> e : byParent.entrySet()) {
      List<Part> group = e.getValue();
      MediaSegment parent = p.segments().get(e.getKey());
      // Servers drop old parts as they age, so the oldest parent may list only its newest parts:
      // there, only a sum that is too long is a real mismatch. The last segment isn't old: parts stay for three target durations.
      boolean mayBeTrimmed = oldestGroup && e.getKey() < p.segments().size() - 1;
      oldestGroup = false;
      if (parent.duration() != null && group.stream().allMatch(x -> x.duration() != null)) {
        double sum = group.stream().mapToDouble(Part::duration).sum();
        double diff = sum - parent.duration();
        if (mayBeTrimmed ? diff > 0.1 + EPSILON : Math.abs(diff) > 0.1 + EPSILON) {
          addBis(Severity.WARNING, "LL_PARTS_DURATION_MISMATCH", String.format("The partial segments of %s add up "
              + "to %.3fs, but its EXTINF is %.3fs.", parent.uri(), sum, parent.duration()), parent.line(),
              "EXT-X-PART");
        }
      }
      if (partTarget != null) {
        // Every part must have at least 85% of the part target, except the last of its parent, one with an independent
        // frame, a gap, and the one before a gap.
        for (int i = 0; i < group.size() - 1; i++) {
          Part part = group.get(i);
          boolean mayBeShort = part.independent() || part.gap() || group.get(i + 1).gap();
          if (!mayBeShort && part.duration() != null && part.duration() > 0 && part.duration() < 0.85 * partTarget - EPSILON) {
            tooShort.add(part);
          }
        }
      }
    }
    if (!tooShort.isEmpty()) {
      addBis(Severity.WARNING, "LL_PART_TOO_SHORT", String.format("%d partial segment(s) other than the last of "
          + "their parent are shorter than 85%% of PART-TARGET %ss (first at line %d).", tooShort.size(),
          trim(partTarget), tooShort.get(0).line()), tooShort.get(0).line(), "EXT-X-PART");
    }
  }

  /** Names are free to choose, so only parts that can be put in order without a doubt are compared. */
  private void checkPartOrder(List<Part> parts) {
    Map<Integer, List<Part>> groups = new LinkedHashMap<>();
    parts.forEach(x -> groups.computeIfAbsent(x.parentIndex(), k -> new ArrayList<>()).add(x));
    for (List<Part> group : groups.values()) {
      List<Long> places = places(group);
      for (int i = 1; i < places.size(); i++) {
        if (places.get(i) < places.get(i - 1)) {
          addBis(Severity.WARNING, "LL_PARTS_OUT_OF_ORDER", "The partial segment " + group.get(i).uri() + " comes after "
              + (group.get(i).uri().equals(group.get(i - 1).uri()) ? "a later range of the same file" : group.get(i - 1).uri())
              + ". Players play them in the order of the playlist.", group.get(i).line(), "EXT-X-PART");
          break;
        }
      }
    }
  }

  private static final Pattern NUMBER = Pattern.compile("[0-9]+");

  /**
   * Where each part of a segment belongs: its offset when all are ranges of one file, or its number when the names differ in
   * one number only and these numbers have no gap. Empty when neither is the case.
   */
  private static List<Long> places(List<Part> group) {
    if (group.size() < 2 || group.stream().anyMatch(x -> x.uri() == null)) {
      return List.of();
    }
    String first = group.get(0).uri();
    if (group.stream().allMatch(x -> x.uri().equals(first))) {
      List<Long> offsets = new ArrayList<>();
      for (Part part : group) {
        Long offset = part.attributes().get("BYTERANGE").flatMap(ByteRange::parse).map(ByteRange::offset).orElse(null);
        if (offset == null) {
          return List.of();
        }
        offsets.add(offset);
      }
      return offsets;
    }
    String shape = NUMBER.matcher(first).replaceAll("0");
    List<List<String>> numbers = new ArrayList<>();
    for (Part part : group) {
      if (!NUMBER.matcher(part.uri()).replaceAll("0").equals(shape)) {
        return List.of();
      }
      List<String> of = new ArrayList<>();
      Matcher m = NUMBER.matcher(part.uri());
      while (m.find()) {
        of.add(m.group());
      }
      numbers.add(of);
    }
    int counter = -1;
    for (int i = 0; i < numbers.get(0).size(); i++) {
      int at = i;
      if (numbers.stream().anyMatch(n -> !n.get(at).equals(numbers.get(0).get(at)))) {
        if (counter >= 0) {
          return List.of();
        }
        counter = i;
      }
    }
    int at = counter;
    if (numbers.stream().anyMatch(n -> n.get(at).length() > 18)) {
      return List.of();
    }
    List<Long> places = numbers.stream().map(n -> Long.parseLong(n.get(at))).toList();
    long least = places.stream().mapToLong(Long::longValue).min().orElse(0);
    long most = places.stream().mapToLong(Long::longValue).max().orElse(0);
    boolean complete = most - least == places.size() - 1 && places.stream().distinct().count() == places.size();
    return complete ? places : List.of();
  }

  private void checkServerControl(List<Tag> controls, List<Tag> partInfs, List<Part> parts, Long target,
                                  Double partTarget) {
    if (controls.size() > 1) {
      addBis(Severity.ERROR, "LL_SERVER_CONTROL_DUPLICATE", "EXT-X-SERVER-CONTROL appears more than once.",
          controls.get(1).line(), "EXT-X-SERVER-CONTROL");
    }
    Tag control = controls.isEmpty() ? null : controls.get(0);
    AttributeList sc = control == null ? AttributeList.empty() : control.attributes();
    boolean lowLatency = !parts.isEmpty() || !partInfs.isEmpty();
    Integer anchor = control != null ? Integer.valueOf(control.line())
        : !partInfs.isEmpty() ? Integer.valueOf(partInfs.get(0).line()) : null;

    if (lowLatency && control == null) {
      addBis(Severity.WARNING, "LL_SERVER_CONTROL_MISSING", "Low-Latency HLS playlist without "
          + "EXT-X-SERVER-CONTROL; clients need CAN-BLOCK-RELOAD=YES and PART-HOLD-BACK to play it at low latency.",
          anchor, "EXT-X-SERVER-CONTROL");
    } else if (lowLatency && !"YES".equals(sc.getOrNull("CAN-BLOCK-RELOAD"))) {
      addBis(Severity.WARNING, "LL_BLOCKING_RELOAD_MISSING", "Low-Latency HLS playlist without "
          + "CAN-BLOCK-RELOAD=YES; clients can't use blocking playlist reloads.", anchor, "EXT-X-SERVER-CONTROL");
    }
    if (control != null && !lowLatency && sc.asMap().isEmpty()) {
      addBis(Severity.WARNING, "LL_SERVER_CONTROL_INVALID", "EXT-X-SERVER-CONTROL has no attribute, so it tells players nothing.", anchor,
          "EXT-X-SERVER-CONTROL");
    }
    if (!partInfs.isEmpty() && !sc.has("PART-HOLD-BACK")) {
      addBis(Severity.ERROR, "LL_PART_HOLD_BACK_MISSING", "EXT-X-SERVER-CONTROL must include PART-HOLD-BACK when "
          + "the playlist has EXT-X-PART-INF.", anchor, "EXT-X-SERVER-CONTROL");
    }
    for (String yes : List.of("CAN-BLOCK-RELOAD", "CAN-SKIP-DATERANGES")) {
      sc.get(yes).filter(v -> !v.equals("YES")).ifPresent(v ->
          addBis(Severity.ERROR, "LL_SERVER_CONTROL_INVALID", yes + " may only be YES, got '" + v + "'.", anchor,
              "EXT-X-SERVER-CONTROL"));
    }
    for (String num : List.of("HOLD-BACK", "PART-HOLD-BACK", "CAN-SKIP-UNTIL")) {
      if (sc.has(num) && sc.decimal(num).filter(d -> d >= 0).isEmpty()) {
        addBis(Severity.ERROR, "LL_SERVER_CONTROL_INVALID", num + " must be a non-negative decimal number of "
            + "seconds.", anchor, "EXT-X-SERVER-CONTROL");
      }
    }
    Double holdBack = sc.decimal("HOLD-BACK").orElse(null);
    if (holdBack != null && target != null && holdBack < 3.0 * target - EPSILON) {
      addBis(Severity.ERROR, "LL_HOLD_BACK_TOO_SMALL", "HOLD-BACK (" + trim(holdBack) + "s) must be at least 3 x "
          + "the target duration (" + 3 * target + "s).", anchor, "EXT-X-SERVER-CONTROL");
    }
    Double partHoldBack = sc.decimal("PART-HOLD-BACK").orElse(null);
    if (partHoldBack != null && partTarget != null) {
      if (partHoldBack < 2.0 * partTarget - EPSILON) {
        addBis(Severity.ERROR, "LL_PART_HOLD_BACK_TOO_SMALL", "PART-HOLD-BACK (" + trim(partHoldBack) + "s) must be "
            + "at least 2 x PART-TARGET (" + trim(2 * partTarget) + "s).", anchor, "EXT-X-SERVER-CONTROL");
      } else if (partHoldBack < 3.0 * partTarget - EPSILON) {
        addBis(Severity.WARNING, "LL_PART_HOLD_BACK_LOW", "PART-HOLD-BACK (" + trim(partHoldBack) + "s) should be "
            + "at least 3 x PART-TARGET (" + trim(3 * partTarget) + "s) to avoid stalls.", anchor,
            "EXT-X-SERVER-CONTROL");
      }
    }
    // An event has all of its media, so it is short at first.
    // Segments that a delta update skips can't be longer than the target duration.
    double longest = target == null ? 0 : p.totalDuration() + (double) p.skippedSegments() * target;
    if (p.isLive() && !isEvent() && target != null && longest >= 3.0 * target) {
      String lasts = p.skippedSegments() == 0 ? "lasts only " + trim(longest) + "s." : "can't last longer than " + trim(longest)
          + "s, with the skipped segments.";
      for (String name : List.of("HOLD-BACK", "PART-HOLD-BACK")) {
        sc.decimal(name).filter(d -> d > longest + target).ifPresent(d -> addBis(Severity.WARNING, "LL_HOLD_BACK_TOO_LONG",
            name + " keeps players " + trim(d) + "s behind the live edge, but the playlist " + lasts, anchor, "EXT-X-SERVER-CONTROL"));
      }
    }
    Double skipUntil = sc.decimal("CAN-SKIP-UNTIL").orElse(null);
    if (skipUntil != null && target != null && skipUntil < 6.0 * target - EPSILON) {
      addBis(Severity.ERROR, "LL_CAN_SKIP_UNTIL_TOO_SMALL", "CAN-SKIP-UNTIL (" + trim(skipUntil) + "s) must be at "
          + "least 6 x the target duration (" + 6 * target + "s).", anchor, "EXT-X-SERVER-CONTROL");
    }
    if (sc.has("CAN-SKIP-DATERANGES") && !sc.has("CAN-SKIP-UNTIL")) {
      addBis(Severity.WARNING, "LL_CAN_SKIP_DATERANGES_WITHOUT_SKIP", "CAN-SKIP-DATERANGES is only meaningful "
          + "together with CAN-SKIP-UNTIL.", anchor, "EXT-X-SERVER-CONTROL");
    }
  }

  /** The profile for low latency asks for dates. A delta update may have left them out together with old segments. */
  private void checkLowLatencyDates(List<Tag> partInfs, List<Part> parts) {
    if (p.isLive() && !(partInfs.isEmpty() && parts.isEmpty()) && !p.segments().isEmpty() && p.tags("EXT-X-PROGRAM-DATE-TIME").isEmpty()
        && p.tags("EXT-X-SKIP").isEmpty()) {
      findings.add(new Finding(Severity.WARNING, "LL_PROGRAM_DATE_TIME_MISSING", "Low-Latency HLS playlist without "
          + "EXT-X-PROGRAM-DATE-TIME. The profile for low latency asks for it in every media playlist, so that players find the same "
          + "moment in all qualities. Players that check the profile play with the normal delay.", source,
          partInfs.isEmpty() ? parts.get(0).line() : partInfs.get(0).line(), "RFC 8216bis, Appendix B.1"));
    }
  }

  private void checkSkip(List<Tag> controls, Long target) {
    List<Tag> skips = p.tags("EXT-X-SKIP");
    if (skips.isEmpty()) {
      return;
    }
    if (skips.size() > 1) {
      addBis(Severity.ERROR, "LL_SKIP_DUPLICATE", "EXT-X-SKIP appears more than once.", skips.get(1).line(),
          "EXT-X-SKIP");
    }
    Tag skip = skips.get(0);
    if (Playlist.parseLong(skip.attributes().getOrNull("SKIPPED-SEGMENTS")) == null) {
      addBis(Severity.ERROR, "LL_SKIP_INVALID", "EXT-X-SKIP requires SKIPPED-SEGMENTS, a decimal integer.",
          skip.line(), "EXT-X-SKIP");
    }
    Integer firstSegment = p.firstSegmentLine().orElse(null);
    if (firstSegment != null && skip.line() > firstSegment) {
      addBis(Severity.WARNING, "LL_SKIP_MISPLACED", "EXT-X-SKIP should come before the first segment, in place of "
          + "the segments it skips.", skip.line(), "EXT-X-SKIP");
    }
    boolean canSkip = !controls.isEmpty() && controls.get(0).attributes().has("CAN-SKIP-UNTIL");
    if (!canSkip) {
      addBis(Severity.WARNING, "LL_SKIP_WITHOUT_CAN_SKIP", "EXT-X-SKIP is used, but EXT-X-SERVER-CONTROL doesn't "
          + "advertise CAN-SKIP-UNTIL.", skip.line(), "EXT-X-SKIP");
      return;
    }
    // The last skipped segment is at most as long as the target duration, rounded. If it began within the boundary, it had to stay.
    Double boundary = controls.get(0).attributes().decimal("CAN-SKIP-UNTIL").orElse(null);
    double left = p.totalDuration();
    boolean known = p.segments().stream().allMatch(s -> s.duration() != null);
    if (boundary != null && target != null && known && p.isLive() && p.skippedSegments() > 0 && left + target + 0.5 <= boundary) {
      findings.add(new Finding(Severity.ERROR, "LL_SKIP_WITHIN_BOUNDARY", "EXT-X-SKIP leaves out segments from the last "
          + trim(boundary) + "s: only " + trim(left) + "s of segments follow it. Everything within CAN-SKIP-UNTIL must stay in the "
          + "playlist, because players may not have it yet.", source, skip.line(), "RFC 8216bis §6.2.5.1"));
    }
  }

  /** RFC 8216bis §4.4.6.1, and the one for speech that Apple added. */
  private static final Set<String> ACCESSIBILITY = Set.of("public.accessibility.transcribes-spoken-dialog", "public.accessibility.describes-music-and-sound",
      "public.accessibility.describes-video", "public.accessibility.enhances-speech-intelligibility");

  /** Players compare these names as they are, so a typing mistake hides the rendition from the people who need it. */
  private void checkCharacteristics(Rendition r) {
    for (String c : r.attributes().get("CHARACTERISTICS").orElse("").split(",")) {
      String name = c.strip();
      if (name.toLowerCase(Locale.ROOT).startsWith("public.accessib") && !ACCESSIBILITY.contains(name)) {
        addBis(Severity.WARNING, "CHARACTERISTIC_UNKNOWN", "Players don't know the characteristic '" + name + "', so the people who need this "
            + "rendition don't get it. Known are " + String.join(", ", ACCESSIBILITY.stream().sorted().toList()) + ".", r.line(), "EXT-X-MEDIA");
      }
    }
  }

  /** What only the hint for a key can have. */
  private static final List<String> KEY_HINT = List.of("METHOD", "KEYFORMAT", "KEYFORMATVERSIONS");

  private void checkPreloadHints() {
    Set<String> seen = new HashSet<>();
    for (Tag t : p.tags("EXT-X-PRELOAD-HINT")) {
      AttributeList a = t.attributes();
      String type = a.getOrNull("TYPE");
      boolean key = "KEY".equals(type);
      if (type == null || !(key || type.equals("PART") || type.equals("MAP"))) {
        addBis(Severity.ERROR, "LL_PRELOAD_HINT_INVALID_TYPE", "EXT-X-PRELOAD-HINT TYPE must be PART, MAP or KEY"
            + (type == null ? "." : ", got '" + type + "'."), t.line(), "EXT-X-PRELOAD-HINT");
      } else if (!seen.add(type + (key ? " " + a.get("KEYFORMAT").orElse("identity") : ""))) { // each DRM system has its own key
        addBis(Severity.WARNING, "LL_PRELOAD_HINT_DUPLICATE", "More than one EXT-X-PRELOAD-HINT with TYPE=" + type
            + (key ? " and the same KEYFORMAT" : "") + ".", t.line(), "EXT-X-PRELOAD-HINT");
      }
      if (!a.has("URI")) {
        addBis(Severity.ERROR, "LL_PRELOAD_HINT_MISSING_URI", "EXT-X-PRELOAD-HINT requires URI.", t.line(),
            "EXT-X-PRELOAD-HINT");
      }
      for (String num : List.of("BYTERANGE-START", "BYTERANGE-LENGTH")) {
        if (a.has(num) && Playlist.parseLong(a.getOrNull(num)) == null) {
          addBis(Severity.ERROR, "LL_PRELOAD_HINT_INVALID_BYTERANGE", "EXT-X-PRELOAD-HINT " + num
              + " must be a decimal integer.", t.line(), "EXT-X-PRELOAD-HINT");
        }
      }
      checkHintedRange(t, a);
      checkKeyHint(t, a, key);
    }
  }

  /** The parts of one file follow each other. A few unused bytes between them are possible, but not more than all parts before. */
  private void checkHintedRange(Tag t, AttributeList a) {
    List<Part> parts = p.parts();
    Part last = parts.isEmpty() ? null : parts.get(parts.size() - 1);
    Long start = a.has("BYTERANGE-START") ? Playlist.parseLong(a.getOrNull("BYTERANGE-START")) : Long.valueOf(0);
    if (!"PART".equals(a.getOrNull("TYPE")) || last == null || start == null || last.uri() == null || !last.uri().equals(a.getOrNull("URI"))) {
      return;
    }
    ByteRange range = ByteRange.parse(last.attributes().getOrNull("BYTERANGE")).orElse(null);
    if (range == null || range.offset() == null) {
      return;
    }
    long end = range.offset() + range.length();
    if (end >= 0 && (start < end || start / 2 > end)) { // below 0, it is beyond all numbers
      addBis(Severity.WARNING, "LL_PRELOAD_HINT_INVALID_BYTERANGE", "The hinted part starts at byte " + start + ", but the last part of the same file ends at "
          + end + ". Players load the wrong bytes early.", t.line(), "EXT-X-PRELOAD-HINT");
    }
  }

  /** Hints for keys are new in the draft of June 2026. */
  private void checkKeyHint(Tag t, AttributeList a, boolean key) {
    String method = a.getOrNull("METHOD");
    String problem = null;
    if (!key) {
      List<String> only = KEY_HINT.stream().filter(a::has).toList();
      problem = only.isEmpty() || a.getOrNull("TYPE") == null ? null : String.join(", ", only) + (only.size() == 1 ? " is" : " are")
          + " only allowed with TYPE=KEY.";
    } else if (method == null) {
      problem = "TYPE=KEY needs the METHOD of the key that comes, so that players know it when it is there.";
    } else if (method.equals("NONE") || !KEY_METHODS.contains(method) && !BIS_KEY_METHODS.contains(method)) {
      problem = "METHOD is '" + method + "', which is no encryption that needs a key.";
    }
    if (problem != null) {
      findings.add(new Finding(Severity.ERROR, "LL_PRELOAD_HINT_INVALID_KEY", problem, source, t.line(), PREVIEW + "EXT-X-PRELOAD-HINT"));
    }
    String date = a.getOrNull("DATE-OF-FIRST-USE");
    if (date != null && parseDateTime(date) == null) {
      findings.add(new Finding(Severity.WARNING, "LL_PRELOAD_HINT_INVALID_DATE", "DATE-OF-FIRST-USE '" + date + "' is not an ISO 8601 date-time with a time "
          + "zone, so players can't spread their requests until then.", source, t.line(), PREVIEW + "EXT-X-PRELOAD-HINT"));
    }
  }

  /** Apple's version of the draft for its conference of 2026. It is newer than draft 22 and may still change. */
  static final String PREVIEW = "RFC 8216bis, June 2026 preview, ";

  private void checkRenditionReports() {
    for (Tag t : p.tags("EXT-X-RENDITION-REPORT")) {
      AttributeList a = t.attributes();
      if (!a.has("URI")) {
        addBis(Severity.ERROR, "LL_RENDITION_REPORT_MISSING_URI", "EXT-X-RENDITION-REPORT requires URI.", t.line(),
            "EXT-X-RENDITION-REPORT");
      }
      for (String num : List.of("LAST-MSN", "LAST-PART")) {
        if (a.has(num) && Playlist.parseLong(a.getOrNull(num)) == null) {
          addBis(Severity.ERROR, "LL_RENDITION_REPORT_INVALID", "EXT-X-RENDITION-REPORT " + num
              + " must be a decimal integer.", t.line(), "EXT-X-RENDITION-REPORT");
        }
      }
    }
  }

  /** Low-Latency HLS rules come from the RFC 8216bis draft; cite the tag, since draft sections move. */
  private void addBis(Severity severity, String code, String message, Integer line, String tag) {
    findings.add(new Finding(severity, code, message, source, line, "RFC 8216bis, " + tag));
  }

  private void checkSegments(Long target) {
    for (int line : p.danglingExtinfLines()) {
      add(Severity.ERROR, "EXTINF_WITHOUT_URI", "EXTINF is not followed by a segment URI.", line, "§4.3.2.1");
    }
    List<MediaSegment> overTarget = new ArrayList<>();
    for (MediaSegment s : p.segments()) {
      if (s.extinfLine() == null) {
        add(Severity.ERROR, "EXTINF_MISSING", "Segment " + s.uri() + " has no EXTINF tag.", s.line(), "§4.3.2.1");
      } else if (s.duration() == null) {
        add(Severity.ERROR, "EXTINF_INVALID", "EXTINF duration '" + s.durationText()
            + "' is not a decimal number of seconds.", s.extinfLine(), "§4.3.2.1");
      } else if (target != null && Math.round(s.duration()) > target) {
        overTarget.add(s);
      }
    }
    if (!overTarget.isEmpty()) {
      MediaSegment first = overTarget.get(0);
      double max = overTarget.stream().mapToDouble(MediaSegment::duration).max().orElse(0);
      add(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", String.format(
          "%d segment(s) are longer than EXT-X-TARGETDURATION %d once rounded (first: %ss at line %d, longest: %ss). "
              + "Each EXTINF, rounded to the nearest integer, must be <= the target duration.",
          overTarget.size(), target, trim(first.duration()), first.extinfLine(), trim(max)),
          first.extinfLine(), "§4.3.3.1");
    }
  }

  /** Such as milliseconds instead of seconds. */
  private void checkTargetIsNeeded(Long target, List<Tag> targets) {
    if (!targetTooLong(target)) {
      return;
    }
    add(p.isLive() ? Severity.WARNING : Severity.INFO, "TARGETDURATION_TOO_LONG", "EXT-X-TARGETDURATION is " + target + "s, but no "
        + "segment is longer than " + trim(longestSegment()) + "s." + (p.isLive() ? " Players look for new segments only every " + target
            + "s and stay " + 3 * target + "s behind the live edge." : ""), targets.get(0).line(), "§4.3.3.1");
  }

  private double longestSegment() {
    return p.segments().stream().mapToDouble(s -> s.duration() == null ? 0 : s.duration()).max().orElse(0);
  }

  private boolean isEvent() {
    return p.tags("EXT-X-PLAYLIST-TYPE").stream().anyMatch(t -> t.hasValue() && t.value().trim().equals("EVENT"));
  }

  private boolean targetTooLong(Long target) {
    double longest = longestSegment();
    // Of a stream that has just started, the next segments could be longer, but not longer than a minute.
    long least = p.segments().size() < 3 ? 60 : 10;
    return target != null && target >= least && !p.iFramesOnly() && longest > 0 && target >= 5 * longest;
  }

  private void checkSequenceTags() {
    Integer firstSegment = p.firstSegmentLine().orElse(null);
    List<Tag> seq = p.tags("EXT-X-MEDIA-SEQUENCE");
    if (seq.size() > 1) {
      add(Severity.ERROR, "MEDIA_SEQUENCE_DUPLICATE", "EXT-X-MEDIA-SEQUENCE appears more than once.",
          seq.get(1).line(), "§4.3.3.2");
    }
    for (Tag t : seq) {
      if (Playlist.parseLong(t.value()) == null) {
        add(Severity.ERROR, "MEDIA_SEQUENCE_INVALID", "EXT-X-MEDIA-SEQUENCE must be a decimal integer.", t.line(),
            "§4.3.3.2");
      }
      if (firstSegment != null && t.line() > firstSegment) {
        add(Severity.ERROR, "MEDIA_SEQUENCE_AFTER_SEGMENT", "EXT-X-MEDIA-SEQUENCE must appear before the first "
            + "segment.", t.line(), "§4.3.3.2");
      }
    }
    List<Tag> dseq = p.tags("EXT-X-DISCONTINUITY-SEQUENCE");
    Integer firstDiscontinuity = p.first("EXT-X-DISCONTINUITY").map(Tag::line).orElse(null);
    if (dseq.size() > 1) {
      add(Severity.ERROR, "DISCONTINUITY_SEQUENCE_DUPLICATE", "EXT-X-DISCONTINUITY-SEQUENCE appears more than once.",
          dseq.get(1).line(), "§4.3.3.3");
    }
    for (Tag t : dseq) {
      if (Playlist.parseLong(t.value()) == null) {
        add(Severity.ERROR, "DISCONTINUITY_SEQUENCE_INVALID", "EXT-X-DISCONTINUITY-SEQUENCE must be a decimal "
            + "integer.", t.line(), "§4.3.3.3");
      }
      if ((firstSegment != null && t.line() > firstSegment)
          || (firstDiscontinuity != null && t.line() > firstDiscontinuity)) {
        add(Severity.ERROR, "DISCONTINUITY_SEQUENCE_MISPLACED", "EXT-X-DISCONTINUITY-SEQUENCE must appear before "
            + "the first segment and before any EXT-X-DISCONTINUITY.", t.line(), "§4.3.3.3");
      }
    }
  }

  private void checkKey(Key key, boolean session) {
    AttributeList a = key.attributes();
    String tag = session ? "EXT-X-SESSION-KEY" : "EXT-X-KEY";
    String ref = session ? "§4.3.4.5" : "§4.3.2.4";
    String method = key.method();
    if (method == null) {
      add(Severity.ERROR, "KEY_MISSING_METHOD", tag + " requires METHOD.", key.line(), ref);
      return;
    }
    if (BIS_KEY_METHODS.contains(method)) {
      if (a.has("IV")) {
        addBis(Severity.ERROR, "KEY_IV_NOT_ALLOWED", tag + " with METHOD " + method + " must not have an IV "
            + "attribute.", key.line(), "EXT-X-KEY");
      }
    } else if (!KEY_METHODS.contains(method)) {
      add(Severity.ERROR, "KEY_INVALID_METHOD", tag + " METHOD must be NONE, AES-128 or SAMPLE-AES (or "
          + "SAMPLE-AES-CTR or AES-256-GCM from RFC 8216bis), got '" + method + "'.", key.line(), ref);
    }
    if (method.equals("NONE")) {
      if (session) {
        add(Severity.ERROR, "SESSION_KEY_METHOD_NONE", "EXT-X-SESSION-KEY METHOD must not be NONE.", key.line(), ref);
      } else if (a.asMap().size() > 1) {
        add(Severity.ERROR, "KEY_NONE_WITH_ATTRIBUTES", "When METHOD is NONE, no other attributes may be present.",
            key.line(), ref);
      }
    } else if (!a.has("URI")) {
      add(Severity.ERROR, "KEY_MISSING_URI", tag + " with METHOD " + method + " requires URI.", key.line(), ref);
    }
    a.get("IV").filter(iv -> !IV.matcher(iv).matches()).ifPresent(iv ->
        add(Severity.ERROR, "KEY_INVALID_IV", "IV must be a 128-bit hexadecimal-sequence (0x + 32 hex digits).",
            key.line(), ref));
  }

  private static final Pattern FMP4_NAME = Pattern.compile("(?i)[^?#]*\\.(?:m4[sva]|mp4|cmf[vatm])(?:[?#].*)?");

  private void checkMaps() {
    List<MediaSegment> without = p.segments().stream().filter(s -> s.map() == null && !s.gap() && FMP4_NAME.matcher(s.uri()).matches()).toList();
    if (!without.isEmpty() && p.tags("EXT-X-SKIP").isEmpty()) {
      add(Severity.WARNING, "MAP_MISSING", without.size() + " segment(s) have names of fragmented MP4, such as "
          + without.get(0).uri() + ", but no EXT-X-MAP applies to them. Players can't decode them without the init section.",
          without.get(0).line(), "§3.3");
    }
    for (Tag t : p.tags("EXT-X-MAP")) {
      AttributeList a = t.attributes();
      if (!a.has("URI")) {
        add(Severity.ERROR, "MAP_MISSING_URI", "EXT-X-MAP requires URI.", t.line(), "§4.3.2.5");
      }
      a.get("BYTERANGE").filter(br -> ByteRange.parse(br).isEmpty()).ifPresent(br ->
          add(Severity.ERROR, "MAP_INVALID_BYTERANGE", "EXT-X-MAP BYTERANGE must be <n>[@<o>].", t.line(),
              "§4.3.2.5"));
    }
  }

  /** Bits per second, far more than any video has that is made for streaming. */
  private static final double MAX_SEGMENT_BITRATE = 500_000_000;

  private void checkByteRanges() {
    p.danglingByteRangeLine().ifPresent(line -> add(Severity.WARNING, "BYTERANGE_WITHOUT_URI", "No segment follows this EXT-X-BYTERANGE, "
        + "so it applies to nothing. It belongs before the URI of its segment.", line, "§4.3.2.2"));
    // Pictures of an I-frame playlist can be there for a very short time.
    boolean iFramesOnly = p.iFramesOnly(); // looks at every tag
    p.segments().stream().filter(s -> !iFramesOnly && s.byteRange() != null && s.duration() != null && s.duration() >= 1
        && s.byteRange().length() * 8.0 / s.duration() > MAX_SEGMENT_BITRATE).findFirst().ifPresent(s -> add(Severity.WARNING,
            "VALUE_IMPLAUSIBLE", "EXT-X-BYTERANGE has " + s.byteRange().length() + " bytes for " + trim(s.duration()) + "s, which is "
                + Math.round(s.byteRange().length() * 8.0 / s.duration() / 1_000_000) + " Mbit/s.", s.line(), "§4.3.2.2"));
    for (Tag t : p.tags("EXT-X-BYTERANGE")) {
      if (ByteRange.parse(t.value()).isEmpty()) {
        add(Severity.ERROR, "BYTERANGE_INVALID", "EXT-X-BYTERANGE must be <n>[@<o>].", t.line(), "§4.3.2.2");
      }
    }
    boolean allReadable = p.tags("EXT-X-BYTERANGE").stream().allMatch(t -> ByteRange.parse(t.value()).isPresent());
    MediaSegment before = null;
    MediaSegment reported = null;
    for (MediaSegment s : p.segments()) {
      ByteRange br = s.byteRange();
      if (br != null && br.offset() == null && br.resolvedOffset() == null) {
        add(Severity.ERROR, "BYTERANGE_MISSING_OFFSET", "EXT-X-BYTERANGE has no offset, but the previous segment "
            + "is not a sub-range of the same resource.", s.line(), "§4.3.2.2");
      }
      // After a discontinuity, the same file can start again, and a gap isn't loaded.
      if (before != null && before.uri().equals(s.uri()) && !s.discontinuity() && !before.gap() && !s.gap()) {
        MediaSegment whole = br == null ? s : before;
        if ((before.byteRange() == null) == (br == null)) {
          checkOverlap(before, s);
        } else if (allReadable && whole != reported && (br == null || br.resolvedOffset() != null)) {
          reported = whole;
          add(Severity.WARNING, "BYTERANGE_MISSING", "This segment is all of " + whole.uri() + ", and the one "
              + (whole == before ? "after" : "before") + " it is a part of the same file. It probably lacks its EXT-X-BYTERANGE.",
              whole.line(), "§4.3.2.2");
        }
      }
      before = s;
    }
  }

  /** Two segments in a row from the same file. */
  private void checkOverlap(MediaSegment before, MediaSegment s) {
    ByteRange a = before.byteRange();
    ByteRange b = s.byteRange();
    if (a != null && a.resolvedOffset() != null && b.resolvedOffset() != null && b.resolvedOffset() > a.resolvedOffset()
        && b.resolvedOffset() - a.resolvedOffset() < a.length()) {
      add(Severity.WARNING, "BYTERANGE_OVERLAP", "The range starts at " + b.resolvedOffset() + ", but the one before it ends at "
          + (a.resolvedOffset() + a.length()) + ", so both segments have some of the same bytes.", s.line(), "§4.3.2.2");
    }
  }

  private void checkProgramDateTimes() {
    for (Tag t : p.tags("EXT-X-PROGRAM-DATE-TIME")) {
      if (parseDateTime(t.value()) == null) {
        add(Severity.WARNING, "PROGRAM_DATE_TIME_INVALID", "EXT-X-PROGRAM-DATE-TIME '" + t.value()
            + "' is not an ISO 8601 date-time with a time zone.", t.line(), "§4.3.2.6");
      }
    }
    // Heuristic: between two date-times with no discontinuity, the clock should advance by the
    // durations of the segments in between.
    OffsetDateTime last = null;
    double elapsed = 0;
    int segmentsBetween = 0;
    int jumps = 0;
    double worst = 0;
    Integer firstLine = null;
    for (MediaSegment s : p.segments()) {
      if (s.discontinuity()) {
        last = null;
        elapsed = 0;
        segmentsBetween = 0;
      }
      OffsetDateTime pdt = parseDateTime(s.programDateTime());
      if (pdt != null) {
        if (last != null) {
          // Seconds + nanos, never toNanos(): that overflows for gaps of a few centuries.
          java.time.Duration gap = java.time.Duration.between(last, pdt);
          double actual = gap.getSeconds() + gap.getNano() / 1e9;
          double drift = Math.abs(actual - elapsed);
          // Rounded EXTINF values accumulate error, so allow half a second per segment in between.
          if (drift > Math.max(1.0, 0.5 * segmentsBetween)) {
            jumps++;
            if (drift > worst) {
              worst = drift;
            }
            if (firstLine == null) {
              firstLine = s.line();
            }
          }
        }
        last = pdt;
        elapsed = 0;
        segmentsBetween = 0;
      }
      if (s.duration() != null) {
        elapsed += s.duration();
      }
      segmentsBetween++;
    }
    if (jumps > 0) {
      findings.add(new Finding(Severity.WARNING, "PROGRAM_DATE_TIME_DRIFT", String.format("EXT-X-PROGRAM-DATE-TIME "
          + "jumps %d time(s) by up to %.1fs relative to the segment durations in between, without an "
          + "EXT-X-DISCONTINUITY (heuristic).", jumps, worst), source, firstLine, null));
    }
  }

  // ---------------------------------------------------------------- master playlists

  private void checkMaster() {
    for (int line : p.danglingStreamInfLines()) {
      add(Severity.ERROR, "STREAM_INF_WITHOUT_URI", "EXT-X-STREAM-INF is not followed by a URI line.", line,
          "§4.3.4.2");
    }
    for (int line : p.strayUriLines()) {
      add(Severity.ERROR, "STRAY_URI", "URI line in a master playlist that does not follow EXT-X-STREAM-INF.", line,
          "§4.3.4.2");
    }
    if (p.variants().isEmpty()) {
      add(Severity.WARNING, "NO_VARIANTS", "Master playlist has no EXT-X-STREAM-INF variants.", null, "§4.3.4.2");
    }
    checkRenditions();
    checkVariants();
    checkIFrameVariants();
    checkSessionData();
    findings.addAll(SteeringRules.check(p));
    p.sessionKeys().forEach(k -> checkKey(k, true));
  }

  private void checkVariants() {
    Map<String, Set<String>> groups = new HashMap<>();
    for (Rendition r : p.renditions()) {
      checkCharacteristics(r);
      if (r.type() != null && r.groupId() != null) {
        groups.computeIfAbsent(r.type(), k -> new HashSet<>()).add(r.groupId());
      }
    }
    boolean anyCcNone = false;
    boolean allCcNone = true;
    for (Variant v : p.variants()) {
      AttributeList a = v.attributes();
      int line = v.line();
      if (v.tagsBetween()) {
        add(Severity.WARNING, "STREAM_INF_TAGS_BEFORE_URI", "Other tags appear between EXT-X-STREAM-INF and its URI.",
            line, "§4.3.4.2");
      }
      if (!a.has("BANDWIDTH")) {
        add(Severity.ERROR, "BANDWIDTH_MISSING", "EXT-X-STREAM-INF requires BANDWIDTH.", line, "§4.3.4.2");
      }
      checkNumbers(a, line);
      checkRange(a, line, "EXT-X-STREAM-INF");
      if (!a.has("CODECS")) {
        add(Severity.WARNING, "CODECS_MISSING", "EXT-X-STREAM-INF should include CODECS so players can skip "
            + "variants they cannot decode.", line, "§4.3.4.2");
      }
      if (!a.has("RESOLUTION") && v.codecs().stream().anyMatch(PlaylistValidator::isVideoCodec)) {
        add(Severity.WARNING, "RESOLUTION_MISSING", "Video variant should include RESOLUTION.", line, "§4.3.4.2");
      }
      a.get("HDCP-LEVEL").filter(h -> !Set.of("TYPE-0", "TYPE-1", "NONE").contains(h)).ifPresent(h ->
          add(Severity.ERROR, "HDCP_LEVEL_INVALID", "HDCP-LEVEL must be TYPE-0 or NONE (TYPE-1 from RFC 8216bis is also accepted).", line, "§4.3.4.2"));

      for (String[] ref : new String[][] {
          {"AUDIO", "AUDIO"}, {"VIDEO", "VIDEO"}, {"SUBTITLES", "SUBTITLES"}, {"CLOSED-CAPTIONS", "CLOSED-CAPTIONS"}}) {
        String attr = ref[0];
        if (!a.has(attr)) {
          continue;
        }
        if (attr.equals("CLOSED-CAPTIONS") && !a.isQuoted(attr)) {
          if ("NONE".equals(a.getOrNull(attr))) {
            anyCcNone = true;
            continue;
          }
          add(Severity.ERROR, "ATTRIBUTE_NOT_QUOTED", "EXT-X-STREAM-INF: CLOSED-CAPTIONS must be a quoted-string or "
              + "the enumerated value NONE.", line, "§4.3.4.2");
        }
        String group = a.getOrNull(attr);
        if (!group.isEmpty() && !groups.getOrDefault(ref[1], Set.of()).contains(group)) {
          add(Severity.ERROR, "GROUP_NOT_FOUND", attr + "=\"" + group + "\" does not match the GROUP-ID of any "
              + "EXT-X-MEDIA tag with TYPE=" + ref[1] + ".", line, "§4.3.4.2");
        }
      }
      if (!"NONE".equals(a.getOrNull("CLOSED-CAPTIONS")) || a.isQuoted("CLOSED-CAPTIONS")) {
        allCcNone = false;
      }
    }
    if (anyCcNone && !allCcNone) {
      add(Severity.ERROR, "CLOSED_CAPTIONS_NONE_INCONSISTENT", "CLOSED-CAPTIONS=NONE is used on some variants; when "
          + "it is used, every EXT-X-STREAM-INF must have CLOSED-CAPTIONS=NONE.", null, "§4.3.4.2");
    }
  }

  /** The numbers that variants and I-frame variants have. Returns whether they are possible. */
  private boolean checkNumbers(AttributeList a, int line) {
    Long peak = Playlist.parseLong(a.getOrNull("BANDWIDTH"));
    Long average = Playlist.parseLong(a.getOrNull("AVERAGE-BANDWIDTH"));
    if (a.has("BANDWIDTH") && peak == null) {
      add(Severity.ERROR, "BANDWIDTH_INVALID", "BANDWIDTH must be a decimal integer (bits per second).", line, "§4.3.4.2");
    }
    if (a.has("AVERAGE-BANDWIDTH") && average == null) {
      add(Severity.ERROR, "AVERAGE_BANDWIDTH_INVALID", "AVERAGE-BANDWIDTH must be a decimal integer.", line, "§4.3.4.2");
    } else if (average != null && peak != null && average > peak) {
      add(Severity.WARNING, "AVERAGE_BANDWIDTH_ABOVE_PEAK", "AVERAGE-BANDWIDTH (" + average + ") is higher than the peak BANDWIDTH ("
          + peak + ").", line, "§4.3.4.2");
    }
    a.get("RESOLUTION").filter(r -> !AttributeList.isResolution(r)).ifPresent(r ->
        add(Severity.ERROR, "RESOLUTION_INVALID", "RESOLUTION must be <width>x<height>.", line, "§4.3.4.2"));
    a.get("FRAME-RATE").filter(f -> !DECIMAL_FLOAT.matcher(f).matches()).ifPresent(f ->
        add(Severity.ERROR, "FRAME_RATE_INVALID", "FRAME-RATE must be a decimal number.", line, "§4.3.4.2"));
    if (a.has("SCORE") && a.decimal("SCORE").filter(s -> s > 0).isEmpty()) {
      addBis(Severity.ERROR, "SCORE_INVALID", "SCORE must be a positive decimal number.", line, "EXT-X-STREAM-INF");
    }
    // 12 bits for each pixel, and room for any sound.
    Double uncompressed = a.resolution("RESOLUTION").map(r -> 12.0 * r[0] * r[1] * a.decimal("FRAME-RATE").filter(f -> f >= 1).orElse(60.0)
        + 10_000_000).orElse(null);
    List<String> odd = new ArrayList<>();
    for (String name : List.of("BANDWIDTH", "AVERAGE-BANDWIDTH")) {
      Long bits = name.equals("BANDWIDTH") ? peak : average;
      if (bits != null && (bits < 1000 || bits > 1_000_000_000L)) {
        odd.add(name + " is " + bits + " bits per second" + (bits > 0 && bits < 1000 ? ". Are these kilobits?" : "."));
      } else if (bits != null && uncompressed != null && bits > uncompressed) {
        odd.add(name + " is " + bits + " bits per second, more than video of this size has without any compression.");
      }
    }
    a.decimal("FRAME-RATE").filter(f -> f < 1 || f > 300).ifPresent(f -> odd.add("FRAME-RATE is " + trim(f) + " pictures per second."));
    if (!odd.isEmpty()) {
      add(Severity.WARNING, "VALUE_IMPLAUSIBLE", String.join(" ", odd) + " Players choose the variant by these numbers.", line, "§4.3.4.2");
    }
    return odd.isEmpty();
  }

  /** Players that don't know the value don't choose the variant at all. */
  private void checkRange(AttributeList a, int line, String tag) {
    a.get("VIDEO-RANGE").filter(r -> !Set.of("SDR", "HLG", "PQ").contains(r)).ifPresent(r ->
        addBis(Severity.ERROR, "VIDEO_RANGE_INVALID", "VIDEO-RANGE must be SDR, HLG or PQ, got '" + r + "'. Players leave out what has a "
            + "value they don't know.", line, tag));
  }

  private static final Pattern CHANNELS = Pattern.compile("0*[1-9]\\d{0,3}(?:/[A-Z0-9,-]*+)*+");

  private void checkChannels(Rendition r) {
    String channels = r.attributes().getOrNull("CHANNELS");
    if (channels == null || channels.isEmpty()) { // empty ones have a check of their own
      return;
    }
    if (r.type() != null && !r.type().equals("AUDIO")) {
      addBis(Severity.ERROR, "CHANNELS_INVALID", "CHANNELS is only allowed when TYPE is AUDIO.", r.line(), "EXT-X-MEDIA");
    } else if (!CHANNELS.matcher(channels).matches()) {
      String count = channels.split("/", 2)[0];
      boolean speakers = count.matches("[1-9]\\.[12]");
      addBis(Severity.ERROR, "CHANNELS_INVALID", "CHANNELS must begin with the number of channels" + (speakers ? ", and " + count
          + " sound has " + (count.charAt(0) + count.charAt(2) - 2 * '0') + " of them" : ", such as \"2\" or \"6\", and identifiers in "
          + "capital letters can follow") + ". Got \"" + channels + "\".", r.line(), "EXT-X-MEDIA");
    } else if (channels.matches("\\d+//.+")) {
      addBis(Severity.ERROR, "CHANNELS_INVALID", "The second part of CHANNELS must not be empty when there is a third one. For sound "
          + "that isn't spatial it is \"-\". Got \"" + channels + "\".", r.line(), "EXT-X-MEDIA");
    }
  }

  private void checkRenditions() {
    Map<String, List<Rendition>> byGroup = new LinkedHashMap<>();
    for (Rendition r : p.renditions()) {
      AttributeList a = r.attributes();
      int line = r.line();
      String type = r.type();
      if (type == null) {
        add(Severity.ERROR, "MEDIA_MISSING_TYPE", "EXT-X-MEDIA requires TYPE.", line, "§4.3.4.1");
      } else if (!MEDIA_TYPES.contains(type)) {
        add(Severity.ERROR, "MEDIA_INVALID_TYPE", "TYPE must be AUDIO, VIDEO, SUBTITLES or CLOSED-CAPTIONS, got '"
            + type + "'.", line, "§4.3.4.1");
      }
      if (r.groupId() == null) {
        add(Severity.ERROR, "MEDIA_MISSING_GROUP_ID", "EXT-X-MEDIA requires GROUP-ID.", line, "§4.3.4.1");
      }
      if (r.name() == null) {
        add(Severity.ERROR, "MEDIA_MISSING_NAME", "EXT-X-MEDIA requires NAME.", line, "§4.3.4.1");
      }
      if ("SUBTITLES".equals(type) && !a.has("URI")) {
        add(Severity.ERROR, "MEDIA_SUBTITLES_WITHOUT_URI", "SUBTITLES renditions require URI.", line, "§4.3.4.1");
      }
      if ("CLOSED-CAPTIONS".equals(type)) {
        if (a.has("URI")) {
          add(Severity.ERROR, "MEDIA_CLOSED_CAPTIONS_WITH_URI", "CLOSED-CAPTIONS renditions must not have a URI.",
              line, "§4.3.4.1");
        }
        if (!a.has("INSTREAM-ID")) {
          add(Severity.ERROR, "MEDIA_MISSING_INSTREAM_ID", "CLOSED-CAPTIONS renditions require INSTREAM-ID.", line,
              "§4.3.4.1");
        }
      } else if (a.has("INSTREAM-ID") && p.effectiveVersion() < 13) {
        add(Severity.ERROR, "MEDIA_INSTREAM_ID_NOT_CC", "INSTREAM-ID is only allowed when TYPE is CLOSED-CAPTIONS, or from "
            + "EXT-X-VERSION 13 on.", line, "§4.3.4.1");
      }
      a.get("INSTREAM-ID").filter(id -> ("CLOSED-CAPTIONS".equals(type) || p.effectiveVersion() < 13) && !INSTREAM_ID.matcher(id).matches()).ifPresent(id ->
          add(Severity.ERROR, "MEDIA_INVALID_INSTREAM_ID", "INSTREAM-ID must be CC1-CC4 or SERVICE1-SERVICE63, got '"
              + id + "'.", line, "§4.3.4.1"));
      for (String yesNo : List.of("DEFAULT", "AUTOSELECT", "FORCED")) {
        a.get(yesNo).filter(v -> !v.equals("YES") && !v.equals("NO")).ifPresent(v ->
            add(Severity.ERROR, "MEDIA_INVALID_" + yesNo, yesNo + " must be YES or NO, got '" + v + "'.", line,
                "§4.3.4.1"));
      }
      if ("YES".equals(a.getOrNull("DEFAULT")) && "NO".equals(a.getOrNull("AUTOSELECT"))) {
        add(Severity.ERROR, "MEDIA_DEFAULT_WITHOUT_AUTOSELECT", "When DEFAULT=YES, AUTOSELECT (if present) must be YES.",
            line, "§4.3.4.1");
      }
      if (a.has("FORCED") && !"SUBTITLES".equals(type)) {
        add(Severity.ERROR, "MEDIA_FORCED_NOT_SUBTITLES", "FORCED is only allowed when TYPE is SUBTITLES.", line,
            "§4.3.4.1");
      }
      checkChannels(r);
      if (type != null && r.groupId() != null) {
        byGroup.computeIfAbsent(type + "/" + r.groupId(), k -> new ArrayList<>()).add(r);
      }
    }
    byGroup.forEach((group, members) -> {
      Map<String, Long> names = members.stream().filter(m -> m.name() != null)
          .collect(Collectors.groupingBy(Rendition::name, Collectors.counting()));
      names.forEach((name, n) -> {
        if (n > 1) {
          add(Severity.ERROR, "MEDIA_DUPLICATE_NAME", "Rendition group " + group + " has " + n + " members named '"
              + name + "'; names must be unique within a group.", members.get(0).line(), "§4.3.4.1.1");
        }
      });
      long defaults = members.stream().filter(m -> "YES".equals(m.attributes().getOrNull("DEFAULT"))).count();
      if (defaults > 1) {
        add(Severity.ERROR, "MEDIA_MULTIPLE_DEFAULTS", "Rendition group " + group + " has " + defaults
            + " members with DEFAULT=YES; at most one is allowed.", members.get(0).line(), "§4.3.4.1.1");
      }
    });
  }

  private void checkIFrameVariants() {
    Map<String, Long> highest = new HashMap<>();
    if (!p.iFrameVariants().isEmpty()) {
      for (Variant v : p.variants()) {
        Long bits = Playlist.parseLong(v.attributes().getOrNull("BANDWIDTH"));
        if (bits != null && bits >= 1000 && v.attributes().has("RESOLUTION")) {
          highest.merge(v.attributes().getOrNull("RESOLUTION"), bits, Math::max);
        }
      }
    }
    for (IFrameVariant v : p.iFrameVariants()) {
      AttributeList a = v.attributes();
      if (!a.has("BANDWIDTH")) {
        add(Severity.ERROR, "IFRAME_BANDWIDTH_MISSING", "EXT-X-I-FRAME-STREAM-INF requires BANDWIDTH.", v.line(),
            "§4.3.4.3");
      }
      checkRange(a, v.line(), "EXT-X-I-FRAME-STREAM-INF");
      if (checkNumbers(a, v.line())) {
        checkIFrameBandwidth(a, highest.get(a.getOrNull("RESOLUTION")), v.line());
      }
      if (!a.has("URI")) {
        add(Severity.ERROR, "IFRAME_URI_MISSING", "EXT-X-I-FRAME-STREAM-INF requires URI.", v.line(), "§4.3.4.3");
      }
    }
  }

  /** The I-frames are a part of the video, so they can't need many times its bitrate. */
  private void checkIFrameBandwidth(AttributeList a, Long video, int line) {
    Long bits = Playlist.parseLong(a.getOrNull("BANDWIDTH"));
    if (bits != null && video != null && bits / 10 > video) {
      add(Severity.WARNING, "VALUE_IMPLAUSIBLE", "BANDWIDTH of the I-frames is " + bits + " bits per second, more than ten times that of "
          + "the whole video in " + a.getOrNull("RESOLUTION") + " (" + video + ").", line, "§4.3.4.3");
    }
  }

  private void checkSessionData() {
    Set<List<String>> seen = new HashSet<>();
    for (Key k : p.sessionKeys()) {
      AttributeList a = k.attributes();
      if (!seen.add(java.util.stream.Stream.of("METHOD", "URI", "IV", "KEYFORMAT", "KEYFORMATVERSIONS").map(n -> a.get(n).orElse("")).toList())) {
        add(Severity.ERROR, "SESSION_KEY_DUPLICATE", "The same EXT-X-SESSION-KEY is there more than once.", k.line(), "§4.3.4.5");
      }
    }
    for (Tag t : p.tags("EXT-X-SESSION-DATA")) {
      AttributeList a = t.attributes();
      if (a.has("DATA-ID") && !seen.add(List.of(a.getOrNull("DATA-ID"), a.get("LANGUAGE").orElse("")))) {
        add(Severity.ERROR, "SESSION_DATA_DUPLICATE", "There is more than one EXT-X-SESSION-DATA with the DATA-ID "
            + a.getOrNull("DATA-ID") + a.get("LANGUAGE").map(l -> " and the LANGUAGE " + l).orElse("") + ".", t.line(), "§4.3.4.4");
      }
      if (!a.has("DATA-ID")) {
        add(Severity.ERROR, "SESSION_DATA_MISSING_DATA_ID", "EXT-X-SESSION-DATA requires DATA-ID.", t.line(),
            "§4.3.4.4");
      }
      if (a.has("VALUE") == a.has("URI")) {
        add(Severity.ERROR, "SESSION_DATA_VALUE_XOR_URI", "EXT-X-SESSION-DATA must have exactly one of VALUE or URI.",
            t.line(), "§4.3.4.4");
      }
    }
  }

  // ---------------------------------------------------------------- helpers

  static boolean isVideoCodec(String codec) {
    int dot = codec.indexOf('.');
    String prefix = (dot < 0 ? codec : codec.substring(0, dot)).toLowerCase();
    return VIDEO_CODEC_PREFIXES.contains(prefix);
  }

  public static OffsetDateTime parseDateTime(String value) {
    if (value == null) {
      return null;
    }
    try {
      return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    } catch (DateTimeParseException e) {
      // RFC 8216 examples also use "+0000"-style offsets.
      try {
        return OffsetDateTime.parse(value, COMPACT_OFFSET);
      } catch (DateTimeParseException e2) {
        return null;
      }
    }
  }

  private static String lines(List<Integer> lines) {
    String head = lines.stream().limit(5).map(String::valueOf).collect(Collectors.joining(", "));
    return (lines.size() == 1 ? "line " : "lines ") + head + (lines.size() > 5 ? " and " + (lines.size() - 5)
        + " more" : "");
  }

  /** A number for messages: at most 3 decimals, no trailing zeros, no float noise like 0.30000000000000004. */
  private static String trim(double d) {
    if (Double.isNaN(d) || Double.isInfinite(d)) {
      return String.valueOf(d);
    }
    java.math.BigDecimal b = java.math.BigDecimal.valueOf(d).setScale(3, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros();
    return b.scale() <= 0 ? b.toBigInteger().toString() : b.toPlainString();
  }

  private void add(Severity severity, String code, String message, Integer line, String section) {
    findings.add(new Finding(severity, code, message, source, line, RFC + section));
  }
}
