package ai.hlsanalyzer.watch;

import ai.hlsanalyzer.playlist.ByteRange;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.PlaylistValidator;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Follows one live playlist from load to load. It knows nothing about where the loads come from: {@link LiveWatcher} makes
 * them or takes them from a recording, and the website makes them in the browser.
 */
public final class LiveTrack {

  private static final double STALL_FACTOR = 3.0;
  /** In seconds. Nobody has longer segments, and a mistake in this tag must not stop the watching. */
  private static final long MAX_TARGET = 3600;
  /** So many segments missing in a row are looked for. */
  private static final int MAX_REMOVED = 50;

  /** The next segment, or the next part of it, that a blocking reload waits for. */
  record Next(long sequence, Integer part) {

    static Next after(Playlist p) {
      return new Next(lastSequence(p) + 1, p.parts().isEmpty() ? null : (int) partsInProduction(p));
    }

    URI addTo(URI uri) {
      return with(uri, "_HLS_msn=" + sequence + (part == null ? "" : "&_HLS_part=" + part));
    }

    static URI with(URI uri, String query) {
      String u = uri.toString();
      int fragment = u.indexOf('#');
      u = fragment < 0 ? u : u.substring(0, fragment);
      return URI.create(u + (u.indexOf('?') < 0 ? "?" : "&") + query);
    }

    /** Whether {@code p} has what was asked for, or something later. */
    boolean isIn(Playlist p) {
      long last = lastSequence(p);
      return last >= sequence || (part != null && last == sequence - 1 && partsInProduction(p) > part);
    }

    @Override
    public String toString() {
      return "media sequence " + sequence + (part == null ? "" : ", part " + part);
    }

    static long lastSequence(Playlist p) {
      List<MediaSegment> s = p.segments();
      return s.isEmpty() ? p.mediaSequence() + p.skippedSegments() - 1 : s.get(s.size() - 1).sequence();
    }

    private static long partsInProduction(Playlist p) {
      return p.parts().stream().filter(x -> x.parentIndex() == null).count();
    }
  }

  private final String source;
  private final List<Finding> findings = new ArrayList<>();
  private final Set<String> reported = new HashSet<>();
  private final List<Long> updateGaps = new ArrayList<>();
  private Set<String> initialFindingKeys;
  private Playlist prev;
  /** The newest segment, and the first one of the playlist that had it. */
  private Long lastKnown;
  private long windowStart;
  /** The newest segment of a playlist that ended before that: an old copy from a cache, or the numbers start again. */
  private Long restart;
  private Long firstSeq;
  private Long lastSeq;
  private long lastChange;
  private long lastNewSegment;
  private int newSegments;
  private double newSeconds;
  private long loaded;
  private boolean changed;
  private boolean ended;
  private boolean notLive;
  private boolean stallReported;
  /** Preload hints in a row that named another part than the one that came. */
  private int wrongHints;

  /** @param start when the first load was asked for, in milliseconds */
  public LiveTrack(String source, long start) {
    this.source = source;
    this.lastChange = start;
    this.lastNewSegment = start;
  }

  /**
   * Takes the next load of the playlist.
   *
   * @param now when it arrived, in milliseconds
   * @return false when there is nothing more to follow, because the stream is over or was never live
   */
  public boolean load(Playlist cur, long now) {
    changed = false;
    if (!cur.isMedia()) {
      return true;
    }
    double passed = (now - loaded) / 1000.0;
    loaded = now;
    if (prev == null) { // whatever was before that, nobody knows
      lastChange = now;
      lastNewSegment = now;
    }
    if (cur.skippedSegments() > 0) {
      delta(cur, now, passed);
      return true;
    }
    if (prev == null && cur.hasEndList()) {
      notLive = true; // VOD from the first load: nothing to watch
      prev = cur;
      return false;
    }
    // RFC 8216 §6.3.4: a first load, or a reload that changed, waits a full target duration.
    changed = prev == null || !sameContent(prev, cur);
    if (firstSeq == null) {
      firstSeq = cur.mediaSequence();
    }
    lastSeq = cur.mediaSequence();
    appeared(cur);
    if (prev != null) {
      compare(prev, cur, source, findings, reported);
      hint(cur);
      if (changed) {
        updateGaps.add(now - lastChange);
        lastChange = now;
      }
    }
    count(cur, now, passed);
    if (cur.hasEndList()) {
      ended = true;
      findings.add(new Finding(Severity.INFO, "STREAM_ENDED", "EXT-X-ENDLIST appeared while watching; the stream "
          + "ended.", source, null, "RFC 8216 §4.3.3.4"));
      prev = cur;
      return false;
    }
    stall(cur, now);
    prev = cur;
    return true;
  }

