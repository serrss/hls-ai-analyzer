package ai.hlsanalyzer.packager;

import static ai.hlsanalyzer.testutil.FfmpegSupport.assumeFfmpeg;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.hlsanalyzer.cli.MainTestAccess;
import ai.hlsanalyzer.testutil.CaptionMedia;
import ai.hlsanalyzer.testutil.Har;
import ai.hlsanalyzer.testutil.TimeLimit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The settings for FFmpeg in docs/packagers.md, tried with the real program. Each proof makes a stream without the setting, and the finding is there.
 * Then it makes the same stream with the setting, and the finding is gone.
 */
class FfmpegSettingsTest {

  private static final Path GUIDE = Path.of("docs/packagers.md");
  private static final ObjectMapper JSON = new ObjectMapper();

  /** Findings in the table that have no proof below, and why. */
  private static final Map<String, String> UNPROVEN = Map.of(
      "APPLE_IFRAMES_MISSING", "FFmpeg can't correct it",
      "AD_LOUDER", "it is the same filter as for LOUDNESS_DIFFERS",
      "APPLE_BANDWIDTH_INACCURATE", "it needs another version, see bitrates()");

  /** Options in the table that are no part of a proof: for FFmpeg before 5.0, and those of perl. */
  private static final Set<String> UNUSED = Set.of("-hls_ts_options", "-pi", "-e");

  // ---------------------------------------------------------------- the proofs, in the order of the table

  private static final String X264 = "-c:v libx264 -preset ultrafast -pix_fmt yuv420p ";
  private static final String X265 = "-c:v libx265 -preset ultrafast -pix_fmt yuv420p ";
  private static final String KEYS = "-force_key_frames expr:gte(t,n_forced*2) ";
  private static final String VOD = "-hls_playlist_type vod ";
  private static final String FMP4 = "-hls_segment_type fmp4 ";
  private static final String MASTER = "-master_pl_name master.m3u8 ";
  private static final String CAPTIONED = "-r 25 -i ../captions.h264 ";
  private static final String CAPTIONS = "-cc_stream_map ccgroup:cc,instreamid:CC1,language:en -var_stream_map v:0,ccgroup:cc ";
  private static final String HDR = "colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc ";

  private static final String APPLE = "--profile apple";
  private static final String CMAF = "--profile cmaf";

  private static final String SUBTITLES = "1\n00:00:01,000 --> 00:00:03,000\nFirst\n\n2\n00:00:07,000 --> 00:00:09,000\nSecond\n";

  private static String lavfi(String filters) {
    return "-f lavfi -i " + filters + " ";
  }

  private static String video(int seconds) {
    return lavfi("testsrc2=size=320x180:rate=25:duration=" + seconds);
  }

  private static String sound(int seconds) {
    return lavfi("sine=sample_rate=48000:duration=" + seconds);
  }

  /** A film that is hard to compress in the middle. */
  private static String action(int seconds) {
    return lavfi("testsrc2=size=320x180:rate=25:duration=" + seconds + ",noise=alls=80:allf=t:enable=between(t\\,6\\,12)");
  }

