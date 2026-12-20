package ai.hlsanalyzer.play;

import static ai.hlsanalyzer.testutil.Ladders.BASE;
import static ai.hlsanalyzer.testutil.Ladders.document;
import static ai.hlsanalyzer.testutil.Ladders.media;
import static ai.hlsanalyzer.testutil.Ladders.sound;
import static ai.hlsanalyzer.testutil.Ladders.variant;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.TextAnalysis;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.play.Ladder.Piece;
import ai.hlsanalyzer.play.Ladder.Quality;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Which qualities a player chooses from, and how many bytes each segment has. */
class LadderTest {

  private static final String AVC = "CODECS=\"avc1.4d401e,mp4a.40.2\",";

  private static Document master(String... lines) {
    List<String> all = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:6"));
    all.addAll(List.of(lines));
    return document("master.m3u8", all.toArray(String[]::new));
  }

  private static Ladder ladder(Document... all) {
    return TextAnalysis.ladder(List.of(all), u -> null);
  }

  private static List<String> names(Ladder l) {
    return l.qualities().stream().map(Quality::name).toList();
  }

  private static Simulation simulation(Ladder l) {
    return Simulation.of(l, List.of(Network.parse("4g")), BASE);
  }

  private static double bytes(Quality q) {
    return q.pieces().stream().mapToDouble(Piece::bytes).sum();
  }

  @Test
  void fromTheLowestToTheHighestAndWhereItStarts() {
    Ladder l = ladder(master(variant(3000000, "RESOLUTION=1280x720", "b.m3u8"), variant(900000, "RESOLUTION=640x360", "a.m3u8"),
        variant(6000000, "RESOLUTION=1920x1080", "c.m3u8")), media("a.m3u8", 5, 6, 600_000), media("b.m3u8", 5, 6, 2_000_000), media("c.m3u8", 5, 6, 4_000_000));
    assertEquals(List.of("640x360", "1280x720", "1920x1080"), names(l));
    assertEquals(List.of(900.0, 3000.0, 6000.0), l.qualities().stream().map(Quality::kbps).toList());
    assertEquals(1, l.first());
    assertEquals(List.of(), l.unknown());
    assertEquals(0, l.estimated());
    assertFalse(l.cut() || l.live());
    assertEquals(new Piece(6, 6, 600_000), l.qualities().get(0).pieces().get(1));
    Simulation s = simulation(l);
    assertEquals("1280x720", s.first());
    assertEquals(30, s.seconds());
    assertEquals(new Simulation.Quality("640x360", 900, 800), s.qualities().get(0));
    assertEquals(List.of(), s.notes());
  }

  @Test
  void variantsThatArentForPlaying() {
    Ladder l = ladder(master(variant(64000, "CODECS=\"mp4a.40.2\"", "sound.m3u8"), variant(900000, AVC + "RESOLUTION=640x360", "a.m3u8"),
        "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=90000,RESOLUTION=640x360,URI=\"i.m3u8\"", variant(0, AVC + "RESOLUTION=320x180", "zero.m3u8"),
        "#EXT-X-STREAM-INF:RESOLUTION=320x180", "nothing.m3u8"), media("sound.m3u8", 5, 6, 9), media("a.m3u8", 5, 6, 600_000), media("i.m3u8", 5, 6, 9),
        media("zero.m3u8", 5, 6, 9), media("nothing.m3u8", 5, 6, 9));
    assertEquals(List.of("640x360"), names(l));
    assertEquals(0, l.first());
  }

  @Test
  void onlySound() {
    Ladder l = ladder(master(variant(128000, "CODECS=\"mp4a.40.2\"", "b.m3u8"), variant(64000, "CODECS=\"mp4a.40.5\"", "a.m3u8")), media("a.m3u8", 5, 6, 40_000),
        media("b.m3u8", 5, 6, 90_000));
    assertEquals(List.of("64 kbps", "128 kbps"), names(l));
    assertEquals(1, l.first());
  }