  /** A delta update leaves out segments, so only the new ones at its end can be compared. */
  private void delta(Playlist cur, long now, double passed) {
    if (lastSeq != null && cur.mediaSequence() < lastSeq) {
      once(findings, reported, "MEDIA_SEQUENCE_REGRESSED", regressed(lastSeq, cur.mediaSequence(), source));
    }
    changed = count(cur, now, passed);
    if (changed) {
      updateGaps.add(now - lastChange);
      lastChange = now;
    }
    stall(cur, now);
    lastSeq = cur.mediaSequence();
  }

  /**
   * Counts the segments that are new in this load.
   *
   * @param passed seconds since the last load
   * @return whether there are any
   */
  private boolean count(Playlist cur, long now, double passed) {
    long last = Next.lastSequence(cur);
    if (lastKnown != null && last < windowStart) {
      if (restart == null || last <= restart) {
        restart = last;
        return false;
      }
      lastKnown = restart; // an old copy comes once, so this one goes on from its new start
    }
    restart = null;
    boolean more = lastKnown != null && last > lastKnown;
    if (more) {
      published(cur, last - lastKnown, passed);
      lastNewSegment = now;
    }
    if (lastKnown == null || more) {
      lastKnown = last;
      windowStart = cur.mediaSequence();
    }
    return more;
  }

  private void published(Playlist cur, long count, double passed) {
    newSegments = (int) Math.min(Integer.MAX_VALUE, newSegments + count);
    List<Double> durations = cur.segments().stream().filter(s -> s.sequence() > lastKnown && s.duration() != null)
        .map(MediaSegment::duration).toList();
    double sum = durations.stream().mapToDouble(d -> d).sum();
    newSeconds += sum;
    if (!durations.isEmpty() && count > durations.size()) {
      // Some came and went between two loads. They were as long as the others, more or less, and fit into that time.
      newSeconds += Math.max(0, Math.min(passed - sum, sum / durations.size() * (count - durations.size())));
    }
  }

  /** Encoders correct their clock a little, and durations are rounded. In seconds. */
  private static final double DATE_TOLERANCE = 0.5;

  /** Their messages have names, positions or sums of the current window, so the same mistake reads differently in each load. */
  private static final Set<String> MOVING = Set.of("SCTE35_CHECKSUM_WRONG", "MAP_MISSING", "BYTERANGE_OVERLAP", "BYTERANGE_MISSING",
      "LL_HOLD_BACK_TOO_LONG", "START_NEAR_LIVE_EDGE", "START_OUTSIDE_PLAYLIST", "TARGETDURATION_TOO_LONG",
      "RESERVED_QUERY_PARAMETER");

  /** New validator findings that were not present at the start. */
  private void appeared(Playlist cur) {
    Set<String> keys = new HashSet<>();
    for (Finding f : PlaylistValidator.validate(cur)) {
      // Lines move with the window, and so does the number of messages that one finding is about.
      String key = f.code() + (MOVING.contains(f.code()) ? "" : "|" + f.message().replaceAll("\\((?:line \\d+|\\d+x)\\)", ""));
      keys.add(key);
      if (initialFindingKeys != null && !initialFindingKeys.contains(key) && reported.add("validator|" + f.code())) {
        findings.add(new Finding(f.severity(), f.code(), "Appeared while watching: " + f.message(), source,
            f.line(), f.reference()));
      }
    }
    if (initialFindingKeys == null) {
      initialFindingKeys = keys;
    }
  }

  /** A server may drop a part that it announced, for example when an ad ends early, so one wrong hint says nothing. */
  private static final int WRONG_HINTS = 3;

