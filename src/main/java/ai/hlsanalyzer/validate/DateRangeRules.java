package ai.hlsanalyzer.validate;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.SpliceInfo;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.security.Secrets;
import java.net.URI;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Checks of EXT-X-DATERANGE and of the interstitials (ads and other inserted content) it can schedule. */
public final class DateRangeRules {

  private static final String RFC = "RFC 8216 §4.3.2.7";
  private static final String BIS = "RFC 8216bis, EXT-X-DATERANGE";
  public static final String APPENDIX = "RFC 8216bis, Appendix D";
  private static final String PRELOADS = "RFC 8216bis, Appendix F";
  public static final String SCHEDULES = PlaylistValidator.PREVIEW + "Appendix H";
  private static final String SPLICES = "RFC 8216 §4.3.2.7.1";
  private static final String SPLICE_OUT = "SCTE35-OUT";
  private static final String SPLICE_IN = "SCTE35-IN";

  private static final Pattern DECIMAL_INTEGER = Pattern.compile("\\d{1,20}");
  private static final Pattern DECIMAL_FLOAT = Pattern.compile("\\d+(\\.\\d+)?");
  private static final Pattern SIGNED_FLOAT = Pattern.compile("-?\\d+(\\.\\d+)?");
  private static final Pattern LABEL_ID = Pattern.compile("[A-Za-z_\\-]+");
  /** Dates usually have milliseconds and durations sometimes fewer digits. */
  private static final double ROUNDING = 0.1;
  /** Some packagers round the planned duration of an ad break. */
  private static final double ROUNDED_TO_SECONDS = 1;
  /** How much of a value a message quotes. */
  private static final int MAX_QUOTED = 80;

  private final Playlist p;
  private final String source;
  private final List<Finding> out = new ArrayList<>();
  /** The lines of messages with a wrong checksum, by the attribute they are in. An encoder that gets it wrong always does. */
  private final Map<String, List<Integer>> checksums = new LinkedHashMap<>();

  /** What relative addresses are relative to: the playlist, or the schedule that a date range comes from. */
  private final URI base;

  private DateRangeRules(Playlist p, String source, URI base) {
    this.base = base;
    this.p = p;
    this.source = source;
  }

  static List<Finding> check(Playlist p, String source) {
    DateRangeRules rules = new DateRangeRules(p, source, p.uri());
    rules.run();
    return rules.out;
  }

  /** What is wrong with a date range from a schedule. The findings have no line, because the file isn't a playlist. */
  public static List<Finding> scheduled(DateRange r, Playlist p, URI schedule) {
    DateRangeRules rules = new DateRangeRules(p, schedule.toString(), schedule);
    rules.checkRange(r);
    if (r.isInterstitial()) {
      rules.checkInterstitial(r);
    } else if (r.isSchedule()) {
      rules.checkScheduleTag(r);
    }
    String which = r.id() == null ? "A date range without ID: " : "Date range \"" + shorten(r.id()) + "\": ";
    return rules.out.stream().map(f -> new Finding(f.severity(), f.code(), which + f.message(), f.source(), null, f.reference())).toList();
  }

