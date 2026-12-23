package ai.hlsanalyzer.report;

import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport.Corrected;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.testutil.MapFetcher;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link CorrectedPlaylists}: where the files go, whatever the server calls them. */
class CorrectedPlaylistsTest {

  private static final String WRONG = lines("#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "my video.ts", "#EXT-X-ENDLIST");
  private static final String RIGHT = WRONG.replace("my video", "my%20video");
  private static final String MASTER = "https://example.com/live/main/master.m3u8";

  @TempDir
  Path work;

  private static Response response(String uri, byte[] body, boolean truncated) {
    URI u = URI.create(uri);
    return new Response(u, u, 200, body, MapFetcher.M3U8, 1, truncated);
  }

  private static Response wrong(String uri) {
    return response(uri, WRONG.getBytes(StandardCharsets.UTF_8), false);
  }

  private List<Corrected> write(Response... loaded) throws IOException {
    return new CorrectedPlaylists(work, Path.of("out")).write(List.of(loaded));
  }

  /** Corrects playlists with these URIs, and returns where they are. */
  private List<String> places(String... uris) throws IOException {
    List<Corrected> all = write(Stream.of(uris).map(CorrectedPlaylistsTest::wrong).toArray(Response[]::new));
    assertEquals(List.of(uris), all.stream().map(Corrected::source).toList());
    return all.stream().map(c -> c.file().replace('\\', '/')).toList();
  }

  /** Every file and link in the working directory, relative to it. */
  private List<String> files() throws IOException {
    try (Stream<Path> all = Files.walk(work)) {
      return all.filter(p -> !Files.isDirectory(p)).map(p -> work.relativize(p).toString().replace('\\', '/')).sorted().toList();
    }
  }

  // ------------------------------------------------------------------ places

  @Nested
  class Places {

    @Test
    void playlistsFromOneServerKeepTheirPlaces() throws IOException {
      assertEquals(List.of("out/main/master.m3u8", "out/audio/en/a.m3u8", "out/main/v1/v.m3u8"),
          places(MASTER, "https://example.com/live/audio/en/a.m3u8", "https://example.com/live/main/v1/v.m3u8"));
      assertEquals(List.of("out/audio/en/a.m3u8", "out/main/master.m3u8", "out/main/v1/v.m3u8"), files());
      assertEquals(RIGHT, Files.readString(work.resolve("out/main/../audio/en/a.m3u8")), "../audio/en/a.m3u8 still leads there");
    }

    @Test
    void aPlaylistOnItsOwnIsDirectlyInTheFolder() throws IOException {
      assertEquals(List.of("out/master.m3u8"), places(MASTER + "?token=fake"));
    }

    /** It isn't written, but the others have to be where they would be next to it. */
    @Test
    void playlistsWithoutMistakesCountForThePlaces() throws IOException {
      Response right = response(MASTER, RIGHT.getBytes(StandardCharsets.UTF_8), false);
      List<Corrected> all = write(right, wrong("https://example.com/live/audio/a.m3u8"));
      assertEquals(List.of("out/audio/a.m3u8"), all.stream().map(c -> c.file().replace('\\', '/')).toList());
      assertEquals(List.of("out/audio/a.m3u8"), files());
    }

    @Test
    void otherServersHaveAFolderOfTheirOwn() throws IOException {
      assertEquals(List.of("out/master.m3u8", "out/cdn.example.com_8443/live/v.m3u8", "out/example.com/live/main/w.m3u8"),
          places(MASTER, "https://cdn.example.com:8443/live/v.m3u8", "http://example.com/live/main/w.m3u8"));
    }

    @Test
    void theSamePathWithAnotherQuery() throws IOException {
      assertEquals(List.of("out/master.m3u8", "out/v.m3u8", "out/v-2.m3u8", "out/v-2-2.m3u8", "out/v-3.m3u8"),
          places(MASTER, "https://example.com/live/main/v.m3u8?rate=1", "https://example.com/live/main/v.m3u8?rate=2",
              "https://example.com/live/main/v-2.m3u8", "https://example.com/live/main/v.m3u8?rate=3"));
      assertEquals(5, files().size());
    }

    /** On many disks, these are the same file. */
    @Test
    void namesThatDifferOnlyInTheirCase() throws IOException {
      assertEquals(List.of("out/V.m3u8", "out/v-2.m3u8"), places("https://example.com/V.m3u8", "https://example.com/v.m3u8"));
      assertEquals(2, files().size());
    }

    @Test
    void namesWithoutAnExtension() throws IOException {
      assertEquals(List.of("out/stream", "out/stream-2", "out/.hidden", "out/.hidden-2"), places("https://example.com/stream",
          "https://example.com/stream?a=1", "https://example.com/.hidden", "https://example.com/.hidden?a=1"));
    }

    @Test
    void aPathThatEndsWithASlash() throws IOException {
      assertEquals(List.of("out/index.m3u8"), places("https://example.com"));
      assertEquals(List.of("out/index.m3u8"), places("https://example.com/"));
      assertEquals(List.of("out/live/index.m3u8", "out/vod/a/index.m3u8"),
          places("https://example.com/live/", "https://example.com/vod/a/"));
    }

    /** {@code show} lists {@code show/720.m3u8}: on a server, a name can be both. */
    @Test
    void aPlaylistThatIsAlsoAFolder() throws IOException {
      String show = "https://example.com/live/show";
      assertEquals(2, places(show, show + "/720.m3u8").size());
      assertEquals(2, files().size(), files().toString());
    }

    @Test
    void aFolderThatIsAlsoAPlaylist() throws IOException {
      String show = "https://example.com/live/show";
      assertEquals(2, places(show + "/720.m3u8", show).size());
      assertEquals(2, files().size(), files().toString());
    }

    @Test
    void anAbsoluteFolderIsShownAsItWasGiven() throws IOException {
      Path folder = work.resolve("elsewhere");
      Corrected c = new CorrectedPlaylists(work.resolve("unused"), folder).write(List.of(wrong(MASTER))).get(0);
      assertEquals(folder.resolve("master.m3u8").toString().replace(File.separatorChar, '/'), c.file());
      assertEquals(List.of("elsewhere/master.m3u8"), files());
    }

    @Test
    void aSecondRunReplacesTheFirst() throws IOException {
      assertEquals(places(MASTER, "https://example.com/live/a.m3u8"), places(MASTER, "https://example.com/live/a.m3u8"));
      assertEquals(2, files().size());
    }
  }

  // ------------------------------------------------------------------ names from a hostile server

  @Nested
  class Names {

    /** One file, inside the folder, with a name that no system reads as a path. */
    private String placeOf(String uri) throws IOException {
      String place = places("https://example.com/m.m3u8", uri).get(1);
      assertEquals(2, files().size(), files().toString());
      assertTrue(files().stream().allMatch(f -> f.startsWith("out/")), files().toString());
      String[] parts = place.split("/");
      assertEquals("out", parts[0]);
      for (String part : parts) {
        assertFalse(part.isEmpty() || part.matches("\\.+"), place);
        assertFalse(part.matches("(?s).*[\\p{Cntrl}\\\\:*?\"<>|].*"), place);
      }
      assertEquals(RIGHT, Files.readString(work.resolve(place)));
      return place;
    }

    @ParameterizedTest
    @ValueSource(strings = {"/%2e%2e/%2E%2E/%2e%2e/a.m3u8", "/../../../a.m3u8", "/..%2F..%2F..%2Fa.m3u8", "/%2Fetc%2Fa.m3u8",
        "/..%5C..%5Ca.m3u8", "/C:%5Cwindows%5Ca.m3u8", "/C:/a.m3u8", "/a.m3u8:stream", "/%2e%2e", "/..", "/.", "/%2e", "/...", "//a.m3u8",
        "/a%00.m3u8", "/a%0A%0D%1B%5B2J.m3u8", "/a%7F.m3u8", "/%2A%3F%22%3C%3E%7C.m3u8", "/~/a.m3u8", "/%7Eroot/a.m3u8", "/%FF%FE.m3u8"})
    void neverLeaveTheFolder(String path) throws IOException {
      placeOf("https://example.com" + path);
    }

    @Test
    void ofOtherServers() throws IOException {
      placeOf("https://..:80/a.m3u8".replace("..", "a..b"));
      assertTrue(places("https://example.com/m.m3u8", "https://[2001:db8::1]:8443/a.m3u8").get(1).endsWith("/a.m3u8"));
      assertTrue(files().stream().noneMatch(f -> f.contains(":")), files().toString());
    }

    @Test
    void areDecodedOnce() throws IOException {
      assertEquals("out/my video+1.m3u8", placeOf("https://example.com/my%20video+1.m3u8"));
    }

    @Test
    void percentSignsThatWereEncodedTwice() throws IOException {
      assertEquals("out/%2e%2e%2fa.m3u8", placeOf("https://example.com/%252e%252e%252fa.m3u8"));
    }

    @Test
    void keepTheirEndWhenTheyAreLong() throws IOException {
      String place = placeOf("https://example.com/" + "a".repeat(5_000) + "-720p.m3u8");
      assertTrue(place.endsWith("aaa-720p.m3u8"), place);
      assertTrue(place.length() <= 255, place);
    }

    /** Most file systems on Linux allow 255 bytes, not characters. */
    @Test
    void fitWhenEachCharacterTakesSeveralBytes() throws IOException {
      String place = places("https://example.com/m.m3u8", "https://example.com/" + "%E3%81%82".repeat(200) + ".m3u8").get(1);
      int bytes = Path.of(place).getFileName().toString().getBytes(StandardCharsets.UTF_8).length;
      assertTrue(bytes <= 255, bytes + " bytes");
    }

    /** A character can take two places in a Java string, and half of it isn't a name. */
    @ParameterizedTest
    @ValueSource(strings = {".m3u8", "a.m3u8"})
    void areNotCutInTheMiddleOfACharacter(String end) throws IOException {
      assertTrue(placeOf("https://example.com/" + "%F0%9F%98%80".repeat(200) + end).endsWith(end));
    }
  }

  // ------------------------------------------------------------------ what isn't written

  @Nested
  class NotWritten {

    @Test
    void playlistsWithoutMistakes() throws IOException {
      assertEquals(List.of(), write(response(MASTER, RIGHT.getBytes(StandardCharsets.UTF_8), false)));
      assertEquals(List.of(), write());
      assertEquals(List.of(), files());
      assertFalse(Files.exists(work.resolve("out")), "not even the folder");
    }

    /** Read as UTF-8, these characters are lost already. */
    @Test
    void textInAnotherEncoding() throws IOException {
      byte[] latin = WRONG.replace("my video", "my vidéo").getBytes(StandardCharsets.ISO_8859_1);
      assertEquals(List.of(), write(response(MASTER, latin, false), response("https://example.com/b.m3u8",
          WRONG.getBytes(StandardCharsets.UTF_16), false)));
      assertEquals(List.of(), files());
    }

    @Test
    void aPlaylistThatWasCutOff() throws IOException {
      assertEquals(List.of(), write(response(MASTER, WRONG.getBytes(StandardCharsets.UTF_8), true)));
      assertEquals(List.of(), files());
    }

    @Test
    void textInUtf8IsWrittenAsItIs() throws IOException {
      String text = WRONG.replace("my video", "my vidéo 日本");
      write(response(MASTER, text.getBytes(StandardCharsets.UTF_8), false));
      assertEquals(text.replace("my vidéo ", "my%20vidéo%20"), Files.readString(work.resolve("out/master.m3u8")));
    }
  }

  // ------------------------------------------------------------------ originals

  @Nested
  class Originals {

    private Response local(String path, String text) throws IOException {
      Path file = work.resolve(path);
      Files.createDirectories(file.getParent());
      Files.writeString(file, text);
      return response(file.toUri().toString(), text.getBytes(StandardCharsets.UTF_8), false);
    }

    private void assertRefused(String folder, String name, Response... loaded) throws IOException {
      List<String> before = files();
      IOException e = assertThrows(IOException.class, () -> new CorrectedPlaylists(work, Path.of(folder)).write(List.of(loaded)));
      assertTrue(e.getMessage().replace('\\', '/').startsWith(name + " is one of the playlists that were checked."), e.getMessage());
      assertEquals(before, files(), "nothing is written when one file can't be");
      for (Response r : loaded) {
        assertEquals(r.text(), Files.readString(Path.of(r.finalUri())), r.finalUri().toString());
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"in", "./in", "in/../in", "out/../in"})
    void areNeverReplaced(String folder) throws IOException {
      assertRefused(folder, Path.of(folder).resolve("master.m3u8").toString().replace('\\', '/'), local("in/master.m3u8", WRONG),
          local("in/v1/v.m3u8", WRONG));
    }

    /** The first file would have been fine. */
    @Test
    void areNeverReplacedThroughALink() throws IOException {
      Response master = local("in/master.m3u8", WRONG);
      Response variant = local("in/v1/v.m3u8", WRONG);
      Files.createDirectories(work.resolve("out/v1"));
      Files.createSymbolicLink(work.resolve("out/v1/v.m3u8"), work.resolve("in/v1/v.m3u8"));
      assertRefused("out", "out/v1/v.m3u8", master, variant);
      assertFalse(Files.exists(work.resolve("out/master.m3u8")));
    }

    @Test
    void areNeverReplacedByAnotherPlaylist() throws IOException {
      Response master = local("in/master.m3u8", WRONG);
      Response right = local("in/right.m3u8", RIGHT);
      Files.createDirectories(work.resolve("out"));
      Files.createLink(work.resolve("out/master.m3u8"), work.resolve("in/right.m3u8"));
      assertRefused("out", "out/master.m3u8", master, right);
    }

    @Test
    void stayAsTheyAreInAnyOtherFolder() throws IOException {
      Response master = local("in/master.m3u8", WRONG);
      Response audio = local("audio/a.m3u8", WRONG);
      write(master, audio);
      assertEquals(WRONG, Files.readString(work.resolve("in/master.m3u8")));
      assertEquals(WRONG, Files.readString(work.resolve("audio/a.m3u8")));
      assertEquals(RIGHT, Files.readString(work.resolve("out/in/master.m3u8")));
      assertEquals(RIGHT, Files.readString(work.resolve("out/audio/a.m3u8")));
    }
  }
}
