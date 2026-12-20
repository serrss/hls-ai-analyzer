package ai.hlsanalyzer.drm;

import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What a DRM system is told about the keys of a stream: a {@code pssh} box, or a PlayReady Object. It names the keys, and
 * never contains them.
 *
 * @param system     the DRM system
 * @param systemId   its SystemID
 * @param format     what it was read from, such as {@code pssh box, version 1}
 * @param keyIds     the identifiers of the keys, in the order of their bytes in the media
 * @param scheme     the encryption it expects: {@code cenc} or {@code cbcs}, for example, or null when it doesn't say
 * @param provider   who runs the license service (Widevine), or null
 * @param contentId  the name of the content (Widevine), or null
 * @param licenseUrl the license server (PlayReady), or null
 * @param rotates    the keys change during the stream, so these identifiers are not those of the media
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DrmData(String system, String systemId, String format, List<String> keyIds, String scheme, String provider,
                      String contentId, String licenseUrl, @JsonIgnore boolean rotates) {

  /** Larger ones aren't read. PlayReady allows 15 KB. */
  private static final int MAX_BYTES = 64 * 1024;
  private static final int MAX_KEYS = 256;
  private static final int PSSH_HEADER = 28;

  /** The data can't be read; the message says why, as the end of a sentence that starts with "it". */
  public static final class Unreadable extends Exception {
    Unreadable(String message) {
      super(message);
    }
  }

  DrmData redacted() {
    return new DrmData(system, systemId, format, keyIds, scheme, provider, contentId, Secrets.redact(licenseUrl), rotates);
  }

  boolean is(DrmSystem s) {
    return s.id().equals(systemId);
  }

  /** Reads a {@code pssh} box or a PlayReady Object. */
  public static DrmData read(byte[] b) throws Unreadable {
    limit(b);
    if (b.length >= 8 && Bytes.fourCc(b, 4).equals("pssh")) {
      return pssh(b);
    }
    if (b.length >= 10 && Bytes.u32le(b, 0) == b.length) {
      return playReady(b, 0, "PlayReady Object");
    }
    throw new Unreadable(b.length == 0 ? "is empty" : "is neither a pssh box nor a PlayReady Object");
  }

  private static void limit(byte[] b) throws Unreadable {
    if (b.length > MAX_BYTES) {
      throw new Unreadable("is longer than " + MAX_BYTES / 1024 + " KB");
    }
  }

  /** Reads one box, with its size and type. */
  static DrmData pssh(byte[] b) throws Unreadable {
    limit(b);
    long size = Bytes.u32(b, 0);
    if (size != b.length) {
      throw new Unreadable("is a pssh box of " + size + " bytes, but has " + b.length);
    }
    if (b.length < PSSH_HEADER + 4) {
      throw new Unreadable("is a pssh box that ends too early");
    }
    int version = b[8] & 0xFF;
    String id = Bytes.uuid(b, 12);
    int at = PSSH_HEADER;
    List<String> keys = new ArrayList<>();
    if (version > 0) {
      long count = Bytes.u32(b, at);
      at += 4;
      if (count * 16 > b.length - at - 4) {
        throw new Unreadable("is a pssh box that announces " + count + " key IDs, which don't fit into it");
      }
      for (int i = 0; i < count; i++, at += 16) {
        if (keys.size() < MAX_KEYS) {
          keys.add(Bytes.uuid(b, at));
        }
      }
    }
    long data = Bytes.u32(b, at);
    at += 4;
    if (data != b.length - at) {
      throw new Unreadable("is a pssh box that announces " + data + " bytes of data, but has " + (b.length - at));
    }
    String format = "pssh box, version " + version;
    DrmSystem system = DrmSystem.byId(id);
    if (system == DrmSystem.WIDEVINE) {
      return widevine(b, at, format, keys);
    }
    if (system == DrmSystem.PLAYREADY && data > 0) {
      DrmData d = playReady(b, at, format);
      Set<String> all = new LinkedHashSet<>(keys);
      all.addAll(d.keyIds);
      return new DrmData(d.system, d.systemId, d.format, List.copyOf(all), d.scheme, null, null, d.licenseUrl, d.rotates);
    }
    return new DrmData(system == null ? id : system.label(), id, format, List.copyOf(keys), null, null, null, null, false);
  }

  /** WidevinePsshData is a protocol buffer: each field is a number with its type, then the value. */
  private static DrmData widevine(byte[] b, int from, String format, List<String> listed) throws Unreadable {
    List<String> keys = new ArrayList<>(listed);
    String provider = null;
    String content = null;
    String scheme = null;
    boolean rotates = false;
    int[] at = {from};
    while (at[0] < b.length) {
      long tag = number(b, at);
      int field = (int) (tag >>> 3);
      int type = (int) (tag & 7);
      if (type == 0) {
        long value = number(b, at);
        if (field == 9 && value != 0) {
          scheme = fourCc(value);
        }
        rotates |= field == 7;
      } else if (type == 2) {
        long length = number(b, at);
        if (length < 0 || length > b.length - at[0]) {
          throw new Unreadable("has Widevine data that ends too early");
        }
        int end = at[0] + (int) length;
        if (field == 2 && length == 16 && keys.size() < MAX_KEYS) {
          String key = Bytes.uuid(b, at[0]);
          if (!keys.contains(key)) {
            keys.add(key);
          }
        } else if (field == 3) {
          provider = Bytes.text(b, at[0], end);
        } else if (field == 4) {
          String name = Bytes.text(b, at[0], end);
          content = name == null ? "0x" + Bytes.hex(b, at[0], end) : name;
        }
        rotates |= field == 8;
        at[0] = end;
      } else if (type == 5 || type == 1) {
        at[0] += type == 5 ? 4 : 8;
      } else {
        throw new Unreadable("has Widevine data that isn't a protocol buffer");
      }
    }
    if (at[0] != b.length) {
      throw new Unreadable("has Widevine data that ends too early");
    }
    return new DrmData(DrmSystem.WIDEVINE.label(), DrmSystem.WIDEVINE.id(), format, List.copyOf(keys), scheme, provider, content,
        null, rotates);
  }

  private static long number(byte[] b, int[] at) throws Unreadable {
    long value = 0;
    for (int shift = 0; shift < 70; shift += 7) {
      if (at[0] >= b.length) {
        throw new Unreadable("has Widevine data that ends too early");
      }
      int c = b[at[0]++];
      value |= (long) (c & 0x7F) << shift;
      if ((c & 0x80) == 0) {
        return value;
      }
    }
    throw new Unreadable("has Widevine data that isn't a protocol buffer");
  }

  private static String fourCc(long value) {
    byte[] b = {(byte) (value >> 24), (byte) (value >> 16), (byte) (value >> 8), (byte) value};
    return Bytes.fourCc(b, 0);
  }

  /** A PlayReady Object: its length, the number of records, and the records. The first kind holds a header in XML. */
  private static DrmData playReady(byte[] b, int from, String format) throws Unreadable {
    if (b.length - from < 10 || Bytes.u32le(b, from) != b.length - from) {
      throw new Unreadable("has a PlayReady Object with a wrong length");
    }
    int at = from + 6;
    for (int records = Bytes.u16le(b, from + 4); records > 0; records--) {
      if (b.length - at < 4 || Bytes.u16le(b, at + 2) > b.length - at - 4) {
        throw new Unreadable("has a PlayReady Object that ends too early");
      }
      int type = Bytes.u16le(b, at);
      int length = Bytes.u16le(b, at + 2);
      at += 4;
      if (type == 1) {
        StringBuilder xml = new StringBuilder();
        for (int i = at; i + 1 < at + length; i += 2) {
          xml.append((char) Bytes.u16le(b, i));
        }
        return header(xml.toString(), format);
      }
      at += length;
    }
    throw new Unreadable("has a PlayReady Object without a header");
  }

  private static DrmData header(String xml, String format) throws Unreadable {
    if (!xml.contains("<WRMHEADER")) {
      throw new Unreadable("has a PlayReady Object whose header isn't a WRMHEADER");
    }
    List<String> keys = new ArrayList<>();
    String algorithm = null;
    // Up to version 4.0 a key is <KID>…</KID>, later <KID ALGID="…" VALUE="…">.
    for (int at = xml.indexOf("<KID"); at >= 0 && keys.size() < MAX_KEYS; at = xml.indexOf("<KID", at + 4)) {
      int end = xml.indexOf('>', at);
      if (end < 0 || xml.charAt(at + 4) != '>' && xml.charAt(at + 4) > ' ') {
        continue; // KIDS, or an element of the service
      }
      String tag = xml.substring(at, end);
      String value = attribute(tag, "VALUE");
      int close = xml.indexOf("</KID>", end);
      byte[] id = Bytes.base64(value != null ? value : close < 0 ? "" : xml.substring(end + 1, close));
      if (id == null || id.length != 16) {
        throw new Unreadable("has a PlayReady header with a KID that isn't a GUID in Base64");
      }
      keys.add(Bytes.guid(id));
      algorithm = attribute(tag, "ALGID") == null ? algorithm : attribute(tag, "ALGID");
    }
    algorithm = algorithm == null ? element(xml, "ALGID") : algorithm;
    String version = attribute(xml.substring(xml.indexOf("<WRMHEADER")), "version");
    return new DrmData(DrmSystem.PLAYREADY.label(), DrmSystem.PLAYREADY.id(), format + (version == null ? "" : ", header " + version),
        List.copyOf(keys), "AESCTR".equals(algorithm) ? "cenc" : "AESCBC".equals(algorithm) ? "cbcs" : null, null, null,
        element(xml, "LA_URL"), element(xml, "DECRYPTORSETUP") != null);
  }

  private static String element(String xml, String name) {
    int from = xml.indexOf("<" + name + ">");
    int to = from < 0 ? -1 : xml.indexOf("</" + name + ">", from);
    return to < 0 ? null : unescape(xml.substring(from + name.length() + 2, to));
  }

  private static String attribute(String tag, String name) {
    int at = tag.indexOf(" " + name + "=");
    int open = at + name.length() + 2;
    if (at < 0 || open >= tag.length() || tag.charAt(open) != '"' && tag.charAt(open) != '\'') {
      return null;
    }
    int close = tag.indexOf(tag.charAt(open), open + 1);
    return close < 0 ? null : unescape(tag.substring(open + 1, close));
  }

  private static String unescape(String s) {
    return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
  }
}
