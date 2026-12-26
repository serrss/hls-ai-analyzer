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
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds the ad breaks that are part of a media playlist, by the first of these signs that it has: cue tags, date ranges, folders. */
final class AdBreaks {

  static final String CUES = "EXT-X-CUE-OUT";
  static final String SCTE = "SCTE35-OUT";
  static final String FOLDER = "files from another folder";
  /** A longer part from another folder is another program. */
  private static final double MAX_PART = 600;
  /** What an EXT-X-CUE-OUT says about its length: "30", "DURATION=30.0" or nothing. */
  private static final Pattern SECONDS = Pattern.compile("(?i)(?:^|DURATION=)\"?(\\d{1,6}(?:\\.\\d{1,6})?)\"?(?=,|$)");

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
    for (MediaSegment s : p.segments()) {
      for (; next < tags.size() && tags.get(next).line() < s.line(); next++) {
        Tag tag = tags.get(next);
        if (tag.name().equals("EXT-X-CUE-OUT") || tag.name().equals("EXT-X-CUE-OUT-CONT") && t == 0 && start == null) {
          if (start != null) {
            add(start, planned == null ? t : Math.min(t, start + planned), CUES, found);
          }
          start = t;
          planned = tag.name().equals("EXT-X-CUE-OUT") ? length(tag.value()) : null;
        } else if (tag.name().equals("EXT-X-CUE-IN") && start != null) {
          add(start, t, CUES, found);
          start = null;
        }
      }
      t += seconds(s);
    }
    if (start != null) {
      add(start, planned == null ? t : Math.min(t, start + planned), CUES, found);
    }
    return found;
  }

  private static Double length(String value) {
    Matcher m = SECONDS.matcher(value == null ? "" : value.strip());
    return m.find() && Double.parseDouble(m.group(1)) > 0 ? Double.valueOf(m.group(1)) : null;
  }

  private static List<Range> dateRanges(Playlist p) {
    List<Range> found = new ArrayList<>();
    double total = p.segments().stream().mapToDouble(AdBreaks::seconds).sum();
    for (DateRange r : DateRange.of(p)) {
      Double length = r.isInterstitial() || !r.has(SCTE) ? null : length(r);
      Double start = length == null || length <= 0 ? null : position(p, r.get("START-DATE"));
      if (start != null && start < total && start + length > 0) {
        add(Math.max(0, start), Math.min(total, start + length), SCTE, found);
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
    if (end - start >= 1) {
      found.add(new Range(start, end, foundBy));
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
    OffsetDateTime when = PlaylistValidator.parseDateTime(date);
    if (when == null) {
      return null;
    }
    double wanted = epoch(when);
    double t = 0;
    Double offset = null; // from the time in the playlist to that on the clock
    for (MediaSegment s : p.segments()) {
      OffsetDateTime own = PlaylistValidator.parseDateTime(s.programDateTime());
      if (own != null && (offset == null || epoch(own) <= wanted + 0.001)) {
        offset = epoch(own) - t;
      }
      t += seconds(s);
    }
    return offset == null ? null : wanted - offset;
  }

  /** The time on the clock at a place in the playlist, or null without dates. */
  static Instant date(Playlist p, double position) {
    double t = 0;
    Double offset = null;
    for (MediaSegment s : p.segments()) {
      OffsetDateTime own = PlaylistValidator.parseDateTime(s.programDateTime());
      if (own != null && (offset == null || t <= position + 0.001)) {
        offset = epoch(own) - t;
      }
      t += seconds(s);
    }
    return offset == null ? null : Instant.ofEpochMilli(Math.round((offset + position) * 1000));
  }

  private static double epoch(OffsetDateTime t) {
    return t.toEpochSecond() + t.getNano() / 1e9;
  }
}