  @Test
  void staysWithTheVideoCodecOfTheFirst() {
    String hevc = "CODECS=\"hvc1.2.4.L93.B0,mp4a.40.2\",";
    Document[] all = {master(variant(2000000, hevc + "RESOLUTION=1280x720", "h2.m3u8"), variant(900000, AVC + "RESOLUTION=640x360", "a1.m3u8"),
        variant(700000, hevc + "RESOLUTION=640x360", "h1.m3u8"), variant(3000000, AVC + "RESOLUTION=1280x720", "a2.m3u8")),
        media("h1.m3u8", 3, 6, 9), media("h2.m3u8", 3, 6, 9), media("a1.m3u8", 3, 6, 9), media("a2.m3u8", 3, 6, 9)};
    Ladder l = ladder(all);
    assertEquals(List.of(700.0, 2000.0), l.qualities().stream().map(Quality::kbps).toList());
    assertEquals(List.of("640x360", "1280x720"), names(l));
  }

  @Test
  void staysWithThePathwayAndTheColorsOfTheFirst() {
    Ladder l = ladder(master(variant(900000, "RESOLUTION=640x360,PATHWAY-ID=\"A\"", "a1.m3u8"), variant(3000000, "RESOLUTION=1280x720,PATHWAY-ID=\"A\"", "a2.m3u8"),
        variant(900000, "RESOLUTION=640x360,PATHWAY-ID=\"B\"", "b1.m3u8"), variant(3000000, "RESOLUTION=1280x720,PATHWAY-ID=\"B\"", "b2.m3u8"),
        variant(3500000, "RESOLUTION=1280x720,PATHWAY-ID=\"A\",VIDEO-RANGE=PQ", "hdr.m3u8")), media("a1.m3u8", 3, 6, 9), media("a2.m3u8", 3, 6, 9),
        media("b1.m3u8", 3, 6, 9), media("b2.m3u8", 3, 6, 9), media("hdr.m3u8", 3, 6, 9));
    assertEquals(List.of("640x360", "1280x720"), names(l));
  }

  /** The same stream on a second CDN without a PATHWAY-ID, for when the first one fails. */
  @Test
  void aBackupIsNotAnotherQuality() {
    Ladder l = ladder(master(variant(900000, "RESOLUTION=640x360", "a.m3u8"), variant(900000, "RESOLUTION=640x360", "backup.m3u8")), media("a.m3u8", 3, 6, 9),
        media("backup.m3u8", 3, 6, 7));
    assertEquals(List.of("640x360"), names(l));
    assertEquals(27, bytes(l.qualities().get(0)));
  }

  @Test
  void separateGroupsForLowAndHighSoundAreOneLadder() {
    Ladder l = ladder(master(sound("low", "s1.m3u8"), sound("high", "s2.m3u8"), variant(900000, AVC + "RESOLUTION=640x360,AUDIO=\"low\"", "a.m3u8"),
        variant(3000000, AVC + "RESOLUTION=1280x720,AUDIO=\"high\"", "b.m3u8")), media("a.m3u8", 5, 6, 500_000), media("b.m3u8", 5, 6, 2_000_000),
        media("s1.m3u8", 5, 6, 48_000), media("s2.m3u8", 5, 6, 96_000));
    assertEquals(List.of("640x360", "1280x720"), names(l));
    assertEquals(5 * 548_000, bytes(l.qualities().get(0)), 1);
    assertEquals(5 * 2_096_000, bytes(l.qualities().get(1)), 1);
  }

  /** "A player picks one codec, one kind of sound and one CDN at the start, and then stays with them." */
  @Test
  void staysWithTheKindOfSoundOfTheFirst() {
    String dolby = "CODECS=\"avc1.4d401e,ac-3\",";
    Ladder l = ladder(master(sound("aac", "s1.m3u8"), sound("ac3", "s2.m3u8"), variant(1000000, AVC + "RESOLUTION=640x360,AUDIO=\"aac\"", "a.m3u8"),
        variant(3000000, AVC + "RESOLUTION=1280x720,AUDIO=\"aac\"", "b.m3u8"), variant(1300000, dolby + "RESOLUTION=640x360,AUDIO=\"ac3\"", "a.m3u8"),
        variant(3300000, dolby + "RESOLUTION=1280x720,AUDIO=\"ac3\"", "b.m3u8")), media("a.m3u8", 5, 6, 500_000), media("b.m3u8", 5, 6, 2_000_000),
        media("s1.m3u8", 5, 6, 96_000), media("s2.m3u8", 5, 6, 288_000));
    assertEquals(List.of("640x360", "1280x720"), names(l));
  }

