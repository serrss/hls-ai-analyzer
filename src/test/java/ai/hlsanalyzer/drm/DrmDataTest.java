package ai.hlsanalyzer.drm;

import static ai.hlsanalyzer.testutil.DrmMedia.COMMON;
import static ai.hlsanalyzer.testutil.DrmMedia.FAIRPLAY;
import static ai.hlsanalyzer.testutil.DrmMedia.KEY_A;
import static ai.hlsanalyzer.testutil.DrmMedia.KEY_B;
import static ai.hlsanalyzer.testutil.DrmMedia.KEY_C;
import static ai.hlsanalyzer.testutil.DrmMedia.PLAYREADY;
import static ai.hlsanalyzer.testutil.DrmMedia.WIDEVINE;
import static ai.hlsanalyzer.testutil.DrmMedia.ascii;
import static ai.hlsanalyzer.testutil.DrmMedia.base64;
import static ai.hlsanalyzer.testutil.DrmMedia.box;
import static ai.hlsanalyzer.testutil.DrmMedia.cut;
import static ai.hlsanalyzer.testutil.DrmMedia.data;
import static ai.hlsanalyzer.testutil.DrmMedia.field;
import static ai.hlsanalyzer.testutil.DrmMedia.header;
import static ai.hlsanalyzer.testutil.DrmMedia.hex;
import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.DrmMedia.key;
import static ai.hlsanalyzer.testutil.DrmMedia.kid;
import static ai.hlsanalyzer.testutil.DrmMedia.playReady;
import static ai.hlsanalyzer.testutil.DrmMedia.playReadyObject;
import static ai.hlsanalyzer.testutil.DrmMedia.pssh;
import static ai.hlsanalyzer.testutil.DrmMedia.record;
import static ai.hlsanalyzer.testutil.DrmMedia.scheme;
import static ai.hlsanalyzer.testutil.DrmMedia.u32;
import static ai.hlsanalyzer.testutil.DrmMedia.varint;
import static ai.hlsanalyzer.testutil.DrmMedia.widevine;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.testutil.TimeLimit;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class DrmDataTest {

  private static final byte[] NOTHING = new byte[0];

  private static DrmData read(byte[] b) {
    try {
      return DrmData.read(b);
    } catch (DrmData.Unreadable e) {
      throw new AssertionError("it " + e.getMessage(), e);
    }
  }

  private static String problem(byte[] b) {
    return assertThrows(DrmData.Unreadable.class, () -> DrmData.read(b)).getMessage();
  }

  private static DrmKey drmKey(String attributes) {
    return DrmKey.of(new Key(AttributeList.parse(attributes), 7));
  }

  @Nested
  class Systems {

    @ParameterizedTest
    @CsvSource({"com.apple.streamingkeydelivery, FAIRPLAY", "com.microsoft.playready, PLAYREADY", "com.widevine, WIDEVINE",
        "urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed, WIDEVINE", "URN:UUID:EDEF8BA9-79D6-4ACE-A3C8-27DCD51D21ED, WIDEVINE",
        "urn:uuid:9a04f079-9840-4286-ab92-e65be0885f95, PLAYREADY", "urn:uuid:1077efec-c0b2-4d02-ace3-3c1e52e2fb4b, COMMON"})
    void keyFormatsOfDrmSystems(String format, DrmSystem system) {
      assertEquals(system, DrmSystem.byKeyFormat(format));
    }

    @ParameterizedTest
    @ValueSource(strings = {"identity", "", "urn:uuid:", "urn:uuid:00000000-0000-0000-0000-000000000000", "com.example.drm",
        "com.apple.streamingkeydelivery ", "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"})
    void otherKeyFormatsAreNone(String format) {
      assertNull(DrmSystem.byKeyFormat(format));
      assertNull(DrmSystem.byKeyFormat(null));
    }
  }

  @Nested
  class Pssh {

    @Test
    void versionOneListsTheKeysItself() {
      DrmData d = read(pssh(COMMON, NOTHING, KEY_A, KEY_B));
      assertEquals("W3C common", d.system());
      assertEquals(COMMON, d.systemId());
      assertEquals("pssh box, version 1", d.format());
      assertEquals(List.of(KEY_A, KEY_B), d.keyIds());
      assertNull(d.scheme());
      assertFalse(d.rotates());
    }

    @Test
    void versionZeroOfOtherSystemsHasNoReadableKeys() {
      DrmData d = read(pssh(FAIRPLAY, hex("0102030405")));
      assertEquals("FairPlay", d.system());
      assertEquals("pssh box, version 0", d.format());
      assertEquals(List.of(), d.keyIds());
    }

    @Test
    void unknownSystemIsNamedByItsId() {
      DrmData d = read(pssh("00112233-4455-6677-8899-aabbccddeeff", NOTHING, KEY_A));
      assertEquals("00112233-4455-6677-8899-aabbccddeeff", d.system());
      assertEquals("00112233-4455-6677-8899-aabbccddeeff", d.systemId());
      assertEquals(List.of(KEY_A), d.keyIds());
    }

    @Test
    void keysOfTheBoxAndOfItsDataAreListedOnce() {
      byte[] data = join(field(2, hex(KEY_B)), field(2, hex(KEY_A)), field(2, hex(KEY_C)));
      assertEquals(List.of(KEY_A, KEY_B, KEY_C), read(pssh(WIDEVINE, data, KEY_A, KEY_B)).keyIds());
    }

    @Test
    void emptyDataIsAllowed() {
      assertEquals(List.of(), read(pssh(WIDEVINE, NOTHING)).keyIds());
      assertEquals("PlayReady", read(pssh(PLAYREADY, NOTHING, KEY_A)).system());
    }

    @Test
    void onlyTheFirst256KeysAreKept() {
      String[] ids = new String[300];
      for (int i = 0; i < ids.length; i++) {
        ids[i] = String.format("%08x-0000-0000-0000-000000000000", i);
      }
      List<String> listed = read(pssh(COMMON, NOTHING, ids)).keyIds();
      assertEquals(256, listed.size());
      assertEquals(ids[255], listed.get(255));
      assertEquals(256, read(widevine("cenc", ids)).keyIds().size());
      assertEquals(256, read(playReadyObject(header("4.0.0.0", ("<KID>" + kid(KEY_A) + "</KID>").repeat(300)))).keyIds().size());
    }

    @Test
    void upTo64KilobytesAreRead() {
      assertEquals(64 * 1024, pssh(FAIRPLAY, new byte[64 * 1024 - 32]).length);
      assertEquals("FairPlay", read(pssh(FAIRPLAY, new byte[64 * 1024 - 32])).system());
      assertEquals("is longer than 64 KB", problem(pssh(FAIRPLAY, new byte[64 * 1024 - 31])));
    }

    @Test
    void wrongLengths() {
      byte[] good = pssh(COMMON, NOTHING, KEY_A);
      assertEquals("is a pssh box of 52 bytes, but has 51", problem(cut(good, 51)));
      assertEquals("is a pssh box of 52 bytes, but has 53", problem(cut(good, 53)));
      assertEquals("is a pssh box that ends too early", problem(box("pssh", u32(0), hex(WIDEVINE))));
      assertEquals("is a pssh box that announces 5 bytes of data, but has 4",
          problem(box("pssh", u32(0), hex(FAIRPLAY), u32(5), u32(0))));
      assertEquals("is a pssh box that announces 3 bytes of data, but has 4",
          problem(box("pssh", u32(0), hex(FAIRPLAY), u32(3), u32(0))));
    }

    /** 16 bytes for each key: these counts become 0, 16 and -16 bytes in 32 bits. */
    @ParameterizedTest
    @ValueSource(longs = {2, 0x10000000L, 0x10000001L, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFFL})
    void moreKeysThanTheBoxHas(long count) {
      assertEquals("is a pssh box that announces " + count + " key IDs, which don't fit into it",
          problem(box("pssh", u32(0x01000000), hex(COMMON), u32(count), hex(KEY_A), u32(0))));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1, 7, 8, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFFL})
    void absurdSizes(long size) {
      byte[] b = widevine("cbcs", KEY_A);
      assertTrue(problem(join(u32(size), cutFront(b, 4))).startsWith("is a pssh box of " + size + " bytes"));
    }

    @Test
    void otherBytesAreNeither() {
      assertEquals("is empty", problem(NOTHING));
      assertEquals("is neither a pssh box nor a PlayReady Object", problem(new byte[1]));
      assertEquals("is neither a pssh box nor a PlayReady Object", problem(box("moov", new byte[40])));
    }
  }

  private static byte[] cutFront(byte[] b, int from) {
    return java.util.Arrays.copyOfRange(b, from, b.length);
  }

  @Nested
  class Widevine {

    @Test
    void everythingItSays() {
      DrmData d = read(pssh(WIDEVINE, join(field(1, 1), field(2, hex(KEY_A)), field(2, hex(KEY_B)), field(3, ascii("example")),
          field(4, ascii("movie-1")), scheme("cbcs"))));
      assertEquals(new DrmData("Widevine", WIDEVINE, "pssh box, version 0", List.of(KEY_A, KEY_B), "cbcs", "example", "movie-1",
          null, false), d);
      assertEquals("cenc", read(widevine("cenc", KEY_A)).scheme());
    }

    /** Base64 as a packager writes it, not made with the helper of these tests. */
    @Test
    void aBoxFromAPackager() {
      DrmData d = drmKey("METHOD=SAMPLE-AES,KEYFORMAT=\"urn:uuid:" + WIDEVINE + "\",URI=\"data:text/plain;base64,"
          + "AAAAOHBzc2gAAAAA7e+LqXnWSs6jyCfc1R0h7QAAABgSEG0POlLBuE5/mi1cgOH3s0ZI88aJmwY=\"").data();
      assertEquals(List.of("6d0f3a52-c1b8-4e7f-9a2d-5c80e1f7b346"), d.keyIds());
      assertEquals("cbcs", d.scheme());
    }

    @Test
    void withoutASchemeItSaysNone() {
      assertNull(read(widevine(null, KEY_A)).scheme());
    }

    /** The field is a four-character code, or 0 when a packager writes what it didn't set. */
    @Test
    void aSchemeOfZeroIsNone() {
      assertNull(read(pssh(WIDEVINE, join(field(2, hex(KEY_A)), field(9, 0)))).scheme());
    }

    @Test
    void contentIdMayBeTextOrBinary() {
      assertEquals("Фильм 🎬", content("Фильм 🎬".getBytes(StandardCharsets.UTF_8)));
      assertEquals("0x00ff10", content(hex("00ff10")));
      assertEquals("0xc3", content(hex("c3")), "half a letter");
      assertEquals("0x410a", content(hex("410a")), "a line break would break the report");
    }

    /** RFC 3629: too long forms, halves of surrogate pairs and numbers above 0x10FFFF aren't UTF-8. */
    @ParameterizedTest
    @ValueSource(strings = {"e08080", "e0819f", "eda080", "edbfbf", "f0808080", "f08f8080", "f4908080"})
    void contentIdThatIsNotUtf8IsBinary(String bytes) {
      assertEquals("0x" + bytes, content(hex(bytes)));
    }

    private String content(byte[] id) {
      return read(pssh(WIDEVINE, field(4, id))).contentId();
    }

    @Test
    void providerInBinaryIsLeftOut() {
      assertNull(read(pssh(WIDEVINE, field(3, hex("ff00")))).provider());
    }

    /** crypto_period_index and grouped_license: the keys change, and these identifiers aren't those of the media. */
    @Test
    void keysThatRotate() {
      assertTrue(read(pssh(WIDEVINE, join(field(2, hex(KEY_A)), field(7, 12)))).rotates());
      assertTrue(read(pssh(WIDEVINE, join(field(2, hex(KEY_A)), field(8, hex("01"))))).rotates());
      assertFalse(read(pssh(WIDEVINE, join(field(2, hex(KEY_A)), field(10, 60), field(11, 0)))).rotates());
    }

    @Test
    void unknownFieldsAreSkipped() {
      byte[] fixed32 = join(varint(20 << 3 | 5), u32(1));
      byte[] fixed64 = join(varint(21 << 3 | 1), new byte[8]);
      DrmData d = read(pssh(WIDEVINE, join(fixed32, field(99, -1), fixed64, field(1000, ascii("x")), field(2, hex(KEY_A)))));
      assertEquals(List.of(KEY_A), d.keyIds());
    }

    @Test
    void keyIdsOfAnotherLengthAreNotGuessed() {
      assertEquals(List.of(), read(pssh(WIDEVINE, field(2, hex("a0a1a2a3")))).keyIds());
      assertEquals(List.of(), read(pssh(WIDEVINE, field(2, ascii("a0a1a2a3b0b1c0c1d0d1e0e1e2e3e4e5")))).keyIds());
    }

    @ParameterizedTest
    @CsvSource({"12, ends too early", "1210a0a1, ends too early", "48, ends too early", "48ff, ends too early",
        "12ffffffff7f, ends too early", "12ffffffffffffffffff01, ends too early", "a50100, ends too early",
        "0b, isn't a protocol buffer", "0f, isn't a protocol buffer", "48ffffffffffffffffffff01, isn't a protocol buffer"})
    void brokenData(String bytes, String problem) {
      assertEquals("has Widevine data that " + problem, problem(pssh(WIDEVINE, hex(bytes))));
    }
  }

  @Nested
  class PlayReady {

    private static final String URL = "<LA_URL>https://license.example.com/rights?a=1&amp;b=&quot;2&quot;</LA_URL>";

    @Test
    void headerOfVersion40() {
      DrmData d = read(playReadyObject(header("4.0.0.0", "<PROTECTINFO><KEYLEN>16</KEYLEN><ALGID>AESCTR</ALGID></PROTECTINFO><KID>"
          + kid(KEY_A) + "</KID><CHECKSUM>AAAAAAAAAAA=</CHECKSUM>" + URL)));
      assertEquals(new DrmData("PlayReady", PLAYREADY, "PlayReady Object, header 4.0.0.0", List.of(KEY_A), "cenc", null, null,
          "https://license.example.com/rights?a=1&b=\"2\"", false), d);
    }

    @Test
    void headerOfVersion41() {
      DrmData d = read(playReadyObject(header("4.1.0.0", "<PROTECTINFO><KID ALGID=\"AESCTR\" CHECKSUM=\"AAAAAAAAAAA=\" VALUE=\""
          + kid(KEY_A) + "\"></KID></PROTECTINFO>")));
      assertEquals("PlayReady Object, header 4.1.0.0", d.format());
      assertEquals(List.of(KEY_A), d.keyIds());
      assertEquals("cenc", d.scheme());
    }

    @ParameterizedTest
    @CsvSource({"4.2.0.0, AESCTR, cenc", "4.3.0.0, AESCTR, cenc", "4.3.0.0, AESCBC, cbcs", "4.2.0.0, COCKTAIL,"})
    void headersWithSeveralKeys(String version, String algorithm, String scheme) {
      DrmData d = read(playReadyObject(header(version, "<PROTECTINFO><KIDS><KID ALGID=\"" + algorithm + "\" VALUE=\"" + kid(KEY_A)
          + "\"></KID><KID ALGID='" + algorithm + "' VALUE='" + kid(KEY_B) + "'/></KIDS></PROTECTINFO>")));
      assertEquals("PlayReady Object, header " + version, d.format());
      assertEquals(List.of(KEY_A, KEY_B), d.keyIds());
      assertEquals(scheme, d.scheme());
    }

    /** The example in Microsoft's documentation: this Base64 is the GUID 334B5D3D-44F5-4F56-A410-E07CAAA7160E. */
    @Test
    void keyIdIsAWindowsGuid() {
      assertEquals(List.of("334b5d3d-44f5-4f56-a410-e07caaa7160e"),
          read(playReadyObject(header("4.0.0.0", "<KID>PV1LM/VEVk+kEOB8qqcWDg==</KID>"))).keyIds());
    }

    @Test
    void theAlgorithmIsOptional() {
      assertNull(read(playReadyObject(header("4.3.0.0", "<PROTECTINFO><KIDS><KID VALUE=\"" + kid(KEY_A)
          + "\"></KID></KIDS></PROTECTINFO>"))).scheme());
    }

    @Test
    void aHeaderWithoutKeysIsAllowed() {
      assertEquals(List.of(), read(playReadyObject(header("4.2.0.0", URL))).keyIds());
      assertEquals(List.of(), read(playReadyObject(header("4.2.0.0", "<PROTECTINFO><KIDS></KIDS></PROTECTINFO>"))).keyIds());
    }

    /** CUSTOMATTRIBUTES may hold any XML, so also elements whose names start like KID. */
    @Test
    void otherElementsAreNotKeys() {
      assertEquals(List.of(KEY_A), read(playReadyObject(header("4.0.0.0", "<KID>" + kid(KEY_A)
          + "</KID><CUSTOMATTRIBUTES><KIDNAME>video</KIDNAME></CUSTOMATTRIBUTES>"))).keyIds());
    }

    @Test
    void keysThatRotate() {
      assertTrue(read(playReadyObject(header("4.0.0.0", "<KID>" + kid(KEY_A) + "</KID><DECRYPTORSETUP>ONDEMAND</DECRYPTORSETUP>")))
          .rotates());
    }

    @Test
    void inAPsshBox() {
      DrmData zero = read(pssh(PLAYREADY, playReady("AESCBC", KEY_A)));
      assertEquals("pssh box, version 0, header 4.3.0.0", zero.format());
      assertEquals(List.of(KEY_A), zero.keyIds());
      DrmData one = read(pssh(PLAYREADY, playReady("AESCBC", KEY_A), KEY_A, KEY_B));
      assertTrue(one.format().startsWith("pssh box, version 1"), one.format());
      assertEquals(List.of(KEY_A, KEY_B), one.keyIds());
      assertEquals("cbcs", one.scheme());
    }

    /** Type 3 is an embedded license store. */
    @Test
    void otherRecordsAreSkipped() {
      byte[] xml = header("4.0.0.0", "<KID>" + kid(KEY_A) + "</KID>").getBytes(StandardCharsets.UTF_16LE);
      assertEquals(List.of(KEY_A), read(playReadyObject(record(3, new byte[7]), record(1, xml))).keyIds());
    }

    @Test
    void brokenObjects() {
      assertEquals("has a PlayReady Object without a header", problem(playReadyObject(record(3, new byte[7]))));
      assertEquals("has a PlayReady Object whose header isn't a WRMHEADER", problem(playReadyObject("<HEADER></HEADER>")));
      assertEquals("has a PlayReady Object that ends too early", problem(hex("0c000000 0100 0100 0300 4100")));
      assertEquals("has a PlayReady Object that ends too early", problem(hex("0a000000 ffff 0300 0000")));
      assertEquals("has a PlayReady Object with a wrong length", problem(pssh(PLAYREADY, cut(playReady("AESCTR", KEY_A), 200))));
      assertEquals("has a PlayReady Object with a wrong length", problem(pssh(PLAYREADY, new byte[1])));
    }

    @ParameterizedTest
    @ValueSource(strings = {"<KID></KID>", "<KID>AAAA</KID>", "<KID>not Base64!</KID>", "<KID>", "<KID VALUE=\"\"></KID>",
        "<KID>a0a1a2a3-b0b1-c0c1-d0d1-e0e1e2e3e4e5</KID>"})
    void keyIdsThatAreNoGuid(String kid) {
      assertEquals("has a PlayReady header with a KID that isn't a GUID in Base64",
          problem(playReadyObject(header("4.0.0.0", kid))));
    }
  }

  @Nested
  class KeyTags {

    private static final String WIDEVINE_FORMAT = "urn:uuid:" + WIDEVINE;

    private String problemOf(String format, String uri) {
      DrmKey k = drmKey(key("SAMPLE-AES", format, uri, ""));
      assertNull(k.data(), "data and problem exclude each other");
      return k.problem();
    }

    @Test
    void dataOfTheSystem() {
      DrmKey w = drmKey(key("SAMPLE-AES", WIDEVINE_FORMAT, data(widevine("cbcs", KEY_A)), ""));
      assertEquals(DrmSystem.WIDEVINE, w.system());
      assertEquals(List.of(KEY_A), w.data().keyIds());
      assertNull(w.problem());
      assertNull(w.keyId());
      assertEquals(7, w.key().line());
      for (byte[] b : List.of(playReady("AESCBC", KEY_B), pssh(PLAYREADY, playReady("AESCBC", KEY_B)))) {
        for (String format : List.of("com.microsoft.playready", "urn:uuid:" + PLAYREADY)) {
          assertEquals(List.of(KEY_B), drmKey(key("SAMPLE-AES", format, data(b), "")).data().keyIds());
        }
      }
    }

    @Test
    void dataOfAnotherSystemIsAProblem() {
      assertEquals("is for PlayReady, not for Widevine", problemOf(WIDEVINE_FORMAT, data(pssh(PLAYREADY, playReady("AESCBC", KEY_A)))));
      assertEquals("is for Widevine, not for PlayReady", problemOf("com.microsoft.playready", data(widevine("cbcs", KEY_A))));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"data:text/plain,AAAA | is a data: URI without ;base64, before its data",
        "data:text/plain;base64 | is a data: URI without ;base64, before its data",
        "data:text/plain;base64, | is empty", "data:text/plain;base64,A*AA | isn't valid Base64",
        "data:text/plain;base64,AAAAA | isn't valid Base64", "data:text/plain;base64,AA==AA | isn't valid Base64",
        "data:text/plain;base64,AAAA | is neither a pssh box nor a PlayReady Object"})
    void urisThatCannotBeRead(String uri, String problem) {
      assertEquals(problem, problemOf(WIDEVINE_FORMAT, uri));
    }

    /** The older format of Widevine has JSON in its URI, and other addresses are for the player to load. */
    @Test
    void otherUrisAreLeftAlone() {
      for (DrmKey k : List.of(drmKey(key("SAMPLE-AES", "com.widevine", "data:text/plain;base64,eyJhIjoxfQ==", "")),
          drmKey(key("SAMPLE-AES", "com.microsoft.playready", "https://example.com/object", "")),
          drmKey(key("SAMPLE-AES", "com.apple.streamingkeydelivery", "data:text/plain;base64,AAAA", "")),
          drmKey(key("SAMPLE-AES", "com.example.drm", "data:text/plain;base64,AAAA", "")),
          drmKey("METHOD=AES-128,URI=\"data:text/plain;base64,AAAA\""),
          drmKey("METHOD=SAMPLE-AES,KEYFORMAT=\"" + WIDEVINE_FORMAT + "\""), drmKey(""))) {
        assertNull(k.data(), k.toString());
        assertNull(k.problem(), k.toString());
      }
    }

    @Test
    void base64InItsVariants() {
      byte[] pssh = pssh(WIDEVINE, join(field(2, hex("fbefbefb-efbe-fbef-beff-ffffffffffff")), scheme("cbcs")));
      String text = base64(pssh);
      assertTrue(text.contains("+") && text.contains("/") && text.endsWith("="), text);
      for (String s : List.of(text, text.replace("=", ""), text.replace('+', '-').replace('/', '_'),
          text.substring(0, 20) + "\n " + text.substring(20), text.replace("+", "%2B").replace("/", "%2F").replace("=", "%3D"))) {
        assertEquals(read(pssh), drmKey(key("SAMPLE-AES", WIDEVINE_FORMAT, "DATA:text/plain;charset=UTF-16;BASE64," + s, "")).data(), s);
      }
    }

    /** RFC 3986 §2.1: "%2b" and "%2B" are the same. */
    @Test
    void percentEncodingInSmallLetters() {
      byte[] pssh = pssh(WIDEVINE, join(field(2, hex("fbefbefb-efbe-fbef-beff-ffffffffffff")), scheme("cbcs")));
      String uri = "data:text/plain;base64," + base64(pssh).replace("+", "%2b").replace("/", "%2f").replace("=", "%3d");
      DrmKey k = drmKey(key("SAMPLE-AES", WIDEVINE_FORMAT, uri, ""));
      assertNull(k.problem());
      assertEquals(read(pssh), k.data());
    }

    @ParameterizedTest
    @CsvSource({"0xA0A1A2A3B0B1C0C1D0D1E0E1E2E3E4E5, a0a1a2a3-b0b1-c0c1-d0d1-e0e1e2e3e4e5",
        "0Xa0a1a2a3b0b1c0c1d0d1e0e1e2e3e4e5, a0a1a2a3-b0b1-c0c1-d0d1-e0e1e2e3e4e5", "0xA0A1,", "A0A1A2A3B0B1C0C1D0D1E0E1E2E3E4E5FF,",
        "0xZ0A1A2A3B0B1C0C1D0D1E0E1E2E3E4E5,", "a0a1a2a3-b0b1-c0c1-d0d1-e0e1e2e3e4e5,"})
    void keyIdAttribute(String value, String id) {
      assertEquals(id, drmKey(key("SAMPLE-AES", WIDEVINE_FORMAT, "skd://x", "KEYID=" + value)).keyId());
    }
  }

  @Test
  void reportHidesCredentialsAndInternals() throws Exception {
    DrmData d = read(playReadyObject(header("4.0.0.0", "<KID>" + kid(KEY_A)
        + "</KID><LA_URL>https://license.example.com/rights?token=abcdefghijklmnop1234567890</LA_URL>")));
    assertFalse(d.redacted().licenseUrl().contains("abcdefghijklmnop"), d.redacted().licenseUrl());
    assertTrue(d.redacted().licenseUrl().startsWith("https://license.example.com/rights"), d.redacted().licenseUrl());
    String json = new ObjectMapper().writeValueAsString(d);
    assertTrue(json.contains("\"keyIds\":[\"" + KEY_A + "\"]"), json);
    assertFalse(json.contains("rotates") || json.contains("null"), json);
  }

  // ---------------------------------------------------------------- robustness

  /** Whatever the bytes are, there is an answer or a reason, and soon. */
  static void answersOrRefuses(byte[] b) {
    long start = System.nanoTime();
    try {
      DrmData d = DrmData.read(b);
      assertNotNull(d.system());
      assertTrue(d.keyIds().size() <= 256);
      d.keyIds().forEach(id -> assertTrue(id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"), id));
    } catch (DrmData.Unreadable e) {
      assertFalse(e.getMessage().isBlank());
    }
    long millis = (System.nanoTime() - start) / 1_000_000;
    assertTrue(millis < TimeLimit.millis(1000), millis + " ms for " + b.length + " bytes");
  }

  private static List<byte[]> samples() {
    return List.of(widevine("cbcs", KEY_A, KEY_B), pssh(COMMON, NOTHING, KEY_A, KEY_B),
        pssh(WIDEVINE, join(field(2, hex(KEY_A)), field(3, ascii("example")), field(4, ascii("movie")), field(7, 300)), KEY_B),
        playReady("AESCBC", KEY_A, KEY_B), pssh(PLAYREADY, playReady("AESCTR", KEY_A), KEY_A),
        playReadyObject(header("4.0.0.0", "<KID>" + kid(KEY_A) + "</KID><LA_URL>https://example.com/&amp;</LA_URL>")));
  }

  @Nested
  class Robustness {

    @Test
    void everyCutIsUnreadable() {
      for (byte[] b : samples()) {
        read(b);
        for (int n = 0; n < b.length; n++) {
          problem(cut(b, n));
        }
      }
    }

    /** Cut inside of a box whose own size is right again, so that the data itself ends too early. */
    @Test
    void cutDataInACompleteBox() {
      byte[] data = join(field(2, hex(KEY_A)), field(3, ascii("example")), scheme("cbcs"));
      byte[] object = playReady("AESCBC", KEY_A);
      for (int n = 0; n < data.length; n++) {
        answersOrRefuses(pssh(WIDEVINE, cut(data, n)));
      }
      for (int n = 1; n < object.length; n++) {
        problem(pssh(PLAYREADY, cut(object, n)));
      }
      for (int n = 0; n < object.length - 10; n++) {
        answersOrRefuses(playReadyObject(record(1, cut(cutFront(object, 10), n))));
      }
    }

    @Test
    void changedBytes() {
      Random random = new Random(20261220);
      for (byte[] sample : samples()) {
        for (int i = 0; i < 5000; i++) {
          byte[] b = sample.clone();
          for (int k = random.nextInt(4); k >= 0; k--) {
            b[random.nextInt(b.length)] = (byte) random.nextInt(256);
          }
          answersOrRefuses(b);
        }
      }
    }

    @Test
    void randomProtocolBuffers() {
      Random random = new Random(7);
      for (int i = 0; i < 5000; i++) {
        byte[] data = new byte[random.nextInt(60)];
        random.nextBytes(data);
        answersOrRefuses(pssh(WIDEVINE, data));
      }
    }

    @Test
    void randomUris() {
      Random random = new Random(11);
      String letters = "data:;base64,AZaz09+/=%-_ \t\"<>é";
      for (int i = 0; i < 5000; i++) {
        StringBuilder s = new StringBuilder(random.nextBoolean() ? "data:;base64," : "");
        for (int n = random.nextInt(40); n > 0; n--) {
          s.append(letters.charAt(random.nextInt(letters.length())));
        }
        for (String format : List.of("urn:uuid:" + WIDEVINE, "com.microsoft.playready", "com.widevine")) {
          DrmKey k = drmKey(key("SAMPLE-AES", format, s.toString(), "KEYID=" + s));
          assertTrue(k.data() == null || k.problem() == null);
        }
      }
    }

    /** As large as it may be, with what takes longest to read. */
    @Test
    void largestData() {
      List<byte[]> all = new ArrayList<>();
      int room = 60_000;
      for (String part : List.of("<KIDS", "<KID ", "<KIDS>", "<KID VALUE=", "&amp;", "<LA_URL>", " VALUE=\"", "</KID>")) {
        all.add(playReadyObject("<WRMHEADER " + part.repeat(room / 2 / part.length())));
      }
      for (String part : List.of("0a00", "0000", "0800", "1200", "2200", "7aff")) {
        all.add(pssh(WIDEVINE, hex(part.repeat(room / 2))));
      }
      all.add(pssh(WIDEVINE, field(4, new byte[room])));
      all.add(pssh(WIDEVINE, hex("1210" + "00".repeat(16)).length == 18 ? hex(("1210" + "00".repeat(16)).repeat(room / 18)) : NOTHING));
      byte[] records = new byte[room];
      all.add(join(u32(Integer.reverseBytes(room + 6)), hex("ffff"), records));
      all.forEach(DrmDataTest::answersOrRefuses);
    }
  }

  @Test
  void numbersAndIdentifiers() {
    assertEquals(0xFFFFFFFFL, Bytes.u32(hex("ffffffff"), 0));
    assertEquals(0x80000000L, Bytes.u32le(hex("00000080"), 0));
    assertEquals("a?b?", Bytes.fourCc(hex("61006280"), 0));
    assertArrayEquals(hex("00ff7f"), Bytes.hex("00Ff7f"));
    assertNull(Bytes.hex("0"));
    assertNull(Bytes.hex("0g"));
    assertArrayEquals(NOTHING, Bytes.base64(""));
    assertArrayEquals(new byte[] {0}, Bytes.base64("AA"));
  }

  /** Version 1 of the box lists keys itself. The header inside can name more, and has its own version. */
  @Test
  void keysOfTheBoxAndOfTheHeaderAreBothKept() throws DrmData.Unreadable {
    DrmData d = DrmData.read(pssh(DrmSystem.PLAYREADY.id(), playReady("AESCBC", KEY_A, KEY_B), KEY_A));
    assertEquals(java.util.List.of(KEY_A, KEY_B), d.keyIds());
    assertTrue(d.format().startsWith("pssh box, version 1, header 4."), d.format());
  }
}
