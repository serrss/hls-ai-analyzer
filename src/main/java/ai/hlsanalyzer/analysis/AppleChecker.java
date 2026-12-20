package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.validate.AppleRules.finding;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.AppleRules;
import ai.hlsanalyzer.validate.Bitrates;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.ToDoubleFunction;
import java.util.stream.Stream;

/**
 * Checks a stream against Apple's HLS authoring specification ({@code --profile apple}): the playlists, what was measured in
 * the segments, and how the server delivers both.
 */
final class AppleChecker {

  /**
   * A media playlist of the stream.
   *
   * @param role      variant, media, audio, video, subtitles, captions, rendition or iframe
   * @param variant   the variant it belongs to, or null
   * @param rendition the rendition it belongs to, or null
   */
  record Loaded(String role, Playlist playlist, Response response, List<SegmentReport> segments, Variant variant,
                Rendition rendition) {

    boolean isSubtitles() {
      return role.equals("subtitles") || role.equals("captions");
    }

    boolean isIFrames() {
      return role.equals("iframe");
    }

    boolean isMain() {
      return !isSubtitles() && !isIFrames();
    }

    /** A file that will never change: what was measured is what everybody gets. */
    boolean isComplete() {
      return playlist.hasEndList();
    }
  }

  /** Below this, compression saves nothing that a viewer could notice, and many servers leave it out. */
  private static final int WORTH_COMPRESSING = 1400;

  private static final double MAX_KEY_FRAME_GAP = 2.1;
  private static final double TOLERANCE = 0.10;
  private static final Set<String> PLAYLIST_TYPES = Set.of("application/vnd.apple.mpegurl", "audio/mpegurl");

  private final Fetcher fetcher;
  private final Playlist master;
  private final Response masterResponse;
  private final List<Loaded> media;
  private final Map<URI, Loaded> byUri = new HashMap<>();
  private final List<Finding> out = new ArrayList<>();

  /**
   * @param fetcher null when the playlists didn't come from a server, so that there is no delivery to check
   * @param master  the master playlist and its response, or null when there is only one media playlist
   */
  AppleChecker(Fetcher fetcher, Playlist master, Response masterResponse, List<Loaded> media) {
    this.fetcher = fetcher;
    this.master = master;
    this.masterResponse = masterResponse;
    this.media = media;
    media.forEach(m -> byUri.putIfAbsent(m.response().requested(), m));
  }

  List<Finding> check() {
    if (master != null) {
      out.addAll(AppleRules.master(master));
    }
    for (Loaded m : media) {
      out.addAll(AppleRules.media(m.playlist(), m.role(), fmp4Codec(m)));
      segments(m);
    }
    targetDuration();
    keyFrames();
    if (master != null) {
      targetDurations();
      independentSegments();
      bitrates();
      copyProtection();
    }
    if (fetcher != null) {
      delivery();
    }
    return out;
  }

  private String source() {
    return AppleRules.source(master);
  }

  // ---------------------------------------------------------------- the playlists together

  /** A codec of this playlist that is only allowed in fragmented MP4, or null. */
  private String fmp4Codec(Loaded m) {
    if (m.variant() != null) {
      return AppleRules.codecs(m.variant()).stream().filter(AppleRules::needsFmp4)
          .filter(c -> AppleRules.isVideo(c) || !hasSeparateAudio(m.variant())).findFirst().orElse(null);
    }
    if (m.rendition() == null || !m.role().equals("audio") || m.rendition().groupId() == null) {
      return null;
    }
    List<String> codecs = master.variants().stream().filter(v -> m.rendition().groupId().equals(audioGroup(v)))
        .flatMap(v -> AppleRules.codecs(v).stream()).filter(AppleRules::isAudio).distinct().toList();
    return !codecs.isEmpty() && codecs.stream().allMatch(AppleRules::needsFmp4) ? codecs.get(0) : null;
  }

  private static String audioGroup(Variant v) {
    return v.attributes().getOrNull("AUDIO");
  }

  private boolean hasSeparateAudio(Variant v) {
    String group = audioGroup(v);
    return group != null && master.renditions().stream().anyMatch(r -> "AUDIO".equals(r.type()) && group.equals(r.groupId())
        && r.resolvedUri() != null);
  }

  private void targetDuration() {
    Set<Long> all = targets(media.stream().filter(Loaded::isMain));
    all.remove(6L);
    if (!all.isEmpty()) {
      Loaded first = media.stream().filter(m -> m.isMain() && m.playlist().targetDuration() != null
          && all.contains(m.playlist().targetDuration())).findFirst().get();
      out.add(finding(Severity.WARNING, "APPLE_TARGET_DURATION", "The target duration is " + seconds(all) + ". Apple recommends 6s: "
          + "longer segments make players start and switch later, shorter ones need more requests.",
          AppleRules.source(first.playlist()), "7.5"));
    }
  }

