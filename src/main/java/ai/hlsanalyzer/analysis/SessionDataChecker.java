package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.NotRecordedException;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Loads the files of EXT-X-SESSION-DATA. Two of them decide what viewers see in the menu for audio and subtitles: the
 * translated names (RFC 8216bis, Appendix E) and the choices (Appendix G).
 */
final class SessionDataChecker {

  static final String NAMES = "_hls.localized-rendition-names";
  static final String SETTINGS = "_hls.media-presentation-settings";
  private static final String TAG = "RFC 8216bis, EXT-X-SESSION-DATA";
  private static final String APPENDIX_E = "RFC 8216bis, Appendix E";
  private static final String APPENDIX_G = "RFC 8216bis, Appendix G";
  /** Files to load. */
  static final int MAX_FILES = 10;
  private static final long MAX_BYTES = 1024 * 1024;
  /** What one message lists. */
  private static final int MAX_NAMED = 5;
  private static final int MAX_PROBLEMS = 10;
  private static final Set<String> TYPES = Set.of("AUDIO", "VIDEO", "SUBTITLES", "CLOSED-CAPTIONS");
  private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private final Fetcher fetcher;
  private final Consumer<String> progress;
  private final Playlist master;
  private final List<Finding> findings = new ArrayList<>();

  SessionDataChecker(Fetcher fetcher, Consumer<String> progress, Playlist master) {
    this.fetcher = fetcher;
    this.progress = progress;
    this.master = master;
  }

  List<Finding> check() {
    Map<URI, Tag> files = new LinkedHashMap<>();
    for (Tag t : master.tags("EXT-X-SESSION-DATA")) {
      AttributeList a = t.attributes();
      URI uri = a.getOrNull("URI") == null || a.has("VALUE") ? null : Uris.resolve(master.uri(), a.getOrNull("URI"));
      if (uri != null && uri.isAbsolute() && !"RAW".equals(a.getOrNull("FORMAT"))) {
        files.putIfAbsent(uri, t);
      }
    }
    files.entrySet().stream().limit(MAX_FILES).forEach(e -> load(e.getKey(), e.getValue()));
    return findings;
  }

  private void load(URI uri, Tag tag) {
    String playlist = master.uri() == null ? "(input)" : master.uri().toString();
    String id = String.valueOf(tag.attributes().getOrNull("DATA-ID"));
    progress.accept("session data " + uri);
    String problem;
    try {
      Response r = fetcher.get(uri, null, MAX_BYTES);
      if (r.ok()) {
        if (!r.truncated()) {
          read(r, id);
        }
        return;
      }
      problem = "HTTP " + r.status();
    } catch (NotRecordedException e) {
      return;
    } catch (FetchException e) {
      problem = e.getMessage();
    }
    findings.add(new Finding(Severity.WARNING, "SESSION_DATA_UNREACHABLE", "Could not fetch the session data \"" + shorten(id) + "\", " + uri + ": " + problem
        + "." + (id.equals(NAMES) ? " Viewers see the names of audio and subtitles without translation." : id.equals(SETTINGS)
        ? " Viewers don't get the choices that it describes." : ""), playlist, tag.line(), TAG));
  }

  private void read(Response r, String id) {
    String source = r.finalUri().toString();
    JsonNode root;
    try {
      root = JSON.readTree(r.body());
    } catch (IOException e) {
      root = null; // the text of the answer stays out of the report: it may come from some other service
    }
    if (root == null || root.isMissingNode()) {
      findings.add(new Finding(Severity.ERROR, "SESSION_DATA_NOT_JSON", "The session data \"" + shorten(id) + "\" isn't JSON. For any other format, the tag "
          + "needs FORMAT=RAW.", source, null, TAG));
    } else if (id.equals(NAMES)) {
      names(root, source);
    } else if (id.equals(SETTINGS)) {
      settings(root, source);
    }
  }

  // ---------------------------------------------------------------- names

  private void names(JsonNode root, String source) {
    if (!root.isObject()) {
      add(Severity.ERROR, "RENDITION_NAMES_INVALID", "The translated names must be a JSON object, with the NAME of each rendition as a key.", source, APPENDIX_E);
      return;
    }
    Set<String> used = new LinkedHashSet<>();
    master.renditions().stream().map(Rendition::name).filter(n -> n != null).forEach(used::add);
    List<String> wrong = new ArrayList<>();
    List<String> unknown = new ArrayList<>();
    Iterator<Map.Entry<String, JsonNode>> all = root.fields();
    while (all.hasNext()) {
      Map.Entry<String, JsonNode> e = all.next();
      if (!texts(e.getValue())) {
        wrong.add(e.getKey());
      } else if (!used.contains(e.getKey())) {
        unknown.add(e.getKey());
      }
    }
    if (!wrong.isEmpty()) {
      add(Severity.ERROR, "RENDITION_NAMES_INVALID", "The translations of " + quoted(wrong) + " aren't an object with a language and a name in each "
          + "entry, such as {\"de\": \"Kommentar\"}.", source, APPENDIX_E);
    }
    if (!unknown.isEmpty()) {
      add(Severity.WARNING, "RENDITION_NAMES_UNUSED", "There are translations for " + quoted(unknown) + ", but no EXT-X-MEDIA has "
          + (unknown.size() == 1 ? "this NAME" : "these NAMEs") + ", so nobody sees them. Names must match exactly.", source, APPENDIX_E);
    }
  }

