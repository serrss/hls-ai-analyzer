package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.drm.DrmRules;
import ai.hlsanalyzer.drm.Protection;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.ByteRange;
import ai.hlsanalyzer.playlist.InitSection;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.security.SecurityValidator;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Downloads a sample of segments from a media playlist and checks them against what the playlists
 * declare: reachability, the structure of MPEG-TS, fMP4, CMAF and packed audio, WebVTT headers, AES-128 keys, duration, codecs,
 * resolution, peak bitrate and how the samples are encrypted.
 */
public final class SegmentChecker {

  /** Which segments to check. */
  public enum Sample {
    /** The first N segments. */
    FIRST,
    /** N segments spread evenly from the first to the last. */
    SPREAD
  }

  /** Result for one media playlist. */
  public record Result(List<SegmentReport> segments, List<Finding> findings) {}

  private static final long MAX_SEGMENT_BYTES = 64L * 1024 * 1024;
  private static final double BANDWIDTH_TOLERANCE = 1.10;
  /** Audio and video in one segment normally start within a few frames of each other. */
  private static final double AV_OFFSET_LIMIT = 1.0;
  /** Cached marker for an init section that couldn't be downloaded. */
  private static final byte[] NO_INIT = new byte[0];

  private final Fetcher fetcher;
  private final Ffprobe ffprobe; // null when unavailable
  private final Sample sample;
  private final Ffmpeg ffmpeg; // null when the media isn't decoded
  private final MediaFiles kept; // null when nobody needs the media afterwards
  private boolean cmaf;

  public SegmentChecker(Fetcher fetcher, Ffprobe ffprobe) {
    this(fetcher, ffprobe, Sample.FIRST);
  }

  public SegmentChecker(Fetcher fetcher, Ffprobe ffprobe, Sample sample) {
    this(fetcher, ffprobe, sample, null);
  }

  /** @param ffmpeg decodes each checked segment to see what it shows, or null */
  public SegmentChecker(Fetcher fetcher, Ffprobe ffprobe, Sample sample, Ffmpeg ffmpeg) {
    this(fetcher, ffprobe, sample, ffmpeg, null);
  }

  /** @param kept gets the media of each variant that has a picture, or null */
  public SegmentChecker(Fetcher fetcher, Ffprobe ffprobe, Sample sample, Ffmpeg ffmpeg, MediaFiles kept) {
    this.kept = kept;
    this.fetcher = fetcher;
    this.ffprobe = ffprobe;
    this.sample = sample;
    this.ffmpeg = ffmpeg;
  }

  /** Checks fMP4 against CMAF, also when it doesn't say that it is. */
  public SegmentChecker requireCmaf(boolean required) {
    cmaf = required;
    return this;
  }

  public boolean canProbe() {
    return ffprobe != null;
  }

  /** The media of the variants, or null when nobody asked to keep it. */
  public MediaFiles kept() {
    return kept;
  }

  public boolean canDecode() {
    return ffprobe != null && ffmpeg != null;
  }

  /**
   * @param media   the media playlist
   * @param variant the master playlist variant that points at it, or null
   * @param count   how many segments to check
   */
  public Result check(Playlist media, Variant variant, int count) {
    return check(media, variant, count, false);
  }

  /**
   * @param masterIndependent true when the master playlist declares EXT-X-INDEPENDENT-SEGMENTS,
   *                          which then applies to every media playlist (RFC 8216 §4.3.5.1)
   */
  public Result check(Playlist media, Variant variant, int count, boolean masterIndependent) {
    List<SegmentReport> reports = new ArrayList<>();
    List<Finding> findings = new ArrayList<>();
    if (count <= 0 || media.segments().isEmpty()) {
      return new Result(reports, findings);
    }
    Context ctx = new Context(media, variant, findings,
        masterIndependent || media.has("EXT-X-INDEPENDENT-SEGMENTS"));
    for (MediaSegment s : pick(media.segments().stream().filter(s -> available(s, media)).toList(), count, sample)) {
      ctx.response = null;
      reports.add(checkOne(s, ctx).servedBy(ctx.response));
    }
    return new Result(reports, findings);
  }

  /** A recording may lack a segment, or what is needed to read it. */
  private boolean available(MediaSegment s, Playlist media) {
    if (s.resolvedUri() == null || !fetcher.has(s.resolvedUri(), s.byteRange() == null ? null : s.byteRange().httpRange())) {
      return false;
    }
    InitSection map = s.map();
    if (map != null && map.resolvedUri() != null
        && !fetcher.has(map.resolvedUri(), map.byteRange() == null ? null : map.byteRange().httpRange())) {
      return false;
    }
    URI key = s.encrypted() && "AES-128".equals(s.key().method()) ? Uris.resolve(media.uri(), s.key().uri()) : null;
    return key == null || fetcher.has(key, null);
  }

