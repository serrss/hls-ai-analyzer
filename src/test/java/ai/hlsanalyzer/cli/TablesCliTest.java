package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.FakeProgram;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Tables with several lines in a cell, as {@code --players} has them: in each format a row stays one row, and says what the JSON report says. */
class TablesCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PLAYERS = "Where it plays";
  private static final Pattern HTML_CELL = Pattern.compile("<td>(.*?)</td>");
  private static final Pattern TEXT_CELL = Pattern.compile("\\S+(?: {1,2}\\S+)*");

  @TempDir
  Path work;

  @BeforeEach
  void subtitles() throws IOException {
    write("text.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:60", "#EXTINF:60,", "text.vtt", "#EXT-X-ENDLIST");
    write("text.vtt", "WEBVTT", "", "00:00:01.000 --> 00:00:04.000", "Hello there, my friend.");
  }

  private void write(String name, String... lines) throws IOException {
    Files.writeString(work.resolve(name), String.join("\n", lines) + "\n");
  }

  private String report(String format, String... args) {
    Main main = new Main();
    main.env = Map.of();
    main.workingDir = work;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    int code = cl.execute(Stream.concat(Stream.of("--no-ai", "-q", "--segments", "0", "-f", format), Arrays.stream(args)).toArray(String[]::new));
    assertTrue(code < Main.EXIT_USAGE, err.toString());
    return out.toString();
  }

  // ---------------------------------------------------------------- reading a table

  /** The rows of the first table with this title: their cells, and the lines of each cell. */
  private static List<List<List<String>>> rows(String format, String report, String title) {
    return switch (format) {
      case "text" -> text(report, title);
      case "markdown" -> markdown(report, title);
      default -> html(report, title);
    };
  }

  /** A cell begins where the one above it begins, and a line without a first cell belongs to the row above. */
  private static List<List<List<String>>> text(String report, String title) {
    List<String> lines = report.lines().toList();
    int at = lines.indexOf(title) + 1;
    assertTrue(at > 0, report);
    List<List<List<String>>> rows = new ArrayList<>();
    int end = at;
    while (end < lines.size() && !lines.get(end).isEmpty()) {
      end++;
    }
    List<String> table = lines.subList(at, end - 1); // the last one explains it
    // Those of the first line without an empty cell.
    List<Integer> columns = table.stream().map(l -> TEXT_CELL.matcher(l).results().map(MatchResult::start).toList())
        .reduce((a, b) -> b.size() > a.size() ? b : a).orElseThrow();
    assertEquals(2, columns.get(0), "each table is indented by two");
    for (String line : table) {
      assertEquals(line.stripTrailing(), line, "blanks at the end");
      if (line.charAt(2) != ' ') {
        rows.add(new ArrayList<>(columns.stream().map(c -> (List<String>) new ArrayList<String>()).toList()));
      }
      TEXT_CELL.matcher(line).results().forEach(cell -> {
        assertTrue(columns.contains(cell.start()), "not under its column: " + line);
        rows.get(rows.size() - 1).get(columns.indexOf(cell.start())).add(cell.group());
      });
    }
    return rows;
  }

  private static List<List<List<String>>> markdown(String report, String title) {
    List<String> lines = report.lines().toList();
    int at = lines.indexOf("## " + title);
    assertTrue(at > 0, report);
    while (!lines.get(at).startsWith("|---")) {
      at++;
    }
    return lines.subList(at + 1, lines.size()).stream().takeWhile(l -> !l.isEmpty()).map(line -> {
      assertTrue(line.startsWith("| ") && line.endsWith(" |"), line);
      return Arrays.stream(line.substring(1, line.length() - 1).split("(?<!\\\\)\\|", -1)).map(cell -> lines(cell.strip()).stream()
          .map(l -> l.replace("\\|", "|").replace("&#124;", "|").replace("]\\(", "](").replace("&lt;", "<")).toList()).toList();
    }).toList();
  }

  private static List<List<List<String>>> html(String report, String title) {
    int at = report.indexOf("<h2>" + title + "</h2>");
    assertTrue(at > 0, report);
    String table = report.substring(report.indexOf("</th></tr>\n", at) + 11, report.indexOf("</table>", at));
    return table.lines().map(row -> {
      assertTrue(row.matches("<tr>(<td>([^<>]|<br>)*</td>)+</tr>"), row);
      return HTML_CELL.matcher(row).results().map(cell -> lines(cell.group(1)).stream()
          .map(l -> l.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")).toList()).toList();
    }).toList();
  }

  private static List<String> lines(String cell) {
    return cell.isEmpty() ? List.of() : List.of(cell.split("<br>", -1));
  }

  // ---------------------------------------------------------------- what a program reads, and what people read

  /** The JSON report has the same words as a list. */
  private static List<List<List<String>>> expected(JsonNode players) {
    List<List<List<String>>> rows = new ArrayList<>();
    for (JsonNode p : players) {
      rows.add(List.of(List.of(p.get("name").asText()), List.of(p.get("plays").asText().toLowerCase()), p.get("points").findValuesAsText("text")));
    }
    return rows;
  }

  /** Without the version of a player and the year of an answer, which the JSON report has as fields of their own. */
  private static List<List<List<String>>> withoutNumbers(List<List<List<String>>> rows) {
    return rows.stream().map(r -> {
      assertEquals(3, r.size(), r.toString());
      assertEquals(List.of(1, 1), List.of(r.get(0).size(), r.get(1).size()), r.toString());
      return List.of(List.of(r.get(0).get(0).replaceAll(" [\\d.]+$", "")), List.of(r.get(1).get(0).replaceAll(", from \\d+$", "")), r.get(2));
    }).toList();
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
      # nobody has anything to say, one player has nothing to say, and everybody has a lot to say
      text     | avc1.64001f,mp4a.40.2   |
      markdown | avc1.64001f,mp4a.40.2   |
      html     | avc1.64001f,mp4a.40.2   |
      text     | hvc1.2.4.L123.B0,ec-3   |
      markdown | hvc1.2.4.L123.B0,ec-3   |
      html     | hvc1.2.4.L123.B0,ec-3   |
      text     | hvc1.2.4.L123.B0,ec-3   | #EXT-X-KEY:METHOD=SAMPLE-AES,URI="k",KEYFORMAT="urn:one"
      markdown | hvc1.2.4.L123.B0,ec-3   | #EXT-X-KEY:METHOD=SAMPLE-AES,URI="k",KEYFORMAT="urn:one"
      html     | hvc1.2.4.L123.B0,ec-3   | #EXT-X-KEY:METHOD=SAMPLE-AES,URI="k",KEYFORMAT="urn:one"
      # a value that would end the cell, the line, the row or the table, if it wasn't escaped
      text     | hvc1.2.4.L123.B0,ec-3   | #EXT-X-KEY:METHOD=SAMPLE-AES,URI="k",KEYFORMAT="a | b |<br>c<br/></td></tr></table><i>[d](e)"
      markdown | hvc1.2.4.L123.B0,ec-3   | #EXT-X-KEY:METHOD=SAMPLE-AES,URI="k",KEYFORMAT="a | b |<br>c<br/></td></tr></table><i>[d](e)"
      html     | hvc1.2.4.L123.B0,ec-3   | #EXT-X-KEY:METHOD=SAMPLE-AES,URI="k",KEYFORMAT="a | b |<br>c<br/></td></tr></table><i>[d](e)"
      markdown | hvc1.2.4.L123.B0,ec-3   | #EXT-X-KEY:METHOD=SAMPLE-AES,URI="k",KEYFORMAT="| --- | --- |"
      """)
  void everyFormatSaysTheSame(String format, String codecs, String key) throws Exception {
    write("master.m3u8", "#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"" + codecs + "\"", "video.m3u8");
    write("video.m3u8", "#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-TARGETDURATION:6", "#EXT-X-MAP:URI=\"init.mp4\"", key == null ? "## no key" : key,
        "#EXTINF:6,", "1.m4s", "#EXT-X-ENDLIST");
    JsonNode players = JSON.readTree(report("json", "--players", "all", "master.m3u8")).get("players");
    assertEquals(8, players.size());
    assertEquals(key != null, players.get(0).get("points").size() > 2, "the stream has to be one with several lines: " + players.get(0));
    assertEquals(expected(players), withoutNumbers(rows(format, report(format, "--players", "all", "master.m3u8"), PLAYERS)));
  }

  /** In a list, only the HTML report has the tables of each stream. */
  @Test
  void eachStreamOfAList() throws Exception {
    String version = "#EXT-X-VERSION:7";
    write("one.m3u8", "#EXTM3U", version, "#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"hvc1.2.4.L123.B0,ec-3\"", "video.m3u8");
    write("two.m3u8", "#EXTM3U", version, "#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"av01.0.08M.08,ac-3\"", "video.m3u8");
    write("video.m3u8", "#EXTM3U", version, "#EXT-X-TARGETDURATION:6", "#EXT-X-MAP:URI=\"init.mp4\"", "#EXTINF:6,", "1.m4s", "#EXT-X-ENDLIST");
    write("list.txt", "one.m3u8 one", "two.m3u8 two");
    String html = report("html", "--players", "hls.js,cast", "--streams", "list.txt");
    int second = html.indexOf("<strong>two</strong>");
    assertTrue(second > html.indexOf("<strong>one</strong>"), html);
    JsonNode streams = JSON.readTree(report("json", "--players", "hls.js,cast", "--streams", "list.txt")).get("streams");
    assertEquals(expected(streams.get(0).get("report").get("players")), withoutNumbers(rows("html", html.substring(0, second), PLAYERS)));
    assertEquals(expected(streams.get(1).get("report").get("players")), withoutNumbers(rows("html", html.substring(second), PLAYERS)));
    assertFalse(html.substring(second).contains("HEVC"), "that is the other stream");
  }

  // ---------------------------------------------------------------- columns

  /** How many columns a terminal needs, for the characters of this test. */
  private static int columns(String text) {
    return text.codePoints().map(c -> c >= 0x300 && c < 0x370 ? 0 : c >= 0x1100 ? 2 : 1).sum();
  }

  /** Names in Chinese, Japanese and Korean take twice as much room, and accents of their own take none. */
  @Test
  void whatIsNextToWideCharacters() throws Exception {
    List<String> names = List.of("English", "日本語", "한국어", "中文（繁體）", "Tie\u0302\u0301ng Vie\u0323\u0302t", "Français", "x");
    List<String> master = new ArrayList<>(List.of("#EXTM3U"));
    for (int i = 0; i < names.size(); i++) {
      master.add("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"" + names.get(i) + "\",LANGUAGE=\"en\",URI=\"" + i + ".m3u8\"");
      Files.copy(work.resolve("text.m3u8"), work.resolve(i + ".m3u8"));
    }
    master.addAll(List.of("#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"avc1.64001f,mp4a.40.2\",SUBTITLES=\"s\"", "text.m3u8"));
    write("master.m3u8", master.toArray(String[]::new));
    List<String> lines = report("text", "--subtitles", "master.m3u8").lines().toList();
    int at = lines.indexOf("Subtitles") + 1;
    assertTrue(at > 0, lines.toString());
    for (int i = 0; i < names.size(); i++) {
      String line = lines.get(at + i);
      assertTrue(line.startsWith("  " + names.get(i) + "   "), line);
      assertEquals(2 + 12 + 3, columns(line.substring(0, line.indexOf("en   ", 2 + names.get(i).length()))), line);
    }
  }

  /** Two ads in one break. In a table for people, they belong to the row above them. */
  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '~', textBlock = """
      text     | ~    Ad 1 ~          | ~    Ad 2 ~
      markdown | ~| Ad 1 | 0:06 |~    | ~| Ad 2 | 0:06 |~
      html     | <td>&emsp;Ad 1</td>  | <td>&emsp;Ad 2</td>
      """)
  void theAdsOfABreak(String format, String first, String second) throws Exception {
    String ffmpeg = FakeProgram.write(work, "ffmpeg", "if [ \"$2\" = -filters ]; then echo ' ... ebur128           A->N       EBU R128 scanner.'; exit 0; fi",
        "while [ \"$1\" != -i ]; do shift; done",
        "exec awk '{ for (i = 0; i < 60; i++) printf \"[Parsed_ebur128_0 @ 0x1] t: %d  TARGET:-23 LUFS    M: %s S: -23.0\\n\", i, $1 }' \"$2\" >&2").toString();
    write("video.m3u8", "#EXTM3U", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "0.ts", "#EXTINF:6,", "1.ts",
        "#EXT-X-CUE-OUT:12", "#EXT-X-DISCONTINUITY", "#EXTINF:6,", "2.ts", "#EXT-X-DISCONTINUITY", "#EXTINF:6,", "3.ts", "#EXT-X-CUE-IN", "#EXT-X-DISCONTINUITY",
        "#EXTINF:6,", "4.ts", "#EXT-X-ENDLIST");
    for (int i = 0; i < 5; i++) {
      write(i + ".ts", i == 2 ? "-15" : "-23");
    }
    String report = report(format, "--loudness", "--ffmpeg", ffmpeg, "video.m3u8");
    assertTrue(report.contains("Break at 0:12") && report.contains(first) && report.contains(second), report);
    assertTrue(report.indexOf("Break at 0:12, ") < report.indexOf(first) && report.indexOf(first) < report.indexOf(second), report);
  }

  /** Only the program decides where a line ends. What a stream has in a name is shown as in all other places of the report. */
  @ParameterizedTest
  @ValueSource(strings = {"text", "markdown", "html"})
  void aLineBreakInAName(String format) throws Exception {
    write("master.m3u8", "#EXTM3U", "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"one\rtwo\",LANGUAGE=\"en\",URI=\"text.m3u8\"",
        "#EXT-X-STREAM-INF:BANDWIDTH=1000000,CODECS=\"avc1.64001f,mp4a.40.2\",SUBTITLES=\"s\"", "text.m3u8");
    String report = report(format, "--subtitles", "master.m3u8");
    assertFalse(report.replace("\r\n", "\n").contains("\r"), report); // on Windows each line of the text ends with both
    assertEquals(List.of("one\\x0dtwo"), rows(format, report, "Subtitles").get(0).get(0));
  }
}