  private void hint(Playlist cur) {
    Parts before = new Parts(prev);
    Parts now = new Parts(cur);
    Optional<Parts.Outcome> outcome = before.outcome(now);
    if (outcome.isEmpty() && before.isFollowedBy(now)) {
      wrongHints = 0; // nobody knows about this one, so it's not in a row anymore
    }
    new KeyHints(prev).broken(cur, source).ifPresent(f -> once(findings, reported, f.code(), f));
    outcome.ifPresent(o -> {
      wrongHints = o.kept() ? 0 : wrongHints + 1;
      if (wrongHints == WRONG_HINTS) {
        once(findings, reported, "PRELOAD_HINT_WRONG", new Finding(Severity.ERROR, "PRELOAD_HINT_WRONG", "EXT-X-PRELOAD-HINT announced "
            + "another part than the one that came, " + WRONG_HINTS + " times in a row (" + o.hinted() + ", then " + o.published()
            + "). Players ask for the announced one and wait in vain.", source, o.line(), "RFC 8216bis §4.4.5.3"));
      }
    });
  }

  /** For how long there has been no new segment, in milliseconds, or null when that is not long enough for a stall. */
  Long stalledFor(long now) {
    return prev != null && !ended && !notLive && stalled(prev, now - lastNewSegment) ? (Long) (now - lastNewSegment) : null;
  }

  private void stall(Playlist cur, long now) {
    if (!stallReported && stalled(cur, now - lastNewSegment)) {
      stallReported = true;
      findings.add(stall(cur, now - lastNewSegment, source));
    }
  }

  /** What was found so far, in the order in which it happened. Grows with each load. */
  public List<Finding> findings() {
    return findings;
  }

  /** The last complete load, or null before the first one. */
  public Playlist last() {
    return prev;
  }

  /** Whether the last load brought something new. */
  public boolean changed() {
    return changed;
  }

  public boolean ended() {
    return ended;
  }

  public boolean notLive() {
    return notLive;
  }

  public Long firstSequence() {
    return firstSeq;
  }

  public Long lastSequence() {
    return lastSeq;
  }

  /** When a new segment was last seen, or when the watch began. */
  long lastNewSegment() {
    return lastNewSegment;
  }

  public int newSegments() {
    return newSegments;
  }

  /** How much media was published since the first load. */
  public double newSeconds() {
    return newSeconds;
  }

  /**
   * How long a player waits before it loads the playlist again, in milliseconds. RFC 8216 §6.3.4: one target duration after the
   * first load or a change, half of it when nothing changed or the playlist couldn't be loaded.
   */
  public long pause(boolean failed) {
    long target = prev != null && prev.targetDuration() != null ? Math.min(prev.targetDuration(), MAX_TARGET) : 6;
    return Math.max(1000, !failed && changed ? target * 1000 : target * 500);
  }

  /** How much it got so far. */
  public Pace.Progress progress(String name) {
    return new Pace.Progress(source, name, prev == null ? null : prev.targetDuration(), newSeconds, loaded, ended || notLive);
  }

  /** How long the playlist stayed the same on average, in seconds, or null when it never changed. */
  public Double averageUpdate() {
    return updateGaps.isEmpty() ? null : updateGaps.stream().mapToLong(Long::longValue).average().orElse(0) / 1000.0;
  }

  private static Finding regressed(long from, long to, String source) {
    return new Finding(Severity.ERROR, "MEDIA_SEQUENCE_REGRESSED", "EXT-X-MEDIA-SEQUENCE went backwards from " + from + " to "
        + to + ".", source, null, "RFC 8216 §6.2.2");
  }

  static boolean stalled(Playlist p, long ms) {
    return p.targetDuration() != null && ms > STALL_FACTOR * p.targetDuration() * 1000;
  }

  private static Finding stall(Playlist p, long ms, String source) {
    return new Finding(Severity.WARNING, "STREAM_STALLED", String.format("No new segment for %.0fs (more than %.0f x the %ds "
        + "target duration).", ms / 1000.0, STALL_FACTOR, p.targetDuration()), source, null, null);
  }