  /** Per-playlist state: caches for init sections and keys, and one-time findings. */
  private static final class Context {
    final Playlist media;
    final Variant variant;
    final List<Finding> findings;
    final Map<String, byte[]> initCache = new HashMap<>();
    final Map<String, Mp4File> initFiles = new HashMap<>();
    final Map<String, byte[]> keyCache = new HashMap<>();
    final Set<String> once = new HashSet<>();
    final boolean independent;
    /** What the server answered for the current segment. */
    Response response;

    Context(Playlist media, Variant variant, List<Finding> findings, boolean independent) {
      this.media = media;
      this.variant = variant;
      this.findings = findings;
      this.independent = independent;
    }

    void addOnce(String key, Finding f) {
      if (once.add(key)) {
        findings.add(f);
      }
    }
  }

  /** Segments to check: skips gaps and unresolvable URIs, then takes the first N or N spread out. */
  static List<MediaSegment> pick(List<MediaSegment> all, int count, Sample sample) {
    List<MediaSegment> usable = all.stream().filter(s -> !s.gap() && s.resolvedUri() != null).toList();
    if (usable.size() <= count) {
      return usable;
    }
    if (sample == Sample.FIRST || count == 1) {
      return usable.subList(0, count);
    }
    List<MediaSegment> out = new ArrayList<>();
    Set<Integer> seen = new HashSet<>();
    for (int i = 0; i < count; i++) {
      int idx = (int) Math.round(i * (usable.size() - 1) / (double) (count - 1));
      if (seen.add(idx)) {
        out.add(usable.get(idx));
      }
    }
    return out;
  }