  private void run() {
    List<DateRange> ranges = DateRange.of(p);
    if (ranges.isEmpty()) {
      return;
    }
    if (!p.has("EXT-X-PROGRAM-DATE-TIME")) {
      add(Severity.ERROR, "DATERANGE_WITHOUT_PROGRAM_DATE_TIME", "A playlist with EXT-X-DATERANGE must also "
          + "contain at least one EXT-X-PROGRAM-DATE-TIME.", ranges.get(0).line(), RFC);
    }
    ranges.forEach(this::checkRange);
    checkSplices(ranges);
    checksums.forEach((name, lines) -> add(Severity.WARNING, "SCTE35_CHECKSUM_WRONG", lines.size() == 1
        ? "The checksum (CRC_32) of the SCTE-35 message in " + name + " is wrong. The message was changed or cut, or its checksum was "
            + "never set. Ad servers may reject it."
        : "The checksum (CRC_32) of " + lines.size() + " SCTE-35 messages in " + name + " is wrong, first in this line. The messages were "
            + "changed or cut, or their checksums were never set. Ad servers may reject them.", Collections.min(lines), "ANSI/SCTE 35"));
    List<DateRange> interstitials = ranges.stream().filter(DateRange::isInterstitial).toList();
    if (!interstitials.isEmpty()) {
      interstitials.forEach(this::checkInterstitial);
      checkSchedule(interstitials);
    }
    ranges.stream().filter(DateRange::isSchedule).forEach(this::checkScheduleTag);
    ranges.stream().filter(DateRange::isPreload).forEach(r -> checkPreload(r, ranges));
  }

  // ---------------------------------------------------------------- schedules and preloading

  private void checkScheduleTag(DateRange r) {
    String problem = uriProblem(r, "X-URI");
    if (problem != null) {
      add(Severity.ERROR, "SCHEDULE_URI_INVALID", "A Date Range Schedule " + problem + " Players find nothing to schedule.", r.line(), SCHEDULES);
    }
  }

  /** What is wrong with an address that a date range must have, or null. */
  private String uriProblem(DateRange r, String name) {
    String value = r.get(name);
    if (value == null || value.isBlank()) {
      return "needs " + name + " with an address.";
    }
    return !r.isQuoted(name) ? "needs quotes around " + name + "." : !hasUnknownVariable(value) && Uris.resolve(base, value) == null
        ? "has an " + name + " that isn't a valid URI." : null;
  }

  private void checkPreload(DateRange r, List<DateRange> all) {
    List<String> problems = new ArrayList<>();
    String uri = uriProblem(r, "X-URI");
    if (uri != null) {
      problems.add("It " + uri);
    }
    List<String> missing = java.util.stream.Stream.of("X-TARGET-ID", "X-TARGET-CLASS").filter(n -> r.get(n) == null || r.get(n).isEmpty() || !r.isQuoted(n)).toList();
    if (!missing.isEmpty()) {
      problems.add("It needs " + String.join(" and ", missing) + " as a text in quotes," + (missing.size() == 1 ? " which says" : " which say") + " what the file is for.");
    }
    if (!r.has("DURATION") && !r.has("END-DATE")) {
      problems.add("It needs DURATION or END-DATE, which say how long there is time to load the file.");
    }
    List<String> extra = java.util.stream.Stream.of("CUE", "END-ON-NEXT").filter(r::has).toList();
    if (!extra.isEmpty()) {
      problems.add("It must not have " + String.join(" or ", extra) + ".");
    }
    String join = r.get("X-DURATION-AT-JOIN");
    if (join != null && (r.isQuoted("X-DURATION-AT-JOIN") || seconds(join) == null || seconds(join) == 0)) {
      problems.add("X-DURATION-AT-JOIN must be a number of seconds above 0, without quotes.");
    }
    if (!problems.isEmpty()) {
      add(Severity.ERROR, "PRELOAD_RANGE_INVALID", "This date range tells players to load something early, but they can't use it. "
          + String.join(" ", problems), r.line(), PRELOADS);
    }
    DateRange target = all.stream().filter(t -> t.id() != null && t.id().equals(r.get("X-TARGET-ID"))).findFirst().orElse(null);
    if (target == null || !missing.isEmpty() || uri != null) {
      return; // it usually comes later
    }
    String wasted = null;
    if (!r.get("X-TARGET-CLASS").equals(target.get("CLASS"))) {
      wasted = "X-TARGET-CLASS is \"" + shorten(r.get("X-TARGET-CLASS")) + "\", but \"" + shorten(target.id()) + "\" "
          + (target.has("CLASS") ? "has the CLASS \"" + shorten(target.get("CLASS")) + "\"" : "has no CLASS");
    } else {
      List<String> loads = java.util.stream.Stream.of("X-ASSET-URI", "X-ASSET-LIST", "X-URI").map(target::get).filter(java.util.Objects::nonNull).toList();
      if (!loads.isEmpty() && loads.stream().noneMatch(u -> sameAddress(u, r.get("X-URI")))) {
        wasted = "X-URI is not the address that \"" + shorten(target.id()) + "\" loads";
      }
    }
    if (wasted != null) {
      add(Severity.WARNING, "PRELOAD_RANGE_USELESS", wasted + ". Players throw away what they loaded early, and load the right file when "
          + "they need it.", r.line(), PRELOADS);
    }
  }