  private static final List<Proof> PROOFS = List.of(
      new Proof(video(18) + sound(18) + X264 + VOD + "{} index.m3u8")
          .right("-hls_time 6 " + KEYS)
          .finds(APPLE, "APPLE_TARGET_DURATION", "APPLE_KEY_FRAMES_RARE"),
      new Proof(video(18) + "-map 0:v -map 0:v " + X264 + "-b:v:0 300k -s:v:1 160x90 -b:v:1 100k -g:v:0 100 -g:v:1 175 " + VOD + FMP4 + MASTER
          + "-var_stream_map 'v:0 v:1' {} v%v.m3u8")
          .right("-hls_time 6 " + KEYS)
          .finds(APPLE, "VARIANT_TARGET_DURATIONS_DIFFER", "APPLE_TARGET_DURATIONS_DIFFER")
          .finds(CMAF + " --segments 3", "CMAF_SEGMENTS_NOT_ALIGNED"),
      new Proof(lavfi("testsrc2=size=320x180:rate=25") + "-t 12 " + X264 + "-hls_flags omit_endlist {} index.m3u8",
          lavfi("testsrc2=size=320x180:rate=25") + "-t 26 " + X264 + "-hls_flags omit_endlist {} index.m3u8").live()
          .wrong("-force_key_frames 0,2,4,6,8,10,12,19")
          .right("-hls_time 6 " + KEYS)
          .finds("--packager ffmpeg", "TARGETDURATION_CHANGED"),

      new Proof(video(12) + X264 + "-hls_time 4 " + VOD + FMP4 + "{} index.m3u8")
          .given("index.m3u8", "#EXTM3U", "#EXTM3U\n#EXT-X-INDEPENDENT-SEGMENTS") // FFmpeg doesn't write it together with split_by_time
          .wrong("-hls_flags split_by_time")
          .right(KEYS)
          .finds(APPLE + " --segments 2", "APPLE_SEGMENT_START", "INDEPENDENT_SEGMENT_NO_KEYFRAME")
          .finds(CMAF + " --segments 2", "CMAF_SEGMENT_NO_KEY_FRAME"),

      new Proof(video(6) + X264 + KEYS + VOD + "{} index.m3u8")
          .right(FMP4)
          .finds("", "TS_PAT_NOT_FIRST"),
      new Proof(video(6) + X265 + "-tag:v hvc1 -b:v 300k " + KEYS + VOD + MASTER + "{} index.m3u8")
          .right(FMP4)
          .finds(APPLE, "APPLE_FMP4_REQUIRED"),

      new Proof(video(6) + X264 + "-bf 2 " + KEYS + VOD + "{} index.m3u8")
          .wrong(FMP4)
          .right(FMP4 + "-hls_segment_options movflags=+cmaf+negative_cts_offsets:use_editlist=0")
          .finds(CMAF, "CMAF_BRAND_MISSING", "CMAF_EDIT_LIST_INVALID"),

      new Proof(video(6) + sound(6) + "-map 0:v -map 1:a " + X264 + "-b:v 300k -ac 6 " + KEYS + VOD + FMP4 + MASTER + "{} v%v.m3u8")
          .wrong("-var_stream_map v:0,a:0")
          .right("-var_stream_map 'v:0,agroup:audio a:0,agroup:audio,language:en,default:yes'")
          .finds(APPLE, "APPLE_SURROUND_WITH_VIDEO")
          .finds(CMAF, "CMAF_SEVERAL_TRACKS"),
      new Proof(video(6) + sound(6) + sound(6) + "-map 0:v -map 1:a -map 2:a " + X264 + "-b:v 300k " + KEYS + VOD + MASTER + "{} v%v.m3u8")
          .wrong("-var_stream_map v:0,a:0,a:1")
          .right("-var_stream_map 'v:0,agroup:audio a:0,agroup:audio,language:en,default:yes a:1,agroup:audio,language:de,default:no'")
          .finds(APPLE, "APPLE_AUDIO_TRACKS"),

      new Proof(video(6) + sound(6) + sound(6) + "-map 0:v -map 1:a -map 2:a " + X264 + "-b:v 300k " + KEYS + VOD + MASTER + "{} v%v.m3u8")
          .wrong("-var_stream_map 'v:0,agroup:audio a:0,agroup:audio a:1,agroup:audio'")
          .right("-var_stream_map 'v:0,agroup:audio a:0,agroup:audio,language:en,default:yes a:1,agroup:audio,language:de,default:no'")
          .finds(APPLE, "APPLE_LANGUAGE_MISSING", "MEDIA_MULTIPLE_DEFAULTS"),

      new Proof(video(6) + X265 + "-b:v 300k " + KEYS + VOD + FMP4 + MASTER + "{} index.m3u8").corrected()
          .right("-tag:v hvc1")
          .finds("", "CODECS_MISSING"),
      new Proof(video(6) + X265 + "-b:v 300k " + KEYS + VOD + FMP4 + MASTER + "{} index.m3u8")
          .given("master.m3u8", "(?m)^#EXT-X-STREAM-INF:(?!.*CODECS).*$", "$0,CODECS=\"hev1.1.6.L60.90\"") // for a playlist by another program
          .right("-tag:v hvc1")
          .finds(APPLE, "APPLE_PARAMETER_SETS_IN_SAMPLES"),

      // In a live stream, BANDWIDTH is what -b:v says, plus 10%. At the end of a stream, FFmpeg replaces it with what it measured.
      new Proof(action(18) + X264 + "{} " + KEYS + VOD + FMP4 + MASTER + "-hls_time 6 index.m3u8")
          .given("master.m3u8", "BANDWIDTH=.*?,(AVERAGE-BANDWIDTH=.*?,)?", "BANDWIDTH=550000,")
          .wrong("-b:v 500k")
          .right(tenth(example("BANDWIDTH_EXCEEDED")))
          .finds("--segments 3", "BANDWIDTH_EXCEEDED"),
      new Proof(action(18) + X264 + "{} " + KEYS + VOD + FMP4 + MASTER + "-hls_time 6 index.m3u8")
          .given("master.m3u8", "BANDWIDTH=.*?,(AVERAGE-BANDWIDTH=.*?,)?", "BANDWIDTH=550000,")
          .wrong("-b:v 500k")
          .right(tenth(example("PLAYBACK_STALLS")))
          .finds("--simulate 800kbps", "PLAYBACK_STALLS"),
      new Proof(action(18) + X264 + "{} " + KEYS + VOD + MASTER + "-hls_time 6 index.m3u8").since(701) // before it, there is no average
          .right(tenth(example("APPLE_PEAK_TOO_HIGH")))
          .finds(APPLE, "APPLE_PEAK_TOO_HIGH"),

      new Proof(video(6) + X264 + KEYS + "-hls_list_size 0 {} index.m3u8")
          .right(VOD)
          .finds(APPLE, "APPLE_PLAYLIST_TYPE_MISSING"),
      new Proof(video(12) + sound(12) + "-i s.srt -map 0:v -map 1:a -map 2:s " + X264 + "-b:v 300k -c:s webvtt " + KEYS + VOD + MASTER
          + "-var_stream_map v:0,a:0,s:0,sgroup:subs,language:en v%v.m3u8")
          .file("s.srt", SUBTITLES, SUBTITLES)
          .byHand("*_vtt.m3u8", "#EXT-X-TARGETDURATION", "#EXT-X-PLAYLIST-TYPE:VOD\n$0", "#EXT-X-PLAYLIST-TYPE:VOD")
          .finds(APPLE, "APPLE_PLAYLIST_TYPE_MISSING"),

      new Proof(video(6) + X264 + KEYS + VOD + "{} index.m3u8")
          .wrong("-hls_flags omit_endlist")
          .finds("", "VOD_WITHOUT_ENDLIST"),

      new Proof(lavfi("testsrc2=size=320x180:rate=25:duration=18,noise=alls=100:allf=t") + "-map 0:v -map 0:v " + X264
          + "-b:v:0 6M -maxrate:v:0 6M -bufsize:v:0 6M -b:v:1 2M -maxrate:v:1 2M -bufsize:v:1 2M " + KEYS + VOD + MASTER + "-hls_time 6 {} v%v.m3u8")
          .wrong("-var_stream_map 'v:0 v:1'")
          .right("-var_stream_map 'v:1 v:0'")
          .finds(APPLE, "APPLE_FIRST_VARIANT")
          .finds("--simulate 4mbps", "STARTUP_SLOW"),

      // With the sound of the complete command, and in the format that FFmpeg writes when nobody says another.
      new Proof(lavfi("testsrc2=size=640x360:rate=25:duration=12") + sound(12) + "-map 0:v -map 1:a " + X264 + "-b:v:0 800k -b:a 64k " + KEYS + VOD
          + MASTER + "-hls_time 6 {} v%v.m3u8")
          .wrong("-var_stream_map v:0,a:0")
          .right("-map 0:v -map 1:a " + example("APPLE_CELLULAR_VARIANT_MISSING").replaceAll(":([av]):2\\b", ":$1:1")
              + " -var_stream_map 'v:0,a:0 v:1,a:1'")
          .finds(APPLE, "APPLE_ONE_BITRATE", "APPLE_CELLULAR_VARIANT_MISSING"),

      new Proof(lavfi("testsrc2=size=128x720:rate=25:duration=6") + "-map 0:v -map 0:v " + X264 + "-b:v:0 800k -filter:v:1 scale=-2:360 -b:v:1 300k "
          + KEYS + VOD + MASTER + "{} v%v.m3u8")
          .wrong("-var_stream_map 'v:0 v:1'")
          .right("-map 0:v " + tenth(example("APPLE_TOP_RESOLUTION_ONCE")).replace(":v:3", ":v:2").replace("1080", "720")
              + " -var_stream_map 'v:0 v:1 v:2'")
          .finds(APPLE, "APPLE_TOP_RESOLUTION_ONCE"),

      new Proof(lavfi("testsrc2=size=1920x1080:rate=60:duration=2") + "-map 0:v " + X264 + "-b:v 4M " + VOD + MASTER + "{} v%v.m3u8")
          .wrong("-var_stream_map v:0")
          .right("-map 0:v -r:v:1 30 -var_stream_map 'v:0 v:1'")
          .finds(APPLE, "APPLE_LEVEL_ONLY_HIGH"),

      new Proof(lavfi("testsrc2=size=320x180:rate=25:duration=6,format=yuv444p") + "-c:v libx264 -preset ultrafast -b:v 300k " + KEYS + VOD + MASTER
          + "{} index.m3u8")
          .right("-pix_fmt yuv420p")
          .finds(APPLE, "APPLE_LEVEL_TOO_HIGH"),

      new Proof(video(6) + sound(6) + "-map 0:v -map 1:a " + X264 + "-b:v 300k -c:a ac3 " + KEYS + VOD + MASTER + "{} v%v.m3u8")
          .wrong("-var_stream_map 'v:0,agroup:audio a:0,agroup:audio'")
          .right("-map 1:a -c:a:1 aac -ac 2 -var_stream_map 'v:0,agroup:audio a:0,agroup:audio a:1,agroup:audio'")
          .finds(APPLE, "APPLE_STEREO_AAC_MISSING"),

      new Proof(video(6) + "-map 0:v -map 0:v " + X264 + "-b:v:0 300k -filter:v:1 {} -b:v:1 100k " + KEYS + VOD + MASTER
          + "-var_stream_map 'v:0 v:1' v%v.m3u8")
          .wrong("scale=160:120")
          .right("scale=-2:90")
          .finds(APPLE, "APPLE_ASPECT_RATIOS_DIFFER"),

      new Proof(CAPTIONED + X264 + "-b:v 300k " + KEYS + VOD + MASTER + "{} v%v.m3u8")
          .wrong("-var_stream_map v:0")
          .right(CAPTIONS)
          .finds(APPLE + " --segments 3", "CAPTIONS_NOT_DECLARED", "APPLE_CAPTIONS_MISSING"),
      new Proof(CAPTIONED + X264 + "-b:v 300k " + KEYS + VOD + MASTER + CAPTIONS + "{} v%v.m3u8")
          .wrong("-a53cc 0")
          .right("-a53cc 1")
          .finds("--segments 3", "CAPTIONS_MISSING"),
      new Proof(CAPTIONED + X265 + "-tag:v hvc1 -b:v 300k " + KEYS + VOD + FMP4 + MASTER + CAPTIONS + "{} v%v.m3u8")
          .wrong("-a53cc 0") // the default is 1 in FFmpeg 6.0 to 7.0, and 0 since 7.1
          .right("-a53cc 1")
          .finds("--segments 3", "CAPTIONS_MISSING"),

      new Proof(video(12) + sound(12) + "-i s.srt -map 0:v -map 1:a " + X264 + "-b:v 300k " + KEYS + VOD + MASTER + "{} v%v.m3u8")
          .file("s.srt", SUBTITLES, SUBTITLES)
          .wrong("-var_stream_map v:0,a:0")
          .right("-map 2:s -c:s webvtt -var_stream_map v:0,a:0,s:0,sgroup:subs,language:en")
          .finds(APPLE, "APPLE_CAPTIONS_MISSING"),

      new Proof(video(12) + sound(12) + "-i s.srt -map 0:v -map 1:a -map 2:s " + X264 + "-b:v 300k -c:s webvtt " + KEYS + VOD + MASTER
          + "-var_stream_map v:0,a:0,s:0,sgroup:subs,language:en v%v.m3u8")
          .file("s.srt", SUBTITLES, SUBTITLES)
          .byHand("*.vtt", "WEBVTT", "$0\nX-TIMESTAMP-MAP=MPEGTS:126000,LOCAL:00:00:00.000", "X-TIMESTAMP-MAP=", "MPEGTS:126000",
              ",LOCAL:00:00:00.000")
          .finds("--subtitles", "WEBVTT_NO_TIMESTAMP_MAP"),
      new Proof(video(12) + sound(12) + "-i s.srt -map 0:v -map 1:a -map 2:s " + X264 + "-b:v 300k -c:s webvtt " + KEYS + VOD + FMP4 + MASTER
          + "-var_stream_map v:0,a:0,s:0,sgroup:subs,language:en v%v.m3u8")
          .file("s.srt", SUBTITLES, SUBTITLES)
          .byHand("*.vtt", "WEBVTT", "$0\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000", "X-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000")
          .finds("--subtitles", "WEBVTT_NO_TIMESTAMP_MAP"),

      new Proof(video(12) + lavfi("anoisesrc=color=pink:seed=1:sample_rate=48000:duration=12:amplitude=0.8")
          + lavfi("anoisesrc=color=pink:seed=1:sample_rate=48000:duration=12:amplitude=0.2") + "-map 0:v -map 1:a -map 0:v -map 2:a " + X264
          + "-b:v 300k " + KEYS + VOD + MASTER + "-hls_time 6 {} -var_stream_map 'v:0,a:0 v:1,a:1' v%v.m3u8")
          .right("-af loudnorm=I=-24:TP=-2 -ar 48000")
          .finds("--content --segments 2", "LOUDNESS_DIFFERS"),

      new Proof(video(6) + sound(18) + "-map 0:v -map 1:a " + X264 + "-b:v 300k " + KEYS + VOD + MASTER
          + "-var_stream_map 'v:0,agroup:audio a:0,agroup:audio,language:en,default:yes' {} v%v.m3u8")
          .right("-shortest")
          .finds("", "RENDITION_DURATION_MISMATCH"),

      new Proof(video(6) + X264 + KEYS + "-f mpegts first.ts", video(6) + X264 + KEYS + "{} -f mpegts second.ts")
          .file("index.m3u8", parts(), parts())
          .right("-output_ts_offset 6")
          .finds("--segments 2", "TIMESTAMPS_JUMP"),

      new Proof(lavfi("testsrc2=size=64x36:rate=2:duration=930") + X264 + KEYS + "-hls_time 6 -hls_flags omit_endlist {} index.m3u8")
          .wrong("-hls_list_size 2")
          .right("-hls_list_size 150")
          .finds(APPLE, "LIVE_WINDOW_TOO_SHORT", "APPLE_LIVE_WINDOW_SHORT"),

      new Proof(video(12) + X264 + KEYS + "{} index.m3u8")
          .given("index.m3u8", "#EXT-X-TARGETDURATION", "#EXT-X-DATERANGE:ID=\"ad\",START-DATE=\"2026-01-01T12:00:00Z\",DURATION=5\n$0")
          .wrong("-hls_flags omit_endlist")
          .right("-hls_flags omit_endlist+program_date_time")
          .finds(APPLE, "APPLE_LIVE_DATE_MISSING", "DATERANGE_WITHOUT_PROGRAM_DATE_TIME"),

      new Proof(video(40) + X264 + KEYS + "{} index.m3u8", video(6) + X264 + KEYS + "{} index.m3u8").live()
          .wrong("-hls_flags omit_endlist")
          .right("-hls_flags omit_endlist+append_list")
          .finds("--packager ffmpeg", "MEDIA_SEQUENCE_REGRESSED"),

      new Proof(video(6) + X264 + KEYS + VOD + "-hls_key_info_file key.info {} index.m3u8")
          .file("key.info", "key.bin\nkey.bin\n", "key.bin\nkey.bin\n")
          .right("-hls_flags periodic_rekey")
          .finds("", "SEC_KEY_IV_REUSED"),
      new Proof(video(6) + X264 + KEYS + VOD + "-hls_key_info_file key.info -hls_flags periodic_rekey index.m3u8")
          .file("key.info", "key.bin\nkey.bin\n000102030405060708090a0b0c0d0e0f\n", "key.bin\nkey.bin\n")
          .says("only two lines in the file for `-hls_key_info_file`")
          .finds("", "SEC_KEY_IV_REUSED"),

      new Proof(video(6) + X264 + KEYS + VOD + "-hls_key_info_file key.info -hls_flags periodic_rekey index.m3u8")
          .file("key.info", "http://example.com/film.key\nkey.bin\n", "https://example.com/film.key\nkey.bin\n")
          .says("The first line in the file for `-hls_key_info_file`", "`https`")
          .finds("--segments 0 --packager ffmpeg", "SEC_KEY_OVER_HTTP"),

      new Proof(video(6) + X264 + KEYS + VOD + "{} index.m3u8")
          .wrong("-hls_allow_cache 1")
          .finds("", "DEPRECATED_TAG"),
      new Proof(video(6) + X264 + KEYS + "{}")
          .wrong("-f segment -segment_time 2 -segment_list index.m3u8 s%d.ts")
          .right("-f hls index.m3u8")
          .finds("", "DEPRECATED_TAG"),

      new Proof(video(6) + X265 + "-tag:v hvc1 " + KEYS + VOD + FMP4 + "{} index.m3u8").corrected()
          .right("-x265-params bframes=0")
          .finds("", "FMP4_SDTP_EMPTY"),
      new Proof(video(6) + X265 + "-tag:v hvc1 " + KEYS + VOD + FMP4 + "index.m3u8").corrected()
          .byHand("init.mp4", "sdtp", "free", "`perl -pi -e 's/sdtp/free/g' init.mp4`")
          .finds("", "FMP4_SDTP_EMPTY"),

      new Proof(lavfi("testsrc2=size=320x180:rate=50:duration=6") + X264 + "-b:v 300k " + KEYS + VOD + MASTER + "index.m3u8")
          .given("master.m3u8", "BANDWIDTH=(\\d+)(?!.*AVERAGE)", "$0,AVERAGE-BANDWIDTH=$1") // FFmpeg writes it from version 7.1
          .byHand("master.m3u8", "(?m)^#EXT-X-STREAM-INF:.*$", "$0,FRAME-RATE=50.000", "`FRAME-RATE=25.000`")
          .finds(APPLE, "APPLE_ATTRIBUTE_MISSING", "FRAME_RATE_MISSING"),

      new Proof(video(6) + X264 + "-x264-params " + HDR + "-b:v 300k " + KEYS + VOD + MASTER + "index.m3u8")
          .byHand("master.m3u8", "(?m)^#EXT-X-STREAM-INF:.*$", "$0,VIDEO-RANGE=PQ", "`VIDEO-RANGE=PQ`")
          .finds("", "VIDEO_RANGE_MISMATCH"),
      new Proof(video(6) + "-map 0:v -map 0:v " + X264 + "-x264-params:v:0 " + HDR + "-b:v 300k " + KEYS + VOD + MASTER
          + "-var_stream_map 'v:0 v:1' v%v.m3u8")
          .given("master.m3u8", "#EXT-X-STREAM-INF:(?=.*\\Rv0\\.)", "$0VIDEO-RANGE=PQ,")
          .byHand("master.m3u8", "(?m)^#EXT-X-STREAM-INF:(?!VIDEO-RANGE).*$", "$0,VIDEO-RANGE=SDR", "`VIDEO-RANGE=SDR`")
          .finds(APPLE, "APPLE_VIDEO_RANGE_MISSING"),

      new Proof(video(6) + X264 + "-b:v 300k " + KEYS + VOD + MASTER + "{} index.m3u8")
          .right("-hls_flags independent_segments")
          .byHand("master.m3u8", "#EXTM3U", "$0\n#EXT-X-INDEPENDENT-SEGMENTS", "`#EXT-X-INDEPENDENT-SEGMENTS`")
          .finds(APPLE, "APPLE_INDEPENDENT_SEGMENTS_MISSING"));

