package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.playlist.IFrameVariant;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.security.SecurityValidator;
import ai.hlsanalyzer.validate.DateRangeRules;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** What a master playlist expects of the playlists it lists, and what these must have in common. Needs only their text. */
final class StreamRules {

  /** A media playlist referenced by the master playlist. */
  record Target(String role, String label, URI uri, Variant variant, Rendition rendition, Integer masterLine) {}

  private StreamRules() {}

  /** The media playlists of a master playlist, each once, with the first role and label seen. */
  static List<Target> targets(Playlist master, AnalysisOptions.VariantMode mode) {
    Map<URI, Target> targets = new LinkedHashMap<>();
    List<Variant> variants = master.variants();
    if (mode != AnalysisOptions.VariantMode.NONE) {
      List<Variant> chosen = mode == AnalysisOptions.VariantMode.FIRST && !variants.isEmpty()
          ? List.of(variants.get(0)) : variants;
      for (Variant v : chosen) {
        if (v.resolvedUri() != null) {
          targets.putIfAbsent(v.resolvedUri(), new Target("variant", v.label(), v.resolvedUri(), v, null, v.uriLine()));
        }
      }
    }
    if (mode == AnalysisOptions.VariantMode.ALL) {
      for (Rendition r : master.renditions()) {
        if (r.resolvedUri() != null) {
          String role = roleOf(r);
          String label = (r.name() == null ? "" : r.name()) + (r.groupId() == null ? "" : " (" + r.groupId() + ")");
          targets.putIfAbsent(r.resolvedUri(), new Target(role, label.trim(), r.resolvedUri(), null, r, r.line()));
        }
      }
      for (IFrameVariant iv : master.iFrameVariants()) {
        if (iv.resolvedUri() != null) {
          String label = iv.attributes().get("RESOLUTION").orElse("I-frames");
          targets.putIfAbsent(iv.resolvedUri(), new Target("iframe", label, iv.resolvedUri(), null, null, iv.line()));
        }
      }
    }
    return new ArrayList<>(targets.values());
  }

  /** A fixed role name for a rendition; never echoes the playlist's own TYPE text. */
  private static String roleOf(Rendition r) {
    String type = r.type();
    if (type == null) {
      return "rendition";
    }
    return switch (type) {
      case "AUDIO" -> "audio";
      case "VIDEO" -> "video";
      case "SUBTITLES" -> "subtitles";
      case "CLOSED-CAPTIONS" -> "captions";
      default -> "rendition";
    };
  }

  /** Something other than a playlist: an error page, or a URI aimed at some other service. */
  static Finding notAPlaylist(Target t, String masterSource) {
    return new Finding(Severity.ERROR, "NOT_A_PLAYLIST_RESPONSE", "The " + t.role() + " URI " + t.uri()
        + " did not return an HLS playlist (no #EXTM3U on the first line).", masterSource, t.masterLine(),
        "RFC 8216 §4.3.1.1");
  }

  static void checkType(Target t, Playlist media, String masterSource, List<Finding> findings) {
    if (!media.isMedia()) {
      findings.add(new Finding(Severity.ERROR, "VARIANT_NOT_MEDIA_PLAYLIST", "The " + t.role() + " URI must point "
          + "to a media playlist, but " + t.uri() + " is a " + media.type().name().toLowerCase(Locale.ROOT)
          + " playlist.", masterSource, t.masterLine(), "RFC 8216 §4.3.4.2"));
    }
    if (t.role().equals("iframe") && media.isMedia() && !media.iFramesOnly()) {
      findings.add(new Finding(Severity.ERROR, "IFRAME_PLAYLIST_NOT_IFRAMES_ONLY", "EXT-X-I-FRAME-STREAM-INF points "
          + "to a playlist without EXT-X-I-FRAMES-ONLY.", masterSource, t.masterLine(), "RFC 8216 §4.3.4.3"));
    }
  }

  /**
   * Checks that need all variant playlists together.
   *
   * @param recorded whether they may be from different moments
   */
  static void compare(List<Playlist> variants, String masterSource, List<Finding> findings,
                      boolean recorded) {
    if (variants.size() < 2) {
      return;
    }
    long live = variants.stream().filter(Playlist::isLive).count();
    // A player loads another variant when it switches. A live stream may have changed a lot by then.
    boolean comparable = live == 0 || !recorded;
    if (comparable) {
      findings.addAll(SecurityValidator.variants(variants, masterSource));
      findings.addAll(DateRangeRules.variants(variants, masterSource));
    }
    if (comparable && live > 0 && live < variants.size()) {
      findings.add(new Finding(Severity.WARNING, "VARIANTS_LIVE_MISMATCH", live + " of " + variants.size()
          + " variant playlists are live (no EXT-X-ENDLIST) while the others are not.", masterSource, null,
          "RFC 8216 §4.3.4.2"));
    }
    if (live == 0) {
      double min = variants.stream().mapToDouble(Playlist::totalDuration).min().orElse(0);
      double max = variants.stream().mapToDouble(Playlist::totalDuration).max().orElse(0);
      long target = variants.stream().map(Playlist::targetDuration).filter(Objects::nonNull)
          .mapToLong(Long::longValue).max().orElse(10);
      if (max - min > Math.max(target, 1)) {
        findings.add(new Finding(Severity.WARNING, "VARIANT_DURATION_MISMATCH", String.format(
            "Variant durations differ by %.1fs (%.1fs to %.1fs); every variant must present the same content.",
            max - min, min, max), masterSource, null, "RFC 8216 §4.3.4.2"));
      }
    }
    if (live == 0) {
      Map<Long, Long> byCount = new LinkedHashMap<>();
      for (Playlist v : variants) {
        long n = v.discontinuitySequence() + v.segments().stream().filter(MediaSegment::discontinuity).count();
        byCount.merge(n, 1L, Long::sum);
      }
      if (byCount.size() > 1) {
        findings.add(new Finding(Severity.WARNING, "VARIANT_DISCONTINUITIES_DIFFER", "Variant playlists have different "
            + "numbers of discontinuities " + byCount.keySet() + "; matching content in every variant must have "
            + "matching discontinuity sequence numbers.", masterSource, null, "RFC 8216 §6.2.4"));
      }
    }
    Set<Long> targets = new LinkedHashSet<>();
    variants.forEach(v -> {
      if (v.targetDuration() != null) {
        targets.add(v.targetDuration());
      }
    });
    if (targets.size() > 1) {
      findings.add(new Finding(Severity.INFO, "VARIANT_TARGET_DURATIONS_DIFFER", "Variant playlists use different "
          + "target durations " + targets + "; matching segment boundaries make switching smoother.", masterSource,
          null, null));
    }
  }
}
