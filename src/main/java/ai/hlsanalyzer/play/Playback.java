package ai.hlsanalyzer.play;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * How a stream would play on one connection.
 *
 * @param network   its name
 * @param startup   seconds until the first picture, or null when nothing ever arrived
 * @param stalls    where playback stopped, without the start
 * @param seconds   how much of the stream was played
 * @param kbps      the average bitrate of what was played
 * @param switches  how often the quality changed
 * @param watched   how long each quality was on screen, the highest first
 * @param wastedKb  loaded and thrown away, because the player gave up on a segment
 * @param loads     every segment in the order of loading
 * @param finished  false when the connection was too slow to get to the end
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Playback(String network, Double startup, List<Stall> stalls, double seconds, double kbps, int switches, List<Watched> watched,
                       double wastedKb, List<Load> loads, boolean finished) {

  /** @param at when it happened, in seconds after pressing play */
  public record Stall(double at, double seconds) {}

  public record Watched(String quality, double seconds) {}

  /**
   * @param from    when the request was sent
   * @param to      when the last byte arrived, or when the player gave up
   * @param at      where the part that is new to the buffer begins in the stream
   * @param seconds how long that part is. It is the whole segment, unless the qualities are cut at different times
   */
  public record Load(String quality, double from, double to, double at, double seconds, long bytes, boolean abandoned) {}

  public double stalled() {
    return Math.round(stalls.stream().mapToDouble(Stall::seconds).sum() * 100) / 100.0;
  }
}
