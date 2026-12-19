package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.NotRecordedException;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import ai.hlsanalyzer.validate.SteeringRules;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.Base64;

/**
 * Loads the steering manifest of a master playlist, which tells players which CDN to use, and checks it against
 * the playlist. CDNs that exist only in the manifest (pathway clones) are tried with one playlist each.
 */
final class SteeringChecker {

  /** Clones to try. */
  static final int MAX_CLONES = 5;
  private static final long MAX_BYTES = 1024 * 1024;
  private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private final Fetcher fetcher;
  private final Consumer<String> progress;
  private final Playlist master;
  private final Map<String, List<Variant>> pathways;
  /** The first variant of each pathway, also of the cloned ones. */
  private final Map<String, First> firsts = new HashMap<>();
  private final List<Finding> findings = new ArrayList<>();
  /** Where the manifest came from: what the findings about it point to. */
  private String source;

  SteeringChecker(Fetcher fetcher, Consumer<String> progress, Playlist master) {
    this.fetcher = fetcher;
    this.progress = progress;
    this.master = master;
    this.pathways = SteeringRules.pathways(master);
    pathways.forEach((id, variants) -> variants.stream().filter(v -> v.resolvedUri() != null).findFirst()
        .ifPresent(v -> firsts.put(id, new First(v.resolvedUri(), v.attributes().getOrNull("STABLE-VARIANT-ID")))));
  }

  List<Finding> check() {
    Tag tag = master.tags(SteeringRules.TAG).stream().findFirst().orElse(null);
    String raw = tag == null ? null : tag.attributes().getOrNull("SERVER-URI");
    URI uri = raw == null || raw.isBlank() ? null : Uris.resolve(master.uri(), raw);
    if (uri == null || !uri.isAbsolute()) {
      return findings; // reported by SteeringRules
    }
    byte[] body = load(uri, tag.line());
    if (body != null) {
      checkManifest(body);
    }
    return findings;
  }

  private byte[] load(URI uri, int line) {
    String playlist = master.uri() == null ? "(input)" : master.uri().toString();
    if ("data".equalsIgnoreCase(uri.getScheme())) {
      source = playlist;
      byte[] body = data(uri.getRawSchemeSpecificPart());
      if (body == null) {
        invalid("SERVER-URI is a data URI that can't be decoded.");
      }
      return body;
    }
    progress.accept("steering manifest " + uri);
    String problem;
    try {
      Response r = fetcher.get(uri, null, MAX_BYTES);
      if (r.ok()) {
        source = r.finalUri().toString();
        return r.body();
      }
      problem = "HTTP " + r.status();
    } catch (NotRecordedException e) {
      return null;
    } catch (FetchException e) {
      problem = e.getMessage();
    }
    findings.add(new Finding(Severity.WARNING, "STEERING_SERVER_UNREACHABLE", "Could not fetch the steering manifest, " + uri
        + ": " + problem + ". Players stay on the pathway they start with, even when it fails.", playlist, line,
        SteeringRules.REFERENCE));
    return null;
  }

