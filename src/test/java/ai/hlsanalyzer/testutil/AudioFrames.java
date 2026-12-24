package ai.hlsanalyzer.testutil;

import static ai.hlsanalyzer.testutil.DrmMedia.ascii;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;

/** Builds packed audio: AAC frames without real sound, and the ID3 tag before them. */
public final class AudioFrames {

  public static final String OWNER = "com.apple.streaming.transportStreamTimestamp";

  private AudioFrames() {}

  /** Frames of 100 bytes with ADTS headers. */
  public static byte[] adts(int frames) {
    byte[] out = new byte[0];
    for (int i = 0; i < frames; i++) {
      out = join(out, hex("FFF14C80 0C9FFC"), new byte[93]);
    }
    return out;
  }

  /** An ID3 tag of version 2.4 with the timestamp of the segment. */
  public static byte[] time(long value) {
    return tag(4, 0, priv(4, OWNER, join(u32(value >> 32), u32(value))));
  }

  public static byte[] tag(int version, int flags, byte[]... parts) {
    byte[] body = join(parts);
    return join(ascii("ID3"), new byte[] {(byte) version, 0, (byte) flags}, synchsafe(body.length), body);
  }

  public static byte[] priv(int version, String owner, byte[] data) {
    return frame(version, "PRIV", join(ascii(owner + "\0"), data));
  }

  public static byte[] frame(int version, String id, byte[] data) {
    return join(ascii(id), version == 4 ? synchsafe(data.length) : u32(data.length), new byte[2], data);
  }

  public static byte[] synchsafe(int v) {
    return new byte[] {(byte) (v >> 21 & 0x7F), (byte) (v >> 14 & 0x7F), (byte) (v >> 7 & 0x7F), (byte) (v & 0x7F)};
  }
}
