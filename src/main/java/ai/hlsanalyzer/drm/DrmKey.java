package ai.hlsanalyzer.drm;

import ai.hlsanalyzer.playlist.Key;

/**
 * What an EXT-X-KEY or EXT-X-SESSION-KEY tag tells a DRM system.
 *
 * @param key     the tag
 * @param system  the system that its KEYFORMAT stands for, or null
 * @param data    what its URI contains, or null when it is an address, can't be read, or isn't from a known system
 * @param problem why the data in the URI can't be read, as the end of a sentence that starts with "it", or null
 * @param keyId   the KEYID attribute that packagers add for Widevine, or null
 */
public record DrmKey(Key key, DrmSystem system, DrmData data, String problem, String keyId) {

  public static DrmKey of(Key key) {
    DrmSystem system = DrmSystem.byKeyFormat(key.attributes().getOrNull("KEYFORMAT"));
    String uri = key.uri();
    DrmData data = null;
    String problem = null;
    if ((system == DrmSystem.WIDEVINE || system == DrmSystem.PLAYREADY) && uri != null
        && !"com.widevine".equals(key.attributes().getOrNull("KEYFORMAT"))) {
      try {
        byte[] bytes = embedded(uri);
        data = bytes == null ? null : DrmData.read(bytes);
        if (data != null && !data.is(system)) {
          problem = "is for " + data.system() + ", not for " + system.label();
          data = null;
        }
      } catch (DrmData.Unreadable e) {
        problem = e.getMessage();
      }
    }
    return new DrmKey(key, system, data, problem, keyId(key.attributes().getOrNull("KEYID")));
  }

  /** The bytes in a {@code data:} URI, or null when it is another kind of URI. */
  static byte[] embedded(String uri) throws DrmData.Unreadable {
    if (uri.length() < 5 || !uri.substring(0, 5).equalsIgnoreCase("data:")) {
      return null;
    }
    int comma = uri.indexOf(',');
    if (comma < 0 || !uri.substring(0, comma).toLowerCase(java.util.Locale.ROOT).endsWith(";base64")) {
      throw new DrmData.Unreadable("is a data: URI without ;base64, before its data");
    }
    byte[] bytes = Bytes.base64(decoded(uri.substring(comma + 1)));
    if (bytes == null) {
      throw new DrmData.Unreadable("isn't valid Base64");
    }
    return bytes;
  }

  /** Without percent-encoding: {@code %2B} and {@code %2b} are a plus sign. */
  private static String decoded(String s) {
    if (s.indexOf('%') < 0) {
      return s;
    }
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      byte[] b = s.charAt(i) == '%' && i + 2 < s.length() ? Bytes.hex(s.substring(i + 1, i + 3)) : null;
      out.append(b == null ? s.charAt(i) : (char) (b[0] & 0xFF));
      i += b == null ? 0 : 2;
    }
    return out.toString();
  }

  /** 0x302F80DD… as an identifier, or null when it isn't one. */
  private static String keyId(String value) {
    byte[] b = value == null || value.length() != 34 || !value.startsWith("0x") && !value.startsWith("0X") ? null
        : Bytes.hex(value.substring(2));
    return b == null ? null : Bytes.uuid(b, 0);
  }
}
