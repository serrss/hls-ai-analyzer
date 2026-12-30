package ai.hlsanalyzer.probe;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * What ffprobe reported about one media segment.
 *
 * @param duration      the container duration ffprobe reports. For raw audio it is estimated from the
 *                      bitrate, and for MPEG-TS it spans every stream, data streams included.
 * @param mediaDuration how long the audio and video packets last: the longest per-stream span from
 *                      first packet to end of last packet. Null when no packet timing was read.
 * @param avOffset      when the segment has both audio and video, how many seconds after the video
 *                      the audio starts (negative when it starts before). Null otherwise.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProbeResult(String formatName, Double duration, Double startTime, List<StreamInfo> streams,
                          Double mediaDuration, Double avOffset, KeyFrames keyFrames) {

  public ProbeResult(String formatName, Double duration, Double startTime, List<StreamInfo> streams, Double mediaDuration,
                     Double avOffset) {
    this(formatName, duration, startTime, streams, mediaDuration, avOffset, null);
  }

  /**
   * Key frames of the first video stream.
   *
   * @param atStart    whether the segment begins with one
   * @param longestGap the longest time in seconds from one to the next or to the end of the segment, or null
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record KeyFrames(boolean atStart, Double longestGap) {}

  public ProbeResult(String formatName, Double duration, Double startTime, List<StreamInfo> streams) {
    this(formatName, duration, startTime, streams, null, null);
  }

  /**
   * One elementary stream. Fields are null when ffprobe did not report them.
   *
   * @param frameRate         what the stream says about itself, such as "30000/1001". In MPEG-TS it can be wrong.
   * @param picturesPerSecond how many there are, by the times of the packets. Null without enough of them.
   * @param transfer          how brightness is coded, such as "bt709" for SDR, "smpte2084" for PQ and "arib-std-b67" for HLG
   * @param fieldOrder        "progressive", or the order of the fields of interlaced video
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record StreamInfo(String type, String codec, String profile, Integer width, Integer height,
                           String frameRate, Integer channels, Integer sampleRate, Double picturesPerSecond, String transfer,
                           String fieldOrder) {

    public StreamInfo(String type, String codec, String profile, Integer width, Integer height, String frameRate,
                      Integer channels, Integer sampleRate) {
      this(type, codec, profile, width, height, frameRate, channels, sampleRate, null, null, null);
    }
  }

  /** The same when it is known better how long the media lasts, or when nobody knows (null). */
  ProbeResult lasting(Double seconds) {
    return new ProbeResult(formatName, seconds == null ? null : duration, startTime, streams, seconds, avOffset, keyFrames);
  }

  /**
   * The same when ffprobe took encrypted Dolby Vision for DV, the format of camcorders, which has the name dvh1 as well. Then it also guesses
   * the size from noise. HLS doesn't have DV.
   *
   * @param width  what the container says, or 0
   * @param height the same
   */
  ProbeResult dolbyVision(int width, int height) {
    return new ProbeResult(formatName, duration, startTime, streams.stream().map(s -> !"dvvideo".equals(s.codec()) ? s
        : new StreamInfo(s.type(), "hevc", null, width > 0 ? (Integer) width : null, height > 0 ? (Integer) height : null, s.frameRate(), s.channels(),
            s.sampleRate(), s.picturesPerSecond(), null, null)).toList(), mediaDuration, avOffset, keyFrames);
  }

  public List<StreamInfo> ofType(String type) {
    return streams.stream().filter(s -> type.equals(s.type())).toList();
  }
}
