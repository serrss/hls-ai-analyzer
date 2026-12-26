package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fixtures.withCode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.probe.LoudnessMeter;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.FfmpegSupport;
import ai.hlsanalyzer.testutil.Fmp4;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Ads that are louder than the program. A shell script stands for ffmpeg: a segment says itself how loud it is and for how many
 * seconds, such as {@code -23 6}. The last tests measure real sound.
 */
class LoudnessCheckerTest {

  private static final String BASE = "https://example.com/v/";
  private static final String TEN = "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T10:00:00Z";
  private static final String NEXT = "#EXT-X-DISCONTINUITY";

  @TempDir
  static Path programs;
  /** What was measured at once: a line with the content of each file that ffmpeg got. */
  private static Path files;
  /** Where these files were. */
  private static Path places;
  private static String ffmpeg;

  @TempDir
  Path dir;

  private final MapFetcher net = new MapFetcher();

  /** Once for all tests, because some systems look at a new program for a while before they start it. */
  @BeforeAll
  static void program() throws IOException {
    files = programs.resolve("files");
    places = programs.resolve("places");
    ffmpeg = FakeProgram.write(programs, "ffmpeg", "while [ \"$1\" != -i ]; do shift; done",
        "exec awk -v files=" + FakeProgram.quoted(files) + " -v places=" + FakeProgram.quoted(places)
        + " '{ all = all $0 \" \" } $1 ~ /^-?[0-9.]+$/ { for (i = 0; i < $2 * 10; i++) "
            + "printf \"[Parsed_ebur128_0 @ 0x1] t: %d  TARGET:-23 LUFS    M: %s S: -23.0\\n\", i, $1 } END { print all >> files; print FILENAME >> places "
            + "}' \"$2\" >&2").toString();
  }

  @BeforeEach
  void forget() throws IOException {
    Files.deleteIfExists(files);
    Files.deleteIfExists(places);
  }

  private static List<String> measured() throws IOException {
    return Files.readAllLines(files).stream().map(String::strip).sorted().toList();
  }