  /** An object with nothing but texts. */
  private static boolean texts(JsonNode n) {
    if (n == null || !n.isObject() || n.isEmpty()) {
      return false;
    }
    for (JsonNode v : n) {
      if (!v.isTextual()) {
        return false;
      }
    }
    return true;
  }

  // ---------------------------------------------------------------- choices

  private void settings(JsonNode root, String source) {
    List<String> problems = new ArrayList<>();
    List<String> unused = new ArrayList<>();
    Map<String, Set<String>> languages = new LinkedHashMap<>();
    if (!root.isArray()) {
      problems.add("the file must be a JSON array");
    } else {
      int n = 0;
      for (JsonNode type : root) {
        n++;
        String name = type.path("TYPE").asText("");
        if (!TYPES.contains(name)) {
          problems.add("entry " + n + " needs a \"TYPE\": AUDIO, VIDEO, SUBTITLES or CLOSED-CAPTIONS");
          continue;
        }
        JsonNode selectors = type.get("MEDIA-PRESENTATION-SETTINGS");
        if (selectors == null || !selectors.isArray()) {
          problems.add("the entry for " + name + " has no \"MEDIA-PRESENTATION-SETTINGS\" array");
          continue;
        }
        Set<String> offered = new LinkedHashSet<>();
        master.renditions().stream().filter(r -> name.equals(r.type())).forEach(r -> Arrays.stream(r.attributes().get("CHARACTERISTICS")
            .orElse("").split(",")).map(String::strip).forEach(offered::add));
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode s : selectors) {
          selector(s, name, seen, offered, problems, unused, languages);
        }
      }
    }
    if (!problems.isEmpty()) {
      add(Severity.ERROR, "MEDIA_SELECTION_INVALID", "Players can't offer all choices for audio and subtitles: " + String.join("; ", problems.subList(0,
          Math.min(MAX_PROBLEMS, problems.size()))) + (problems.size() > MAX_PROBLEMS ? "; and " + (problems.size() - MAX_PROBLEMS) + " more problems" : "") + ".",
          source, APPENDIX_G);
    }
    if (!unused.isEmpty()) {
      add(Severity.WARNING, "MEDIA_SELECTION_UNUSED", "Viewers can choose " + quoted(unused) + ", but no rendition of that type has "
          + (unused.size() == 1 ? "this characteristic" : "these characteristics") + " in CHARACTERISTICS, so the choice changes nothing.", source, APPENDIX_G);
    }
    Set<String> every = new LinkedHashSet<>();
    languages.values().forEach(every::addAll);
    List<String> partly = languages.entrySet().stream().filter(e -> !e.getValue().containsAll(every)).map(Map.Entry::getKey).toList();
    if (!partly.isEmpty()) {
      add(Severity.WARNING, "MEDIA_SELECTION_NOT_TRANSLATED", quoted(partly) + (partly.size() == 1 ? " has" : " have") + " no name in some of the languages that "
          + "others have (" + String.join(", ", every.stream().limit(20).toList()) + "), so viewers see a menu in several languages.", source, APPENDIX_G);
    }
  }

  private static void selector(JsonNode s, String type, Set<String> seen, Set<String> offered, List<String> problems, List<String> unused,
                               Map<String, Set<String>> languages) {
    String name = s.path("SELECTOR").asText("");
    if (name.isEmpty()) {
      problems.add("a choice for " + type + " has no \"SELECTOR\"");
      return;
    }
    if (!seen.add(name)) {
      problems.add("there are two choices with the name \"" + shorten(name) + "\" for " + type);
    }
    displayed(s, name, problems, languages);
    JsonNode settings = s.get("SETTINGS");
    if (settings == null || !settings.isArray()) {
      problems.add("\"" + shorten(name) + "\" has no \"SETTINGS\" array");
      return;
    }
    for (JsonNode x : settings) {
      String characteristic = x.path("CHARACTERISTIC").asText("");
      if (characteristic.isEmpty()) {
        problems.add("a setting of \"" + shorten(name) + "\" has no \"CHARACTERISTIC\"");
        continue;
      }
      displayed(x, characteristic, problems, languages);
      if (!offered.contains(characteristic)) {
        unused.add(characteristic);
      }
    }
  }

  private static void displayed(JsonNode n, String name, List<String> problems, Map<String, Set<String>> languages) {
    JsonNode names = n.get("DISPLAY-NAMES");
    if (!texts(names)) {
      problems.add("\"" + shorten(name) + "\" has no \"DISPLAY-NAMES\" with a language and a name in each entry");
      return;
    }
    Set<String> of = languages.computeIfAbsent(name, k -> new LinkedHashSet<>());
    names.fieldNames().forEachRemaining(of::add);
  }

  // ---------------------------------------------------------------- texts

  private static String quoted(List<String> names) {
    String some = String.join(", ", names.stream().limit(MAX_NAMED).map(n -> "\"" + shorten(n) + "\"").toList());
    return names.size() > MAX_NAMED ? some + " and " + (names.size() - MAX_NAMED) + " more" : some;
  }

  private static String shorten(String s) {
    return s.length() <= 80 ? s : s.substring(0, 77) + "...";
  }

  private void add(Severity severity, String code, String message, String source, String reference) {
    findings.add(new Finding(severity, code, message, source, null, reference));
  }
}
