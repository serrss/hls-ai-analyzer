package ai.hlsanalyzer.fetch;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.security.SecurityValidator;
import ai.hlsanalyzer.testutil.TestServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TLS details of a response, against a loopback https server whose certificate is made for this run. */
class HttpFetcherTlsTest {

  private static SSLContext originalContext;
  private static HttpsServer https;
  private static TestServer http;
  private static X509Certificate certificate;
  private static volatile String lastAuthorization;

  @BeforeAll
  static void start(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("test.p12");
    String password = "changeit";
    Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
        "-genkeypair", "-alias", "test", "-keyalg", "EC", "-validity", "10", "-dname", "CN=localhost",
        "-ext", "san=ip:127.0.0.1", "-storetype", "PKCS12", "-storepass", password, "-keystore", file.toString())
        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    try {
      assertTrue(keytool.waitFor(60, TimeUnit.SECONDS), "keytool timed out");
    } finally {
      keytool.destroyForcibly();
    }
    assertEquals(0, keytool.exitValue(), "keytool");

    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(file)) {
      store.load(in, password.toCharArray());
    }
    certificate = (X509Certificate) store.getCertificate("test");
    KeyStore trusted = KeyStore.getInstance("PKCS12");
    trusted.load(null, null);
    trusted.setCertificateEntry("test", certificate);
    KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keys.init(store, password.toCharArray());
    TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trust.init(trusted);
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);

    http = TestServer.start().playlist("/a.m3u8", "#EXTM3U\n");
    https = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    https.setHttpsConfigurator(new HttpsConfigurator(context));
    https.createContext("/a.m3u8", ex -> {
      try (ex) {
        TestServer.text(200, "application/vnd.apple.mpegurl", "#EXTM3U\n").handle(ex);
      }
    });
    https.createContext("/down", ex -> {
      lastAuthorization = ex.getRequestHeaders().getFirst("Authorization");
      try (ex) {
        TestServer.redirect(302, http.base() + "/a.m3u8").handle(ex);
      }
    });
    https.start();
    originalContext = SSLContext.getDefault();
    SSLContext.setDefault(context); // HttpFetcher uses the JVM's default trust
  }

  @AfterAll
  static void stop() {
    if (originalContext != null) {
      SSLContext.setDefault(originalContext);
    }
    if (https != null) {
      https.stop(0);
    }
    if (http != null) {
      http.close();
    }
  }

  private static Response get(String path) throws FetchException {
    return new HttpFetcher(Duration.ofSeconds(10), "test", false)
        .get(URI.create("https://127.0.0.1:" + https.getAddress().getPort() + path));
  }

  @Test
  void certificateExpiryIsReadFromTheConnection() throws Exception {
    Response r = get("/a.m3u8");
    assertEquals(200, r.status());
    assertEquals(certificate.getNotAfter().toInstant(), r.certificateExpires());
    assertEquals(List.of("SEC_CERT_EXPIRES_SOON"), codes(SecurityValidator.response(r, Instant.now())));
  }

  @Test
  void ownHeadersAreEncryptedOrNotSentAtAll() throws Exception {
    URI start = URI.create("https://127.0.0.1:" + https.getAddress().getPort() + "/down");
    String secret = "fake" + "-tls-" + "0b7e";
    HttpFetcher f = new HttpFetcher(Duration.ofSeconds(10), "test", false, NetworkPolicy.permissive(),
        RequestHeaders.parse(List.of("Authorization: " + secret), start));
    int before = http.requests().size();
    assertEquals(http.uri("/a.m3u8"), f.get(start).finalUri());
    assertEquals(secret, lastAuthorization, "the https server got it");
    List<TestServer.Request> plain = http.requests();
    assertEquals(before + 1, plain.size());
    assertFalse(plain.get(before).toString().contains(secret), plain.toString());
  }

  @Test
  void redirectToHttpIsVisibleAndHasNoCertificate() throws Exception {
    Response r = get("/down");
    assertEquals(http.uri("/a.m3u8"), r.finalUri());
    assertNull(r.certificateExpires(), "the last hop has no TLS");
    assertEquals(List.of("SEC_REDIRECT_TO_HTTP"), codes(SecurityValidator.response(r, Instant.now())));
  }
}