  private void targetDurations() {
    Set<Long> main = targets(media.stream().filter(Loaded::isMain));
    if (main.size() > 1) {
      out.add(finding(Severity.ERROR, "APPLE_TARGET_DURATIONS_DIFFER", "Audio and video playlists have different target durations: "
          + seconds(main) + ". Apple requires the same one in all of them.", source(), "8.2"));
    }
    Set<Long> others = targets(media.stream().filter(m -> !m.isMain() && m.playlist().isLive()));
    others.removeAll(main);
    if (main.size() == 1 && !others.isEmpty()) {
      out.add(finding(Severity.ERROR, "APPLE_TARGET_DURATIONS_DIFFER", "This is a live stream, and some subtitle or I-frame playlists "
          + "have a target duration of " + seconds(others) + ", while audio and video have " + seconds(main) + ".", source(),
          "5.6 and 6.11"));
    }
  }

  private static Set<Long> targets(Stream<Loaded> all) {
    Set<Long> out = new TreeSet<>();
    all.map(m -> m.playlist().targetDuration()).filter(t -> t != null).forEach(out::add);
    return out;
  }

  private static String seconds(Set<Long> all) {
    return String.join(", ", all.stream().limit(8).map(t -> t + "s").toList()) + (all.size() > 8 ? ", …" : "");
  }

  private void independentSegments() {
    List<Loaded> video = media.stream().filter(m -> m.variant() != null && AppleRules.hasVideo(m.variant())).toList();
    boolean otherStart = video.stream().flatMap(m -> m.segments().stream()).map(AppleChecker::keyFrames)
        .anyMatch(k -> k != null && !k.atStart());
    if (video.isEmpty() || otherStart || master.has("EXT-X-INDEPENDENT-SEGMENTS")) {
      return;
    }
    boolean everywhere = video.stream().allMatch(m -> m.playlist().has("EXT-X-INDEPENDENT-SEGMENTS"));
    out.add(finding(everywhere ? Severity.WARNING : Severity.ERROR, "APPLE_INDEPENDENT_SEGMENTS_MISSING", everywhere
        ? "EXT-X-INDEPENDENT-SEGMENTS is in the media playlists, but not in the master playlist, where players see it before they "
            + "choose a variant."
        : "EXT-X-INDEPENDENT-SEGMENTS is neither in the master playlist nor in all video playlists. Without it, a player that "
            + "switches to another variant downloads more than it needs.", source(), everywhere ? "9.11" : "9.12"));
  }

  // ---------------------------------------------------------------- bitrates

  private record Measured(Variant variant, double declared, double real) {

    double difference() {
      return Math.abs(real - declared) / declared;
    }
  }

  private void bitrates() {
    List<Measured> averages = new ArrayList<>();
    List<Measured> peaks = new ArrayList<>();
    List<Variant> uneven = new ArrayList<>();
    Map<String, Optional<Bitrates>> audio = new HashMap<>();
    for (Loaded m : media) {
      Variant v = m.variant();
      if (v == null || !m.isComplete()) {
        continue;
      }
      Long peak = positive(v.bandwidth());
      Long average = positive(v.averageBandwidth());
      if (peak != null && average != null && peak > 2.0 * average) {
        uneven.add(v);
      }
      Bitrates real = bitrates(m, audio);
      if (real != null && average != null) {
        averages.add(new Measured(v, average, real.average()));
      }
      if (real != null && peak != null) {
        peaks.add(new Measured(v, peak, real.peak()));
      }
    }
    if (!uneven.isEmpty()) {
      Variant v = uneven.get(0);
      out.add(new Finding(Severity.WARNING, "APPLE_PEAK_TOO_HIGH", String.format(Locale.ROOT, "%s more than twice the average "
          + "bitrate at the peak (the first one: %d and %d kbit/s). Apple recommends at most twice.", count(uneven.size(),
          "variant has", "variants have"), v.bandwidth() / 1000, v.averageBandwidth() / 1000), source(), v.line(),
          AppleRules.SPECIFICATION + "1.30"));
    }
    inaccurate(averages, "AVERAGE-BANDWIDTH", "an average", "1.26");
    inaccurate(peaks, "BANDWIDTH", "a peak", "1.27");
  }

