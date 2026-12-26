package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.probe.Ffprobe;
import ai.hlsanalyzer.probe.LoudnessMeter;
import ai.hlsanalyzer.probe.MediaLoader;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** {@code --loudness}: compares how loud the ads are with the program that they interrupt. */
public final class LoudnessChecker {

  /** Viewers notice a step of a few LU, and the guides for broadcasters allow ads about this much. */
  static final double LIMIT = 2;
  static final int MAX_BREAKS = 5;
  /** What is measured of one ad. */
  private static final double MAX_AD = 180;
  /** Of one part, in case that the playlist gives them no duration. */
  private static final int MAX_FILES = 400;
  /** In seconds. Loudness is measured in blocks of 0.4 seconds, so the last few frames of a file have none. */
  private static final double SHORTEST = 0.5;
  private static final int MAX_ADS = 20;
  /** What is measured of the program, spread from the first segment to the last. */
  static final double PROGRAM_SECONDS = 600;
  private static final int PROGRAM_SEGMENTS = 60;
  private static final double MIN_PROGRAM = 10;
  /** The loudness of less than this says little. */
  private static final double MIN_AD = 4;
  private static final long MAX_LIST = 1024 * 1024;
  private static final String STANDARD = "ITU-R BS.1770, EBU R 128";
  private static final ObjectMapper JSON = new ObjectMapper();

  /** Something to measure at once, and what comes out of it. */
  private record Part(Playlist playlist, List<MediaSegment> segments) {
    double seconds() {
      return segments.stream().mapToDouble(AdBreaks::seconds).sum();
    }
  }

  private record Measured(double[] blocks, String problem) {}

  /** @param first the segment where it begins, or null when it isn't in the playlist */
  private record Spot(Double start, String time, String foundBy, List<Part> ads, MediaSegment first) {}

  private final Fetcher fetcher;
  private final LoudnessMeter meter;
  private final MediaLoader loader;
  private final int jobs;
  private final Consumer<String> progress;
  private Loaded playlists;
  private final Set<String> notes = new LinkedHashSet<>();

  public LoudnessChecker(Fetcher fetcher, LoudnessMeter meter, int jobs, Consumer<String> progress) {
    this.fetcher = fetcher;
    this.meter = meter;
    this.loader = new MediaLoader(fetcher, MediaLoader.MEDIA);
    this.jobs = jobs;
    this.progress = progress == null ? s -> { } : progress;
  }

  /**
   * @param documents     the playlists of the analysis, the one that a player opens first
   * @param interstitials how many of them to load at most
   */
  public AnalysisReport check(AnalysisReport report, List<Document> documents, int interstitials) {
    playlists = new Loaded(fetcher, documents);
    Playlist top = playlists.top();
    Playlist sound = sound(top, false);
    if (sound == null || sound.segments().isEmpty()) {
      return report.withExtra(List.of(), List.of("--loudness: there is no playlist with sound to measure."), null);
    }
    progress.accept("Measuring how loud the program and its ads are");
    List<AdBreaks.Range> ranges = ranges(sound, top);
    List<Spot> spots = new ArrayList<>();
    for (AdBreaks.Range r : some(ranges, sound.isLive())) {
      List<MediaSegment> segments = AdBreaks.segments(sound, r.start(), r.end());
      if (!segments.isEmpty()) {
        spots.add(new Spot(r.start(), time(sound, r.start()), r.foundBy(), ads(sound, segments), segments.get(0)));
      }
    }
    spots.addAll(interstitials(sound, top, interstitials));
    spots.sort(Comparator.comparing(s -> s.start() == null ? -1 : s.start()));

    Part program = program(sound, ranges);
    List<Part> parts = new ArrayList<>(pieces(program));
    int first1 = parts.size();
    spots.forEach(s -> parts.addAll(s.ads()));
    List<Measured> results = Parallel.map(parts, jobs, this::measure);

    List<double[]> all = results.subList(0, first1).stream().map(Measured::blocks).toList();
    double heard = all.stream().mapToInt(b -> b.length).sum() / (double) LoudnessMeter.PER_SECOND;
    results.stream().map(Measured::problem).filter(p -> p != null).forEach(p -> notes.add("--loudness: some of the sound could not be measured: " + p + "."));
    Double loud = round(LoudnessMeter.integrated(all.stream()));
    if (loud != null && heard < MIN_PROGRAM && !spots.isEmpty()) {
      notes.add("--loudness: there is too little of the program to compare the ads with.");
    }
    boolean comparable = loud != null && heard >= MIN_PROGRAM;
    List<Loudness.Break> breaks = new ArrayList<>();
    List<Finding> findings = new ArrayList<>();
    int next = first1;
    for (Spot s : spots) {
      List<Measured> ads = results.subList(next, next + s.ads().size());
      next += s.ads().size();
      Loudness.Break b = compare(s, ads, comparable ? loud : null);
      breaks.add(b);
      finding(b, s, sound, loud).ifPresent(findings::add);
    }
    if (spots.isEmpty()) {
      notes.add("--loudness: no ads were found. They are known by EXT-X-CUE-OUT, SCTE35-OUT in EXT-X-DATERANGE, interstitials, or files from another "
          + "folder between two discontinuities.");
    } else if (ranges.size() > MAX_BREAKS) {
      notes.add("--loudness: " + ranges.size() + " ad breaks were found, and the " + (sound.isLive() ? "last " : "first ") + MAX_BREAKS + " were measured.");
    }
    if (heard == 0) {
      return report.withExtra(List.of(), List.copyOf(notes), null);
    }
    return report.withExtra(findings, List.copyOf(notes), null).withLoudness(new Loudness(sound.uri().toString(), loud, Math.round(heard), breaks));
  }