  /** Compares two snapshots; returns how many segments were appended. */
  static int compare(Playlist prev, Playlist cur, String source, List<Finding> findings, Set<String> reported) {
    long prevFirst = prev.mediaSequence();
    long curFirst = cur.mediaSequence();
    if (curFirst < prevFirst) {
      once(findings, reported, "MEDIA_SEQUENCE_REGRESSED", regressed(prevFirst, curFirst, source));
      return 0;
    }
    if (prev.targetDuration() != null && cur.targetDuration() != null
        && !prev.targetDuration().equals(cur.targetDuration())) {
      once(findings, reported, "TARGETDURATION_CHANGED", new Finding(Severity.ERROR, "TARGETDURATION_CHANGED",
          "EXT-X-TARGETDURATION changed from " + prev.targetDuration() + " to " + cur.targetDuration()
              + " in a live playlist.", source, null, "RFC 8216 §6.2.2"));
    }

    Map<Long, MediaSegment> before = new HashMap<>();
    prev.segments().forEach(s -> before.put(s.sequence(), s));
    long prevLast = prev.segments().isEmpty() ? prevFirst - 1 : prev.segments().get(prev.segments().size() - 1).sequence();
    long curLast = cur.segments().isEmpty() ? curFirst - 1 : cur.segments().get(cur.segments().size() - 1).sequence();

    for (MediaSegment s : cur.segments()) {
      MediaSegment old = before.get(s.sequence());
      if (old == null) {
        continue;
      }
      boolean uriChanged = !Addresses.same(old.uri(), s.uri());
      boolean durationChanged = old.duration() != null && s.duration() != null
          && Math.abs(old.duration() - s.duration()) > 0.0005;
      boolean rangeChanged = !uriChanged && otherRange(old.byteRange(), s.byteRange());
      if (uriChanged || rangeChanged || durationChanged) {
        once(findings, reported, "SEGMENT_CHANGED", new Finding(Severity.ERROR, "SEGMENT_CHANGED", "Segment with media "
            + "sequence " + s.sequence() + " changed between reloads (" + (uriChanged ? old.uri() + " -> " + s.uri()
            : rangeChanged ? "another byte range of " + s.uri()
            : old.duration() + "s -> " + s.duration() + "s") + "); published segments must not change.", source,
            s.line(), "RFC 8216 §6.2.2"));
      }
    }
    dates(prev, cur, source, findings, reported);
    dateRanges(prev, cur, source, findings, reported);
    if (findings.stream().noneMatch(f -> f.code().equals("SEGMENT_CHANGED"))) { // it would be the same mistake
      new Parts(prev).changed(new Parts(cur), source).ifPresent(f -> once(findings, reported, f.code(), f));
    }
    // Segments may only disappear from the start. Sequence numbers are positional, so when one is gone from the middle,
    // all later ones have moved forward.
    MediaSegment gone = startsAsBefore(cur, before) && gone(prev, cur, uri -> uri) == null ? null
        : gone(prev, cur, Addresses::unsigned); // slower, and rarely needed
    if (gone != null) {
      once(findings, reported, "SEGMENT_REMOVED_OUT_OF_ORDER", new Finding(Severity.ERROR, "SEGMENT_REMOVED_OUT_OF_ORDER",
          "Segment " + gone.uri() + " (media sequence " + gone.sequence() + ") disappeared from the middle of the playlist; "
          + "segments may only be removed from the start.", source, null, "RFC 8216 §6.2.2"));
    }
    if (curLast < prevLast && !cur.hasEndList()) {
      once(findings, reported, "SEGMENTS_REMOVED_FROM_END", new Finding(Severity.ERROR, "SEGMENTS_REMOVED_FROM_END",
          "The playlist got shorter at the end (last sequence " + prevLast + " -> " + curLast + ").", source, null,
          "RFC 8216 §6.2.2"));
    }

    // EXT-X-DISCONTINUITY-SEQUENCE must grow by the number of discontinuities removed (§4.3.3.3, §6.2.2).
    if (curFirst <= prevLast + 1) {
      long removedDiscontinuities = prev.segments().stream()
          .filter(s -> s.sequence() < curFirst && s.discontinuity()).count();
      long expected = prev.discontinuitySequence() + removedDiscontinuities;
      if (cur.discontinuitySequence() < prev.discontinuitySequence()) {
        once(findings, reported, "DISCONTINUITY_SEQUENCE_REGRESSED", new Finding(Severity.ERROR,
            "DISCONTINUITY_SEQUENCE_REGRESSED", "EXT-X-DISCONTINUITY-SEQUENCE went backwards from "
            + prev.discontinuitySequence() + " to " + cur.discontinuitySequence() + ".", source, null,
            "RFC 8216 §4.3.3.3"));
      } else if (cur.discontinuitySequence() != expected) {
        once(findings, reported, "DISCONTINUITY_SEQUENCE_WRONG", new Finding(Severity.ERROR,
            "DISCONTINUITY_SEQUENCE_WRONG", "EXT-X-DISCONTINUITY-SEQUENCE is " + cur.discontinuitySequence()
            + " but " + removedDiscontinuities + " discontinuity tag(s) were removed since it was "
            + prev.discontinuitySequence() + ", so it should be " + expected + ".", source, null,
            "RFC 8216 §4.3.3.3"));
      }
    }
    return (int) Math.min(Integer.MAX_VALUE, Math.max(0, curLast - prevLast));
  }

