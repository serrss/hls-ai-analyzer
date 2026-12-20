package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.RenditionRules.Rendered;
import ai.hlsanalyzer.analysis.TimestampRules.Checked;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.probe.WebVtt;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Subtitles and alternative audio compared with the video. */
class RenditionRulesTest {

  private static Playlist playlist(int segments, String beforeThird, boolean vod) {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
    for (int i = 0; i < segments; i++) {
      s.append(i == 2 ? beforeThird : "").append("#EXTINF:6,\n").append(i).append("\n");
    }
    return PlaylistParser.parse(s + (vod ? "#EXT-X-ENDLIST\n" : ""), URI.create("https://example.com/p.m3u8"));
  }

  private static Checked video(Playlist p, int segment, double start) {
    return new Checked(p, List.of(new SegmentReport(segment, "https://example.com/" + segment + ".ts", 200, 1L, 6.0, null, false,
        new ProbeResult("mpegts", 6.0, start, List.of(), 6.0, null), null)));
  }

  /** Subtitles whose first cue is at a media time, for segments 0, 1 and so on. */
  private static Rendered subtitles(Playlist p, Double... starts) {
    List<SegmentReport> out = new ArrayList<>();
    for (int i = 0; i < starts.length; i++) {
      out.add(new SegmentReport(i, "https://example.com/" + i + ".vtt", 200, 1L, 6.0, null, false, null, null, null, null,
          starts[i] == null ? null : new WebVtt.Cues(1, starts[i], starts[i] + 2)));
    }
    return new Rendered("subtitles", new Checked(p, out));
  }

  private static List<Finding> check(Checked video, Rendered r) {
    return RenditionRules.check(List.of(video), List.of(r));
  }

  private static List<String> codes(List<Finding> f) {
    return f.stream().map(Finding::code).toList();
  }

  @Test
  void subtitlesInTime() {
    Playlist p = playlist(3, "", true);
    assertEquals(List.of(), check(video(p, 0, 10), subtitles(p, 10.5, 17.0, 23.0)));
    assertEquals(List.of(), check(video(p, 2, 22), subtitles(p, 10.5, null, 23.0)), "a later segment tells the start, too");
    assertEquals(List.of(), check(video(p, 0, 10), subtitles(p, 7.5)), "within the tolerance");
  }

  @Test
  void subtitlesAtAnotherTime() {
    Playlist p = playlist(3, "", true);
    List<Finding> f = check(video(p, 0, 10), subtitles(p, 0.5, 6.5, 12.5));
    assertEquals(List.of("SUBTITLES_OUT_OF_SYNC"), codes(f), "once for each playlist");
    assertEquals("https://example.com/0.vtt", f.get(0).source());
    assertTrue(f.get(0).message().contains("plays from 0.0s to 6.0s, but its subtitles belong to -9.5s to -7.5s"), f.toString());
    assertEquals(List.of("SUBTITLES_OUT_OF_SYNC"), codes(check(video(p, 0, 0), subtitles(p, 20.0))), "too late");
  }

  @Test
  void theClockWrapsAround() {
    Playlist p = playlist(3, "", true);
    double wrap = (1L << 33) / 90_000.0;
    assertEquals(List.of(), check(video(p, 0, wrap - 3), subtitles(p, wrap - 2, 4.0)));
    assertEquals(List.of(), check(video(p, 0, 10), subtitles(p, wrap + 11)));
  }

  @Test
  void nothingIsKnownAfterADiscontinuity() {
    Playlist p = playlist(3, "#EXT-X-DISCONTINUITY\n", true);
    assertEquals(List.of(), check(video(p, 0, 10), subtitles(p, 10.5, 17.0, 500.0)));
    assertEquals(List.of(), check(video(p, 2, 500), subtitles(p, 0.5)));
  }

  @Test
  void livePlaylistsAreNotCompared() {
    Playlist live = playlist(3, "", false);
    Playlist vod = playlist(9, "", true);
    assertEquals(List.of(), check(video(live, 0, 10), subtitles(vod, 0.5)));
    assertEquals(List.of(), check(video(vod, 0, 10), subtitles(live, 0.5)));
  }

  @Test
  void durations() {
    Checked video = video(playlist(5, "", true), 0, 0);
    Rendered audio = new Rendered("audio", new Checked(playlist(3, "", true), List.of()));
    List<Finding> f = check(video, audio);
    assertEquals(List.of("RENDITION_DURATION_MISMATCH"), codes(f));
    assertEquals("The audio lasts 18.0s, but the video lasts 30.0s.", f.get(0).message());
    assertTrue(check(video, subtitles(playlist(7, "", true))).get(0).message().startsWith("The subtitle playlist lasts 42.0s"));
    assertEquals(List.of(), check(video, new Rendered("audio", new Checked(playlist(4, "", true), List.of()))), "one target duration");
    assertEquals(List.of(), check(video, new Rendered("iframe", audio.checked())));
  }
}
