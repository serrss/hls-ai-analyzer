package ai.hlsanalyzer.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.report.JsonRenderer;
import ai.hlsanalyzer.testutil.Reports;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The report of a list as the baseline of the next one: which earlier stream is compared with which. */
class BaselineStreamsTest {

  private static final String A = "https://example.com/a/master.m3u8";
  private static final String B = "https://example.com/b/master.m3u8";
  /** The same playlist for both, so that only the choice of the stream decides what is known. */
  private static final String SHARED = "https://cdn.example.com/shared.m3u8";
  private static final Finding LONG = new Finding(Severity.ERROR, "EXTINF_EXCEEDS_TARGET", "Too long.", SHARED, 3, null);
  private static final Finding TAG = new Finding(Severity.INFO, "UNKNOWN_TAG", "Unknown.", SHARED, 4, null);

  @TempDir
  Path dir;

  private static Overview.Stream stream(String name, String url, Finding... findings) {
    return new Overview.Stream(name, url, null, Reports.report(findings));
  }

  private static Overview overview(Overview.Stream... streams) {
    return Overview.of(List.of(streams), Reports.STARTED, 1, List.of());
  }

  private Baseline.Streams read(Overview overview) throws IOException {
    return Baseline.Streams.read(Files.writeString(dir.resolve("known.json"), new JsonRenderer().render(overview)));
  }

  /** What is new in a stream that has both findings now. */
  private static List<Finding> newIn(Baseline.Streams known, String url, String name) {
    Baseline b = known.of(url, name);
    assertNotNull(b, name + " was in the list before");
    return b.newOnes(List.of(LONG, TAG));
  }

  @Test
  void eachStreamHasItsOwn() throws IOException {
    Baseline.Streams known = read(overview(stream("A", A, LONG), stream("B", B, TAG)));
    assertEquals(List.of(TAG), newIn(known, A, "A"));
    assertEquals(List.of(LONG), newIn(known, B, "B"));
  }

  @Test
  void theAddressCountsMoreThanTheName() throws IOException {
    Baseline.Streams known = read(overview(stream("A", A, LONG), stream("B", B, TAG)));
    assertEquals(List.of(TAG), newIn(known, A, "B"), "the names were swapped");
    assertEquals(List.of(TAG), newIn(known, A, "Renamed"));
  }

  @Test
  void theNameCountsWhenTheAddressHasChanged() throws IOException {
    Baseline.Streams known = read(overview(stream("A", A, LONG), stream("B", B, TAG)));
    assertEquals(List.of(LONG), newIn(known, "https://example.com/v2/master.m3u8", "B"));
  }

  @Test
  void tokensThatChangeDontMatter() throws IOException {
    Overview before = overview(stream("A", "https://user:old@example.com/a/master.m3u8?token=old", LONG), stream("B", B, TAG));
    for (Overview o : List.of(before, before.redacted())) {
      assertEquals(List.of(TAG), newIn(read(o), "https://user:new@example.com/a/master.m3u8?token=new", "Renamed"));
    }
  }

  /** Many servers have one address for all channels, and the query says which. */
  @Test
  void streamsThatDifferOnlyInTheirQueryArentMixedUp() throws IOException {
    String one = "https://example.com/live.m3u8?channel=1";
    String two = "https://example.com/live.m3u8?channel=2";
    Baseline.Streams known = read(overview(stream("One", one, LONG), stream("Two", two, TAG)));
    assertEquals(List.of(LONG), newIn(known, two, "Two"));
    assertEquals(List.of(TAG), newIn(known, one, "One"), "One is compared with what was known of Two");
  }

  @Test
  void streamsThatDifferOnlyInTheirTokenAreFoundByTheirNames() throws IOException {
    Baseline.Streams known = read(overview(stream("One", A + "?token=1", LONG), stream("Two", A + "?token=2", TAG)));
    assertEquals(List.of(TAG), newIn(known, A + "?token=3", "One"));
    assertEquals(List.of(LONG), newIn(known, A + "?token=4", "Two"));
    assertNull(known.of(A + "?token=1", "Three"), "it could be either of them");
  }

  @Test
  void aNewStreamAndOneThatWasntLoadedHaveNone() throws IOException {
    Baseline.Streams known = read(overview(stream("A", A, LONG), new Overview.Stream("Gone", B, "HTTP 404", null)));
    assertNull(known.of("https://example.com/new.m3u8", "New"));
    assertNull(known.of(B, "Gone"));
  }

  @Test
  void aReportOfOneStreamIsRefusedAndTheOtherWayAround() throws IOException {
    Path single = Files.writeString(dir.resolve("single.json"), new JsonRenderer().render(Reports.report(LONG)));
    assertTrue(assertThrows(IOException.class, () -> Baseline.Streams.read(single)).getMessage().contains("--streams"));
    Path list = Files.writeString(dir.resolve("list.json"), new JsonRenderer().render(overview(stream("A", A, LONG))));
    assertEquals("it is the report of a list, so it goes with --streams",
        assertThrows(IOException.class, () -> Baseline.read(list)).getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "[]", "null", "{}", "{\"streams\":1}", "{\"streams\":[{\"name\":\"A\",\"report\":{}}]}",
      "{\"streams\":[{\"name\":\"A\",\"report\":null}]}", "no json"})
  void somethingElseIsAnErrorAndNotAnEmptyBaseline(String text) throws IOException {
    Path file = Files.writeString(dir.resolve("other.json"), text);
    assertThrows(IOException.class, () -> Baseline.Streams.read(file));
  }

  @Test
  void aMissingFile() {
    assertThrows(NoSuchFileException.class, () -> Baseline.Streams.read(dir.resolve("none.json")));
  }
}
