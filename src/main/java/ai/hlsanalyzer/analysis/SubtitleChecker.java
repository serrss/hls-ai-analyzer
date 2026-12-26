package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.probe.MediaLoader;
import ai.hlsanalyzer.probe.SubtitleText;
import ai.hlsanalyzer.probe.SubtitleText.Cue;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * {@code --subtitles}: reads the text of all subtitles and looks for what viewers would notice: the wrong language, a part without any
 * text, broken characters, texts that are there twice, and texts that nobody can read in time.
 */
public final class SubtitleChecker {

  /** Of one playlist. When there are more, these are spread from the first to the last. */
  static final int MAX_FILES = 300;
  /** Playlists to read at most. */
  private static final int MAX_TRACKS = 60;
  /** Characters to keep of all of them together. Those of a long film are less than 100,000 in each language. */
  private static final long MAX_TEXT = 30_000_000;
  /** A part without text is only suspicious when others have a lot there. */
  private static final double MIN_HOLE = 180;
  private static final int MIN_TEXTS_OF_OTHERS = 20;
  /** Guides for subtitles allow 15 to 20 characters a second. */
  static final double TOO_FAST = 25;
  private static final int MIN_FAST = 5;
  private static final int MIN_BROKEN = 2;
  private static final int MIN_DOUBLED = 3;
  /** UTF-8 that was read as Latin-1 or Windows-1252 and saved again, codes of other subtitle formats, and characters that were escaped twice. */
  private static final Pattern BROKEN = Pattern.compile("[ÃÂ][\\u0080-\\u009F\\u00A1-\\u00BF‰Š‹ŒŽ™š›œžŸ]|â€|[ÐÑ][\\u0080-\\u00BF‚ƒ„…†‡ˆ‰Š‹Œ]|ï»¿|\\uFFFD|\\{\\\\[a-zA-Z0-9][^}]*}"
      + "|&(?:amp|lt|gt|nbsp|quot|apos|#\\d+);");

  /** @param at where it is in the playlist, in seconds */
  private record Shown(double at, Cue cue) {}

  /** @param problem why some files couldn't be read, or null */
  private record Track(Rendition rendition, Playlist playlist, List<Shown> cues, int files, String problem) {

    String name() {
      return rendition == null ? "the playlist" : "\"" + rendition.name() + "\"" + (language() == null ? "" : " (" + language() + ")");
    }

    String language() {
      return rendition == null ? null : rendition.attributes().getOrNull("LANGUAGE");
    }

    boolean forced() {
      return rendition != null && "YES".equals(rendition.attributes().getOrNull("FORCED"));
    }

    String text() {
      return cues.stream().map(c -> c.cue().text()).collect(Collectors.joining("\n"));
    }
  }

  private record One(int track, MediaSegment segment, double start) {}

  private record Read(SubtitleText text, String problem) {}

  private final Fetcher fetcher;
  private final MediaLoader loader;
  private final int jobs;
  private final Consumer<String> progress;
  private final AtomicLong kept = new AtomicLong();

  public SubtitleChecker(Fetcher fetcher, int jobs, Consumer<String> progress) {
    this.fetcher = fetcher;
    this.loader = new MediaLoader(fetcher, MediaLoader.TEXT);
    this.jobs = jobs;
    this.progress = progress == null ? s -> { } : progress;
  }

