package ai.hlsanalyzer.fetch;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.security.Hosts;
import java.net.InetAddress;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Only IP literals are used here: {@code InetAddress.getByName} on a literal never performs a DNS
 * lookup, so these tests stay hermetic.
 */
class NetworkPolicyTest {

  @ParameterizedTest
  @ValueSource(strings = {
      "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.1", "169.254.169.254", "100.64.0.1", "100.127.255.255",
      "127.0.0.1", "127.255.0.1", "0.0.0.0", "0.1.2.3", "224.0.0.1", "239.255.255.250", "255.255.255.255",
      "192.0.0.8", "192.0.2.1", "198.18.0.1", "198.19.255.1", "198.51.100.7", "203.0.113.10",
      "::1", "::", "fc00::1", "fd12:3456::1", "fe80::1", "ff02::1",
      "::ffff:10.0.0.1", "::ffff:127.0.0.1", "::127.0.0.1", "::169.254.169.254",
      "64:ff9b::7f00:1", "64:ff9b::a9fe:a9fe", "2002:a00:1::1", "2002:7f00:1::",
      "2001:0:4136:e378:8000:63bf:3fff:fdd2"})
  void nonPublicAddresses(String literal) throws Exception {
    assertTrue(Hosts.isPrivate(InetAddress.getByName(literal).getAddress()), literal);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "8.8.8.8", "1.1.1.1", "172.15.255.255", "172.32.0.1", "100.63.255.255", "100.128.0.1", "169.253.1.1",
      "192.0.1.1", "192.169.0.1", "198.17.0.1", "198.20.0.1", "223.255.255.255",
      "2600::1", "2a00:1450::1", "::ffff:8.8.8.8", "64:ff9b::808:808", "2002:808:808::1"})
  void publicAddresses(String literal) throws Exception {
    assertFalse(Hosts.isPrivate(InetAddress.getByName(literal).getAddress()), literal);
  }

  @Test
  void forInputIsStrictOnlyForPublicHttpOrigins() {
    assertTrue(NetworkPolicy.forInput(URI.create("http://8.8.8.8/master.m3u8")).blocksPrivate());
    assertTrue(NetworkPolicy.forInput(URI.create("https://[2600::1]/master.m3u8")).blocksPrivate());
    assertFalse(NetworkPolicy.forInput(URI.create("http://127.0.0.1:8080/master.m3u8")).blocksPrivate());
    assertFalse(NetworkPolicy.forInput(URI.create("http://[::1]:8080/master.m3u8")).blocksPrivate());
    assertFalse(NetworkPolicy.forInput(URI.create("http://192.168.0.10/master.m3u8")).blocksPrivate());
    assertFalse(NetworkPolicy.forInput(URI.create("file:///tmp/master.m3u8")).blocksPrivate());
    assertFalse(NetworkPolicy.forInput(URI.create("ftp://8.8.8.8/master.m3u8")).blocksPrivate());
  }

  @Test
  void factories() {
    assertFalse(NetworkPolicy.permissive().blocksPrivate());
    assertTrue(NetworkPolicy.publicOnly().blocksPrivate());
  }

  @ParameterizedTest
  @ValueSource(strings = {"http://127.0.0.1:8080/x", "http://10.0.0.1/x", "http://169.254.169.254/latest/meta-data/",
      "http://[::1]/x", "http://[fd00::1]/x", "http://100.64.0.1/x", "http://0.0.0.0/x", "http://[::ffff:127.0.0.1]/x",
      "https://192.168.1.1/x", "http://[64:ff9b::a9fe:a9fe]/x"})
  void publicOnlyRefusesNonPublicDestinations(String uri) {
    FetchException e = assertThrows(FetchException.class, () -> NetworkPolicy.publicOnly().check(URI.create(uri)));
    assertTrue(e.getMessage().startsWith("refusing to fetch"), e.getMessage());
    assertEquals(URI.create(uri), e.uri());
  }

  @Test
  void publicOnlyAllowsPublicLiteralsAndHostlessUris() {
    NetworkPolicy p = NetworkPolicy.publicOnly();
    assertDoesNotThrow(() -> p.check(URI.create("http://8.8.8.8/x")));
    assertDoesNotThrow(() -> p.check(URI.create("https://[2600::1]/x")));
    assertDoesNotThrow(() -> p.check(URI.create("file:/tmp/x")));
  }

  @Test
  void decisionIsCachedAndStable() {
    NetworkPolicy p = NetworkPolicy.publicOnly();
    assertThrows(FetchException.class, () -> p.check(URI.create("http://127.0.0.1/a")));
    assertThrows(FetchException.class, () -> p.check(URI.create("http://127.0.0.1/b")));
    assertDoesNotThrow(() -> p.check(URI.create("http://8.8.8.8/a")));
    assertDoesNotThrow(() -> p.check(URI.create("http://8.8.8.8/b")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"127.0.0.1", "10.0.0.5", "169.254.169.254", "[::1]", "::1", "[fd00::1]", "[::ffff:10.0.0.1]",
      "localhost", "LOCALHOST", "packager", "app.localhost", "nas.local", "db.internal", "DB.Internal",
      "router.home.arpa", "tv.lan", "wiki.intranet", "git.corp"})
  void internalHostsAreRecognizedByNameOrAddress(String host) {
    assertTrue(Hosts.isInternal(host), host);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "8.8.8.8", "172.32.0.1", "[2600::1]", "example.com", "internal.example.com",
      "local.example.com", "example.notlocal", "corp.example.com"})
  void otherHostsAreNotInternal(String host) {
    assertFalse(Hosts.isInternal(host), host);
  }

  @Test
  void permissiveAllowsEverything() {
    assertDoesNotThrow(() -> NetworkPolicy.permissive().check(URI.create("http://169.254.169.254/x")));
  }
}