  /** The report counts the seconds of each quality by its name. */
  @Test
  void namesAreUnique() {
    for (String resolution : List.of("RESOLUTION=640x360", "")) {
      for (long[] bandwidths : new long[][] {{900_000, 1_200_000}, {1_000_100, 1_000_200}, {1_000_100, 1_000_200, 2_000_000}}) {
        List<Document> all = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (long b : bandwidths) {
          lines.add(variant(b, resolution, b + ".m3u8"));
          all.add(media(b + ".m3u8", 3, 6, 500_000));
        }
        all.add(0, master(lines.toArray(String[]::new)));
        List<String> names = names(ladder(all.toArray(Document[]::new)));
        assertEquals(bandwidths.length, names.size());
        assertEquals(names.size(), new HashSet<>(names).size(), names.toString());
      }
    }
  }

  @Test
  void playlistsThatWereNotLoaded() {
    Document top = master(variant(900000, "RESOLUTION=640x360", "a.m3u8"), variant(3000000, "RESOLUTION=1280x720", "b.m3u8"), variant(6000000, "RESOLUTION=1920x1080", "c.m3u8"));
    Document failed = new Document(URI.create(BASE + "a.m3u8"), URI.create(BASE + "a.m3u8"), null, "HTTP 404");
    Ladder l = ladder(top, failed, media("c.m3u8", 5, 6, 9), media("b.m3u8", 5, 6, 9));
    assertEquals(List.of("1280x720", "1920x1080"), names(l));
    assertEquals(0, l.first());
    for (Ladder none : List.of(ladder(top), ladder(top, failed), ladder(top, document("a.m3u8", "<html>")), ladder(master()), ladder(document("x", "")),
        ladder(failed), ladder(top, media("a.m3u8", 0, 6, 9)))) {
      assertEquals(List.of(), none.qualities());
      Simulation s = simulation(none);
      assertEquals(List.of(), s.connections());
      assertEquals(List.of(), s.findings());
      assertNull(s.first());
      assertEquals(List.of("Nothing to play: no playlist with segments and a BANDWIDTH could be loaded."), s.notes());
    }
  }

  @Test
  void whereARedirectLedDoesntMatter() {
    Document a = media("a.m3u8", 2, 6, -1);
    Ladder l = ladder(master(variant(900000, "", "a.m3u8")), new Document(a.requested(), URI.create("https://other.example.com/x/a.m3u8"), a.text(), null));
    assertEquals(List.of("https://other.example.com/x/a-0.ts", "https://other.example.com/x/a-1.ts"), l.unknown().stream().map(s -> s.resolvedUri().toString()).toList());
  }

  @Test
  void aMediaPlaylistAlone() {
    Ladder l = ladder(document("m.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "#EXT-X-BYTERANGE:600000@0", "a.ts", "#EXTINF:3,",
        "#EXT-X-BYTERANGE:600000", "a.ts"));
    assertEquals(List.of("the only quality"), names(l));
    assertEquals(1600, l.qualities().get(0).kbps(), "what the largest segment needs");
    assertTrue(l.live());
    assertEquals(List.of("A live stream is simulated as if all of its segments were there already."), simulation(l).notes());
  }

  @Test
  void sizesFromTheServer() {
    Map<URI, Long> sizes = Map.of(URI.create(BASE + "a-0.ts"), 111L, URI.create(BASE + "a-2.ts"), 333L);
    Ladder l = TextAnalysis.ladder(List.of(master(variant(800000, "AVERAGE-BANDWIDTH=400000", "a.m3u8")), media("a.m3u8", 3, 6, -1)), sizes::get);
    assertEquals(List.of(111.0, 300_000.0, 333.0), l.qualities().get(0).pieces().stream().map(Piece::bytes).toList(), "the average is the better guess");
    assertEquals(1, l.estimated());
    assertEquals(List.of(URI.create(BASE + "a-1.ts")), l.unknown().stream().map(s -> s.resolvedUri()).toList());
    Ladder known = TextAnalysis.ladder(List.of(media("a.m3u8", 3, 6, 5)), u -> {
      throw new AssertionError("the playlist says it");
    });
    assertEquals(0, known.estimated());
  }