  private boolean sameAddress(String a, String b) {
    if (a.equals(b) || hasUnknownVariable(a) || hasUnknownVariable(b)) {
      return true;
    }
    URI x = Uris.resolve(base, a);
    URI y = Uris.resolve(base, b);
    return x == null || x.equals(y);
  }

  // ---------------------------------------------------------------- every date range

  private void checkRange(DateRange r) {
    int line = r.line();
    if (r.id() == null) {
      add(Severity.ERROR, "DATERANGE_MISSING_ID", "EXT-X-DATERANGE requires ID.", line, RFC);
    }
    if (!r.has("START-DATE")) {
      add(Severity.ERROR, "DATERANGE_MISSING_START_DATE", "EXT-X-DATERANGE requires START-DATE.", line, RFC);
    }
    if (!r.conflicts().isEmpty()) { // one finding, however many attributes a hostile tag has
      String name = r.conflicts().keySet().iterator().next();
      int more = r.conflicts().size() - 1;
      add(Severity.ERROR, "DATERANGE_CONFLICTING_ATTRIBUTE", shorten(name) + (more > 0 ? " and " + more
          + " more attribute(s) differ" : " differs") + " from an earlier tag with the same ID, \"" + shorten(r.id())
          + "\". Tags with the same ID describe the same date range, so their values must not change.",
          r.conflicts().get(name), RFC);
    }
    for (String name : List.of("START-DATE", "END-DATE")) {
      String value = r.get(name);
      if (value != null && PlaylistValidator.parseDateTime(value) == null) {
        add(Severity.WARNING, "DATERANGE_INVALID_DATE", name + " '" + shorten(value)
            + "' is not an ISO 8601 date-time with a time zone.", line, RFC);
      }
    }
    for (String name : List.of("DURATION", "PLANNED-DURATION")) {
      String value = r.get(name);
      if (value != null && !DECIMAL_FLOAT.matcher(value).matches()) {
        add(Severity.ERROR, "DATERANGE_INVALID_DURATION", name + " must be a non-negative decimal number.", line, RFC);
      }
    }
    OffsetDateTime start = PlaylistValidator.parseDateTime(r.get("START-DATE"));
    OffsetDateTime end = PlaylistValidator.parseDateTime(r.get("END-DATE"));
    Double duration = seconds(r.get("DURATION"));
    if (start != null && end != null && end.isBefore(start)) {
      add(Severity.ERROR, "DATERANGE_END_BEFORE_START", "END-DATE is before START-DATE.", line, RFC);
    } else if (start != null && end != null && duration != null
        && Math.abs(epoch(end) - epoch(start) - duration) > ROUNDING) {
      add(Severity.ERROR, "DATERANGE_END_MISMATCH", String.format("END-DATE is %.3fs after START-DATE, but DURATION is "
          + "%.3fs. They must agree.", epoch(end) - epoch(start), duration), line, RFC);
    }
    if (r.has("END-ON-NEXT") && !"YES".equals(r.get("END-ON-NEXT"))) {
      add(Severity.ERROR, "DATERANGE_INVALID_END_ON_NEXT", "END-ON-NEXT may only be YES, got '" + shorten(r.get("END-ON-NEXT")) + "'.", line, RFC);
    }
    if ("YES".equals(r.get("END-ON-NEXT"))) {
      if (!r.has("CLASS")) {
        add(Severity.ERROR, "DATERANGE_END_ON_NEXT_WITHOUT_CLASS", "END-ON-NEXT=YES requires a CLASS attribute.", line,
            RFC);
      }
      if (r.has("DURATION") || r.has("END-DATE")) {
        add(Severity.ERROR, "DATERANGE_END_ON_NEXT_WITH_END", "END-ON-NEXT=YES says that the range ends where the next "
            + "one starts, so it must not have a DURATION or END-DATE.", line, RFC);
      }
    }
    List<String> cue = r.list("CUE");
    if (cue.contains("PRE") && cue.contains("POST")) {
      add(Severity.ERROR, "DATERANGE_INVALID_CUE", "CUE must not contain both PRE and POST.", line, BIS);
    }
    checkItems(r, "CUE", Set.of("PRE", "POST", "ONCE"), "DATERANGE_INVALID_CUE", BIS);
  }