  private SegmentReport checkOne(MediaSegment s, Context ctx) {
    String uri = s.resolvedUri().toString();
    List<Finding> findings = ctx.findings;
    String method = s.encrypted() ? s.key().method() : null;
    // Only the samples are encrypted, not the containers around them.
    boolean samples = DrmRules.sampleEncryption(method);
    boolean whole = s.encrypted() && !samples;

    String range = s.byteRange() == null ? null : s.byteRange().httpRange();
    Response resp;
    try {
      resp = fetcher.get(s.resolvedUri(), range, MAX_SEGMENT_BYTES);
      ctx.response = resp;
    } catch (FetchException e) {
      findings.add(finding(Severity.ERROR, "SEGMENT_UNREACHABLE", "Could not download segment: " + e.getMessage()
          + ".", uri, null, null));
      return new SegmentReport(s.sequence(), uri, null, null, s.duration(), null, s.encrypted(), null, e.getMessage());
    }
    if (!resp.ok()) {
      findings.add(finding(Severity.ERROR, "SEGMENT_UNREACHABLE", "Segment returned HTTP " + resp.status() + ".",
          uri, null, null));
      return new SegmentReport(s.sequence(), uri, resp.status(), null, s.duration(), null, s.encrypted(), null,
          "HTTP " + resp.status());
    }
    byte[] data = resp.body();
    if (data.length == 0) {
      findings.add(finding(Severity.ERROR, "SEGMENT_EMPTY", "Segment is empty (0 bytes).", uri, null, null));
      return new SegmentReport(s.sequence(), uri, resp.status(), 0L, s.duration(), null, s.encrypted(), null, "empty");
    }
    if (range != null && resp.status() == 200 && data.length > s.byteRange().length()) {
      findings.add(finding(Severity.WARNING, "BYTERANGE_IGNORED", "Server ignored the Range request (returned "
          + "the whole resource with HTTP 200); byte-range playlists need servers that honour Range.", uri, null,
          "RFC 8216 §4.3.2.2"));
    }

    // Bitrate is about bytes on the wire, so measure before decrypting.
    Variant variant = ctx.variant;
    Double bitrateKbps = s.duration() != null && s.duration() > 0 ? data.length * 8.0 / s.duration() / 1000.0 : null;
    if (variant != null && variant.bandwidth() != null && bitrateKbps != null && s.byteRange() == null
        && bitrateKbps * 1000 > variant.bandwidth() * BANDWIDTH_TOLERANCE) {
      findings.add(finding(Severity.WARNING, "BANDWIDTH_EXCEEDED", String.format(
          "Segment bitrate %.0f kbit/s is more than 10%% above the variant's BANDWIDTH %d kbit/s; BANDWIDTH must be "
              + "the peak segment bitrate.", bitrateKbps, variant.bandwidth() / 1000), uri, null, "RFC 8216 §4.3.4.2"));
    }
    if (resp.truncated()) {
      bitrateKbps = null; // it is at least that much, which is no number for the report
    }

    if (notMedia(data, resp.contentType(), uri, findings)) {
      return new SegmentReport(s.sequence(), uri, resp.status(), (long) data.length, s.duration(), bitrateKbps, s.encrypted(), null,
          "not a media segment");
    }
    if (whole && !"AES-128".equals(method)) {
      ctx.addOnce("encrypted", finding(Severity.INFO, "SEGMENT_ENCRYPTED", "Segments are encrypted with " + method
          + " as a whole; what is in them was not checked.", uri, null, null));
      return new SegmentReport(s.sequence(), uri, resp.status(), (long) data.length, s.duration(), bitrateKbps, true, null,
          "encrypted (" + method + "); not decrypted");
    }
    if (whole && s.byteRange() != null) {
      // The CBC chain and padding usually span the whole resource, not each sub-range.
      ctx.addOnce("encrypted-byterange", finding(Severity.INFO, "SEGMENT_ENCRYPTED", "AES-128 segments addressed by "
          + "EXT-X-BYTERANGE were not decrypted; media checks were skipped for them.", uri, null, null));
      return new SegmentReport(s.sequence(), uri, resp.status(), (long) data.length, s.duration(), bitrateKbps,
          true, null, "encrypted (AES-128 byte range); not decrypted");
    }
    if (s.map() != null && s.map().encrypted() && !DrmRules.sampleEncryption(s.map().key().method())) {
      ctx.addOnce("encrypted-init", finding(Severity.INFO, "SEGMENT_ENCRYPTED", "The EXT-X-MAP init section is "
          + "encrypted; media checks were skipped for segments that use it.", uri, s.map().line(), null));
      return new SegmentReport(s.sequence(), uri, resp.status(), (long) data.length, s.duration(), bitrateKbps,
          s.encrypted(), null, "encrypted init section; not probed");
    }
    if (whole) {
      byte[] clear = decrypt(s, data, !resp.truncated(), ctx);
      if (clear == null) {
        return new SegmentReport(s.sequence(), uri, resp.status(), (long) data.length, s.duration(), bitrateKbps,
            true, null, "encrypted (AES-128); could not decrypt");
      }
      data = clear;
    }
    if (whole && notMedia(data, resp.contentType(), uri, findings)) {
      return new SegmentReport(s.sequence(), uri, resp.status(), (long) resp.body().length, s.duration(), bitrateKbps, s.encrypted(), null,
          "not a media segment");
    }

    InitSection map = s.map();
    byte[] init = null;
    if (map != null && map.resolvedUri() != null) {
      init = ctx.initCache.computeIfAbsent(map.resolvedUri() + "#" + (map.byteRange() == null ? "" : map.byteRange().raw()),
          k -> {
            byte[] fetched = fetchInit(map, findings);
            return fetched == null ? NO_INIT : fetched; // cache failures too, so they're reported once
          });
      if (init == NO_INIT) {
        init = null;
      }
    }
    if (isWebVtt(s, data)) {
      WebVtt.Cues cues = checkWebVtt(data, init, uri, findings);
      return new SegmentReport(s.sequence(), uri, resp.status(), (long) resp.body().length, s.duration(), bitrateKbps,
          s.encrypted(), null, null).with(cues);
    }
    Container container = null;
    // The end of a very large segment wasn't loaded, which must not look like a mistake.
    boolean complete = !resp.truncated();
    Protection protection = null;
    if (map == null && looksLikeTs(s, data)) {
      byte[] packets = complete ? data : Arrays.copyOf(data, data.length - data.length % 188);
      container = checkTsStructure(packets, uri, !tooLong(s.byteRange(), data), findings) ? Container.TS : null;
      protection = Protection.ofTs(data);
    } else if (init != null) {
      protection = Protection.ofMp4(init, data);
    }
    if (container == null && complete && !tooLong(s.byteRange(), data) && !(init != null && tooLong(map.byteRange(), init))) {
      container = structure(s, data, init, uri, ctx);
    }
    if (protection != null) {
      findings.addAll(DrmRules.media(s, protection, uri));
    }
    if (samples && (protection == null || !protection.clear())) {
      ctx.addOnce("encrypted", finding(Severity.INFO, "SEGMENT_ENCRYPTED", "Samples are encrypted with " + method
          + ". Timing, codecs and key IDs were checked without the key; picture and sound were not.", uri, null, null));
    }

    ProbeResult probe = null;
    Content content = null;
    String error = null;
    if (ffprobe != null) {
      Path tmp = null;
      try {
        tmp = Files.createTempFile("hls-analyzer-segment", suffix(s));
        if (init != null) {
          Files.write(tmp, init);
          Files.write(tmp, data, StandardOpenOption.APPEND);
        } else {
          Files.write(tmp, data);
        }
        probe = ffprobe.probe(tmp);
        Mp4File.Entry dolbyVision = init == null ? null : Mp4File.init(init).tracks.stream().flatMap(t -> t.entries.stream())
            .filter(e -> e.format().equals("dvh1") || e.format().equals("dvhe")).findFirst().orElse(null);
        if (dolbyVision != null) {
          probe = probe.dolbyVision(dolbyVision.width(), dolbyVision.height());
        }
        if (!complete) {
          probe = probe.lasting(null);
        } else if (init != null && protection != null && !protection.clear()) {
          // ffprobe looks for frames in encrypted sound, and finds some that aren't there or loses others.
          Mp4File header = Mp4File.init(init);
          Double seconds = new Mp4File(data, header).seconds(header);
          probe = seconds == null ? probe : probe.lasting(seconds);
        }
        compare(s, variant, probe, init, data, uri, findings);
        if (ctx.independent && !probe.ofType("video").isEmpty()
            && Boolean.FALSE.equals(startsWithKeyFrame(probe, protection, tmp))) {
          findings.add(finding(Severity.ERROR, "INDEPENDENT_SEGMENT_NO_KEYFRAME", "EXT-X-INDEPENDENT-SEGMENTS is "
              + "declared, but this segment does not start with a video key frame, so it can't be decoded on its own.",
              uri, null, "RFC 8216 §4.3.5.1"));
        }
        boolean locked = protection == null ? samples : !protection.clear() && (samples || sealed(protection));
        if (ffmpeg != null && !locked) {
          content = decode(tmp, probe, uri, findings);
        }
        if (kept != null && variant != null && !locked && !probe.ofType("video").isEmpty()) {
          kept.keep(ctx.media.uri(), s.sequence(), tmp);
        }
      } catch (Ffprobe.ProbeException e) {
        error = e.getMessage();
        if (samples) {
          error = "encrypted (" + method + "); ffprobe could not read it";
        } else {
          findings.add(finding(Severity.WARNING, "PROBE_FAILED", unsupported(e.getMessage()), uri, null, null));
        }
      } catch (IOException e) {
        error = e.getMessage();
      } finally {
        if (tmp != null) {
          try {
            Files.deleteIfExists(tmp);
          } catch (IOException ignored) {
            // best effort
          }
        }
      }
    }
    SegmentReport report = new SegmentReport(s.sequence(), uri, resp.status(), (long) resp.body().length, s.duration(),
        bitrateKbps, s.encrypted(), probe, error).with(content).with(captions(init, data, protection, samples)).with(container)
        .with(init != null ? Maker.ofMp4(init) : Maker.ofTs(data));
    Set<String> formats = protection == null ? Set.of() : Mp4Samples.formats(init);
    if (formats.contains("stpp")) {
      report = report.withText("stpp", samples ? null : Imsc.check(init, data, uri, findings));
    } else if (formats.contains("wvtt")) {
      report = report.withText("wvtt", null);
      findings.add(finding(Severity.WARNING, "WEBVTT_IN_MP4", "These subtitles are WebVTT inside of MP4. In HLS, WebVTT is always a text file, and only IMSC is in "
          + "MP4, so players don't have to know this and can show nothing.", uri, null, "RFC 8216 §3.5"));
    }
    return protection != null && sealed(protection) ? report.with(protection) : report;
  }

