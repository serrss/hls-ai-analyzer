package ai.hlsanalyzer.players;

import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * Whether one player plays the stream, by what its makers write about it.
 *
 * @param id        its name for {@code --players}
 * @param version   the version, or the range of versions, that this is about, or null when the documentation names none
 * @param modelYear the oldest model year of a TV that somebody asked for, or null
 * @param since     the first version of a TV's system that plays the stream, or null when there are no such versions
 * @param year      the model year of {@code since}, or null
 * @param points    what is different in this player
 * @param sources   where its makers say so
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlayerReport(String id, String name, String version, Integer modelYear, Plays plays, String since, Integer year, List<Point> points,
                           List<String> sources) {

  public enum Plays {
    YES,
    /** Some qualities, some of the sound or the subtitles aren't played. */
    PARTLY,
    /** It depends on the device, or nobody says it: neither the documentation nor the stream. */
    MAYBE,
    NO
  }

  public enum Kind {
    /** What isn't played, and why. */
    NOT_PLAYED,
    /** What only newer models play. */
    NEWER,
    DEPENDS,
    /** What the app has to do. */
    APP,
    /** What the player doesn't know and leaves out. */
    IGNORED,
    NOT_DOCUMENTED
  }

  public record Point(Kind kind, String text) {}

  /** The same with the credentials hidden that a playlist can have in its attributes. */
  public PlayerReport redacted() {
    return new PlayerReport(id, name, version, modelYear, plays, since, year, points.stream().map(p -> new Point(p.kind(), Secrets.redact(p.text()))).toList(), sources);
  }

  /** Such as "yes, from 2020". */
  public String verdict() {
    String word = switch (plays) {
      case YES -> "yes";
      case PARTLY -> "partly";
      case MAYBE -> "maybe";
      case NO -> "no";
    };
    return year == null ? word : word + ", from " + year;
  }
}
