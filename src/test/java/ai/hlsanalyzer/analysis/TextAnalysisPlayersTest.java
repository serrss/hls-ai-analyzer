package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.players.PlayerReport;
import ai.hlsanalyzer.players.PlayerReport.Point;
import ai.hlsanalyzer.players.Players;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link TextAnalysis#players}: where a stream plays when there are only the texts of its playlists, as in a browser. */
class TextAnalysisPlayersTest {

  private static final URI MASTER = URI.create("https://example.com/film/master.m3u8");
  private static final URI VIDEO = MASTER.resolve("video.m3u8");
  private static final String ONE = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"hvc1.2.4.L123.B0,mp4a.40.2\"\nvideo.m3u8\n";
  private static final String TS = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n1.ts\n#EXT-X-ENDLIST\n";
  private static final List<String> HEVC_IN_TS = List.of("HEVC in MPEG-TS isn't supported.");

  private static List<PlayerReport> ask(String players, Document... all) {
    return TextAnalysis.players(Arrays.asList(all), List.of(), Players.wanted(players), Players.Refused.NOTHING);
  }

  private static List<String> points(PlayerReport r) {
    return r.points().stream().map(Point::text).toList();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "<html></html>", "#EXTM3U\n", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-ENDLIST\n", "#EXTINF:6,\n1.ts\n",
      "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",URI=\"en.m3u8\"\n", "#EXTM3U\n#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1000,URI=\"i.m3u8\"\n"})
  void nothingToPlay(String text) {
    assertNull(ask("all", new Document(MASTER, text)));
  }

  @Test
  void aMediaPlaylist() {
    List<PlayerReport> all = ask("apple,all", new Document(VIDEO, TS));
    assertEquals(Players.names(), all.stream().map(PlayerReport::id).toList());
  }

  /** The browser gets a playlist from another place than the master playlist says, and files are looked for by what it says. */
  @Test
  void afterARedirect() {
    URI other = URI.create("https://cdn.example.net/x/7.m3u8");
    assertEquals(HEVC_IN_TS, points(ask("apple", new Document(MASTER, ONE), new Document(VIDEO, other, TS, null)).get(0)));
    assertEquals(List.of(), points(ask("apple", new Document(MASTER, ONE), new Document(other, other, TS, null)).get(0)), "nobody asked for this one");
    assertEquals(HEVC_IN_TS, points(ask("apple", new Document(MASTER, MASTER.resolve("/film/two/master.m3u8"), ONE, null),
        new Document(MASTER.resolve("/film/two/video.m3u8"), TS)).get(0)), "after a redirect of the master playlist");
  }

  /** What isn't known is no reason for a no. */
  @Test
  void whatCouldNotBeLoaded() {
    for (Document d : List.of(new Document(VIDEO, VIDEO, null, "HTTP 404"), new Document(VIDEO, ""), new Document(VIDEO, "<html></html>"), new Document(null, VIDEO, TS, null))) {
      PlayerReport r = ask("apple", new Document(MASTER, ONE), d).get(0);
      assertEquals(PlayerReport.Plays.YES, r.plays(), d.toString());
      assertEquals(List.of(), points(r), d.toString());
    }
    assertEquals(HEVC_IN_TS, points(ask("apple", new Document(MASTER, ONE), new Document(VIDEO, TS), new Document(VIDEO, null)).get(0)), "the first one that was loaded");
  }

  @Test
  void variablesOfTheMasterPlaylist() {
    String master = ONE.replace("#EXTM3U\n", "#EXTM3U\n#EXT-X-VERSION:8\n#EXT-X-DEFINE:NAME=\"type\",VALUE=\"ts\"\n");
    String video = TS.replace("1.ts", "1.{$type}").replace("#EXTM3U\n", "#EXTM3U\n#EXT-X-VERSION:11\n#EXT-X-DEFINE:IMPORT=\"type\"\n");
    assertEquals(HEVC_IN_TS, points(ask("apple", new Document(MASTER, master), new Document(VIDEO, video)).get(0)));
  }
}