  private void inaccurate(List<Measured> all, String attribute, String what, String item) {
    List<Measured> wrong = all.stream().filter(m -> m.difference() > TOLERANCE).toList();
    if (wrong.isEmpty()) {
      return;
    }
    Measured worst = wrong.stream().max(Comparator.comparingDouble((ToDoubleFunction<Measured>) Measured::difference)).get();
    out.add(new Finding(Severity.ERROR, "APPLE_BANDWIDTH_INACCURATE", String.format(Locale.ROOT, "%s is more than 10%% off on %d of "
        + "%d variants. The worst one declares %.0f kbit/s, but its segments have %s of %.0f kbit/s.", attribute, wrong.size(),
        all.size(), worst.declared() / 1000, what, worst.real() / 1000), source(), worst.variant().line(),
        AppleRules.SPECIFICATION + item));
  }

  private static Long positive(Long n) {
    return n == null || n <= 0 ? null : n;
  }

  /** What the variant really needs together with the most demanding rendition of its audio, or null when unknown. */
  private Bitrates bitrates(Loaded m, Map<String, Optional<Bitrates>> audio) {
    Bitrates own = Bitrates.of(m.playlist());
    String group = audioGroup(m.variant());
    if (own == null || group == null) {
      return own;
    }
    return audio.computeIfAbsent(group, this::audioBitrates).map(own::plus).orElse(null);
  }

  /** The highest bitrates in an audio group. Nothing when one isn't known. */
  private Optional<Bitrates> audioBitrates(String group) {
    double average = 0;
    double peak = 0;
    List<Rendition> members = master.renditions().stream().filter(r -> "AUDIO".equals(r.type()) && group.equals(r.groupId())).toList();
    if (members.stream().anyMatch(r -> r.resolvedUri() == null)) { // without a URI, the audio is in the variant itself
      return Optional.of(new Bitrates(0, 0));
    }
    for (URI uri : members.stream().map(Rendition::resolvedUri).distinct().toList()) {
      Loaded playlist = byUri.get(uri);
      Bitrates b = playlist == null ? null : Bitrates.of(playlist.playlist());
      if (b == null) {
        return Optional.empty();
      }
      average = Math.max(average, b.average());
      peak = Math.max(peak, b.peak());
    }
    return Optional.of(new Bitrates(average, peak));
  }

  // ---------------------------------------------------------------- copy protection

  private void copyProtection() {
    if (!AppleRules.hasFairPlay(master.tags("EXT-X-SESSION-KEY"))
        && media.stream().noneMatch(m -> AppleRules.hasFairPlay(m.playlist().tags("EXT-X-KEY")))) {
      return;
    }
    List<Variant> weak = new ArrayList<>();
    for (Variant v : master.variants()) {
      int lines = v.resolution() == null ? 0 : v.resolution()[1];
      String level = v.attributes().get("HDCP-LEVEL").orElse("");
      if (lines > 1080 && !level.equals("TYPE-1") || lines >= 720 && !level.startsWith("TYPE-")) {
        weak.add(v);
      }
    }
    if (!weak.isEmpty()) {
      out.add(new Finding(Severity.WARNING, "APPLE_HDCP_LEVEL", count(weak.size(), "protected variant has", "protected variants have")
          + " no HDCP-LEVEL or a low one. Apple recommends TYPE-0 for HD and TYPE-1 for anything larger, so that players skip "
          + "variants that the screen isn't allowed to show.", source(), weak.get(0).line(), AppleRules.SPECIFICATION
          + "13.5 and 13.6"));
    }
  }

  // ---------------------------------------------------------------- the segments

  private static ProbeResult.KeyFrames keyFrames(SegmentReport s) {
    return s.probe() == null ? null : s.probe().keyFrames();
  }

  private void segments(Loaded m) {
    for (SegmentReport s : m.segments()) {
      ProbeResult probe = s.probe();
      if (probe == null) {
        continue;
      }
      ProbeResult.KeyFrames keys = probe.keyFrames();
      if (keys != null && !keys.atStart()) {
        out.add(finding(Severity.ERROR, "APPLE_SEGMENT_START", "A segment doesn't start with a key frame. Apple requires it for all "
            + "video segments.", s.uri(), "7.4"));
      }
      List<ProbeResult.StreamInfo> audio = probe.ofType("audio");
      if (audio.size() > 1) {
        out.add(finding(Severity.ERROR, "APPLE_AUDIO_TRACKS", "A segment has " + audio.size() + " audio tracks. Apple allows one. "
            + "Put the others into playlists of their own.", s.uri(), "2.17"));
      } else if (!probe.ofType("video").isEmpty() && audio.stream().anyMatch(a -> a.channels() != null && a.channels() > 2)) {
        out.add(finding(Severity.ERROR, "APPLE_SURROUND_WITH_VIDEO", "A segment has video and multichannel audio. Apple requires "
            + "separate playlists for multichannel audio.", s.uri(), "9.6"));
      }
    }
  }

