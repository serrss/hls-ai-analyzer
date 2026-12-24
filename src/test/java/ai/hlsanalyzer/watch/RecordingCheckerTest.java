package ai.hlsanalyzer.watch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Analyzer;
import ai.hlsanalyzer.fetch.Recording;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Sessions of players, healthy ones first of all: a recording of a good stream must not give findings. */
class RecordingCheckerTest {

  private static final String BASE = "https://cdn.example.com/live/";
  private static final String VIDEO = "CODECS=\"avc1.4d401f,mp4a.40.2\",AUDIO=\"a\",RESOLUTION=";
  private static final String[] MASTER = {"#EXTM3U",
      "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio.m3u8\"",
      "#EXT-X-STREAM-INF:BANDWIDTH=3000000," + VIDEO + "1280x720", "high.m3u8",
      "#EXT-X-STREAM-INF:BANDWIDTH=900000," + VIDEO + "640x360", "low.m3u8",
      "#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=90000,CODECS=\"avc1.4d401f\",RESOLUTION=640x360,URI=\"iframes.m3u8\""};

  @TempDir
  Path dir;

  private Recording read(Har har) throws Exception {
    return Recording.read(har.write(dir.resolve("session.har")));
  }

  private AnalysisReport check(Har har) throws Exception {
    Recording r = read(har);
    URI root = RecordingChecker.streams(r).get(0).uri();
    return RecordingChecker.check(r, root, new Analyzer(r, new SegmentChecker(r, null),
        new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1, 1, 3), null).analyze(root));
  }

  private static List<String> codes(AnalysisReport r) {
    return r.findings().stream().map(Finding::code).toList();
  }

  private static String note(AnalysisReport r, String part) {
    return r.notes().stream().filter(n -> n.contains(part)).findFirst().orElse("");
  }

  /** Four segments of a live stream. */
  private static String[] live(int sequence, String prefix) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6",
        "#EXT-X-MEDIA-SEQUENCE:" + sequence));
    for (int i = sequence; i < sequence + 4; i++) {
      l.addAll(List.of("#EXTINF:6,", prefix + i + ".ts"));
    }
    return l.toArray(String[]::new);
  }

  private static String[] ended(String[] playlist) {
    List<String> l = new ArrayList<>(List.of(playlist));
    l.add("#EXT-X-ENDLIST");
    return l.toArray(String[]::new);
  }

  /** Low latency: 15 segments up to {@code last}, and {@code parts} parts of the next. With {@code skip}, a delta update. */
  private static String[] lowLatency(int last, int parts, boolean skip) {
    int first = last - 14;
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:9", "#EXT-X-TARGETDURATION:6",
        "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,HOLD-BACK=18,CAN-SKIP-UNTIL=36", "#EXT-X-PART-INF:PART-TARGET=1.0",
        "#EXT-X-MEDIA-SEQUENCE:" + first));
    if (skip) {
      l.add("#EXT-X-SKIP:SKIPPED-SEGMENTS=9");
    }
    int listed = skip ? first + 9 : first;
    l.add("#EXT-X-PROGRAM-DATE-TIME:" + Instant.parse("2026-01-01T12:00:00Z").plusSeconds(6L * listed));
    for (int s = listed; s <= last; s++) {
      for (int p = 0; s == last && p < 6; p++) {
        l.add("#EXT-X-PART:DURATION=1.0,INDEPENDENT=YES,URI=\"s" + s + "." + p + ".ts\"");
      }
      l.addAll(List.of("#EXTINF:6,", "s" + s + ".ts"));
    }
    for (int p = 0; p < parts; p++) {
      l.add("#EXT-X-PART:DURATION=1.0,INDEPENDENT=YES,URI=\"s" + (last + 1) + "." + p + ".ts\"");
    }
    l.add("#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"s" + (last + 1) + "." + parts + ".ts\"");
    return l.toArray(String[]::new);
  }

  // ---------------------------------------------------------------- which stream

  @Test
  void whatAMasterPlaylistListsIsNoStreamOfItsOwn() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER);
    for (String name : List.of("high", "low", "audio", "iframes")) {
      har.playlist(BASE + name + ".m3u8", ended(live(0, name))).loaded(BASE + name + "0.ts", 1);
    }
    List<RecordingChecker.Stream> streams = RecordingChecker.streams(read(har));
    assertEquals(List.of(new RecordingChecker.Stream(URI.create(BASE + "master.m3u8"), 9)), streams);
  }

  @Test
  void theStreamWithTheMostRequestsComesFirst() throws Exception {
    Har har = new Har().playlist("https://a.example.com/a.m3u8", ended(live(0, "a"))).playlist("https://b.example.com/b.m3u8", ended(live(0, "b")))
        .loaded("https://b.example.com/b0.ts", 1).loaded("https://b.example.com/b1.ts", 1).loaded("https://a.example.com/a0.ts", 1)
        .playlist("https://c.example.com/c.m3u8", ended(live(0, "c")));
    assertEquals(List.of("b", "a", "c"), RecordingChecker.streams(read(har)).stream().map(s -> s.uri().getHost().substring(0, 1)).toList());
  }

  @Test
  void aMediaPlaylistBehindARedirectBelongsToItsMaster() throws Exception {
    String edge = "https://edge.example.com/x/";
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER).redirect(BASE + "high.m3u8", edge + "high.m3u8")
        .playlist(edge + "high.m3u8", live(10, "h")).loaded(edge + "h10.ts", 1).failed(edge + "h11.ts", 404);
    assertEquals(1, RecordingChecker.streams(read(har)).size());
    AnalysisReport r = check(har);
    assertEquals(List.of("RECORDED_REQUEST_FAILED"), codes(r));
    assertTrue(note(r, "by quality").contains("1280x720 3.00 Mbps x1"), r.notes().toString());
  }

  // ---------------------------------------------------------------- healthy sessions

  @Test
  void aLongSessionWithAudioAndSwitchesThatEnds() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER);
    for (int i = 0; i < 30; i++) {
      String video = i / 10 == 1 ? "low" : "high";
      har.at(6 * i + 1).playlist(BASE + video + ".m3u8", live(10 + i, video)).playlist(BASE + "audio.m3u8", live(10 + i, "audio"))
          .loaded(BASE + video + (13 + i) + ".ts", 2).loaded(BASE + "audio" + (13 + i) + ".ts", 0.5);
    }
    har.at(181).playlist(BASE + "high.m3u8", ended(live(39, "high"))).playlist(BASE + "audio.m3u8", ended(live(39, "audio")));
    AnalysisReport r = check(har);
    assertEquals(List.of("STREAM_ENDED", "STREAM_ENDED"), codes(r), "only information, and nothing about the 60 s without high.m3u8");
    assertTrue(note(r, "by quality").endsWith("1280x720 3.00 Mbps x10, then 640x360 0.90 Mbps x10, then 1280x720 3.00 Mbps x10."),
        r.notes().toString());
    assertEquals(31, r.watch().reloads());
    assertEquals(29, r.watch().newSegments());
    assertTrue(r.watch().ended());
  }

  @Test
  void aPauseInWhichThePlaylistMovedOnEntirely() throws Exception {
    AnalysisReport r = check(new Har().playlist(BASE + "i.m3u8", live(10, "s")).at(6).playlist(BASE + "i.m3u8", live(11, "s"))
        .at(606).playlist(BASE + "i.m3u8", live(111, "s")).at(612).playlist(BASE + "i.m3u8", live(112, "s")));
    assertEquals(List.of(), codes(r));
    assertEquals(102, r.watch().newSegments());
  }

  @Test
  void aLowLatencySession() throws Exception {
    Har har = new Har().playlist(BASE + "i.m3u8", lowLatency(25, 0, false));
    int second = 1;
    for (int s = 26; s < 36; s++) {
      for (int part = 0; part < 6; part++) {
        har.at(second++).playlist(BASE + "i.m3u8?_HLS_msn=" + s + "&_HLS_part=" + part,
            part == 5 ? lowLatency(s, 0, false) : lowLatency(s - 1, part + 1, false)).loaded(BASE + "s" + s + "." + part + ".ts", 0.9);
      }
    }
    har.failed(BASE + "s30.2.ts", 404);
    AnalysisReport r = check(har);
    assertEquals(List.of("RECORDED_REQUEST_FAILED"), codes(r));
    assertTrue(r.findings().get(0).message().startsWith("1 of 61 part request(s)"), r.findings().toString());
    assertEquals(61, r.watch().reloads());
    assertEquals(10, r.watch().newSegments());
  }

  @Test
  void deltaUpdatesAreNotComparedWithTheUpdateBefore() throws Exception {
    Har har = new Har().playlist(BASE + "i.m3u8", lowLatency(25, 0, false));
    for (int s = 26; s < 40; s++) {
      har.at((s - 25) * 6).playlist(BASE + "i.m3u8?_HLS_msn=" + s + "&_HLS_skip=YES", lowLatency(s, 0, true));
    }
    har.failed(BASE + "s39.ts", 404);
    AnalysisReport r = check(har);
    assertEquals(List.of("RECORDED_REQUEST_FAILED"), codes(r), "but what they list counts");
  }

  @Test
  void twoPlayersWithTheSameStream() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "master.m3u8", MASTER);
    for (int i = 0; i < 10; i++) {
      har.at(6 * i + 2).playlist(BASE + "high.m3u8", live(10 + i, "h")).at(6 * i + 4).playlist(BASE + "high.m3u8", live(10 + i, "h"));
    }
    AnalysisReport r = check(har);
    assertEquals(List.of(), codes(r));
    assertEquals(20, r.watch().reloads());
  }

  @Test
  void seekingInARecordedVideo() throws Exception {
    Har har = new Har().playlist(BASE + "i.m3u8", ended(live(0, "s")));
    for (int s : new int[] {0, 1, 3, 0, 2}) {
      har.loaded(BASE + "s" + s + ".ts", 1);
    }
    AnalysisReport r = check(har.playlist(BASE + "i.m3u8", ended(live(0, "s"))));
    assertEquals(List.of(), codes(r));
    assertNull(r.watch(), "it isn't live");
    assertFalse(note(r, "7 requests").isEmpty(), r.notes().toString());
  }

  // ---------------------------------------------------------------- problems

  @Test
  void problemsInAnyOfThePlaylistsAreFound() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", live(10, "h")).playlist(BASE + "audio.m3u8", live(10, "a"))
        .at(7).playlist(BASE + "high.m3u8", live(11, "h")).playlist(BASE + "audio.m3u8", live(8, "a"))
        .at(13).playlist(BASE + "high.m3u8", live(12, "h")).failed(BASE + "audio.m3u8", 0).error("net::ERR_TIMED_OUT");
    AnalysisReport r = check(har);
    assertEquals(List.of("MEDIA_SEQUENCE_REGRESSED", "PLAYLIST_RELOAD_FAILED"), codes(r));
    assertTrue(r.findings().stream().allMatch(f -> f.source().equals(BASE + "audio.m3u8")), r.findings().toString());
  }

  @Test
  void failuresAreGroupedByKindAndReason() throws Exception {
    List<String> playlist = new ArrayList<>(List.of(ended(live(0, "s"))));
    playlist.set(1, "#EXT-X-VERSION:6");
    playlist.addAll(4, List.of("#EXT-X-MAP:URI=\"init.mp4\"", "#EXT-X-KEY:METHOD=AES-128,URI=\"https://keys.example.com/k\""));
    Har har = new Har().playlist(BASE + "i.m3u8", playlist.toArray(String[]::new)).failed(BASE + "init.mp4", 404).failed("https://keys.example.com/k", 403)
        .failed(BASE + "s0.ts", 404).failed(BASE + "s1.ts", 404).failed(BASE + "s2.ts", 500);
    List<String> messages = check(har).findings().stream().filter(f -> f.code().equals("RECORDED_REQUEST_FAILED")).map(f -> f.message()
        .replaceFirst(",.*", "")).sorted().toList();
    assertEquals(List.of("1 of 1 init section request(s) of the player failed with HTTP 404",
        "1 of 1 key request(s) of the player failed with HTTP 403", "1 of 3 segment request(s) of the player failed with HTTP 500",
        "2 of 3 segment request(s) of the player failed with HTTP 404"), messages);
  }

  @Test
  void manySwitchesAreShortened() throws Exception {
    Har har = new Har().playlist(BASE + "master.m3u8", MASTER).playlist(BASE + "high.m3u8", ended(live(0, "h"))).playlist(BASE + "low.m3u8", ended(live(0, "l")));
    for (int i = 0; i < 20; i++) {
      har.loaded(BASE + (i % 2 == 0 ? "h" : "l") + i % 4 + ".ts", 1);
    }
    assertTrue(note(check(har), "by quality").endsWith(", and 8 more change(s)."), check(har).notes().toString());
  }
}
