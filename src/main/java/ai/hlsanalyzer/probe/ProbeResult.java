package ai.hlsanalyzer.probe;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** What ffprobe reported about one media segment. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProbeResult(String formatName, Double duration, Double startTime, List<StreamInfo> streams) {

  /** One elementary stream. Fields are null when ffprobe did not report them. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record StreamInfo(String type, String codec, String profile, Integer width, Integer height,
                           String frameRate, Integer channels, Integer sampleRate) {}

  public List<StreamInfo> ofType(String type) {
    return streams.stream().filter(s -> type.equals(s.type())).toList();
  }
}
