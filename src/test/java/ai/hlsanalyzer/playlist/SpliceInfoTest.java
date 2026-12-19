package ai.hlsanalyzer.playlist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Splices;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SpliceInfoTest {

  /** Samples that the SCTE 35 standard prints, with their real checksums. */
  static final String SIGNAL = "0xFC3034000000000000FFFFF00506FE72BD0050001E021C435545494800008E7FCF0001A599B00808000000002CA0A1"
      + "8A3402009AC9D17E";
  static final String INSERT = "0xFC302F000000000000FFFFF014054800008F7FEFFE7369C02EFE0052CCF500000000000A00084355454900000135"
      + "62DBA30A";
  /** RFC 8216bis §9.10. Its checksums are zero. */
  static final String OUT = "0xFC002F000000000000FF000014056FFFFFF000E081622DCAFF000052636200000000000A0008029896F50000008700000000";
  static final String IN = "0xFC002A000000000000FF00000F056FFFFFF000408162802E6100000000000A0008029896F50000008700000000";

  @Test
  void theSamplesOfTheStandards() {
    assertEquals(new SpliceInfo(6, true, false, false, List.of(0x4800008EL), List.of(), List.of(27_630_000 / 90_000d)),
        SpliceInfo.parse(SIGNAL));
    assertEquals(new SpliceInfo(5, true, false, false, List.of(0x4800008FL), List.of(), List.of(5_426_421 / 90_000d)),
        SpliceInfo.parse(INSERT));
    assertEquals(new SpliceInfo(5, false, false, false, List.of(0x6FFFFFF0L), List.of(), List.of(5_399_394 / 90_000d)),
        SpliceInfo.parse(OUT));
    assertEquals(new SpliceInfo(5, false, false, false, List.of(), List.of(0x6FFFFFF0L), List.of()), SpliceInfo.parse(IN));
  }

  @Test
  void lowerCaseDigits() {
    assertEquals(SpliceInfo.parse(INSERT), SpliceInfo.parse(INSERT.toLowerCase()));
    assertEquals(SpliceInfo.parse(INSERT), SpliceInfo.parse(INSERT.replace("0x", "0X")));
  }

  @Test
  void oneChangedBitBreaksTheChecksum() {
    byte[] b = HexFormat.of().parseHex(INSERT.substring(2));
    b[6] ^= 1; // pts_adjustment
    assertFalse(SpliceInfo.parse("0x" + HexFormat.of().formatHex(b)).checksumOk());
  }

  @ParameterizedTest
  @CsvSource({"0x22,true,false", "0x23,false,true", "0x30,true,false", "0x31,false,true", "0x34,true,false", "0x3F,false,true",
      "0x46,true,false", "0x47,false,true", "0x10,false,false", "0x11,false,false", "0x21,false,false", "0x40,false,false",
      "0x51,false,false", "0x00,false,false", "0xFF,false,false"})
  void whichSegmentationTypesStartOrEndAnAdBreak(String type, boolean out, boolean in) {
    SpliceInfo s = SpliceInfo.parse(Splices.signal(Splices.segmentation(1, Integer.decode(type), null)));
    assertEquals(out ? List.of(1L) : List.of(), s.starts());
    assertEquals(in ? List.of(1L) : List.of(), s.ends());
    assertTrue(s.checksumOk());
    assertEquals(List.of(), s.durations());
  }

  @Test
  void oneMessageCanEndAnAdAndStartTheNext() {
    SpliceInfo s = SpliceInfo.parse(Splices.signal(Splices.segmentation(1, 0x31, null), Splices.segmentation(2, 0x30, 15.0)));
    assertEquals(List.of(1L), s.ends());
    assertEquals(List.of(2L), s.starts());
    assertEquals(List.of(15.0), s.durations());
  }

  @Test
  void descriptorsOfOthersAreSkipped() {
    SpliceInfo s = SpliceInfo.parse(Splices.signal("0204" + "41424344", "0100", "0203" + "435545", Splices.segmentation(7, 0x35, null)));
    assertEquals(List.of(7L), s.ends());
  }

  @Test
  void componentsInsteadOfTheWholeProgram() {
    // two components, each with its own time; then the duration
    String insert = "00000009" + "7F" + "AF" + "02" + "01FE00000001" + "027F" + "FE0000" + "8CA0" + "00000000";
    assertEquals(List.of(0.4), SpliceInfo.parse(Splices.message(5, insert, "")).durations());
    // one component in the descriptor
    String descriptor = "0218" + "43554549" + "00000009" + "7F" + "7F" + "01" + "01FE00000000" + "0000015F90" + "0000" + "300101";
    assertThrows(IllegalArgumentException.class, () -> SpliceInfo.parse(Splices.signal(descriptor)));
    assertEquals(List.of(1.0), SpliceInfo.parse(Splices.signal(descriptor.replaceFirst("0218", "021B"))).durations());
  }

  @Test
  void canceledMessages() {
    assertTrue(SpliceInfo.parse(Splices.cancel(1)).canceled());
    assertTrue(SpliceInfo.parse(Splices.signal("0209" + "43554549" + "00000001" + "FF")).canceled());
    assertFalse(SpliceInfo.parse(Splices.signal("0209" + "43554549" + "00000001" + "FF", Splices.segmentation(2, 0x30, null)))
        .canceled());
    assertFalse(SpliceInfo.parse(Splices.signal()).canceled());
  }

  @Test
  void oldEncodersDoNotCountTheLengthOfTheCommand() {
    String unknown = INSERT.substring(2, INSERT.length() - 8).replace("FFFFF01405", "FFFFFFFF05");
    assertEquals(SpliceInfo.parse(INSERT), SpliceInfo.parse(Splices.withChecksum(unknown)));
    assertEquals(List.of(), SpliceInfo.parse(Splices.withChecksum("FC3011" + "00".repeat(7) + "FFFFFF" + "07" + "0000")).starts());
  }

  @Test
  void otherCommandsAndEncryptedOnes() {
    assertEquals(new SpliceInfo(0, true, false, false, List.of(), List.of(), List.of()),
        SpliceInfo.parse(Splices.message(0, "", "")));
    assertEquals(0xFF, SpliceInfo.parse(Splices.message(0xFF, "435545490102", "")).command());
    String encrypted = "FC3018" + "00" + "8200000000" + "00" + "FFF005" + "A1B2C3D4E5F6A7B8C9DA";
    SpliceInfo s = SpliceInfo.parse(Splices.withChecksum(encrypted));
    assertTrue(s.encrypted() && s.checksumOk());
    assertEquals(List.of(), s.starts());
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "/DAvAAAAAAAA///wFAVIAACPf+/+c2nALv4AUsz1AAAAAAAKAAhDVUVJAAABNWLbowo= | Base64",
      "FC302F | not a hexadecimal number", "0x | not a hexadecimal number", "0xFC3G | not a hexadecimal number",
      "0xFC302 | odd number of digits", "0x00 | does not start with FC", "0xFC | ends too early", "0xFC30 | ends too early",
      "0xFC3000 | has 3 bytes, but its header says 3", "0xFC302F00 | has 4 bytes, but its header says 50"})
  void whatIsWrong(String value, String reason) {
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> SpliceInfo.parse(value));
    if (value.equals("0xFC3000")) { // the length is right, but nothing is in it
      assertTrue(e.getMessage().contains("too short"), e.getMessage());
    } else {
      assertTrue(e.getMessage().contains(reason), e.getMessage());
    }
  }

  @Test
  void theExampleOfTheFirstEditionLacksAByte() { // RFC 8216 §8.10; the second edition corrects it
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> SpliceInfo.parse("0xFC002F0000000000FF00001"
        + "4056FFFFFF000E011622DCAFF000052636200000000000A0008029896F50000008700000000"));
    assertEquals("it has 49 bytes, but its header says 50", e.getMessage());
  }

  @Test
  void wrongLengthsInside() {
    String command = INSERT.substring(2, INSERT.length() - 8);
    assertTrue(assertThrows(IllegalArgumentException.class, () -> SpliceInfo.parse(Splices.withChecksum(
        command.replace("F01405", "F01305")))).getMessage().contains("its command has 20 bytes, but the header says 19"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> SpliceInfo.parse(Splices.withChecksum(
        command.replace("000A0008", "000B0008")))).getMessage().contains("last descriptor"));
    assertTrue(assertThrows(IllegalArgumentException.class, () -> SpliceInfo.parse(Splices.withChecksum(
        command.replace("000A0008", "000A0009")))).getMessage().contains("last descriptor"));
  }

  @ParameterizedTest
  @ValueSource(ints = {3, 8196, 1_000_000})
  void longValuesEndQuickly(int digits) {
    assertThrows(IllegalArgumentException.class, () -> SpliceInfo.parse("0xF" + "C".repeat(digits - 1)));
  }

  @Test
  void theLongestMessage() {
    assertEquals(0xFF, SpliceInfo.parse(Splices.message(0xFF, "00".repeat(0xFFF - 17), "")).command());
    assertEquals("it is longer than a message can be", assertThrows(IllegalArgumentException.class,
        () -> SpliceInfo.parse("0xFC" + "00".repeat(0xFFF + 3))).getMessage());
  }

  @Test
  void anyNumberOfComponents() {
    for (int n = 0; n < 256; n++) {
      String timed = "00000009" + "7F" + "AF" + String.format("%02X", n) + "01FE00000000".repeat(n) + "FE0000" + "8CA0" + "00000000";
      assertEquals(List.of(0.4), SpliceInfo.parse(Splices.message(5, timed, "")).durations(), n + " components");
      String immediate = "00000009" + "7F" + "BF" + String.format("%02X", n) + "01".repeat(n) + "FE0000" + "8CA0" + "00000000";
      assertEquals(List.of(0.4), SpliceInfo.parse(Splices.message(5, immediate, "")).durations(), n + " components");
    }
  }

  @Test
  void onlyTheRealLengthOfADescriptorIsRead() {
    String body = Splices.segmentation(9, 0x30, 15.0).substring(4);
    int real = body.length() / 2;
    for (int n = 0; n < 256; n++) {
      String value = Splices.signal(String.format("02%02X", n) + body);
      if (n == real) {
        assertEquals(List.of(9L), SpliceInfo.parse(value).starts());
      } else {
        String reason = assertThrows(IllegalArgumentException.class, () -> SpliceInfo.parse(value), n + " bytes").getMessage();
        assertTrue(reason.startsWith("it ends "), reason);
      }
    }
  }

  @Test
  void anyBytesEitherMakeAMessageOrAnExplanation() {
    Random r = new Random(1);
    String[] seeds = {SIGNAL, INSERT, OUT, IN, Splices.signal(Splices.segmentation(1, 0x31, 5.0), Splices.segmentation(2, 0x30, null))};
    int readable = 0;
    for (int i = 0; i < 200_000; i++) {
      byte[] b = HexFormat.of().parseHex(seeds[r.nextInt(seeds.length)].substring(2));
      for (int k = r.nextInt(4); k >= 0; k--) {
        b[r.nextInt(b.length)] = (byte) r.nextInt(256);
      }
      try {
        SpliceInfo.parse("0x" + HexFormat.of().formatHex(b));
        readable++;
      } catch (IllegalArgumentException e) {
        assertTrue(e.getMessage().startsWith("it") && !e.getMessage().contains("null"), e.getMessage());
      }
    }
    assertTrue(readable > 10_000, readable + " readable");
  }
}