  private static double longestGap(Loaded m) {
    return m.segments().stream().map(AppleChecker::keyFrames).filter(k -> k != null && k.longestGap() != null)
        .mapToDouble(ProbeResult.KeyFrames::longestGap).max().orElse(0);
  }

  private void keyFrames() {
    List<Loaded> rare = media.stream().filter(m -> longestGap(m) > MAX_KEY_FRAME_GAP).toList();
    if (!rare.isEmpty()) {
      Loaded worst = rare.stream().max(Comparator.comparingDouble(AppleChecker::longestGap)).get();
      out.add(finding(Severity.WARNING, "APPLE_KEY_FRAMES_RARE", String.format(Locale.ROOT, "%s more than two seconds between key frames, "
          + "up to %.1fs here. Apple recommends one every two seconds.", count(rare.size(), "playlist has", "playlists have"),
          longestGap(worst)), AppleRules.source(worst.playlist()), "1.13"));
    }
  }

  // ---------------------------------------------------------------- the server

  private record Delivered(String what, String uri, String type, String redirectedTo) {}

  private void delivery() {
    List<Response> playlists = new ArrayList<>();
    if (masterResponse != null) {
      playlists.add(masterResponse);
    }
    media.forEach(m -> playlists.add(m.response()));
    List<Delivered> all = new ArrayList<>();
    playlists.forEach(r -> all.add(new Delivered("playlist", r.finalUri().toString(), type(r.contentType()),
        r.finalUri().equals(r.requested()) ? null : r.finalUri().toString())));
    media.forEach(m -> m.segments().stream().filter(s -> s.httpStatus() != null && s.httpStatus() < 300)
        .forEach(s -> all.add(new Delivered("segment", s.uri(), type(s.contentType()), s.redirectedTo()))));
    all.removeIf(d -> !d.uri().startsWith("http"));
    for (String what : List.of("playlist", "segment")) {
      List<Delivered> some = all.stream().filter(d -> d.what().equals(what)).toList();
      List<Delivered> redirected = some.stream().filter(d -> d.redirectedTo() != null).toList();
      if (!redirected.isEmpty()) {
        out.add(finding(Severity.ERROR, "APPLE_REDIRECT", "The server redirected " + redirected.size() + " of " + some.size() + " " + what
            + " requests. Apple allows that for ads only, because every redirect delays the start of a download.",
            redirected.get(0).uri(), "8.18"));
      }
      List<Delivered> wrong = some.stream().filter(d -> !expected(d)).toList();
      if (!wrong.isEmpty()) {
        Set<String> types = new TreeSet<>(wrong.stream().map(d -> d.type().isEmpty() ? "none" : d.type()).toList());
        out.add(finding(Severity.WARNING, "APPLE_CONTENT_TYPE", wrong.size() + " of " + some.size() + " " + what + "s came with a "
            + "Content-Type that Apple doesn't recommend for them: " + String.join(", ", types.stream().limit(5).toList()) + ".",
            wrong.get(0).uri(), "10.4"));
      }
    }
    compression(playlists);
  }

  private static String type(String header) {
    return header == null ? "" : header.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
  }

  private static boolean expected(Delivered d) {
    return d.what().equals("playlist") ? PLAYLIST_TYPES.contains(d.type())
        : d.type().matches("(video|audio)/.+|text/(vtt|plain)|application/mp4|image/.+");
  }

  private void compression(List<Response> playlists) {
    Response largest = playlists.stream().max(Comparator.comparingInt(r -> r.body().length)).orElse(null);
    if (largest == null || largest.body().length < WORTH_COMPRESSING) {
      return;
    }
    try {
      if (Boolean.FALSE.equals(fetcher.compresses(largest.requested()))) {
        out.add(finding(Severity.ERROR, "APPLE_PLAYLIST_NOT_COMPRESSED", "The server doesn't compress playlists. This one has "
            + largest.body().length / 1024 + " KB, and players load live playlists again and again. Apple requires gzip.",
            largest.finalUri().toString(), "10.1"));
      }
    } catch (FetchException e) {
      // it worked a moment ago, so this says nothing about compression
    }
  }

  private static String count(int n, String one, String many) {
    return n + " " + (n == 1 ? one : many);
  }
}