  /** A playlist for segments that come from two runs. */
  private static String parts() {
    return "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n"
        + "#EXTINF:6,\nfirst.ts\n#EXTINF:6,\nsecond.ts\n#EXT-X-ENDLIST\n";
  }

  // ---------------------------------------------------------------- the tests

  @TempDir
  static Path temp;

  private static final ExecutorService POOL = Executors.newFixedThreadPool(4);

  /** The reports about both streams of each proof. All are made at the same time, four of them at once. */
  private static Map<Proof, List<Future<List<Report>>>> made;

  private static synchronized List<Future<List<Report>>> made(Proof p) {
    if (made == null) {
      made = new HashMap<>();
      for (Proof x : PROOFS) {
        made.put(x, List.of(POOL.submit(() -> x.make(false)), POOL.submit(() -> x.make(true))));
      }
    }
    return made.get(p);
  }

  /** Nothing may write into the folder any more when it is deleted. */
  @AfterAll
  static void stop() throws Exception {
    POOL.shutdownNow();
    assertTrue(POOL.awaitTermination(TimeLimit.seconds(20).toSeconds(), TimeUnit.SECONDS), "FFmpeg still runs");
  }

  static Stream<Proof> proofs() {
    return PROOFS.stream();
  }

  @ParameterizedTest
  @MethodSource("proofs")
  void theSettingHelps(Proof p) throws Exception {
    assumeFfmpeg();
    assumeTrue(version() >= p.since, "this version can't make the wrong stream");
    List<Report> wrong = await(made(p).get(0));
    for (int i = 0; i < p.findings.size(); i++) {
      Report r = wrong.get(i);
      for (String code : p.findings.get(i).codes()) {
        assumeTrue(!p.corrected || r.findings().containsKey(code), "this version makes it right without the setting");
        assertTrue(r.findings().containsKey(code), () -> code + " isn't there without the setting, only " + r.findings());
        assertEquals(row(code), r.advice().get(code), "what the report says to change");
      }
    }
    List<Report> right = await(made(p).get(1));
    for (int i = 0; i < p.findings.size(); i++) {
      Report r = right.get(i);
      for (String code : p.findings.get(i).codes()) {
        assertFalse(r.findings().containsKey(code), () -> "The setting doesn't help, " + code + " is still there: " + r.findings().get(code));
      }
    }
  }