  /** @param documents the playlists of the analysis, the one that a player opens first */
  public AnalysisReport check(AnalysisReport report, List<Document> documents) {
    Loaded playlists = new Loaded(fetcher, documents);
    Set<String> notes = new LinkedHashSet<>();
    List<Track> tracks = read(playlists, notes);
    if (tracks.isEmpty()) {
      notes.add("--subtitles: the stream has no subtitle playlists. Closed captions inside of the video aren't read.");
      return report.withExtra(List.of(), List.copyOf(notes), null);
    }
    List<Finding> findings = new ArrayList<>();
    List<Subtitles.Track> out = new ArrayList<>();
    Map<Track, String> languages = new LinkedHashMap<>();
    for (Track t : tracks) {
      languages.put(t, Languages.of(t.text()));
    }
    for (Track t : tracks) {
      String found = languages.get(t);
      language(t, found, languages, findings);
      incomplete(t, tracks, findings);
      broken(t, findings);
      doubled(t, findings);
      List<Double> speeds = speeds(t);
      if (!Languages.dense(t.text())) {
        fast(t, speeds, findings);
      }
      out.add(new Subtitles.Track(t.playlist().uri().toString(), t.rendition() == null ? null : t.rendition().name(), t.language(), found, t.cues().size(),
          t.cues().isEmpty() ? null : Double.valueOf(Math.round(t.cues().get(t.cues().size() - 1).at())), speeds.isEmpty() ? null : Math.round(speeds.get(speeds.size() / 2) * 10) / 10.0,
          t.files(), t.playlist().segments().size()));
      if (t.problem() != null) {
        notes.add("--subtitles: some files of " + t.name() + " could not be read: " + t.problem() + ".");
      }
    }
    if (out.stream().anyMatch(t -> t.files() < t.allFiles())) {
      notes.add("--subtitles: read " + MAX_FILES + " files of each playlist that has more, spread from the first to the last.");
    }
    return report.withExtra(findings, List.copyOf(notes), null).withSubtitles(new Subtitles(out));
  }

  // ---------------------------------------------------------------- reading

  private List<Track> read(Loaded playlists, Set<String> notes) {
    Playlist top = playlists.top();
    Map<URI, Rendition> wanted = new LinkedHashMap<>();
    top.renditions().stream().filter(r -> "SUBTITLES".equals(r.type()) && r.resolvedUri() != null).forEach(r -> wanted.putIfAbsent(r.resolvedUri(), r));
    if (wanted.size() > MAX_TRACKS) {
      notes.add("--subtitles: read " + MAX_TRACKS + " of " + wanted.size() + " playlists.");
    }
    List<Rendition> renditions = new ArrayList<>(wanted.values()).subList(0, Math.min(MAX_TRACKS, wanted.size()));
    List<Playlist> loaded = new ArrayList<>();
    if (!renditions.isEmpty()) {
      progress.accept("Reading " + renditions.size() + " subtitle playlist(s)");
      loaded.addAll(Parallel.map(renditions, jobs, r -> Optional.ofNullable(playlists.get(r.resolvedUri()))).stream().map(p -> p.orElse(null)).toList());
    } else if (top.isMedia()) {
      renditions = Arrays.asList((Rendition) null);
      loaded.add(top);
    }
    List<One> all = new ArrayList<>();
    for (int i = 0; i < loaded.size(); i++) {
      if (loaded.get(i) != null) {
        some(i, loaded.get(i), all);
      }
    }
    List<Read> texts = Parallel.map(all, jobs, o -> read(loaded.get(o.track()), o.segment()));
    List<Track> tracks = new ArrayList<>();
    for (int i = 0; i < loaded.size(); i++) {
      int track = i;
      int[] mine = IntStream.range(0, all.size()).filter(n -> all.get(n).track() == track).toArray();
      if (mine.length == 0) {
        continue;
      }
      List<Shown> cues = new ArrayList<>();
      String problem = null;
      boolean any = false;
      for (int n : mine) {
        Read r = texts.get(n);
        problem = problem == null ? r.problem() : problem;
        any |= r.text() != null && r.text().zero() != null || r.text() != null && !r.text().cues().isEmpty();
        shown(r.text(), all.get(n), mine.length == 1, cues);
      }
      if (renditions.get(i) == null && !any) {
        return List.of(); // the media playlist has something else than subtitles
      }
      tracks.add(new Track(renditions.get(i), loaded.get(i), cues, mine.length, problem));
    }
    return tracks;
  }

  private static void some(int track, Playlist p, List<One> all) {
    int n = p.segments().size();
    int wanted = Math.min(MAX_FILES, n);
    double t = 0;
    int next = 0;
    for (int i = 0; i < n; i++) {
      MediaSegment s = p.segments().get(i);
      if (next < wanted && i == (wanted == 1 ? 0 : (int) Math.round(next * (n - 1.0) / (wanted - 1)))) {
        next++;
        if (!s.gap() && s.resolvedUri() != null) {
          all.add(new One(track, s, t));
        }
      }
      t += AdBreaks.seconds(s);
    }
  }

