package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.StreamList.Entry;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class StreamListTest {

  private static final String A = "https://example.com/a/master.m3u8";
  private static final String B = "https://example.com/b/master.m3u8";

  @TempDir
  Path folder;

  private StreamList parse(String... lines) {
    return StreamList.parse(lines(lines), folder);
  }

  private static List<String> names(StreamList list) {
    return list.streams().stream().map(Entry::name).toList();
  }

  private static List<String> addresses(StreamList list) {
    return list.streams().stream().map(e -> e.uri().toString()).toList();
  }

  private String refused(String... lines) {
    return assertThrows(IllegalArgumentException.class, () -> parse(lines)).getMessage();
  }

  // ------------------------------------------------------------------ lines

  @Nested
  class Lines {

    @Test
    void oneStreamPerLineWithANameBehindItIfYouLike() {
      StreamList list = parse("# the channels", "", A + "    News at  ten ", "  " + B + "\tSports", "https://example.com/c.m3u8", "   ", "#" + A);
      assertEquals(List.of(new Entry("News at  ten", URI.create(A)), new Entry("Sports", URI.create(B)),
          new Entry("example.com/c.m3u8", URI.create("https://example.com/c.m3u8"))), list.streams());
      assertEquals(0, list.repeated());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n", "\r"})
    void anyLineEnding(String end) {
      StreamList list = StreamList.parse(String.join(end, "\uFEFF" + A + " One", "", B + " Two"), folder);
      assertEquals(List.of("One", "Two"), names(list));
      assertEquals(List.of(A, B), addresses(list));
    }

    @Test
    void aByteOrderMarkBeforeAComment() {
      assertEquals(List.of("One"), names(parse("\uFEFF# channels", A + " One")));
    }

    @Test
    void theNumberOfTheLineThatCantBeUsed() {
      assertEquals("line 2 is not a valid URL or path", refused(A, "http://", B));
      assertEquals("line 3 is not a valid URL or path", refused(A, "", "https://example.com/%zz?token=abc"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\n\n", "# nothing yet\n", "#EXTM3U\n#EXTINF:-1,News\n", "\uFEFF"})
    void withoutStreams(String text) {
      assertEquals("no streams in it", assertThrows(IllegalArgumentException.class, () -> StreamList.parse(text, folder)).getMessage());
    }
  }

  // ------------------------------------------------------------------ channel lists

  @Nested
  class ChannelLists {

    @Test
    void theTitleIsTheName() {
      StreamList list = parse("#EXTM3U x-tvg-url=\"https://example.com/guide.xml\"",
          "#EXTINF:-1 tvg-id=\"n\" group-title=\"News, local\",Channel 1, the first",
          "#EXTGRP:News",
          "#EXTVLCOPT:http-user-agent=x",
          A,
          "#EXTINF:-1,Channel 2",
          B);
      assertEquals(List.of("Channel 1, the first", "Channel 2"), names(list));
      assertEquals(List.of(A, B), addresses(list));
    }

    /** A title belongs to the next address only, or every name after a gap would be one off. */
    @Test
    void aTitleIsNeverUsedForTheStreamAfterTheNextOne() {
      StreamList list = parse("#EXTM3U", "#EXTINF:-1,One", A, B, "#EXTINF:-1,", "https://example.com/c.m3u8", "#EXTINF:-1",
          "https://example.com/d.m3u8", "#EXTINF:-1,Five", "https://example.com/e.m3u8");
      assertEquals(List.of("One", "example.com/b/master.m3u8", "example.com/c.m3u8", "example.com/d.m3u8", "Five"), names(list));
    }

    @Test
    void theTitleOfARepeatedAddressIsntKeptForTheNextOne() {
      StreamList list = parse("#EXTINF:-1,One", A, "#EXTINF:-1,Again", A, B);
      assertEquals(List.of("One", "example.com/b/master.m3u8"), names(list));
      assertEquals(1, list.repeated());
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n",
        "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8\n", "#EXTM3U\r\n#EXTINF:6,\r\na.ts\r\n#EXT-X-ENDLIST\r\n"})
    void anHlsPlaylistIsRefusedAndSaysWhatToDo(String playlist) {
      String why = assertThrows(IllegalArgumentException.class, () -> StreamList.parse(playlist, folder)).getMessage();
      assertTrue(why.contains("HLS playlist") && why.contains("Without --streams"), why);
    }
  }

  // ------------------------------------------------------------------ paths

  @Nested
  class Paths {

    @Test
    void startAtTheFolder() {
      assertEquals(List.of(folder.resolve("out/a.m3u8").toUri().toString(), folder.getParent().resolve("b.m3u8").toUri().toString()),
          addresses(parse("out/a.m3u8 One", "../b.m3u8 Two")));
    }

    @Test
    void mayHaveSpacesWhenThereIsSuchAFile() throws IOException {
      Files.createDirectories(folder.resolve("my streams"));
      Files.writeString(folder.resolve("my streams/a b.m3u8"), "#EXTM3U");
      StreamList list = parse("my streams/a b.m3u8", "other.m3u8 a name");
      assertEquals(List.of(folder.resolve("my streams/a b.m3u8").toUri(), folder.resolve("other.m3u8").toUri()),
          list.streams().stream().map(Entry::uri).toList());
      assertEquals(List.of("my streams/a b.m3u8", "a name"), names(list));
    }

    @Test
    void thatCantExistAreAnErrorOfTheirLine() {
      assertEquals("line 2 is not a valid URL or path", refused(A, "a\0b.m3u8 with a name"));
    }
  }

  // ------------------------------------------------------------------ names

  @Nested
  class Names {

    /** Reports and folders go by the name, so two streams with one name would be one. */
    @Test
    void areUnique() {
      StreamList list = parse("https://example.com/1 News", "https://example.com/2 News", "https://example.com/3 News (2)",
          "https://example.com/4 News", "https://example.com/5 News (2)", "https://example.com/6 News (3)");
      List<String> names = names(list);
      assertEquals(6, new HashSet<>(names).size(), names.toString());
      assertEquals("News", names.get(0));
      assertEquals("News (2)", names.get(2), "a name that was chosen stays: " + names);
      assertEquals("News (3)", names.get(5), "a name that was chosen stays: " + names);
      assertEquals(List.of("https://example.com/1", "https://example.com/2", "https://example.com/3", "https://example.com/4",
          "https://example.com/5", "https://example.com/6"), addresses(list));
    }

    @Test
    void areUniqueWhenOnlyTheQueryDiffers() {
      List<String> names = names(parse("https://example.com/live.m3u8?channel=1", "https://example.com/live.m3u8?channel=2"));
      assertEquals(List.of("example.com/live.m3u8", "example.com/live.m3u8 (2)"), names);
    }

    @Test
    void longOnesAreCutBetweenCharacters() {
      String flags = "\uD83C\uDFC1".repeat(200);
      List<String> names = names(parse(A + " " + flags, B + " " + flags, "https://example.com/c " + "x".repeat(80)));
      assertEquals(80, names.get(0).codePointCount(0, names.get(0).length()));
      assertTrue(names.get(0).endsWith("\uD83C\uDFC1…"), names.get(0));
      assertEquals(names.get(0) + " (2)", names.get(1));
      assertEquals("x".repeat(80), names.get(2));
    }

    @ParameterizedTest
    @CsvSource({
        "https://example.com/live/master.m3u8?token=s3cret, example.com/live/master.m3u8",
        "https://example.com/live/master.m3u8#s3cret, example.com/live/master.m3u8",
        "https://user:s3cret@example.com/live/master.m3u8, example.com/live/master.m3u8",
        "https://user:p@s3cret@example.com/live/master.m3u8, example.com/live/master.m3u8",
        "https://user:s3cret@example.com?x=s3cret, example.com",
        "HTTPS://user:s3cret@EXAMPLE.com:8443/a.m3u8, EXAMPLE.com:8443/a.m3u8",
        "https://example.com/one/two/three/four/five/six/seven/master.m3u8?token=s3cret, example.com/…/seven/master.m3u8",
        "https://user:s3cret@example.com/one/two/three/four/five/six/seven/master.m3u8, example.com/…/seven/master.m3u8"})
    void defaultNamesHaveNoQueryAndNoUserInfo(String address, String expected) {
      String name = names(parse(address)).get(0);
      assertEquals(expected, name);
      assertFalse(name.contains("s3cret"), name);
    }

    @Test
    void theMiddleOfALongPathIsLeftOut() {
      assertEquals(List.of("…/deep/master.m3u8"), names(parse("a/very/long/folder/with/many/parts/and/more/deep/master.m3u8")));
    }
  }

  // ------------------------------------------------------------------ how many

  @Nested
  class HowMany {

    private static String list(int n) {
      return IntStream.range(0, n).mapToObj(i -> "https://example.com/" + i + ".m3u8 Stream " + i).collect(Collectors.joining("\n"));
    }

    @Test
    void repeatedAddressesAreCheckedOnceAndCounted() {
      StreamList list = parse(A + " One", B + " Two", A + " Three", A, B + "?x=1 Four");
      assertEquals(List.of("One", "Two", "Four"), names(list));
      assertEquals(2, list.repeated());
    }

    @Test
    void theSameFileWrittenInAnotherWayIsRepeated() {
      assertEquals(1, parse("out/a.m3u8", "./out/../out/a.m3u8 Again").repeated());
    }

    @Test
    void atMostAThousand() {
      assertEquals(1000, StreamList.parse(list(1000), folder).streams().size());
      assertEquals(1000, StreamList.parse(list(1000) + "\n" + list(1000), folder).repeated(), "repeated ones don't count");
      assertEquals("more than 1000 streams",
          assertThrows(IllegalArgumentException.class, () -> StreamList.parse(list(1001), folder)).getMessage());
    }
  }
}
