package ai.hlsanalyzer.watch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Recording;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Playlist delta updates, compared with the whole playlist and asked for once while watching. */
class DeltaUpdateTest {

  private static final URI URL = URI.create("https://example.com/live/index.m3u8?token=x");
  private static final String CONTROL = "CAN-SKIP-UNTIL=24";
  private static final String RANGE = "#EXT-X-DATERANGE:ID=\"ad\",START-DATE=\"2026-01-01T00:00:00Z\",DURATION=10\n";

  private final AtomicLong clock = new AtomicLong();
  private final List<String> deltas = new ArrayList<>();

  /** Segments of four seconds, {@code first} to {@code last}; the {@code skipped} first ones are left out. */
  private static String playlist(long first, long last, long skipped, String control, String extra) {
    StringBuilder p = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:9\n#EXT-X-TARGETDURATION:4\n#EXT-X-SERVER-CONTROL:" + control
        + "\n#EXT-X-MEDIA-SEQUENCE:" + first + "\n").append(skipped > 0 ? "#EXT-X-SKIP:SKIPPED-SEGMENTS=" + skipped + "\n" : "");
    for (long s = first + skipped; s <= last; s++) {
      p.append("#EXTINF:4.0,\n").append(s).append(".ts\n");
    }
    return p.append(extra).toString();
  }

  private static Playlist parse(String text) {
    return PlaylistParser.parse(text, URL);
  }

  private static Finding check(String full, String delta) {
    return DeltaUpdate.check(parse(full), parse(delta), "x");
  }

  private static String full() {
    return playlist(10, 29, 0, CONTROL, "");
  }

  /** @param delta the answer to a request with _HLS_skip: a text, a status or an exception, by the number of the last segment */
  private LiveWatcher.Result watch(String control, int length, Function<Long, Object> delta) {
    return new LiveWatcher((uri, range, max) -> {
      long last = 100 + clock.get() / 4000;
      Object what = playlist(last - length + 1, last, 0, control, "");
      if (uri.toString().contains("_HLS_skip")) {
        deltas.add(uri.getRawQuery());
        what = delta.apply(last);
      }
      if (what instanceof FetchException e) {
        throw e;
      }
      return new Response(uri, uri, what instanceof Integer s ? s : 200, what instanceof String s ? s.getBytes(StandardCharsets.UTF_8)
          : new byte[0], "application/vnd.apple.mpegurl", 1, false);
    }, null, clock::addAndGet, clock::get).watch(URL, Duration.ofSeconds(40));
  }

  // ---------------------------------------------------------------- valid answers

  @Test
  void aGoodServerIsAskedOnce() {
    LiveWatcher.Result r = watch(CONTROL, 20, last -> playlist(last - 19, last, 14, CONTROL, ""));
    assertEquals(List.of(), r.findings(), describe(r.findings()));
    assertEquals(List.of("token=x&_HLS_skip=YES"), deltas);
    assertEquals(11, r.summary().reloads(), "the additional request is no reload");
  }

  @ParameterizedTest
  @CsvSource({"CAN-BLOCK-RELOAD=NO, 20", "CAN-SKIP-UNTIL=24, 6", "CAN-SKIP-UNTIL=24, 8", "CAN-SKIP-UNTIL=x, 20", "CAN-SKIP-UNTIL=99999999999, 20"})
  void nothingIsAskedWhenNothingCanBeSkipped(String control, int length) {
    LiveWatcher.Result r = watch(control, length, last -> 400);
    assertEquals(List.of(), r.findings(), describe(r.findings()));
    assertEquals(List.of(), deltas);
  }

  @ParameterizedTest
  @CsvSource({"10, 30, 14", "11, 30, 13", "13, 32, 14", "40, 59, 14", "9, 28, 14"})
  void thePlaylistMovedOnOrTheAnswerIsOlder(long first, long last, long skipped) {
    assertNull(check(full(), playlist(first, last, skipped, CONTROL, "")));
  }

  @Test
  void itEndedInBetween() {
    assertNull(check(full(), playlist(10, 29, 0, CONTROL, "#EXT-X-ENDLIST\n")));
  }

  @Test
  void anotherTokenInEachAnswer() {
    assertNull(check(full().replace(".ts", ".ts?token=a"), playlist(10, 29, 14, CONTROL, "").replace(".ts", ".ts?token=b")));
  }

  @Test
  void durationsWithOtherDigits() {
    assertNull(check(full(), playlist(10, 29, 14, CONTROL, "").replace("4.0,", "4.00000,")));
  }

  /** The offset of the first range after the skipped ones isn't known. */
  @Test
  void implicitByteRanges() {
    String ranges = "#EXT-X-BYTERANGE:1000\nall.ts";
    String whole = full().replaceAll("\\d+\\.ts", ranges).replaceFirst("BYTERANGE:1000", "BYTERANGE:1000@0");
    assertNull(check(whole, playlist(10, 29, 14, CONTROL, "").replaceAll("\\d+\\.ts", ranges)));
  }

  @Test
  void variablesAndDateRangesStay() {
    String define = "#EXT-X-DEFINE:NAME=\"p\",VALUE=\"a\"\n#EXTINF";
    String control = CONTROL + ",CAN-SKIP-DATERANGES=YES";
    assertNull(check(playlist(10, 29, 0, control, RANGE).replaceFirst("#EXTINF", define).replaceAll("(\\d+\\.ts)", "{\\$p}/$1"),
        playlist(10, 29, 14, control, RANGE).replaceFirst("#EXTINF", define).replaceAll("(\\d+\\.ts)", "{\\$p}/$1")));
  }

  @Test
  void aDateRangeThatWentWithItsSegment() {
    assertNull(check(playlist(10, 29, 0, CONTROL, RANGE), playlist(11, 30, 14, CONTROL, "")));
  }

  /** players resolve both to the same address. */
  @Test
  void absoluteAddressesInTheUpdateOnly() {
    assertNull(check(full(), playlist(10, 29, 14, CONTROL, "").replaceAll("(\\d+\\.ts)", "https://example.com/live/$1")));
  }

  // ---------------------------------------------------------------- mistakes

  @ParameterizedTest
  @ValueSource(ints = {13, 15})
  void aWrongNumberOfSkippedSegments(int says) {
    LiveWatcher.Result r = watch(CONTROL, 20, last -> playlist(last - 19, last, 14, CONTROL, "").replace("SEGMENTS=14", "SEGMENTS=" + says));
    Finding f = single(r.findings(), "DELTA_UPDATE_WRONG");
    assertTrue(f.message().contains("after " + says + " skipped ones"), f.message());
    assertEquals(1, r.findings().size(), describe(r.findings()));
    assertEquals(1, deltas.size());
  }

  @Test
  void anotherDurationOrRange() {
    assertTrue(check(full(), playlist(10, 29, 14, CONTROL, "").replaceFirst("4.0,", "3.0,")).message().contains("media sequence 24 takes 3.0s"));
    assertEquals("DELTA_UPDATE_WRONG", check(full(), playlist(10, 29, 14, CONTROL, "").replace("24.ts", "#EXT-X-BYTERANGE:5@0\n24.ts")).code());
  }

  @Test
  void aMissingDateRange() {
    Finding f = check(playlist(10, 29, 0, CONTROL, RANGE), playlist(10, 29, 14, CONTROL, ""));
    assertTrue(f.message().contains("the date range ad is missing"), f.message());
  }

  @ParameterizedTest
  @ValueSource(strings = {"full", "html", "", "400", "404"})
  void anAnswerThatIsNoUpdate(String what) {
    LiveWatcher.Result r = watch(CONTROL, 20, last -> what.equals("full") ? playlist(last - 19, last, 0, CONTROL, "")
        : what.matches("\\d+") ? (Object) Integer.valueOf(what) : what);
    assertEquals(List.of("DELTA_UPDATE_MISSING"), codes(r.findings()), describe(r.findings()));
    assertEquals(1, deltas.size());
    assertEquals(0, r.summary().failedReloads());
  }

  @Test
  void noAnswerSaysNothing() {
    int[] n = {0};
    LiveWatcher.Result r = watch(CONTROL, 20, last -> switch (n[0]++) {
      case 0 -> new FetchException(URL, "timed out", null, null);
      case 1 -> 503;
      default -> playlist(last - 19, last, 14, CONTROL, "");
    });
    assertEquals(List.of(), r.findings(), describe(r.findings()));
    assertEquals(3, deltas.size(), "asked again until there is an answer");
  }

  /** every load waits for the timeout again, so in 300 seconds there are 16 loads and not more than 70. */
  @Test
  void aServerThatNeverAnswersDoesntHoldUpTheWatch() {
    int[] asked = {0};
    LiveWatcher.Result r = new LiveWatcher((uri, range, max) -> {
      if (uri.toString().contains("_HLS_skip")) {
        asked[0]++;
        clock.addAndGet(15_000);
        throw new FetchException(uri, "timed out after 15s", null, null);
      }
      long last = 100 + clock.get() / 4000;
      return new Response(uri, uri, 200, playlist(last - 19, last, 0, CONTROL, "").getBytes(StandardCharsets.UTF_8), null, 1, false);
    }, null, clock::addAndGet, clock::get).watch(URL, Duration.ofSeconds(300));
    assertEquals(List.of(), r.findings(), describe(r.findings()));
    assertTrue(asked[0] <= 5, asked[0] + " requests with _HLS_skip in " + r.summary().reloads() + " reloads");
  }

  // ---------------------------------------------------------------- hostile input

  @ParameterizedTest
  @ValueSource(strings = {"SKIPPED-SEGMENTS=9223372036854775807", "SKIPPED-SEGMENTS=-1", "SKIPPED-SEGMENTS=x", "SKIPPED-SEGMENTS=99999999999999999999", ""})
  void brokenSkipTags(String attributes) {
    String delta = playlist(10, 29, 14, CONTROL, "").replaceFirst("SKIPPED-SEGMENTS=14", attributes);
    assertDoesNotThrow(() -> check(full(), delta));
    assertDoesNotThrow(() -> check(full(), delta.replace("#EXT-X-SKIP", "#EXT-X-SKIP:SKIPPED-SEGMENTS=9223372036854775807\n#EXT-X-SKIP")));
  }

  /** a NullPointerException, which ends the whole watch. */
  @Test
  void aDateRangeWithoutAnId() {
    String noId = RANGE.replace("ID=\"ad\",", "");
    assertDoesNotThrow(() -> check(playlist(10, 29, 0, CONTROL, noId), playlist(10, 29, 14, CONTROL, "")));
  }

  // ---------------------------------------------------------------- recordings

  /** The fetcher of a recording has no answer to a request that the player didn't make. */
  @Test
  void aRecordingIsNotAskedForMore(@TempDir Path dir) throws Exception {
    Har har = new Har();
    for (int i = 0; i < 5; i++) {
      har.at(4 * i).playlist(URL.toString(), playlist(10 + i, 29 + i, 0, CONTROL, "").split("\n"));
    }
    Recording recording = Recording.read(har.write(dir.resolve("s.har")));
    LiveWatcher.Result r = LiveWatcher.replay(URL, recording.exchanges());
    assertEquals(List.of(), r.findings(), describe(r.findings()));
    assertEquals(5, r.summary().reloads());
    assertFalse(r.note().contains("blocking"), r.note());
  }
}
