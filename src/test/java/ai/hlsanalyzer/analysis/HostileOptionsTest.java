package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.CrossOrigin;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.HttpFetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.probe.LoudnessMeter;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.CaptionMedia;
import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.validate.Finding;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Files that are made to keep {@code --origin}, {@code --loudness} and {@code --subtitles} busy. The limits are those of {@link HostileInputTest}. */
class HostileOptionsTest {

  private static final String BASE = "https://example.com/show/";
  private static final int SIZE = 1_000_000;
  private static final Duration LIMIT = TimeLimit.seconds(10);
  private static final String HEAD = "#EXTM3U\n#EXT-X-VERSION:8\n#EXT-X-TARGETDURATION:6\n";
  private static final String END = "#EXT-X-ENDLIST\n";
  private static final AnalysisOptions OPTIONS = new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1);

  /** Two megabytes. A playlist may have 16. */
  private static final String LONG = IntStream.range(0, 2 * SIZE / 20).mapToObj(i -> "#EXTINF:6,\n" + i + ".ts\n").collect(Collectors.joining());

  @TempDir
  static Path programs;
  private static String ffmpeg;

  /** One megabyte of the same. */
  private static String fill(String part) {
    return part.repeat(SIZE / part.length());
  }

  /** One megabyte of lines that have a number. */
  private static String fill(IntFunction<String> part) {
    StringBuilder b = new StringBuilder();
    for (int i = 0; b.length() < SIZE; i++) {
      b.append(part.apply(i));
    }
    return b.toString();
  }

  private static byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] noise(String head) {
    byte[] b = new byte[SIZE];
    new Random(5).nextBytes(b);
    System.arraycopy(bytes(head), 0, b, 0, head.length());
    return b;
  }

  // ---------------------------------------------------------------- --subtitles

  @Nested
  class TextOfSubtitles {

    private static final String CUE = "WEBVTT\n\n00:01.000 --> 00:02.000\n";

    private Subtitles.Track read(byte[] file, boolean imsc) {
      MapFetcher net = new MapFetcher().ok(BASE + "init.mp4", CaptionMedia.imscInit(), "video/mp4").ok(BASE + "a.sub", file, imsc ? "video/mp4" : "text/vtt");
      net.ok(BASE + "a.m3u8", "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:600\n" + (imsc ? "#EXT-X-MAP:URI=\"init.mp4\"\n" : "") + "#EXTINF:600,\na.sub\n"
          + END);
      net.ok(BASE + "master.m3u8", "#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"A\",LANGUAGE=\"en\",URI=\"a.m3u8\"\n"
          + "#EXT-X-STREAM-INF:BANDWIDTH=1,SUBTITLES=\"s\"\na.m3u8\n");
      return assertTimeoutPreemptively(LIMIT, () -> {
        Analyzer analyzer = new Analyzer(net, new SegmentChecker(net, null, SegmentChecker.Sample.FIRST), OPTIONS, null);
        AnalysisReport report = analyzer.analyze(URI.create(BASE + "master.m3u8"));
        return new SubtitleChecker(net, 4, null).check(report, analyzer.documents()).subtitles().tracks().get(0);
      });
    }

    private Subtitles.Track read(String file) {
      return read(bytes(file), false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"<", "<a ", "</", "&", "&amp;", "&#1", "{\\", "{\\a}", "Ã", "Ã©", "â€", "a'", "a ", "\u0301", "--", "中", "\uFFFD"})
    void oneLongLine(String part) {
      assertEquals(1, read(CUE + fill(part) + "\n").texts());
    }

    /** The code of another format, which never ends. */
    @Test
    void codesWithoutAnEnd() {
      assertEquals(1, read(CUE + "{\\an8 ".repeat(SIZE / 10) + "\n").texts());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "-->\n", "a\n", "00:01.000 --> 00:02.000\n", "00:01.000 --> 00:02.000\na\n\n", "NOTE\n\n", "STYLE\n",
        "X-TIMESTAMP-MAP=MPEGTS:1,LOCAL:00:00:00.000\n"})
    void manyLines(String line) {
      assertTrue(read("WEBVTT\n\n" + fill(line)).texts() <= 1);
    }

    @Test
    void textsThatAllOverlap() {
      assertTrue(read("WEBVTT\n\n" + fill(i -> String.format("00:00:00.%03d --> 99:00:00.000%ntext %d%n%n", i % 1000, i))).texts() > 10_000);
    }

    /** Only the second one is new to a viewer, and to find that out, each line is compared with the text before. */
    @Test
    void twoTextsWithManyLines() {
      assertEquals(2, read("WEBVTT\n\n00:01.000 --> 00:05.000\n" + "a\n".repeat(SIZE / 4) + "\n00:02.000 --> 00:06.000\n" + "b\n".repeat(SIZE / 4)).texts());
    }

    @Test
    void brokenUtf8() {
      assertEquals(1, read(noise(CUE + "Hello"), false).files());
    }

    @Test
    void hugeNumbers() {
      assertEquals(1, read("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:999999999999999,LOCAL:99999999:59:59.999\n\n00:00.000 --> 99999999:00:00.000\none\n").files());
      assertEquals(0, read("WEBVTT\n\n" + "9".repeat(SIZE) + ":00:00.000 --> " + "9".repeat(SIZE) + ":00:01.000\none\n").texts());
    }

    @ParameterizedTest
    @ValueSource(strings = {"a<br/>", "<span>a</span> ", "&amp;", "a ", "<br/>", "<metadata/>"})
    void oneLongTextInImsc(String part) {
      assertTrue(read(CaptionMedia.imsc(0, 600, CaptionMedia.ttml("", "<p begin=\"1s\" end=\"2s\">" + fill(part) + "</p>")), true).texts() <= 1);
    }

    @Test
    void elementsInEachOtherInImsc() {
      int deep = SIZE / 13;
      read(CaptionMedia.imsc(0, 600, CaptionMedia.ttml("", "<p begin=\"1s\" end=\"2s\">" + "<span>".repeat(deep) + "a" + "</span>".repeat(deep) + "</p>")), true);
      read(CaptionMedia.imsc(0, 600, CaptionMedia.ttml("", fill("<p begin=\"1s\" end=\"2s\">a</p>"))), true);
    }

    /** Only 300 of its files are read. */
    @Test
    void aVeryLongPlaylist() {
      byte[] playlist = bytes(HEAD + LONG + END);
      byte[] text = bytes(CUE + "Hello\n");
      assertEquals(300, check((uri, range, max) -> new Response(uri, uri, 200, uri.getPath().endsWith(".m3u8") ? playlist : text, "text/vtt", 1, false))
          .subtitles().tracks().get(0).files());
    }

    /** What a playlist says that is given directly. */
    private AnalysisReport check(Fetcher net) {
      return assertTimeoutPreemptively(LIMIT, () -> {
        Analyzer analyzer = new Analyzer(net, new SegmentChecker(net, null, SegmentChecker.Sample.FIRST), OPTIONS, null);
        return new SubtitleChecker(net, 1, null).check(analyzer.analyze(URI.create(BASE + "a.m3u8")), analyzer.documents());
      });
    }

    /** Memory isn't endless: the note says why the rest wasn't read. */
    @Test
    void moreTextThanItKeeps() {
      MapFetcher net = new MapFetcher();
      StringBuilder p = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
      byte[] file = bytes(CUE + "word ".repeat(1_400_000) + "\n");
      for (int i = 0; i < 6; i++) {
        net.ok(BASE + i + ".vtt", file, "text/vtt");
        p.append("#EXTINF:6,\n").append(i).append(".vtt\n");
      }
      net.ok(BASE + "a.m3u8", p + END);
      AnalysisReport report = check(net);
      assertTrue(report.notes().toString().contains("could not be read: there is too much text."), report.notes().toString());
    }
  }

  // ---------------------------------------------------------------- --loudness

  @Nested
  class AdsInAPlaylist {

    @BeforeAll
    static void program() throws IOException {
      ffmpeg = FakeProgram.write(programs, "ffmpeg", "exec awk 'BEGIN { for (i = 0; i < 60; i++) printf \"[Parsed_ebur128_0 @ 0x1] t: %d  TARGET:-23 LUFS   "
          + " M: -23.0 S: -23.0\\n\", i }' >&2").toString();
    }

    private AnalysisReport measure(byte[] playlist) {
      Fetcher f = (uri, range, max) -> new Response(uri, uri, 200, uri.getPath().endsWith("live.m3u8") ? playlist : new byte[] {0x47}, "video/mp2t", 1, false);
      return assertTimeoutPreemptively(LIMIT, () -> {
        Analyzer analyzer = new Analyzer(f, new SegmentChecker(f, null, SegmentChecker.Sample.FIRST), OPTIONS, null);
        AnalysisReport report = analyzer.analyze(URI.create(BASE + "live.m3u8"));
        return new LoudnessChecker(f, new LoudnessMeter(ffmpeg, Duration.ofSeconds(20)), 4, null).check(report, analyzer.documents(), 3);
      });
    }

    private AnalysisReport measure(String playlist) {
      return measure(bytes(HEAD + playlist + END));
    }

    @Test
    void thousandsOfBreaks() {
      for (IntFunction<String> part : List.<IntFunction<String>>of(i -> "#EXT-X-DISCONTINUITY\n#EXTINF:6,\n" + (i % 2 == 0 ? "film/" : "ad/") + i + ".ts\n",
          i -> "#EXT-X-DISCONTINUITY\n#EXTINF:6,\n" + (i % 2 == 0 ? "film" : "ad" + i) + "/1.ts\n", i -> (i % 2 == 0 ? "#EXT-X-CUE-OUT:6\n" : "#EXT-X-CUE-IN\n")
          + "#EXTINF:6,\n" + i + ".ts\n")) {
        String playlist = HEAD + fill(part) + END;
        assertTrue(assertTimeoutPreemptively(LIMIT, () -> AdBreaks.of(PlaylistParser.parse(playlist, URI.create(BASE + "live.m3u8"))).size()) > 10_000);
      }
    }

    /** Only a few of them are measured. */
    @Test
    void moreBreaksThanItMeasures() {
      AnalysisReport report = measure(IntStream.range(0, 2000).mapToObj(i -> (i % 2 == 0 ? "#EXT-X-CUE-OUT:6\n" : "#EXT-X-CUE-IN\n") + "#EXTINF:6,\n" + i
          + ".ts\n").collect(Collectors.joining()));
      assertTrue(report.notes().contains("--loudness: 1000 ad breaks were found, and the first 5 were measured."), report.notes().toString());
    }

    @Test
    void aVeryLongPlaylist() {
      assertTrue(measure(LONG).notes().stream().anyMatch(n -> n.startsWith("--loudness: no ads were found.")));
    }

    @Test
    void thousandsOfDateRanges() {
      Instant start = Instant.parse("2026-01-01T10:00:00Z");
      measure(fill(i -> "#EXT-X-PROGRAM-DATE-TIME:" + start.plusSeconds(i * 6L) + "\n" + (i % 5 == 0 ? "" : "#EXT-X-DATERANGE:ID=\"" + i + "\",START-DATE=\""
          + start.plusSeconds(i * 6L) + "\",DURATION=6,SCTE35-OUT=0xFC30\n") + "#EXTINF:6,\n" + i + ".ts\n"));
    }

    @Test
    void thousandsOfInterstitials() {
      measure("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T10:00:00Z\n#EXTINF:6,\n0.ts\n" + fill(i -> "#EXT-X-DATERANGE:ID=\"" + i
          + "\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T10:00:06Z\",DURATION=6,X-ASSET-URI=\"ad" + i + ".m3u8\"\n")
          + "#EXTINF:6,\n1.ts\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-CUE-OUT:30\n", "#EXT-X-CUE-OUT-CONT:1/30\n", "#EXT-X-CUE-OUT:30\n#EXT-X-CUE-IN\n", "#EXT-X-DISCONTINUITY\n"})
    void tagsWithoutASegment(String tags) {
      measure("#EXTINF:6,\n0.ts\n" + fill(tags) + "#EXTINF:6,\n1.ts\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"9", "DURATION=", "DURATION=1", "1.", ",", "\"", "1,"})
    void oneLongLine(String part) {
      measure("#EXTINF:6,\n0.ts\n#EXT-X-CUE-OUT:" + fill(part) + "\n#EXTINF:6,\n1.ts\n#EXT-X-CUE-IN\n#EXTINF:6,\n2.ts\n");
      measure("#EXTINF:6,\nfilm/0.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:6,\n" + "a1/".repeat(100_000) + "1.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:6,\nfilm/2.ts\n");
    }

    @Test
    void hugeNumbers() {
      measure("#EXTINF:1e308,\n0.ts\n#EXTINF:99999999999999999999,\n1.ts\n#EXT-X-CUE-OUT:999999\n#EXTINF:0,\n2.ts\n"
          + "#EXT-X-CUE-OUT-CONT:999999/999999\n#EXTINF:-5,\n3.ts\n#EXT-X-PROGRAM-DATE-TIME:+999999999-12-31T23:59:59Z\n"
          + "#EXT-X-DATERANGE:ID=\"1\",START-DATE=\"-999999999-01-01T00:00:00Z\",DURATION=1e300,SCTE35-OUT=0xFC30\n#EXTINF:6,\n4.ts\n");
    }

    @Test
    void brokenUtf8() {
      measure(noise(HEAD + "#EXTINF:6,\n0.ts\n#EXT-X-CUE-OUT:"));
    }
  }

  // ---------------------------------------------------------------- --origin

  @Nested
  class ServersToAsk {

    private static final String PAGE = "https://www.example.org";

    /** Each segment comes from another server, and none of them allows anything. A hundred have to do. */
    @Test
    void thousandsOfServers() {
      AtomicInteger asked = new AtomicInteger();
      Fetcher f = server(IntStream.range(0, 5000).mapToObj(i -> "#EXTINF:6,\nhttps://h" + i + ".example.com/1.ts\n").collect(Collectors.joining()), asked);
      AnalysisReport report = check(f, URI.create(BASE + "a.m3u8"), PAGE);
      assertTrue(report.notes().stream().anyMatch(n -> n.startsWith("--origin: requested 100 file(s) from ") && n.length() < 1000), report.notes().toString());
      assertEquals(100, asked.get());
    }

    /** All of its segments are on one server. */
    @Test
    void aVeryLongPlaylist() {
      AtomicInteger asked = new AtomicInteger();
      check(server(LONG, asked), URI.create(BASE + "a.m3u8"), PAGE);
      assertEquals(2, asked.get(), "the playlist and a segment");
    }

    /** Answers everything with this playlist, and allows no page anything. */
    private static Fetcher server(String playlist, AtomicInteger asked) {
      byte[] body = bytes(HEAD + playlist + END);
      return new Fetcher() {
        @Override
        public Response get(URI uri, String range, long max) {
          return new Response(uri, uri, 200, body, "application/vnd.apple.mpegurl", 1, false);
        }

        @Override
        public CrossOrigin crossOrigin(URI uri, String range, String origin) {
          asked.incrementAndGet();
          return new CrossOrigin(uri, 200, origin, List.of(), false, false);
        }
      };
    }

    private AnalysisReport check(Fetcher f, URI uri, String page) {
      return assertTimeoutPreemptively(LIMIT, () -> {
        Analyzer analyzer = new Analyzer(f, new SegmentChecker(f, null, SegmentChecker.Sample.FIRST), OPTIONS, null);
        AnalysisReport report = analyzer.analyze(uri);
        return new CorsChecker(f, 4, null).check(report, analyzer.documents(), page);
      });
    }

    /** An answer with headers that never seem to end. */
    @ParameterizedTest
    @ValueSource(strings = {",", "a,", " ", "null,", "https://www.example.org,", "*"})
    void longHeaders(String part) throws Exception {
      String value = "x" + part.repeat(60_000 / part.length()) + "x";
      try (TestServer server = TestServer.start()) {
        server.route("/a.m3u8", exchange -> {
          exchange.getResponseHeaders().add("Access-Control-Allow-Origin", value);
          exchange.getResponseHeaders().add("Vary", value);
          TestServer.send(exchange, 200, "application/vnd.apple.mpegurl", bytes(HEAD + "#EXTINF:6,\n1.ts\n" + END));
        });
        List<Finding> found = check(new HttpFetcher(Duration.ofSeconds(5), "test", false), server.uri("/a.m3u8"), "http://www.example.org").findings().stream()
            .filter(x -> x.code().startsWith("CORS_")).toList();
        assertEquals(1, found.size());
        assertTrue(found.get(0).message().length() < 500, "the message repeats the whole header");
      }
    }
  }
}