  private static List<AdBreaks.Range> some(List<AdBreaks.Range> all, boolean live) {
    int n = Math.min(MAX_BREAKS, all.size());
    return live ? all.subList(all.size() - n, all.size()) : all.subList(0, n);
  }

  // ---------------------------------------------------------------- what to measure

  /** The sound that most viewers hear: the default one of the first variant, or else what is in the smallest variant. */
  private Playlist sound(Playlist top, boolean ad) {
    if (!top.isMaster()) {
      return top.isMedia() ? top : null;
    }
    // Dolby Digital has a level of its own, and what comes out depends on the device. Most devices play AAC.
    Variant v = top.variants().stream().filter(x -> x.codecs().stream().anyMatch(c -> c.startsWith("mp4a"))).findFirst()
        .orElse(top.variants().isEmpty() ? null : top.variants().get(0));
    if (v == null) {
      return null;
    }
    String group = v.attributes().getOrNull("AUDIO");
    List<Rendition> tracks = top.renditions().stream().filter(r -> "AUDIO".equals(r.type()) && group != null && group.equals(r.groupId())).toList();
    Rendition track = tracks.stream().filter(r -> "YES".equals(r.attributes().getOrNull("DEFAULT"))).findFirst()
        .orElse(tracks.stream().filter(r -> "YES".equals(r.attributes().getOrNull("AUTOSELECT"))).findFirst().orElse(tracks.isEmpty() ? null : tracks.get(0)));
    if (track != null && track.resolvedUri() != null) {
      return ad ? playlists.other(track.resolvedUri()) : playlists.get(track.resolvedUri());
    }
    return top.variants().stream().filter(x -> x.resolvedUri() != null && Objects.equals(group, x.attributes().getOrNull("AUDIO")))
        .min(Comparator.comparingLong(x -> x.bandwidth() == null ? Long.MAX_VALUE : x.bandwidth())).map(x -> ad ? playlists.other(x.resolvedUri()) : playlists.get(x.resolvedUri()))
        .orElse(null);
  }

  /** The ad breaks on the timeline of {@code sound}. Some packagers write the markers into the playlists of the video only. */
  private List<AdBreaks.Range> ranges(Playlist sound, Playlist top) {
    List<AdBreaks.Range> own = AdBreaks.of(sound);
    if (!own.isEmpty() || !top.isMaster()) {
      return own;
    }
    Playlist video = playlists.get(top.variants().get(0).resolvedUri());
    if (video == null || video.uri().equals(sound.uri())) {
      return own;
    }
    Double shift = video.isLive() || sound.isLive() ? shift(video, sound) : Double.valueOf(0);
    return shift == null ? own : AdBreaks.of(video).stream().map(r -> new AdBreaks.Range(r.start() + shift, r.end() + shift, r.foundBy()))
        .filter(r -> r.end() > 0 && r.start() < sound.totalDuration()).toList();
  }

  /** How much later the same moment is in {@code b}, by the dates of both. */
  private static Double shift(Playlist a, Playlist b) {
    var start = AdBreaks.date(a, 0);
    return start == null ? null : AdBreaks.position(b, start.toString());
  }

  private static String time(Playlist p, double position) {
    var date = p.isLive() ? AdBreaks.date(p, position) : null;
    return date == null ? null : date.truncatedTo(ChronoUnit.SECONDS).toString();
  }

