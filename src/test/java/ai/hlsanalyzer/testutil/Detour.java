package ai.hlsanalyzer.testutil;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;

/**
 * While it is open, every HTTP client that is created sends its requests to a {@link TestServer}, whatever host they are
 * meant for. So a test can see a request to an address that must not be asked, and nothing leaves the computer.
 */
public final class Detour implements AutoCloseable {

  private final ProxySelector before = ProxySelector.getDefault();

  public Detour(TestServer server) {
    ProxySelector.setDefault(ProxySelector.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.port())));
  }

  @Override
  public void close() {
    ProxySelector.setDefault(before);
  }
}