  /** An enumerated-string-list. Players ignore items they don't know, so the intended effect is lost. */
  private void checkItems(DateRange r, String name, Set<String> known, String code, String reference) {
    if (!r.has(name)) {
      return;
    }
    if (!r.isQuoted(name)) {
      add(Severity.ERROR, code, name + " must be a quoted-string.", r.line(), reference);
    }
    List<String> unknown = r.list(name).stream().filter(v -> !known.contains(v)).toList();
    if (!unknown.isEmpty()) {
      add(Severity.WARNING, code, name + " contains '" + shorten(unknown.get(0)) + "', which players ignore. Known are "
          + String.join(", ", known.stream().sorted().toList()) + ".", r.line(), reference);
    }
  }

  // ---------------------------------------------------------------- SCTE-35

  /** RFC 8216 §4.3.2.7.1: the signals of broadcasters for the start and the end of an ad break. */
  private void checkSplices(List<DateRange> ranges) {
    Map<String, TreeMap<Instant, DateRange>> open = openBreaks(ranges);
    for (DateRange r : ranges) {
      SpliceInfo out = splice(r, SPLICE_OUT);
      SpliceInfo in = splice(r, SPLICE_IN);
      splice(r, "SCTE35-CMD");
      if (out != null) {
        checkSpliceOut(r, out);
      }
      if (in != null && in.ends().isEmpty() && !in.starts().isEmpty()) {
        add(Severity.ERROR, "SCTE35_WRONG_DIRECTION", "SCTE35-IN must contain the message that ends the ad break, but this "
            + "one starts it.", r.line(SPLICE_IN), SPLICES);
      }
      if (r.has(SPLICE_IN) && !r.has("DURATION") && !r.has("END-DATE") && !"YES".equals(r.get("END-ON-NEXT"))) {
        add(Severity.ERROR, "SCTE35_END_WITHOUT_DURATION", "The tag with SCTE35-IN must also say how long the ad break was, "
            + "with DURATION or END-DATE. Players don't read the message itself.", r.line(SPLICE_IN), SPLICES);
      }
      if (in != null && in.ends().size() == 1 && canBePaired(r) && !r.has(SPLICE_OUT)) {
        TreeMap<Instant, DateRange> starts = open.getOrDefault(event(in, in.ends()), new TreeMap<>());
        Map.Entry<Instant, DateRange> start = starts.floorEntry(startOf(r));
        if (start != null) {
          starts.remove(start.getKey());
          DateRange s = start.getValue();
          add(Severity.WARNING, "SCTE35_PAIR_SPLIT", "This ends the ad break that starts in \"" + shorten(s.id())
              + "\" (line " + s.line(SPLICE_OUT) + "), but has another ID, \"" + shorten(r.id()) + "\". With the same ID, "
              + "players would know that both belong together.", r.line(SPLICE_IN), SPLICES);
        }
      }
    }
  }

