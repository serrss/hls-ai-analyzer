package ai.hlsanalyzer.validate;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.IFrameVariant;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Variant;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * What Apple's HLS authoring specification asks of a playlist, beyond the RFC. A MUST is an ERROR and a SHOULD a WARNING.
 * A MUST that depends on something a playlist doesn't tell is a WARNING too.
 */
public final class AppleRules {

  public static final String SPECIFICATION = "Apple HLS authoring specification ";
  private static final String FAIRPLAY = "com.apple.streamingkeydelivery";
  private static final String DESCRIBES_VIDEO = "public.accessibility.describes-video";
  private static final String SPOKEN = "public.accessibility.transcribes-spoken-dialog";
  private static final String SOUNDS = "public.accessibility.describes-music-and-sound";

  private static final Set<String> VIDEO = Set.of("avc1", "avc3", "hvc1", "hev1", "dvh1", "dvhe", "av01", "dav1", "mjpg");
  private static final Set<String> OTHER_VIDEO = Set.of("vp08", "vp09", "vp8", "vp9", "mp4v", "vvc1", "vvi1", "theora");
  private static final Set<String> IN_SAMPLES = Set.of("avc3", "hev1", "dvhe");
  private static final Set<String> AUDIO = Set.of("mp4a", "ac-3", "ec-3", "alac", "flac", "apac", "opus");
  private static final Set<String> FMP4_ONLY = Set.of("hvc1", "hev1", "dvh1", "dvhe", "av01", "dav1", "alac", "flac", "apac");

  private AppleRules() {}

  // ---------------------------------------------------------------- the master playlist

  /** Rules that need nothing but the master playlist. */
  public static List<Finding> master(Playlist p) {
    Rules r = new Rules(p);
    List<Variant> video = p.variants().stream().filter(AppleRules::hasVideo).toList();
    r.variants(video);
    r.attributes(video);
    r.bitrates(video);
    r.codecStrings();
    r.range(video);
    if (!video.isEmpty()) {
      r.iFrames();
      r.captions();
    }
    r.renditions();
    r.steering();
    return r.out;
  }

  public static boolean hasVideo(Variant v) {
    return v.resolution() != null || codecs(v).stream().anyMatch(AppleRules::isVideo);
  }

  public static List<String> codecs(Variant v) {
    return codecs(v.attributes());
  }

  public static boolean isVideo(String codec) {
    return VIDEO.contains(type(codec)) || OTHER_VIDEO.contains(type(codec));
  }

  public static boolean isAudio(String codec) {
    return AUDIO.contains(type(codec));
  }

  /** Whether Apple devices play a codec in fragmented MP4 only. xHE-AAC is mp4a.40.42. */
  public static boolean needsFmp4(String codec) {
    return FMP4_ONLY.contains(type(codec)) || codec.equalsIgnoreCase("mp4a.40.42");
  }

  private static boolean isStereoAac(String codec) {
    return codec.toLowerCase(Locale.ROOT).matches("mp4a\\.40\\.(0?2|0?5|29)");
  }

