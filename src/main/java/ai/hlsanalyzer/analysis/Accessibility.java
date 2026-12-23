package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Rendition;
import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

/**
 * What a stream declares for people who are deaf, hard of hearing or blind. It says what there is, not whether that is enough
 * for any law.
 *
 * @param closedCaptions   captions inside the video
 * @param sdhSubtitles     subtitles that also describe music and sounds
 * @param subtitles        all others that aren't only for foreign parts
 * @param audioDescription sound that describes the picture
 */
public record Accessibility(List<Offer> closedCaptions, List<Offer> sdhSubtitles, List<Offer> subtitles, List<Offer> audioDescription) {

  private static final String SPOKEN = "public.accessibility.transcribes-spoken-dialog";
  private static final String SOUNDS = "public.accessibility.describes-music-and-sound";
  private static final String DESCRIBES = "public.accessibility.describes-video";
  private static final String MACHINE = "public.machine-generated";
  private static final String EASY = "public.easy-to-read";

  /**
   * One rendition.
   *
   * @param language         null when the playlist doesn't say it
   * @param channel          where closed captions are in the video, or null
   * @param machineGenerated whether software wrote or spoke it, or null when nothing says so
   * @param easyToRead       whether it is simplified, or null when nothing says so
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Offer(String language, String name, String channel, Boolean machineGenerated, Boolean easyToRead) {

    /** "en (CC1, made by software)". */
    public String text() {
      List<String> more = new ArrayList<>();
      if (channel != null) {
        more.add(channel);
      }
      if (easyToRead != null) {
        more.add("easy to read");
      }
      if (machineGenerated != null) {
        more.add("made by software");
      }
      return (language != null ? language : name != null ? "\"" + name + "\"" : "unknown language") + (more.isEmpty() ? "" : " (" + String.join(", ", more) + ")");
    }
  }

  /** Something to show in one line. */
  public record Line(String title, List<Offer> offers) {

    private static final int MAX = 12;

    public String text() {
      List<String> all = offers.stream().map(Offer::text).distinct().toList();
      return all.isEmpty() ? "none" : String.join(", ", all.subList(0, Math.min(MAX, all.size()))) + (all.size() > MAX ? " and " + (all.size() - MAX) + " more" : "");
    }
  }

  static Accessibility of(Playlist master) {
    Predicate<Rendition> sdh = r -> has(r, SPOKEN) && has(r, SOUNDS);
    return new Accessibility(offers(master, "CLOSED-CAPTIONS", r -> true), offers(master, "SUBTITLES", sdh),
        offers(master, "SUBTITLES", r -> !sdh.test(r) && !"YES".equals(r.attributes().getOrNull("FORCED"))), offers(master, "AUDIO", r -> has(r, DESCRIBES)));
  }

  private static List<Offer> offers(Playlist master, String type, Predicate<Rendition> which) {
    return master.renditions().stream().filter(r -> type.equals(r.type()) && which.test(r)).map(r -> new Offer(r.attributes().getOrNull("LANGUAGE"), r.name(),
        type.equals("CLOSED-CAPTIONS") ? r.attributes().getOrNull("INSTREAM-ID") : null, has(r, MACHINE) ? true : null, has(r, EASY) ? true : null))
        .distinct().toList(); // each group has the same ones
  }

  private static boolean has(Rendition r, String characteristic) {
    return Arrays.stream(r.attributes().get("CHARACTERISTICS").orElse("").split(",")).anyMatch(c -> c.strip().equals(characteristic));
  }

  /** For the reports that people read. */
  public List<Line> lines() {
    return List.of(new Line("Closed captions", closedCaptions), new Line("SDH subtitles", sdhSubtitles), new Line("Other subtitles", subtitles),
        new Line("Audio description", audioDescription));
  }

  Accessibility redacted() {
    return new Accessibility(redacted(closedCaptions), redacted(sdhSubtitles), redacted(subtitles), redacted(audioDescription));
  }

  private static List<Offer> redacted(List<Offer> offers) {
    return offers.stream().map(o -> new Offer(Secrets.redact(o.language()), Secrets.redact(o.name()), o.channel(), o.machineGenerated(), o.easyToRead())).toList();
  }
}
