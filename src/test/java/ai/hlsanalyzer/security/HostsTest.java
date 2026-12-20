package ai.hlsanalyzer.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link Hosts} reads addresses itself and must agree with {@link InetAddress}, which is only asked what it knows without a lookup. */
class HostsTest {

  /** Null when it isn't an address. In brackets, nothing is ever looked up. */
  private static InetAddress ipv6(String literal) {
    try {
      return InetAddress.getByName("[" + literal + "]");
    } catch (UnknownHostException e) {
      return null;
    }
  }

  private static InetAddress address(byte[] bytes) throws UnknownHostException {
    return bytes == null ? null : InetAddress.getByAddress(bytes);
  }

  private static boolean special(InetAddress a) {
    return a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress();
  }

  /** Add only valid addresses: anything else would be looked up. */
  @ParameterizedTest
  @ValueSource(strings = {"127.0.0.1", "8.8.8.8", "127.1", "10.1", "8.8.2056", "192.168.257", "2130706433", "134744072", "0",
      "4294967295", "010.0.0.1", "1.2.3.004"})
  void ipv4(String literal) throws Exception {
    InetAddress expected = InetAddress.getByName(literal);
    assertEquals(expected, address(Hosts.v4(literal)));
    assertEquals(Hosts.isPrivate(expected.getAddress()), Hosts.isInternal(literal));
  }

  @ParameterizedTest
  @ValueSource(strings = {"10.0.0.256", "10.0.0.1.5", "10..1", ".10", "10.", "256.1", "10.0.65536", "10.16777216", "4294967296",
      "99999999999"})
  void notAnIpv4Address(String text) {
    assertNull(Hosts.v4(text));
  }

  @ParameterizedTest
  @ValueSource(strings = {"::", "::1", "1::", "fe80::1", "2600::1", "1:2:3:4:5:6:7:8", "1:2:3:4:5:6:7::", "::2:3:4:5:6:7:8",
      "1:2:3:4:5:6:1.2.3.4", "::ffff:127.0.0.1", "::ffff:8.8.8.8", "::10.0.0.1", "64:ff9b::169.254.169.254", "2002:a00:1::",
      "fe80::1%1", "2600::1%1"})
  void ipv6Addresses(String literal) throws Exception {
    InetAddress expected = ipv6(literal);
    assertNotNull(expected);
    assertEquals(expected, address(Hosts.v6(literal)));
    assertEquals(Hosts.isPrivate(expected.getAddress()), Hosts.isInternal("[" + literal + "]"));
  }

  @ParameterizedTest
  @ValueSource(strings = {":", ":::", "1::2::3", "12345::", "g::", ":1", "1:", "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9",
      "1:2:3:4::5:6:7:8", "::1.2.3.256", "::127.1", "::1.2.3.4:5", "1:2:3:4:5:6:7:1.2.3.4", "fe80:%1"})
  void notAnIpv6Address(String text) {
    assertNull(ipv6(text));
    assertNull(Hosts.v6(text));
    assertFalse(Hosts.isInternal(text));
  }

  @Test
  void randomIpv6() throws Exception {
    String[] parts = {"", "", "", "0", "1", "00ff", "ffff", "fe80", "fd00", "2002", "64", "ff9b", "12345", "g"};
    String[] ends = {"1", "", "127.0.0.1", "8.8.8.8", "1.2.3", "1.2.3.256"};
    Random random = new Random(1);
    int valid = 0;
    for (int i = 0; i < 100_000; i++) {
      StringBuilder s = new StringBuilder();
      for (int n = 1 + random.nextInt(8); n > 0; n--) {
        s.append(parts[random.nextInt(parts.length)]).append(':');
      }
      String text = s.append(ends[random.nextInt(ends.length)]).toString();
      InetAddress expected = ipv6(text);
      assertEquals(expected, address(Hosts.v6(text)), text);
      assertEquals(expected != null && Hosts.isPrivate(expected.getAddress()), Hosts.isInternal(text), text);
      valid += expected == null ? 0 : 1;
    }
    assertTrue(valid > 1000, "only " + valid + " addresses");
  }

  /** Whatever the class library calls local or multicast is private. In IPv6, that and fc00::/7 are all there is by prefix. */
  @Test
  void everyPrefix() throws Exception {
    for (int i = 0; i < 1 << 16; i++) {
      byte first = (byte) (i >> 8);
      InetAddress v4 = InetAddress.getByAddress(new byte[] {first, (byte) i, 8, 8});
      assertTrue(!special(v4) || Hosts.isPrivate(v4.getAddress()), v4.toString());
      InetAddress v6 = InetAddress.getByAddress(new byte[] {first, (byte) i, 8, 8, 8, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1});
      assertEquals(special(v6) || (first & 0xFE) == 0xFC, Hosts.isPrivate(v6.getAddress()), v6.toString());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"fe80::1%eth0", "[FE80::1%25en0]", "[::FFFF:10.0.0.1]", "127.0.0.1.", "localhost."})
  void otherWaysToWriteAnInternalHost(String host) {
    assertTrue(Hosts.isInternal(host));
  }
}