  private static boolean notMedia(byte[] data, String contentType, String uri, List<Finding> findings) {
    List<Finding> page = Container.notMedia(data, contentType, uri);
    findings.addAll(page);
    return !page.isEmpty();
  }

  /** The server ignored the range and sent the whole file, which is reported already. */
  private static boolean tooLong(ByteRange range, byte[] data) {
    return range != null && data.length > range.length();
  }

  /** Checks the boxes of fMP4, or the frames of packed audio. Null when it is neither. */
  private Container structure(MediaSegment s, byte[] data, byte[] init, String uri, Context ctx) {
    InitSection map = s.map();
    if (map == null) {
      if (Container.looksLikeMp4(data)) {
        ctx.addOnce("no-map", finding(Severity.ERROR, "FMP4_WITHOUT_MAP", "The segment is fragmented MP4, but the playlist has no EXT-X-MAP "
            + "for it. Players need the initialization section to decode it.", uri, null, "RFC 8216 §3.3"));
        return null;
      }
      if (!PackedAudio.looksLike(data)) {
        return null;
      }
      ctx.findings.addAll(PackedAudio.check(data, uri));
      return Container.AUDIO;
    }
    if (init == null || !Container.looksLikeMp4(init) && !Container.looksLikeMp4(data)) {
      return null; // MPEG-TS can have an initialization section, too
    }
    String source = map.resolvedUri().toString();
    String key = source + "#" + (map.byteRange() == null ? "" : map.byteRange().raw());
    Mp4File header = ctx.initFiles.get(key);
    boolean first = header == null;
    if (first) {
      header = Mp4File.init(init);
      ctx.initFiles.put(key, header);
      ctx.findings.addAll(Mp4Rules.init(header, source));
    }
    Mp4File file = new Mp4File(data, header);
    ctx.findings.addAll(Mp4Rules.segment(header, file, uri));
    if (cmaf || CmafRules.brand(header) != null) {
      if (first) {
        ctx.findings.addAll(CmafRules.init(header, source));
      }
      ctx.findings.addAll(CmafRules.segment(header, file, uri));
    }
    return Container.ofMp4(header, file);
  }

