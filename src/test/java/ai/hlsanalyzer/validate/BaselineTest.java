package ai.hlsanalyzer.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.report.ReportRenderer;
import ai.hlsanalyzer.testutil.Reports;
import ai.hlsanalyzer.testutil.TimeLimit;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class BaselineTest {

  private static final String A = "http://example.com/live/a.m3u8";
  private static final String B = "http://example.com/live/b.m3u8";

  @TempDir
  Path dir;

  private static Finding f(String code, String source, Integer line, String message) {
    return new Finding(Severity.WARNING, code, message, source, line, "RFC 8216 §4.1");
  }

  private static Finding f(String source) {
    return f("UNKNOWN_TAG", source, 3, "Unknown tag.");
  }

  private Path save(AnalysisReport report) throws IOException {
    return Files.writeString(dir.resolve("baseline.json"),
        ReportRenderer.of(ReportRenderer.Format.JSON, false, dir).render(report));
  }

  private Baseline baseline(Finding... known) throws IOException {
    return Baseline.read(save(Reports.report(known)));
  }

  /** The baseline as {@code --redact} writes it. */
  private Baseline redacted(Finding... known) throws IOException {
    return Baseline.read(save(Reports.report(known).redacted()));
  }

  // ------------------------------------------------------------------ what is known

  @Nested
  class Known {

    @Test
    void theSameFindingIsKnownWhereverTheLineMoved() throws Exception {
      Baseline b = baseline(f("UNKNOWN_TAG", A, 3, "Line 3 has an unknown tag."));
      assertEquals(List.of(), b.newOnes(List.of(f("UNKNOWN_TAG", A, 3, "Line 3 has an unknown tag."))));
      assertEquals(List.of(), b.newOnes(List.of(f("UNKNOWN_TAG", A, 90, "Line 90 has an unknown tag."))));
      assertEquals(List.of(), b.newOnes(List.of(f("UNKNOWN_TAG", A, null, "x"))));
    }

    @Test
    void anotherCheckOrAnotherFileIsNew() throws Exception {
      Baseline b = baseline(f(A));
      List<Finding> now = List.of(f("TAB_CHARACTER", A, 3, "Unknown tag."), f(B), f(A + "x"), f(null));
      assertEquals(now, b.newOnes(now));
    }

    @Test
    void whatIsLeftKeepsItsOrder() throws Exception {
      Finding one = f("TAB_CHARACTER", A, 1, "1");
      Finding two = f("TAB_CHARACTER", B, 2, "2");
      Finding three = f("WHITESPACE", A, 3, "3");
      assertEquals(List.of(one, two, three), baseline(f(A), f(B)).newOnes(List.of(one, f(A), two, f(B), three)));
    }

    @Test
    void nothingKnownOrNothingFound() throws Exception {
      assertEquals(List.of(f(A)), baseline().newOnes(List.of(f(A))));
      assertEquals(List.of(), baseline(f(A)).newOnes(List.of()));
    }

    @Test
    void findingsWithoutASource() throws Exception {
      Baseline b = baseline(f(null));
      assertEquals(List.of(), b.newOnes(List.of(f(null))));
      assertEquals(List.of(f(A)), b.newOnes(List.of(f(A))));
      assertEquals(List.of(), redacted(f(null)).newOnes(List.of(f(null))));
    }

    @Test
    void comparingTwiceGivesTheSameAnswer() throws Exception {
      Baseline b = baseline(f(A));
      assertEquals(List.of(f(A)), b.newOnes(List.of(f(A), f(A))));
      assertEquals(List.of(f(A)), b.newOnes(List.of(f(A), f(A))));
    }
  }

  // ------------------------------------------------------------------ tokens

  @Nested
  class Tokens {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "http://example.com/a.m3u8?token=fake1               | http://example.com/a.m3u8?token=fake2",
        "http://example.com/a.m3u8?token=fake1               | http://example.com/a.m3u8",
        "http://example.com/a.m3u8                           | http://example.com/a.m3u8?v=2#t",
        "http://example.com/a.m3u8#one                       | http://example.com/a.m3u8#two?x",
        "http://example.com/token=fake1/a.m3u8               | http://example.com/token=fake2/a.m3u8",
        "http://example.com/hdntl=exp=1~acl=/*~hmac=f1/a.ts  | http://example.com/hdntl=exp=2~acl=/*~hmac=f2/a.ts",
        "http://user:fake1@example.com/a.m3u8                | http://user:fake2@example.com/a.m3u8"})
    void changingTokensDoNotMakeAFindingNew(String before, String now) throws Exception {
      assertEquals(List.of(), baseline(f(before)).newOnes(List.of(f(now))));
      assertEquals(List.of(), baseline(f(now)).newOnes(List.of(f(before))));
      assertEquals(List.of(), redacted(f(before)).newOnes(List.of(f(now))), "baseline written with --redact");
      assertEquals(List.of(), redacted(f(now)).newOnes(List.of(f(before))), "baseline written with --redact");
    }

    /** What happens when the login moves from the URL to {@code --header}, or the other way round. */
    @Test
    void aPasswordThatLeavesTheUrlDoesNotMakeAFindingNew() throws Exception {
      Finding with = f("http://user:fake1@example.com/a.m3u8");
      Finding without = f("http://example.com/a.m3u8");
      assertEquals(List.of(), baseline(with).newOnes(List.of(without)));
      assertEquals(List.of(), baseline(without).newOnes(List.of(with)));
    }

    private Finding gone(String variant, String token) {
      return f("PLAYLIST_UNREACHABLE", A, 5, "The variant playlist http://example.com/live/" + variant + "?token="
          + token + " returned HTTP 404.");
    }

    @Test
    void aRedactedBaselineStillTellsTwoMessagesApart() throws Exception {
      Baseline b = redacted(gone("v2.m3u8", "fake1"));
      assertEquals(List.of(gone("v1.m3u8", "fake1")),
          b.newOnes(List.of(gone("v1.m3u8", "fake1"), gone("v2.m3u8", "fake1"))));
      assertEquals(List.of(gone("v1.m3u8", "fake2")),
          b.newOnes(List.of(gone("v1.m3u8", "fake2"), gone("v2.m3u8", "fake2"))), "the token changed");
    }

    /** v2 was broken before and has a new token; v1 broke now and is the one to report. */
    @Test
    void aNewTokenInAMessageDoesNotHideTheNewFinding() throws Exception {
      Baseline b = baseline(gone("v2.m3u8", "fake1"));
      assertEquals(List.of(gone("v1.m3u8", "fake2")),
          b.newOnes(List.of(gone("v1.m3u8", "fake2"), gone("v2.m3u8", "fake2"))));
    }
  }

  // ------------------------------------------------------------------ several findings of one check

  @Nested
  class Duplicates {

    private Finding tag(int line, String tag) {
      return f("UNKNOWN_TAG", A, line, "Unknown tag " + tag + ".");
    }

    @Test
    void theExtraFindingIsTheOneWithAnotherMessage() throws Exception {
      Baseline b = baseline(tag(3, "X-ONE"), tag(9, "X-TWO"));
      assertEquals(List.of(tag(3, "X-NEW")),
          b.newOnes(List.of(tag(3, "X-NEW"), tag(4, "X-ONE"), tag(10, "X-TWO"))));
      assertEquals(List.of(tag(11, "X-NEW")),
          b.newOnes(List.of(tag(4, "X-ONE"), tag(10, "X-TWO"), tag(11, "X-NEW"))));
    }

    @Test
    void identicalFindingsAreCounted() throws Exception {
      Baseline b = baseline(tag(3, "X-ONE"), tag(4, "X-ONE"));
      assertEquals(List.of(), b.newOnes(List.of(tag(3, "X-ONE"))));
      assertEquals(List.of(), b.newOnes(List.of(tag(5, "X-ONE"), tag(6, "X-ONE"))));
      assertEquals(1, b.newOnes(List.of(tag(3, "X-ONE"), tag(4, "X-ONE"), tag(5, "X-ONE"))).size());
      assertEquals(3, b.newOnes(List.of(tag(1, "X-ONE"), tag(2, "X-ONE"), tag(3, "X-ONE"), tag(4, "X-TWO"),
          tag(5, "X-TWO"))).size());
    }

    @Test
    void aChangedMessageUsesUpTheOldOne() throws Exception {
      assertEquals(List.of(), baseline(tag(3, "X-ONE")).newOnes(List.of(tag(3, "X-TWO"))));
      assertEquals(List.of(tag(3, "X-TWO")),
          baseline(tag(3, "X-ONE")).newOnes(List.of(tag(3, "X-TWO"), tag(4, "X-ONE"))));
    }

    @Test
    void countsArePerFileAndPerCheck() throws Exception {
      Baseline b = baseline(f(A), f(A), f(B));
      assertEquals(List.of(f(B)), b.newOnes(List.of(f(A), f(B), f(B))));
    }
  }

  // ------------------------------------------------------------------ files

  @Nested
  class Files_ {

    private IOException refused(byte[] content) throws IOException {
      Path file = Files.write(dir.resolve("bad.json"), content);
      return assertThrows(IOException.class, () -> Baseline.read(file));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " \n", "null", "[]", "{}", "42", "\"findings\"", "[{\"findings\":[]}]",
        "{\"findings\":null}", "{\"findings\":{}}", "{\"findings\":\"none\"}", "{\"Findings\":[]}"})
    void jsonThatIsNotAReport(String content) throws Exception {
      assertEquals("not a JSON report of hls-analyzer", refused(content.getBytes(StandardCharsets.UTF_8)).getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXTM3U\n", "<!DOCTYPE html>", "{\"findings\":[", "{\"findings\":[{\"code\":\"A\"}",
        "{'findings':[]}", "\0\0\0\0", "# HLS analysis: OK\n"})
    void notJson(String content) throws Exception {
      refused(content.getBytes(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @EnumSource(value = ReportRenderer.Format.class, names = "JSON", mode = EnumSource.Mode.EXCLUDE)
    void otherReportsOfThisTool(ReportRenderer.Format format) throws Exception {
      refused(ReportRenderer.of(format, false, dir).render(Reports.report(f(A))).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void endlessNestingIsAnErrorNotACrash() throws Exception {
      refused("[".repeat(3_000_000).getBytes(StandardCharsets.UTF_8));
      refused(("{\"findings\":" + "[".repeat(1_000_000)).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void missingFileAndDirectory() {
      assertThrows(NoSuchFileException.class, () -> Baseline.read(dir.resolve("missing.json")));
      assertThrows(IOException.class, () -> Baseline.read(dir));
    }

    @Test
    void aByteOrderMarkIsFine() throws Exception {
      Path file = save(Reports.report(f(A)));
      Files.writeString(file, "\uFEFF" + Files.readString(file));
      assertEquals(List.of(), Baseline.read(file).newOnes(List.of(f(A))));
    }

    @Test
    void entriesWithMissingFieldsMatchNothing() throws Exception {
      Path file = Files.writeString(dir.resolve("odd.json"),
          "{\"findings\":[{},null,7,\"x\",[],{\"code\":null,\"source\":null},{\"source\":\"" + A + "\"}]}");
      assertEquals(List.of(f(A), f(null)), Baseline.read(file).newOnes(List.of(f(A), f(null))));
    }

    /** Every message differs, the most expensive case. */
    @Test
    void aHugeBaseline() throws Exception {
      List<Finding> before = new ArrayList<>();
      List<Finding> now = new ArrayList<>();
      for (int i = 0; i < 10_000; i++) {
        before.add(f("UNKNOWN_TAG", A, i, "Segment " + i + " has an unknown tag."));
        now.add(f("UNKNOWN_TAG", A, i + 1, "Segment " + (i + 5_000) + " has an unknown tag."));
      }
      Finding extra = f("TAB_CHARACTER", A, 1, "tab");
      now.add(extra);
      Baseline b = baseline(before.toArray(Finding[]::new));
      assertEquals(List.of(extra), assertTimeout(TimeLimit.seconds(30), () -> b.newOnes(now)));
    }
  }

  @Test
  void readingDoesNotNeedAnythingButTheFindings() throws Exception {
    Path file = Files.writeString(dir.resolve("small.json"),
        "{\"findings\":[{\"code\":\"UNKNOWN_TAG\",\"source\":\"" + A + "\",\"unknown\":1}],\"future\":{}}");
    assertFalse(Baseline.read(file).newOnes(List.of(f(A), f(B))).contains(f(A)));
  }

  // ------------------------------------------------------------------ merged findings and local files

  @Nested
  class SeveralPlaces {

    private Finding unreachable(String... sources) {
      return f("SEGMENT_UNREACHABLE", sources[0], null, "Segment returned HTTP 404.").mergedFor(List.of(sources));
    }

    @Test
    void onlyTheNewPlacesStay() throws Exception {
      Baseline b = baseline(unreachable("http://example.com/v1/a.ts", "http://example.com/v2/a.ts"));
      assertEquals(List.of(unreachable("http://example.com/v3/a.ts", "http://example.com/v4/a.ts")),
          b.newOnes(List.of(unreachable("http://example.com/v1/a.ts", "http://example.com/v3/a.ts",
              "http://example.com/v4/a.ts"))));
      Finding one = b.newOnes(List.of(unreachable("http://example.com/v2/a.ts", "http://example.com/v3/a.ts"))).get(0);
      assertEquals("http://example.com/v3/a.ts", one.source());
      assertEquals("Segment returned HTTP 404.", one.message());
      assertEquals(List.of(), one.alsoIn());
    }

    /** Messages quote the playlist, so they can be cut; the part that is left has to be enough. */
    @Test
    void messagesThatWereCutAreRecognized() throws Exception {
      Finding one = f("KEY_INVALID_METHOD", A, 3, "Not a method: " + "x".repeat(3_000_000));
      Finding two = f("KEY_INVALID_METHOD", A, 4, "Not a method: " + "y".repeat(3_000_000));
      assertEquals(List.of(two), baseline(one).newOnes(List.of(two, one)));
      assertEquals(List.of(two), redacted(one).newOnes(List.of(two, one)));
      Baseline b = baseline(one.mergedFor(List.of(A, B)));
      assertEquals(List.of(), b.newOnes(List.of(one, one.withSource(B))));
      assertEquals(List.of(one.withSource(A + "x")), b.newOnes(List.of(one.mergedFor(List.of(A, B, A + "x")))));
    }

    @Test
    void fewerPlacesThanBeforeAreKnown() throws Exception {
      Baseline b = baseline(unreachable("http://example.com/v1/a.ts", "http://example.com/v2/a.ts"));
      assertEquals(List.of(), b.newOnes(List.of(unreachable("http://example.com/v2/a.ts"))));
    }
  }

  @Nested
  class LocalFiles {

    private Baseline of(String input, String source) throws Exception {
      Path file = java.nio.file.Files.createTempFile("baseline", ".json");
      try {
        java.nio.file.Files.writeString(file, "{\"url\":\"" + input + "\",\"findings\":[{\"severity\":\"ERROR\","
            + "\"code\":\"X\",\"message\":\"m\",\"source\":\"" + source + "\"}]}");
        return Baseline.read(file);
      } finally {
        java.nio.file.Files.delete(file);
      }
    }

    @Test
    void anotherCheckoutDirectoryDoesNotMatter() throws Exception {
      Baseline b = of("file:///home/a/repo/out/master.m3u8", "file:///home/a/repo/out/v1/media.m3u8");
      assertEquals(List.of(), b.newOnes(List.of(f("X", "file:///ci/work/out/v1/media.m3u8", 1, "m")),
          "file:///ci/work/out/master.m3u8"));
      Finding other = f("X", "file:///ci/work/out/v2/media.m3u8", 1, "m");
      assertEquals(List.of(other), b.newOnes(List.of(other), "file:///ci/work/out/master.m3u8"));
    }

    @Test
    void filesNextToTheFolderOfThePlaylistWorkToo() throws Exception {
      Baseline b = of("file:///a/hls/master.m3u8", "file:///a/audio/en.m3u8");
      assertEquals(List.of(), b.newOnes(List.of(f("X", "file:///b/audio/en.m3u8", 1, "m")), "file:///b/hls/master.m3u8"));
    }

    @Test
    void anotherHostIsAnotherPlace() throws Exception {
      Baseline b = of("https://example.com/out/master.m3u8", "https://example.com/out/v1.m3u8");
      Finding there = f("X", "https://example.net/out/v1.m3u8", 1, "m");
      assertEquals(List.of(there), b.newOnes(List.of(there), "https://example.net/out/master.m3u8"));
    }
  }
}