  private Read read(Playlist p, MediaSegment s) {
    try {
      if (kept.get() > MAX_TEXT) {
        return new Read(null, "there is too much text");
      }
      SubtitleText text = SubtitleText.of(loader.segment(p, s), loader.section(s));
      kept.addAndGet(text.cues().stream().mapToLong(c -> c.text().length() + 50).sum());
      return new Read(text, null);
    } catch (MediaLoader.NotReadable e) {
      return new Read(null, e.getMessage());
    }
  }

  /** A text that goes on in the next segment is in both of them. */
  private static void shown(SubtitleText text, One from, boolean single, List<Shown> cues) {
    if (text == null) {
      return;
    }
    Set<Cue> known = cues.stream().skip(Math.max(0, cues.size() - 50)).map(Shown::cue).collect(Collectors.toSet());
    for (Cue c : text.cues()) {
      if (known.add(c)) {
        double at = single ? c.start() - (text.zero() == null ? 0 : text.zero()) : from.start() + AdBreaks.seconds(from.segment()) / 2;
        cues.add(new Shown(Math.max(0, at), c));
      }
    }
  }

  // ---------------------------------------------------------------- what viewers notice

  private static void language(Track t, String found, Map<Track, String> languages, List<Finding> findings) {
    if (t.language() == null || !Languages.differ(t.language(), found)) {
      return;
    }
    Track other = languages.entrySet().stream().filter(e -> e.getKey() != t && e.getKey().language() != null && e.getValue() != null
        && !Languages.differ(e.getKey().language(), found) && !Languages.differ(t.language(), e.getValue())
        && Languages.differ(e.getKey().language(), e.getValue())).map(Map.Entry::getKey).findFirst().orElse(null);
    findings.add(finding(Severity.WARNING, "SUBTITLES_LANGUAGE_DIFFERS", "The subtitles " + t.name() + " are in " + Languages.name(found) + ", but LANGUAGE says "
        + Languages.name(t.language()) + "." + (other == null ? "" : " It looks as if they were swapped with " + other.name() + "."), t));
  }

  /** A part that has no text although the other languages have a lot there. */
  private static void incomplete(Track t, List<Track> tracks, List<Finding> findings) {
    List<Track> others = tracks.stream().filter(o -> o != t && !o.forced() && o.cues().size() >= MIN_TEXTS_OF_OTHERS).toList();
    if (t.forced() || others.isEmpty() || t.problem() != null) {
      return;
    }
    double total = t.playlist().totalDuration();
    double longest = t.playlist().segments().size() == 1 ? 0 : t.playlist().segments().stream().mapToDouble(AdBreaks::seconds).max().orElse(0);
    List<Double> at = new ArrayList<>(List.of(0.0));
    t.cues().stream().map(Shown::at).sorted().forEach(at::add);
    at.add(Math.max(total, at.get(at.size() - 1)));
    double from = 0;
    double to = 0;
    for (int i = 1; i < at.size(); i++) {
      if (at.get(i) - at.get(i - 1) > to - from) {
        from = at.get(i - 1);
        to = at.get(i);
      }
    }
    double a = from;
    double b = to;
    // Half of the others must have it: one of them can be a commentary, or say what music is playing.
    List<Long> counts = others.stream().map(o -> o.cues().stream().filter(c -> c.at() > a + 1 && c.at() < b - 1).count()).sorted().toList();
    long usual = counts.get((counts.size() - 1) / 2);
    if (b - a < Math.max(MIN_HOLE, 3 * longest) || usual < MIN_TEXTS_OF_OTHERS) {
      return;
    }
    String where = t.cues().isEmpty() ? "have no text at all" : a == 0 ? "have no text until " + Loudness.clock(b) : b >= total - 1 ? "have no text after "
        + Loudness.clock(a) + ", and the stream ends at " + Loudness.clock(total) : "have no text from " + Loudness.clock(a) + " to " + Loudness.clock(b);
    findings.add(finding(Severity.WARNING, "SUBTITLES_INCOMPLETE", "The subtitles " + t.name() + " " + where + ". " + (others.size() == 1 ? others.get(0).name()
        + " has " + usual + " there." : "The others have " + usual + " or more there."), t));
  }

