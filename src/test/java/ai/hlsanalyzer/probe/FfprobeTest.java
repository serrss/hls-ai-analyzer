package ai.hlsanalyzer.probe;

import static ai.hlsanalyzer.testutil.FfprobeSupport.assumeFfprobe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.FakeProgram;
import ai.hlsanalyzer.testutil.FfprobeSupport;
import ai.hlsanalyzer.testutil.Fixtures;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class FfprobeTest {

  @Nested
  class Parse {

    @Test
    void parsesFormatAndStreams() throws Exception {
      ProbeResult r = Ffprobe.parse("""
          {"streams":[
            {"codec_type":"video","codec_name":"h264","profile":"High","width":1280,"height":720,
             "avg_frame_rate":"25/1"},
            {"codec_type":"audio","codec_name":"aac","profile":"LC","channels":2,"sample_rate":"48000"}],
           "format":{"format_name":"mpegts","duration":"6.006000","start_time":"1.400000"}}""");
      assertEquals("mpegts", r.formatName());
      assertEquals(6.006, r.duration(), 1e-9);
      assertEquals(1.4, r.startTime(), 1e-9);
      assertEquals(2, r.streams().size());
      ProbeResult.StreamInfo v = r.ofType("video").get(0);
      assertEquals(new ProbeResult.StreamInfo("video", "h264", "High", 1280, 720, "25/1", null, null), v);
      ProbeResult.StreamInfo a = r.ofType("audio").get(0);
      assertEquals(2, a.channels());
      assertEquals(48000, a.sampleRate(), "numeric strings are accepted");
      assertTrue(r.ofType("subtitle").isEmpty());
    }

    @Test
    void missingOrUnreadableFieldsAreNull() throws Exception {
      ProbeResult r = Ffprobe.parse("""
          {"streams":[{"codec_type":"video","width":"wide","height":null}],
           "format":{"duration":"N/A"}}""");
      assertNull(r.formatName());
      assertNull(r.duration());
      assertNull(r.startTime());
      ProbeResult.StreamInfo s = r.streams().get(0);
      assertNull(s.codec());
      assertNull(s.width());
      assertNull(s.height());
    }

    @Test
    void transferAndFieldOrder() throws Exception {
      ProbeResult.StreamInfo v = Ffprobe.parse("""
          {"streams":[{"index":0,"codec_type":"video","codec_name":"hevc","color_transfer":"smpte2084",
            "field_order":"progressive"}]}""").streams().get(0);
      assertEquals("smpte2084", v.transfer());
      assertEquals("progressive", v.fieldOrder());
      assertNull(v.picturesPerSecond(), "there are no packets");
    }

    /** ffprobe has a word for each way of not knowing it. */
    @ParameterizedTest
    @ValueSource(strings = {"unknown", "reserved", "unspecified"})
    void whatFfprobeDoesNotKnowIsNull(String word) throws Exception {
      ProbeResult.StreamInfo v = Ffprobe.parse("{\"streams\":[{\"codec_type\":\"video\",\"color_transfer\":\"" + word
          + "\",\"field_order\":\"" + word + "\"}]}").streams().get(0);
      assertNull(v.transfer());
      assertNull(v.fieldOrder());
    }

    @Test
    void emptyObject() throws Exception {
      ProbeResult r = Ffprobe.parse("{}");
      assertTrue(r.streams().isEmpty());
      assertNull(r.duration());
    }

    @Test
    void invalidJsonThrows() {
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> Ffprobe.parse("{not json"));
      assertTrue(e.getMessage().startsWith("unreadable ffprobe output"), e.getMessage());
    }
  }

  /** mediaDuration and avOffset from the {@code packets} section (hand-written ffprobe JSON). */
  @Nested
  class PacketTiming {

    /** 2^33 ticks of the 90 kHz MPEG-TS clock, in seconds. */
    private static final double WRAP = 8589934592.0 / 90000.0;

    private static final String VIDEO0 = "{\"index\":0,\"codec_type\":\"video\",\"codec_name\":\"h264\"}";
    private static final String AUDIO1 = "{\"index\":1,\"codec_type\":\"audio\",\"codec_name\":\"aac\"}";

    private String t(double seconds) {
      return String.format(Locale.ROOT, "%.6f", seconds);
    }

    /** One packet; null fields are left out, as ffprobe does for unknown values. */
    private String pkt(Integer stream, String dts, String pts, String duration) {
      List<String> fields = new ArrayList<>();
      if (stream != null) {
        fields.add("\"stream_index\":" + stream);
      }
      if (pts != null) {
        fields.add("\"pts_time\":\"" + pts + "\"");
      }
      if (dts != null) {
        fields.add("\"dts_time\":\"" + dts + "\"");
      }
      if (duration != null) {
        fields.add("\"duration_time\":\"" + duration + "\"");
      }
      return "{" + String.join(",", fields) + "}";
    }

    /** {@code n} packets of one stream, {@code step} seconds apart, each lasting {@code step}. */
    private List<String> run(int stream, double start, double step, int n) {
      List<String> out = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        String ts = t(start + i * step);
        out.add(pkt(stream, ts, ts, t(step)));
      }
      return out;
    }

    private ProbeResult probe(String streams, String format, List<String> packets) throws Exception {
      return Ffprobe.parse("{\"streams\":[" + streams + "],\"format\":{" + format + "},\"packets\":["
          + String.join(",", packets) + "]}");
    }

    @SafeVarargs
    private List<String> all(List<String>... runs) {
      List<String> out = new ArrayList<>();
      for (List<String> r : runs) {
        out.addAll(r);
      }
      return out;
    }

    @Test
    void wrapConstantIsThe33BitTsClock() {
      assertEquals(WRAP, Ffprobe.TS_WRAP, 1e-9);
      assertEquals(95443.717689, Ffprobe.TS_WRAP, 1e-6);
    }

    @Test
    void mediaDurationIsTheLongestAudioOrVideoSpan() throws Exception {
      // video: 10.0 .. 12.0 (4 x 0.5 s); audio: 10.0 .. 12.4 (3 x 0.8 s)
      ProbeResult r = probe(VIDEO0 + "," + AUDIO1, "\"format_name\":\"mpegts\",\"duration\":\"2.5\"",
          all(run(0, 10.0, 0.5, 4), run(1, 10.0, 0.8, 3)));
      assertEquals(2.4, r.mediaDuration(), 1e-6);
      assertEquals(2.5, r.duration(), 1e-9, "the container duration is still reported as is");
      ProbeResult videoLonger = probe(VIDEO0 + "," + AUDIO1, "", all(run(0, 10.0, 0.5, 6), run(1, 10.0, 0.8, 3)));
      assertEquals(3.0, videoLonger.mediaDuration(), 1e-6);
    }

    @Test
    void spanRunsFromTheFirstPacketToTheEndOfTheLast() throws Exception {
      ProbeResult r = probe(VIDEO0, "", List.of(
          pkt(0, "20.000000", "20.080000", "0.040000"),
          pkt(0, "20.040000", "20.160000", "0.040000"),
          pkt(0, "21.960000", "22.000000", "0.040000")));
      assertEquals(2.0, r.mediaDuration(), 1e-6);
    }

    @Test
    void dtsIsPreferredOverPts() throws Exception {
      // Decode order is monotonic; presentation order is not. PTS here would span 1.5 .. 10.0.
      ProbeResult r = probe(VIDEO0, "", List.of(
          pkt(0, "0.000000", "5.000000", "1.000000"),
          pkt(0, "1.000000", "1.500000", "1.000000"),
          pkt(0, "2.000000", "9.000000", "1.000000")));
      assertEquals(3.0, r.mediaDuration(), 1e-6);
    }

    @Test
    void ptsIsUsedWhenDtsIsMissing() throws Exception {
      ProbeResult missing = probe(VIDEO0, "", List.of(
          pkt(0, null, "4.000000", "1.000000"),
          pkt(0, null, "5.000000", "1.000000")));
      assertEquals(2.0, missing.mediaDuration(), 1e-6);
      ProbeResult notAvailable = probe(VIDEO0, "", List.of(
          pkt(0, "N/A", "4.000000", "1.000000"),
          pkt(0, "N/A", "6.000000", "1.000000")));
      assertEquals(3.0, notAvailable.mediaDuration(), 1e-6, "unparsable DTS falls back to PTS");
      ProbeResult mixed = probe(VIDEO0, "", List.of(
          pkt(0, "4.000000", "4.100000", "1.000000"),
          pkt(0, null, "7.000000", "1.000000")));
      assertEquals(4.0, mixed.mediaDuration(), 1e-6, "the fallback is per packet");
    }

    @Test
    void packetsWithoutTimestampsAreSkipped() throws Exception {
      ProbeResult r = probe(VIDEO0, "", List.of(
          pkt(0, null, null, "9.000000"),
          pkt(0, "1.000000", "1.000000", "1.000000"),
          pkt(0, "N/A", "N/A", "9.000000"),
          pkt(0, "2.000000", "2.000000", "1.000000")));
      assertEquals(2.0, r.mediaDuration(), 1e-6);
      ProbeResult none = probe(VIDEO0 + "," + AUDIO1, "", List.of(pkt(0, null, null, "1.0"), pkt(1, null, null, "1.0")));
      assertNull(none.mediaDuration());
      assertNull(none.avOffset());
    }

    @Test
    void missingOrNegativeDurationCountsAsZero() throws Exception {
      ProbeResult missing = probe(VIDEO0, "", List.of(
          pkt(0, "0.000000", "0.000000", "1.000000"),
          pkt(0, "1.000000", "1.000000", null),
          pkt(0, "2.000000", "2.000000", null)));
      assertEquals(2.0, missing.mediaDuration(), 1e-6, "the last packet adds nothing without a duration");
      ProbeResult negative = probe(VIDEO0, "", List.of(
          pkt(0, "0.000000", "0.000000", "1.000000"),
          pkt(0, "2.000000", "2.000000", "-0.500000")));
      assertEquals(2.0, negative.mediaDuration(), 1e-6);
      ProbeResult unparsable = probe(VIDEO0, "", List.of(
          pkt(0, "0.000000", "0.000000", "1.000000"),
          pkt(0, "2.000000", "2.000000", "N/A")));
      assertEquals(2.0, unparsable.mediaDuration(), 1e-6);
      ProbeResult single = probe(VIDEO0, "", List.of(pkt(0, "3.000000", "3.000000", null)));
      assertNull(single.mediaDuration(), "a zero-length span is no measurement; fall back to the container");
      ProbeResult earlierPacketEndsLast = probe(VIDEO0, "", List.of(
          pkt(0, "0.000000", "0.000000", "5.000000"),
          pkt(0, "1.000000", "1.000000", "1.000000")));
      assertEquals(5.0, earlierPacketEndsLast.mediaDuration(), 1e-6);
    }

    @Test
    void timedId3AndSubtitleStreamsAreIgnored() throws Exception {
      // The real case: a 10 s MPEG-TS segment whose timed ID3 stream carries timestamps an hour and a
      // half away, so ffprobe's container duration is 4910 s.
      String streams = VIDEO0 + "," + AUDIO1
          + ",{\"index\":2,\"codec_type\":\"data\",\"codec_name\":\"timed_id3\"}"
          + ",{\"index\":3,\"codec_type\":\"subtitle\",\"codec_name\":\"webvtt\"}";
      List<String> packets = all(
          List.of(pkt(2, "10.000000", "10.000000", null)),
          run(0, 10.0, 0.04, 250),
          run(1, 10.0, 0.021333, 469),
          List.of(pkt(2, "4920.000000", "4920.000000", null),
              pkt(3, "0.000000", "0.000000", "4000.000000"),
              pkt(7, "0.000000", "0.000000", "9999.000000"),
              pkt(null, "0.000000", "0.000000", "9999.000000")));
      ProbeResult r = probe(streams, "\"format_name\":\"mpegts\",\"duration\":\"4910.000000\","
          + "\"start_time\":\"10.000000\"", packets);
      assertEquals(4910.0, r.duration(), 1e-9);
      assertEquals(10.0, r.mediaDuration(), 0.01);
      assertEquals(0.0, r.avOffset(), 1e-6);
      assertEquals(4, r.streams().size(), "data and subtitle streams are still listed");
    }

    @Test
    void streamTypesComeFromTheIndexFieldNotTheArrayPosition() throws Exception {
      String reversed = "{\"index\":1,\"codec_type\":\"video\"},{\"index\":0,\"codec_type\":\"audio\"}";
      ProbeResult r = probe(reversed, "", List.of(pkt(0, "5.000000", "5.000000", "1.0"),
          pkt(1, "4.000000", "4.000000", "1.0")));
      assertEquals(1.0, r.avOffset(), 1e-9, "stream 0 is the audio");
      ProbeResult noIndex = probe("{\"codec_type\":\"video\"}", "", List.of(pkt(0, "1.0", "1.0", "1.0")));
      assertNull(noIndex.mediaDuration(), "packets of a stream without an index can't be typed");
      ProbeResult noType = probe("{\"index\":0}", "", List.of(pkt(0, "1.0", "1.0", "1.0")));
      assertNull(noType.mediaDuration());
    }

    @Test
    void avOffsetIsHowLongAfterTheVideoTheAudioStarts() throws Exception {
      ProbeResult after = probe(VIDEO0 + "," + AUDIO1, "", all(run(0, 10.0, 0.5, 4), run(1, 11.5, 0.5, 2)));
      assertEquals(1.5, after.avOffset(), 1e-6);
      ProbeResult before = probe(VIDEO0 + "," + AUDIO1, "", all(run(1, 9.25, 0.5, 4), run(0, 10.0, 0.5, 4)));
      assertEquals(-0.75, before.avOffset(), 1e-6);
      ProbeResult same = probe(VIDEO0 + "," + AUDIO1, "", all(run(0, 10.0, 0.5, 4), run(1, 10.0, 0.5, 4)));
      assertEquals(0.0, same.avOffset(), 1e-9);
    }

    @Test
    void avOffsetUsesTheEarliestAudioAndVideoStreams() throws Exception {
      String streams = VIDEO0 + "," + AUDIO1 + ",{\"index\":2,\"codec_type\":\"audio\"}"
          + ",{\"index\":3,\"codec_type\":\"video\"}";
      ProbeResult r = probe(streams, "", all(run(1, 12.0, 0.5, 2), run(2, 11.0, 0.5, 2), run(0, 10.5, 0.5, 2),
          run(3, 10.25, 0.5, 2)));
      assertEquals(0.75, r.avOffset(), 1e-6);
    }

    @Test
    void avOffsetNeedsBothAudioAndVideo() throws Exception {
      ProbeResult audioOnly = probe(AUDIO1, "", run(1, 3.0, 1.0, 2));
      assertEquals(2.0, audioOnly.mediaDuration(), 1e-6);
      assertNull(audioOnly.avOffset());
      ProbeResult videoOnly = probe(VIDEO0 + "," + AUDIO1, "", run(0, 3.0, 1.0, 2));
      assertEquals(2.0, videoOnly.mediaDuration(), 1e-6);
      assertNull(videoOnly.avOffset(), "an audio stream without packets doesn't count");
    }

    @Test
    void noPacketsMeansNoPacketTiming() throws Exception {
      for (String json : List.of("{}", "{\"streams\":[" + VIDEO0 + "," + AUDIO1 + "]}",
          "{\"streams\":[" + VIDEO0 + "," + AUDIO1 + "],\"packets\":[]}",
          "{\"streams\":[" + VIDEO0 + "],\"format\":{\"duration\":\"2.0\"},\"packets\":null}")) {
        ProbeResult r = Ffprobe.parse(json);
        assertNull(r.mediaDuration(), json);
        assertNull(r.avOffset(), json);
      }
    }

    @Test
    void timestampsThatWrapInsideTheSegmentAreUnwrapped() throws Exception {
      // Video 1 s packets at WRAP-1.5, WRAP-0.5, then 0.5 and 1.5 after the 33-bit counter wraps.
      ProbeResult r = probe(VIDEO0 + "," + AUDIO1, "", List.of(
          pkt(0, t(WRAP - 1.5), t(WRAP - 1.5), "1.000000"),
          pkt(1, t(WRAP - 1.0), t(WRAP - 1.0), "1.000000"),
          pkt(0, t(WRAP - 0.5), t(WRAP - 0.5), "1.000000"),
          pkt(1, t(0.0), t(0.0), "1.000000"),
          pkt(0, t(0.5), t(0.5), "1.000000"),
          pkt(1, t(1.0), t(1.0), "1.000000"),
          pkt(0, t(1.5), t(1.5), "1.000000")));
      assertEquals(4.0, r.mediaDuration(), 1e-5);
      assertEquals(0.5, r.avOffset(), 1e-5);
    }

    @Test
    void smallBackwardStepsAreNotTakenForAWrap() throws Exception {
      // PTS-only packets in presentation-reordered order step back a little; that's not a wrap.
      ProbeResult r = probe(VIDEO0, "", List.of(
          pkt(0, null, "10.000000", "0.040000"),
          pkt(0, null, "10.120000", "0.040000"),
          pkt(0, null, "10.040000", "0.040000"),
          pkt(0, null, "10.080000", "0.040000")));
      assertEquals(0.16, r.mediaDuration(), 1e-6);
    }

    @Test
    void packetsStoppedByTheCapGiveNoDuration() throws Exception {
      List<String> packets = all(run(0, 10.0, 0.5, 2), run(1, 10.25, 0.5, 2));
      ProbeResult capped = Ffprobe.parse("{\"streams\":[" + VIDEO0 + "," + AUDIO1 + "],\"format\":{\"duration\":"
          + "\"6.0\"},\"packets\":[" + String.join(",", packets) + "]}", 4);
      assertNull(capped.mediaDuration(), "the packets end part-way through, so the container duration is used");
      assertEquals(0.25, capped.avOffset(), 1e-6, "the first packets are still there");
      ProbeResult underCap = Ffprobe.parse("{\"streams\":[" + VIDEO0 + "," + AUDIO1 + "],\"packets\":["
          + String.join(",", packets) + "]}", 5);
      assertEquals(1.0, underCap.mediaDuration(), 1e-6);
    }

    /** How many pictures per second a video stream with these packets has. */
    private Double pictures(List<String> packets) throws Exception {
      return probe(VIDEO0, "", packets).streams().get(0).picturesPerSecond();
    }

    @Test
    void picturesPerSecondWithReordering() throws Exception {
      List<String> packets = new ArrayList<>();
      for (int i = 0; i < 60; i++) { // decoded as I P B B P B B, and shown as I B B P B B P
        int shown = i == 0 ? 0 : i % 3 == 1 ? i + 2 : i - 1;
        packets.add(pkt(0, t(1.4 + i / 30.0), t(1.4 + (shown + 1) / 30.0), t(1 / 30.0)));
      }
      assertEquals(30.0, pictures(packets), 0.001);
    }

    @Test
    void picturesPerSecondOfOtherRates() throws Exception {
      assertEquals(29.97, pictures(run(0, 10.0, 1001 / 30000.0, 60)), 0.001);
      assertEquals(50.0, pictures(run(0, 10.0, 0.02, 100)), 0.001);
    }

    /** They can be the end of a program, and one that is late would change everything. */
    @Test
    void aFewPacketsHaveNoRate() throws Exception {
      assertNull(pictures(List.of()));
      assertNull(pictures(run(0, 10.0, 0.04, 9)));
      assertEquals(25.0, pictures(run(0, 10.0, 0.04, 10)), 0.001);
    }

    @Test
    void packetsOfOneMomentHaveNoRate() throws Exception {
      assertNull(pictures(run(0, 10.0, 0.0, 20)));
    }

    @Test
    void onlyVideoHasPictures() throws Exception {
      List<String> sound = run(1, 10.0, 0.021333, 94);
      assertNull(probe(AUDIO1, "", sound).streams().get(0).picturesPerSecond());
      ProbeResult both = probe(VIDEO0 + "," + AUDIO1, "", all(run(0, 10.0, 0.04, 50), sound));
      assertEquals(25.0, both.ofType("video").get(0).picturesPerSecond(), 0.001);
      assertNull(both.ofType("audio").get(0).picturesPerSecond());
    }

    @Test
    void eachVideoStreamHasItsOwnRate() throws Exception {
      ProbeResult r = probe("{\"index\":1,\"codec_type\":\"video\"},{\"index\":0,\"codec_type\":\"video\"},{\"codec_type\":\"video\"}", "",
          all(run(0, 10.0, 0.04, 50), run(1, 10.0, 0.02, 100)));
      assertEquals(50.0, r.streams().get(0).picturesPerSecond(), 0.001);
      assertEquals(25.0, r.streams().get(1).picturesPerSecond(), 0.001);
      assertNull(r.streams().get(2).picturesPerSecond(), "packets of a stream without an index can't be found");
    }

    @Test
    void picturesPerSecondAcrossTheWrap() throws Exception {
      assertEquals(25.0, pictures(all(run(0, WRAP - 1.0, 0.04, 25), run(0, 0.0, 0.04, 25))), 0.001);
    }

    /** The packets that were read tell it, too. */
    @Test
    void picturesPerSecondOfPacketsStoppedByTheCap() throws Exception {
      ProbeResult capped = Ffprobe.parse("{\"streams\":[" + VIDEO0 + "],\"packets\":[" + String.join(",", run(0, 10.0, 0.04, 20)) + "]}", 20);
      assertNull(capped.mediaDuration());
      assertEquals(25.0, capped.streams().get(0).picturesPerSecond(), 0.001);
    }

    @Test
    void reorderedPtsFromBeforeTheWrapIsNotShiftedTwice() throws Exception {
      // PTS-only video: after the wrap, a reordered frame from just before it arrives.
      ProbeResult r = probe(VIDEO0, "", List.of(
          pkt(0, null, t(WRAP - 0.12), "0.040000"),
          pkt(0, null, t(0.0), "0.040000"),
          pkt(0, null, t(WRAP - 0.04), "0.040000"),
          pkt(0, null, t(0.04), "0.040000")));
      assertEquals(0.20, r.mediaDuration(), 1e-5);
    }

    @Test
    void zeroLengthStreamsDontHideARealSpan() throws Exception {
      ProbeResult r = probe(VIDEO0 + "," + AUDIO1, "", all(List.of(pkt(0, "5.000000", "5.000000", null)),
          run(1, 5.0, 0.5, 4)));
      assertEquals(2.0, r.mediaDuration(), 1e-6);
      assertEquals(0.0, r.avOffset(), 1e-9, "the one-packet stream still has a start time");
    }

    @Test
    void avOffsetAcrossTheWrapIsFolded() throws Exception {
      // Video starts just before the wrap, audio just after it: audio is 0.8 s late, not 26.5 h early.
      ProbeResult late = probe(VIDEO0 + "," + AUDIO1, "", List.of(
          pkt(0, t(WRAP - 0.5), t(WRAP - 0.5), "1.000000"),
          pkt(1, t(0.3), t(0.3), "1.000000"),
          pkt(0, t(0.5), t(0.5), "1.000000"),
          pkt(1, t(1.3), t(1.3), "1.000000")));
      assertEquals(0.8, late.avOffset(), 1e-5);
      assertEquals(2.0, late.mediaDuration(), 1e-5);
      // Audio just before the wrap, video just after: audio is 0.3 s early.
      ProbeResult early = probe(VIDEO0 + "," + AUDIO1, "", List.of(
          pkt(1, t(WRAP - 0.2), t(WRAP - 0.2), "1.000000"),
          pkt(0, t(0.1), t(0.1), "1.000000"),
          pkt(1, t(0.8), t(0.8), "1.000000"),
          pkt(0, t(1.1), t(1.1), "1.000000")));
      assertEquals(-0.3, early.avOffset(), 1e-5);
      assertEquals(2.0, early.mediaDuration(), 1e-5);
    }
  }

  /** Stand-ins for ffprobe, for the process-handling paths. */
  @Nested
  class FakeExecutable {

    @TempDir
    Path dir;

    private Path script(String name, String body) throws Exception {
      return FakeProgram.write(dir, name, body);
    }

    private Path media() throws Exception {
      return Files.write(dir.resolve("seg.ts"), new byte[] {0x47});
    }

    @Test
    void probeRunsTheExecutableWithJsonArgumentsAndParsesItsOutput() throws Exception {
      Path args = dir.resolve("args.txt");
      Path exe = script("ffprobe-ok", "printf '%s\\n' \"$@\" > " + FakeProgram.quoted(args) + "\n"
          + "echo '{\"format\":{\"format_name\":\"mpegts\",\"duration\":\"2.0\"},\"streams\":[]}'");
      Path file = media();
      ProbeResult r = new Ffprobe(exe.toString(), Duration.ofSeconds(10)).probe(file);
      assertEquals("mpegts", r.formatName());
      assertEquals(2.0, r.duration());
      List<String> passed = Files.readAllLines(args);
      assertTrue(passed.containsAll(List.of("-v", "error", "-show_format", "-show_streams", "-print_format", "json")),
          passed.toString());
      assertEquals(file.toAbsolutePath().toString(), passed.get(passed.size() - 1));
    }

    @Test
    void probeAsksForPacketTimingAndParsesIt() throws Exception {
      Path args = dir.resolve("packet-args.txt");
      Path json = Files.writeString(dir.resolve("packets.json"), "{\"format\":{\"format_name\":\"mpegts\","
          + "\"duration\":\"4910.0\"},\"streams\":[{\"index\":0,\"codec_type\":\"video\"},"
          + "{\"index\":1,\"codec_type\":\"audio\"}],\"packets\":["
          + "{\"stream_index\":0,\"pts_time\":\"10.000000\",\"dts_time\":\"10.000000\",\"duration_time\":\"1.000000\"},"
          + "{\"stream_index\":1,\"pts_time\":\"11.250000\",\"dts_time\":\"11.250000\",\"duration_time\":\"1.000000\"},"
          + "{\"stream_index\":0,\"pts_time\":\"11.000000\",\"dts_time\":\"11.000000\",\"duration_time\":\"1.000000\"}]}");
      Path exe = script("ffprobe-packets", "printf '%s\\n' \"$@\" > " + FakeProgram.quoted(args) + "\ncat " + FakeProgram.quoted(json));
      Path file = media();
      ProbeResult r = new Ffprobe(exe.toString(), Duration.ofSeconds(10)).probe(file);
      List<String> passed = Files.readAllLines(args);
      int entries = passed.indexOf("-show_entries");
      assertTrue(entries >= 0, passed.toString());
      assertEquals("packet=stream_index,pts_time,dts_time,duration_time,flags", passed.get(entries + 1), passed.toString());
      assertTrue(passed.containsAll(List.of("-show_format", "-show_streams")), "format and streams are still read: "
          + passed);
      assertEquals(file.toAbsolutePath().toString(), passed.get(passed.size() - 1));
      assertEquals(4910.0, r.duration());
      assertEquals(2.0, r.mediaDuration(), 1e-9, "the longest single stream, not the union of streams");
      assertEquals(1.25, r.avOffset(), 1e-9);
      int intervals = passed.indexOf("-read_intervals");
      assertTrue(intervals >= 0, "packets are capped: " + passed);
      assertEquals("%+#" + Ffprobe.MAX_PACKETS, passed.get(intervals + 1));
    }

    @Test
    void oversizedOutputIsNotParsed() throws Exception {
      Path exe = script("ffprobe-flood", "i=0\nwhile [ $i -lt 50 ]; do echo '0123456789012345678901234567890123456789'; "
          + "i=$((i+1)); done");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofSeconds(10), 1024).probe(media()));
      assertTrue(e.getMessage().startsWith("ffprobe output is larger than"), e.getMessage());
      Path small = script("ffprobe-small", "echo '{\"format\":{\"duration\":\"2.0\"},\"streams\":[]}'");
      assertEquals(2.0, new Ffprobe(small.toString(), Duration.ofSeconds(10), 1024).probe(media()).duration(),
          "output under the limit is parsed");
    }

    @Test
    void nonZeroExitReportsFirstStderrLine() throws Exception {
      Path exe = script("ffprobe-fail", "echo 'boom: invalid data' >&2\necho 'second line' >&2\nexit 3");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofSeconds(10)).probe(media()));
      assertEquals("ffprobe exited with 3: boom: invalid data", e.getMessage());
    }

    /** An address in memory is different each time. What else is behind an @ stays. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"[mov,mp4 @ 0x7f8a1c004b80] moov atom not found|[mov,mp4] moov atom not found",
        "[mov,mp4 @ 000001F2a4c0de80] moov atom not found|[mov,mp4] moov atom not found", // Windows
        "[in#0 @ 0x1] [h264 @ 0x2] no frame|[in#0] [h264] no frame", "boom: invalid data|boom: invalid data",
        "a @ 0x1 b|a @ 0x1 b", "[a @ home] b|[a @ home] b", "[a @ 0x1|[a @ 0x1"})
    void firstLineWithoutAddresses(String says, String shown) {
      assertEquals(shown, Ffprobe.firstLine(says));
      assertEquals(shown, Ffprobe.firstLine(says + "\n[aac @ 0x3] more"));
    }

    @Test
    void nonZeroExitWithoutStderr() throws Exception {
      Path exe = script("ffprobe-quiet-fail", "exit 1");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofSeconds(10)).probe(media()));
      assertEquals("ffprobe exited with 1", e.getMessage());
    }

    @Test
    void timeoutKillsTheProcess() throws Exception {
      Path exe = FakeProgram.hanging(dir, "ffprobe-hang");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofMillis(300)).probe(media()));
      assertTrue(e.getMessage().startsWith("ffprobe timed out"), e.getMessage());
    }

    @Test
    void unreadableOutput() throws Exception {
      Path exe = script("ffprobe-garbage", "echo 'not json'");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofSeconds(10)).probe(media()));
      assertTrue(e.getMessage().startsWith("unreadable ffprobe output"), e.getMessage());
    }

    @Test
    void available() throws Exception {
      assertTrue(new Ffprobe(script("ok", "exit 0").toString(), Duration.ofSeconds(5)).available());
      assertFalse(new Ffprobe(script("bad", "exit 1").toString(), Duration.ofSeconds(5)).available());
    }

    @Test
    void firstVideoFrameIsKeyFromFrameJson() throws Exception {
      Path file = media();
      assertEquals(Boolean.TRUE, frames("{\"frames\":[{\"key_frame\":1,\"pict_type\":\"I\"}]}").firstVideoFrameIsKey(file));
      assertEquals(Boolean.FALSE, frames("{\"frames\":[{\"key_frame\":0,\"pict_type\":\"P\"}]}").firstVideoFrameIsKey(file));
      assertEquals(Boolean.FALSE, frames("{\"frames\":[]}").firstVideoFrameIsKey(file), "nothing decodes alone");
      assertEquals(Boolean.FALSE, frames("{}").firstVideoFrameIsKey(file));
      assertNull(frames("{\"frames\":[{\"pict_type\":\"I\"}]}").firstVideoFrameIsKey(file));
      assertNull(new Ffprobe(script("kf-fail", "exit 1").toString(), Duration.ofSeconds(5)).firstVideoFrameIsKey(file),
          "ffprobe failure is unknown, not 'no key frame'");
    }

    @Test
    void firstVideoFrameIsKeyTimesOut() throws Exception {
      Path exe = FakeProgram.hanging(dir, "kf-hang");
      assertThrows(Ffprobe.ProbeException.class,
          () -> new Ffprobe(exe.toString(), Duration.ofMillis(300)).firstVideoFrameIsKey(media()));
    }

    private Ffprobe frames(String json) throws Exception {
      Path exe = script("kf-" + Integer.toHexString(json.hashCode()), "echo '" + json + "'");
      return new Ffprobe(exe.toString(), Duration.ofSeconds(5));
    }
  }

  @Nested
  class MissingExecutable {

    private final Ffprobe missing = new Ffprobe("/nonexistent/dir/ffprobe-missing", Duration.ofSeconds(5));

    @Test
    void notAvailable() {
      assertFalse(missing.available());
    }

    @Test
    void probeThrows(@TempDir Path dir) throws Exception {
      Path f = Files.write(dir.resolve("a.ts"), new byte[] {1});
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> missing.probe(f));
      assertTrue(e.getMessage().startsWith("could not run ffprobe"), e.getMessage());
      assertThrows(Ffprobe.ProbeException.class, () -> missing.firstVideoFrameIsKey(f));
    }
  }

  /** Real ffprobe on the synthetic fixtures; skipped when ffprobe is not on PATH. */
  @Nested
  class RealFfprobe {

    @Test
    void probesTheTsFixture() throws Exception {
      assumeFfprobe();
      ProbeResult r = FfprobeSupport.ffprobe().probe(Fixtures.path("media/seg0.ts"));
      assertEquals("mpegts", r.formatName());
      assertEquals(2.0, r.duration(), 0.1);
      ProbeResult.StreamInfo v = r.ofType("video").get(0);
      assertEquals("h264", v.codec());
      assertEquals(160, v.width());
      assertEquals(90, v.height());
      assertEquals("aac", r.ofType("audio").get(0).codec());
    }

    @Test
    void picturesOfTheTsFixture() throws Exception {
      assumeFfprobe();
      ProbeResult r = FfprobeSupport.ffprobe().probe(Fixtures.path("media/seg0.ts"));
      ProbeResult.StreamInfo v = r.ofType("video").get(0);
      assertEquals(25.0, v.picturesPerSecond(), 0.01);
      assertEquals("progressive", v.fieldOrder());
      assertNull(v.transfer(), "the fixture doesn't say it");
      assertNull(r.ofType("audio").get(0).picturesPerSecond());
    }

    @Test
    void packetTimingOfTheTsFixture() throws Exception {
      assumeFfprobe();
      ProbeResult r = FfprobeSupport.ffprobe().probe(Fixtures.path("media/seg0.ts"));
      // audio 1.400 .. 3.427, video 1.421 .. 3.421
      assertEquals(2.027, r.mediaDuration(), 0.01);
      assertEquals(-0.021, r.avOffset(), 0.01, "audio starts one AAC frame before the video");
    }

    /**
     * media/packed-audio.aac: raw ADTS AAC (no container), 22050 Hz mono at 16 kbit/s, 2 s of 440 Hz tone
     * then 4 s of silence; 131 frames of 1024 samples. ffprobe estimates the duration of raw audio from
     * the bitrate of the first frames, and the tone's bitrate is far above the average.
     */
    @Test
    void packedAudioDurationComesFromPacketsNotTheBitrateEstimate() throws Exception {
      assumeFfprobe();
      ProbeResult r = FfprobeSupport.ffprobe().probe(Fixtures.path("media/packed-audio.aac"));
      assertEquals("aac", r.formatName());
      assertEquals(131 * 1024 / 22050.0, r.mediaDuration(), 0.001);
      assertNull(r.avOffset(), "audio only");
      assertTrue(Math.abs(r.duration() - r.mediaDuration()) > 1.0, "the fixture must keep ffprobe's container "
          + "duration (" + r.duration() + ") well off the real length, or it no longer guards packed audio");
    }

    @Test
    void rejectsGarbage(@TempDir Path dir) throws Exception {
      assumeFfprobe();
      Path f = Files.writeString(dir.resolve("garbage.mp4"), "hello, not media");
      Ffprobe.ProbeException e = assertThrows(Ffprobe.ProbeException.class, () -> FfprobeSupport.ffprobe().probe(f));
      assertTrue(e.getMessage().startsWith("ffprobe exited with"), e.getMessage());
      assertNull(FfprobeSupport.ffprobe().firstVideoFrameIsKey(f));
    }

    @Test
    void keyFrameDetection() throws Exception {
      assumeFfprobe();
      assertEquals(Boolean.TRUE, FfprobeSupport.ffprobe().firstVideoFrameIsKey(Fixtures.path("media/seg0.ts")));
      assertEquals(Boolean.FALSE, FfprobeSupport.ffprobe().firstVideoFrameIsKey(Fixtures.path("media/nokey.ts")));
    }

    @Test
    void available() {
      assumeFfprobe();
      assertTrue(FfprobeSupport.ffprobe().available());
    }
  }
}