  /** The breaks that nothing in their own date range ends, by event and time. */
  private Map<String, TreeMap<Instant, DateRange>> openBreaks(List<DateRange> ranges) {
    Map<String, TreeMap<Instant, DateRange>> open = new HashMap<>();
    for (DateRange r : ranges) {
      if (!r.has(SPLICE_OUT) || r.has(SPLICE_IN) || r.has("DURATION") || r.has("END-DATE") || !canBePaired(r)) {
        continue;
      }
      try {
        SpliceInfo out = SpliceInfo.parse(r.get(SPLICE_OUT));
        // A message that starts several events opens a break and its first ad. Only the break has the ID of this tag.
        if (out.starts().size() == 1) {
          open.computeIfAbsent(event(out, out.starts()), k -> new TreeMap<>()).put(startOf(r), r);
        }
      } catch (IllegalArgumentException e) {
        // reported with the other messages
      }
    }
    return open;
  }

  /** Each interstitial needs its own ID, even when several fill one break. */
  private static boolean canBePaired(DateRange r) {
    return r.id() != null && !r.isInterstitial() && startOf(r) != null;
  }

  private static Instant startOf(DateRange r) {
    OffsetDateTime start = PlaylistValidator.parseDateTime(r.get("START-DATE"));
    return start == null ? null : start.toInstant();
  }

  /** The two commands count their events separately. */
  private static String event(SpliceInfo s, List<Long> events) {
    return s.command() + "/" + events.get(0);
  }

  private void checkSpliceOut(DateRange r, SpliceInfo out) {
    if (out.starts().isEmpty() && !out.ends().isEmpty()) {
      add(Severity.ERROR, "SCTE35_WRONG_DIRECTION", "SCTE35-OUT must contain the message that starts the ad break, but this "
          + "one ends it.", r.line(SPLICE_OUT), SPLICES);
    }
    Double planned = seconds(r.get("PLANNED-DURATION"));
    if (planned != null && !out.durations().isEmpty()
        && out.durations().stream().noneMatch(d -> Math.abs(d - planned) <= ROUNDED_TO_SECONDS)) {
      add(Severity.WARNING, "SCTE35_DURATION_MISMATCH", String.format("PLANNED-DURATION is %.3fs, but the message in "
          + "SCTE35-OUT announces %.3fs.", planned, out.durations().get(0)), r.line(SPLICE_OUT), SPLICES);
    }
  }

  /** Returns null when the attribute is missing, or after reporting that it can't be read. */
  private SpliceInfo splice(DateRange r, String name) {
    String value = r.get(name);
    if (value == null || hasUnknownVariable(value)) {
      return null;
    }
    int line = r.line(name);
    if (r.isQuoted(name)) {
      add(Severity.ERROR, "SCTE35_INVALID", name + " must be a hexadecimal number, without quotes.", line, SPLICES);
    }
    SpliceInfo s;
    try {
      s = SpliceInfo.parse(value);
    } catch (IllegalArgumentException e) {
      if (!r.isQuoted(name)) {
        add(Severity.ERROR, "SCTE35_INVALID", name + " is not a complete SCTE-35 message: " + e.getMessage() + ".", line,
            SPLICES);
      }
      return null;
    }
    if (!s.checksumOk()) {
      checksums.computeIfAbsent(name, k -> new ArrayList<>()).add(line);
    }
    if (s.canceled()) {
      add(Severity.WARNING, "SCTE35_CANCELED", "The message in " + name + " cancels an ad break. A canceled break should not "
          + "be in the playlist.", line, SPLICES);
    }
    return s;
  }

  // ---------------------------------------------------------------- interstitials

