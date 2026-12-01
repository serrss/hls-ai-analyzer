package ai.hlsanalyzer.fetch;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;

/** {@link Fetcher} over {@link HttpClient} (http/https) and the file system (file:). */
public final class HttpFetcher implements Fetcher {

  private final HttpClient client;
  private final Duration timeout;
  private final String userAgent;

  public HttpFetcher(Duration timeout, String userAgent) {
    this.timeout = timeout;
    this.userAgent = userAgent;
    this.client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(timeout)
        .build();
  }

  @Override
  public Response get(URI uri, String range, long maxBytes) throws FetchException {
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
    long start = System.nanoTime();
    if (scheme.equals("file")) {
      return readFile(uri, range, maxBytes, start);
    }
    if (!scheme.equals("http") && !scheme.equals("https")) {
      throw new FetchException(uri, "unsupported URI scheme '" + scheme + "'", null, null);
    }
    HttpRequest.Builder req = HttpRequest.newBuilder(uri)
        .timeout(timeout)
        .header("User-Agent", userAgent)
        .GET();
    if (range != null) {
      req.header("Range", range);
    }
    try {
      HttpResponse<InputStream> resp = client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
      boolean[] truncated = new boolean[1];
      byte[] body;
      try (InputStream in = resp.body()) {
        body = readUpTo(in, maxBytes, truncated);
      }
      String contentType = resp.headers().firstValue("Content-Type").orElse(null);
      return new Response(uri, resp.uri(), resp.statusCode(), body, contentType, elapsedMs(start), truncated[0]);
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

  private Response readFile(URI uri, String range, long maxBytes, long start) throws FetchException {
    try {
      Path path = Path.of(uri);
      byte[] all = Files.readAllBytes(path);
      int from = 0;
      int to = all.length;
      int status = 200;
      if (range != null && range.startsWith("bytes=")) {
        String[] parts = range.substring(6).split("-");
        from = (int) Math.min(Long.parseLong(parts[0]), all.length);
        to = (int) Math.min(Long.parseLong(parts[1]) + 1, all.length);
        status = 206;
      }
      int len = (int) Math.min(to - from, maxBytes);
      byte[] body = new byte[Math.max(len, 0)];
      System.arraycopy(all, from, body, 0, body.length);
      String type = path.toString().endsWith(".m3u8") ? "application/vnd.apple.mpegurl" : null;
      return new Response(uri, uri, status, body, type, elapsedMs(start), to - from > maxBytes);
    } catch (NoSuchFileException e) {
      return new Response(uri, uri, 404, new byte[0], null, elapsedMs(start), false);
    } catch (IOException | IllegalArgumentException e) {
      throw new FetchException(uri, "cannot read file: " + e.getMessage(), null, e);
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