  /** One ad ends where the next begins: at a discontinuity. */
  private static List<Part> ads(Playlist p, List<MediaSegment> segments) {
    List<Part> ads = new ArrayList<>();
    List<MediaSegment> ad = new ArrayList<>();
    for (MediaSegment s : segments) {
      if (s.discontinuity() && !ad.isEmpty()) {
        ads.add(new Part(p, ad));
        ad = new ArrayList<>();
      }
      ad.add(s);
    }
    ads.add(new Part(p, ad));
    return ads.subList(0, Math.min(MAX_ADS, ads.size()));
  }

  /** Segments of the program from everywhere in the playlist, because its average is what counts, and not the scene before the ads. */
  private static Part program(Playlist p, List<AdBreaks.Range> breaks) {
    List<MediaSegment> all = new ArrayList<>();
    double t = 0;
    int next = 0;
    for (MediaSegment s : p.segments()) {
      double middle = t + AdBreaks.seconds(s) / 2;
      while (next < breaks.size() && breaks.get(next).end() <= middle) {
        next++;
      }
      if (!s.gap() && (next == breaks.size() || middle < breaks.get(next).start())) {
        all.add(s);
      }
      t += AdBreaks.seconds(s);
    }
    double average = Math.max(0.1, new Part(p, all).seconds() / Math.max(1, all.size()));
    int n = (int) Math.min(Math.min(PROGRAM_SEGMENTS * Math.max(1, 6 / average), PROGRAM_SECONDS / average), all.size());
    List<MediaSegment> chosen = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      chosen.add(all.get(n == 1 ? 0 : (int) Math.round(i * (all.size() - 1.0) / (n - 1))));
    }
    return new Part(p, chosen);
  }

  /** Smaller parts, so that several can be loaded at the same time. */
  private static List<Part> pieces(Part part) {
    List<Part> pieces = new ArrayList<>();
    for (int i = 0; i < part.segments().size(); i += 10) {
      pieces.add(new Part(part.playlist(), part.segments().subList(i, Math.min(i + 10, part.segments().size()))));
    }
    return pieces;
  }

  // ---------------------------------------------------------------- interstitials

  private List<Spot> interstitials(Playlist sound, Playlist top, int max) {
    Map<URI, DateRange> found = new LinkedHashMap<>();
    List<Playlist> sources = new ArrayList<>(List.of(sound));
    if (top.isMaster()) {
      Playlist video = playlists.get(top.variants().get(0).resolvedUri());
      if (video != null) {
        sources.add(video);
      }
    }
    for (Playlist p : sources) {
      for (DateRange r : DateRange.of(p)) {
        URI uri = !r.isInterstitial() ? null : Uris.resolve(p.uri(), r.get(r.has("X-ASSET-LIST") ? "X-ASSET-LIST" : "X-ASSET-URI"));
        if (uri != null && uri.isAbsolute()) {
          found.putIfAbsent(uri, r);
        }
      }
    }
    List<Spot> spots = new ArrayList<>();
    found.entrySet().stream().limit(Math.min(max, MAX_BREAKS)).forEach(e -> {
      List<Part> ads = new ArrayList<>();
      for (URI asset : e.getValue().has("X-ASSET-LIST") ? assets(e.getKey()) : List.of(e.getKey())) {
        progress.accept("interstitial " + asset);
        Playlist p = playlists.other(asset);
        p = p == null ? null : sound(p, true);
        if (p != null && !p.segments().isEmpty()) {
          ads.add(new Part(p, p.segments()));
        }
      }
      if (!ads.isEmpty()) {
        Double start = AdBreaks.position(sound, e.getValue().get("START-DATE"));
        boolean inside = start != null && start >= 0 && start <= sound.totalDuration();
        spots.add(new Spot(inside ? start : null, inside ? time(sound, start) : null, "interstitial", ads, null));
      }
    });
    return spots;
  }

  private List<URI> assets(URI list) {
    List<URI> all = new ArrayList<>();
    try {
      Response r = fetcher.get(list, null, MAX_LIST);
      JsonNode assets = r.ok() && !r.truncated() ? JSON.readTree(r.body()).path("ASSETS") : null;
      for (int i = 0; assets != null && i < Math.min(MAX_ADS, assets.size()); i++) {
        URI uri = Uris.resolve(null, assets.get(i).path("URI").asText(null));
        if (uri != null && uri.isAbsolute()) {
          all.add(uri);
        }
      }
    } catch (FetchException | IOException e) {
      // InterstitialChecker has already said so
    }
    return all;
  }

  // ---------------------------------------------------------------- measuring

  /** What can't be loaded is left out: a live stream may no longer have its first segments. */
  private Measured measure(Part part) {
    List<double[]> all = new ArrayList<>();
    List<MediaSegment> left = part.segments().subList(0, Math.min(MAX_FILES, part.segments().size()));
    double seconds = 0;
    String problem = null;
    while (!left.isEmpty() && seconds < MAX_AD) {
      // Everything with the same initialization section can be decoded in one go, and nothing without it.
      String section = MediaLoader.sectionOf(left.get(0));
      int same = 1;
      while (same < left.size() && MediaLoader.sectionOf(left.get(same)).equals(section)) {
        same++;
      }
      int loaded = 0;
      Path file = null;
      try {
        file = Files.createTempFile("hls-analyzer-sound", null);
        try (OutputStream out = Files.newOutputStream(file)) {
          out.write(loader.section(left.get(0)));
          for (int i = 0; i < same && seconds < MAX_AD; i++) {
            try {
              out.write(loader.segment(part.playlist(), left.get(i)));
              seconds += AdBreaks.seconds(left.get(i));
              loaded++;
            } catch (MediaLoader.NotReadable e) {
              problem = problem == null ? e.getMessage() : problem;
            }
          }
        } catch (MediaLoader.NotReadable e) {
          problem = problem == null ? e.getMessage() : problem;
        }
        if (loaded > 0) {
          all.add(meter.blocks(file));
        }
      } catch (Ffprobe.ProbeException | IOException e) {
        return new Measured(all.stream().flatMapToDouble(Arrays::stream).toArray(), e.getMessage());
      } finally {
        if (file != null) {
          file.toFile().delete();
        }
      }
      left = left.subList(same, left.size());
    }
    double[] blocks = all.stream().flatMapToDouble(Arrays::stream).toArray();
    return new Measured(blocks, problem != null ? problem : blocks.length == 0 && seconds >= SHORTEST ? "there is no sound that ffmpeg can decode" : null);
  }

  // ---------------------------------------------------------------- comparing

  private static Loudness.Break compare(Spot s, List<Measured> results, Double program) {
    List<Loudness.Ad> ads = new ArrayList<>();
    double seconds = 0;
    for (int i = 0; i < results.size(); i++) {
      Part ad = s.ads().get(i);
      Double loud = round(LoudnessMeter.integrated(Stream.of(results.get(i).blocks())));
      URI uri = ad.segments().get(0).resolvedUri();
      ads.add(new Loudness.Ad(s.foundBy().equals("interstitial") ? ad.playlist().uri().toString() : String.valueOf(uri), round(ad.seconds()), loud, difference(loud, program)));
      seconds += ad.seconds();
    }
    Double loud = round(LoudnessMeter.integrated(results.stream().map(Measured::blocks)));
    return new Loudness.Break(s.start() == null ? null : round(s.start()), s.time(), round(seconds), s.foundBy(), loud, difference(loud, program), ads);
  }

  private static Double difference(Double ad, Double program) {
    return ad == null || program == null ? null : round(ad - program);
  }

  private static Double round(Double value) {
    return value == null ? null : Double.valueOf(Math.round(value * 10) / 10.0);
  }

  private static Optional<Finding> finding(Loudness.Break b, Spot s, Playlist sound, Double program) {
    String source = sound.uri().toString();
    Integer line = s.first() == null ? null : s.first().line();
    if (b.louderBy() != null && b.louderBy() > LIMIT && b.seconds() >= MIN_AD) {
      return Optional.of(new Finding(Severity.WARNING, "AD_LOUDER", String.format(Locale.ROOT, "The ad break %s is %.1f LU louder than the program: "
          + "%.1f LUFS, and the program has %.1f LUFS.", b.at(), b.louderBy(), b.loudness(), program), source, line, STANDARD));
    }
    Loudness.Ad loudest = b.ads().stream().filter(a -> a.louderBy() != null && a.louderBy() > LIMIT && a.seconds() >= MIN_AD)
        .max(Comparator.comparingDouble(Loudness.Ad::louderBy)).orElse(null);
    return loudest == null ? Optional.empty() : Optional.of(new Finding(Severity.WARNING, "AD_LOUDER", String.format(Locale.ROOT,
        "Ad %d in the break %s is %.1f LU louder than the program: %.1f LUFS, and the program has %.1f LUFS.", b.ads().indexOf(loudest) + 1, b.at(),
        loudest.louderBy(), loudest.loudness(), program), source, line, STANDARD));
  }
}
