package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.TimestampRules.Checked;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Media timestamps across segments and variants, and how long live playlists are cached. */
class TimestampRulesTest {

  private static final URI URL = URI.create("https://example.com/v.m3u8");

  private static Playlist playlist(String... between) {
    StringBuilder s = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
    for (int i = 0; i < 3; i++) {
      s.append(i < between.length ? between[i] : "").append("#EXTINF:6,\n").append(i).append(".ts\n");
    }
    return PlaylistParser.parse(s + "#EXT-X-ENDLIST\n", URL);
  }

  private static Checked checked(Playlist p, String format, Double... starts) {
    List<SegmentReport> out = new ArrayList<>();
    for (int i = 0; i < starts.length; i++) {
      if (starts[i] != null) {
        out.add(new SegmentReport(i, "https://example.com/" + i + ".ts", 200, 1L, 6.0, null, false,
            new ProbeResult(format, 6.0, starts[i], List.of(), 6.0, null), null));
      }
    }
    return new Checked(p, out);
  }

  private static List<String> codes(List<Finding> f) {
    return f.stream().map(Finding::code).toList();
  }

  @Test
  void segmentsThatContinueEachOther() {
    assertEquals(List.of(), TimestampRules.continuity(checked(playlist(), "mpegts", 1.4, 7.4, 13.1)));
    assertEquals(List.of(), TimestampRules.continuity(checked(playlist(), "mpegts", 1.4, null, 500.0)));
    assertEquals(List.of(), TimestampRules.continuity(checked(playlist(), "mpegts", 95440.0, 2.282, 8.282)));
    assertEquals(List.of(), TimestampRules.continuity(checked(playlist(), "aac", 0.0, 0.0, 0.0)));
    assertEquals(List.of(), TimestampRules.continuity(checked(playlist("", "#EXT-X-DISCONTINUITY\n"), "mpegts", 1.4, 100.0, 106.0)));
  }

  @Test
  void segmentsThatDoNot() {
    List<Finding> f = TimestampRules.continuity(checked(playlist(), "mov,mp4,m4a,3gp,3g2,mj2", 0.0, 0.0, 0.0));
    assertEquals(List.of("TIMESTAMPS_JUMP"), codes(f));
    assertTrue(f.get(0).message().contains("starts 6.00s before the one before it ends (at 0.00s, not 6.00s)"), f.toString());
    assertEquals("https://example.com/1.ts", f.get(0).source());
    assertTrue(TimestampRules.continuity(checked(playlist(), "mpegts", 10.0, 18.0)).get(0).message().contains("2.00s after"));
  }

  @Test
  void variantsThatStartTogether() {
    Checked a = checked(playlist(), "mpegts", 10.0);
    assertEquals(List.of(), TimestampRules.alignment(List.of(a, checked(playlist(), "mpegts", 10.08))));
    assertEquals(List.of(), TimestampRules.alignment(List.of(a, checked(playlist(), "aac", 0.0))));
    assertEquals(List.of(), TimestampRules.alignment(List.of(a, checked(playlist(), "mpegts", null, 99.0))));
    Playlist live = PlaylistParser.parse("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n0.ts\n", URL);
    assertEquals(List.of(), TimestampRules.alignment(List.of(a, checked(live, "mpegts", 99.0))));
  }

  @Test
  void variantsThatDoNot() {
    List<Finding> f = TimestampRules.alignment(List.of(checked(playlist(), "mpegts", 10.0), checked(playlist(), "mpegts", 1.4)));
    assertEquals(List.of("VARIANT_TIMESTAMPS_DIFFER"), codes(f));
    assertTrue(f.get(0).message().contains("starts at 1.40s, but at 10.00s in the first variant"), f.toString());
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', nullValues = "-", value = {
      "-|-|-", "max-age=3|-|-", "public, max-age=6|7|-", "max-age=60, no-cache|-|-", "no-store|3|-", "max-age=x|y|-",
      "max-age=60, s-maxage=2|-|-", "max-age=60|-|may be cached for 60s", "max-age=1,S-MaxAge=\"30\"|-|may be cached for 30s",
      "-|45|already 45s old"})
  void cachedLivePlaylists(String cache, String age, String expected) {
    Map<String, List<String>> headers = new java.util.HashMap<>();
    if (cache != null) {
      headers.put("cache-control", List.of(cache));
    }
    if (age != null) {
      headers.put("age", List.of(age));
    }
    String text = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n0.ts\n";
    List<Finding> out = new ArrayList<>();
    for (String end : List.of("#EXT-X-ENDLIST\n", "")) {
      Analyzer.checkCaching(new Response(URL, URL, 200, new byte[0], null, 1, false, headers, null),
          PlaylistParser.parse(text + end, URL), out);
    }
    assertEquals(expected == null ? List.of() : List.of("LIVE_PLAYLIST_CACHED"), codes(out));
    assertTrue(expected == null || out.get(0).message().contains(expected), out.toString());
  }
}
