package ai.hlsanalyzer.fetch;

import ai.hlsanalyzer.playlist.Uris;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

/** {@link Fetcher} over {@link HttpClient} (http/https) and the file system (file:). */
public final class HttpFetcher implements Fetcher {

  private static final int MAX_REDIRECTS = 5;
  /** A response may take this many times the timeout as long as it keeps arriving. */
  private static final int MAX_TIMEOUTS_PER_BODY = 10;

  private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
    Thread t = new Thread(r, "hls-analyzer-body-timeout");
    t.setDaemon(true);
    return t;
  });

  private final HttpClient client;
  private final Duration timeout;
  private final String userAgent;
  private final boolean allowFiles;
  private final NetworkPolicy policy;
  private final RequestHeaders headers;

  /** Same as the four-argument constructor with a permissive network policy. */
  public HttpFetcher(Duration timeout, String userAgent, boolean allowFiles) {
    this(timeout, userAgent, allowFiles, NetworkPolicy.permissive());
  }

  /**
   * @param allowFiles whether {@code file:} URIs may be read. Pass true only when the input itself
   *                   is a local file; otherwise a remote playlist could point variants or segments
   *                   at local files.
   * @param policy     which network destinations may be fetched; checked on every redirect hop
   */
  public HttpFetcher(Duration timeout, String userAgent, boolean allowFiles, NetworkPolicy policy) {
    this(timeout, userAgent, allowFiles, policy, RequestHeaders.none());
  }

  /** As above, with extra request headers for the host of the input URL. */
  public HttpFetcher(Duration timeout, String userAgent, boolean allowFiles, NetworkPolicy policy,
                     RequestHeaders headers) {
    this.timeout = timeout;
    this.userAgent = userAgent;
    this.allowFiles = allowFiles;
    this.policy = policy;
    this.headers = headers;
    // Redirects are followed by hand so the policy sees every hop.
    this.client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(timeout)
        .build();
  }

  @Override
  public Response get(URI uri, String range, long maxBytes) throws FetchException {
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
    long start = System.nanoTime();
    if (scheme.equals("file")) {
      if (!allowFiles) {
        throw new FetchException(uri, "refusing to read a local file referenced by a remote playlist", null, null);
      }
      return readFile(uri, range, maxBytes, start);
    }
    if (!scheme.equals("http") && !scheme.equals("https")) {
      throw new FetchException(uri, "unsupported URI scheme '" + scheme + "'", null, null);
    }
    return request("GET", uri, range, false, (current, resp) -> {
      boolean[] truncated = new boolean[1];
      byte[] body = readBody(resp.body(), maxBytes, truncated);
      String contentType = resp.headers().firstValue("Content-Type").orElse(null);
      return new Response(uri, current, resp.statusCode(), body, contentType, elapsedMs(start), truncated[0], headers(resp),
          certificateExpires(resp));
    });
  }

  @Override
  public Boolean compresses(URI uri) throws FetchException {
    if (uri.getScheme() == null || !uri.getScheme().toLowerCase(Locale.ROOT).matches("https?")) {
      return null;
    }
    return request("GET", uri, null, true, (current, resp) -> {
      resp.body().close();
      return resp.statusCode() != 200 ? null
          : resp.headers().allValues("Content-Encoding").stream().anyMatch(e -> e.toLowerCase(Locale.ROOT).contains("gzip"));
    });
  }

  @Override
  public Long size(URI uri) throws FetchException {
    if ("file".equalsIgnoreCase(uri.getScheme())) {
      if (!allowFiles) {
        return null;
      }
      try {
        Path path = Path.of(uri);
        return Files.isRegularFile(path) ? (Long) Files.size(path) : null;
      } catch (IOException | IllegalArgumentException e) {
        return null;
      }
    }
    Long size = request("HEAD", uri, null, false, (current, resp) -> {
      resp.body().close();
      return resp.statusCode() == 200 ? length(resp) : null;
    });
    return size != null && size > 0 ? size : request("GET", uri, "bytes=0-0", false, (current, resp) -> { // some servers don't know HEAD, or say 0
      resp.body().close();
      Matcher m = TOTAL.matcher(resp.headers().firstValue("Content-Range").orElse(""));
      return resp.statusCode() == 206 && m.matches() ? (Long) Long.parseLong(m.group(1)) : resp.statusCode() == 200 ? length(resp) : null;
    });
  }

  private static final Pattern TOTAL = Pattern.compile("bytes \\d+-\\d+/(\\d{1,15})");

  private static Long length(HttpResponse<?> resp) {
    String length = resp.headers().firstValue("Content-Length").orElse("");
    return length.matches("\\d{1,15}") && resp.headers().firstValue("Content-Encoding").isEmpty() ? (Long) Long.parseLong(length) : null;
  }

  private interface Reader<T> {
    T read(URI finalUri, HttpResponse<InputStream> response) throws IOException;
  }

  /** Sends a request, follows redirects, and gives the final response to {@code reader}. */
  private <T> T request(String method, URI uri, String range, boolean gzip, Reader<T> reader) throws FetchException {
    return sending(uri, () -> {
      URI current = uri;
      for (int hop = 0; ; hop++) {
        HttpResponse<InputStream> resp = send(method, current, range, gzip, null);
        URI next = redirect(uri, current, resp, hop);
        if (next == null) {
          return reader.read(current, resp);
        }
        current = next;
      }
    });
  }

  /** The steps of a browser for a page on another site: "HTTP-redirect fetch" and "CORS check" in the Fetch standard. */
  @Override
  public CrossOrigin crossOrigin(URI uri, String range, String origin) throws FetchException {
    if (!CrossOrigin.isHttp(uri)) {
      return null;
    }
    return sending(uri, () -> {
      URI current = uri;
      String sent = origin;
      for (int hop = 0; ; hop++) {
        if (origin != null && CrossOrigin.isMixed(origin, current)) {
          return new CrossOrigin(current, 0, sent, List.of(), false, true);
        }
        boolean foreign = sent != null && !CrossOrigin.originOf(current).equals(sent);
        HttpResponse<InputStream> resp = send("GET", current, range, false, foreign ? sent : null);
        CrossOrigin answer = new CrossOrigin(current, resp.statusCode(), sent,
            resp.headers().allValues("Access-Control-Allow-Origin").stream().map(String::strip).toList(),
            CrossOrigin.varies(resp.headers().allValues("Vary")), false);
        URI next = foreign && !answer.allows() ? null : redirect(uri, current, resp, hop); // a redirect needs the permission, too
        if (next == null) {
          resp.body().close();
          return answer;
        }
        if (foreign && !CrossOrigin.originOf(next).equals(CrossOrigin.originOf(current))) {
          sent = "null"; // a browser no longer says where the page is
        }
        current = next;
      }
    });
  }

  private HttpResponse<InputStream> send(String method, URI uri, String range, boolean gzip, String origin)
      throws IOException, InterruptedException, FetchException {
    policy.check(uri);
    HttpRequest.Builder req = HttpRequest.newBuilder(uri)
        .timeout(timeout)
        .header("User-Agent", userAgent)
        .method(method, HttpRequest.BodyPublishers.noBody());
    if (headers.appliesTo(uri)) { // checked on every hop: a redirect may lead to another host
      headers.addTo(req);
    }
    if (range != null) {
      req.header("Range", range);
    }
    if (gzip) {
      req.header("Accept-Encoding", "gzip");
    }
    if (origin != null) {
      req.setHeader("Origin", origin);
    }
    return client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
  }

  /** Where the response sends us, or null when it is the last one. */
  private static URI redirect(URI uri, URI current, HttpResponse<InputStream> resp, int hop) throws FetchException, IOException {
    int status = resp.statusCode();
    String location = resp.headers().firstValue("Location").orElse(null);
    if (!isRedirect(status) || location == null) {
      return null;
    }
    resp.body().close();
    if (hop >= MAX_REDIRECTS) {
      throw new FetchException(uri, "too many redirects", status, null);
    }
    URI next = Uris.resolve(current, location);
    if (next == null) {
      throw new FetchException(uri, "invalid redirect to '" + location + "'", status, null);
    }
    String nextScheme = next.getScheme() == null ? "" : next.getScheme().toLowerCase();
    if (!nextScheme.equals("http") && !nextScheme.equals("https")) {
      throw new FetchException(uri, "redirect to unsupported scheme '" + nextScheme + "'", status, null);
    }
    return next;
  }

  private interface Sending<T> {
    T run() throws IOException, InterruptedException, FetchException;
  }

  private <T> T sending(URI uri, Sending<T> requests) throws FetchException {
    try {
      return requests.run();
    } catch (IllegalArgumentException e) {
      throw new FetchException(uri, "invalid URI: " + e.getMessage(), null, e);
    } catch (HttpTimeoutException e) {
      throw new FetchException(uri, "timed out after " + timeout.toSeconds() + "s", null, e);
    } catch (IOException e) {
      String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
      throw new FetchException(uri, msg, null, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new FetchException(uri, "interrupted", null, e);
    }
  }

  @Override
  public boolean sendsOwnHeadersTo(URI uri) {
    return headers.appliesTo(uri);
  }

  private static Map<String, List<String>> headers(HttpResponse<?> resp) {
    Map<String, List<String>> out = new HashMap<>();
    resp.headers().map().forEach((name, values) -> out.put(name.toLowerCase(Locale.ROOT), List.copyOf(values)));
    return Map.copyOf(out);
  }

  private static Instant certificateExpires(HttpResponse<?> resp) {
    try {
      SSLSession session = resp.sslSession().orElse(null);
      return session != null && session.getPeerCertificates()[0] instanceof X509Certificate cert
          ? cert.getNotAfter().toInstant() : null;
    } catch (SSLPeerUnverifiedException e) {
      return null;
    }
  }

  private Response readFile(URI uri, String range, long maxBytes, long start) throws FetchException {
    try {
      Path path = Path.of(uri);
      if (!Files.exists(path)) {
        return new Response(uri, uri, 404, new byte[0], null, elapsedMs(start), false);
      }
      if (!Files.isRegularFile(path)) {
        throw new FetchException(uri, "not a regular file", null, null);
      }
      long size = Files.size(path);
      long from = 0;
      long to = size; // exclusive
      int status = 200;
      if (range != null && range.startsWith("bytes=")) {
        String[] parts = range.substring(6).split("-");
        from = Math.min(Long.parseLong(parts[0]), size);
        to = parts.length > 1 && !parts[1].isEmpty() ? Math.min(Long.parseLong(parts[1]) + 1, size) : size;
        status = 206;
      }
      boolean[] truncated = new boolean[1];
      byte[] body;
      try (InputStream in = Files.newInputStream(path)) {
        in.skipNBytes(from);
        body = readUpTo(in, Math.min(Math.max(to - from, 0), maxBytes), truncated);
      }
      String type = path.toString().endsWith(".m3u8") ? "application/vnd.apple.mpegurl" : null;
      return new Response(uri, uri, status, body, type, elapsedMs(start), to - from > maxBytes);
    } catch (NoSuchFileException e) {
      return new Response(uri, uri, 404, new byte[0], null, elapsedMs(start), false);
    } catch (IOException | IllegalArgumentException e) {
      throw new FetchException(uri, "cannot read file: " + e.getMessage(), null, e);
    }
  }

  private static boolean isRedirect(int status) {
    return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
  }

  /** Reads a response body with a time limit of its own: the one of {@link HttpRequest} ends with the headers. */
  private byte[] readBody(InputStream body, long maxBytes, boolean[] truncated) throws IOException {
    long start = System.nanoTime();
    long idle = timeout.toNanos();
    long total = timeout.multipliedBy(MAX_TIMEOUTS_PER_BODY).toNanos();
    AtomicLong lastRead = new AtomicLong(start);
    AtomicReference<String> gaveUp = new AtomicReference<>();
    long every = Math.max(20, Math.min(1000, timeout.toMillis() / 4));
    ScheduledFuture<?> watch = WATCHDOG.scheduleWithFixedDelay(() -> {
      long now = System.nanoTime();
      String why = now - lastRead.get() > idle ? "the server stopped sending for " + timeout.toSeconds() + "s"
          : now - start > total ? "the response took longer than " + total / 1_000_000_000 + "s" : null;
      if (why != null && gaveUp.compareAndSet(null, why)) {
        try {
          body.close(); // ends a read that is waiting for data
        } catch (IOException e) {
          // the reader sees it too
        }
      }
    }, every, every, TimeUnit.MILLISECONDS);
    try (InputStream in = new java.io.FilterInputStream(body) {
      @Override
      public int read(byte[] b, int off, int len) throws IOException {
        int n = super.read(b, off, len);
        lastRead.set(System.nanoTime());
        return n;
      }
    }) {
      byte[] out = readUpTo(in, maxBytes, truncated);
      if (gaveUp.get() == null) {
        return out;
      }
      throw new InterruptedIOException();
    } catch (IOException e) {
      throw gaveUp.get() == null ? e : new IOException("timed out: " + gaveUp.get(), e);
    } finally {
      watch.cancel(false);
    }
  }

  private static byte[] readUpTo(InputStream in, long max, boolean[] truncated) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[64 * 1024];
    long total = 0;
    int n;
    while ((n = in.read(buf)) != -1) {
      if (total + n > max) {
        out.write(buf, 0, (int) (max - total));
        truncated[0] = true;
        break;
      }
      out.write(buf, 0, n);
      total += n;
    }
    return out.toByteArray();
  }

  private static long elapsedMs(long startNanos) {
    return (System.nanoTime() - startNanos) / 1_000_000;
  }
}
