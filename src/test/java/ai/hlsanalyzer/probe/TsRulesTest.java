package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.DrmMedia.join;
import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Transport.AUDIO;
import static ai.hlsanalyzer.testutil.Transport.CLOCK;
import static ai.hlsanalyzer.testutil.Transport.DISCONTINUITY;
import static ai.hlsanalyzer.testutil.Transport.MAP;
import static ai.hlsanalyzer.testutil.Transport.VIDEO;
import static ai.hlsanalyzer.testutil.Transport.program;
import static ai.hlsanalyzer.testutil.Transport.stream;
import static ai.hlsanalyzer.testutil.Transport.valid;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.CaptionMedia;
import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.Transport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The structure of MPEG-TS: each rule with a segment that breaks it, and with valid ones that look similar. */
class TsRulesTest {

  private static List<Finding> check(Transport t) {
    return TsRules.check(t.bytes(), "s");
  }

  private static void clean(Transport t) {
    clean(t.bytes());
  }

  private static void clean(byte[] b) {
    List<Finding> found = TsRules.check(b, "s");
    assertEquals(List.of(), codes(found), describe(found));
  }

  private static void only(Transport t, Severity severity, String code, String says) {
    only(t.bytes(), severity, code, says);
  }

  private static void only(byte[] b, Severity severity, String code, String says) {
    List<Finding> found = TsRules.check(b, "s");
    assertEquals(List.of(code), codes(found), describe(found));
    assertEquals(severity, found.get(0).severity());
    assertTrue(found.get(0).message().contains(says), found.get(0).message());
  }

  @Test
  void validSegments() {
    clean(valid());
    clean(Fixtures.bytes("media/seg0.ts"));
    clean(Fixtures.bytes("media/sdt-first.ts"));
    clean(CaptionMedia.ts(false, CaptionMedia.plain(false), CaptionMedia.plain(false)));
  }

  @Nested
  class Packets {

    @Test
    void cutOff() {
      byte[] b = valid().bytes();
      only(Arrays.copyOf(b, b.length - 1), Severity.WARNING, "TS_CUT_OFF", (b.length - 1) + " bytes");
      only(join(b, new byte[] {0x47}), Severity.WARNING, "TS_CUT_OFF", "multiple of 188");
    }

    @Test
    void somethingElseInTheMiddle() {
      byte[] b = valid().bytes();
      byte[] inserted = join(Arrays.copyOf(b, 6 * 188), new byte[10], Arrays.copyOfRange(b, 6 * 188, b.length));
      only(inserted, Severity.ERROR, "TS_SYNC_LOST", "After 1128 of " + inserted.length + " bytes");
      only(join(b, new byte[188]), Severity.ERROR, "TS_SYNC_LOST", "0x47");
    }

    /** What comes behind that place isn't known, so it can't be missing. */
    @Test
    void somethingElseBeforeTheSound() {
      byte[] b = program().media(VIDEO, 9000, CLOCK, 5).bytes();
      only(join(b, new byte[10], valid().bytes()), Severity.ERROR, "TS_SYNC_LOST", "After " + b.length);
    }

    @Test
    void lost() {
      only(valid().lose(VIDEO, 1).media(VIDEO, 15_000, 0, 2), Severity.WARNING, "TS_PACKETS_LOST", "in 1 place(s)");
      only(valid().lose(VIDEO, 5).media(VIDEO, 15_000, 0, 2).lose(AUDIO, 3).media(AUDIO, 12_000, 0, 1), Severity.WARNING, "TS_PACKETS_LOST", "in 2 place(s)");
    }

    /** ISO/IEC 13818-1 §2.4.3.3: a packet may be sent twice, but not three times. */
    @Test
    void sentTwice() {
      clean(valid().again().media(VIDEO, 15_000, 0, 2));
      clean(valid().again().media(VIDEO, 15_000, 0, 1).again().media(VIDEO, 18_000, 0, 1));
      only(valid().again().again().media(VIDEO, 15_000, 0, 1), Severity.WARNING, "TS_PACKETS_LOST", "in 1 place(s)");
    }

    @Test
    void moreThan16() {
      clean(program().media(VIDEO, 0, CLOCK, 40).media(AUDIO, 0, 0, 33));
    }

    @Test
    void announcedDiscontinuity() {
      clean(valid().lose(VIDEO, 5).media(VIDEO, 15_000, DISCONTINUITY, 2));
    }

    /** The jump may be in a packet that only has an adaptation field, and the packets after it count on from there. */
    @Test
    void announcedDiscontinuityWithoutPayload() {
      clean(valid().lose(VIDEO, 5).idle(VIDEO, DISCONTINUITY).media(VIDEO, 15_000, 0, 2));
    }

    /** They don't count. */
    @Test
    void packetsWithoutPayload() {
      clean(valid().idle(VIDEO, CLOCK).idle(VIDEO, CLOCK).media(VIDEO, 15_000, 0, 2).idle(AUDIO, 0).media(AUDIO, 12_000, 0, 1));
    }

