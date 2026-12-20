package ai.hlsanalyzer.fetch;

import ai.hlsanalyzer.playlist.Uris;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What a browser or proxy recorded while a player played a stream: a HAR (HTTP Archive 1.2) file. As a
 * {@link Fetcher} it answers with what was recorded and never uses the network.
 */
public final class Recording implements Fetcher {

  /**
   * One request of the player and its answer.
   *
   * @param at         when the request started
   * @param range      the Range header of the request, or null
   * @param response   the answer. Its {@code elapsedMs} covers waiting for and receiving it
   * @param hasContent false when the recording doesn't contain the body
   * @param error      why there was no answer, such as {@code net::ERR_FAILED}, or null
   */
  public record Exchange(URI uri, Instant at, String range, Response response, boolean hasContent, String error) {

    public boolean isPlaylist() {
      return hasContent && !failed() && response.ok() && startsWithExtM3u(response.body());
    }

    /** A playlist without the segments that the player already had (EXT-X-SKIP). */
    public boolean isDelta() {
      return isPlaylist() && response.text().contains("\n#EXT-X-SKIP");
    }

    /** When the player had the answer. */
    public Instant answered() {
      return at.plusMillis(response.elapsedMs());
    }

    private Exchange at(Instant time) {
      return new Exchange(uri, time, range, response, hasContent, error);
    }

    /** An error status, or no answer at all. */
    public boolean failed() {
      return error != null || response.status() >= 400;
    }
  }

  /** Content that is kept in memory. A longer recording is still checked, without the media of its end. */
  static final long MAX_CONTENT = 256L * 1024 * 1024;
  /** The same for the web page around the player, which is often most of the recording. */
  private static final long MAX_PAGE_CONTENT = 32L * 1024 * 1024;
  /** Firefox cuts text after this many bytes unless told otherwise. */
  private static final int CUT_TEXT = 1024 * 1024;
  /** One encoded segment of 64 MB fits. */
  private static final int MAX_STRING = 100_000_000;
  private static final int MAX_REDIRECTS = 10;
  /** A day. Nothing takes longer, except in a damaged file. */
  private static final double MAX_ELAPSED = 86_400_000;

  private final List<Exchange> exchanges;
  private final Map<String, List<Exchange>> byUri;
  private final Map<String, List<Exchange>> followed = new ConcurrentHashMap<>();
  private final Map<String, Response> preferred = new ConcurrentHashMap<>();
  private final String unsupported;

  private Recording(List<Exchange> all, String unsupported) {
    this.unsupported = unsupported;
    exchanges = notModified(dated(all).stream().sorted(Comparator.comparing(Exchange::at)).toList());
    byUri = exchanges.stream().collect(Collectors.groupingBy(e -> key(e.uri()), LinkedHashMap::new, Collectors.toList()));
  }

  /** Gives requests without a date the one of the request before, so that the order stays the one in the file. */
  private static List<Exchange> dated(List<Exchange> all) {
    Instant last = all.stream().map(Exchange::at).filter(t -> !t.equals(Instant.EPOCH)).findFirst().orElse(Instant.EPOCH);
    List<Exchange> out = new ArrayList<>();
    for (Exchange e : all) {
      last = e.at().equals(Instant.EPOCH) ? last : e.at();
      out.add(e.at(last));
    }
    return out;
  }

  /** "304 Not Modified" means that the player used its copy again. Some browsers record that copy, others don't. */
  private static List<Exchange> notModified(List<Exchange> all) {
    Map<String, Exchange> copies = new HashMap<>();
    List<Exchange> out = new ArrayList<>();
    for (Exchange e : all) {
      Exchange used = e;
      if (e.response().status() == 304) {
        Exchange copy = e.hasContent() && e.response().body().length > 0 ? e : copies.get(key(e.uri()));
        if (copy == null) {
          continue;
        }
        Response r = copy.response();
        used = new Exchange(e.uri(), e.at(), e.range(), new Response(e.uri(), r.finalUri(), 200, r.body(), r.contentType(),
            e.response().elapsedMs(), r.truncated(), r.headers(), null), copy.hasContent(), null);
      }
      if (used.response().ok() && !used.failed()) {
        copies.put(key(e.uri()), used);
      }
      out.add(used);
    }
    return List.copyOf(out);
  }

