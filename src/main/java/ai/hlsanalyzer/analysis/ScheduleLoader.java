package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.NotRecordedException;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.AttributeList.Value;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.validate.DateRangeRules;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.PlaylistValidator;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Loads Date Range Schedules: JSON files with many date ranges, such as all ad breaks of an evening, that one EXT-X-DATERANGE
 * points to. They can point to more schedules. See the draft of June 2026, Appendix H.
 */
final class ScheduleLoader {

  /** Servers should not nest them deeper. */
  private static final int MAX_DEPTH = 3;
  /** Date ranges to check in one file. */
  static final int MAX_RANGES = 200;
  private static final long MAX_BYTES = 1024 * 1024;
  /** Of the messages about one file, which otherwise all say the same. */
  private static final int MAX_FINDINGS = 10;
  /** Dates usually have milliseconds. */
  private static final double ROUNDING = 0.1;
  /** 30 years. A date after the year 9999 has another format. */
  private static final double MAX_OFFSET = 1e9;
  private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  /** A date range from a schedule. */
  record Scheduled(DateRange range, URI file) {}

  /**
   * The schedule that a file belongs to.
   *
   * @param start in seconds since 1970, or null when it isn't known
   * @param end   the same, or null when it is open
   */
  private record Parent(Double start, Double end, List<String> cue, int depth) {}

  private final Fetcher fetcher;
  private final Consumer<String> progress;
  private int left;
  private final List<Finding> findings = new ArrayList<>();
  private final Set<URI> loaded = new HashSet<>();
  /** The IDs in each playlist, with those from its schedules. */
  private final Map<Playlist, Set<String>> ids = new IdentityHashMap<>();

  /** @param max how many files to load */
  ScheduleLoader(Fetcher fetcher, Consumer<String> progress, int max) {
    this.fetcher = fetcher;
    this.progress = progress;
    this.left = max;
  }

  List<Finding> findings() {
    return findings;
  }

  /** The interstitials that a schedule adds. Empty when an earlier playlist had the same one. */
  List<Scheduled> load(DateRange r, Playlist p) {
    ids.computeIfAbsent(p, k -> DateRange.of(k).stream().map(DateRange::id).filter(id -> id != null).collect(Collectors.toCollection(HashSet::new)));
    List<Scheduled> out = new ArrayList<>();
    load(r, p, p.uri(), p.uri() == null ? "(input)" : p.uri().toString(), r.line(), 1, null, out);
    return out;
  }

  private void load(DateRange r, Playlist p, URI base, String source, Integer line, int depth, Double latest, List<Scheduled> out) {
    URI uri = r.get("X-URI") == null ? null : Uris.resolve(base, r.get("X-URI"));
    if (uri == null || !uri.isAbsolute() || !loaded.add(uri)) {
      return; // reported by DateRangeRules, or loaded for another playlist
    }
    if (depth > MAX_DEPTH) {
      add(Severity.WARNING, "SCHEDULE_NESTED_TOO_DEEP", "This is the " + depth + "th schedule inside of another. There should be no more than "
          + MAX_DEPTH + ", and this one was not loaded.", source, line);
      return;
    }
    if (left <= 0) {
      return;
    }
    left--;
    progress.accept("date range schedule " + uri);
    String problem;
    try {
      Response answer = fetcher.get(uri, null, MAX_BYTES);
      if (answer.ok()) {
        read(answer, r, p, depth, latest, out);
        return;
      }
      problem = "HTTP " + answer.status();
    } catch (NotRecordedException e) {
      return;
    } catch (FetchException e) {
      problem = e.getMessage();
    }
    add(Severity.ERROR, "SCHEDULE_UNREACHABLE", "Could not fetch the Date Range Schedule " + uri + ": " + problem + ". Nothing that it schedules "
        + "is played.", source, line);
  }

  private void read(Response answer, DateRange schedule, Playlist p, int depth, Double latest, List<Scheduled> out) {
    URI file = answer.finalUri();
    String source = file.toString();
    if (answer.truncated()) {
      add(Severity.INFO, "SCHEDULE_LONG", "The schedule is larger than 1 MB, so it was not checked.", source, null);
      return;
    }
    JsonNode root;
    try {
      root = JSON.readTree(answer.body());
    } catch (IOException e) {
      root = null; // the text of the answer stays out of the report: it may come from some other service
    }
    JsonNode ranges = root == null ? null : root.get("DATERANGES");
    if (ranges == null || !ranges.isArray()) {
      add(Severity.ERROR, "SCHEDULE_INVALID", root == null || !root.isObject() ? "The schedule is not a JSON object."
          : "The schedule has no \"DATERANGES\" array. Names in JSON are case-sensitive.", source, null);
      return;
    }
    if (ranges.size() > MAX_RANGES) {
      add(Severity.INFO, "SCHEDULE_LONG", "The schedule has " + ranges.size() + " date ranges. Only the first " + MAX_RANGES + " were checked.",
          source, null);
    }
    Double start = epoch(schedule.get("START-DATE"));
    Double end = epoch(schedule.get("END-DATE"));
    Double duration = DateRangeRules.seconds(schedule.get("DURATION"));
    end = end == null && start != null && duration != null ? (Double) (start + duration) : end;
    end = end == null || latest != null && latest < end ? latest : end; // a schedule inside of another ends with it
    Parent parent = new Parent(start, end, schedule.list("CUE"), depth);
    List<Finding> found = new ArrayList<>();
    List<DateRange> all = new ArrayList<>();
    for (int i = 0; i < Math.min(MAX_RANGES, ranges.size()); i++) {
      DateRange r = range(ranges.get(i), i, parent, source, found);
      if (r != null) {
        found.addAll(DateRangeRules.scheduled(r, p, file));
        fits(r, parent, ids.get(p), source, found);
        all.add(r);
      }
    }
    findings.addAll(found.subList(0, Math.min(MAX_FINDINGS, found.size())));
    if (found.size() > MAX_FINDINGS) {
      add(Severity.INFO, "SCHEDULE_LONG", (found.size() - MAX_FINDINGS) + " more problems in this schedule are not listed.", source, null);
    }
    for (DateRange r : all) {
      if (r.isInterstitial()) {
        out.add(new Scheduled(r, file));
      } else if (r.isSchedule()) {
        load(r, p, file, source, null, depth + 1, end, out);
      }
    }
  }