  private void checkInterstitial(DateRange r) {
    int line = r.line();
    boolean uri = r.has("X-ASSET-URI");
    boolean list = r.has("X-ASSET-LIST");
    if (uri == list) {
      add(Severity.ERROR, "INTERSTITIAL_ASSET_MISSING", uri
          ? "An interstitial must not have both X-ASSET-URI and X-ASSET-LIST. Players can't tell which one to play."
          : "An interstitial needs X-ASSET-URI or X-ASSET-LIST. Without one, there is nothing to play.", line, APPENDIX);
    }
    for (String name : List.of("X-ASSET-URI", "X-ASSET-LIST")) {
      String value = r.get(name);
      if (value != null && !r.isQuoted(name)) {
        invalid(name + " must be a quoted-string.", line);
      } else if (value != null && !hasUnknownVariable(value) && Uris.resolve(base, value) == null) {
        invalid(name + " is not a valid URI.", line);
      } else if (name.equals("X-ASSET-URI") && isRelative(value)) {
        invalid("X-ASSET-URI must be an absolute URI. Only X-ASSET-LIST may be relative.", line);
      }
    }
    checkNumber(r, "X-RESUME-OFFSET", SIGNED_FLOAT, "a number of seconds");
    checkNumber(r, "X-PLAYOUT-LIMIT", DECIMAL_FLOAT, "a non-negative number of seconds");
    checkNumber(r, "X-SKIP-CONTROL-OFFSET", DECIMAL_INTEGER, "a whole number of seconds");
    checkNumber(r, "X-SKIP-CONTROL-DURATION", DECIMAL_INTEGER, "a whole number of seconds");
    String label = r.get("X-SKIP-CONTROL-LABEL-ID");
    if (label != null && (!r.isQuoted("X-SKIP-CONTROL-LABEL-ID") || !isLabel(label))) {
      invalid("X-SKIP-CONTROL-LABEL-ID must be a quoted-string of letters, '-' and '_'.", line);
    }
    checkItems(r, "X-SNAP", Set.of("OUT", "IN"), "INTERSTITIAL_INVALID_ATTRIBUTE", APPENDIX);
    checkItems(r, "X-RESTRICT", Set.of("SKIP", "JUMP"), "INTERSTITIAL_INVALID_ATTRIBUTE", APPENDIX);
    checkChoice(r, "X-CONTENT-MAY-VARY", "YES", "NO");
    checkChoice(r, "X-TIMELINE-OCCUPIES", "POINT", "RANGE");
    checkChoice(r, "X-TIMELINE-STYLE", "HIGHLIGHT", "PRIMARY");
  }

  /** One of two values, not a list. Players treat any other as if the attribute were missing. */
  private void checkChoice(DateRange r, String name, String one, String other) {
    String value = r.get(name);
    if (value != null && !r.isQuoted(name)) {
      invalid(name + " must be a quoted-string.", r.line());
    }
    if (value != null && !value.equals(one) && !value.equals(other)) {
      add(Severity.WARNING, "INTERSTITIAL_INVALID_ATTRIBUTE", name + " is '" + shorten(value) + "', which players ignore. It "
          + "can be " + one + " or " + other + ".", r.line(), APPENDIX);
    }
  }

  /** True when a variable that is reported elsewhere keeps the value from being complete. */
  private boolean hasUnknownVariable(String value) {
    return java.util.stream.Stream.of(p.undefinedVariables(), p.unavailableVariables())
        .flatMap(m -> m.keySet().stream()).anyMatch(name -> value.contains("{$" + name + "}"));
  }

  /** True for the text of a skip button's label: a key that the app translates. */
  public static boolean isLabel(String value) {
    return LABEL_ID.matcher(value).matches();
  }

  /** True for a relative URI. One that starts with a variable may well be absolute. */
  private static boolean isRelative(String uri) {
    if (uri == null || uri.startsWith("{$")) {
      return false;
    }
    URI u = Uris.resolve(null, uri);
    return u != null && !u.isAbsolute();
  }

  private void checkNumber(DateRange r, String name, Pattern form, String what) {
    String value = r.get(name);
    if (value != null && (r.isQuoted(name) || !form.matcher(value).matches())) {
      invalid(name + " must be " + what + (r.isQuoted(name) ? ", without quotes." : "."), r.line());
    }
  }

