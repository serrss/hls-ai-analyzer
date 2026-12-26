import ai.hlsanalyzer.analysis.AnalysisOptions.Profile;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.StreamComparison;
import ai.hlsanalyzer.analysis.TextAnalysis;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.drm.DrmInspector;
import ai.hlsanalyzer.fetch.Recording.Exchange;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.play.Ladder;
import ai.hlsanalyzer.play.Network;
import ai.hlsanalyzer.play.PlayRules;
import ai.hlsanalyzer.play.Playback;
import ai.hlsanalyzer.play.Player;
import ai.hlsanalyzer.play.Simulation;
import ai.hlsanalyzer.players.Players;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.validate.Fixer;
import ai.hlsanalyzer.watch.LiveWatcher;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.PrintWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * For parity.test.mjs: runs the checks in Java. Reads one {@code {playlists, profile, now}} per line and writes one
 * {@code {report, fixes}} per line. For {@code {drm: {text, file}}}, with the file in Base64, it writes what the inspector says, and for
 * {@code {compare: {before, after}, profile, now}} the differences, or why it {@code failed}. For {@code {watch: {url, loads: [{at, text}]}}}
 * of watch.test.mjs it writes what following a live playlist found, and for {@code {simulate: {playlists, sizes, networks}}} of
 * simulate.test.mjs the simulation. For {@code {players: {playlists, names}}} of players.test.mjs it is where the stream plays. Usage: {@code java -cp target/hls-analyzer.jar web/test/Reference.java <in> <out> <version>}.
 */
public class Reference {

  public static void main(String[] args) throws Exception {
    ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(Path.of(args[1])))) {
      for (String line : Files.readAllLines(Path.of(args[0]))) {
        JsonNode c = json.readTree(line);
        if (c.has("drm")) {
          JsonNode file = c.get("drm").get("file");
          out.println(json.writeValueAsString(DrmInspector.inspect(c.get("drm").get("text").asText(), file.isNull() ? null : file.binaryValue())));
          continue;
        }
        if (c.has("watch")) {
          out.println(json.writeValueAsString(watch(c.get("watch"))));
          continue;
        }
        if (c.has("compare")) {
          List<Document> before = documents(c.get("compare").get("before"));
          List<Document> after = documents(c.get("compare").get("after"));
          Object result;
          try {
            result = StreamComparison.compare(before, check(before, c, args[2]).findings(), after, check(after, c, args[2]).findings());
          } catch (RuntimeException e) {
            result = Map.of("failed", e.toString());
          }
          out.println(json.writeValueAsString(result));
          continue;
        }
        if (c.has("simulate")) {
          out.println(json.writeValueAsString(simulate(c.get("simulate"))));
          continue;
        }
        if (c.has("players")) {
          out.println(json.writeValueAsString(players(c.get("players"))));
          continue;
        }
        List<Document> docs = documents(c.get("playlists"));
        List<Map<String, Object>> fixes = new ArrayList<>();
        for (Document d : docs) {
          Fixer.Result fixed = Fixer.fix(d.text(), d.uri());
          if (!fixed.changes().isEmpty()) {
            fixes.add(Map.of("url", d.requested().toString(), "text", fixed.text(), "changes", fixed.changes()));
          }
        }
        out.println(json.writeValueAsString(Map.of("fixes", fixes, "report", check(docs, c, args[2]))));
      }
    }
  }

  /** A load without a text failed. */
  private static LiveWatcher.Result watch(JsonNode stream) {
    URI url = URI.create(stream.get("url").asText());
    List<Exchange> loads = new ArrayList<>();
    for (JsonNode l : stream.get("loads")) {
      byte[] body = l.path("text").asText("").getBytes(StandardCharsets.UTF_8);
      loads.add(new Exchange(url, Instant.ofEpochMilli(l.get("at").asLong()), null,
          new Response(url, url, l.has("text") ? 200 : 503, body, "application/vnd.apple.mpegurl", 0, false), true, null));
    }
    return LiveWatcher.replay(url, loads);
  }

  private static Map<String, Object> simulate(JsonNode c) throws Exception {
    List<Document> docs = documents(c.get("playlists"));
    Ladder ladder = TextAnalysis.ladder(docs, u -> c.get("sizes").has(u.toString()) ? (Long) c.get("sizes").get(u.toString()).asLong() : null);
    List<Object> plays = new ArrayList<>();
    for (JsonNode n : c.get("networks")) {
      try {
        Network network = Network.parse(n.asText());
        if (ladder.qualities().isEmpty()) {
          plays.add(Map.of("failed", true));
          continue;
        }
        Playback p = Player.play(ladder, network);
        plays.add(Map.of("play", p, "stalled", p.stalled(), "findings", PlayRules.check(ladder, network, p, docs.get(0).uri().toString())));
      } catch (IllegalArgumentException e) {
        plays.add(Map.of("failed", e.getMessage()));
      }
    }
    Simulation s = Simulation.of(ladder, List.of(), docs.get(0).uri().toString());
    return Map.of("simulation", s, "notes", s.notes(), "unknown", ladder.unknown().stream().map(u -> u.resolvedUri().toString()).distinct().toList(),
        "plays", plays);
  }

  /** Null when there is nothing to play. */
  private static Object players(JsonNode c) throws Exception {
    try {
      return TextAnalysis.players(documents(c.get("playlists")), List.of(), Players.wanted(c.get("names").asText()), Set.of());
    } catch (IllegalArgumentException e) {
      return Map.of("failed", e.getMessage());
    }
  }

  private static List<Document> documents(JsonNode playlists) throws Exception {
    List<Document> docs = new ArrayList<>();
    for (JsonNode p : playlists) {
      String url = p.get("url").asText();
      docs.add(new Document(Uris.parse(url), Uris.parse(p.path("finalUrl").asText(url)),
          p.has("text") ? p.get("text").asText() : null, p.path("problem").asText("nothing")));
    }
    return docs;
  }

  private static AnalysisReport check(List<Document> docs, JsonNode options, String version) {
    return TextAnalysis.check(docs.get(0), docs.subList(1, docs.size()), Profile.valueOf(options.get("profile").asText().toUpperCase()),
        Instant.ofEpochMilli(options.get("now").asLong()), version);
  }
}
