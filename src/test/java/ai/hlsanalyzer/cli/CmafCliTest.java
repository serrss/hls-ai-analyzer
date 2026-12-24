package ai.hlsanalyzer.cli;

import static ai.hlsanalyzer.testutil.Fmp4.fragment;
import static ai.hlsanalyzer.testutil.Fmp4.pictures;
import static ai.hlsanalyzer.testutil.Fmp4.traf;
import static ai.hlsanalyzer.testutil.Fmp4.video;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Fmp4;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code --profile cmaf}, and what the reports say about the containers of the segments. */
@Timeout(60)
class CmafCliTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String NOTE = "Fragmented MP4 was also checked against CMAF, ISO/IEC 23000-19 (--profile cmaf).";
  private static final String NOTHING = "--profile cmaf: CMAF is about what is in the segments, and none were checked.";

  @TempDir
  Path work;

  private record Run(int code, String out, String err) {}

  @BeforeEach
  void makeStreams() throws IOException {
    stream("plain", Fmp4.init(video(1)));
    stream("cmaf", Fmp4.cmaf("cmfc", video(1)));
  }

  private void stream(String name, byte[] init) throws IOException {
    Files.write(work.resolve(name + ".mp4"), init);
    Files.write(work.resolve(name + ".m4s"), fragment(traf(1, 0L, pictures())));
    Files.writeString(work.resolve(name + ".m3u8"), "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-MAP:URI=\"" + name
        + ".mp4\"\n#EXTINF:0.1,\n" + name + ".m4s\n#EXT-X-ENDLIST\n");
  }

  private Run run(String... args) {
    Main main = new Main();
    main.env = Map.of();
    main.workingDir = work;
    picocli.CommandLine cl = Main.commandLine(main);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out, true));
    cl.setErr(new PrintWriter(err, true));
    List<String> all = new ArrayList<>(List.of("--no-ai", "-q", "--ffprobe", "/nonexistent"));
    all.addAll(List.of(args));
    int code = cl.execute(all.toArray(String[]::new));
    return new Run(code, out.toString(), err.toString());
  }

  private static List<String> codes(JsonNode report) {
    return StreamSupport.stream(report.get("findings").spliterator(), false).map(f -> f.get("code").asText()).toList();
  }

  private static JsonNode container(JsonNode report) {
    return report.findValue("segments").get(0).get("container");
  }

  @Test
  void theProfile() throws IOException {
    JsonNode plain = JSON.readTree(run("--format", "json", "plain.m3u8").out());
    assertEquals(List.of(), codes(plain));
    JsonNode asked = JSON.readTree(run("--format", "json", "--profile", "cmaf", "plain.m3u8").out());
    assertEquals(List.of("CMAF_BRAND_MISSING"), codes(asked));
    assertTrue(asked.get("notes").toString().contains(NOTE), asked.get("notes").toString());
    assertFalse(plain.get("notes").toString().contains("CMAF"), plain.get("notes").toString());
    assertEquals(List.of(), codes(JSON.readTree(run("--format", "json", "--profile", "cmaf", "cmaf.m3u8").out())));
  }

  @Test
  void theContainerInJson() throws IOException {
    JsonNode c = container(JSON.readTree(run("--format", "json", "cmaf.m3u8").out()));
    assertEquals(JSON.readTree("{\"format\":\"fmp4\",\"brands\":[\"iso6\",\"cmfc\"],\"cmaf\":\"cmfc\",\"fragments\":1}"), c);
    assertEquals(JSON.readTree("{\"format\":\"fmp4\",\"brands\":[\"iso6\"],\"fragments\":1}"), container(JSON.readTree(run("--format", "json", "plain.m3u8").out())));
  }

  @Test
  void theTextReport() {
    Run r = run("cmaf.m3u8");
    assertEquals(0, r.code(), r.out() + r.err());
    assertTrue(r.out().contains("CMAF (cmfc)"), r.out());
    Run plain = run("--profile", "cmaf", "plain.m3u8");
    assertFalse(plain.out().contains("CMAF ("), plain.out());
    assertTrue(plain.out().contains("CMAF_BRAND_MISSING"), plain.out());
    assertTrue(plain.out().replaceAll("\\s+", " ").contains(NOTE), plain.out());
  }

  @Test
  void withoutSegments() {
    Run r = run("--profile", "cmaf", "--segments", "0", "plain.m3u8");
    assertEquals(0, r.code(), r.err());
    assertTrue(r.out().replaceAll("\\s+", " ").contains(NOTHING), r.out());
    assertFalse(r.out().contains("CMAF_"), r.out());
  }

  @Test
  void anUnknownProfile() {
    Run r = run("--profile", "dash", "plain.m3u8");
    assertEquals(Main.EXIT_USAGE, r.code());
    assertTrue(r.err().contains("--profile"), r.err());
  }
}
