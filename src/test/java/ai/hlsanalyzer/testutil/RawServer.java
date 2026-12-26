package ai.hlsanalyzer.testutil;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * A loopback server that writes responses byte by byte, for what {@link TestServer} can't do: bodies
 * that stall, drip or end early. After the script it keeps the connection open until the client closes it.
 */
public final class RawServer implements AutoCloseable {

  /** Writes one response, including its status line. */
  @FunctionalInterface
  public interface Script {
    void write(OutputStream out) throws IOException, InterruptedException;
  }

  private final ServerSocket server = new ServerSocket(0, 100, InetAddress.getLoopbackAddress());
  private final Script script;
  private final List<Socket> sockets = new CopyOnWriteArrayList<>();
  private final List<String> heads = new CopyOnWriteArrayList<>();
  private final Semaphore closedByClient = new Semaphore(0);

  private RawServer(Script script) throws IOException {
    this.script = script;
    daemon(() -> {
      while (true) {
        Socket s = server.accept(); // ends with an exception when the server is closed
        sockets.add(s);
        daemon(() -> serve(s));
      }
    });
  }

  public static RawServer start(Script script) throws IOException {
    return new RawServer(script);
  }

  /** The status line and headers of a 200 response, with a Content-Length or, when it is negative, chunked. */
  public static String head(int contentLength) {
    return "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
        + (contentLength < 0 ? "Transfer-Encoding: chunked" : "Content-Length: " + contentLength) + "\r\n\r\n";
  }

  /** {@code text} as part of a body, framed as a chunk when the response is chunked. */
  public static String part(boolean chunked, String text) {
    return chunked ? Integer.toHexString(text.length()) + "\r\n" + text + "\r\n" : text;
  }

  public static void write(OutputStream out, String text) throws IOException {
    out.write(text.getBytes(StandardCharsets.ISO_8859_1));
    out.flush();
  }

  private interface Task {
    void run() throws Exception;
  }

  private static void daemon(Task task) {
    Thread t = new Thread(() -> {
      try {
        task.run();
      } catch (Exception e) {
        // the socket was closed; the test looks at what the client saw
      }
    }, "test-raw-server");
    t.setDaemon(true);
    t.start();
  }

  private void serve(Socket s) throws Exception {
    InputStream in = s.getInputStream();
    StringBuilder head = new StringBuilder();
    while (head.indexOf("\r\n\r\n") < 0) {
      int c = in.read();
      if (c < 0) {
        return;
      }
      head.append((char) c);
    }
    heads.add(head.toString());
    try {
      script.write(s.getOutputStream());
      while (in.read() >= 0) {
        // the rest of the request, then the client closes the connection
      }
    } finally {
      closedByClient.release(); // also when writing failed because the client had gone
    }
  }

  public URI uri(String path) {
    return URI.create("http://127.0.0.1:" + server.getLocalPort() + path);
  }

  /** The request line and headers of every request, as they were sent. */
  public List<String> heads() {
    return heads;
  }

  /** Whether the client closed this many connections, waiting a moment for the last of them. */
  public boolean closedByClient(int connections) throws InterruptedException {
    return closedByClient.tryAcquire(connections, 10, TimeUnit.SECONDS);
  }

  @Override
  public void close() throws IOException {
    server.close();
    for (Socket s : sockets) {
      s.close();
    }
  }
}