  /**
   * The date of a segment that is still there. Servers often write one date, for the first segment, and calculate it anew
   * for each playlist, so this compares what the dates and durations say for each segment.
   */
  private static void dates(Playlist prev, Playlist cur, String source, List<Finding> findings, Set<String> reported) {
    Map<Long, Start> before = starts(prev);
    Map<Long, Start> now = starts(cur);
    for (MediaSegment s : cur.segments()) {
      Start a = before.get(s.sequence());
      Start b = now.get(s.sequence());
      if (a == null || b == null || !withoutQuery(a.uri()).equals(withoutQuery(b.uri()))) {
        continue; // another segment with the same number has its own finding
      }
      double moved = b.seconds() - a.seconds();
      if (Math.abs(moved) >= DATE_TOLERANCE * (1 + Math.abs(a.rounded() - b.rounded()))) {
        once(findings, reported, "PROGRAM_DATE_TIME_CHANGED", new Finding(Severity.WARNING, "PROGRAM_DATE_TIME_CHANGED",
            String.format(Locale.ROOT, "The date of the segment with media sequence %d moved by %.1fs between reloads. "
                + "Players that find their position by date can jump or stop.", s.sequence(), moved), source, s.line(),
            "RFC 8216bis §6.2.1"));
        return;
      }
    }
  }

  /**
   * When a segment starts, in seconds since 1970.
   *
   * @param rounded how many durations in whole seconds were added to the last date; each can be off by half a second
   */
  private record Start(double seconds, int rounded, String uri) {}

  /** The start of each segment. After a discontinuity, only a new date says it. */
  private static Map<Long, Start> starts(Playlist p) {
    Map<Long, Start> out = new HashMap<>();
    double at = Double.NaN;
    int rounded = 0;
    for (MediaSegment s : p.segments()) {
      OffsetDateTime own = PlaylistValidator.parseDateTime(s.programDateTime());
      if (own != null) {
        at = own.toEpochSecond() + own.getNano() / 1e9;
        rounded = 0;
      } else if (s.discontinuity() || s.programDateTime() != null) {
        at = Double.NaN;
      }
      if (!Double.isNaN(at)) {
        out.put(s.sequence(), new Start(at, rounded, s.uri()));
        double duration = s.duration() == null ? Double.NaN : s.duration();
        at = duration >= 0 && duration < 1e6 ? at + duration : Double.NaN;
        rounded += duration == Math.rint(duration) ? 1 : 0;
      }
    }
    return out;
  }

  /** An update can add attributes to a date range, but not change those that it has. */
  private static void dateRanges(Playlist prev, Playlist cur, String source, List<Finding> findings, Set<String> reported) {
    if (reported.contains("DATERANGE_CHANGED")) {
      return;
    }
    Map<String, DateRange> before = new HashMap<>();
    DateRange.of(prev).stream().filter(r -> r.id() != null).forEach(r -> before.put(r.id(), r));
    for (DateRange r : DateRange.of(cur)) {
      DateRange old = r.id() == null ? null : before.get(r.id());
      String name = old == null ? null : r.attributes().keySet().stream().filter(old::has)
          .filter(n -> !sameValue(n, old.get(n), r.get(n))).findFirst().orElse(null);
      if (name != null) {
        once(findings, reported, "DATERANGE_CHANGED", new Finding(Severity.ERROR, "DATERANGE_CHANGED", shorten(name)
            + " of the date range \"" + shorten(r.id()) + "\" changed between reloads (" + shorten(old.get(name)) + " -> "
            + shorten(r.get(name)) + "). An update can only add attributes, and players may keep the first value.", source,
            r.line(name), "RFC 8216bis §4.4.5.1"));
        return;
      }
    }
  }

