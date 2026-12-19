package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.SteeredStream;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Bugs that were fixed in the analyzer in the checks of content steering. */
class SteeringRegressionTest {

  private static final String A = "https://a.example.com/video/";
  private static final String B = "https://b.example.com/video/";

  private static SteeredStream cloned(String firstVariant, String replacement) {
    return SteeredStream.with("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"CDN-C\",\"CDN-A\"],\"PATHWAY-CLONES\":[{\"ID\":\"CDN-C\","
        + "\"BASE-ID\":\"CDN-A\",\"URI-REPLACEMENT\":" + replacement + "}]}")
        .variant("CDN-A", firstVariant, "STABLE-VARIANT-ID=\"v360\"").variant("CDN-B", B + "360.m3u8", "");
  }

  private static void requests(SteeredStream s, String expected) throws Exception {
    assertEquals(List.of(), s.serves(expected).findings(), "expected a request for " + expected);
    assertEquals(1, s.net().callsTo(expected), s.net().calledUris().toString());
  }

  /** RFC 8216bis §7.3: PER-VARIANT-URIS (step 5) supersedes HOST and PARAMS (step 4). §9.13 has the same in an example. */
  @Test
  void theUriOfAVariantGetsNoParameters() throws Exception {
    requests(cloned(A + "360.m3u8", "{\"HOST\":\"c.example.com\",\"PARAMS\":{\"token\":\"new\"},\"PER-VARIANT-URIS\":"
        + "{\"v360\":\"https://pv.example.com/360.m3u8\"}}"), "https://pv.example.com/360.m3u8");
  }

  /** §7.3, step 4B: a parameter that the URI already has is replaced. */
  @Test
  void aParameterThatIsAlreadyThereIsReplaced() throws Exception {
    requests(cloned(A + "360.m3u8?token=old&q=1", "{\"PARAMS\":{\"token\":\"new\"}}"), A + "360.m3u8?token=new&q=1");
  }

  /** §7.3, step 4B: in the UTF-8 order of the names. A signature may depend on it. */
  @Test
  void parametersAreAddedInTheOrderOfTheirNames() throws Exception {
    requests(cloned(A + "360.m3u8", "{\"PARAMS\":{\"b\":\"2\",\"a\":\"1\"}}"), A + "360.m3u8?a=1&b=2");
  }

  /** §7.3, step 4A: only the host name is replaced. The port is kept for names, but not for IPv6 addresses. */
  @Test
  void anIpv6HostKeepsThePort() throws Exception {
    requests(cloned("https://a.example.com:8443/360.m3u8", "{\"HOST\":\"[2001:db8::5]\"}"), "https://[2001:db8::5]:8443/360.m3u8");
  }

  /** These attributes say the same: 29.970 is 29.97, and without VIDEO-RANGE it is SDR (§4.4.6.2). */
  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"FRAME-RATE=29.970 | FRAME-RATE=29.97", "FRAME-RATE=25.000 | FRAME-RATE=25",
      "VIDEO-RANGE=SDR | AVERAGE-BANDWIDTH=1000000"})
  void pathwaysWithTheSameVariantsWrittenDifferently(String a, String b) throws Exception {
    assertEquals(List.of(), SteeredStream.with("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"A\",\"B\"]}")
        .variant("A", A + "720.m3u8", "RESOLUTION=1280x720," + a).variant("B", B + "720.m3u8", "RESOLUTION=1280x720," + b)
        .findings());
  }

  /** 2^64 + 1 is not 1. */
  @Test
  void aVersionThatOverflows() throws Exception {
    assertEquals(1, SteeredStream.with("{\"VERSION\":18446744073709551617,\"PATHWAY-PRIORITY\":[\"A\",\"B\"]}")
        .variant("A", A + "360.m3u8", "").variant("B", B + "360.m3u8", "").findings().size());
  }

  /** Every clone is tried with one playlist, says the class. A clone of a clone isn't, and nothing says so. */
  @Test
  void aBrokenCloneOfAClone() throws Exception {
    SteeredStream s = SteeredStream.with("{\"VERSION\":1,\"PATHWAY-PRIORITY\":[\"D\",\"A\"],\"PATHWAY-CLONES\":["
        + "{\"ID\":\"C\",\"BASE-ID\":\"A\",\"URI-REPLACEMENT\":{\"HOST\":\"c.example.com\"}},"
        + "{\"ID\":\"D\",\"BASE-ID\":\"C\",\"URI-REPLACEMENT\":{\"HOST\":\"d.example.com\"}}]}")
        .variant("A", A + "360.m3u8", "").variant("B", B + "360.m3u8", "").serves("https://c.example.com/video/360.m3u8");
    List<String> codes = s.findings().stream().map(f -> f.code()).toList();
    assertEquals(List.of("STEERING_CLONE_UNREACHABLE"), codes, s.net().calledUris().toString());
  }

  /** A playlist saved to disk, with relative URIs: HOST has no meaning for files, so nothing is known about the clone. */
  @Test
  void aCloneOfALocalFile() throws Exception {
    SteeredStream s = cloned("360.m3u8", "{\"HOST\":\"c.example.com\"}").at("file:/videos/master.m3u8").serves("360.m3u8");
    assertEquals(List.of(), s.findings());
    assertTrue(s.net().calledUris().stream().noneMatch(u -> u.startsWith("file://c.example.com")), s.net().calledUris().toString());
  }
}