  /** What a proof changes in the command is what the table says. */
  @ParameterizedTest
  @MethodSource("proofs")
  void theTableSaysIt(Proof p) {
    String rows = p.codes().map(FfmpegSettingsTest::row).distinct().collect(Collectors.joining(" "));
    List<String> named = parts(code(rows));
    List<String> wrong = parts(words(p.wrong));
    List<String> right = parts(words(p.right));
    for (String option : minus(right, wrong)) {
      assertTrue(named.contains(option), () -> p + ": the table doesn't say " + option + ", only " + named);
    }
    List<String> gone = minus(wrong, right);
    if (right.isEmpty() || gone.stream().anyMatch(o -> o.startsWith("-"))) {
      assertTrue(gone.isEmpty() || gone.stream().anyMatch(named::contains), () -> p + ": the table doesn't say " + gone + ", only " + named);
    }
    p.says.forEach(text -> assertTrue(rows.contains(text), () -> p + ": the table doesn't say " + text + ", only " + rows));
  }

  /** A new setting for FFmpeg needs a new proof. */
  @Test
  void eachSettingHasAProof() throws Exception {
    List<Setting> table = Packagers.parse(Files.readString(GUIDE)).get("FFmpeg");
    Set<String> proven = PROOFS.stream().flatMap(Proof::codes).collect(Collectors.toCollection(TreeSet::new));
    proven.addAll(UNPROVEN.keySet());
    assertEquals(table.stream().flatMap(s -> s.codes().stream()).collect(Collectors.toCollection(TreeSet::new)), proven);
    for (Setting s : table) {
      Set<String> tried = PROOFS.stream().filter(p -> p.codes().anyMatch(s.codes()::contains))
          .flatMap(p -> Stream.concat(p.commands.stream(), Stream.of(p.wrong, p.right)))
          .flatMap(c -> parts(words(c)).stream()).collect(Collectors.toSet());
      tried.addAll(UNUSED);
      if (!UNPROVEN.keySet().containsAll(s.codes())) {
        List<String> untried = parts(code(s.text())).stream().filter(o -> o.matches("-[a-z].*") && !tried.contains(o)).toList();
        assertEquals(List.of(), untried, s.codes().toString());
      }
    }
  }

