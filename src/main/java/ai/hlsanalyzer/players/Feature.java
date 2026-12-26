package ai.hlsanalyzer.players;

/** A part of HLS that not every player knows. */
enum Feature {
  // A player that doesn't know one of these can't play the stream.
  DISCONTINUITY("EXT-X-DISCONTINUITY", null, true),
  BYTE_RANGES("EXT-X-BYTERANGE", null, true),
  SOUND_APART("sound in a playlist of its own", null, true),
  TS_WITH_MAP("EXT-X-MAP with MPEG-TS", null, true),
  TINY_SEGMENTS("a segment shorter than 0.1 seconds", null, true),
  OTHER_LENGTHS("sound in segments of another length than the video", null, true),
  CONTAINER_CHANGES("a change of the container", null, true),
  EMPTY_SDTP("an 'sdtp' box without entries", null, true),
  VARIABLES("EXT-X-DEFINE", null, false),

  // Without one of these, something is missing.
  LIVE_SUBTITLES("several subtitle tracks in a live stream", "viewers don't see them", true),
  LOW_LATENCY("EXT-X-PART", "viewers are further behind the live moment", false),
  STEERING("EXT-X-CONTENT-STEERING", "it doesn't change to another CDN", false),
  INTERSTITIALS("interstitials", "viewers don't see them", false),
  GAPS("EXT-X-GAP", "it asks for files that aren't there", false),
  START("EXT-X-START", "it starts at its usual place", false),
  I_FRAMES("I-frame playlists", "there are no pictures while seeking", false),
  CAPTIONS("closed captions", "viewers don't see them", false);

  private final String label;
  private final String without;
  private final boolean usual;

  Feature(String label, String without, boolean usual) {
    this.label = label;
    this.without = without;
    this.usual = usual;
  }

  String label() {
    return label;
  }

  /** What happens in a player that doesn't know it, or null when that can't play the stream. */
  String without() {
    return without;
  }

  /** Whether every player should know it, so that documentation only names it when one doesn't. */
  boolean usual() {
    return usual;
  }
}