  /**
   * Whether an attribute still says the same after an update. A date can be written in another way, and the query of an
   * address often has a token that is new in each playlist.
   */
  private static boolean sameValue(String name, String a, String b) {
    if (DateRange.same(a, b)) {
      return true;
    }
    if (name.equals("X-ASSET-URI") || name.equals("X-ASSET-LIST") || a.contains("/") && b.contains("/")) {
      return withoutQuery(a).equals(withoutQuery(b));
    }
    if (name.equals("CUE") || name.equals("X-SNAP") || name.equals("X-RESTRICT")) { // the order of a list says nothing
      return Set.copyOf(List.of(a.split("\\s*,\\s*"))).equals(Set.copyOf(List.of(b.split("\\s*,\\s*"))));
    }
    OffsetDateTime x = PlaylistValidator.parseDateTime(a);
    OffsetDateTime y = PlaylistValidator.parseDateTime(b);
    if (x != null && y != null) {
      return x.isEqual(y);
    }
    return NUMBER.matcher(a).matches() && NUMBER.matcher(b).matches() && plain(a).equals(plain(b)); // 30 and 30.000
  }

  private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?");

  private static String plain(String number) {
    if (!number.contains(".")) {
      return number;
    }
    int end = number.length();
    while (number.charAt(end - 1) == '0') {
      end--;
    }
    return number.substring(0, number.charAt(end - 1) == '.' ? end - 1 : end);
  }

  private static String withoutQuery(String uri) {
    int query = uri.indexOf('?');
    int fragment = uri.indexOf('#');
    int end = query < 0 ? fragment : fragment < 0 ? query : Math.min(query, fragment);
    return end < 0 ? uri : uri.substring(0, end);
  }

  /** What a server sent can be very long. */
  private static String shorten(String s) {
    return s.length() <= 80 ? s : s.substring(0, 77) + "...";
  }

  /** An offset that isn't known says nothing. */
  static boolean otherRange(ByteRange a, ByteRange b) {
    if (a == null || b == null) {
      return a != b;
    }
    return a.length() != b.length() || a.resolvedOffset() != null && b.resolvedOffset() != null
        && !a.resolvedOffset().equals(b.resolvedOffset());
  }

  private static boolean startsAsBefore(Playlist cur, Map<Long, MediaSegment> before) {
    MediaSegment first = cur.segments().isEmpty() ? null : cur.segments().get(0);
    return first == null || !before.containsKey(first.sequence()) || before.get(first.sequence()).uri().equals(first.uri());
  }

  /** The first segment that was removed although others before it are still there, or null. */
  private static MediaSegment gone(Playlist prev, Playlist cur, UnaryOperator<String> address) {
    List<MediaSegment> left = prev.segments().stream().filter(s -> s.sequence() >= cur.mediaSequence()).toList();
    return removed(left.stream().map(s -> identity(s, address)).toList(),
        cur.segments().stream().map(s -> identity(s, address)).toList()).map(left::get).orElse(null);
  }

  private static String identity(MediaSegment s, UnaryOperator<String> address) {
    ByteRange r = s.byteRange();
    return address.apply(s.uri()) + "|" + (r == null ? "" : r.length() + "@" + (r.resolvedOffset() == null ? "?" : r.resolvedOffset()));
  }

  /** The index of the first segment that was removed although others before it are still there, if there is one. */
  private static Optional<Integer> removed(List<String> before, List<String> after) {
    int at = 0;
    while (at < before.size() && at < after.size() && before.get(at).equals(after.get(at))) {
      at++;
    }
    for (int n = 1; at > 0 && n <= MAX_REMOVED && at + n < before.size(); n++) {
      int rest = Math.min(before.size() - at - n, after.size() - at);
      if (rest > 0 && before.subList(at + n, at + n + rest).equals(after.subList(at, at + rest))) {
        return Optional.of(at);
      }
    }
    return Optional.empty();
  }

  private static boolean sameContent(Playlist a, Playlist b) {
    return a.lines().equals(b.lines());
  }

  private static void once(List<Finding> findings, Set<String> reported, String key, Finding f) {
    if (reported.add(key)) {
      findings.add(f);
    }
  }
}
