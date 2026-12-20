package ai.hlsanalyzer.drm;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.InitSection;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Text;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Says in plain terms what DRM data is in a text or a file, and whether they fit together. For people who debug a stream. */
public final class DrmInspector {

  private static final int MAX_BOXES = 256;

  /**
   * One EXT-X-KEY or EXT-X-SESSION-KEY tag.
   *
   * @param scheme  the encryption that its method means for fMP4, or null
   * @param system  the DRM system, or null when it is the stream's own key or an unknown system
   * @param data    what is in its URI, or null
   * @param problem why the data in its URI can't be read, or null
   */
  public record KeyTag(int line, String tag, String method, String scheme, String system, String keyFormat, String uri,
                       String keyId, DrmData data, String problem) {}

  /**
   * @param keys     the keys in a playlist
   * @param drm      the data of DRM systems outside of a playlist: in the text alone, or in the file
   * @param tracks   the audio and video in the file
   * @param findings what doesn't fit together
   * @param problem  why the text or the file can't be read, as a sentence, or null
   */
  public record Inspection(List<KeyTag> keys, List<DrmData> drm, List<Protection.Track> tracks, List<Finding> findings,
                           String problem) {}

  private DrmInspector() {}

  /**
   * @param text a playlist, key tags from one, or a pssh box or PlayReady Object in Base64 or hexadecimal digits; may be empty
   * @param file an fMP4 initialization section, an MPEG-TS segment, a pssh box or a PlayReady Object; may be null
   */
  public static Inspection inspect(String text, byte[] file) {
    List<KeyTag> keys = new ArrayList<>();
    List<DrmData> drm = new ArrayList<>();
    List<Finding> findings = new ArrayList<>();
    List<Protection.Track> tracks = List.of();
    String problem = null;
    Playlist playlist = null;

    String t = Text.strip(text == null ? "" : text);
    if (t.contains("#EXT")) {
      playlist = playlist(t);
      for (Tag tag : playlist.tags()) {
        if (tag.name().equals("EXT-X-KEY") || tag.name().equals("EXT-X-SESSION-KEY")) {
          keys.add(describe(tag.name(), new Key(tag.attributes(), tag.line())));
        }
      }
      findings.addAll(DrmRules.playlist(playlist));
      problem = keys.isEmpty() ? "There is no EXT-X-KEY in this text." : null;
    } else if (!t.isEmpty()) {
      try {
        drm.addAll(boxes(bytes(t)));
      } catch (DrmData.Unreadable e) {
        problem = "This text " + e.getMessage() + ".";
      }
    }

    if (file != null) {
      Protection media = file.length > 188 && file[0] == 0x47 && file[188] == 0x47 ? Protection.ofTs(file) : Protection.ofMp4(file, null);
      tracks = media.tracks();
      drm.addAll(media.drm());
      if (tracks.isEmpty() && media.drm().isEmpty()) {
        try {
          drm.addAll(boxes(file));
        } catch (DrmData.Unreadable e) {
          problem = "There is no audio, video or DRM data in this file. It should be an initialization section of fMP4, the file "
              + "in EXT-X-MAP, or an MPEG-TS segment.";
        }
      } else if (!keys.isEmpty()) {
        findings.addAll(fit(playlist, media, file[0] == 0x47));
      }
    }
    return new Inspection(List.copyOf(keys), List.copyOf(drm), tracks, List.copyOf(findings), problem);
  }

  /** Key tags alone are completed to a playlist, so that the rules for segments apply to them. */
  private static Playlist playlist(String t) {
    URI uri = URI.create("file:///playlist.m3u8");
    Playlist p = PlaylistParser.parse(t, uri);
    if (p.isMaster() || !p.segments().isEmpty() || p.tags("EXT-X-KEY").isEmpty()) {
      return p;
    }
    return PlaylistParser.parse(t + "\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:1,\nsegment.m4s\n", uri);
  }

  /**
   * The file against the keys of the playlist. It doesn't say which segments it belongs to, so it only has to fit some of them.
   * When it fits none, the last ones count.
   */
  private static List<Finding> fit(Playlist p, Protection media, boolean ts) {
    List<List<Key>> sets = new ArrayList<>();
    if (p.isMaster()) {
      sets.add(p.sessionKeys().stream().filter(k -> !"NONE".equals(k.method())).toList());
    }
    for (MediaSegment s : p.segments()) {
      if (sets.isEmpty() || sets.get(sets.size() - 1) != s.keys()) {
        sets.add(s.keys());
      }
    }
    List<Finding> last = List.of();
    for (List<Key> keys : sets) {
      Key key = keys.isEmpty() ? null : keys.get(keys.size() - 1);
      InitSection map = ts ? null : new InitSection(AttributeList.parse(""), "init.mp4", null, null, 0);
      last = DrmRules.media(new MediaSegment(0, 0, null, null, null, null, null, null, null, false, false, key, map, null, keys),
          media, null);
      if (last.isEmpty()) {
        break;
      }
    }
    return last;
  }

  private static KeyTag describe(String name, Key k) {
    DrmKey d = DrmKey.of(k);
    String uri = k.uri();
    boolean embedded = uri != null && uri.length() > 5 && uri.substring(0, 5).toLowerCase(Locale.ROOT).equals("data:");
    return new KeyTag(k.line(), name, k.method(), DrmRules.scheme(k.method()), d.system() == null ? null : d.system().label(),
        k.attributes().get("KEYFORMAT").orElse("identity"), embedded ? null : uri, d.keyId(), d.data(), d.problem());
  }

  private static byte[] bytes(String t) throws DrmData.Unreadable {
    byte[] embedded = DrmKey.embedded(t);
    if (embedded != null) {
      return embedded;
    }
    StringBuilder compact = new StringBuilder();
    for (int i = 0; i < t.length(); i++) {
      char c = t.charAt(i);
      if (c != ' ' && c != '\n' && c != '\r' && c != '\t' && c != '"') {
        compact.append(c);
      }
    }
    String s = compact.toString();
    byte[] hex = Bytes.hex(s.startsWith("0x") || s.startsWith("0X") ? s.substring(2) : s);
    byte[] out = hex != null ? hex : Bytes.base64(s);
    if (out == null) {
      throw new DrmData.Unreadable("is neither a key tag of a playlist nor Base64");
    }
    return out;
  }

  /** Packagers put the boxes of several systems one after the other. */
  private static List<DrmData> boxes(byte[] b) throws DrmData.Unreadable {
    List<DrmData> out = new ArrayList<>();
    int at = 0;
    while (b.length - at >= 8 && Bytes.fourCc(b, at + 4).equals("pssh")) {
      long size = Bytes.u32(b, at);
      if (size < 8 || size > b.length - at) {
        break; // read() says what is wrong with it
      }
      if (out.size() < MAX_BOXES) {
        out.add(DrmData.pssh(java.util.Arrays.copyOfRange(b, at, at + (int) size)));
      }
      at += (int) size;
    }
    if (at < b.length || out.isEmpty()) {
      out.add(DrmData.read(java.util.Arrays.copyOfRange(b, at, b.length)));
    }
    return out;
  }
}
