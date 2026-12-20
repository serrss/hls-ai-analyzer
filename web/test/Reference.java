import ai.hlsanalyzer.analysis.AnalysisOptions.Profile;
import ai.hlsanalyzer.analysis.TextAnalysis;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.drm.DrmInspector;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.validate.Fixer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * For parity.test.mjs: runs the checks in Java. Reads one {@code {playlists, profile, now}} per line and writes one
 * {@code {report, fixes}} per line. For {@code {drm: {text, file}}}, with the file in Base64, it writes what the inspector says. Usage: {@code java -cp target/hls-analyzer.jar web/test/Reference.java <in> <out> <version>}.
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
        List<Document> docs = new ArrayList<>();
        for (JsonNode p : c.get("playlists")) {
          String url = p.get("url").asText();
          docs.add(new Document(Uris.parse(url), Uris.parse(p.path("finalUrl").asText(url)),
              p.has("text") ? p.get("text").asText() : null, p.path("problem").asText("nothing")));
        }
        List<Map<String, Object>> fixes = new ArrayList<>();
        for (Document d : docs) {
          Fixer.Result fixed = Fixer.fix(d.text(), d.uri());
          if (!fixed.changes().isEmpty()) {
            fixes.add(Map.of("url", d.requested().toString(), "text", fixed.text(), "changes", fixed.changes()));
          }
        }
        out.println(json.writeValueAsString(Map.of("fixes", fixes, "report", TextAnalysis.check(docs.get(0),
            docs.subList(1, docs.size()), Profile.valueOf(c.get("profile").asText().toUpperCase()),
            Instant.ofEpochMilli(c.get("now").asLong()), args[2]))));
      }
    }
  }
}