    @Test
    void nullPackets() {
      clean(valid().nothing().nothing().media(VIDEO, 15_000, 0, 1).nothing());
    }

    /** Only the audio and video matter to viewers. */
    @Test
    void lostInOtherStreams() {
      clean(new Transport().pat(MAP).pmt(MAP, VIDEO, stream(0x1B, VIDEO), stream(0x15, 0x102)).media(VIDEO, 0, CLOCK, 2)
          .frame(0x102, 0xBD, CaptionMedia.time(2, 0), 0, 1).lose(0x102, 3).frame(0x102, 0xBD, CaptionMedia.time(2, 90), 0, 1).lose(0, 2).pat(MAP));
    }

    @Test
    void damaged() {
      byte[] b = valid().bytes();
      b[3 * 188 + 1] |= (byte) 0x80; // in the middle of the first picture
      only(b, Severity.ERROR, "TS_PACKETS_DAMAGED", "1 packet(s)");
    }

    @Test
    void damagedAtTheEnd() {
      byte[] b = valid().bytes();
      b[b.length - 187] |= (byte) 0x80;
      only(b, Severity.ERROR, "TS_PACKETS_DAMAGED", "transport_error_indicator");
    }

    @Test
    void scrambled() {
      byte[] b = valid().bytes();
      for (int at = 2 * 188; at < b.length; at += 188) {
        b[at + 3] |= (byte) 0x80;
      }
      only(b, Severity.ERROR, "TS_SCRAMBLED", "transport_scrambling_control");
      byte[] other = valid().frame(0x300, 0x40, new byte[0], 0, 1).bytes();
      other[other.length - 185] |= (byte) 0x80;
      clean(other); // nobody plays that
    }
  }

  @Nested
  class Tables {

    @Test
    void checksums() {
      byte[] b = valid().bytes();
      byte[] pat = b.clone();
      pat[5 + 8] ^= 1; // the program number
      only(pat, Severity.WARNING, "TS_TABLE_CRC_WRONG", "checksum of the PAT is wrong");
      byte[] both = pat.clone();
      both[188 + 5 + 5] ^= 2; // the version
      only(both, Severity.WARNING, "TS_TABLE_CRC_WRONG", "checksum of the PAT and the PMT is wrong");
    }

    @Test
    void severalPrograms() {
      Transport t = new Transport().pat(MAP, 0x1100).pmt(MAP, VIDEO, stream(0x1B, VIDEO)).media(VIDEO, 0, CLOCK, 1);
      only(t, Severity.ERROR, "TS_SEVERAL_PROGRAMS", "lists 2 programs");
    }

    /** Program 0 isn't one: it says where the network information is. */
    @Test
    void networkInformation() {
      byte[] pat = DrmMedia.checked(DrmMedia.hex("00 B011 0001 C1 00 00 0000 E010 0001 F000"));
      clean(new Transport().section(0, pat).pmt(MAP, VIDEO, stream(0x1B, VIDEO)).media(VIDEO, 0, CLOCK, 1));
    }

    @Test
    void noMap() {
      only(new Transport().pat(MAP).media(VIDEO, 0, CLOCK, 2), Severity.ERROR, "TS_NO_PMT", "a PAT but no PMT");
      only(new Transport().pat(MAP).pmt(0x1200, VIDEO, stream(0x1B, VIDEO)).media(VIDEO, 0, CLOCK, 2), Severity.ERROR, "TS_NO_PMT", "no PMT");
    }

    private final byte[] large = Transport.map(VIDEO, join(DrmMedia.hex("05 C8"), new byte[200]), stream(0x1B, VIDEO), stream(0x0F, AUDIO));

    @Test
    void aMapInTwoPackets() {
      clean(new Transport().pat(MAP).section(MAP, large).media(VIDEO, 0, CLOCK, 1).media(AUDIO, 0, 0, 1));
      byte[] wrong = large.clone();
      wrong[100] ^= 1;
      only(new Transport().pat(MAP).section(MAP, wrong).media(VIDEO, 0, CLOCK, 1).media(AUDIO, 0, 0, 1), Severity.WARNING, "TS_TABLE_CRC_WRONG", "PMT");
    }

    /** ISO/IEC 13818-1 §2.4.4.1: the pointer says how much still belongs to the table before the one that starts here. */
    @Test
    void aMapWhoseEndIsBeforeAnotherTable() {
      int rest = large.length - 183;
      byte[] first = join(new byte[1], Arrays.copyOf(large, 183));
      byte[] second = Arrays.copyOf(join(new byte[] {(byte) rest}, Arrays.copyOfRange(large, 183, large.length), Transport.map(VIDEO, new byte[0],
          stream(0x1B, VIDEO), stream(0x0F, AUDIO))), 184);
      clean(new Transport().pat(MAP).packet(MAP, true, first).packet(MAP, true, second).media(VIDEO, 0, CLOCK, 1).media(AUDIO, 0, 0, 1));
      clean(new Transport().pat(MAP).packet(MAP, true, first).packet(MAP, true, Arrays.copyOf(join(new byte[] {(byte) rest}, Arrays.copyOfRange(large, 183,
          large.length), new byte[] {(byte) 0xFF}), 184)).media(VIDEO, 0, CLOCK, 1).media(AUDIO, 0, 0, 1));
    }