  /** From version 7.1, the bitrates in the master playlist are those of the segments. Before it, they are what the options say. */
  @Test
  void bitrates() throws Exception {
    assumeFfmpeg();
    Path dir = Files.createDirectory(temp.resolve("bitrates"));
    ffmpeg(dir, words(lavfi("color=black:size=320x180:rate=25:duration=12") + sound(12) + X264 + "-b:v 500k " + KEYS + VOD + MASTER
        + "-hls_time 6 -hls_flags single_file index.m3u8"), true);
    boolean measures = version() >= 701;
    assertEquals(measures, Files.readString(dir.resolve("master.m3u8")).contains("AVERAGE-BANDWIDTH"));
    Report r = check(dir, APPLE, "master.m3u8");
    assertEquals(!measures, r.findings().containsKey("APPLE_BANDWIDTH_INACCURATE"), r.toString());
    assertEquals(measures ? null : row("APPLE_BANDWIDTH_INACCURATE"), r.advice().get("APPLE_BANDWIDTH_INACCURATE"));
  }

  /**
   * With the sound in segments of its own, version 7.1 or later measures the video alone. So an update doesn't help, and the report must say what
   * does.
   */
  @Test
  void bitratesWithSeparateSound() throws Exception {
    assumeFfmpeg();
    Path dir = Files.createDirectory(temp.resolve("separate"));
    ffmpeg(dir, words(video(12) + sound(12) + "-map 0:v -map 1:a " + X264 + "-b:v 300k -maxrate 330k -bufsize 330k -b:a 128k -ac 2 " + KEYS + VOD
        + FMP4 + MASTER + "-hls_time 6 -hls_flags single_file "
        + "-var_stream_map 'v:0,agroup:audio a:0,agroup:audio,language:en,default:yes' v%v.m3u8"), true);
    Report r = check(dir, APPLE, "master.m3u8");
    assumeTrue(r.findings().containsKey("APPLE_BANDWIDTH_INACCURATE"), "this version adds the sound");
    assertTrue(r.advice().containsKey("APPLE_BANDWIDTH_INACCURATE"), () -> "Nothing says what to change for: "
        + r.findings().get("APPLE_BANDWIDTH_INACCURATE"));
  }

