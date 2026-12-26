package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.drm.DrmRules;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.ByteRange;
import ai.hlsanalyzer.playlist.InitSection;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Uris;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Loads many segments for the checks that need more than a few: decrypted, when AES-128 encrypts them as a whole. What is wrong with
 * single ones is up to {@link SegmentChecker}. This one only says why it can't go on.
 */
public final class MediaLoader {

  /** Why there is nothing to work with, as the second half of a sentence. */
  public static final class NotReadable extends Exception {
    private static final long serialVersionUID = 1L;

    public NotReadable(String why) {
      super(why);
    }
  }

  /** Of one video or audio segment. */
  public static final long MEDIA = 64L * 1024 * 1024;
  /** Of one subtitle segment. */
  public static final long TEXT = 8L * 1024 * 1024;
  /** A larger initialization section is loaded again each time. */
  private static final int KEEP = 256 * 1024;
  private static final int MAX_KEPT = 200;
  private static final byte[] NONE = new byte[0];

  private final Fetcher fetcher;
  private final long max;
  private final Map<URI, byte[]> keys = new ConcurrentHashMap<>();
  private final Map<String, byte[]> sections = new ConcurrentHashMap<>();

  /** @param max how many bytes a file may have */
  public MediaLoader(Fetcher fetcher, long max) {
    this.fetcher = fetcher;
    this.max = max;
  }

  /** The content of a segment without its initialization section. */
  public byte[] segment(Playlist p, MediaSegment s) throws NotReadable {
    if (s.resolvedUri() == null || s.gap()) {
      throw new NotReadable("a segment is missing");
    }
    if (!s.encrypted()) {
      return load(s.resolvedUri(), s.byteRange());
    }
    String method = s.key().method();
    String format = s.key().attributes().getOrNull("KEYFORMAT");
    if (DrmRules.sampleEncryption(method) || format != null && !format.equals("identity")) {
      throw new NotReadable("it is protected, and only a player with a license can decrypt it");
    }
    if (!"AES-128".equals(method) || s.byteRange() != null) {
      throw new NotReadable("it is encrypted in a way that isn't supported here (" + method + (s.byteRange() != null ? " with EXT-X-BYTERANGE)" : ")"));
    }
    return decrypt(p, s, load(s.resolvedUri(), null));
  }

  /** What belongs before the segment, or nothing when it has no EXT-X-MAP. */
  public byte[] section(MediaSegment s) throws NotReadable {
    InitSection map = s.map();
    if (map == null || map.resolvedUri() == null) {
      return NONE;
    }
    if (map.encrypted() && !DrmRules.sampleEncryption(map.key().method())) {
      throw new NotReadable("its initialization section is encrypted");
    }
    byte[] known = sections.get(name(map));
    if (known == null) {
      known = load(map.resolvedUri(), map.byteRange());
      if (known.length <= KEEP && sections.size() < MAX_KEPT) {
        sections.put(name(map), known);
      }
    }
    return known;
  }

  /** The same for segments that need the same initialization section, and empty without one. */
  public static String sectionOf(MediaSegment s) {
    return s.map() == null || s.map().resolvedUri() == null ? "" : name(s.map());
  }

  private static String name(InitSection map) {
    return map.resolvedUri() + "#" + (map.byteRange() == null ? "" : map.byteRange().raw());
  }

  private byte[] load(URI uri, ByteRange range) throws NotReadable {
    try {
      Response r = fetcher.get(uri, range == null ? null : range.httpRange(), max);
      if (!r.ok()) {
        throw new NotReadable("a file returned HTTP " + r.status());
      }
      if (r.truncated()) {
        throw new NotReadable("a file is larger than " + max / 1024 / 1024 + " MB");
      }
      byte[] data = r.body();
      if (range != null && r.status() == 200 && data.length > range.length() && range.resolvedOffset() != null) { // the server ignored the range
        int from = (int) Math.min(range.resolvedOffset(), data.length);
        return Arrays.copyOfRange(data, from, (int) Math.min(from + range.length(), data.length));
      }
      return data;
    } catch (FetchException e) {
      throw new NotReadable("a file could not be loaded (" + e.getMessage() + ")");
    }
  }

  private byte[] decrypt(Playlist p, MediaSegment s, byte[] data) throws NotReadable {
    Key key = s.key();
    URI uri = Uris.resolve(p.uri(), key.uri());
    if (uri == null || !uri.isAbsolute()) {
      throw new NotReadable("its key has no valid address");
    }
    byte[] k = keys.get(uri);
    if (k == null) {
      k = load(uri, null);
      if (k.length == 16 && keys.size() < MAX_KEPT) {
        keys.put(uri, k);
      }
    }
    try {
      Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
      cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k, "AES"), new IvParameterSpec(SegmentChecker.iv(key, s.sequence())));
      return cipher.doFinal(data);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new NotReadable("it can't be decrypted with its key");
    }
  }
}