  private static List<String> codecs(AttributeList a) {
    return a.get("CODECS").map(c -> Arrays.stream(c.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList())
        .orElse(List.of());
  }

  private static String type(String codec) {
    return codec.split("\\.", 2)[0].toLowerCase(Locale.ROOT);
  }

  private static final class Rules {
    final Playlist p;
    final String source;
    final List<Finding> out = new ArrayList<>();

    Rules(Playlist p) {
      this.p = p;
      this.source = source(p);
    }

    void add(Severity severity, String code, String message, Integer line, String item) {
      out.add(new Finding(severity, code, message, source, line, SPECIFICATION + item));
    }

    void variants(List<Variant> video) {
      List<URI> uris = video.stream().map(Variant::resolvedUri).filter(Objects::nonNull).distinct().toList();
      if (uris.size() == 1) {
        add(Severity.ERROR, "APPLE_ONE_BITRATE", "There is only one bitrate of video. Players can't go lower when the network "
            + "gets worse.", video.get(0).line(), "9.9");
      }
      int top = video.stream().map(Variant::resolution).filter(Objects::nonNull).mapToInt(x -> x[1]).max().orElse(0);
      long atTop = video.stream().filter(v -> v.resolution() != null && v.resolution()[1] == top)
          .map(Variant::resolvedUri).distinct().count();
      if (uris.size() > 1 && top >= 720 && atTop == 1) {
        add(Severity.WARNING, "APPLE_TOP_RESOLUTION_ONCE", "Only one variant has the highest resolution (" + top + " lines). "
            + "Provide at least two, so that players can lower the bitrate without a softer picture.", null, "9.10");
      }
      double[] ratios = video.stream().map(Variant::resolution).filter(x -> x != null && x[0] > 0 && x[1] > 0)
          .mapToDouble(x -> (double) x[0] / x[1]).sorted().toArray();
      if (ratios.length > 1 && ratios[ratios.length - 1] / ratios[0] > 1.03) {
        add(Severity.WARNING, "APPLE_ASPECT_RATIOS_DIFFER", String.format(Locale.ROOT, "The variants have different aspect "
            + "ratios (%.2f to %.2f). The picture changes its shape when the quality changes.", ratios[0],
            ratios[ratios.length - 1]), null, "1.33");
      }
      if (!p.variants().isEmpty() && p.variants().stream().allMatch(v -> v.bandwidth() != null && v.bandwidth() > 192_000)) {
        add(Severity.INFO, "APPLE_CELLULAR_VARIANT_MISSING", "No variant has a BANDWIDTH of 192 kbit/s or less. Apple requires "
            + "one for streams that are delivered over cellular networks.", null, "9.21 (iOS)");
      }
      List<Variant> audioOnly = p.variants().stream().filter(v -> !codecs(v.attributes()).isEmpty() && !hasVideo(v)).toList();
      if (!video.isEmpty() && !audioOnly.isEmpty()) {
        add(Severity.WARNING, "APPLE_AUDIO_ONLY_VARIANT", count(audioOnly.size(), "variant has", "variants have")
            + " only audio. Apple TV requires that there are none.", audioOnly.get(0).line(), "9.20 (tvOS)");
      }
    }

    void attributes(List<Variant> video) {
      missing(p.variants(), "AVERAGE-BANDWIDTH", "9.14");
      missing(video, "FRAME-RATE", "9.15");
      List<Variant> scored = p.variants().stream().filter(v -> v.attributes().has("SCORE")).toList();
      if (!scored.isEmpty() && scored.size() < p.variants().size()) {
        add(Severity.ERROR, "APPLE_SCORE_PARTIAL", "SCORE is on " + scored.size() + " of " + p.variants().size()
            + " variants. Players ignore it unless every variant has it.", scored.get(0).line(), "9.19");
      }
      video.stream().filter(v -> v.attributes().decimal("FRAME-RATE").orElse(0.0) > 60
          && !v.attributes().get("REQ-VIDEO-LAYOUT").orElse("").contains("PROJ-AIV")).findFirst()
          .ifPresent(v -> add(Severity.ERROR, "APPLE_FRAME_RATE_TOO_HIGH", "A variant has a FRAME-RATE of "
              + SteeringRules.shorten(v.attributes().getOrNull("FRAME-RATE")) + ". Apple devices support up to 60.", v.line(),
              "1.19"));
    }

    /** Rules about the bitrates that the variants declare. */
    void bitrates(List<Variant> video) {
      List<Variant> uhd = video.stream().filter(v -> v.resolution() != null && Math.max(v.resolution()[0], 0) >= 3840).toList();
      if (!uhd.isEmpty() && uhd.stream().allMatch(v -> rate(v) > 15_000_000)) {
        add(Severity.WARNING, "APPLE_UHD_BITRATE", "All UHD variants need more than 15 Mbit/s. Apple recommends one that needs less, "
            + "for more devices and networks.", uhd.get(0).line(), "1.34");
      }
      if (video.size() > 1 && video.stream().allMatch(v -> rate(v) > 0)) {
        double first = distance(video.get(0));
        double best = video.stream().mapToDouble(Rules::distance).min().orElse(0);
        if (first > Math.log(2) && best <= Math.log(2)) {
          add(Severity.INFO, "APPLE_FIRST_VARIANT", "The first variant, with which players start, needs " + rate(video.get(0)) / 1000
              + " kbit/s. Apple recommends to list the one with about 2000 kbit/s first.", video.get(0).line(), "1.32");
        }
      }
    }

    private static long rate(Variant v) {
      Long average = v.averageBandwidth();
      return average != null ? average : v.bandwidth() == null ? 0 : v.bandwidth();
    }

    private static double distance(Variant v) {
      return Math.abs(Math.log(rate(v) / 2_000_000.0));
    }

    private void missing(List<Variant> variants, String attribute, String item) {
      List<Variant> without = variants.stream().filter(v -> !v.attributes().has(attribute)).toList();
      if (!without.isEmpty()) {
        add(Severity.ERROR, "APPLE_ATTRIBUTE_MISSING", attribute + " is missing on " + without.size() + " of " + variants.size()
            + " variants. Apple requires it.", without.get(0).line(), item);
      }
    }

    void codecStrings() {
      List<String> all = p.variants().stream().flatMap(v -> codecs(v.attributes()).stream()).distinct().toList();
      boolean complete = p.variants().stream().noneMatch(v -> codecs(v.attributes()).isEmpty());
      first(c -> OTHER_VIDEO.contains(type(c)), (c, line) -> add(Severity.ERROR, "APPLE_VIDEO_CODEC", "The video codec "
          + SteeringRules.shorten(c) + " isn't one that Apple devices play in HLS (H.264, HEVC, Dolby Vision or AV1).", line,
          "1.1"));
      first(c -> IN_SAMPLES.contains(type(c)), (c, line) -> add(Severity.WARNING, "APPLE_PARAMETER_SETS_IN_SAMPLES", "The codec "
          + SteeringRules.shorten(c) + " has its parameter sets in the samples. Use " + (type(c).equals("avc3") ? "avc1"
          : type(c).equals("hev1") ? "hvc1" : "dvh1") + " instead, or some Apple devices show no picture.", line, "1.10"));
      first(c -> tooHigh(c) != null, (c, line) -> add(Severity.ERROR, "APPLE_LEVEL_TOO_HIGH", "The codec "
          + SteeringRules.shorten(c) + " is " + tooHigh(c) + ".", line, "1.3, 1.6, 1.9 and 1.37"));
      boolean anyVideo = all.stream().anyMatch(c -> VIDEO.contains(type(c)));
      if (complete && anyVideo && all.stream().noneMatch(c -> type(c).startsWith("avc"))) {
        add(Severity.WARNING, "APPLE_H264_MISSING", "No variant has H.264 video, so older devices have nothing to play.", null,
            "1.12");
      }
      if (complete && all.stream().anyMatch(AppleRules::isAudio) && all.stream().noneMatch(AppleRules::isStereoAac)) {
        add(Severity.ERROR, "APPLE_STEREO_AAC_MISSING", "No variant has AAC audio. Every Apple device can play that one, so "
            + "stereo sound in AAC is required.", null, "2.3");
      }
      if (complete && all.stream().anyMatch(c -> type(c).equals("ec-3")) && all.stream().noneMatch(c -> type(c).equals("ac-3"))) {
        add(Severity.WARNING, "APPLE_AC3_MISSING", "There is Dolby Digital Plus (ec-3) but no Dolby Digital (ac-3). Apple requires "
            + "both when some of your viewers' devices support only the older one.", null, "2.6");
      }
      compatibility(all);
      List<String> pictures = p.iFrameVariants().stream().flatMap(v -> codecs(v.attributes()).stream()).distinct().toList();
      if (!pictures.isEmpty() && pictures.stream().noneMatch(c -> type(c).startsWith("avc") || type(c).equals("mjpg"))) {
        add(Severity.WARNING, "APPLE_H264_MISSING", "No I-frame playlist has H.264, so older devices have no pictures to show while "
            + "the viewer seeks.", null, "6.14");
      }
    }

    /** Some devices stop below the highest level that Apple allows. */
    private void compatibility(List<String> all) {
      for (String name : List.of("H.264", "HEVC")) {
        List<Integer> levels = all.stream().filter(c -> name.equals("H.264") ? type(c).startsWith("avc")
            : type(c).equals("hvc1") || type(c).equals("hev1")).map(AppleRules::level).toList();
        int limit = name.equals("H.264") ? 41 : 120;
        if (!levels.isEmpty() && levels.stream().allMatch(l -> l > limit)) {
          add(Severity.WARNING, "APPLE_LEVEL_ONLY_HIGH", "Every " + name + " variant needs a higher level than " + (limit == 41 ? "4.1"
              : "4.0 (Main tier)") + ". Some devices can't play any of them.", null, limit == 41 ? "1.3" : "1.6");
        }
      }
    }

    private interface Report {
      void about(String codec, int line);
    }

    /** Reports the first codec of a variant or an I-frame playlist to which {@code wrong} applies. */
    private void first(Predicate<String> wrong, Report report) {
      for (Variant v : p.variants()) {
        for (String c : codecs(v.attributes())) {
          if (wrong.test(c)) {
            report.about(c, v.line());
            return;
          }
        }
      }
      for (IFrameVariant v : p.iFrameVariants()) {
        for (String c : codecs(v.attributes())) {
          if (wrong.test(c)) {
            report.about(c, v.line());
            return;
          }
        }
      }
    }

    void range(List<Variant> video) {
      List<AttributeList> pictures = video.stream().map(Variant::attributes).toList();
      List<AttributeList> iFrames = p.iFrameVariants().stream().map(IFrameVariant::attributes).toList();
      List<AttributeList> all = new ArrayList<>(pictures);
      all.addAll(iFrames);
      if (all.stream().noneMatch(AppleRules::isHdr)) {
        return;
      }
      long without = all.stream().filter(a -> !a.has("VIDEO-RANGE")).count();
      if (without > 0) {
        add(Severity.ERROR, "APPLE_VIDEO_RANGE_MISSING", "The stream has HDR video, but VIDEO-RANGE is missing on "
            + count(without, "variant or I-frame playlist", "variants or I-frame playlists") + ".", null, "9.16");
      }
      if (pictures.stream().allMatch(AppleRules::isHdr)) {
        add(Severity.ERROR, "APPLE_SDR_MISSING", "All variants are HDR. Devices and screens without HDR need SDR variants.", null,
            "1.24");
      }
      List<Double> rates = pictures.stream().filter(AppleRules::isHdr).map(a -> a.decimal("FRAME-RATE").orElse(0.0)).toList();
      if (!rates.isEmpty() && rates.stream().allMatch(r -> r > 30)) {
        add(Severity.WARNING, "APPLE_HDR_FRAME_RATE", "Every HDR variant has more than 30 frames per second. Some devices can't show "
            + "HDR at these rates, and Apple TV requires one with up to 30.", null, "1.20");
      }
      if (!iFrames.isEmpty() && iFrames.stream().allMatch(AppleRules::isHdr)) {
        add(Severity.ERROR, "APPLE_SDR_MISSING", "All I-frame playlists are HDR. SDR ones are required too.", null, "6.16");
      }
    }

    void iFrames() {
      List<IFrameVariant> all = p.iFrameVariants();
      if (all.isEmpty()) {
        add(Severity.ERROR, "APPLE_IFRAMES_MISSING", "There is no I-frame playlist (EXT-X-I-FRAME-STREAM-INF), so players can't "
            + "show pictures while the viewer seeks.", null, "6.1");
        return;
      }
      if (all.stream().map(IFrameVariant::resolvedUri).distinct().count() == 1) {
        add(Severity.WARNING, "APPLE_IFRAMES_ONE_BITRATE", "There is only one I-frame playlist. Provide several with different "
            + "bitrates.", all.get(0).line(), "6.6");
      }
      for (String name : List.of("CODECS", "RESOLUTION")) {
        List<IFrameVariant> without = all.stream().filter(v -> !v.attributes().has(name)).toList();
        if (!without.isEmpty()) {
          add(Severity.ERROR, "APPLE_IFRAME_ATTRIBUTE_MISSING", name + " is missing on " + without.size() + " of " + all.size()
              + " I-frame playlists. Apple requires it.", without.get(0).line(), name.equals("CODECS") ? "9.3" : "9.4");
        }
      }
    }

    void captions() {
      if (p.renditions().stream().noneMatch(r -> "SUBTITLES".equals(r.type()) || "CLOSED-CAPTIONS".equals(r.type()))) {
        add(Severity.WARNING, "APPLE_CAPTIONS_MISSING", "The playlist declares neither subtitles nor closed captions. People who "
            + "are deaf or hard of hearing need them, and captions inside the video must be declared too.", null, "4.1 and 4.4");
      }
    }

    void renditions() {
      List<Rendition> silent = p.renditions().stream().filter(r -> !"VIDEO".equals(r.type()) && !r.attributes().has("LANGUAGE"))
          .toList();
      if (!silent.isEmpty()) {
        add(Severity.ERROR, "APPLE_LANGUAGE_MISSING", "LANGUAGE is missing on " + count(silent.size(), "rendition", "renditions")
            + ": " + names(silent) + ". Players choose the sound and the subtitles by it.", silent.get(0).line(), "8.10");
      }
      for (Rendition r : p.renditions()) {
        String c = r.attributes().get("CHARACTERISTICS").orElse("");
        boolean selected = "YES".equals(r.attributes().getOrNull("AUTOSELECT"));
        boolean subtitles = "SUBTITLES".equals(r.type());
        if (subtitles && c.contains(SPOKEN) != c.contains(SOUNDS)) {
          add(Severity.ERROR, "APPLE_SDH_INCOMPLETE", "The subtitles " + names(List.of(r)) + " have only one of the two "
              + "CHARACTERISTICS for people who are deaf or hard of hearing. With both, " + SPOKEN + " and " + SOUNDS
              + ", players treat them like closed captions.", r.line(), "4.5");
        }
        if (!selected && (c.contains(DESCRIBES_VIDEO) || subtitles && c.contains(SPOKEN))) {
          add(Severity.ERROR, "APPLE_ACCESSIBILITY_NOT_SELECTED", "The rendition " + names(List.of(r)) + " is meant for "
              + "accessibility but doesn't have AUTOSELECT=YES, so players don't choose it for the people who need it.", r.line(),
              subtitles ? "4.6" : "2.13");
        }
        if (!selected && subtitles && "YES".equals(r.attributes().getOrNull("FORCED"))) {
          add(Severity.WARNING, "APPLE_FORCED_NOT_SELECTED", "The forced subtitles " + names(List.of(r)) + " don't have "
              + "AUTOSELECT=YES.", r.line(), "5.11");
        }
      }
    }

    void steering() {
      Tag tag = p.first("EXT-X-CONTENT-STEERING").orElse(null);
      if (tag == null) {
        return;
      }
      if (!tag.attributes().has("PATHWAY-ID")) {
        add(Severity.WARNING, "APPLE_STEERING_PATHWAY_MISSING", "EXT-X-CONTENT-STEERING has no PATHWAY-ID, so each player starts "
            + "with a pathway of its own choice.", tag.line(), "9.18");
      }
      long without = p.variants().stream().filter(v -> !v.attributes().has("STABLE-VARIANT-ID")).count()
          + p.renditions().stream().filter(r -> r.resolvedUri() != null && !r.attributes().has("STABLE-RENDITION-ID")).count();
      if (without > 0) {
        add(Severity.INFO, "APPLE_STABLE_IDS_MISSING", count(without, "variant or rendition has", "variants and renditions have")
            + " no STABLE-VARIANT-ID or STABLE-RENDITION-ID. With content steering, Apple requires them for streams that can be "
            + "downloaded.", null, "appendix, content steering");
      }
    }
  }

  private static boolean isHdr(AttributeList a) {
    String range = a.getOrNull("VIDEO-RANGE");
    return range == null ? codecs(a).stream().anyMatch(c -> Set.of("dvh1", "dvhe", "dav1").contains(type(c)))
        : range.equals("PQ") || range.equals("HLG");
  }

  /** The level in an H.264 or HEVC codec as a number, 0 when unknown. Above High profile or Main tier, it counts as very high. */
  private static int level(String codec) {
    String[] x = codec.split("\\.");
    try {
      if (type(codec).startsWith("avc")) {
        return x.length != 2 || x[1].length() != 6 ? 0 : Integer.parseInt(x[1].substring(4), 16);
      }
      return x.length < 4 ? 0 : Integer.parseInt(x[3].substring(1)) + (x[3].startsWith("H") ? 1000 : 0);
    } catch (NumberFormatException | StringIndexOutOfBoundsException e) {
      return 0;
    }
  }

  /** What is wrong with the profile or level in a codec, or null. */
  static String tooHigh(String codec) {
    String[] x = codec.split("\\.");
    try {
      switch (type(codec)) {
        case "avc1", "avc3" -> {
          if (x.length != 2 || x[1].length() != 6) {
            return null;
          }
          int profile = Integer.parseInt(x[1].substring(0, 2), 16);
          int level = Integer.parseInt(x[1].substring(4), 16);
          return !Set.of(0x42, 0x4D, 0x58, 0x64).contains(profile) ? "H.264 in a profile above High"
              : level > 52 ? "H.264 level " + level / 10 + "." + level % 10 + ", above 5.2" : null;
        }
        case "hvc1", "hev1" -> {
          if (x.length < 4) {
            return null;
          }
          int profile = Integer.parseInt(x[1].replaceFirst("^[A-C]", ""));
          int level = Integer.parseInt(x[3].substring(1));
          return profile == 4 || profile == 5 || profile > 6 ? "HEVC in a profile above Main 10"
              : level > 153 ? String.format(Locale.ROOT, "HEVC level %.1f, above 5.1", level / 30.0) : null;
        }
        case "dvh1", "dvhe", "dav1" -> {
          int level = x.length < 3 ? 0 : Integer.parseInt(x[2]);
          return level > 9 ? "Dolby Vision level " + level + ", above 9" : null;
        }
        case "av01" -> {
          int level = x.length < 3 ? 0 : Integer.parseInt(x[2].substring(0, 2));
          return level > 18 ? "AV1 level " + (2 + level / 4) + "." + level % 4 + ", above 6.2" : null;
        }
        default -> {
          return null;
        }
      }
    } catch (NumberFormatException | StringIndexOutOfBoundsException e) {
      return null; // not a codec string that says it
    }
  }

  // ---------------------------------------------------------------- one media playlist

  /**
   * Rules for a single media playlist.
   *
   * @param role      variant, media, audio, video, subtitles or iframe
   * @param fmp4Codec a codec in it that Apple devices play in fragmented MP4 only, or null
   */
  public static List<Finding> media(Playlist p, String role, String fmp4Codec) {
    List<Finding> out = new ArrayList<>();
    String source = source(p);
    boolean linear = p.isLive() && !"EVENT".equals(p.playlistType());
    boolean main = !role.equals("subtitles") && !role.equals("iframe");
    if (p.isLive() && !p.segments().isEmpty() && !p.has("EXT-X-PROGRAM-DATE-TIME")) {
      out.add(finding(Severity.ERROR, "APPLE_LIVE_DATE_MISSING", "A live playlist has no EXT-X-PROGRAM-DATE-TIME. Apple requires "
          + "it in every one.", source, "8.4"));
    }
    if (p.hasEndList() && p.playlistType() == null) {
      out.add(finding(Severity.WARNING, "APPLE_PLAYLIST_TYPE_MISSING", "The playlist has an end but no EXT-X-PLAYLIST-TYPE. It must "
          + "be VOD when the content is complete from the beginning, or EVENT when it was live.", source, "8.6 and 8.8"));
    }
    if (linear && main && !p.segments().isEmpty()) {
      long segments = p.segments().size() + p.skippedSegments();
      if (segments < 6) {
        out.add(finding(Severity.ERROR, "APPLE_LIVE_WINDOW_SHORT", "The live playlist has only " + segments + " segments. Apple "
            + "requires at least six.", source, "8.11"));
      } else if (p.skippedSegments() == 0 && p.totalDuration() < 15 * 60) {
        out.add(finding(Severity.WARNING, "APPLE_LIVE_WINDOW_SHORT", String.format(Locale.ROOT, "The live playlist covers %.0f "
            + "minute(s). Apple recommends at least 15, so that viewers can go back.", Math.max(1, p.totalDuration() / 60)), source,
            "8.12"));
      }
    }
    if (linear && !p.has("EXT-X-DISCONTINUITY-SEQUENCE") && p.segments().stream().anyMatch(s -> s.discontinuity())) {
      out.add(finding(Severity.ERROR, "APPLE_DISCONTINUITY_SEQUENCE_MISSING", "A live playlist has an EXT-X-DISCONTINUITY but no "
          + "EXT-X-DISCONTINUITY-SEQUENCE. Once the first discontinuity is removed, players can't match the variants.", source,
          "8.17"));
    }
    if (fmp4Codec != null && p.segments().stream().anyMatch(s -> s.map() == null)) {
      out.add(finding(Severity.ERROR, "APPLE_FMP4_REQUIRED", "The codec is " + SteeringRules.shorten(fmp4Codec) + ", but there are "
          + "segments without EXT-X-MAP. Apple devices play this codec only in fragmented MP4.", source,
          isVideo(fmp4Codec) ? "1.5, 1.39 and 8.20" : "2.25 and 8.20"));
    }
    if (p.isLowLatency()) {
      AttributeList control = p.first("EXT-X-SERVER-CONTROL").map(Tag::attributes).orElse(AttributeList.empty());
      if (!control.has("CAN-SKIP-UNTIL") && p.totalDuration() > 120) {
        out.add(finding(Severity.WARNING, "APPLE_DELTA_UPDATES_MISSING", "The low-latency playlist is longer than two minutes but "
            + "doesn't offer delta updates (CAN-SKIP-UNTIL), so players load all of it several times a second.", source, "14.4"));
      } else if (control.has("CAN-SKIP-UNTIL") && p.has("EXT-X-DATERANGE") && !"YES".equals(control.getOrNull("CAN-SKIP-DATERANGES"))) {
        out.add(finding(Severity.WARNING, "APPLE_SKIP_DATERANGES_MISSING", "The playlist offers delta updates and has "
            + "EXT-X-DATERANGE tags, but not CAN-SKIP-DATERANGES=YES.", source, "14.5"));
      }
    }
    out.addAll(keys(p.tags("EXT-X-KEY"), source));
    return out;
  }

  /** Rules for the keys of one playlist. */
  public static List<Finding> keys(List<Tag> tags, String source) {
    List<Finding> out = new ArrayList<>();
    List<AttributeList> keys = tags.stream().map(Tag::attributes).filter(k -> !"NONE".equals(k.getOrNull("METHOD"))).toList();
    if (keys.isEmpty()) {
      return out;
    }
    if (keys.stream().noneMatch(AppleRules::usable)) {
      out.add(finding(Severity.ERROR, "APPLE_NO_USABLE_KEY", "Apple devices can't use any of the keys in this playlist. They need "
          + "METHOD=AES-128, or SAMPLE-AES with FairPlay Streaming.", source, "13.1, 13.2 and 13.11"));
    }
    List<AttributeList> fairPlay = keys.stream().filter(k -> FAIRPLAY.equals(k.getOrNull("KEYFORMAT"))).toList();
    if (fairPlay.stream().anyMatch(k -> !"SAMPLE-AES".equals(k.getOrNull("METHOD")))) {
      out.add(finding(Severity.ERROR, "APPLE_FAIRPLAY_METHOD", "A FairPlay key has a METHOD other than SAMPLE-AES.", source, "13.2"));
    }
    if (fairPlay.stream().anyMatch(k -> k.has("IV"))) {
      out.add(finding(Severity.WARNING, "APPLE_FAIRPLAY_IV", "A FairPlay key has an IV. The key server sends it, so the attribute "
          + "should be left out unless other players need it.", source, "13.4"));
    }
    return out;
  }

  public static boolean hasFairPlay(List<Tag> tags) {
    return tags.stream().anyMatch(t -> FAIRPLAY.equals(t.attributes().getOrNull("KEYFORMAT")));
  }

  private static boolean usable(AttributeList key) {
    String format = key.get("KEYFORMAT").orElse("identity");
    String method = key.get("METHOD").orElse("");
    return method.equals("AES-128") && format.equals("identity")
        || method.equals("SAMPLE-AES") && (format.equals("identity") || format.equals(FAIRPLAY));
  }

  // ---------------------------------------------------------------- texts

  public static Finding finding(Severity severity, String code, String message, String source, String item) {
    return new Finding(severity, code, message, source, null, SPECIFICATION + item);
  }

  public static String source(Playlist p) {
    return p.uri() == null ? "(input)" : p.uri().toString();
  }

  private static String count(long n, String one, String many) {
    return n + " " + (n == 1 ? one : many);
  }

  private static String names(List<Rendition> all) {
    List<String> names = all.stream().map(r -> r.name() == null ? "(no name)" : r.name()).distinct().toList();
    return SteeringRules.quoted(names);
  }
}