  /** The report says the same about the program as the program does. */
  @Test
  void versionInTheReport() throws Exception {
    assumeFfmpeg();
    Path dir = Files.createDirectory(temp.resolve("version"));
    ffmpeg(dir, words(video(2) + X264 + VOD + FMP4 + "new.m3u8"), true);
    ffmpeg(dir, words(video(2) + X264 + VOD + "old.m3u8"), true);
    Matcher library = Pattern.compile("libavformat +(\\d+)\\. *(\\d+)\\. *(\\d+)").matcher(banner());
    assertTrue(library.find(), banner());
    String version = Packagers.ffmpeg(library.group(1) + "." + library.group(2) + "." + library.group(3));
    JsonNode made = report(dir, "", "new.m3u8").get("packagers").get(0);
    assertEquals(List.of("ffmpeg", version, "the initialization section"), List.of(made.get("id").asText(), made.get("version").asText(),
        made.get("namedIn").asText()));
    // The table of versions may not have a new release yet, but what it has must be right.
    String release = version.replaceFirst(" ?\\(.*", "");
    assertTrue(release.isEmpty() || version() == Integer.MAX_VALUE || number(release) == version(), version + " for " + banner().lines().findFirst());

    made = report(dir, "", "old.m3u8").get("packagers").get(0);
    assertEquals(List.of("ffmpeg", "the service information in the segments"), List.of(made.get("id").asText(), made.get("namedIn").asText()));
    assertFalse(made.has("version"), made.toString());
  }

  /** The film at the beginning of the guide. */
  @Test
  void theFilmInTheGuide() throws Exception {
    assumeFfmpeg();
    String guide = Files.readString(GUIDE);
    String options = "-c:v libx265 -hls_segment_type fmp4";
    assertTrue(guide.contains("`" + options + "` and nothing else"), guide.substring(0, 800));
    Path dir = Files.createDirectory(temp.resolve("film"));
    ffmpeg(dir, words(video(6) + sound(6) + options + " -b:v 500k " + VOD + MASTER + "index.m3u8"), true);
    Set<String> found = new TreeSet<>(check(dir, "", "master.m3u8").findings().keySet());
    assumeTrue(found.contains("FMP4_SDTP_EMPTY"), "this version is corrected");
    if (version() < 701) {
      found.remove("BANDWIDTH_EXCEEDED"); // it doesn't measure the segments
    }
    assertEquals(Set.of("FMP4_SDTP_EMPTY", "CODECS_MISSING"), found);
  }

  /** The one that the guide recommends for a whole film. */
  @Test
  void theCompleteCommand() throws Exception {
    assumeFfmpeg();
    String guide = Files.readString(GUIDE);
    int from = guide.indexOf("```sh\nffmpeg -i input.mp4 \\");
    assertTrue(from > 0, "the command isn't there");
    List<String> command = words(guide.substring(from + 6, guide.indexOf("\n```", from)).replaceAll("\\\\\\R", " "));
    Path dir = Files.createDirectory(temp.resolve("complete"));
    ffmpeg(dir, words(lavfi("testsrc2=size=1920x1080:rate=25:duration=8") + sound(8) + X264 + "-g 300 input.mp4"), true);
    ffmpeg(dir, command.subList(1, command.size()), true);

    Set<String> missing = Set.of("APPLE_IFRAMES_MISSING", "APPLE_ATTRIBUTE_MISSING", "APPLE_INDEPENDENT_SEGMENTS_MISSING",
        "APPLE_TOP_RESOLUTION_ONCE", "APPLE_CAPTIONS_MISSING");
    Map<String, Set<String>> expected = Map.of("--segments 2", Set.of(), CMAF + " --segments 2", Set.of(), APPLE + " --segments 2", missing);
    for (Map.Entry<String, Set<String>> e : expected.entrySet()) {
      Report r = check(dir, e.getKey(), "master.m3u8");
      Set<String> found = new TreeSet<>(r.findings().keySet());
      if (version() < 701) { // the guide says that it needs 7.1, because older ones don't measure the segments
        found.removeAll(Set.of("BANDWIDTH_EXCEEDED", "APPLE_BANDWIDTH_INACCURATE"));
      }
      assertEquals(new TreeSet<>(e.getValue()), found, () -> e.getKey() + ": " + r.findings());
    }
  }

