package ai.hlsanalyzer.probe;

import java.util.List;

/**
 * LCEVC (MPEG-5 part 2): pictures in another codec at a smaller size, and what a decoder needs to make the larger ones from them.
 * RESOLUTION has the larger size, while ffprobe only sees the smaller one.
 */
final class Lcevc {

  /** T.35 with the country United Kingdom and the provider V-Nova, in the SEI messages of the smaller pictures. */
  private static final byte[] START = {(byte) 0xB4, 0x00, 0x50, 0x00};
  /** The type of an SEI message with T.35 data. */
  private static final int REGISTERED = 4;

  private Lcevc() {}

  /**
   * Whether LCEVC can make pictures of the one size from those of the other. It doubles the width, or the width and the height, up to
   * two times. A size that doesn't divide evenly is rounded up, to an even number for most codecs.
   */
  static boolean enlarges(int width, int height, int toWidth, int toHeight) {
    int w = times(width, toWidth);
    int h = times(height, toHeight);
    return w > 1 && h > 0 && h <= w;
  }

  /** 1, 2 or 4, or 0 when it is none of them. */
  private static int times(int size, int to) {
    for (int n = 1; n <= 4; n *= 2) {
      int smaller = (to + n - 1) / n;
      if (size == smaller || n > 1 && size == smaller + smaller % 2) {
        return n;
      }
    }
    return 0;
  }

  /** @param init the initialization section, or null for MPEG-TS */
  static boolean in(byte[] init, byte[] data) {
    if (init == null) {
      return in(Captions.pictures(data));
    }
    return Mp4File.init(init).tracks.stream().flatMap(t -> t.entries.stream()).anyMatch(e -> e.format().equals("lvc1"))
        || in(Captions.pictures(new Mp4Samples(init, data), data));
  }

  private static boolean in(List<Captions.Picture> pictures) {
    return pictures.stream().anyMatch(p -> in(p.data(), p.from(), p.to()));
  }

  private static boolean in(byte[] b, int from, int to) {
    for (int at = from + 2; at <= to - START.length; at++) {
      if (b[at] == START[0] && b[at + 1] == START[1] && b[at + 2] == START[2] && b[at + 3] == START[3]) {
        int type = at - 2; // before the last byte of the length, which has a byte of 255 for each 255 before it
        while (type > from && b[type] == (byte) 0xFF) {
          type--;
        }
        if (b[type] == REGISTERED) {
          return true;
        }
      }
    }
    return false;
  }
}
