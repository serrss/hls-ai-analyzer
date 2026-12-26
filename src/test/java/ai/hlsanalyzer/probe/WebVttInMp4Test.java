package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.CaptionMedia.track;
import static ai.hlsanalyzer.testutil.DrmMedia.ascii;
import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.init;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import ai.hlsanalyzer.analysis.AnalysisOptions;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Analyzer;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.CaptionMedia;
import ai.hlsanalyzer.testutil.CaptionMedia.Sample;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Subtitles as DASH has them: WebVTT in a track of an MP4 file. HLS has WebVTT only as files of text, and IMSC in MP4. */
class WebVttInMp4Test {

  private static final String BASE = "https://example.com/subs/";
  private static final String CODE = "WEBVTT_IN_MP4";
  private static final String MESSAGE = "These subtitles are WebVTT inside of MP4. In HLS, WebVTT is always a text file, and only IMSC is in MP4, "
      + "so players don't have to know this and can show nothing.";
  /** A sample with one cue, as ISO/IEC 14496-30 has it. */
  private static final byte[] CUE = box("vttc", box("payl", ascii("Hello")));

  private static byte[] segment(int number, byte[] sample) {
    long start = number * 6L * CaptionMedia.TIMESCALE;
    return CaptionMedia.segment(new Sample[] {new Sample(start, start, 6L * CaptionMedia.TIMESCALE, sample)});
  }

  private static MapFetcher files(byte[] init, byte[]... segments) {
    MapFetcher net = new MapFetcher();
    if (init != null) {
      net.ok(BASE + "init.mp4", init, "video/mp4");
    }
    for (int i = 0; i < segments.length; i++) {
      net.ok(BASE + i + ".m4s", segments[i], "video/mp4");
    }
    return net;
  }

  private static String playlist(int segments) {
    StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n#EXT-X-MAP:URI=\"init.mp4\"\n");
    for (int i = 0; i < segments; i++) {
      b.append("#EXTINF:6,\n").append(i).append(".m4s\n");
    }
    return b + "#EXT-X-ENDLIST\n";
  }

  private static SegmentChecker.Result check(MapFetcher net, String playlist) {
    return new SegmentChecker(net, null).check(PlaylistParser.parse(playlist, URI.create(BASE + "en.m3u8")), null, 5);
  }

  private static List<Finding> found(byte[] init, byte[]... segments) {
    return Fixtures.withCode(check(files(init, segments), playlist(segments.length)).findings(), CODE);
  }

  // ---------------------------------------------------------------- the finding

  @Test
  void webVttInATrack() {
    SegmentChecker.Result r = check(files(init(track(1, "text", "wvtt")), segment(0, CUE)), playlist(1));
    assertEquals(List.of(new Finding(Severity.WARNING, CODE, MESSAGE, BASE + "0.m4s", null, "RFC 8216 §3.5")), Fixtures.withCode(r.findings(), CODE));
    assertEquals("fmp4", r.segments().get(0).container().format());
    assertNull(r.segments().get(0).cues(), "nobody reads them");
  }

  /** Not only in files that have nothing else. */
  @Test
  void nextToPictures() {
    Sample[] pictures = {new Sample(0, 0, 3600, new byte[] {0, 0, 0, 1, 9})};
    Sample[] texts = {new Sample(0, 0, 6L * CaptionMedia.TIMESCALE, CUE)};
    assertEquals(1, found(init(track(1, "vide", "avc1"), track(2, "text", "wvtt")), CaptionMedia.segment(pictures, texts)).size());
  }

  // ---------------------------------------------------------------- what is close to it, and fine

  @ParameterizedTest
  @CsvSource({"subt, stpp", "text, tx3g", "sbtl, tx3g", "clcp, c608", "vide, avc1", "soun, mp4a", "meta, urim"})
  void otherTracks(String handler, String format) {
    assertEquals(List.of(), found(init(track(1, handler, format)), segment(0, CUE)));
  }

  /** The letters say nothing when they aren't the format of a track. */
  @Test
  void theLettersSomewhereElse() {
    byte[] pictures = track(1, "vide", "avc1");
    assertEquals(List.of(), found(join(init(pictures), box("free", ascii("wvtt"), box("wvtt"))), segment(0, ascii("wvtt"))));
    assertEquals(List.of(), found(join(box("wvtt"), init(pictures)), segment(0, box("wvtt", CUE))));
  }

  private static byte[] text(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void filesOfText() {
    String header = "WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:0\n\n";
    String cue = "00:00:01.000 --> 00:00:02.000\nwvtt\n";
    MapFetcher net = new MapFetcher().ok(BASE + "0.vtt", text(header + cue), "text/vtt").ok(BASE + "1.vtt", text(cue), "text/vtt")
        .ok(BASE + "header.vtt", text(header), "text/vtt")
        .ok(BASE + "0.m4s", text(header + cue), "text/vtt");
    String head = "#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:6\n";
    assertEquals(List.of(), check(net, head + "#EXTINF:6,\n0.vtt\n#EXT-X-ENDLIST\n").findings());
    // RFC 8216 §3.5: the header can be in EXT-X-MAP.
    SegmentChecker.Result r = check(net, head + "#EXT-X-MAP:URI=\"header.vtt\"\n#EXTINF:6,\n1.vtt\n#EXT-X-ENDLIST\n");
    assertEquals(List.of(), Fixtures.withCode(r.findings(), CODE));
    assertEquals(1, r.segments().get(0).cues().count());
    assertEquals(List.of(), Fixtures.withCode(check(net, head + "#EXTINF:6,\n0.m4s\n#EXT-X-ENDLIST\n").findings(), CODE), "text with the name of an MP4 file");
  }

  @Test
  void withoutItsInitializationSection() {
    SegmentChecker.Result r = check(files(null, segment(0, CUE)), playlist(1));
    assertEquals(List.of(), Fixtures.withCode(r.findings(), CODE));
    assertFalse(r.findings().isEmpty(), "but something is said about the missing file");
    assertEquals(List.of(), found(new byte[0], segment(0, CUE)));
    assertEquals(List.of(), found(text("<html>"), segment(0, CUE)));
  }

  // ---------------------------------------------------------------- the whole stream

  /** It is about the track, so more segments don't make more findings. */
  @Test
  void inAStream() throws Exception {
    String master = "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"English\",LANGUAGE=\"en\",URI=\"en.m3u8\"\n"
        + "#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"avc1.64001f,mp4a.40.2,wvtt\",SUBTITLES=\"s\"\nvideo.m3u8\n";
    MapFetcher net = files(init(track(1, "text", "wvtt")), segment(0, CUE), segment(1, CUE), segment(2, CUE)).ok(BASE + "master.m3u8", master)
        .ok(BASE + "en.m3u8", playlist(3))
        .ok(BASE + "video.m3u8", "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nv.ts\n#EXT-X-ENDLIST\n").status(BASE + "v.ts", 200);
    for (int segments : List.of(0, 1, 3)) {
      AnalysisReport r = new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, segments, 1), s -> { })
          .analyze(URI.create(BASE + "master.m3u8"));
      List<Finding> found = Fixtures.withCode(r.findings(), CODE);
      assertEquals(segments == 0 ? 0 : 1, found.size(), segments + " segments: " + found);
      found.forEach(f -> assertEquals(segments - 1, f.alsoIn().size(), f.toString()));
    }
  }
}