  // ---------------------------------------------------------------- what the table says

  private static String row(String code) {
    return Packagers.settings(code).get("FFmpeg");
  }

  /** The first example with bitrates. */
  private static String example(String code) {
    return Pattern.compile("`(-[^`]*\\d0k[^`]*)`").matcher(row(code)).results().map(m -> m.group(1)).findFirst()
        .orElseThrow(() -> new AssertionError("There is no example for " + code));
  }

  /** For small pictures, a tenth of the bitrates is as much. */
  private static String tenth(String options) {
    return options.replaceAll("0k\\b", "k");
  }

  /** The words between backticks. */
  private static List<String> code(String text) {
    return Pattern.compile("`([^`]+)`").matcher(text).results().flatMap(m -> words(m.group(1)).stream()).toList();
  }

  /** Splits a command at the spaces outside of quotes, as a shell does. */
  private static List<String> words(String command) {
    return Pattern.compile("(?:[^\\s\"']|\"[^\"]*\"|'[^']*')+").matcher(command).results().map(m -> m.group().replaceAll("[\"']", "")).toList();
  }

  /**
   * The same in a form that can be compared. The number of a stream, a bitrate and the size of the picture are examples, so they may differ. Flags
   * and the parts of a stream map stand alone. Which streams there are and how long the parts before were isn't a setting.
   */
  private static List<String> parts(List<String> words) {
    List<String> out = new ArrayList<>();
    for (int i = 0; i < words.size(); i++) {
      String before = i == 0 ? "" : words.get(i - 1);
      String word = words.get(i);
      if (word.equals("-map") || before.equals("-map") || before.equals("-output_ts_offset") || word.equals("{}")) {
        continue;
      }
      if (word.startsWith("-")) {
        out.add(word.replaceFirst("(:[vas])?(:\\d+)?$", ""));
      } else if (before.equals("-hls_flags")) {
        out.addAll(List.of(word.split("\\+")));
      } else if (before.endsWith("_stream_map") || word.matches("[a-z]+:\\w*")) {
        Stream.of(word.split("[ ,]")).filter(p -> !p.matches("[vas]:\\d+")).map(p -> p.replaceFirst("^(language|default):.*", "$1:"))
            .forEach(out::add);
      } else {
        out.add(word.replaceFirst("^\\d+k$", "0k").replaceFirst("^(scale=-2:)\\d+$", "$1"));
      }
    }
    return out;
  }

  /** What is only in the first command. The groups of a stream map are there several times. */
  private static List<String> minus(List<String> a, List<String> b) {
    List<String> out = new ArrayList<>(a);
    b.forEach(out::remove);
    out.removeIf(x -> x.matches("[a-z]+:.*") && b.contains(x));
    return out;
  }

  // ---------------------------------------------------------------- FFmpeg

  private static String banner;

  private static synchronized String banner() throws Exception {
    if (banner == null) {
      Process p = new ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start();
      banner = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }
    return banner;
  }

  /** Such as 601 for 6.1. A build without a number is made from the newest source. */
  private static int version() throws Exception {
    Matcher m = Pattern.compile("^ffmpeg version n?(\\d+\\.\\d+)").matcher(banner());
    return m.find() ? number(m.group(1)) : Integer.MAX_VALUE;
  }

  private static int number(String release) {
    String[] parts = release.split("\\.");
    return Integer.parseInt(parts[0]) * 100 + Integer.parseInt(parts[1]);
  }

  /** @param required whether the command must work. An encoder may be missing in any case, and a newer version may have lost an option. */
  private static void ffmpeg(Path dir, List<String> arguments, boolean required) throws Exception {
    List<String> command = new ArrayList<>(List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y"));
    command.addAll(arguments);
    Path log = Files.createTempFile(dir, "ffmpeg", ".log");
    Process p = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    try {
      assertTrue(p.waitFor(TimeLimit.seconds(30).toSeconds(), TimeUnit.SECONDS), () -> "It takes too long: " + String.join(" ", command));
    } finally {
      p.destroyForcibly().waitFor(TimeLimit.seconds(10).toSeconds(), TimeUnit.SECONDS);
    }
    if (p.exitValue() != 0) {
      String said = Files.readString(log, StandardCharsets.ISO_8859_1);
      assumeFalse(said.contains("Unknown encoder"), said);
      assumeFalse(!required && said.contains("Unrecognized option"), said);
      fail(String.join(" ", command) + "\n" + said);
    }
  }

  /** Video with closed captions in front of each picture. */
  private static synchronized void makeCaptions() throws Exception {
    if (Files.exists(temp.resolve("captions.h264"))) {
      return;
    }
    ffmpeg(temp, words(video(8) + X264 + "-bf 0 -f h264 plain.h264"), true);
    byte[] video = Files.readAllBytes(temp.resolve("plain.h264"));
    byte[] picture = CaptionMedia.picture(false, CaptionMedia.analogText(1));
    byte[] message = Arrays.copyOf(picture, picture.length - CaptionMedia.plain(false).length);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int written = 0;
    for (int i = 0; i + 4 < video.length; i++) {
      int type = video[i + 3] & 0x1F;
      if (video[i] == 0 && video[i + 1] == 0 && video[i + 2] == 1 && (type == 1 || type == 5) && video[i + 4] < 0) { // the first slice of a picture
        out.write(video, written, i - written);
        out.writeBytes(message);
        written = i;
      }
    }
    out.write(video, written, video.length - written);
    Files.write(temp.resolve("captions.h264"), out.toByteArray());
  }

  // ---------------------------------------------------------------- the analyzer

  /**
   * What the analyzer says about a stream.
   *
   * @param findings what they say, by their codes
   * @param advice   what to change in FFmpeg, by the code
   */
  private record Report(Map<String, String> findings, Map<String, String> advice) {}

  private static JsonNode report(Path dir, String options, String file) throws Exception {
    List<String> arguments = new ArrayList<>(List.of("--no-ai", "-q", "-f", "json"));
    arguments.addAll(words(options));
    arguments.add(dir.resolve(file).toString());
    return JSON.readTree(MainTestAccess.output(dir, arguments));
  }

  private static Report check(Path dir, String options, String file) throws Exception {
    JsonNode report = report(dir, options, file);
    Map<String, String> findings = new TreeMap<>();
    report.get("findings").forEach(f -> findings.merge(f.get("code").asText(), f.get("message").asText(), (a, b) -> a + " " + b));
    Map<String, String> advice = new LinkedHashMap<>();
    report.path("packagers").forEach(p -> p.path("settings").forEach(
        s -> s.get("codes").forEach(c -> advice.put(c.asText(), s.get("text").asText()))));
    return new Report(findings, advice);
  }

  /** Waits for a result. A stream that this version of FFmpeg can't make skips the test. */
  private static <T> T await(Future<T> result) throws Exception {
    try {
      return result.get(TimeLimit.seconds(60).toSeconds(), TimeUnit.SECONDS);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof Error error) {
        throw error;
      }
      throw e.getCause() instanceof RuntimeException problem ? problem : e; // JUnit skips a test with one of these
    }
  }