  private AnalysisReport check(String playlist, int interstitials, LoudnessMeter meter) throws Exception {
    Analyzer an = new Analyzer(net, new SegmentChecker(net, null, SegmentChecker.Sample.FIRST), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1), null);
    AnalysisReport r = an.analyze(URI.create(BASE + playlist));
    return new LoudnessChecker(net, meter, 4, null).check(r, an.documents(), interstitials);
  }

  private AnalysisReport check(String playlist) throws Exception {
    return check(playlist, 3, new LoudnessMeter(ffmpeg, Duration.ofSeconds(30)));
  }

  private static Finding finding(AnalysisReport r) {
    return single(r.findings(), "AD_LOUDER");
  }

  private static List<Finding> findings(AnalysisReport r) {
    return withCode(r.findings(), "AD_LOUDER");
  }

  private static List<String> notes(AnalysisReport r) {
    return r.notes().stream().filter(n -> n.startsWith("--loudness")).toList();
  }

  /**
   * Adds a playlist of segments of 6 s.
   *
   * @param lines what begins with # is a line of its own, and everything else is how loud a segment is, such as {@code -23}
   */
  private void playlist(String name, boolean live, String... lines) {
    StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n");
    int n = 0;
    for (String l : lines) {
      if (l.startsWith("#")) {
        b.append(l).append('\n');
      } else {
        String file = name + n++ + ".ts";
        net.ok(BASE + file, (l + " 6\n").getBytes(StandardCharsets.UTF_8), "video/mp2t");
        b.append("#EXTINF:6,\n").append(file).append('\n');
      }
    }
    net.ok(BASE + name + ".m3u8", b + (live ? "" : "#EXT-X-ENDLIST\n"));
  }

  private void vod(String name, String... lines) {
    playlist(name, false, lines);
  }

  /** The same loudness for {@code n} segments, and before and after it whatever is given. */
  private static String[] lines(Object... parts) {
    List<String> all = new ArrayList<>();
    for (Object p : parts) {
      all.addAll(p instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of(String.valueOf(p)));
    }
    return all.toArray(String[]::new);
  }

  private static List<String> times(int n, String loudness) {
    return Collections.nCopies(n, loudness);
  }

  private static final String OUT = "#EXT-X-CUE-OUT";
  private static final String IN = "#EXT-X-CUE-IN";

  // ---------------------------------------------------------------- what is too loud

  @Nested
  class Limits {

    @Test
    void anAdThatIsLouder() throws Exception {
      vod("a", lines(times(3, "-23"), OUT, "-15", "-15", IN, times(3, "-23")));
      AnalysisReport r = check("a.m3u8");
      Finding f = finding(r);
      assertEquals("The ad break at 0:18 is 8.0 LU louder than the program: -15.0 LUFS, and the program has -23.0 LUFS.", f.message());
      assertEquals(Severity.WARNING, f.severity());
      assertEquals("ITU-R BS.1770, EBU R 128", f.reference());
      assertEquals(BASE + "a.m3u8", f.source());
      assertEquals("a3.ts", new String(net.get(URI.create(BASE + "a.m3u8")).body(), StandardCharsets.UTF_8).lines().toList().get(f.line() - 1),
          "the first segment of the ad");
      assertEquals(List.of(), notes(r));
      assertEquals(BASE + "a.m3u8", r.loudness().playlist());
      assertEquals(-23, r.loudness().program());
      assertEquals(36, r.loudness().measuredSeconds());
      assertEquals(List.of(new Loudness.Break(18.0, null, 12, "EXT-X-CUE-OUT", -15.0, 8.0, List.of(new Loudness.Ad(BASE + "a3.ts", 12, -15.0, 8.0)))), r.loudness()
          .breaks());
    }

    @ParameterizedTest
    @CsvSource({"-23,false", "-21,false", "-20.9,true", "-31,false", "-10,true"})
    void twoAreAllowed(String ad, boolean louder) throws Exception {
      vod("a", lines(times(3, "-23"), OUT, ad, IN, times(3, "-23")));
      AnalysisReport r = check("a.m3u8");
      assertEquals(louder ? 1 : 0, findings(r).size(), r.findings().toString());
      assertEquals(Double.parseDouble(ad) + 23, r.loudness().breaks().get(0).louderBy(), 0.05);
    }

    /** The others hide it: together, the break isn't louder than the program. */
    @Test
    void oneAdOfSeveral() throws Exception {
      vod("a", lines(times(4, "-23"), OUT, NEXT, times(3, "-26"), NEXT, "-19", NEXT, times(3, "-26"), IN, NEXT, times(4, "-23")));
      AnalysisReport r = check("a.m3u8");
      assertEquals("Ad 2 in the break at 0:24 is 4.0 LU louder than the program: -19.0 LUFS, and the program has -23.0 LUFS.", finding(r).message());
      Loudness.Break b = r.loudness().breaks().get(0);
      assertEquals(List.of(-26.0, -19.0, -26.0), b.ads().stream().map(Loudness.Ad::loudness).toList());
      assertEquals(List.of(18.0, 6.0, 18.0), b.ads().stream().map(Loudness.Ad::seconds).toList());
      assertTrue(b.louderBy() < 2, b.toString());
    }

    /** Viewers hear one step, so one finding is enough. */
    @Test
    void allAdsOfABreak() throws Exception {
      vod("a", lines(times(3, "-23"), OUT, "-15", NEXT, "-14", IN, NEXT, times(3, "-23")));
      assertTrue(finding(check("a.m3u8")).message().startsWith("The ad break at 0:18 is 8.5 LU louder"));
    }

    @Test
    void eachBreakHasItsOwn() throws Exception {
      vod("a", lines("-23", "-23", OUT, "-15", IN, "-23", OUT, "-23", IN, "-23", OUT, "-17", IN, "-23"));
      assertEquals(List.of("The ad break at 0:12 is 8.0 LU louder than the program: -15.0 LUFS, and the program has -23.0 LUFS.",
          "The ad break at 0:36 is 6.0 LU louder than the program: -17.0 LUFS, and the program has -23.0 LUFS."), findings(check("a.m3u8")).stream()
          .map(Finding::message).toList());
    }

    /** What is left of an ad at the end of a live window can be its loudest moment. */
    @Test
    void lessThanFourSecondsSayLittle() throws Exception {
      for (String seconds : List.of("3.9", "4.0")) {
        net.ok(BASE + "1.ts", "-23 30\n".getBytes(StandardCharsets.UTF_8), null).ok(BASE + "ad.ts", ("-10 " + seconds + "\n").getBytes(StandardCharsets.UTF_8),
            null);
        net.ok(BASE + "a.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:30\n#EXTINF:30,\n1.ts\n" + OUT + "\n#EXTINF:" + seconds + ",\nad.ts\n" + IN + "\n#EXT-X-ENDLIST\n");
        assertEquals(seconds.equals("4.0") ? 1 : 0, findings(check("a.m3u8")).size(), seconds);
      }
    }

    @Test
    void tooLittleOfTheProgram() throws Exception {
      vod("a", lines(OUT, "-15", "-15", IN, "-23"));
      AnalysisReport r = check("a.m3u8");
      assertEquals(List.of(), findings(r));
      assertEquals(List.of("--loudness: there is too little of the program to compare the ads with."), notes(r));
      assertNull(r.loudness().breaks().get(0).louderBy());
      assertEquals(-15, r.loudness().breaks().get(0).loudness());
    }

    @Test
    void aSilentProgramOrAd() throws Exception {
      vod("program", lines(times(4, "-120.7"), OUT, "-15", IN));
      AnalysisReport r = check("program.m3u8");
      assertEquals(List.of(), findings(r));
      assertNull(r.loudness().program());
      assertEquals("unknown", r.loudness().table().rows().get(0).get(2));
      vod("ad", lines(times(4, "-23"), OUT, "-120.7", IN));
      r = check("ad.m3u8");
      assertEquals(List.of(), findings(r));
      assertNull(r.loudness().breaks().get(0).loudness());
      assertEquals("unknown", r.loudness().table().rows().get(1).get(2));
    }

    @Test
    void withoutAds() throws Exception {
      vod("a", lines(times(4, "-23")));
      AnalysisReport r = check("a.m3u8");
      assertEquals(-23, r.loudness().program());
      assertEquals(List.of(), r.loudness().breaks());
      assertEquals(1, notes(r).size());
      assertTrue(notes(r).get(0).startsWith("--loudness: no ads were found. They are known by EXT-X-CUE-OUT, SCTE35-OUT in EXT-X-DATERANGE, interstitials"),
          notes(r).toString());
    }
  }

  // ---------------------------------------------------------------- what is measured

  @Nested
  class Selection {

    @Test
    void fiveBreaksAreEnough() throws Exception {
      List<Object> parts = new ArrayList<>(List.of("-23", "-23"));
      for (int i = 0; i < 7; i++) {
        parts.addAll(List.of(OUT, "-" + (15 + i), IN, "-23"));
      }
      vod("film", lines(parts.toArray()));
      AnalysisReport film = check("film.m3u8");
      assertEquals(List.of("--loudness: 7 ad breaks were found, and the first 5 were measured."), notes(film));
      assertEquals(List.of(-15.0, -16.0, -17.0, -18.0, -19.0), film.loudness().breaks().stream().map(Loudness.Break::loudness).toList());
      assertEquals(-23, film.loudness().program(), "the other breaks aren't the program either");

      playlist("live", true, lines(parts.toArray()));
      AnalysisReport live = check("live.m3u8");
      assertEquals(List.of("--loudness: 7 ad breaks were found, and the last 5 were measured."), notes(live));
      assertEquals(List.of(-17.0, -18.0, -19.0, -20.0, -21.0), live.loudness().breaks().stream().map(Loudness.Break::loudness).toList());
    }

    /** In a live stream, a time on the clock says more than a place in the window. */
    @Test
    void whenALiveAdWasOnAir() throws Exception {
      playlist("a", true, lines(TEN, times(3, "-23"), OUT, "-15", IN, "-23"));
      AnalysisReport r = check("a.m3u8");
      assertTrue(finding(r).message().startsWith("The ad break at 10:00:18 UTC is 8.0 LU louder"), finding(r).message());
      assertEquals("2026-01-01T10:00:18Z", r.loudness().breaks().get(0).time());
    }

    /** A break with a channel's whole trailer reel in it. */
    @Test
    void aBreakOfManyAds() throws Exception {
      List<Object> parts = new ArrayList<>(List.of(times(3, "-23"), OUT));
      for (int i = 0; i < 25; i++) {
        parts.addAll(i == 0 ? List.of("-23") : List.of(NEXT, "-23"));
      }
      parts.addAll(List.of(IN, NEXT, "-23"));
      vod("a", lines(parts.toArray()));
      assertEquals(20, check("a.m3u8").loudness().breaks().get(0).ads().size());
    }

    /** The number of files depends on how long they are: 60 of 20 s would be 20 minutes, and 60 of 2 s only two. */
    @ParameterizedTest
    @CsvSource({"20,100", "2,1000"})
    void longAndShortSegments(int seconds, int segments) throws Exception {
      StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:" + seconds + "\n");
      for (int i = 0; i < segments; i++) {
        net.ok(BASE + i + ".ts", ("-23 " + seconds + "\n").getBytes(StandardCharsets.UTF_8), null);
        b.append("#EXTINF:").append(seconds).append(",\n").append(i).append(".ts\n");
      }
      net.ok(BASE + "a.m3u8", b + "#EXT-X-ENDLIST\n");
      double measured = check("a.m3u8").loudness().measuredSeconds();
      assertTrue(measured >= 300 && measured <= 600, measured + " s");
    }

    /** Ten minutes from everywhere, and not only the beginning: this film gets louder. */
    @Test
    void aLongFilmIsMeasuredHereAndThere() throws Exception {
      StringBuilder b = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
      for (int i = 0; i < 1500; i++) {
        net.ok(BASE + i + ".ts", ((i < 750 ? "-30" : "-20") + " 6\n").getBytes(StandardCharsets.UTF_8), null);
        b.append("#EXTINF:6,\n").append(i).append(".ts\n");
      }
      net.ok(BASE + "a.m3u8", b + "#EXT-X-ENDLIST\n");
      AnalysisReport r = check("a.m3u8");
      List<String> loaded = net.calledUris().stream().filter(u -> u.endsWith(".ts")).toList();
      assertTrue(loaded.size() >= 60 && loaded.size() <= 100, loaded.size() + " segments");
      assertTrue(loaded.contains(BASE + "0.ts") && loaded.contains(BASE + "1499.ts"), "the first and the last one");
      assertEquals(loaded.size(), loaded.stream().distinct().count(), "each once");
      assertEquals(-20 + 10 * Math.log10(1.1 / 2), r.loudness().program(), 0.2);
      assertTrue(r.loudness().measuredSeconds() <= 600, r.loudness().toString());
    }

    @Test
    void aLongAdIsMeasuredForThreeMinutes() throws Exception {
      vod("a", lines(times(5, "-23"), OUT, times(50, "-15"), IN, times(5, "-23")));
      AnalysisReport r = check("a.m3u8");
      assertEquals(300, r.loudness().breaks().get(0).seconds());
      assertEquals(30, measured().stream().filter(f -> f.contains("-15 6")).mapToInt(f -> f.split("-15 6").length).max().orElse(0));
    }

    /** Gaps have nothing to load, and don't count as something that is missing. */
    @Test
    void gaps() throws Exception {
      vod("a", lines("-23", "-23", "#EXT-X-GAP", "0", "-23", OUT, "-15", IN));
      AnalysisReport r = check("a.m3u8");
      assertEquals("The ad break at 0:24 is 8.0 LU louder than the program: -15.0 LUFS, and the program has -23.0 LUFS.", finding(r).message());
      assertEquals(List.of(), notes(r));
      assertEquals(0, net.callsTo(BASE + "a2.ts"));
    }

    /** ffmpeg can only decode segments together that need the same initialization section. */
    @Test
    void initializationSections() throws Exception {
      net.ok(BASE + "i1.mp4", "init1\n".getBytes(StandardCharsets.UTF_8), null).ok(BASE + "i2.mp4", "init2\n".getBytes(StandardCharsets.UTF_8), null);
      vod("a", lines("#EXT-X-MAP:URI=\"i1.mp4\"", "-23", "-23", OUT, NEXT, "#EXT-X-MAP:URI=\"i2.mp4\"", "-15", "-15", IN, NEXT, "#EXT-X-MAP:URI=\"i1.mp4\"",
          "-23", NEXT, "#EXT-X-MAP:URI=\"i2.mp4\"", "-23"));
      assertEquals(8.0, check("a.m3u8").loudness().breaks().get(0).louderBy());
      assertEquals(List.of("init1 -23 6 -23 6 -23 6", "init2 -15 6 -15 6", "init2 -23 6"), measured());
    }

    @Test
    void encryptedSegments() throws Exception {
      byte[] key = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
      vod("a", lines("#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"", times(3, "-23"), OUT, "-15", IN));
      net.ok(BASE + "k.bin", key, null);
      for (int i = 0; i < 4; i++) {
        byte[] iv = new byte[16];
        iv[15] = (byte) i;
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        net.ok(BASE + "a" + i + ".ts", c.doFinal(((i < 3 ? "-23" : "-15") + " 6\n").getBytes(StandardCharsets.UTF_8)), null);
      }
      assertEquals("The ad break at 0:18 is 8.0 LU louder than the program: -15.0 LUFS, and the program has -23.0 LUFS.", finding(check("a.m3u8")).message());
    }
  }

  // ---------------------------------------------------------------- which playlist

  @Nested
  class Sound {

    private void master(String... lines) {
      net.ok(BASE + "master.m3u8", "#EXTM3U\n" + String.join("\n", lines) + "\n");
    }

    private static final String AUDIO = "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"%s\",LANGUAGE=\"%s\",%sURI=\"%s.m3u8\"";

    /** Every quality has the same sound, and the smallest is the fastest to load. */
    @Test
    void theSmallestVariantIsMeasured() throws Exception {
      master("#EXT-X-STREAM-INF:BANDWIDTH=5000000,CODECS=\"avc1.64001f,mp4a.40.2\"", "high.m3u8",
          "#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS=\"avc1.64001f,mp4a.40.2\"", "low.m3u8",
          "#EXT-X-STREAM-INF:BANDWIDTH=2000000,CODECS=\"avc1.64001f,mp4a.40.2\"", "mid.m3u8");
      for (String v : List.of("high", "mid", "low")) {
        vod(v, lines(times(3, "-23"), OUT, "-15", IN));
      }
      assertEquals(BASE + "low.m3u8", check("master.m3u8").loudness().playlist());
      assertFalse(net.calledUris().contains(BASE + "high0.ts"));
    }

    @Test
    void theDefaultTrackIsMeasured() throws Exception {
      master(AUDIO.formatted("Deutsch", "de", "AUTOSELECT=YES,", "de"), AUDIO.formatted("English", "en", "DEFAULT=YES,AUTOSELECT=YES,", "en"),
          "#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS=\"avc1.64001f,mp4a.40.2\",AUDIO=\"a\"", "v.m3u8");
      vod("v", lines(times(4, "-60")));
      vod("de", lines(times(4, "-50")));
      vod("en", lines(times(4, "-23")));
      assertEquals(-23, check("master.m3u8").loudness().program());
      assertEquals(BASE + "en.m3u8", check("master.m3u8").loudness().playlist());
    }

    /** Without a default one, players take one that they may choose by themselves. A commentary isn't. */
    @Test
    void theFirstTrackForEverybodyIsMeasured() throws Exception {
      master(AUDIO.formatted("Commentary", "en", "AUTOSELECT=NO,", "co"), AUDIO.formatted("English", "en", "AUTOSELECT=YES,", "en"),
          AUDIO.formatted("Deutsch", "de", "AUTOSELECT=YES,", "de"), "#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS=\"avc1.64001f,mp4a.40.2\",AUDIO=\"a\"", "v.m3u8");
      for (String name : List.of("v", "co", "en", "de")) {
        vod(name, lines(times(4, "-23")));
      }
      assertEquals(BASE + "en.m3u8", check("master.m3u8").loudness().playlist());
    }

    /** How loud Dolby Digital is depends on the receiver. */
    @Test
    void aacIsMeasuredWhenThereIsAny() throws Exception {
      master("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"dolby\",NAME=\"English\",DEFAULT=YES,URI=\"dolby.m3u8\"",
          "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",NAME=\"English\",DEFAULT=YES,URI=\"aac.m3u8\"",
          "#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS=\"avc1.64001f,ec-3\",AUDIO=\"dolby\"", "v.m3u8",
          "#EXT-X-STREAM-INF:BANDWIDTH=800000,CODECS=\"avc1.64001f,mp4a.40.2\",AUDIO=\"aac\"", "v.m3u8");
      vod("v", lines(times(4, "-60")));
      vod("dolby", lines(times(4, "-27")));
      vod("aac", lines(times(4, "-23")));
      assertEquals(BASE + "aac.m3u8", check("master.m3u8").loudness().playlist());
    }

    /** Some packagers write the markers into the playlists of the video only. */
    @Test
    void theMarkersAreInTheVideoPlaylist() throws Exception {
      master(AUDIO.formatted("English", "en", "DEFAULT=YES,", "en"), "#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"a\"", "v.m3u8");
      vod("v", lines("-60", "-60", "-60", OUT + ":12", "-60", "-60", IN, "-60"));
      vod("en", lines("-23", "-23", "-23", "-15", "-15", "-23"));
      AnalysisReport r = check("master.m3u8");
      assertEquals("The ad break at 0:18 is 8.0 LU louder than the program: -15.0 LUFS, and the program has -23.0 LUFS.", finding(r).message());
      assertEquals(BASE + "en.m3u8", finding(r).source());
    }

    /** The windows of a live stream don't begin at the same moment. */
    @Test
    void theMarkersAreInALiveVideoPlaylist() throws Exception {
      master(AUDIO.formatted("English", "en", "DEFAULT=YES,", "en"), "#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"a\"", "v.m3u8");
      playlist("v", true, lines(TEN, "-60", "-60", "-60", OUT + ":12", "-60", "-60", IN, "-60"));
      playlist("en", true, lines("#EXT-X-PROGRAM-DATE-TIME:2026-01-01T10:00:06Z", "-23", "-23", "-15", "-15", "-23", "-23"));
      AnalysisReport r = check("master.m3u8");
      assertEquals("The ad break at 10:00:18 UTC is 8.0 LU louder than the program: -15.0 LUFS, and the program has -23.0 LUFS.", finding(r).message());
      assertEquals(12, r.loudness().breaks().get(0).start());
    }

    /** Then nobody knows where the ad of the video is in the sound. */
    @Test
    void liveWithoutDates() throws Exception {
      master(AUDIO.formatted("English", "en", "DEFAULT=YES,", "en"), "#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"a\"", "v.m3u8");
      playlist("v", true, lines("-60", "-60", "-60", OUT + ":12", "-60", "-60", IN, "-60"));
      playlist("en", true, lines("-23", "-23", "-23", "-15", "-15", "-23"));
      AnalysisReport r = check("master.m3u8");
      assertEquals(List.of(), findings(r));
      assertTrue(notes(r).get(0).startsWith("--loudness: no ads were found."), notes(r).toString());
    }

    @Test
    void nothingWithSound() throws Exception {
      master("#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=100000,URI=\"i.m3u8\"");
      AnalysisReport r = check("master.m3u8");
      assertEquals(List.of("--loudness: there is no playlist with sound to measure."), notes(r));
      assertNull(r.loudness());
      master("#EXT-X-STREAM-INF:BANDWIDTH=900000", "gone.m3u8");
      assertEquals(List.of("--loudness: there is no playlist with sound to measure."), notes(check("master.m3u8")));
    }
  }

  // ---------------------------------------------------------------- interstitials

  @Nested
  class Interstitials {

    private static String interstitial(String id, String start, String asset) {
      return "#EXT-X-DATERANGE:ID=\"" + id + "\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T" + start + "Z\",DURATION=12," + asset;
    }

    @Test
    void oneAd() throws Exception {
      vod("ad", lines("-15", "-15"));
      vod("a", lines(TEN, interstitial("1", "10:00:12", "X-ASSET-URI=\"ad.m3u8\""), times(4, "-23")));
      AnalysisReport r = check("a.m3u8");
      assertEquals("The ad break at 0:12 is 8.0 LU louder than the program: -15.0 LUFS, and the program has -23.0 LUFS.", finding(r).message());
      assertEquals(List.of(new Loudness.Break(12.0, null, 12, "interstitial", -15.0, 8.0, List.of(new Loudness.Ad(BASE + "ad.m3u8", 12, -15.0, 8.0)))),
          r.loudness().breaks());
    }

    /** An ad may come with its own qualities. */
    @Test
    void aListOfAds() throws Exception {
      net.ok(BASE + "list.json", "{\"ASSETS\":[{\"URI\":\"" + BASE + "ad1.m3u8\",\"DURATION\":12},{\"URI\":\"" + BASE + "master.m3u8\",\"DURATION\":12}]}");
      vod("ad1", lines("-23", "-23"));
      vod("ad2", lines("-15", "-15"));
      net.ok(BASE + "master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nad2.m3u8\n");
      vod("a", lines(TEN, interstitial("1", "10:00:12", "X-ASSET-LIST=\"list.json\""), times(4, "-23")));
      AnalysisReport r = check("a.m3u8");
      Loudness.Break b = r.loudness().breaks().get(0);
      assertEquals(List.of(BASE + "ad1.m3u8", BASE + "ad2.m3u8"), b.ads().stream().map(Loudness.Ad::uri).toList());
      assertEquals(List.of(0.0, 8.0), b.ads().stream().map(Loudness.Ad::louderBy).toList());
      assertEquals(1, findings(r).size());
    }

    /** The first one plays before the program, and the other one is planned for later. */
    @Test
    void anInterstitialOutsideOfThePlaylist() throws Exception {
      vod("ad", lines("-15"));
      vod("a", lines(TEN, interstitial("1", "12:00:00", "X-ASSET-URI=\"ad.m3u8\""), times(4, "-23")));
      AnalysisReport r = check("a.m3u8");
      assertEquals("The ad break from an interstitial is 8.0 LU louder than the program: -15.0 LUFS, and the program has -23.0 LUFS.", finding(r).message());
      assertEquals("Break from an interstitial", r.loudness().table().rows().get(1).get(0));
    }

    @Test
    void asManyAsTheOptionSays() throws Exception {
      List<Object> parts = new ArrayList<>(List.of(TEN));
      for (int i = 0; i < 4; i++) {
        vod("ad" + i, lines("-15"));
        parts.add(interstitial(String.valueOf(i), "10:00:0" + i, "X-ASSET-URI=\"ad" + i + ".m3u8\""));
      }
      parts.add(times(4, "-23"));
      vod("a", lines(parts.toArray()));
      LoudnessMeter meter = new LoudnessMeter(ffmpeg, Duration.ofSeconds(30));
      assertEquals(2, check("a.m3u8", 2, meter).loudness().breaks().size());
      assertEquals(4, check("a.m3u8", 10, meter).loudness().breaks().size());
      assertEquals(0, check("a.m3u8", 0, meter).loudness().breaks().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "nothing", "[]", "{}", "{\"ASSETS\":7}", "{\"ASSETS\":[{},{\"URI\":7},{\"URI\":\"ad.m3u8\"},{\"URI\":\"http://[\"},null]}",
        "{\"ASSETS\":[{\"URI\":\"https://example.com/v/none.m3u8\"}]}"})
    void aListThatCannotBeRead(String list) throws Exception {
      net.ok(BASE + "list.json", list);
      vod("a", lines(TEN, interstitial("1", "10:00:12", "X-ASSET-LIST=\"list.json\""), times(4, "-23")));
      AnalysisReport r = check("a.m3u8");
      assertEquals(List.of(), r.loudness().breaks());
      assertEquals(-23, r.loudness().program());
    }
  }

  // ---------------------------------------------------------------- what can't be measured

  @Nested
  class Problems {

    /** The first segments of a live stream are gone soon. What is left is enough to measure. */
    @Test
    void aMissingSegmentDoesNotHideTheOthers() throws Exception {
      playlist("a", true, lines(TEN, times(7, "-23"), OUT, "-15", IN, "-23"));
      net.status(BASE + "a0.ts", 404);
      AnalysisReport r = check("a.m3u8");
      assertEquals(List.of("--loudness: some of the sound could not be measured: a file returned HTTP 404."), notes(r));
      assertNotNull(r.loudness(), "eight of the nine segments are there");
      assertEquals(-23, r.loudness().program());
      assertEquals(1, findings(r).size());
    }

    /** They can be large: ten segments of video. */
    @Test
    void noFilesAreLeftBehind() throws Exception {
      net.ok(BASE + "i1.mp4", "init1\n".getBytes(StandardCharsets.UTF_8), null).ok(BASE + "i2.mp4", "init2\n".getBytes(StandardCharsets.UTF_8), null);
      vod("a", lines("#EXT-X-MAP:URI=\"i1.mp4\"", times(3, "-23"), OUT, "-15", "x", IN, "#EXT-X-MAP:URI=\"i2.mp4\"", times(3, "-23")));
      check("a.m3u8");
      nothingIsLeft(3);
    }

    @Test
    void noFilesAreLeftBehindWhenItFails() throws Exception {
      Path hanging = FakeProgram.write(dir, "ffmpeg", "while [ \"$1\" != -i ]; do shift; done", "echo \"$2\" >> " + FakeProgram.quoted(places), "exec sleep 30");
      vod("a", lines(times(3, "-23")));
      AnalysisReport r = check("a.m3u8", 3, new LoudnessMeter(hanging.toString(), Duration.ofSeconds(1)));
      assertEquals("--loudness: some of the sound could not be measured: ffmpeg timed out after 1s.", notes(r).get(0));
      nothingIsLeft(1);
    }

    /** @param files how many ffmpeg got */
    private void nothingIsLeft(int files) throws IOException {
      List<String> used = Files.readAllLines(places);
      assertEquals(files, used.size(), used.toString());
      assertEquals(List.of(), used.stream().filter(f -> Files.exists(Path.of(f))).toList());
    }

    @Test
    void theAdIsMissing() throws Exception {
      vod("a", lines(times(4, "-23"), OUT, "-15", IN, OUT, "-15", IN));
      net.status(BASE + "a4.ts", 403);
      AnalysisReport r = check("a.m3u8");
      assertEquals(List.of("--loudness: some of the sound could not be measured: a file returned HTTP 403."), notes(r));
      assertNull(r.loudness().breaks().get(0).loudness());
      assertEquals(8.0, r.loudness().breaks().get(1).louderBy());
    }

    @Test
    void aProtectedStream() throws Exception {
      vod("a", lines("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://1\",KEYFORMAT=\"com.apple.streamingkeydelivery\"", times(3, "-23"), OUT, "-15", IN));
      AnalysisReport r = check("a.m3u8");
      assertEquals(List.of("--loudness: some of the sound could not be measured: it is protected, and only a player with a license can decrypt it."), notes(r));
      assertNull(r.loudness());
      assertFalse(codes(r.findings()).contains("AD_LOUDER"));
    }

    @Test
    void segmentsWithoutSound() throws Exception {
      vod("a", lines(times(3, "video"), OUT, "video", IN));
      AnalysisReport r = check("a.m3u8");
      assertEquals(List.of("--loudness: some of the sound could not be measured: there is no sound that ffmpeg can decode."), notes(r));
      assertNull(r.loudness());
    }

    @Test
    void aProgramThatDoesNotStart() throws Exception {
      vod("a", lines(times(3, "-23")));
      AnalysisReport r = check("a.m3u8", 3, new LoudnessMeter(dir.resolve("none").toString(), Duration.ofSeconds(5)));
      assertTrue(notes(r).get(0).startsWith("--loudness: some of the sound could not be measured: could not run ffmpeg"), notes(r).toString());
    }
  }

  // ---------------------------------------------------------------- the table

  @Test
  void theTableHasTheAdsOfABreakOnlyWhenThereAreSeveral() throws Exception {
    vod("a", lines("-23", "-23", OUT, "-15", IN, "-23", OUT, "-26", NEXT, "-25", IN, NEXT, "-23"));
    Table t = check("a.m3u8").loudness().table();
    assertEquals("Loudness", t.title());
    assertEquals(List.of("What", "Length", "Loudness", "Compared with the program"), t.header());
    assertEquals(List.of(List.of("Program", "0:24 measured", "-23.0 LUFS", ""), List.of("Break at 0:12, EXT-X-CUE-OUT", "0:06", "-15.0 LUFS", "+8.0 LU"),
        List.of("Break at 0:24, EXT-X-CUE-OUT", "0:12", "-25.5 LUFS", "-2.5 LU"), List.of("  Ad 1", "0:06", "-26.0 LUFS", "-3.0 LU"),
        List.of("  Ad 2", "0:06", "-25.0 LUFS", "-2.0 LU")), t.rows());
  }

  // ---------------------------------------------------------------- real sound

  @Nested
  class RealSound {

    @BeforeEach
    void ffmpeg() {
      FfmpegSupport.assumeFfmpeg();
    }

    private byte[] noise(String name, double seconds, double volume, String... options) throws Exception {
      List<String> all = new ArrayList<>(List.of("-c:a", "aac", "-b:a", "96k", "-ac", "2"));
      all.addAll(List.of(options));
      return Files.readAllBytes(FfmpegSupport.clip(dir.resolve(name), List.of(String.format(Locale.ROOT, "anoisesrc=d=%s:c=pink:seed=1:r=48000,volume=%s",
          seconds, volume)), all.toArray(String[]::new)));
    }

    /** 12 s of the program, and an ad of 6 s. */
    private AnalysisReport check(String extension, String head, byte[] program, byte[] ad) throws Exception {
      net.ok(BASE + "p" + extension, program, null).ok(BASE + "ad" + extension, ad, null);
      net.ok(BASE + "a.m3u8", "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:12\n" + head + "#EXTINF:12,\np" + extension + "\n" + OUT + "\n" + NEXT
          + "\n#EXTINF:6,\nad" + extension + "\n" + IN + "\n#EXT-X-ENDLIST\n");
      return LoudnessCheckerTest.this.check("a.m3u8", 3, new LoudnessMeter("ffmpeg", Duration.ofSeconds(30)));
    }

    /** Four times the amplitude are 12 dB. */
    @Test
    void mpegTs() throws Exception {
      AnalysisReport r = check(".ts", "", noise("p.ts", 12, 0.05, "-f", "mpegts"), noise("ad.ts", 6, 0.2, "-f", "mpegts"));
      assertEquals(12, r.loudness().breaks().get(0).louderBy(), 0.3);
      assertEquals(12, r.loudness().measuredSeconds(), 1);
      assertTrue(finding(r).message().startsWith("The ad break at 0:12 is "), finding(r).message());
    }

    @Test
    void fragmentedMp4WithAnInitializationSection() throws Exception {
      String[] options = {"-f", "mp4", "-movflags", "+empty_moov+default_base_moof", "-frag_duration", "20000000"};
      List<byte[]> program = Fmp4.split(noise("p.mp4", 12, 0.1, options));
      List<byte[]> ad = Fmp4.split(noise("ad.mp4", 6, 0.1, options));
      net.ok(BASE + "init.mp4", program.get(0), "video/mp4");
      AnalysisReport r = check(".m4s", "#EXT-X-MAP:URI=\"init.mp4\"\n", program.get(1), ad.get(1));
      assertEquals(0, r.loudness().breaks().get(0).louderBy(), 0.3);
      assertEquals(List.of(), findings(r));
      assertEquals(List.of(), notes(r));
    }
  }
}
