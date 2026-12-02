package ai.hlsanalyzer.validate;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.ByteRange;
import ai.hlsanalyzer.playlist.IFrameVariant;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Variant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Deterministic RFC 8216 checks on a single parsed playlist. Every rule cites the section it
 * enforces. Checks that need more than one playlist (variants vs. master) or the media itself live
 * in {@code Analyzer} and {@code SegmentChecker}.
 */
public final class PlaylistValidator {

  private static final String RFC = "RFC 8216 ";
  private static final Set<String> ATTRIBUTE_LIST_TAGS = Set.of(
      "EXT-X-KEY", "EXT-X-MAP", "EXT-X-DATERANGE", "EXT-X-MEDIA", "EXT-X-STREAM-INF",
      "EXT-X-I-FRAME-STREAM-INF", "EXT-X-SESSION-DATA", "EXT-X-SESSION-KEY", "EXT-X-START");
  private static final Set<String> DEPRECATED_TAGS = Set.of("EXT-X-ALLOW-CACHE");
  private static final Set<String> KEY_METHODS = Set.of("NONE", "AES-128", "SAMPLE-AES");
  private static final Set<String> MEDIA_TYPES = Set.of("AUDIO", "VIDEO", "SUBTITLES", "CLOSED-CAPTIONS");
  private static final Set<String> VIDEO_CODEC_PREFIXES = Set.of(
      "avc1", "avc3", "hvc1", "hev1", "dvh1", "dvhe", "av01", "vp09", "vp08");
  private static final Pattern IV = Pattern.compile("0[xX][0-9a-fA-F]{32}");
  private static final Pattern INSTREAM_ID = Pattern.compile("CC[1-4]|SERVICE([1-9]|[1-5][0-9]|6[0-3])");
  private static final Pattern SIGNED_FLOAT = Pattern.compile("-?\\d+(\\.\\d+)?");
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
    checkAttributeLists();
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
  }

  private void checkAttributeLists() {
    for (Tag t : p.tags()) {
      if (!ATTRIBUTE_LIST_TAGS.contains(t.name())) {
        continue;
      }
      AttributeList a = t.attributes();
      for (String problem : a.problems()) {
        add(Severity.ERROR, "ATTRIBUTE_LIST_MALFORMED", t.name() + ": " + problem + ".", t.line(), "§4.2");
      }
      for (String name : List.of("URI", "CODECS", "GROUP-ID", "NAME", "LANGUAGE", "ASSOC-LANGUAGE", "AUDIO",
          "VIDEO", "SUBTITLES", "INSTREAM-ID", "CHARACTERISTICS", "KEYFORMAT", "KEYFORMATVERSIONS", "ID",
          "CLASS", "START-DATE", "END-DATE", "DATA-ID", "VALUE", "BYTERANGE")) {
        if (a.has(name) && !a.isQuoted(name) && !(name.equals("VALUE") && t.name().equals("EXT-X-DATERANGE"))) {
          add(Severity.ERROR, "ATTRIBUTE_NOT_QUOTED", t.name() + ": " + name + " must be a quoted-string.",
              t.line(), "§4.2");
        }
      }
      for (String name : List.of("METHOD", "TYPE", "DEFAULT", "AUTOSELECT", "FORCED", "HDCP-LEVEL",
          "END-ON-NEXT", "PRECISE")) {
        if (a.isQuoted(name)) {
          add(Severity.ERROR, "ATTRIBUTE_QUOTED", t.name() + ": " + name
              + " is an enumerated-string and must not be quoted.", t.line(), "§4.2");
        }
      }
    }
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

    // RFC 8216 §7: features that require a minimum protocol version.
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
    if (!needs.isEmpty()) {
      int required = needs.lastKey();
      int declared = p.effectiveVersion();
      if (declared < required) {
        List<String> reasons = needs.tailMap(declared + 1).values().stream().flatMap(List::stream).toList();
        Integer line = versions.isEmpty() ? 1 : versions.get(0).line();
        add(Severity.ERROR, "VERSION_TOO_LOW",
            "Uses features that need EXT-X-VERSION " + required + " but declares "
                + (p.version() != null ? String.valueOf(declared)
                    : versions.isEmpty() ? "none (version 1)" : "an invalid version (treated as 1)") + ": "
                + String.join(", ", reasons) + ".",
            line, "§7");
      }
    }

    if (p.effectiveVersion() >= 6) {
      for (Variant v : p.variants()) {
        if (v.attributes().has("PROGRAM-ID")) {
          add(Severity.WARNING, "PROGRAM_ID_REMOVED", "PROGRAM-ID was removed in protocol version 6.", v.line(), "§7");
        }
      }
    }
    for (Tag t : p.tags()) {
      if (DEPRECATED_TAGS.contains(t.name())) {
        add(p.effectiveVersion() >= 7 ? Severity.WARNING : Severity.INFO, "DEPRECATED_TAG",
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
      a.get("PRECISE").filter(v -> !v.equals("YES") && !v.equals("NO")).ifPresent(v ->
          add(Severity.ERROR, "START_INVALID_PRECISE", "PRECISE must be YES or NO.", t.line(), "§4.3.5.2"));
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
    checkSequenceTags();

    String type = p.playlistType();
    List<Tag> types = p.tags("EXT-X-PLAYLIST-TYPE");
    if (types.size() > 1) {
      add(Severity.ERROR, "PLAYLIST_TYPE_DUPLICATE", "EXT-X-PLAYLIST-TYPE appears more than once.",
          types.get(1).line(), "§4.3.3.5");
    }
    if (type != null && !type.equals("VOD") && !type.equals("EVENT")) {
      add(Severity.ERROR, "PLAYLIST_TYPE_INVALID", "EXT-X-PLAYLIST-TYPE must be EVENT or VOD, got '" + type + "'.",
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
    } else if (p.isLive() && !"EVENT".equals(type) && target != null && p.totalDuration() < 3.0 * target) {
      add(Severity.WARNING, "LIVE_WINDOW_TOO_SHORT", String.format(
          "Live playlist holds %.1fs of media, less than 3 x target duration (%ds); servers must not shrink a live "
              + "playlist below that.", p.totalDuration(), 3 * target), null, "§6.2.2");
    }

    p.tags("EXT-X-KEY").forEach(t -> checkKey(new Key(t.attributes(), t.line()), false));
    checkMaps();
    checkByteRanges();
    checkProgramDateTimes();
    checkDateRanges();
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
    if (!KEY_METHODS.contains(method)) {
      add(Severity.ERROR, "KEY_INVALID_METHOD", tag + " METHOD must be NONE, AES-128 or SAMPLE-AES, got '"
          + method + "'.", key.line(), ref);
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

  private void checkMaps() {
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

  private void checkByteRanges() {
    for (Tag t : p.tags("EXT-X-BYTERANGE")) {
      if (ByteRange.parse(t.value()).isEmpty()) {
        add(Severity.ERROR, "BYTERANGE_INVALID", "EXT-X-BYTERANGE must be <n>[@<o>].", t.line(), "§4.3.2.2");
      }
    }
    for (MediaSegment s : p.segments()) {
      ByteRange br = s.byteRange();
      if (br != null && br.offset() == null && br.resolvedOffset() == null) {
        add(Severity.ERROR, "BYTERANGE_MISSING_OFFSET", "EXT-X-BYTERANGE has no offset, but the previous segment "
            + "is not a sub-range of the same resource.", s.line(), "§4.3.2.2");
      }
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

  private void checkDateRanges() {
    List<Tag> ranges = p.tags("EXT-X-DATERANGE");
    if (!ranges.isEmpty() && !p.has("EXT-X-PROGRAM-DATE-TIME")) {
      add(Severity.ERROR, "DATERANGE_WITHOUT_PROGRAM_DATE_TIME", "A playlist with EXT-X-DATERANGE must also "
          + "contain at least one EXT-X-PROGRAM-DATE-TIME.", ranges.get(0).line(), "§4.3.2.7");
    }
    for (Tag t : ranges) {
      AttributeList a = t.attributes();
      if (!a.has("ID")) {
        add(Severity.ERROR, "DATERANGE_MISSING_ID", "EXT-X-DATERANGE requires ID.", t.line(), "§4.3.2.7");
      }
      String start = a.getOrNull("START-DATE");
      if (start == null) {
        add(Severity.ERROR, "DATERANGE_MISSING_START_DATE", "EXT-X-DATERANGE requires START-DATE.", t.line(),
            "§4.3.2.7");
      }
      String end = a.getOrNull("END-DATE");
      OffsetDateTime s = parseDateTime(start);
      OffsetDateTime e = parseDateTime(end);
      if (s != null && e != null && e.isBefore(s)) {
        add(Severity.ERROR, "DATERANGE_END_BEFORE_START", "END-DATE is before START-DATE.", t.line(), "§4.3.2.7");
      }
      a.get("DURATION").filter(d -> !DECIMAL_FLOAT.matcher(d).matches()).ifPresent(d ->
          add(Severity.ERROR, "DATERANGE_INVALID_DURATION", "DURATION must be a non-negative decimal number.",
              t.line(), "§4.3.2.7"));
      if ("YES".equals(a.getOrNull("END-ON-NEXT")) && !a.has("CLASS")) {
        add(Severity.ERROR, "DATERANGE_END_ON_NEXT_WITHOUT_CLASS", "END-ON-NEXT=YES requires a CLASS attribute.",
            t.line(), "§4.3.2.7");
      }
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
    p.sessionKeys().forEach(k -> checkKey(k, true));
  }

  private void checkVariants() {
    Map<String, Set<String>> groups = new HashMap<>();
    for (Rendition r : p.renditions()) {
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
      } else if (v.bandwidth() == null) {
        add(Severity.ERROR, "BANDWIDTH_INVALID", "BANDWIDTH must be a decimal integer (bits per second).", line,
            "§4.3.4.2");
      }
      if (a.has("AVERAGE-BANDWIDTH")) {
        if (v.averageBandwidth() == null) {
          add(Severity.ERROR, "AVERAGE_BANDWIDTH_INVALID", "AVERAGE-BANDWIDTH must be a decimal integer.", line,
              "§4.3.4.2");
        } else if (v.bandwidth() != null && v.averageBandwidth() > v.bandwidth()) {
          add(Severity.WARNING, "AVERAGE_BANDWIDTH_ABOVE_PEAK", "AVERAGE-BANDWIDTH (" + v.averageBandwidth()
              + ") is higher than the peak BANDWIDTH (" + v.bandwidth() + ").", line, "§4.3.4.2");
        }
      }
      if (!a.has("CODECS")) {
        add(Severity.WARNING, "CODECS_MISSING", "EXT-X-STREAM-INF should include CODECS so players can skip "
            + "variants they cannot decode.", line, "§4.3.4.2");
      }
      if (a.has("RESOLUTION")) {
        if (!AttributeList.isResolution(a.getOrNull("RESOLUTION"))) {
          add(Severity.ERROR, "RESOLUTION_INVALID", "RESOLUTION must be <width>x<height>.", line, "§4.3.4.2");
        }
      } else if (v.codecs().stream().anyMatch(PlaylistValidator::isVideoCodec)) {
        add(Severity.WARNING, "RESOLUTION_MISSING", "Video variant should include RESOLUTION.", line, "§4.3.4.2");
      }
      a.get("FRAME-RATE").filter(f -> !DECIMAL_FLOAT.matcher(f).matches()).ifPresent(f ->
          add(Severity.ERROR, "FRAME_RATE_INVALID", "FRAME-RATE must be a decimal number.", line, "§4.3.4.2"));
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
        if (!groups.getOrDefault(ref[1], Set.of()).contains(group)) {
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
      } else if (a.has("INSTREAM-ID")) {
        add(Severity.ERROR, "MEDIA_INSTREAM_ID_NOT_CC", "INSTREAM-ID is only allowed when TYPE is CLOSED-CAPTIONS.",
            line, "§4.3.4.1");
      }
      a.get("INSTREAM-ID").filter(id -> !INSTREAM_ID.matcher(id).matches()).ifPresent(id ->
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
    for (IFrameVariant v : p.iFrameVariants()) {
      AttributeList a = v.attributes();
      if (!a.has("BANDWIDTH")) {
        add(Severity.ERROR, "IFRAME_BANDWIDTH_MISSING", "EXT-X-I-FRAME-STREAM-INF requires BANDWIDTH.", v.line(),
            "§4.3.4.3");
      }
      if (!a.has("URI")) {
        add(Severity.ERROR, "IFRAME_URI_MISSING", "EXT-X-I-FRAME-STREAM-INF requires URI.", v.line(), "§4.3.4.3");
      }
    }
  }

  private void checkSessionData() {
    for (Tag t : p.tags("EXT-X-SESSION-DATA")) {
      AttributeList a = t.attributes();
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

  static OffsetDateTime parseDateTime(String value) {
    if (value == null) {
      return null;
    }
    try {
      return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    } catch (DateTimeParseException e) {
      // RFC 8216 examples also use "+0000"-style offsets.
      try {
        return OffsetDateTime.parse(value, DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss[.SSS]XX"));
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

  private static String trim(double d) {
    return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
  }

  private void add(Severity severity, String code, String message, Integer line, String section) {
    findings.add(new Finding(severity, code, message, source, line, RFC + section));
  }
}