  private void invalid(String message, int line) {
    add(Severity.ERROR, "INTERSTITIAL_INVALID_ATTRIBUTE", message, line, APPENDIX);
  }

  /**
   * What a recording does with its interstitials. A live playlist shows only a part of the stream, and so does
   * one that is left over from a live stream.
   */
  private void checkSchedule(List<DateRange> interstitials) {
    if (p.isLive() || p.mediaSequence() > 0) {
      return;
    }
    List<DateRange> scheduled = interstitials.stream()
        .filter(r -> !r.list("CUE").contains("PRE") && !r.list("CUE").contains("POST")).toList();
    double[] covered = covered();
    if (covered != null) {
      for (DateRange r : scheduled) {
        OffsetDateTime start = PlaylistValidator.parseDateTime(r.get("START-DATE"));
        if (start == null) {
          continue;
        }
        double before = covered[0] - epoch(start);
        double after = epoch(start) - covered[1];
        if (Math.max(before, after) > 1) {
          add(Severity.WARNING, "INTERSTITIAL_OUTSIDE_PLAYLIST", String.format("The interstitial is scheduled %.1fs %s of "
              + "the content, according to EXT-X-PROGRAM-DATE-TIME, so it is never played there. Use CUE=\"%s\" to play it "
              + "%s the content.", Math.max(before, after), before > after ? "before the start" : "after the end",
              before > after ? "PRE" : "POST", before > after ? "before" : "after"), r.line(), APPENDIX);
        }
      }
    }
    long replacing = scheduled.stream().filter(r -> !r.has("X-RESUME-OFFSET")).count();
    if (replacing > 0) { // without a line, so that variants that all say the same give one finding
      add(Severity.INFO, "INTERSTITIAL_REPLACES_CONTENT", replacing + " interstitial(s) have no X-RESUME-OFFSET, so "
          + "viewers miss as much of the content as the interstitial is long. To insert it without skipping anything, "
          + "add X-RESUME-OFFSET=0.", null, APPENDIX);
    }
  }

  /** The earliest and the latest time of the segments in seconds since 1970, or null without a date. */
  private double[] covered() {
    double[] range = null;
    double clock = Double.NaN;
    double before = 0;
    for (MediaSegment s : p.segments()) {
      OffsetDateTime date = PlaylistValidator.parseDateTime(s.programDateTime());
      if (date != null) {
        clock = epoch(date);
        double start = range == null ? clock - before : clock;
        range = range == null ? new double[] {start, clock} : new double[] {Math.min(range[0], start), range[1]};
      }
      double duration = s.duration() == null ? 0 : s.duration();
      before += duration;
      clock += duration;
      if (range != null) {
        range[1] = Math.max(range[1], clock);
      }
    }
    return range;
  }

  // ---------------------------------------------------------------- across variants

  /** RFC 8216bis §6.2.4: every playlist that has date ranges must have the same ones. */
  public static List<Finding> variants(List<Playlist> variants, String masterSource) {
    Map<Playlist, Map<String, DateRange>> all = new LinkedHashMap<>();
    for (Playlist v : variants) {
      Map<String, DateRange> byId = new LinkedHashMap<>();
      DateRange.of(v).stream().filter(r -> r.id() != null).forEach(r -> byId.put(r.id(), r));
      if (!byId.isEmpty()) {
        all.put(v, byId);
      }
    }
    if (all.size() < 2) {
      return List.of();
    }
    Map<String, DateRange> first = all.values().iterator().next();
    boolean live = all.keySet().stream().anyMatch(Playlist::isLive);
    for (Map<String, DateRange> other : all.values()) {
      String problem = difference(first, other, live);
      if (problem != null) {
        return List.of(new Finding(Severity.WARNING, "VARIANT_DATERANGES_DIFFER", "Variant playlists have different date "
            + "ranges: " + problem + " A player that switches variants may miss an ad or play it twice.", masterSource,
            null, "RFC 8216bis §6.2.4"));
      }
    }
    return List.of();
  }

