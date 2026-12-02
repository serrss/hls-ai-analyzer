package ai.hlsanalyzer.testutil;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** In-memory {@link Fetcher}: URI string to canned response. Unknown URIs return HTTP 404. */
public final class MapFetcher implements Fetcher {

  public static final String M3U8 = "application/vnd.apple.mpegurl";

  /** One call made through the fetcher. */
  public record Call(URI uri, String range, long maxBytes) {}

  private final Map<String, Function<Call, Response>> routes = new ConcurrentHashMap<>();
  private final Map<String, String> failures = new ConcurrentHashMap<>();
  private final List<Call> calls = new CopyOnWriteArrayList<>();

  public MapFetcher ok(String uri, String body) {
    return ok(uri, body.getBytes(StandardCharsets.UTF_8), M3U8);
  }

  public MapFetcher ok(String uri, byte[] body, String contentType) {
    return respond(uri, c -> new Response(c.uri(), c.uri(), 200, body, contentType, 1, false));
  }

  public MapFetcher status(String uri, int status) {
    return respond(uri, c -> new Response(c.uri(), c.uri(), status, new byte[0], null, 1, false));
  }

  public MapFetcher fail(String uri, String message) {
    failures.put(uri, message);
    return this;
  }

  public MapFetcher respond(String uri, Function<Call, Response> responder) {
    routes.put(uri, responder);
    return this;
  }

  @Override
  public Response get(URI uri, String range, long maxBytes) throws FetchException {
    Call call = new Call(uri, range, maxBytes);
    calls.add(call);
    String key = uri.toString();
    if (failures.containsKey(key)) {
      throw new FetchException(uri, failures.get(key), null, null);
    }
    Function<Call, Response> r = routes.get(key);
    if (r == null) {
      return new Response(uri, uri, 404, new byte[0], null, 1, false);
    }
    return r.apply(call);
  }

  public List<Call> calls() {
    return new ArrayList<>(calls);
  }

  public List<String> calledUris() {
    return calls.stream().map(c -> c.uri().toString()).toList();
  }

  public long callsTo(String uri) {
    return calls.stream().filter(c -> c.uri().toString().equals(uri)).count();
  }
}