  /** The object as the date range it means, or null when it can't be one. */
  private static DateRange range(JsonNode object, int index, Parent parent, String source, List<Finding> found) {
    String which = "Date range " + (index + 1) + " of the schedule ";
    if (!object.isObject()) {
      found.add(finding(Severity.ERROR, "SCHEDULE_INVALID", which + "is not a JSON object.", source, null));
      return null;
    }
    Map<String, Value> values = new LinkedHashMap<>();
    object.fields().forEachRemaining(e -> {
      JsonNode v = e.getValue();
      if (v.isTextual() || v.isNumber()) { // the values of other attributes can be anything
        values.put(e.getKey(), new Value(v.isTextual() ? v.asText() : plain(v.decimalValue()), v.isTextual()));
      }
    });
    List<String> problems = new ArrayList<>();
    if (!values.containsKey("CLASS")) {
      problems.add("has no \"CLASS\"");
    }
    JsonNode offset = object.get("X-SCHEDULE-OFFSET");
    if (offset == null == !object.has("START-DATE")) {
      problems.add(offset == null ? "has neither \"START-DATE\" nor \"X-SCHEDULE-OFFSET\"" : "has \"START-DATE\" and \"X-SCHEDULE-OFFSET\", which must "
          + "not be together");
    } else if (offset != null && (!offset.isNumber() || offset.decimalValue().signum() < 0)) {
      problems.add("has an \"X-SCHEDULE-OFFSET\" that isn't a number of seconds from 0");
    } else if (offset != null && parent.start() != null) {
      values.put("START-DATE", new Value(date(parent.start() + Math.min(MAX_OFFSET, offset.asDouble())), true));
    }
    if (!problems.isEmpty()) {
      found.add(finding(Severity.ERROR, "SCHEDULE_INVALID", which + String.join(", and ", problems) + ".", source, null));
    }
    if (!values.containsKey("START-DATE")) {
      return null; // reported, or its schedule has no date
    }
    values.remove("X-SCHEDULE-OFFSET");
    String id = values.containsKey("ID") ? values.get("ID").raw() : null;
    return new DateRange(id, values, 0, new HashMap<>(), new HashMap<>());
  }

  private static void fits(DateRange r, Parent parent, Set<String> ids, String source, List<Finding> found) {
    String name = r.id() == null ? "A date range" : "Date range \"" + shorten(r.id()) + "\"";
    if (r.id() != null && !ids.add(r.id())) {
      found.add(finding(Severity.ERROR, "SCHEDULE_DUPLICATE_ID", name + " has the ID of another one in the playlist or in a schedule. Each needs its own.",
          source, null));
    }
    List<String> cue = r.list("CUE");
    boolean pre = parent.cue().contains("PRE");
    boolean post = parent.cue().contains("POST");
    if (cue.contains("PRE") && !pre) {
      found.add(finding(Severity.ERROR, "SCHEDULE_CUE_MISMATCH", name + " has CUE=PRE, but the schedule itself doesn't, so players load it when the time "
          + "before the content is over.", source, null));
    } else if (post && !cue.contains("POST")) {
      found.add(finding(Severity.ERROR, "SCHEDULE_CUE_MISMATCH", name + " doesn't have CUE=POST, although its schedule does. Players load this schedule only "
          + "after the content.", source, null));
    }
    Double start = epoch(r.get("START-DATE"));
    if (start == null || parent.start() == null || cue.contains("PRE") || cue.contains("POST")) {
      return; // those don't play at their date
    }
    boolean early = start < parent.start() - ROUNDING;
    if (early || parent.end() != null && start > parent.end() + ROUNDING) {
      found.add(finding(Severity.WARNING, "SCHEDULE_OUTSIDE", name + " starts " + (early ? "before its schedule starts" : "after its schedule ends")
          + ", so players ignore it.", source, null));
    }
  }

  private static Double epoch(String date) {
    OffsetDateTime t = PlaylistValidator.parseDateTime(date);
    return t == null ? null : t.toEpochSecond() + t.getNano() / 1e9;
  }

  private static String date(double epoch) {
    return OffsetDateTime.parse("1970-01-01T00:00:00Z").plus(Duration.ofMillis(Math.round(epoch * 1000))).toString();
  }

  /** Without an exponent, unless a hostile one would fill the memory. */
  private static String plain(BigDecimal n) {
    return Math.abs((long) n.scale()) > 100 ? n.toString() : n.toPlainString();
  }

  private static String shorten(String s) {
    return s.length() <= 80 ? s : s.substring(0, 77) + "...";
  }

  private void add(Severity severity, String code, String message, String source, Integer line) {
    findings.add(finding(severity, code, message, source, line));
  }

  private static Finding finding(Severity severity, String code, String message, String source, Integer line) {
    return new Finding(severity, code, message, source, line, DateRangeRules.SCHEDULES);
  }
}
