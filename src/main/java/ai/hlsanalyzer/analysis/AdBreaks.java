package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.validate.DateRangeRules;
import ai.hlsanalyzer.validate.PlaylistValidator;
import java.net.URI;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Finds the ad breaks that are part of a media playlist, by the first of these signs that it has: cue tags, date ranges, folders. */
final class AdBreaks {

  static final String CUES = "EXT-X-CUE-OUT";
  static final String SCTE = "SCTE35-OUT";
  static final String FOLDER = "files from another folder";
  /** A longer part from another folder is another program, and when a longer break has no end, the tag that ends it is missing. */
  private static final double MAX_PART = 600;
  /** What an EXT-X-CUE-OUT says about its length: "30", "DURATION=30.0" or nothing. */
  private static final Pattern SECONDS = Pattern.compile("(?i)(?:^|DURATION=)\"?(\\d{1,6}(?:\\.\\d+)?)\"?(?=,|$)");
  /** How far a break is in an EXT-X-CUE-OUT-CONT: "10/30" or "ElapsedTime=10.0,Duration=30.0". */
  private static final Pattern ELAPSED = Pattern.compile("(?i)(?:^|ELAPSEDTIME=)\"?(\\d{1,6}(?:\\.\\d+)?)\"?(?=[/,]|$)");
  private static final Pattern WHOLE = Pattern.compile("(?i)(?:^[\\d.]+/|DURATION=)\"?(\\d{1,6}(?:\\.\\d+)?)\"?(?=,|$)");

  /** @param start seconds from the beginning of the playlist */
  record Range(double start, double end, String foundBy) {}

  private AdBreaks() {}

  static List<Range> of(Playlist p) {
    List<Range> found = cues(p);
    if (found.isEmpty()) {
      found = dateRanges(p);
    }
    return found.isEmpty() ? folders(p) : found;
  }

  /** The tags that most packagers write for SCTE-35 markers. They aren't in the specification. */
  private static List<Range> cues(Playlist p) {
    List<Range> found = new ArrayList<>();
    List<Tag> tags = p.tags();
    int next = 0;
    double t = 0;
    Double start = null;
    Double planned = null;
    boolean first = true;
    for (MediaSegment s : p.segments()) {
      for (; next < tags.size() && tags.get(next).line() < s.line(); next++) {
        Tag tag = tags.get(next);
        if (tag.name().equals("EXT-X-CUE-OUT")) {
          open(start, planned, t, found);
          start = t;
          planned = length(SECONDS, tag.value());
        } else if (tag.name().equals("EXT-X-CUE-OUT-CONT") && first) {
          // The beginning of the break is no longer in this playlist.
          Double elapsed = number(ELAPSED, tag.value());
          start = elapsed != null ? Double.valueOf(t - elapsed) : t <= MAX_PART ? Double.valueOf(0) : Double.valueOf(t);
          planned = elapsed == null ? null : length(WHOLE, tag.value());
        } else if (tag.name().equals("EXT-X-CUE-IN")) {
          if (start != null || first && t <= MAX_PART) {
            add(start == null ? 0 : start, t, CUES, found);
          }
          start = null;
        } else {
          continue;
        }
        first = false;
      }
      t += seconds(s);
    }
    open(start, planned, t, found);
    return found;
  }

  /** A break without a tag at its end. It is as long as planned, or goes on until {@code t}. */
  private static void open(Double start, Double planned, double t, List<Range> found) {
    if (start != null && (planned != null || t - start <= MAX_PART)) {
      add(start, planned == null ? t : Math.min(t, start + planned), CUES, found);
    }
  }

  private static Double number(Pattern pattern, String value) {
    Matcher m = pattern.matcher(value == null ? "" : value.strip());
    return m.find() ? Double.valueOf(m.group(1)) : null;
  }

  /** Packagers write 0 when they don't know it. */
  private static Double length(Pattern pattern, String value) {
    Double seconds = number(pattern, value);
    return seconds == null || seconds == 0 ? null : seconds;
  }

  private static List<Range> dateRanges(Playlist p) {
    List<Range> found = new ArrayList<>();
    double total = p.segments().stream().mapToDouble(AdBreaks::seconds).sum();
    Clock clock = new Clock(p);
    for (DateRange r : DateRange.of(p)) {
      Double length = r.isInterstitial() || !r.has(SCTE) ? null : length(r);
      Double start = length == null || length <= 0 ? null : clock.position(r.get("START-DATE"));
      if (start != null && start < total && start + length > 0) {
        add(start, Math.min(total, start + length), SCTE, found);
      }
    }
    // Often one date range is for the break, and others are for the ads in it.
    found.sort(Comparator.comparingDouble(Range::start));
    List<Range> apart = new ArrayList<>();
    for (Range r : found) {
      Range last = apart.isEmpty() ? null : apart.get(apart.size() - 1);
      if (last != null && r.start() <= last.end() + 0.1) {
        apart.set(apart.size() - 1, new Range(last.start(), Math.max(last.end(), r.end()), SCTE));
      } else {
        apart.add(r);
      }
    }
    return apart;
  }

  private static Double length(DateRange r) {
    Double seconds = DateRangeRules.seconds(r.get("DURATION"));
    seconds = seconds == null ? DateRangeRules.startToEnd(r) : seconds;
    return seconds == null ? DateRangeRules.seconds(r.get("PLANNED-DURATION")) : seconds;
  }