  /** In a live stream, one playlist may already be newer than the other, so only contradictions count. */
  private static String difference(Map<String, DateRange> a, Map<String, DateRange> b, boolean live) {
    if (!live && !a.keySet().equals(b.keySet())) {
      String id = java.util.stream.Stream.concat(a.keySet().stream().filter(i -> !b.containsKey(i)),
          b.keySet().stream().filter(i -> !a.containsKey(i))).findFirst().orElseThrow();
      return "\"" + shorten(id) + "\" is not in every one of them.";
    }
    for (DateRange x : a.values()) {
      DateRange y = b.get(x.id());
      if (y == null) {
        continue;
      }
      for (Map.Entry<String, AttributeList.Value> e : x.attributes().entrySet()) {
        String other = y.get(e.getKey());
        if (other == null ? !live : !other.equals(e.getValue().raw())) {
          return shorten(e.getKey()) + " of \"" + shorten(x.id()) + "\" is not the same in all of them.";
        }
      }
      if (!live && y.attributes().size() > x.attributes().size()) {
        return "\"" + shorten(x.id()) + "\" has more attributes in some of them.";
      }
    }
    Map<String, List<String>> order = simultaneous(a, b);
    Map<String, List<String>> other = simultaneous(b, a);
    for (Map.Entry<String, List<String>> e : order.entrySet()) {
      if (!e.getValue().equals(other.get(e.getKey()))) {
        return "Those that start at the same time, such as \"" + shorten(e.getValue().get(0)) + "\", are not in the same "
            + "order.";
      }
    }
    return null;
  }

  /** The interstitials that both have, by start date. They are played in the order of their tags. */
  private static Map<String, List<String>> simultaneous(Map<String, DateRange> a, Map<String, DateRange> b) {
    Map<String, List<String>> out = new LinkedHashMap<>();
    for (DateRange r : a.values()) {
      if (r.isInterstitial() && r.has("START-DATE") && b.containsKey(r.id())) {
        out.computeIfAbsent(r.get("START-DATE"), k -> new ArrayList<>()).add(r.id());
      }
    }
    return out;
  }

  // ---------------------------------------------------------------- helpers

  /** Seconds since 1970. */
  private static double epoch(OffsetDateTime t) {
    return t.toEpochSecond() + t.getNano() / 1e9;
  }

  /** A non-negative number, or null when it's missing, malformed or too large to calculate with. */
  public static Double seconds(String value) {
    if (value == null || !DECIMAL_FLOAT.matcher(value).matches()) {
      return null;
    }
    double d = Double.parseDouble(value);
    return Double.isInfinite(d) ? null : d;
  }

  /** The seconds from START-DATE to END-DATE, or null when one of them is missing. */
  public static Double startToEnd(DateRange r) {
    OffsetDateTime start = PlaylistValidator.parseDateTime(r.get("START-DATE"));
    OffsetDateTime end = PlaylistValidator.parseDateTime(r.get("END-DATE"));
    return start == null || end == null ? null : epoch(end) - epoch(start);
  }

  private static String shorten(String s) {
    if (s == null || s.length() <= MAX_QUOTED) {
      return s;
    }
    String hidden = Secrets.redact(s); // before the cut: without its end, a credential isn't recognized
    if (hidden.length() <= MAX_QUOTED) {
      return hidden;
    }
    return hidden.substring(0, Character.isHighSurrogate(hidden.charAt(MAX_QUOTED - 1)) ? MAX_QUOTED - 1 : MAX_QUOTED) + "…";
  }

  private void add(Severity severity, String code, String message, Integer line, String reference) {
    out.add(new Finding(severity, code, message, source, line, reference));
  }
}
