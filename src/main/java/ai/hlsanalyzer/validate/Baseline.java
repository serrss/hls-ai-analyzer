package ai.hlsanalyzer.validate;

import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The findings of an earlier JSON report ({@code --baseline}). A finding is known when the same check
 * already reported the same playlist or segment; lines and numbers in the message may have changed.
 * When a check reports a file more often than before, the extra findings are new. A finding that was
 * merged from several places is compared place by place.
 */
public final class Baseline {

  private static final Pattern USER_INFO = Pattern.compile("^([A-Za-z][A-Za-z0-9+.-]*://)[^/?#]*@");

  /** One check that reported one file, with the message for telling several of them apart. */
  private record Entry(String code, String place, String message) {
    Entry anyMessage() {
      return new Entry(code, place, "");
    }
  }

  private final List<Entry> known;

  private Baseline(List<Entry> known) {
    this.known = known;
  }

  /** @throws IOException when the file can't be read or isn't a JSON report of this tool */
  public static Baseline read(Path file) throws IOException {
    JsonNode root = new ObjectMapper().readTree(Files.readAllBytes(file));
    if (root != null && root.path("streams").isArray()) {
      throw new IOException("it is the report of a list, so it goes with --streams");
    }
    return of(root);
  }

  private static Baseline of(JsonNode root) throws IOException {
    JsonNode findings = root == null ? null : root.get("findings");
    if (findings == null || !findings.isArray()) {
      throw new IOException("not a JSON report of hls-analyzer");
    }
    String input = root.path("url").asText("");
    List<Entry> known = new ArrayList<>();
    for (JsonNode f : findings) {
      List<String> alsoIn = new ArrayList<>();
      f.path("alsoIn").forEach(s -> alsoIn.add(s.asText()));
      Finding finding = new Finding(null, f.path("code").asText(), f.path("message").asText(),
          f.path("source").asText(null), null, null, alsoIn);
      places(finding).forEach(p -> known.add(entry(finding, p, input)));
    }
    return new Baseline(known);
  }

  /** The findings of an earlier run with {@code --streams}, for each stream of the list. */
  public static final class Streams {

    /** With the query, because it may say which channel it is, but without credentials. So there can be several. */
    private final Map<String, List<Baseline>> byUrl = new HashMap<>();
    private final Map<String, Baseline> byName = new HashMap<>();

    /** @throws IOException when the file can't be read or isn't a JSON report of a list */
    public static Streams read(Path file) throws IOException {
      JsonNode root = new ObjectMapper().readTree(Files.readAllBytes(file));
      JsonNode streams = root == null ? null : root.get("streams");
      if (streams == null || !streams.isArray()) {
        throw new IOException("not a JSON report of hls-analyzer with --streams");
      }
      Streams out = new Streams();
      for (JsonNode s : streams) {
        if (s.has("report")) {
          Baseline known = Baseline.of(s.get("report"));
          out.byUrl.computeIfAbsent(address(s.path("url").asText("")), k -> new ArrayList<>()).add(known);
          out.byName.put(s.path("name").asText(""), known);
        }
      }
      return out;
    }

    /** By its address, or by its name when the address has changed. Null when the stream is new in the list. */
    public Baseline of(String url, String name) {
      List<Baseline> known = byUrl.getOrDefault(address(url), List.of());
      return known.size() == 1 ? known.get(0) : byName.get(name);
    }

    private static String address(String url) {
      return Secrets.redact(USER_INFO.matcher(url).replaceFirst("$1"));
    }
  }

  /** Same as the two-argument version when no local files are involved. */
  public List<Finding> newOnes(List<Finding> findings) {
    return newOnes(findings, "");
  }

  /**
   * The findings that aren't in the baseline, in the same order.
   *
   * @param input what was analyzed; local files are compared by their path relative to it, so that a
   *              baseline also works in another checkout
   */
  public List<Finding> newOnes(List<Finding> findings, String input) {
    Map<Entry, Integer> left = new HashMap<>();
    for (Entry k : known) {
      left.merge(k, 1, Integer::sum);
      left.merge(k.anyMessage(), 1, Integer::sum);
    }
    List<List<String>> unknown = new ArrayList<>();
    findings.forEach(f -> unknown.add(new ArrayList<>(places(f))));
    // First the findings that are the same word for word, so the new one is the one that stays.
    for (boolean exact : new boolean[] {true, false}) {
      for (int i = 0; i < unknown.size(); i++) {
        Finding f = findings.get(i);
        unknown.get(i).removeIf(p -> {
          Entry e = entry(f, p, input);
          return (!exact || take(left, e)) && take(left, e.anyMessage());
        });
      }
    }
    List<Finding> out = new ArrayList<>();
    for (int i = 0; i < unknown.size(); i++) {
      Finding f = findings.get(i);
      List<String> places = unknown.get(i);
      if (places.size() == places(f).size()) {
        out.add(f);
      } else if (!places.isEmpty()) {
        out.add(f.mergedFor(places));
      }
    }
    return out;
  }

  private static boolean take(Map<Entry, Integer> left, Entry e) {
    int n = left.getOrDefault(e, 0);
    left.put(e, Math.max(0, n - 1));
    return n > 0;
  }

  private static List<String> places(Finding f) {
    List<String> out = new ArrayList<>();
    out.add(f.source() == null ? "" : f.source());
    out.addAll(f.alsoIn());
    return out;
  }

  private static Entry entry(Finding f, String source, String input) {
    return new Entry(f.code(), place(source, input), Secrets.redact(f.ownMessage()));
  }

  /** The source without its query and credentials, because tokens change from run to run. */
  private static String place(String source, String input) {
    String s = USER_INFO.matcher(withoutQuery(source)).replaceFirst("$1");
    if (s.startsWith("file:") && input.startsWith("file:")) {
      try {
        s = Path.of(URI.create(withoutQuery(input))).resolveSibling(".").normalize()
            .relativize(Path.of(URI.create(s)).normalize()).toString();
      } catch (IllegalArgumentException | FileSystemNotFoundException e) {
        // compare the whole URI
      }
    }
    return Secrets.redact(s);
  }

  private static String withoutQuery(String s) {
    int end = s.length();
    for (char c : new char[] {'?', '#'}) {
      int i = s.indexOf(c);
      end = i >= 0 ? Math.min(end, i) : end;
    }
    return s.substring(0, end);
  }
}