  /** @throws IOException when the file can't be read or isn't a HAR file; the message says why */
  public static Recording read(Path file) throws IOException {
    try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
      return read(in);
    }
  }

  static Recording read(InputStream in) throws IOException {
    JsonFactory factory = JsonFactory.builder()
        .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(MAX_STRING).build()).build();
    List<Exchange> out = new ArrayList<>();
    boolean found = false;
    String unsupported = null;
    long[] budget = {MAX_CONTENT, MAX_PAGE_CONTENT};
    // One entry at a time: with the media in it, a recording can have hundreds of megabytes.
    try (JsonParser p = new ObjectMapper(factory).createParser(in)) {
      if (p.nextToken() == JsonToken.START_OBJECT && enter(p, "log", JsonToken.START_OBJECT)
          && enter(p, "entries", JsonToken.START_ARRAY)) {
        found = true;
        for (JsonToken t = p.nextToken(); t != null && t != JsonToken.END_ARRAY; t = p.nextToken()) {
          if (t != JsonToken.START_OBJECT) {
            p.skipChildren();
            continue;
          }
          JsonNode entry = p.readValueAsTree();
          Exchange e = exchange(entry, budget);
          if (e != null) {
            out.add(e);
          } else if (unsupported == null && address(entry) == null
              && entry.path("response").path("content").path("text").asText("").startsWith("#EXTM3U")) {
            unsupported = entry.path("request").path("url").asText("");
          }
        }
      }
    } catch (StreamConstraintsException e) {
      throw new IOException("one response in it is larger than " + MAX_STRING / 1_000_000 + " MB", e);
    } catch (JsonProcessingException e) { // its message has a part of the file, which may be a secret
      throw new IOException("it is not valid JSON" + (e.getLocation() == null ? "" : " (line " + e.getLocation().getLineNr()
          + ", column " + e.getLocation().getColumnNr() + ")"), e);
    }
    if (!found) {
      throw new IOException("it has no log.entries, so it is not a HAR file");
    }
    return new Recording(out, unsupported);
  }

  /** Where a request went, or null when it can't be part of a stream that this program can check. */
  private static URI address(JsonNode entry) {
    // Browsers send some characters as they are that URIs must not have.
    String url = ILLEGAL.matcher(entry.path("request").path("url").asText("").strip())
        .replaceAll(m -> String.format("%%%02X", (int) m.group().charAt(0)));
    URI uri = Uris.resolve(null, url);
    return uri == null || uri.getHost() == null || !("https".equalsIgnoreCase(uri.getScheme())
        || "http".equalsIgnoreCase(uri.getScheme())) ? null : uri;
  }

  private static final Pattern ILLEGAL = Pattern.compile("[\"<>\\\\^`{|} ]");

  /** Moves to the value of {@code name} in the current object. */
  private static boolean enter(JsonParser p, String name, JsonToken expected) throws IOException {
    while (p.nextToken() == JsonToken.FIELD_NAME) {
      boolean wanted = p.currentName().equals(name);
      JsonToken value = p.nextToken();
      if (wanted) {
        return value == expected;
      }
      p.skipChildren();
    }
    return false;
  }

  /** Returns null for what can't belong to a stream, and for requests that the player gave up. */
  private static Exchange exchange(JsonNode entry, long[] budget) {
    JsonNode request = entry.path("request");
    JsonNode response = entry.path("response");
    int status = response.path("status").asInt();
    URI uri = address(entry);
    // Players give up requests all the time, for example when they switch to another quality. An answer can also break
    // off after its status was recorded.
    String error = response.path("_error").asText("");
    if (uri == null || error.contains("ABORTED") || status < 100 && error.isEmpty()
        || !request.path("method").asText("GET").equalsIgnoreCase("GET")) {
      return null;
    }
    Map<String, List<String>> headers = headers(response);
    String target = response.path("redirectURL").asText("");
    if (!target.isEmpty() && !headers.containsKey("location")) {
      headers.put("location", List.of(target));
    }
    JsonNode content = response.path("content");
    String type = headers.containsKey("content-type") ? headers.get("content-type").get(0)
        : content.path("mimeType").asText(null);
    byte[] body = error.isEmpty() ? body(content) : null;
    if (body != null && !startsWithExtM3u(body)) {
      int kind = isPageContent(type) ? 1 : 0;
      budget[kind] -= body.length;
      body = budget[kind] < 0 ? null : body;
    }
    List<String> range = headers(request).getOrDefault("range", List.of());
    return new Exchange(uri, time(entry.path("startedDateTime").asText("")), range.isEmpty() ? null : range.get(0),
        new Response(uri, finalUri(uri, response), status, body == null ? new byte[0] : body, type, elapsed(entry), false, headers, null),
        body != null, error.isEmpty() ? null : error);
  }

  /**
   * A page can't see redirects, only where they ended. The player on hls-ai-analyzer.com records that address, because
   * the URIs in a playlist are relative to it.
   */
  private static URI finalUri(URI uri, JsonNode response) {
    String address = response.path("_finalURL").asText("");
    URI end = address.isEmpty() ? null : Uris.resolve(null, address);
    return end == null || end.getHost() == null || !end.getScheme().toLowerCase(Locale.ROOT).startsWith("http") ? uri : end;
  }

  private static Map<String, List<String>> headers(JsonNode message) {
    Map<String, List<String>> out = new LinkedHashMap<>();
    for (JsonNode h : message.path("headers")) {
      out.computeIfAbsent(h.path("name").asText("").toLowerCase(Locale.ROOT), k -> new ArrayList<>())
          .add(h.path("value").asText(""));
    }
    return out;
  }

  /** Usually the web page around the player. A server may also send a web page instead of a segment. */
  private static boolean isPageContent(String type) {
    String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
    return t.startsWith("text/html") || t.startsWith("text/css") || t.startsWith("image/") || t.startsWith("font/")
        || t.contains("javascript");
  }

  private static byte[] body(JsonNode content) {
    if (!content.path("text").isTextual()) {
      return content.path("size").asLong(-1) == 0 ? new byte[0] : null;
    }
    String text = content.path("text").textValue();
    boolean encoded = "base64".equalsIgnoreCase(content.path("encoding").asText());
    byte[] body;
    try {
      body = encoded ? Base64.getMimeDecoder().decode(text) : text.getBytes(StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return null;
    }
    long size = content.path("size").asLong(0);
    if (startsWithExtM3u(body)) {
      return body.length >= CUT_TEXT && body.length < size ? null : body;
    }
    // Left out, cut, or media that was damaged by writing it as text. Three bytes are a byte order mark.
    boolean complete = size <= 0 || body.length == size || !encoded && body.length + 3 == size;
    return !complete || !encoded && text.indexOf('\uFFFD') >= 0 ? null : body;
  }

  private static Instant time(String text) {
    try {
      OffsetDateTime t = OffsetDateTime.parse(text);
      return t.getYear() < 1970 || t.getYear() > 9999 ? Instant.EPOCH : t.toInstant();
    } catch (DateTimeException e) {
      return Instant.EPOCH;
    }
  }

  private static long elapsed(JsonNode entry) {
    double wait = entry.path("timings").path("wait").asDouble(-1);
    double receive = entry.path("timings").path("receive").asDouble(-1);
    // Without the time that the request spent in the browser's queue.
    double all = wait >= 0 && receive >= 0 ? wait + receive : entry.path("time").asDouble(0);
    return Math.round(Math.min(Math.max(0, all), MAX_ELAPSED));
  }

  private static boolean startsWithExtM3u(byte[] b) {
    int at = b.length > 2 && b[0] == (byte) 0xEF && b[1] == (byte) 0xBB && b[2] == (byte) 0xBF ? 3 : 0;
    byte[] tag = "#EXTM3U".getBytes(StandardCharsets.US_ASCII);
    return b.length >= at + tag.length && Arrays.equals(b, at, at + tag.length, tag, 0, tag.length);
  }

  /**
   * The same resource has the same key. Parameters that start with {@code _HLS_} belong to the protocol: players
   * add them to the address of the playlist when they reload it (RFC 8216bis §6.2.5). Web pages add {@code _=123} to
   * get around caches. Browsers encode letters that aren't ASCII.
   */
  public static String key(URI uri) {
    String query = uri.getRawQuery() == null ? "" : Arrays.stream(uri.getRawQuery().split("&"))
        .filter(p -> !p.startsWith("_HLS_") && !p.matches("_=\\d*")).collect(Collectors.joining("&"));
    int port = uri.getPort();
    boolean usual = port < 0 || port == ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
    return (uri.getScheme() + "://" + uri.getHost()).toLowerCase(Locale.ROOT) + (usual ? "" : ":" + port)
        + (uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : ascii(uri.getRawPath()))
        + (query.isEmpty() ? "" : "?" + ascii(query));
  }

  private static String ascii(String raw) {
    return raw.chars().allMatch(c -> c < 0x80) ? raw : OTHER.matcher(raw).replaceAll(m -> {
      StringBuilder s = new StringBuilder();
      for (byte b : m.group().getBytes(StandardCharsets.UTF_8)) {
        s.append(String.format("%%%02X", b));
      }
      return s.toString();
    });
  }

  private static final Pattern OTHER = Pattern.compile("[^\\x00-\\x7F]+");

  /** Everything that was recorded, by time. */
  public List<Exchange> exchanges() {
    return exchanges;
  }

  /** Every request for {@code uri}, by time. Redirects are followed. */
  public List<Exchange> exchanges(URI uri) {
    return uri.getHost() == null ? List.of() : followed.computeIfAbsent(key(uri), k -> byUri.getOrDefault(k, List.of()).stream()
        .map(this::follow).toList());
  }

  /** The address of a playlist that was recorded but can't be checked, or null. */
  public String unsupportedPlaylist() {
    return unsupported;
  }

  /** From now on, {@link #get} answers with this load of a playlist. */
  public void prefer(Exchange load) {
    preferred.put(key(load.uri()), load.response());
  }

  private Exchange follow(Exchange first) {
    Exchange e = first;
    for (int i = 0; i < MAX_REDIRECTS && e.response().status() / 100 == 3 && !e.failed(); i++) {
      URI next = Uris.resolve(e.uri(), e.response().header("location") == null ? "" : e.response().header("location"));
      Instant after = e.at();
      Exchange found = next == null || next.getHost() == null ? null : byUri.getOrDefault(key(next), List.of()).stream()
          .filter(x -> !x.at().isBefore(after)).findFirst().orElse(null);
      if (found == null || found == e) {
        break;
      }
      e = found;
    }
    if (e == first) {
      return first;
    }
    Response r = e.response();
    return new Exchange(first.uri(), first.at(), first.range(), new Response(first.uri(), r.finalUri(), r.status(), r.body(),
        r.contentType(), r.elapsedMs(), r.truncated(), r.headers(), null), e.hasContent(), e.error());
  }

  /** Answers with the first usable recorded answer, or with a failure when there are only those. */
  @Override
  public Response get(URI uri, String range, long maxBytes) throws FetchException {
    Response wanted = range == null && uri.getHost() != null ? preferred.get(key(uri)) : null;
    if (wanted != null) {
      return wanted;
    }
    Exchange failure = null;
    Response delta = null;
    for (Exchange e : exchanges(uri)) {
      if (range != null ? !range.equals(e.range()) : e.range() != null && e.response().status() == 206
          && !e.range().equals("bytes=0-") && !(e.isPlaylist() && e.range().startsWith("bytes=0-"))) {
        continue;
      }
      if (!e.failed() && e.response().ok() && e.hasContent()) {
        if (e.isDelta()) {
          delta = delta == null ? e.response() : delta;
          continue;
        }
        Response r = e.response();
        return r.body().length <= maxBytes ? r : new Response(r.requested(), r.finalUri(), r.status(),
            Arrays.copyOf(r.body(), (int) maxBytes), r.contentType(), r.elapsedMs(), true, r.headers(), null);
      }
      failure = failure == null && e.failed() ? e : failure;
    }
    if (delta != null) {
      return delta;
    }
    if (failure == null) {
      throw new NotRecordedException(uri);
    }
    if (failure.error() != null) {
      throw new FetchException(uri, "no answer, " + failure.error(), null, null);
    }
    return failure.response();
  }

  @Override
  public boolean has(URI uri, String range) {
    try {
      return get(uri, range, Long.MAX_VALUE).ok();
    } catch (FetchException e) {
      return false;
    }
  }

  @Override
  public boolean isRecorded() {
    return true;
  }

  @Override
  public List<Response> versions(URI uri) {
    return exchanges(uri).stream().filter(e -> e.isPlaylist() && !e.isDelta()).map(Exchange::response).toList();
  }

  /** Browsers leave cookies out of what they export, so nobody can tell. */
  @Override
  public boolean sentOwnHeaders(Response r) {
    return true;
  }

  /** The start of the recording: tokens may have expired since, which is no problem. */
  @Override
  public Boolean compresses(URI uri) {
    List<Response> answers = exchanges(uri).stream().filter(Exchange::isPlaylist).map(Exchange::response)
        .filter(r -> !r.headers().isEmpty()).toList();
    return answers.isEmpty() ? null : answers.stream().flatMap(r -> r.headers("content-encoding").stream())
        .anyMatch(e -> e.toLowerCase(Locale.ROOT).matches(".*(gzip|br|zstd|deflate).*"));
  }

  /** Some browsers leave the content out of a recording, but not the headers. */
  @Override
  public Long size(URI uri) {
    for (Exchange e : exchanges(uri)) {
      Response r = e.response();
      if (e.failed() || r == null || r.status() != 200) {
        continue;
      }
      String length = r.header("content-length");
      if (e.hasContent() && !r.truncated()) {
        return (long) r.body().length;
      }
      if (length != null && length.matches("\\d{1,15}") && r.header("content-encoding") == null) {
        return Long.parseLong(length);
      }
    }
    return null;
  }

  @Override
  public Instant now() {
    return exchanges.isEmpty() || exchanges.get(0).at().equals(Instant.EPOCH) ? Instant.now() : exchanges.get(0).at();
  }
}
