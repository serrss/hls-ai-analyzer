package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.report.ReportRenderer;
import ai.hlsanalyzer.testutil.Splices;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Playlists that are made to keep the analyzer busy. Each took between 10 s and a minute before. */
class HostileInputTest {

  private static final URI INPUT = URI.create("https://example.com/live/master.m3u8");
  private static final int SIZE = 1_000_000;
  private static final Duration LIMIT = TimeLimit.seconds(10);

  private final AtomicInteger requests = new AtomicInteger();

  private AnalysisReport analyze(String playlist) {
    Fetcher f = (uri, range, max) -> {
      requests.incrementAndGet();
      String body = uri.equals(INPUT) ? playlist
          : "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n";
      return new Response(uri, uri, 200, body.getBytes(StandardCharsets.UTF_8), "application/vnd.apple.mpegurl", 1,
          false);
    };
    return assertTimeoutPreemptively(LIMIT, () -> {
      AnalysisReport r = new Analyzer(f, new SegmentChecker(f, null, SegmentChecker.Sample.FIRST),
          new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1), null).analyze(INPUT);
      for (ReportRenderer.Format format : ReportRenderer.Format.values()) {
        ReportRenderer.of(format, false, Path.of("/work")).render(r.redacted());
      }
      return r;
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {"//", "//a@", "/a=", "http://", "/../", "/./", "a/../"})
  void longPaths(String part) {
    String uri = part.repeat(SIZE / part.length());
    analyze("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://example.com/" + uri
        + "\"\n#EXTINF:6,\nhttps://example.com/" + uri + "\n#EXT-X-ENDLIST\n");
  }

  @ParameterizedTest
  @ValueSource(strings = {",", "a,", "A=,", "A=\"\",", "A=\"\"x,", "=,"})
  void longAttributeLists(String part) {
    AnalysisReport r = analyze("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-DATERANGE:" + part.repeat(SIZE / part.length())
        + "\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n");
    long problems = r.findings().stream().map(Finding::code).filter("ATTRIBUTE_LIST_MALFORMED"::equals).count();
    assertTrue(problems <= 21, problems + " findings about one line");
  }

  /** The analysis ended with a StackOverflowError. */
  @ParameterizedTest
  @ValueSource(strings = {"/", "/A", "/A/AA"})
  void aLongListOfChannels(String part) {
    analyze("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"A\",URI=\"a.m3u8\",CHANNELS=\"2" + part.repeat(SIZE / part.length())
        + "\"\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO=\"a\"\nv.m3u8\n");
  }

  /** All variants have the same media, and all renditions are in it. */
  @Test
  void manyVariantsWithManyRenditions() {
    StringBuilder b = new StringBuilder("#EXTM3U\n");
    for (int i = 0; i < 16_000; i++) {
      b.append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"").append(i).append("\",CHANNELS=\"2\"\n")
          .append("#EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO=\"a\"\nv.m3u8\n");
    }
    analyze(b.toString());
  }

  private static final String RANGE = "\",START-DATE=\"2026-01-01T00:00:00Z\"";

  /** The findings about the line that has the most. */
  private long mostForOneLine(String ranges) {
    AnalysisReport r = analyze("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z\n" + ranges
        + "#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n");
    return r.findings().stream().map(Finding::line).filter(Objects::nonNull)
        .collect(Collectors.groupingBy(l -> l, Collectors.counting())).values().stream().mapToLong(n -> n).max().orElse(0);
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "0x,", "FC"})
  void aLongSpliceMessage(String part) {
    long most = mostForOneLine("#EXT-X-DATERANGE:ID=\"a" + RANGE + ",SCTE35-OUT=0xFC" + part.repeat(SIZE / part.length()) + "\n");
    assertTrue(most >= 1 && most <= 5, most + " findings about one line");
  }

  @Test
  void manySpliceMessagesThatCannotBeRead() {
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < 20_000; i++) {
      b.append("#EXT-X-DATERANGE:ID=\"").append(i).append(RANGE).append(",SCTE35-OUT=0x00,SCTE35-IN=0x00,SCTE35-CMD=0x00\n");
    }
    long most = mostForOneLine(b.toString());
    assertTrue(most >= 1 && most <= 5, most + " findings about one line");
  }

  @Test
  void spliceMessagesWithManyDescriptors() {
    String out = Splices.signal(IntStream.range(0, 200).mapToObj(i -> Splices.segmentation(i, 0x30, null)).toArray(String[]::new));
    String in = Splices.signal(IntStream.range(0, 200).mapToObj(i -> Splices.segmentation(i, 0x31, null)).toArray(String[]::new));
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < 500; i++) {
      b.append("#EXT-X-DATERANGE:ID=\"out").append(i).append(RANGE).append(",SCTE35-OUT=").append(out).append('\n');
      b.append("#EXT-X-DATERANGE:ID=\"in").append(i).append(RANGE).append(",DURATION=1,SCTE35-IN=").append(in).append('\n');
    }
    long most = mostForOneLine(b.toString());
    assertTrue(most <= 5, most + " findings about one line");
  }

  @Test
  void manyKeys() {
    StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
    for (int i = 0; b.length() < 8 * SIZE; i++) {
      b.append("#EXT-X-KEY:METHOD=AES-128,URI=\"k").append(i).append("\"\n#EXTINF:6,\ns").append(i).append(".ts\n");
    }
    analyze(b.append("#EXT-X-ENDLIST\n").toString());
  }

  @Test
  void aMasterPlaylistCannotCauseAnyNumberOfRequests() {
    StringBuilder b = new StringBuilder("#EXTM3U\n");
    for (int i = 0; i < 20_000; i++) {
      b.append("#EXT-X-STREAM-INF:BANDWIDTH=1000\nhttps://example.net/").append(i).append(".m3u8\n");
    }
    AnalysisReport r = analyze(b.toString());
    assertEquals(1 + Analyzer.MAX_PLAYLISTS, requests.get());
    assertTrue(r.notes().contains("The master playlist lists 20000 media playlists. Only the first 500 were checked."),
        r.notes().toString());
  }
}