  private static void broken(Track t, List<Finding> findings) {
    String example = null;
    double when = 0;
    int count = 0;
    for (Shown s : t.cues()) {
      Matcher m = BROKEN.matcher(s.cue().text());
      if (m.find()) {
        count++;
        when = example == null ? s.at() : when;
        example = example == null ? around(s.cue().text(), m.start(), m.end()) : example;
      }
    }
    if (count >= MIN_BROKEN) {
      findings.add(finding(Severity.WARNING, "SUBTITLES_TEXT_BROKEN", count + " of " + t.cues().size() + " texts in the subtitles " + t.name()
          + " have characters or codes that viewers shouldn't see, such as \"" + example + "\" at " + Loudness.clock(when) + ".", t));
    }
  }

  /** The word with the problem. */
  private static String around(String text, int from, int to) {
    int a = from;
    int b = Math.min(to, from + 20);
    for (; a > 0 && from - a < 12 && !Character.isWhitespace(text.charAt(a - 1)); a--) { }
    for (; b < text.length() && b - to < 12 && !Character.isWhitespace(text.charAt(b)); b++) { }
    return text.substring(a, b);
  }

  /** Players leave out a text that they already have. When its times differ, they show both. */
  private static void doubled(Track t, List<Finding> findings) {
    List<Shown> sorted = t.cues().stream().sorted(Comparator.comparingDouble(s -> s.cue().start())).toList();
    int count = 0;
    Shown first = null;
    for (int i = 0; i < sorted.size(); i++) {
      Cue a = sorted.get(i).cue();
      for (int j = i + 1; j < Math.min(sorted.size(), i + 8) && sorted.get(j).cue().start() < a.end() - 0.2; j++) {
        Cue b = sorted.get(j).cue();
        if (a.text().equals(b.text()) && (Math.abs(a.start() - b.start()) > 0.01 || Math.abs(a.end() - b.end()) > 0.01)) {
          count++;
          first = first == null ? sorted.get(j) : first;
          break;
        }
      }
    }
    if (count >= MIN_DOUBLED) {
      findings.add(finding(Severity.WARNING, "SUBTITLES_DOUBLED", count + " texts in the subtitles " + t.name() + " are there again before they have ended, with "
          + "other times, so viewers see them twice. The first one is at " + Loudness.clock(first.at()) + ".", t));
    }
  }

  // ---------------------------------------------------------------- reading speed

  /** The characters a second of each text, from the slowest to the fastest. */
  private static List<Double> speeds(Track t) {
    List<Cue> sorted = t.cues().stream().map(Shown::cue).sorted(Comparator.comparingDouble(Cue::start)).toList();
    List<Double> speeds = new ArrayList<>();
    Cue before = null;
    double seconds = 0;
    int characters = 0;
    for (Cue c : sorted) {
      if (before != null && c.text().equals(before.text()) && c.start() <= before.end() + 0.1) {
        seconds += Math.max(0, c.end() - Math.max(before.end(), c.start())); // the second part of the same text
        before = c;
        continue;
      }
      speed(characters, seconds, speeds);
      characters = fresh(before != null && c.start() <= before.end() + 0.1 ? before.text() : "", c.text());
      seconds = c.seconds();
      before = c;
    }
    speed(characters, seconds, speeds);
    speeds.sort(Comparator.naturalOrder());
    return speeds;
  }

  private static void speed(int characters, double seconds, List<Double> speeds) {
    if (characters >= 10 && seconds > 0) {
      speeds.add(characters / seconds);
    }
  }

  /** Subtitles of live programs often grow word by word, or keep the last line. Only what is new has to be read. */
  private static int fresh(String before, String text) {
    List<String> old = before.lines().toList();
    int count = 0;
    for (String line : text.lines().toList()) {
      String begin = old.stream().filter(line::startsWith).max(Comparator.comparingInt(String::length)).orElse("");
      count += line.length() - begin.length();
    }
    return count;
  }

  private static void fast(Track t, List<Double> speeds, List<Finding> findings) {
    long fast = speeds.stream().filter(s -> s > TOO_FAST).count();
    if (fast >= MIN_FAST && fast > speeds.size() * 0.1) {
      findings.add(finding(Severity.INFO, "SUBTITLES_TOO_FAST", String.format(Locale.ROOT, "%d of %d texts in the subtitles %s are gone before most people have read "
          + "them: more than %.0f characters a second.", fast, speeds.size(), t.name(), TOO_FAST), t));
    }
  }

  private static Finding finding(Severity severity, String code, String message, Track t) {
    return new Finding(severity, code, message, t.playlist().uri().toString(), null, null);
  }
}
