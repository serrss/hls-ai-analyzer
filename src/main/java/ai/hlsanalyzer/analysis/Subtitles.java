package ai.hlsanalyzer.analysis;

import ai.hlsanalyzer.security.Secrets;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** What the subtitles say, for {@code --subtitles}. */
public record Subtitles(List<Track> tracks) {

  /**
   * One subtitle playlist.
   *
   * @param name                what viewers choose, or null when a media playlist was checked
   * @param language            the LANGUAGE that the playlist declares, or null
   * @param foundLanguage       the language of the text, or null when it is too short or not clear
   * @param texts               how many there are in the files that were read
   * @param lastText            when the last one appears, in seconds from the beginning of the playlist, or null without any
   * @param charactersPerSecond what viewers have to read while a text is there, for half of the texts, or null without any
   * @param files               how many were read
   * @param allFiles            how many the playlist has
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Track(String playlist, String name, String language, String foundLanguage, int texts, Double lastText, Double charactersPerSecond, int files,
                      int allFiles) {}

  /** For the reports. */
  @JsonIgnore
  public Table table() {
    List<List<String>> rows = new ArrayList<>();
    for (Track t : tracks) {
      rows.add(List.of(t.name() == null ? file(t.playlist()) : t.name(), t.language() == null ? "none" : t.language(),
          t.foundLanguage() == null ? "not clear" : Languages.nameOfText(t.foundLanguage(), t.language()), String.format(Locale.ROOT, "%,d text%s", t.texts(), t.texts() == 1 ? "" : "s"),
          t.lastText() == null ? "" : "until " + Loudness.clock(t.lastText()), t.charactersPerSecond() == null ? "" : String.format(Locale.ROOT, "%.0f characters/s", t.charactersPerSecond())));
    }
    return new Table("Subtitles", "The language is recognized by the words and letters of the text. The reading speed is the median.",
        List.of("Track", "LANGUAGE", "Text is in", "Texts", "Last text", "Reading speed"), rows);
  }

  /** The name of the file that an address leads to. */
  static String file(String address) {
    String path = address.split("[?#]", 2)[0];
    String file = path.substring(path.lastIndexOf('/') + 1);
    return file.isEmpty() ? address : file;
  }

  Subtitles redacted() {
    return new Subtitles(tracks.stream().map(t -> new Track(Secrets.redact(t.playlist()), Secrets.redact(t.name()), t.language(), t.foundLanguage(), t.texts(), t.lastText(),
        t.charactersPerSecond(), t.files(), t.allFiles())).toList());
  }
}
