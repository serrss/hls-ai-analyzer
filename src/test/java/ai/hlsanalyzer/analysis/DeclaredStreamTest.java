package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.FfmpegSupport.assumeFfmpeg;
import static ai.hlsanalyzer.testutil.FfmpegSupport.clip;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.hlsanalyzer.probe.ProbeResult;
import ai.hlsanalyzer.probe.ProbeResult.StreamInfo;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.FfprobeSupport;
import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.MapFetcher;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A real HDR clip with 5.1 sound, which ffmpeg makes for this test, and master playlists that describe it well and badly. */
@Timeout(60)
class DeclaredStreamTest {

  private static final String BASE = "https://example.com/v/";

  @TempDir
  Path dir;

  private final MapFetcher net = new MapFetcher();

  private AnalysisReport analyze(String channels, String attributes) throws Exception {
    net.ok(BASE + "master.m3u8", "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",CHANNELS=\"" + channels
        + "\"\n#EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=160x90,CODECS=\"hvc1.2.4.L60.B0,mp4a.40.2\",AUDIO=\"a\"" + attributes + "\nhdr.m3u8\n");
    return new Analyzer(net, new SegmentChecker(net, FfprobeSupport.ffprobe()), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 1), null)
        .analyze(URI.create(BASE + "master.m3u8"));
  }

  private static List<String> found(AnalysisReport r) {
    return r.findings().stream().map(f -> f.severity() + " " + f.code() + " " + f.source().replace(BASE, "")).sorted().toList();
  }

  /** One second of HDR10 with 60 pictures. Skipped when this ffmpeg can't encode HEVC. */
  @Test
  void hdrWithSurroundSound() throws Exception {
    assumeFfmpeg();
    List<byte[]> parts = Fmp4.split(Files.readAllBytes(clip(dir.resolve("hdr.mp4"),
        List.of("testsrc2=size=160x90:rate=60", "sine=sample_rate=48000,aformat=channel_layouts=5.1"), "-c:v", "libx265", "-preset", "ultrafast",
        "-pix_fmt", "yuv420p10le", "-tag:v", "hvc1", "-x265-params", "log-level=error:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc",
        "-c:a", "aac", "-t", "1", "-movflags", "+frag_keyframe+empty_moov+default_base_moof", "-f", "mp4")));
    assertEquals(2, parts.size(), "an initialization section and one fragment");
    net.ok(BASE + "hdr.m3u8", "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-MAP:URI=\"init.mp4\"\n"
        + "#EXTINF:1,\n0.m4s\n#EXT-X-ENDLIST\n").ok(BASE + "init.mp4", parts.get(0), "video/mp4").ok(BASE + "0.m4s", parts.get(1), "video/mp4");

    AnalysisReport wrong = analyze("2", "");
    assertEquals(List.of("ERROR VIDEO_RANGE_MISMATCH 0.m4s", "WARNING CHANNELS_MISMATCH 0.m4s", "WARNING FRAME_RATE_MISSING 0.m4s"), found(wrong), describe(wrong.findings()));

    ProbeResult probe = wrong.playlists().stream().filter(p -> p.role().equals("variant")).findFirst().orElseThrow().segments().get(0).probe();
    StreamInfo video = probe.ofType("video").get(0);
    assertEquals("smpte2084", video.transfer());
    assertEquals(60.0, video.picturesPerSecond(), 0.1);
    assertEquals(6, probe.ofType("audio").get(0).channels());

    AnalysisReport right = analyze("6", ",VIDEO-RANGE=PQ,FRAME-RATE=60.000");
    assertEquals(List.of(), found(right), describe(right.findings()));
  }
}
