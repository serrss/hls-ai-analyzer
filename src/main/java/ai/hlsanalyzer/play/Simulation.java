package ai.hlsanalyzer.play;

import ai.hlsanalyzer.validate.Finding;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.List;

/**
 * Result of {@code --simulate}: how the stream plays on several connections.
 *
 * @param qualities those the player chose from, from the lowest to the highest
 * @param first     the one it started with
 * @param seconds   how much of the stream was played
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Simulation(List<Quality> qualities, String first, double seconds, List<Playback> connections, @JsonIgnore List<Finding> findings,
                         @JsonIgnore List<String> notes) {

  /** @param averageKbps what its segments really need, sound included */
  public record Quality(String name, long kbps, long averageKbps) {}

  /** @param source the playlist that the findings are about */
  public static Simulation of(Ladder ladder, List<Network> networks, String source) {
    List<Playback> all = new ArrayList<>();
    List<Finding> findings = new ArrayList<>();
    List<String> notes = new ArrayList<>();
    if (ladder.qualities().isEmpty()) {
      notes.add("Nothing to play: no playlist with segments and a BANDWIDTH could be loaded.");
      return new Simulation(List.of(), null, 0, List.of(), List.of(), notes);
    }
    for (Network n : networks) {
      Playback p = Player.play(ladder, n);
      all.add(p);
      findings.addAll(PlayRules.check(ladder, n, p, source));
    }
    double seconds = ladder.qualities().stream().mapToDouble(Ladder.Quality::seconds).min().orElse(0);
    if (ladder.cut()) {
      notes.add("The simulation plays the first " + Math.round(seconds) + " seconds.");
    }
    if (ladder.estimated() > 0) {
      notes.add("The size of " + ladder.estimated() + " segments is not known, so the simulation takes it from the declared bandwidth.");
    }
    if (ladder.live()) {
      notes.add("A live stream is simulated as if all of its segments were there already.");
    }
    return new Simulation(ladder.qualities().stream().map(q -> new Quality(q.name(), Math.round(q.kbps()),
        Math.round(q.pieces().stream().mapToDouble(Ladder.Piece::bytes).sum() * 8 / 1000 / q.seconds()))).toList(),
        ladder.qualities().get(ladder.first()).name(), Math.round(seconds * 100) / 100.0, List.copyOf(all), List.copyOf(findings), List.copyOf(notes));
  }
}