  /** Ads that were put into the playlist without a word about it usually come from another place, between two discontinuities. */
  private static List<Range> folders(Playlist p) {
    record Part(String folder, double start, double end) {}
    List<Part> parts = new ArrayList<>();
    double t = 0;
    double start = 0;
    String folder = null;
    for (MediaSegment s : p.segments()) {
      if (folder == null || s.discontinuity()) {
        if (folder != null) {
          parts.add(new Part(folder, start, t));
        }
        folder = folder(s.resolvedUri());
        start = t;
      }
      t += seconds(s);
    }
    if (folder != null) {
      parts.add(new Part(folder, start, t));
    }
    Map<String, Double> lengths = new HashMap<>();
    parts.forEach(x -> lengths.merge(x.folder(), x.end() - x.start(), Double::sum));
    String program = lengths.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    List<Range> found = new ArrayList<>();
    if (program == null || lengths.get(program) < t / 2) {
      return found; // which one is the program?
    }
    for (Part x : parts) {
      if (!x.folder().equals(program)) {
        Range last = found.isEmpty() ? null : found.get(found.size() - 1);
        if (last != null && last.end() == x.start()) {
          found.set(found.size() - 1, new Range(last.start(), x.end(), FOLDER));
        } else {
          add(x.start(), x.end(), FOLDER, found);
        }
      }
    }
    found.removeIf(r -> r.end() - r.start() > MAX_PART);
    return found;
  }

  /** Numbers in it don't count: many streams begin a new folder every hour. */
  private static String folder(URI uri) {
    String text = uri == null ? "" : uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath();
    return text.substring(0, text.lastIndexOf('/') + 1).replaceAll("\\d+", "#");
  }

  private static void add(double start, double end, String foundBy, List<Range> found) {
    double from = Math.max(0, start);
    if (end - from >= 1) {
      found.add(new Range(from, end, foundBy));
    }
  }

  static double seconds(MediaSegment s) {
    return s.duration() == null || !Double.isFinite(s.duration()) || s.duration() < 0 ? 0 : s.duration();
  }

  /** The segments of a stretch: those that are in it for more than half of their time. */
  static List<MediaSegment> segments(Playlist p, double from, double to) {
    List<MediaSegment> in = new ArrayList<>();
    double t = 0;
    for (MediaSegment s : p.segments()) {
      double middle = t + seconds(s) / 2;
      if (middle >= from && middle < to) {
        in.add(s);
      }
      t += seconds(s);
    }
    return in;
  }

  // ---------------------------------------------------------------- dates

  /** Where a moment is in the playlist, in seconds from its beginning. Outside of the playlist, it counts on. Null without dates. */
  static Double position(Playlist p, String date) {
    return new Clock(p).position(date);
  }

  /** The time on the clock at a place in the playlist, or null without dates. */
  static Instant date(Playlist p, double position) {
    return new Clock(p).date(position);
  }

  /** The dates of a playlist, ready for many questions. */
  private static final class Clock {

    /** Where the segments with a date begin, in seconds from the beginning of the playlist. */
    private final double[] places;
    /** From those places to the time on the clock. */
    private final double[] offsets;
    /** The earliest date from each of them to the end, because dates can also jump back. */
    private final double[] earliest;
    /** Which of them has the first date, the second and so on. */
    private final int[] order;
    private final double[] sorted;
    private final double total;

    Clock(Playlist p) {
      double[] at = new double[p.segments().size()];
      double[] dates = new double[at.length];
      int n = 0;
      double t = 0;
      for (MediaSegment s : p.segments()) {
        OffsetDateTime own = PlaylistValidator.parseDateTime(s.programDateTime());
        if (own != null) {
          at[n] = t;
          dates[n++] = epoch(own);
        }
        t += seconds(s);
      }
      places = Arrays.copyOf(at, n);
      earliest = Arrays.copyOf(dates, n);
      offsets = new double[n];
      for (int i = n - 1; i >= 0; i--) {
        offsets[i] = dates[i] - at[i];
        earliest[i] = i == n - 1 ? dates[i] : Math.min(dates[i], earliest[i + 1]);
      }
      order = IntStream.range(0, n).boxed().sorted(Comparator.comparingDouble(i -> dates[i])).mapToInt(Integer::intValue).toArray();
      sorted = Arrays.stream(order).mapToDouble(i -> dates[i]).toArray();
      total = t;
    }

    Double position(String date) {
      OffsetDateTime when = PlaylistValidator.parseDateTime(date);
      if (when == null || offsets.length == 0) {
        return null;
      }
      // Ads often keep the dates of the day when somebody made them. The moment is in the part that was on air then, if there is one.
      int part = order[last(sorted, epoch(when))];
      double place = epoch(when) - offsets[part];
      double end = part == places.length - 1 ? total : places[part + 1];
      return place >= places[part] - 0.001 && place <= end + 0.001 ? place : epoch(when) - offsets[last(earliest, epoch(when))];
    }

    Instant date(double position) {
      return offsets.length == 0 ? null : Instant.ofEpochMilli(Math.round((offsets[last(places, position)] + position) * 1000));
    }

    /** The last one that isn't later than {@code limit}, or the first one when all are. */
    private static int last(double[] ascending, double limit) {
      int from = 0;
      int to = ascending.length;
      while (to - from > 1) {
        int middle = (from + to) >>> 1;
        if (ascending[middle] <= limit + 0.001) {
          from = middle;
        } else {
          to = middle;
        }
      }
      return from;
    }

    private static double epoch(OffsetDateTime t) {
      return t.toEpochSecond() + t.getNano() / 1e9;
    }
  }
}