  /**
   * The closed captions of the pictures, or null when that can't be known. DRM leaves them readable in most streams, but
   * where it doesn't, they only seem to be missing.
   */
  private static Captions captions(byte[] init, byte[] data, Protection protection, boolean samples) {
    if (protection == null || protection.tracks().stream().noneMatch(t -> t.type().equals("video"))) {
      return null;
    }
    Captions found = init == null ? Captions.ofTs(data) : Captions.ofMp4(init, data);
    boolean locked = !protection.clear() && (samples || sealed(protection));
    return found != null && locked && !found.present() ? null : found;
  }

  /** Whether the file itself says something about encryption. */
  private static boolean sealed(Protection p) {
    return p.encrypted() || !p.drm().isEmpty() || p.tracks().stream().anyMatch(t -> t.scheme() != null);
  }

  /** Null when ffmpeg can't. Then nothing is known about the picture and the sound. */
  private Content decode(Path file, ProbeResult probe, String uri, List<Finding> findings) {
    String problem;
    try {
      Content c = ffmpeg.look(file, probe);
      boolean nothing = c != null && (c.frames() == null && !probe.ofType("video").isEmpty()
          || c.silent() == null && !probe.ofType("audio").isEmpty());
      if (!nothing) {
        return c;
      }
      problem = c.firstError() == null ? "it got nothing out of it" : c.firstError();
    } catch (Ffprobe.ProbeException e) {
      problem = e.getMessage();
    }
    findings.add(finding(Severity.INFO, "SEGMENT_NOT_DECODED", "ffmpeg could not decode this segment (" + problem
        + "), so picture and sound were not checked.", uri, null, null));
    return null;
  }

  /** Frames that are encrypted or in a format that ffprobe doesn't know can't be decoded, but their container says which are key frames. */
  private Boolean startsWithKeyFrame(ProbeResult probe, Protection protection, Path file) throws Ffprobe.ProbeException {
    String codec = probe.ofType("video").get(0).codec();
    boolean unknown = codec == null || codec.equals("unknown") || codec.equals("none");
    if (unknown || protection != null && !protection.clear() && protection.tracks().stream().anyMatch(t -> t.scheme() != null)) {
      return probe.keyFrames() == null ? null : (Boolean) probe.keyFrames().atStart();
    }
    return ffprobe.firstVideoFrameIsKey(file);
  }

  // ---------------------------------------------------------------- AES-128 (RFC 8216 §5.2)

  /** Decrypts an AES-128 segment; returns null (after recording why) when it can't. */
  private byte[] decrypt(MediaSegment s, byte[] data, boolean complete, Context ctx) {
    Key key = s.key();
    String uri = s.resolvedUri().toString();
    URI keyUri = Uris.resolve(ctx.media.uri(), key.uri());
    String scheme = keyUri == null || keyUri.getScheme() == null ? "" : keyUri.getScheme().toLowerCase(Locale.ROOT);
    if (!scheme.equals("http") && !scheme.equals("https") && !scheme.equals("file")) {
      ctx.addOnce("key-scheme", finding(Severity.INFO, "KEY_NOT_FETCHED", "AES-128 key URI uses the '" + scheme
          + "' scheme; encrypted segments were not checked.", uri, key.line(), null));
      return null;
    }
    byte[] k = ctx.keyCache.computeIfAbsent(keyUri.toString(), u -> fetchKey(keyUri, key, ctx));
    if (k == null || k.length != 16) {
      return null;
    }
    byte[] clear = decrypt(s, data, k, complete);
    if (clear == null) {
      ctx.findings.add(finding(Severity.ERROR, "DECRYPTION_FAILED", "Could not decrypt the segment with its AES-128 key "
          + "and IV (wrong key, wrong IV or bad padding).", uri, null, "RFC 8216 §5.2"));
    }
    return clear;
  }

  /** Null when the key, the IV or the padding is wrong. */
  static byte[] decrypt(MediaSegment s, byte[] data, byte[] k) {
    return decrypt(s, data, k, true);
  }