    @Test
    void repeatedTables() {
      clean(valid().pat(MAP).pmt(MAP, VIDEO, stream(0x1B, VIDEO), stream(0x0F, AUDIO)).media(VIDEO, 15_000, 0, 1));
    }

    @Test
    void announcedButNotThere() {
      only(program().media(VIDEO, 0, CLOCK, 2), Severity.WARNING, "TS_STREAM_EMPTY", "announces audio");
      only(new Transport().pat(MAP).pmt(MAP, VIDEO, stream(0x1B, VIDEO), stream(0x15, 0x102), stream(0x06, 0x103), stream(0x86, 0x104)).media(VIDEO, 0, 0, 1)
          .idle(VIDEO, 0), Severity.WARNING, "TS_NO_CLOCK", "0x0100");
      clean(new Transport().pat(MAP).pmt(MAP, VIDEO, stream(0x1B, VIDEO), stream(0x15, 0x102), stream(0x06, 0x103), stream(0x86, 0x104))
          .media(VIDEO, 0, CLOCK, 1)); // metadata, subtitles and splices come now and then
    }

    @Test
    void thereButNotAnnounced() {
      only(valid().media(0x200, 0, 0, 1), Severity.WARNING, "TS_STREAM_NOT_ANNOUNCED", "1 audio or video stream(s)");
      clean(valid().section(0x11, new byte[30]).section(0x12, new byte[30])); // names of the service and its programs
      clean(new Transport().pat(MAP).pmt(MAP, VIDEO, stream(0x1B, VIDEO), stream(0x15, 0x102)).media(VIDEO, 0, CLOCK, 1)
          .frame(0x102, 0xBD, CaptionMedia.time(2, 0), 0, 1)); // ID3
    }
  }

  @Nested
  class Times {

    private static final long LAST = (1L << 33) - 1;

    @Test
    void backwards() {
      only(valid().media(VIDEO, 9000, 0, 1), Severity.WARNING, "TS_TIMESTAMPS_BACKWARDS", "go back 1 time(s) inside the segment, by up to 0.033s");
      only(valid().media(AUDIO, 0, 0, 1).media(AUDIO, 12_000, 0, 1), Severity.WARNING, "TS_TIMESTAMPS_BACKWARDS", "0.100s");
    }

    /** B pictures are decoded in another order than they are shown. */
    @Test
    void reorderedPictures() {
      clean(program().media(AUDIO, 0, 0, 1).media(VIDEO, 9000, CLOCK, 1).reordered(VIDEO, 21_000, 12_000, 1).media(VIDEO, 15_000, 0, 1).media(VIDEO, 18_000, 0, 1));
      only(program().media(AUDIO, 0, 0, 1).media(VIDEO, 9000, CLOCK, 1).reordered(VIDEO, 21_000, 6000, 1), Severity.WARNING, "TS_TIMESTAMPS_BACKWARDS", "0.033s");
    }

    @Test
    void theClockStartsAgain() {
      clean(program().media(AUDIO, LAST - 100, 0, 1).media(AUDIO, 1800, 0, 1).media(VIDEO, LAST, CLOCK, 1).media(VIDEO, 2999, 0, 1));
      only(program().media(AUDIO, 0, 0, 1).media(VIDEO, 2999, CLOCK, 1).media(VIDEO, LAST, 0, 1), Severity.WARNING, "TS_TIMESTAMPS_BACKWARDS", "0.033s");
    }

    @Test
    void theSameTimeTwiceOrNoTime() {
      clean(valid().media(VIDEO, 12_000, 0, 1).frame(VIDEO, 0xE0, new byte[0], 0, 1).media(VIDEO, 15_000, 0, 1));
    }

    @ParameterizedTest
    @ValueSource(ints = {VIDEO, 0x1FFF, 0x50})
    void noClock(int pid) {
      Transport t = new Transport().pat(MAP).pmt(MAP, pid, stream(0x1B, VIDEO)).media(VIDEO, 0, 0, 2);
      only(t, Severity.WARNING, "TS_NO_CLOCK", pid == 0x1FFF ? "(PCR). TVs" : String.format("(0x%04X)", pid));
    }

    @Test
    void aClockWithPacketsOfItsOwn() {
      clean(new Transport().pat(MAP).pmt(MAP, 0x50, stream(0x1B, VIDEO)).idle(0x50, CLOCK).media(VIDEO, 0, 0, 2));
      only(new Transport().pat(MAP).pmt(MAP, 0x50, stream(0x1B, VIDEO)).media(VIDEO, 0, CLOCK, 2), Severity.WARNING, "TS_NO_CLOCK", "(0x0050)");
    }

    @Test
    void nothingToPlay() {
      List<Finding> found = check(new Transport().pat(MAP).pmt(MAP, 0x102, stream(0x15, 0x102)));
      assertEquals(List.of(), codes(found), describe(found));
    }
  }
}
