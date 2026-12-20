package ai.hlsanalyzer.drm;

/** The DRM systems that HLS streams commonly name, by their SystemID in {@code pssh} boxes. */
public enum DrmSystem {
  WIDEVINE("Widevine", "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"),
  PLAYREADY("PlayReady", "9a04f079-9840-4286-ab92-e65be0885f95"),
  FAIRPLAY("FairPlay", "94ce86fb-07ff-4f43-adb8-93d2fa968ca2"),
  /** Key IDs alone, for any system (W3C "cenc" Initialization Data Format). */
  COMMON("W3C common", "1077efec-c0b2-4d02-ace3-3c1e52e2fb4b");

  private static final String URN = "urn:uuid:";

  private final String label;
  private final String id;

  DrmSystem(String label, String id) {
    this.label = label;
    this.id = id;
  }

  public String label() {
    return label;
  }

  public String id() {
    return id;
  }

  /** The system with this SystemID, or null. */
  static DrmSystem byId(String uuid) {
    for (DrmSystem s : values()) {
      if (s.id.equalsIgnoreCase(uuid)) {
        return s;
      }
    }
    return null;
  }

  /** The system that a KEYFORMAT stands for, or null when it is none of these. */
  public static DrmSystem byKeyFormat(String format) {
    if (format == null) {
      return null;
    }
    return switch (format) {
      case "com.apple.streamingkeydelivery" -> FAIRPLAY;
      case "com.microsoft.playready" -> PLAYREADY;
      case "com.widevine" -> WIDEVINE;
      default -> format.length() > URN.length() && format.substring(0, URN.length()).equalsIgnoreCase(URN)
          ? byId(format.substring(URN.length())) : null;
    };
  }
}