  @Test
  void whatCantBePlayedIsLeftOut() {
    Ladder l = ladder(document("m.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:0,", "zero.ts", "missing.ts", "#EXTINF:-3,", "minus.ts", "#EXTINF:abc,",
        "text.ts", "#EXTINF:6,", "#EXT-X-GAP", "gap.ts", "#EXTINF:6,", "good.ts", "#EXT-X-ENDLIST"));
    assertEquals(1, l.qualities().get(0).pieces().size());
    assertEquals(List.of(URI.create(BASE + "good.ts")), l.unknown().stream().map(s -> s.resolvedUri()).toList());
  }

  @Test
  void aLongStreamIsCut() {
    assertFalse(ladder(media("a.m3u8", 30, 6, 9)).cut(), "180 s");
    Ladder l = ladder(media("a.m3u8", 2000, 6, 9));
    assertTrue(l.cut());
    assertEquals(30, l.qualities().get(0).pieces().size());
    assertEquals(List.of("The simulation plays the first 180 seconds."), simulation(l).notes());
    assertFalse(ladder(media("a.m3u8", 100, 1, 9)).cut());
    Ladder many = ladder(media("a.m3u8", 101, 1, 9));
    assertTrue(many.cut());
    assertEquals(100, many.qualities().get(0).pieces().size());
    assertEquals(100, simulation(many).seconds());
  }

  @Test
  void soundInItsOwnPlaylist() {
    Document top = master(sound("a", "s.m3u8"), variant(900000, "RESOLUTION=640x360,AUDIO=\"a\"", "a.m3u8"));
    Ladder l = ladder(top, media("a.m3u8", 10, 6, 500_000), media("s.m3u8", 15, 4, 64_000));
    assertEquals(new Piece(6, 6, 596_000), l.qualities().get(0).pieces().get(1), "one and a half segments of sound for each of the picture");
    assertEquals(10 * 500_000 + 15 * 64_000, bytes(l.qualities().get(0)), 1);
    assertEquals(5_000_000, bytes(ladder(top, media("a.m3u8", 10, 6, 500_000)).qualities().get(0)), "the sound wasn't loaded");
    Ladder shorter = ladder(top, media("a.m3u8", 10, 6, 500_000), media("s.m3u8", 2, 6, 64_000));
    assertEquals(List.of(564_000.0, 564_000.0, 500_000.0), shorter.qualities().get(0).pieces().stream().limit(3).map(Piece::bytes).toList());
  }

  @Test
  void soundInTheSameSegments() {
    Ladder l = ladder(master(sound("a", null), variant(900000, "RESOLUTION=640x360,AUDIO=\"a\"", "a.m3u8")), media("a.m3u8", 10, 6, 500_000));
    assertEquals(5_000_000, bytes(l.qualities().get(0)));
    Ladder same = ladder(master(sound("a", "a.m3u8"), variant(900000, "AUDIO=\"a\"", "a.m3u8")), media("a.m3u8", 10, 6, 500_000));
    assertEquals(5_000_000, bytes(same.qualities().get(0)));
  }

  /** BANDWIDTH has the sound in it. So without any sizes, picture and sound together need no more than that. */
  @Test
  void estimatesDontCountTheSoundTwice() {
    Ladder l = ladder(master(sound("a", "s.m3u8"), variant(400000, "RESOLUTION=640x360,AUDIO=\"a\"", "a.m3u8"), variant(3000000, "RESOLUTION=1280x720,AUDIO=\"a\"", "b.m3u8")),
        media("a.m3u8", 30, 6, -1), media("b.m3u8", 30, 6, -1), media("s.m3u8", 30, 6, -1));
    Simulation s = Simulation.of(l, List.of(Network.parse("500kbps")), BASE);
    assertEquals(List.of(), s.findings(), "with 400 kbps declared and nothing else known");
    assertTrue(s.qualities().get(0).averageKbps() <= 400, s.qualities().toString());
  }
}
