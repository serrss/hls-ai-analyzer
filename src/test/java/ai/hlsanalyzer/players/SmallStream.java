package ai.hlsanalyzer.players;

import ai.hlsanalyzer.players.PlayerReport.Kind;
import ai.hlsanalyzer.players.PlayerReport.Plays;
import ai.hlsanalyzer.players.PlayerReport.Point;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.probe.Captions;
import ai.hlsanalyzer.probe.Container;
import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.ProbeResult.StreamInfo;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** A small stream, and what the players say about it. */
final class SmallStream {

  /** Pictures and sound that all of them know. */
  static final String COMMON = "avc1.64001f,mp4a.40.2";
  private static final URI BASE = URI.create("https://example.com/film/");
  private static final String TOP = "master.m3u8";

  private final Map<String, String> files = new LinkedHashMap<>();
  private final Map<URI, List<SegmentReport>> read = new HashMap<>();
  private final Set<String> refusedTop = new LinkedHashSet<>();
  private final Map<URI, Set<String>> refusedLists = new HashMap<>();
  private final Set<String> refusedOthers = new LinkedHashSet<>();

  private SmallStream() {}

  /** @param lines those of the master playlist after EXTM3U */
  static SmallStream master(String... lines) {
    SmallStream s = new SmallStream();
    s.files.put(TOP, "#EXTM3U\n" + String.join("\n", lines) + "\n");
    return s;
  }

  /** A media playlist without a master playlist. */
  static SmallStream alone(String... lines) {
    SmallStream s = new SmallStream();
    s.files.put(TOP, media(lines));
    return s;
  }

  /**
   * One quality with two segments.
   *
   * @param extension that of its segments. Those of fMP4 have an initialization section.
   * @param codecs    or null when the master playlist doesn't say it
   * @param more      lines before the first segment
   */
  static SmallStream of(String extension, String codecs, String... more) {
    return master(quality(codecs, "video.m3u8")).with("video.m3u8", segments(extension, more));
  }

  static String quality(String codecs, String uri, String... attributes) {
    return "#EXT-X-STREAM-INF:BANDWIDTH=1000000" + (codecs == null ? "" : ",CODECS=\"" + codecs + "\"")
        + Arrays.stream(attributes).map(a -> "," + a).collect(Collectors.joining()) + "\n" + uri;
  }

  /** @param uri or null */
  static String rendition(String type, String group, String name, String uri) {
    return "#EXT-X-MEDIA:TYPE=" + type + ",GROUP-ID=\"" + group + "\",NAME=\"" + name + "\"" + (uri == null ? "" : ",URI=\"" + uri + "\"");
  }

  /** Two segments of six seconds, with the lines before the first one. */
  static String[] segments(String extension, String... more) {
    boolean mp4 = extension.equals("m4s") || extension.equals("mp4");
    return ((mp4 ? "#EXT-X-MAP:URI=\"init.mp4\"\n" : "") + Arrays.stream(more).map(l -> l + "\n").collect(Collectors.joining())
        + "#EXTINF:6,\n1." + extension + "\n#EXTINF:6,\n2." + extension).split("\n");
  }

  private static String media(String... lines) {
    return "#EXTM3U\n#EXT-X-TARGETDURATION:12\n" + String.join("\n", lines) + "\n#EXT-X-ENDLIST\n";
  }

  /** A media playlist that is complete. */
  SmallStream with(String name, String... lines) {
    files.put(name, media(lines));
    return this;
  }

  /** The same, but it is still growing. */
  SmallStream live(String name, String... lines) {
    files.put(name, media(lines).replace("#EXT-X-ENDLIST\n", ""));
    return this;
  }

  /** What was learned about segments of one of the playlists. */
  SmallStream read(String playlist, SegmentReport... segments) {
    read.put(uri(playlist), List.of(segments));
    return this;
  }

  /**
   * What a page can't load.
   *
   * @param playlist that needs these files, or null for the one that a player opens first
   * @param kinds    of files
   */
  SmallStream refused(String playlist, String... kinds) {
    (playlist == null ? refusedTop : refusedLists.computeIfAbsent(uri(playlist), u -> new LinkedHashSet<>())).addAll(List.of(kinds));
    return this;
  }

  /** The same for files that belong to no playlist. */
  SmallStream refusedOthers(String... kinds) {
    refusedOthers.addAll(List.of(kinds));
    return this;
  }

  /**
   * @param format as in {@link Container}, or null when nobody could tell it
   * @param codecs by the names of ffprobe, such as "h264" and "ttml", or "wvtt" for which it has none, or null when it wasn't asked
   */
  static SegmentReport segment(String format, List<String> codecs) {
    return segment(format, codecs, false, null);
  }

  static SegmentReport segment(String format, List<String> codecs, boolean emptySdtp, Captions captions) {
    Set<String> pictures = Set.of("h264", "hevc", "av1", "vp9", "mpeg2video", "mjpeg");
    ProbeResult probe = codecs == null ? null : new ProbeResult(null, 6.0, 0.0, codecs.stream()
        .map(c -> new StreamInfo(c.equals("ttml") ? "subtitle" : pictures.contains(c) ? "video" : c.equals("timed_id3") || c.equals("wvtt") ? "data" : "audio",
            c.equals("wvtt") ? "unknown" : c, null, null, null, null, null, null)).toList());
    Container container = format == null ? null : new Container(format, null, null, null, null, emptySdtp);
    return new SegmentReport(0, "1", 200, 1000L, 6.0, 1.3, false, probe, null, null, null, null, null, null, captions, container,
        codecs == null ? null : codecs.contains("wvtt") ? "wvtt" : codecs.contains("ttml") ? "stpp" : null);
  }

  private static URI uri(String name) {
    return BASE.resolve(name);
  }

  // ---------------------------------------------------------------- what the players say

  List<PlayerReport> ask(String players) {
    Playlist top = PlaylistParser.parse(files.get(TOP), uri(TOP));
    Map<URI, Playlist> media = new HashMap<>();
    files.forEach((name, text) -> media.put(uri(name), PlaylistParser.parse(text, uri(name), top.variables())));
    return Players.check(top, media::get, read::get, Players.wanted(players), new Players.Refused(refusedTop, refusedLists, refusedOthers));
  }

  PlayerReport one(String player) {
    List<PlayerReport> all = ask(player);
    if (all.size() != 1) {
      throw new AssertionError(all.toString());
    }
    return all.get(0);
  }

  /** The answers of all eight, in the order of the reports. That of a TV has its first model year: "2015", or "maybe-2015". */
  String answers() {
    return ask("all").stream().map(SmallStream::answer).collect(Collectors.joining(" "));
  }

  String answer(String player) {
    return answer(one(player));
  }

  private static String answer(PlayerReport r) {
    String plays = r.plays().name().toLowerCase(Locale.ROOT);
    return r.year() == null ? plays : r.plays() == Plays.YES ? r.year().toString() : plays + "-" + r.year();
  }

  List<String> points(String player) {
    return one(player).points().stream().map(Point::text).toList();
  }

  List<String> points(String player, Kind kind) {
    return one(player).points().stream().filter(p -> p.kind() == kind).map(Point::text).toList();
  }

  List<Finding> findings(String players) {
    return Players.findings(ask(players), Players.wanted(players), uri(TOP).toString());
  }
}
