package ai.hlsanalyzer.web;

import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.PlaylistValidator;
import ai.hlsanalyzer.validate.Severity;
import ai.hlsanalyzer.watch.LiveTrack;
import ai.hlsanalyzer.watch.Pace;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The playlists of one live stream, and what was said about them so far. */
final class Watch {

  /** One media playlist. */
  private static final class Line {
    final String name;
    final LiveTrack track;
    int told;
    boolean failed;
    Long last;

    Line(String name, LiveTrack track) {
      this.name = name;
      this.track = track;
    }
  }

  private final Map<String, Line> lines = new LinkedHashMap<>();
  private final Pace pace = new Pace();

  /**
   * @param text    what was loaded, or null when that failed because of the {@code problem}
   * @param now     when it arrived, in milliseconds
   * @return as JSON, see {@code Step} in hls-checker.d.ts
   */
  String load(String url, URI from, String text, String problem, String name, long now) {
    Line line = lines.computeIfAbsent(url, u -> new Line(name == null ? "another playlist" : name, new LiveTrack(u, now)));
    LiveTrack track = line.track;
    Playlist p = text == null ? null : PlaylistParser.parse(text, from);
    boolean usable = p != null && p.startsWithExtM3u() && p.isMedia();
    List<Finding> news = new ArrayList<>();
    boolean more = true;
    if (usable) {
      more = track.load(p, now);
    } else if (!line.failed) {
      line.failed = true;
      news.add(new Finding(Severity.WARNING, "PLAYLIST_RELOAD_FAILED", "The playlist couldn't be loaded: " + (text == null ? problem
          : "the answer is not a media playlist") + ".", url, null, null));
    }
    news.addAll(track.findings().subList(line.told, track.findings().size()));
    line.told = track.findings().size();
    if (usable) {
      Finding behind = pace.loaded(track.progress(line.name));
      if (behind != null) {
        news.add(behind);
      }
    }

    Json json = new Json().open('{').put("ok", usable).put("live", more && !track.notLive()).put("ended", track.ended())
        .put("changed", usable && track.changed()).put("wait", track.pause(!usable));
    if (usable) {
      json.put("targetDuration", p.targetDuration()).put("first", p.mediaSequence());
    }
    json.put("newSeconds", track.newSeconds()).put("newSegments", track.newSegments()).put("averageUpdate", track.averageUpdate());
    json.name("segments").open('[');
    if (usable) {
      segments(json, line, p);
    }
    json.close(']').name("findings").open('[');
    news.forEach(f -> HlsChecker.finding(json, f));
    return json.close(']').close('}').toString();
  }

  /** The new ones, or all when the numbers started again. */
  private static void segments(Json json, Line line, Playlist p) {
    List<MediaSegment> all = p.segments();
    if (all.isEmpty()) {
      return;
    }
    long last = all.get(all.size() - 1).sequence();
    long known = line.last == null || last < line.last ? Long.MIN_VALUE : line.last;
    line.last = last;
    for (MediaSegment s : all) {
      if (s.sequence() > known) {
        OffsetDateTime date = PlaylistValidator.parseDateTime(s.programDateTime());
        json.open('{').put("sequence", s.sequence()).put("seconds", s.duration()).put("uri", s.uri())
            .put("discontinuity", s.discontinuity()).put("gap", s.gap())
            .put("date", date == null ? null : date.toEpochSecond() * 1000 + date.getNano() / 1_000_000).close('}');
      }
    }
  }
}
