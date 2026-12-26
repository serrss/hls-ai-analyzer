package ai.hlsanalyzer.players;

import ai.hlsanalyzer.drm.DrmSystem;
import ai.hlsanalyzer.playlist.Key;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** How segments are encrypted, and who has the key. Two are the same when their names are. */
record Cipher(String label) {

  static final Cipher AES_128 = new Cipher("AES-128");
  static final Cipher AES_256 = new Cipher("AES-256");
  /** The key is a file, as with AES-128. */
  static final Cipher SAMPLE_AES = new Cipher("SAMPLE-AES with an identity key");
  static final Cipher SAMPLE_AES_CTR = new Cipher("SAMPLE-AES-CTR with an identity key");
  static final Cipher CLEAR_KEY = new Cipher("ClearKey");
  static final Cipher WIDEVINE = new Cipher("Widevine");
  static final Cipher FAIRPLAY = new Cipher("FairPlay");
  static final Cipher PLAYREADY = new Cipher("PlayReady");

  private static final Set<Cipher> KNOWN = Set.of(AES_128, AES_256, SAMPLE_AES, SAMPLE_AES_CTR, CLEAR_KEY, WIDEVINE, FAIRPLAY, PLAYREADY);
  /** Real segments have less than ten. */
  private static final int MAX_KEYS = 50;

  /** What the keys for one segment are. Players leave out those that they don't know, so one of them only matters when there is nothing else. */
  static Set<Cipher> of(List<Key> keys) {
    Set<Cipher> known = new LinkedHashSet<>();
    Cipher unknown = null;
    for (Key k : keys.subList(0, Math.min(MAX_KEYS, keys.size()))) {
      Cipher c = of(k);
      if (KNOWN.contains(c)) {
        known.add(c);
      } else if (unknown == null) {
        unknown = c;
      }
    }
    return known.isEmpty() && unknown != null ? Set.of(unknown) : known;
  }

  static Cipher of(Key k) {
    String format = k.attributes().get("KEYFORMAT").orElse("identity");
    DrmSystem system = DrmSystem.byKeyFormat(format);
    if (system == DrmSystem.WIDEVINE) {
      return WIDEVINE;
    } else if (system == DrmSystem.FAIRPLAY) {
      return FAIRPLAY;
    } else if (system == DrmSystem.PLAYREADY) {
      return PLAYREADY;
    } else if (format.equals("org.w3.clearkey")) {
      return CLEAR_KEY;
    } else if (!format.equals("identity")) {
      return new Cipher("the key format " + (format.length() > 40 ? format.substring(0, 40) + "…" : format));
    }
    return switch (String.valueOf(k.method())) {
      case "AES-128" -> AES_128;
      case "AES-256", "AES-256-CTR", "AES-256-GCM" -> AES_256;
      case "SAMPLE-AES" -> SAMPLE_AES;
      case "SAMPLE-AES-CTR" -> SAMPLE_AES_CTR;
      default -> new Cipher("this METHOD of encryption");
    };
  }
}