  // ---------------------------------------------------------------- one proof

  /** What the analyzer finds in the wrong stream with these options, and not in the right one. */
  private record Findings(String options, List<String> codes) {}

  /** A change in the files with this name. Bytes stay as they are. */
  private record Edit(String files, String what, String with) {

    void in(Path dir, boolean needed) throws Exception {
      try (DirectoryStream<Path> all = Files.newDirectoryStream(dir, files)) {
        for (Path file : all) {
          String text = Files.readString(file, StandardCharsets.ISO_8859_1);
          String changed = text.replaceAll(what, with);
          assertFalse(needed && text.equals(changed), () -> "There is no " + what + " in " + file.getFileName());
          Files.writeString(file, changed, StandardCharsets.ISO_8859_1);
        }
      }
    }
  }

  /** Two streams that differ in one setting. It stands for {} in the command. */
  private static final class Proof {

    final List<String> commands;
    final List<Findings> findings = new ArrayList<>();
    final List<String> says = new ArrayList<>();
    String wrong = "";
    String right = "";
    int since;
    boolean corrected;
    private boolean live;
    private final Map<String, List<String>> files = new LinkedHashMap<>();
    private final List<Edit> given = new ArrayList<>();
    private final List<Edit> byHand = new ArrayList<>();

    /** @param commands what comes after "ffmpeg". Several of them run one after the other. */
    Proof(String... commands) {
      this.commands = List.of(commands);
    }

    Proof wrong(String options) {
      wrong = options;
      return this;
    }

    Proof right(String options) {
      right = options;
      return this;
    }

    Proof finds(String options, String... codes) {
      findings.add(new Findings(options, List.of(codes)));
      return this;
    }

    /** A file that FFmpeg reads, or that isn't made by it. */
    Proof file(String name, String wrong, String right) {
      files.put(name, List.of(wrong, right));
      return this;
    }

    /** A change in both streams. */
    Proof given(String files, String what, String with) {
      given.add(new Edit(files, what, with));
      return this;
    }

    /** What the table says to add by hand. */
    Proof byHand(String files, String what, String with, String... says) {
      byHand.add(new Edit(files, what, with));
      return says(says);
    }

    /** What the table must say, because it isn't an option. */
    Proof says(String... texts) {
      says.addAll(List.of(texts));
      return this;
    }

    /** The playlist is loaded after each command, as by a player. */
    Proof live() {
      live = true;
      return this;
    }

    /** The first version of FFmpeg that can make the wrong stream, such as 701 for 7.1. */
    Proof since(int version) {
      since = version;
      return this;
    }

    /** Newer versions of FFmpeg do it right without the setting. */
    Proof corrected() {
      corrected = true;
      return this;
    }

    Stream<String> codes() {
      return findings.stream().flatMap(f -> f.codes().stream());
    }

    List<Report> make(boolean good) throws Exception {
      if (version() < since) {
        return List.of();
      }
      Path dir = Files.createDirectory(temp.resolve(PROOFS.indexOf(this) + (good ? "-right" : "-wrong")));
      Files.write(dir.resolve("key.bin"), new byte[16]);
      for (Map.Entry<String, List<String>> f : files.entrySet()) {
        Files.writeString(dir.resolve(f.getKey()), f.getValue().get(good ? 1 : 0));
      }
      Har player = new Har();
      for (int i = 0; i < commands.size(); i++) {
        if (commands.get(i).contains(CAPTIONED)) {
          makeCaptions();
        }
        ffmpeg(dir, words(commands.get(i).replace("{}", good ? right : wrong)), good);
        if (live) {
          player.at(i * 10).playlist("https://example.com/live/index.m3u8", Files.readAllLines(dir.resolve("index.m3u8")).toArray(String[]::new));
        }
      }
      for (Edit e : given) {
        e.in(dir, false);
      }
      for (Edit e : good ? byHand : List.<Edit>of()) {
        e.in(dir, true);
      }
      if (live) {
        player.write(dir.resolve("player.har"));
      }
      String file = live ? "player.har" : Files.exists(dir.resolve("master.m3u8")) ? "master.m3u8" : "index.m3u8";
      List<Report> out = new ArrayList<>();
      for (Findings f : findings) {
        out.add(check(dir, f.options(), file));
      }
      return out;
    }

    @Override
    public String toString() {
      return codes().collect(Collectors.joining(", ")) + ": " + (right.isEmpty() ? "no " + wrong : right);
    }
  }
}