  /** @param complete whether all of the segment is there. The padding is at its end. */
  private static byte[] decrypt(MediaSegment s, byte[] data, byte[] k, boolean complete) {
    Key key = s.key();
    try {
      Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
      cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k, "AES"), new IvParameterSpec(iv(key, s.sequence())));
      return complete ? cipher.doFinal(data) : cipher.update(data);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      return null;
    }
  }

  private byte[] fetchKey(URI keyUri, Key key, Context ctx) {
    String src = keyUri.toString();
    try {
      Response r = fetcher.get(keyUri, null, 4096);
      if (r.status() == 401 || r.status() == 403) {
        ctx.addOnce("key-auth", finding(Severity.WARNING, "KEY_NOT_AUTHORIZED", "The key server returned HTTP "
            + r.status() + " (it probably needs credentials); encrypted segments were not checked.", src, null, null));
        return new byte[0];
      }
      if (!r.ok()) {
        ctx.findings.add(finding(Severity.ERROR, "KEY_UNREACHABLE", "AES-128 key returned HTTP " + r.status() + ".",
            src, null, "RFC 8216 §5.2"));
        return new byte[0];
      }
      if (r.body().length != 16) {
        ctx.findings.add(finding(Severity.ERROR, "KEY_WRONG_LENGTH", "An AES-128 key file must be exactly 16 bytes; "
            + "this one is " + (r.truncated() ? "more than " + r.body().length : String.valueOf(r.body().length))
            + ".", src, null, "RFC 8216 §5.2"));
        return new byte[0];
      }
      ctx.findings.addAll(SecurityValidator.response(r, fetcher.now(), fetcher.sentOwnHeaders(r)));
      ctx.findings.addAll(SecurityValidator.key(r, fetcher.sentOwnHeaders(r)));
      return r.body();
    } catch (FetchException e) {
      ctx.findings.add(finding(Severity.ERROR, "KEY_UNREACHABLE", "Could not download the AES-128 key: "
          + e.getMessage() + ".", src, null, "RFC 8216 §5.2"));
      return new byte[0];
    }
  }

  /** The IV attribute, or the media sequence number as a 16-byte big-endian value (RFC 8216 §5.2). */
  static byte[] iv(Key key, long sequence) {
    String hex = key.attributes().getOrNull("IV");
    byte[] out = new byte[16];
    if (hex != null && hex.length() == 34 && (hex.startsWith("0x") || hex.startsWith("0X"))) {
      byte[] raw = new BigInteger(hex.substring(2), 16).toByteArray();
      int copy = Math.min(raw.length, 16);
      System.arraycopy(raw, raw.length - copy, out, 16 - copy, copy);
      return out;
    }
    for (int i = 15; i >= 8; i--) {
      out[i] = (byte) (sequence & 0xFF);
      sequence >>>= 8;
    }
    return out;
  }

  // ---------------------------------------------------------------- WebVTT (RFC 8216 §3.5)

  static boolean isWebVtt(MediaSegment s, byte[] data) {
    String path = s.resolvedUri().getPath() == null ? "" : s.resolvedUri().getPath().toLowerCase(Locale.ROOT);
    if (path.endsWith(".vtt") || path.endsWith(".webvtt")) {
      return true;
    }
    return WebVtt.startsWithHeader(data);
  }

  /** Returns the cues, or null when there are none. */
  static WebVtt.Cues checkWebVtt(byte[] data, byte[] init, String uri, List<Finding> findings) {
    WebVtt v = WebVtt.parse(data, init != null && !WebVtt.startsWithHeader(data) ? init : null);
    if (!v.hasHeader()) {
      findings.add(finding(Severity.ERROR, "WEBVTT_INVALID", "Subtitle segment does not start with 'WEBVTT'.", uri,
          null, "RFC 8216 §3.5"));
      return null;
    }
    if (!v.utf8()) {
      findings.add(finding(Severity.ERROR, "WEBVTT_NOT_UTF8", "Subtitle segment isn't valid UTF-8, so players show wrong "
          + "characters.", uri, null, "WebVTT §4.1"));
    }
    if (!v.hasMap()) {
      findings.add(finding(Severity.WARNING, "WEBVTT_NO_TIMESTAMP_MAP", "WebVTT segment has no X-TIMESTAMP-MAP "
          + "header, so cue times can't be aligned with the audio and video timestamps.", uri, null, "RFC 8216 §3.5"));
    } else if (v.mapProblem() != null) {
      findings.add(finding(Severity.ERROR, "WEBVTT_TIMESTAMP_MAP_INVALID", "Players can't use X-TIMESTAMP-MAP: " + v.mapProblem()
          + ".", uri, null, "RFC 8216 §3.5"));
    }
    if (v.cueProblem() != null) {
      findings.add(finding(Severity.ERROR, "WEBVTT_CUE_INVALID", v.cueProblem() + (v.wrongCues() > 1 ? ", and "
          + (v.wrongCues() - 1) + " more are wrong" : "") + ". Players leave such subtitles out.", uri, null, "WebVTT §4.1"));
    }
    return v.cues();
  }

  // ---------------------------------------------------------------- media checks

  private byte[] fetchInit(InitSection map, List<Finding> findings) {
    URI u = map.resolvedUri();
    try {
      Response r = fetcher.get(u, map.byteRange() == null ? null : map.byteRange().httpRange(), MAX_SEGMENT_BYTES);
      if (!r.ok() || r.body().length == 0) {
        findings.add(finding(Severity.ERROR, "INIT_SEGMENT_UNREACHABLE", "EXT-X-MAP init section returned HTTP "
            + r.status() + (r.body().length == 0 ? " with no data" : "") + ".", u.toString(), null, "RFC 8216 §4.3.2.5"));
        return null;
      }
      return r.body();
    } catch (FetchException e) {
      findings.add(finding(Severity.ERROR, "INIT_SEGMENT_UNREACHABLE", "Could not download EXT-X-MAP init section: "
          + e.getMessage() + ".", u.toString(), null, "RFC 8216 §4.3.2.5"));
      return null;
    }
  }

  /**
   * RFC 8216 §3.2: an MPEG-TS segment without EXT-X-MAP MUST contain a PAT and PMT, and its first two
   * packets SHOULD be the PAT and PMT. Packets are 188 bytes, each starting with sync byte 0x47.
   *
   * @return false when it isn't MPEG-TS
   */
  static boolean checkTsStructure(byte[] data, String uri, List<Finding> findings) {
    return checkTsStructure(data, uri, true, findings);
  }

  /** @param one false when it is more than one segment, which don't have to continue each other */
  private static boolean checkTsStructure(byte[] data, String uri, boolean one, List<Finding> findings) {
    if (data.length < 188 || data[0] != 0x47 || (data.length >= 376 && data[188] != 0x47)) {
      findings.add(finding(Severity.ERROR, "TS_SYNC_LOST", "Segment does not look like MPEG-TS: packets must be 188 "
          + "bytes, each starting with sync byte 0x47.", uri, null, "RFC 8216 §3.2"));
      return false;
    }
    boolean hasPat = false;
    for (int off = 0; off + 188 <= data.length; off += 188) {
      if (data[off] == 0x47 && pid(data, off) == 0) {
        hasPat = true;
        break;
      }
    }
    if (!hasPat) {
      findings.add(finding(Severity.ERROR, "TS_NO_PAT", "Segment contains no PAT (PID 0); every MPEG-TS segment "
          + "without EXT-X-MAP must carry a PAT and PMT.", uri, null, "RFC 8216 §3.2"));
      return true;
    }
    int first = pid(data, 0);
    if (first != 0) {
      findings.add(finding(Severity.WARNING, "TS_PAT_NOT_FIRST", String.format("The first TS packet is PID 0x%04X%s, "
          + "not the PAT; the first two packets should be the PAT and PMT so the segment can be decoded on its own.",
          first, pidName(first)), uri, null, "RFC 8216 §3.2"));
    }
    if (one) {
      findings.addAll(TsRules.check(data, uri));
    }
    return true;
  }

  private static int pid(byte[] data, int offset) {
    return ((data[offset + 1] & 0x1F) << 8) | (data[offset + 2] & 0xFF);
  }

  private static String pidName(int pid) {
    return switch (pid) {
      case 0x0001 -> " (CAT)";
      case 0x0011 -> " (SDT)";
      case 0x0012 -> " (EIT)";
      case 0x1FFF -> " (null packet)";
      default -> "";
    };
  }

  private static void compare(MediaSegment s, Variant variant, ProbeResult probe, byte[] init, byte[] data, String uri, List<Finding> findings) {
    Double media = mediaDuration(s, probe);
    // The duration of a file with nothing but subtitles is the end of its last text.
    boolean plays = !probe.ofType("video").isEmpty() || !probe.ofType("audio").isEmpty();
    if (plays && s.duration() != null && media != null && s.duration() > 0) {
      double diff = Math.abs(media - s.duration());
      if (diff > Math.max(0.5, s.duration() * 0.1)) {
        findings.add(finding(Severity.WARNING, "SEGMENT_DURATION_MISMATCH", String.format(
            "EXTINF says %.3fs but the media lasts %.3fs.", s.duration(), media), uri, null,
            "RFC 8216 §4.3.2.1"));
      }
    }
    Double av = probe.avOffset();
    if (av != null && Math.abs(av) > AV_OFFSET_LIMIT) {
      findings.add(finding(Severity.WARNING, "AV_START_OFFSET", String.format(
          "Audio starts %.3fs %s video in this segment; players may stall at the gap or play out of sync.",
          Math.abs(av), av > 0 ? "after" : "before"), uri, null, null));
    }
    if (variant == null) {
      return;
    }
    List<String> declared = variant.codecs();
    if (!declared.isEmpty()) {
      for (ProbeResult.StreamInfo st : probe.streams()) {
        if (("video".equals(st.type()) || "audio".equals(st.type())) && st.codec() != null
            && CodecFamilies.known(st.codec()) && !CodecFamilies.declared(st.codec(), declared)) {
          findings.add(finding(Severity.WARNING, "CODECS_MISMATCH", "Segment contains " + st.codec() + " " + st.type()
              + " but the variant's CODECS (" + String.join(",", declared) + ") does not declare it.", uri, null,
              "RFC 8216 §4.3.4.2"));
        }
      }
    }
    int[] res = variant.resolution();
    if (res != null) {
      probe.ofType("video").stream()
          .filter(v -> v.width() != null && v.height() != null && v.width() > 0 && v.height() > 0)
          .findFirst().ifPresent(v -> {
        if ((v.width() != res[0] || v.height() != res[1])
            && !(Lcevc.enlarges(v.width(), v.height(), res[0], res[1]) && Lcevc.in(init, data))) {
          findings.add(finding(Severity.WARNING, "RESOLUTION_MISMATCH", "Variant declares RESOLUTION=" + res[0] + "x"
              + res[1] + " but the video is " + v.width() + "x" + v.height() + ".", uri, null, "RFC 8216 §4.3.4.2"));
        }
      });
    }
  }

  /**
   * How long the segment's media lasts. Packet timing comes first: ffprobe's container duration is
   * a bitrate estimate for raw (packed) audio, and in MPEG-TS it also spans data streams such as
   * timed ID3, whose timestamps can be far from the media's. Without packet timing, fragmented MP4
   * reports the fragment's end time (its decode time offset plus its length) as "duration", so the
   * start time is subtracted; for MPEG-TS the container duration is used as is.
   */
  static Double mediaDuration(MediaSegment s, ProbeResult probe) {
    if (probe.mediaDuration() != null) {
      return probe.mediaDuration();
    }
    Double d = probe.duration();
    if (d == null) {
      return null;
    }
    Double start = probe.startTime();
    if (s.map() != null && start != null && start > 0 && d > start) {
      return d - start;
    }
    return d;
  }

  /** MPEG-TS by extension, or by content when the URI has no telling extension. */
  private static boolean looksLikeTs(MediaSegment s, byte[] data) {
    String path = s.resolvedUri().getPath() == null ? "" : s.resolvedUri().getPath().toLowerCase(Locale.ROOT);
    if (path.endsWith(".ts")) {
      return true;
    }
    boolean otherKnown = path.endsWith(".mp4") || path.endsWith(".m4s") || path.endsWith(".aac")
        || path.endsWith(".mp3") || path.endsWith(".ac3") || path.endsWith(".ec3") || path.endsWith(".m4a")
        || path.endsWith(".cmfv") || path.endsWith(".cmfa");
    return !otherKnown && data.length >= 376 && data[0] == 0x47 && data[188] == 0x47;
  }

  private static String suffix(MediaSegment s) {
    String path = s.resolvedUri().getPath();
    if (path != null) {
      int dot = path.lastIndexOf('.');
      // Letters and digits only: this becomes part of a file name.
      if (dot >= 0 && path.substring(dot).matches("\\.[A-Za-z0-9]{1,5}")) {
        return path.substring(dot);
      }
    }
    return ".seg";
  }

  private static Finding finding(Severity severity, String code, String message, String source, Integer line,
                                 String reference) {
    return new Finding(severity, code, message, source, line, reference);
  }

  private static final Pattern OTHER_FORMAT = Pattern.compile("\\[(\\w[\\w,]*)(?: @ [^\\]]*)?] Format not on whitelist");

  /** FFmpeg names the format when it isn't one of those that are allowed. */
  static String unsupported(String error) {
    Matcher m = OTHER_FORMAT.matcher(String.valueOf(error));
    if (!m.find()) {
      return "ffprobe could not read the segment: " + error + ".";
    }
    String format = switch (m.group(1)) {
      case "mpeg" -> "an MPEG program stream";
      case "flv" -> "FLV";
      case "avi" -> "AVI";
      case "ogg" -> "Ogg";
      case "wav" -> "WAV";
      default -> "\"" + m.group(1) + "\"";
    };
    return "The segment looks like " + format + " to FFmpeg. HLS has MPEG-TS, fragmented MP4, packed audio and WebVTT, so players "
        + "can't be expected to play it.";
  }
}