  /** The content of a data URI without its scheme, or null. */
  private static byte[] data(String rest) {
    int comma = rest.indexOf(',');
    if (comma < 0) {
      return null;
    }
    try {
      String text = URLDecoder.decode(rest.substring(comma + 1).replace("+", "%2B"), StandardCharsets.UTF_8);
      return rest.substring(0, comma).toLowerCase(Locale.ROOT).endsWith(";base64") ? Base64.getDecoder().decode(text)
          : text.getBytes(StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private void checkManifest(byte[] body) {
    JsonNode root;
    try {
      root = JSON.readTree(body);
    } catch (IOException e) {
      root = null; // the text of the answer stays out of the report: it may come from some other service
    }
    if (root == null || !root.isObject()) {
      invalid("The steering manifest is not a JSON object.");
      return;
    }
    JsonNode version = root.get("VERSION");
    if (version == null || !version.isIntegralNumber() || !version.canConvertToLong() || version.asLong() != 1) {
      invalid(version == null ? "The steering manifest has no \"VERSION\". Players reject it."
          : "\"VERSION\" in the steering manifest must be the number 1. Players reject versions they don't know.");
    }
    JsonNode ttl = root.get("TTL");
    if (ttl != null && !(ttl.isNumber() && ttl.asDouble() > 0)) {
      invalid("\"TTL\" in the steering manifest must be a positive number of seconds.");
    }
    JsonNode reload = root.get("RELOAD-URI");
    if (reload != null && !(reload.isTextual() && Uris.resolve(master.uri(), reload.asText()) != null)) {
      invalid("\"RELOAD-URI\" in the steering manifest is not a valid URI.");
    }
    Set<String> known = new HashSet<>(pathways.keySet());
    JsonNode clones = root.get("PATHWAY-CLONES");
    if (clones != null && !clones.isArray()) {
      invalid("\"PATHWAY-CLONES\" in the steering manifest must be an array.");
    } else if (clones != null) {
      int tried = 0;
      for (JsonNode clone : clones) {
        if (tried++ == MAX_CLONES) {
          break;
        }
        checkClone(clone, known);
      }
      clones.forEach(c -> known.add(c.path("ID").asText("")));
    }
    checkPriority(root.get("PATHWAY-PRIORITY"), known);
  }

  private void checkPriority(JsonNode priority, Set<String> known) {
    if (priority == null || !priority.isArray() || priority.isEmpty()) {
      invalid(priority == null ? "The steering manifest has no \"PATHWAY-PRIORITY\". Names in JSON are case-sensitive."
          : "\"PATHWAY-PRIORITY\" in the steering manifest must be an array with at least one pathway.");
      return;
    }
    Set<String> seen = new HashSet<>();
    List<String> unknown = new ArrayList<>();
    for (JsonNode id : priority) {
      if (!id.isTextual() || !SteeringRules.isPathwayId(id.asText())) {
        invalid("\"PATHWAY-PRIORITY\" has an entry that isn't a pathway ID (letters, digits, '.', '-' and '_').");
        return;
      }
      if (!seen.add(id.asText())) {
        invalid("\"PATHWAY-PRIORITY\" lists \"" + SteeringRules.shorten(id.asText()) + "\" more than once.");
        return;
      }
      if (!known.contains(id.asText())) {
        unknown.add(id.asText());
      }
    }
    if (unknown.size() == seen.size()) {
      add(Severity.ERROR, "STEERING_PRIORITY_UNKNOWN", "None of the pathways in \"PATHWAY-PRIORITY\" ("
          + SteeringRules.quoted(unknown) + ") is in the master playlist, which has " + SteeringRules.quoted(pathways.keySet())
          + ". Steering has no effect.");
    } else if (!unknown.isEmpty()) {
      add(Severity.WARNING, "STEERING_PRIORITY_UNKNOWN", "\"PATHWAY-PRIORITY\" names " + SteeringRules.quoted(unknown)
          + ", but the master playlist has only " + SteeringRules.quoted(pathways.keySet()) + ". Players skip the others.");
    }
  }

  private void checkClone(JsonNode clone, Set<String> known) {
    String id = clone.path("ID").isTextual() ? clone.path("ID").asText() : null;
    String base = clone.path("BASE-ID").isTextual() ? clone.path("BASE-ID").asText() : null;
    JsonNode replace = clone.get("URI-REPLACEMENT");
    String name = "The pathway clone " + (id == null ? "" : "\"" + SteeringRules.shorten(id) + "\" ");
    if (!SteeringRules.isPathwayId(id) || base == null || replace == null || !replace.isObject()) {
      invalid(name + "needs \"ID\", \"BASE-ID\" and \"URI-REPLACEMENT\".");
      return;
    }
    if (!known.contains(base)) {
      invalid(name + "copies \"" + SteeringRules.shorten(base) + "\", which is neither in the master playlist nor defined "
          + "before it.");
      return;
    }
    if (known.contains(id)) {
      invalid(name + "has the ID of a pathway that already exists, so players ignore it.");
      return;
    }
    known.add(id);
    First first = firsts.get(base);
    if (first == null) {
      return;
    }
    if (own(first, replace) == null && !String.valueOf(first.uri().getScheme()).toLowerCase(Locale.ROOT).startsWith("http")) {
      return; // a local copy of the playlist doesn't say where the variants are
    }
    URI uri = replaced(first, replace);
    if (uri == null) {
      invalid(name + "has a \"HOST\" or \"PARAMS\" that doesn't give a valid URI.");
      return;
    }
    firsts.put(id, new First(uri, first.stableId()));
    tryClone(uri, name);
  }

  private record First(URI uri, String stableId) {}

  private static JsonNode own(First v, JsonNode replace) {
    JsonNode own = v.stableId() == null ? null : replace.path("PER-VARIANT-URIS").get(v.stableId());
    return own != null && own.isTextual() ? own : null;
  }

  /** RFC 8216bis §7.3. Returns null when the result isn't a URI. */
  private static URI replaced(First v, JsonNode replace) {
    JsonNode own = own(v, replace);
    JsonNode params = replace.get("PARAMS");
    if (params != null && !params.isObject()) {
      return null;
    }
    if (own != null) { // as it is: it supersedes the other changes
      URI uri = Uris.resolve(null, own.asText());
      return uri == null || !uri.isAbsolute() ? null : uri;
    }
    URI from = v.uri();
    JsonNode host = replace.get("HOST");
    if (host != null) {
      if (!host.isTextual() || !host.asText().matches("([A-Za-z0-9._-]+|\\[[0-9A-Fa-f:.]+\\])(:[0-9]{1,5})?")) {
        return null;
      }
      String port = from.getPort() < 0 || host.asText().matches(".*:[0-9]+") ? "" : ":" + from.getPort();
      from = Uris.resolve(null, from.getScheme() + "://" + host.asText() + port + (from.getRawPath() == null ? ""
          : from.getRawPath()) + (from.getRawQuery() == null ? "" : "?" + from.getRawQuery()));
    }
    if (from == null) {
      return null;
    }
    Map<String, String> added = new TreeMap<>(Comparator.comparing((String n) -> n.getBytes(StandardCharsets.UTF_8),
        Arrays::compareUnsigned));
    if (params != null) {
      params.fields().forEachRemaining(p -> added.put(p.getKey(), p.getValue().asText()));
    }
    List<String> query = new ArrayList<>();
    Set<String> replaced = new HashSet<>();
    for (String p : from.getRawQuery() == null ? new String[0] : from.getRawQuery().split("&")) {
      String name = decode(p.split("=", 2)[0]);
      if (!added.containsKey(name)) {
        query.add(p);
      } else if (replaced.add(name)) {
        query.add(encode(name) + "=" + encode(added.get(name)));
      }
    }
    added.forEach((name, value) -> {
      if (!replaced.contains(name)) {
        query.add(encode(name) + "=" + encode(value));
      }
    });
    String text = from.toString();
    int end = text.indexOf('?') >= 0 ? text.indexOf('?') : text.indexOf('#') >= 0 ? text.indexOf('#') : text.length();
    return Uris.resolve(null, text.substring(0, end) + (query.isEmpty() ? "" : "?" + String.join("&", query)));
  }

  private static String decode(String s) {
    try {
      return URLDecoder.decode(s, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return s;
    }
  }

  private static String encode(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private void tryClone(URI uri, String name) {
    progress.accept("pathway clone " + uri);
    String problem;
    try {
      Response r = fetcher.get(uri);
      problem = !r.ok() ? "HTTP " + r.status()
          : PlaylistParser.parse(r.text(), r.finalUri()).startsWithExtM3u() ? null : "not an HLS playlist";
    } catch (NotRecordedException e) {
      return;
    } catch (FetchException e) {
      problem = e.getMessage();
    }
    if (problem != null) {
      add(Severity.ERROR, "STEERING_CLONE_UNREACHABLE", name + "doesn't work. Its first variant would be " + uri + ": "
          + problem + ".");
    }
  }

  private void invalid(String message) {
    add(Severity.ERROR, "STEERING_MANIFEST_INVALID", message);
  }

  private void add(Severity severity, String code, String message) {
    findings.add(new Finding(severity, code, message, source, null, SteeringRules.REFERENCE));
  }
}
