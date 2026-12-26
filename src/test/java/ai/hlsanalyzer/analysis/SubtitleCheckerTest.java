package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.CaptionMedia;
import ai.hlsanalyzer.testutil.Dialogs;
import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.Fixtures;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Each mistake that {@code --subtitles} looks for, and what is close to it but allowed. Playlists have segments of 6 s. */
class SubtitleCheckerTest {

  private static final String BASE = "https://cdn.example.com/film/";
  private static final int LENGTH = 6;

  private final MapFetcher net = new MapFetcher();
  private final List<String> renditions = new ArrayList<>();

  /** A text, in seconds from the beginning. */
  private record Cue(double from, double to, String text) {}

  /** How the files are made. */
  enum Files {
    /** WebVTT. A text that goes on in the next segment is in both of them, with its times. */
    WHOLE,
    /** WebVTT. A text ends with its segment and begins again in the next one. */
    CUT,
    /** IMSC in fMP4. */
    IMSC
  }

  // ---------------------------------------------------------------- a stream

  private static String time(double t) {
    long ms = Math.round(t * 1000);
    return String.format(Locale.ROOT, "%02d:%02d:%02d.%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000);
  }

  /** A playlist of {@code seconds}, with the video starting at 10 s. */
  private SubtitleCheckerTest playlist(String name, double seconds, Files how, List<Cue> cues) {
    boolean imsc = how == Files.IMSC;
    StringBuilder p = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n").append(imsc
        ? "#EXT-X-MAP:URI=\"init.mp4\"\n" : "");
    net.ok(BASE + "init.mp4", CaptionMedia.imscInit(), "video/mp4");
    for (int i = 0; i * LENGTH < seconds; i++) {
      double a = i * LENGTH;
      double b = a + LENGTH;
      StringBuilder text = new StringBuilder();
      for (Cue c : cues) {
        double from = how == Files.WHOLE ? c.from() : Math.max(a, c.from());
        double to = how == Files.WHOLE ? c.to() : Math.min(b, c.to());
        if (c.from() < b && c.to() > a) {
          text.append(imsc ? "<p begin=\"" + time(from + 10) + "\" end=\"" + time(to + 10) + "\">" + c.text().replace("&", "&amp;").replace("\n", "<br/>") + "</p>"
              : time(from) + " --> " + time(to) + "\n" + c.text() + "\n\n");
        }
      }
      String file = name + i + (imsc ? ".m4s" : ".vtt");
      byte[] content = imsc ? CaptionMedia.imsc(a + 10, LENGTH, CaptionMedia.ttml("", text.toString()))
          : ("WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:900000\n\n" + text).getBytes(StandardCharsets.UTF_8);
      net.ok(BASE + file, content, imsc ? "video/mp4" : "text/vtt");
      p.append("#EXTINF:6,\n").append(file).append('\n');
    }
    net.ok(BASE + name + ".m3u8", p + "#EXT-X-ENDLIST\n");
    return this;
  }

  private SubtitleCheckerTest playlist(String name, double seconds, List<Cue> cues) {
    return playlist(name, seconds, Files.WHOLE, cues);
  }

  /** One file for everything. */
  private SubtitleCheckerTest file(String name, int seconds, String header, List<Cue> cues) {
    StringBuilder text = new StringBuilder("WEBVTT\n" + header + "\n");
    cues.forEach(c -> text.append(time(c.from())).append(" --> ").append(time(c.to())).append('\n').append(c.text()).append("\n\n"));
    net.ok(BASE + name + ".vtt", text.toString().getBytes(StandardCharsets.UTF_8), "text/vtt");
    net.ok(BASE + name + ".m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:" + seconds + "\n#EXTINF:" + seconds + ",\n" + name + ".vtt\n#EXT-X-ENDLIST\n");
    return this;
  }

  private SubtitleCheckerTest file(String name, List<Cue> cues) {
    return file(name, 600, "", cues);
  }

  /** Subtitles that viewers can choose. */
  private SubtitleCheckerTest choice(String name, String language, String playlist, String... more) {
    renditions.add("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\"," + (name == null ? "" : "NAME=\"" + name + "\",") + (language == null ? "" : "LANGUAGE=\""
        + language + "\",") + (more.length == 0 ? "" : more[0] + ",") + "URI=\"" + playlist + ".m3u8\"");
    return this;
  }

  private AnalysisReport check() {
    net.ok(BASE + "master.m3u8", "#EXTM3U\n" + String.join("\n", renditions) + "\n#EXT-X-STREAM-INF:BANDWIDTH=1000000" + (renditions.isEmpty() ? ""
        : ",SUBTITLES=\"s\"") + "\nv.m3u8\n");
    net.ok(BASE + "v.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nv.ts\n#EXT-X-ENDLIST\n");
    return check("master.m3u8");
  }

  private AnalysisReport check(String playlist) {
    Analyzer analyzer = new Analyzer(net, new SegmentChecker(net, null, SegmentChecker.Sample.FIRST), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1),
        null);
    try {
      AnalysisReport report = analyzer.analyze(URI.create(BASE + playlist));
      return new SubtitleChecker(net, 4, null).check(report, analyzer.documents());
    } catch (FetchException e) {
      throw new AssertionError(e);
    }
  }

  private static List<Finding> about(AnalysisReport report) {
    return report.findings().stream().filter(f -> f.code().startsWith("SUBTITLES_") && !f.code().equals("SUBTITLES_GROUP_NOT_FOUND")).toList();
  }

  private void assertNothing() {
    assertEquals(List.of(), about(check()));
  }

  /** The only finding is this one, about the playlist {@code name}. */
  private void assertOnly(Severity severity, String code, String name, String message) {
    List<Finding> found = about(check());
    assertEquals(1, found.size(), Fixtures.describe(found));
    assertEquals(new Finding(severity, code, message, BASE + name + ".m3u8", null, null), found.get(0));
  }

  private static List<String> notes(AnalysisReport report) {
    return report.notes().stream().filter(n -> n.startsWith("--subtitles")).toList();
  }

  // ---------------------------------------------------------------- texts

  /** Each sentence of the dialog in a language for 3 s, every 4 s, again and again until the end. */
  private static List<Cue> dialog(String language, double from, double to) {
    String[] sentences = Dialogs.in(language).split(language.equals("th") ? " +" : "(?<=[.?!।۔؟。？;]) *");
    List<Cue> cues = new ArrayList<>();
    for (int i = 0; from + i * 4 + 3 <= to; i++) {
      cues.add(new Cue(from + i * 4, from + i * 4 + 3, sentences[i % sentences.length]));
    }
    return cues;
  }

  private static List<Cue> join(List<Cue> a, List<Cue> b) {
    return Stream.concat(a.stream(), b.stream()).toList();
  }

  /** One after the other, each for 3 s inside of its own segment. */
  private static List<Cue> lines(String... texts) {
    return IntStream.range(0, texts.length).mapToObj(i -> new Cue(7 + i * LENGTH, 10 + i * LENGTH, texts[i])).toList();
  }

  // ---------------------------------------------------------------- nothing wrong

  @Nested
  class NothingWrong {

    /** All languages in one stream, with their usual codes. */
    @ParameterizedTest
    @EnumSource(Files.class)
    void aFilmInManyLanguages(Files how) {
      for (String language : Dialogs.languages()) {
        playlist(language, 300, how, dialog(language, 0, 300)).choice(language, language, language);
      }
      AnalysisReport report = check();
      assertEquals(List.of(), about(report));
      assertEquals(List.of(), notes(report));
      assertEquals(Dialogs.languages().size(), report.subtitles().tracks().size());
    }

    /** As if everybody shouted, and with quotes. */
    @Test
    void inCapitals() {
      for (String language : Dialogs.languages()) {
        file(language, dialog(language, 0, 600).stream().map(c -> new Cue(c.from(), c.to(), "\"" + c.text().toUpperCase(Locale.forLanguageTag(language)) + "\""))
            .toList()).choice(language, language, language);
      }
      assertNothing();
    }

    /** The window of a channel that has been on air for days: segments and times have high numbers, and it begins in the middle of a sentence. */
    @Test
    void aLiveWindow() {
      for (String language : List.of("en", "de", "ja")) {
        StringBuilder p = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:50000\n");
        List<Cue> cues = dialog(language, 299_998, 300_300);
        for (int i = 0; i < 50; i++) {
          double a = 300_000 + i * LENGTH;
          StringBuilder text = new StringBuilder("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n\n");
          cues.stream().filter(c -> c.from() < a + LENGTH && c.to() > a)
              .forEach(c -> text.append(time(c.from())).append(" --> ").append(time(c.to())).append('\n').append(c.text()).append("\n\n"));
          net.ok(BASE + language + (50_000 + i) + ".vtt", text.toString().getBytes(StandardCharsets.UTF_8), "text/vtt");
          p.append("#EXTINF:6,\n").append(language).append(50_000 + i).append(".vtt\n");
        }
        net.ok(BASE + language + ".m3u8", p.toString());
        choice(language, language, language);
      }
      AnalysisReport report = check();
      assertEquals(List.of(), about(report));
      for (Subtitles.Track t : report.subtitles().tracks()) {
        assertEquals(t.language(), t.foundLanguage());
        assertEquals(75, t.texts(), "each text once, although it can be in two segments");
        assertEquals(297, t.lastText(), "seconds from the beginning of the window");
      }
    }

    @Test
    void withoutText() {
      assertNothingButNote(check(), "--subtitles: the stream has no subtitle playlists. Closed captions inside of the video aren't read.");
    }

    /** Closed captions have no playlist. */
    @Test
    void closedCaptions() {
      renditions.add("#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"c\",NAME=\"English\",LANGUAGE=\"en\",INSTREAM-ID=\"CC1\"");
      assertNothingButNote(check(), "--subtitles: the stream has no subtitle playlists. Closed captions inside of the video aren't read.");
    }

    private void assertNothingButNote(AnalysisReport report, String note) {
      assertEquals(List.of(), about(report));
      assertEquals(List.of(note), notes(report));
      assertNull(report.subtitles());
    }
  }

  // ---------------------------------------------------------------- SUBTITLES_LANGUAGE_DIFFERS

  @Nested
  class Language {

    @ParameterizedTest
    @EnumSource(Files.class)
    void theTextIsInAnotherOne(Files how) {
      playlist("en", 300, how, dialog("fr", 0, 300)).choice("English", "en", "en");
      assertOnly(Severity.WARNING, "SUBTITLES_LANGUAGE_DIFFERS", "en", "The subtitles \"English\" (en) are in French, but LANGUAGE says English.");
    }

    /** The most likely reason, when two of them have each other's text. */
    @Test
    void twoAreSwapped() {
      file("a", dialog("fr", 0, 600)).file("b", dialog("de", 0, 600)).file("c", dialog("en", 0, 600));
      choice("Deutsch", "de-AT", "a").choice("Français", "fre", "b").choice("English", "en", "c");
      assertEquals(List.of("The subtitles \"Deutsch\" (de-AT) are in French, but LANGUAGE says German. It looks as if they were swapped with \"Français\" (fre).",
          "The subtitles \"Français\" (fre) are in German, but LANGUAGE says French. It looks as if they were swapped with \"Deutsch\" (de-AT)."),
          about(check()).stream().map(Finding::message).toList());
    }

    /** The same file twice: the other one is right. */
    @Test
    void notSwappedWithOneThatIsRight() {
      file("a", dialog("en", 0, 600)).file("c", dialog("en", 0, 600)).choice("Deutsch", "de", "a").choice("English", "en", "c");
      assertOnly(Severity.WARNING, "SUBTITLES_LANGUAGE_DIFFERS", "a", "The subtitles \"Deutsch\" (de) are in English, but LANGUAGE says German.");
    }

    /** A mistake of its own, which the analysis reports, and none that the text can show. */
    @Test
    void noLanguageDeclared() {
      file("a", dialog("fr", 0, 600)).choice("Français", null, "a");
      AnalysisReport report = check();
      assertEquals(List.of(), about(report));
      assertEquals("fr", report.subtitles().tracks().get(0).foundLanguage());
    }

    /** Each has the text of the next one. No two of them have each other's. */
    @Test
    void threeInACircle() {
      file("a", dialog("fr", 0, 600)).file("b", dialog("en", 0, 600)).file("c", dialog("de", 0, 600)).choice("Deutsch", "de", "a").choice("Français", "fr", "b")
          .choice("English", "en", "c");
      assertEquals(List.of("The subtitles \"Deutsch\" (de) are in French, but LANGUAGE says German.",
          "The subtitles \"Français\" (fr) are in English, but LANGUAGE says French.", "The subtitles \"English\" (en) are in German, but LANGUAGE says English."),
          about(check()).stream().map(Finding::message).toList());
    }

    /** Signs and letters in the picture, translated: too little to be sure. */
    @Test
    void aFewSigns() {
      file("de", lines("CENTRAL STATION", "Dear John, I will come back on Monday. Yours, Mary", "The end")).choice("Deutsch (erzwungen)", "de", "de",
          "FORCED=YES,AUTOSELECT=YES");
      assertNothing();
    }

    /** Subtitles for two countries have both languages in each text, and LANGUAGE has room for one. */
    @ParameterizedTest
    @ValueSource(strings = {"en", "es"})
    void twoLanguagesInEachText(String declared) {
      List<Cue> english = dialog("en", 0, 600);
      List<Cue> spanish = dialog("es", 0, 600);
      file("a", IntStream.range(0, english.size()).mapToObj(i -> new Cue(i * 4, i * 4 + 3, english.get(i).text() + "\n" + spanish.get(i).text())).toList())
          .choice("English / Español", declared, "a");
      assertEquals(List.of(), Fixtures.withCode(check().findings(), "SUBTITLES_LANGUAGE_DIFFERS"));
    }
  }

  // ---------------------------------------------------------------- SUBTITLES_INCOMPLETE

  @Nested
  class Incomplete {

    /** The French subtitles, beside complete ones in English and German. */
    private void french(List<Cue> cues) {
      playlist("en", 1200, dialog("en", 0, 1200)).playlist("de", 1200, dialog("de", 0, 1200)).playlist("fr", 1200, cues);
      choice("English", "en", "en").choice("Deutsch", "de", "de").choice("Français", "fr", "fr");
    }

    private void assertFrench(String message) {
      assertOnly(Severity.WARNING, "SUBTITLES_INCOMPLETE", "fr", "The subtitles \"Français\" (fr) " + message);
    }

    @Test
    void noText() {
      french(List.of());
      assertFrench("have no text at all. The others have 300 or more there.");
    }

    @Test
    void noTextAtTheBeginning() {
      french(dialog("fr", 600, 1200));
      assertFrench("have no text until 10:03. The others have 150 or more there.");
    }

    @Test
    void noTextAtTheEnd() {
      french(dialog("fr", 0, 600));
      assertFrench("have no text after 9:57, and the stream ends at 20:00. The others have 150 or more there.");
    }

    @Test
    void noTextInBetween() {
      french(join(dialog("fr", 0, 300), dialog("fr", 600, 1200)));
      assertFrench("have no text from 4:57 to 10:03. The others have 75 or more there.");
    }

    /** With only one other, its name says more than "the others". */
    @Test
    void besideOneOtherLanguage() {
      playlist("en", 1200, dialog("en", 0, 1200)).playlist("fr", 1200, dialog("fr", 0, 600)).choice("English", "en", "en").choice("Français", "fr", "fr");
      assertFrench("have no text after 9:57, and the stream ends at 20:00. \"English\" (en) has 150 there.");
    }

    /** One file for the whole film, so the texts are where their times say. */
    @Test
    void inOneFile() {
      file("en", 1200, "", dialog("en", 0, 1200)).file("fr", 1200, "", dialog("fr", 0, 600)).choice("English", "en", "en").choice("Français", "fr", "fr");
      assertFrench("have no text after 9:56, and the stream ends at 20:00. \"English\" (en) has 150 there.");
    }

    /** All of them have nothing where nobody speaks. */
    @Test
    void aPartWithoutSpeech() {
      for (String language : List.of("en", "de", "fr")) {
        playlist(language, 1200, join(dialog(language, 0, 400), dialog(language, 900, 1200))).choice(language, language, language);
      }
      assertNothing();
    }

    /** A translation leaves out what is easy to understand, and signs. */
    @Test
    void aFewTextsMoreInTheOthers() {
      List<Cue> english = join(join(dialog("en", 0, 400), dialog("en", 600, 660)), dialog("en", 900, 1200));
      playlist("en", 1200, english).playlist("de", 1200, english).playlist("fr", 1200, join(dialog("fr", 0, 400), dialog("fr", 900, 1200)));
      choice("English", "en", "en").choice("English 2", "en", "de").choice("Français", "fr", "fr");
      assertNothing();
    }

    @Test
    void lessThanThreeMinutes() {
      french(join(dialog("fr", 0, 300), dialog("fr", 470, 1200)));
      assertNothing();
    }

    /** They only have the parts in another language. */
    @Test
    void forced() {
      playlist("en", 1200, dialog("en", 0, 1200)).playlist("de", 1200, dialog("de", 0, 1200)).playlist("fr", 1200, lines("GARE CENTRALE"));
      choice("English", "en", "en").choice("Deutsch", "de", "de").choice("Français", "fr", "fr", "FORCED=YES,AUTOSELECT=YES");
      assertNothing();
    }

    /** The picture itself has English text where the aliens speak, and only the German viewers get a translation there. */
    @Test
    void forcedOnesAreNoMeasure() {
      playlist("en", 1200, join(dialog("en", 0, 600), dialog("en", 900, 1200))).playlist("de", 1200, dialog("de", 600, 900));
      choice("English", "en", "en").choice("Deutsch", "de", "de", "FORCED=YES,AUTOSELECT=YES");
      assertNothing();
    }

    /** Then one of the others has nothing there either, and it is still true for both. */
    @Test
    void twoOfFourAreIncomplete() {
      playlist("it", 1200, dialog("it", 0, 600)).choice("Italiano", "it", "it");
      french(dialog("fr", 0, 600));
      assertEquals(List.of("The subtitles \"Français\" (fr) have no text after 9:57, and the stream ends at 20:00.",
          "The subtitles \"Italiano\" (it) have no text after 9:57, and the stream ends at 20:00."),
          about(check()).stream().map(f -> f.message().replaceAll(" The others.*", "")).sorted().toList());
    }

    /** With segments of two minutes, nobody knows where in them a text is, so one empty segment can be a hole of four minutes or of two. */
    @Test
    void longSegments() {
      for (String language : List.of("en", "de", "fr")) {
        StringBuilder p = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:120\n");
        for (int i = 0; i < 12; i++) {
          StringBuilder text = new StringBuilder("WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n\n");
          dialog(language, i * 120, i * 120 + 120).stream().filter(c -> !language.equals("fr") || c.from() < 600 || c.from() >= 720)
              .forEach(c -> text.append(time(c.from())).append(" --> ").append(time(c.to())).append('\n').append(c.text()).append("\n\n"));
          net.ok(BASE + language + i + ".vtt", text.toString().getBytes(StandardCharsets.UTF_8), "text/vtt");
          p.append("#EXTINF:120,\n").append(language).append(i).append(".vtt\n");
        }
        net.ok(BASE + language + ".m3u8", p + "#EXT-X-ENDLIST\n");
        choice(language, language, language);
      }
      assertNothing();
    }

    /** Nobody can tell whether a text is missing. */
    @Test
    void onlyOneLanguage() {
      playlist("fr", 1200, dialog("fr", 0, 300)).choice("Français", "fr", "fr");
      assertNothing();
      playlist("en", 1200, lines("CENTRAL STATION")).choice("English", "en", "en", "FORCED=YES,AUTOSELECT=YES");
      assertNothing();
    }

    /** Then the missing files are the reason, and the note says that. */
    @Test
    void someFilesAreMissing() {
      french(dialog("fr", 0, 1200));
      IntStream.range(50, 150).forEach(i -> net.status(BASE + "fr" + i + ".vtt", 404));
      AnalysisReport report = check();
      assertEquals(List.of(), about(report));
      assertEquals(1, notes(report).size(), notes(report).toString());
      assertTrue(notes(report).get(0).startsWith("--subtitles: some files of \"Français\" (fr) could not be read: ") && notes(report).get(0).contains("404"),
          notes(report).get(0));
    }

    /** With three of them, the one that has more is an exception. */
    @Test
    void lyricsInOneOfThree() {
      List<Cue> song = IntStream.range(0, 40).mapToObj(i -> new Cue(610 + i * 7, 614 + i * 7, "\u266A Line " + i + " of the song \u266A")).toList();
      playlist("en", 900, dialog("en", 0, 600)).playlist("de", 900, dialog("de", 0, 600)).playlist("sdh", 900, join(dialog("en", 0, 600), song));
      choice("English", "en", "en").choice("Deutsch", "de", "de").choice("English SDH", "en", "sdh",
          "CHARACTERISTICS=\"public.accessibility.describes-music-and-sound\"");
      assertNothing();
    }

    /** The usual choice for English: one for everybody, and one that also has the words of the song in the credits. The first one is complete. */
    @Test
    void lyricsInTheOnlyOther() {
      List<Cue> song = IntStream.range(0, 40).mapToObj(i -> new Cue(610 + i * 7, 614 + i * 7, "\u266A Line " + i + " of the song \u266A")).toList();
      playlist("en", 900, dialog("en", 0, 600)).playlist("sdh", 900, join(dialog("en", 0, 600), song));
      choice("English", "en", "en").choice("English SDH", "en", "sdh", "CHARACTERISTICS=\"public.accessibility.transcribes-spoken-dialog,"
          + "public.accessibility.describes-music-and-sound\"");
      assertNothing();
    }

    /** Subtitles for people who can't hear also have the songs, and what there is to hear. */
    @ParameterizedTest
    @ValueSource(strings = {"\u266A Line %d of the song \u266A", "\u266A Line %d\nof the song \u266A", "# Line %d of the song #", "[DOOR %d OPENS]", "- [Music %d]", "(dog barks %d times)"})
    void whatNobodySays(String text) {
      List<Cue> more = IntStream.range(0, 40).mapToObj(i -> new Cue(610 + i * 7, 614 + i * 7, text.formatted(i))).toList();
      playlist("en", 900, join(dialog("en", 0, 600), more)).playlist("fr", 900, dialog("fr", 0, 600));
      choice("English SDH", "en", "en").choice("Français", "fr", "fr");
      assertNothing();
    }

    /** A sound and a sentence, or a song that somebody talks about. */
    @ParameterizedTest
    @ValueSource(strings = {"(laughs) Tell me more, number %d.", "[Mary] Tell me more, number %d.", "Do you know \u266A number %d?"})
    void whatSomebodySaysBesides(String text) {
      List<Cue> more = IntStream.range(0, 40).mapToObj(i -> new Cue(610 + i * 7, 614 + i * 7, text.formatted(i))).toList();
      playlist("en", 900, join(dialog("en", 0, 600), more)).playlist("fr", 900, dialog("fr", 0, 600));
      choice("English SDH", "en", "en").choice("Français", "fr", "fr");
      assertFrench("have no text after 9:57, and the stream ends at 15:00. \"English SDH\" (en) has 40 there.");
    }

    /** Not every playlist says it with the attribute. */
    @ParameterizedTest
    @ValueSource(strings = {"Français (forced)", "French - Forced", "FORCED"})
    void forcedByTheirName(String name) {
      playlist("en", 1200, dialog("en", 0, 1200)).playlist("de", 1200, dialog("de", 0, 1200)).playlist("fr", 1200, lines("GARE CENTRALE"));
      choice("English", "en", "en").choice("Deutsch", "de", "de").choice(name, "fr", "fr");
      assertNothing();
    }

    /** It has the most text where nobody in the film speaks. */
    @Test
    void aCommentaryAsTheOnlyOther() {
      playlist("en", 1200, join(dialog("en", 0, 400), dialog("en", 800, 1200))).playlist("co", 1200, dialog("en", 0, 1200));
      choice("English", "en", "en").choice("English (commentary of the director)", "en", "co");
      assertNothing();
    }
  }

  // ---------------------------------------------------------------- SUBTITLES_TEXT_BROKEN

  @Nested
  class Broken {

    private String message(String example) {
      return "2 of 3 texts in the subtitles \"A\" (und) have characters or codes that viewers shouldn't see, such as \"" + example + "\" at 0:13.";
    }

    /** UTF-8 that a program took for Latin-1 or Windows-1252, codes of SubStation Alpha, and characters that were escaped twice. */
    @ParameterizedTest
    @ValueSource(strings = {"cafÃ©", "MÃ¼ller", "seÃ±or", "Itâ€™s", "â€œYes.â€", "ÐŸÑ€Ð¸Ð²ÐµÑ‚", "Â¿QuÃ©?", "ï»¿Hello", "caf\uFFFD", "{\\an8}Hello",
        "{\\i1}Hello", "R&amp;amp;D", "&amp;lt;i>Hello", "&amp;nbsp;", "&amp;quot;Hello&amp;quot;", "Don&amp;#39;t"})
    void whatViewersSee(String word) {
      String shown = word.replace("&amp;", "&");
      file("a", lines("Good morning.", word, "Good " + word)).choice("A", "und", "a");
      assertOnly(Severity.WARNING, "SUBTITLES_TEXT_BROKEN", "a", message(shown));
    }

    /** With many files, the time is the middle of the segment. */
    @ParameterizedTest
    @EnumSource(Files.class)
    void inAllFormats(Files how) {
      playlist("a", 60, how, lines("Good morning.", "cafÃ©", "le cafÃ© est froid")).choice("A", "und", "a");
      assertOnly(Severity.WARNING, "SUBTITLES_TEXT_BROKEN", "a", message("cafÃ©").replace("0:13", "0:15"));
    }

    /** A name, or a text that is about the mistake. */
    @Test
    void onlyOnce() {
      file("a", lines("Good morning.", "cafÃ©", "le café est froid")).choice("A", "und", "a");
      assertNothing();
    }

    /** Letters of real languages, and signs that only look like a code. Each one is there three times, because one alone would not be reported. */
    @Test
    void whatIsAllowed() {
      List<String> allowed = List.of("SÃO PAULO", "MÃE, NÃO!", "AMANHÃ, IRMÃ.", "Â", "ÂNGELA", "PÂTÉ", "ESPAÑA", "NIÑO", "EINAR ÞÓRÐARSON", "ÞAÐ ER GOTT", "Ðuro",
          "À la carte", "FAÇADE", "AT&T", "R&D", "Tom & Jerry", "Q&A;", "a&b;c", "{smiles}", "{ }", "\\N", "C:\\an8", "[♪]", "<3", "100 €", "5 £", "½ ¾",
          "© 2026", "¿Qué?", "«Oui»", "“Yes”", "it’s", "–", "…", "\u200E", "日本", "Привет", "😀");
      for (int i = 0; i < allowed.size(); i++) {
        file("a" + i, lines("Hello.", allowed.get(i), allowed.get(i) + " x", "x " + allowed.get(i))).choice("A" + i, "und", "a" + i);
      }
      assertNothing();
    }

    /** In capitals, a correct letter can stand before a quote or an ellipsis. */
    @ParameterizedTest
    @ValueSource(strings = {"«ESTA É A MINHA IRMÃ»", "«ATÉ AMANHÃ»", "AMANHÃ…", "LE MOT «PÂ»", "HVAÐ…", "«ÉG VEIT ÞAÐ»", "ESPAÑ…", "«IRMÃ» É UMA PALAVRA"})
    void capitalsBeforeOtherSigns(String text) {
      file("a", lines("BOM DIA.", text, text + " SIM.")).choice("A", "und", "a");
      assertNothing();
    }

    /** They are there for a player, which shows the character. */
    @ParameterizedTest
    @ValueSource(strings = {"Don&#39;t go", "&quot;Stay&quot; is what he said", "Tom &amp; Jerry", "I &lt;3 you", "Come&nbsp;in"})
    void characterReferences(String text) {
      file("a", lines("Good morning.", text, text + ".")).choice("A", "und", "a");
      assertNothing();
    }
  }

  // ---------------------------------------------------------------- SUBTITLES_DOUBLED

  @Nested
  class Doubled {

    /** Two people put their parts together, and each had the same scene. */
    @ParameterizedTest
    @EnumSource(Files.class)
    void thereTwiceWithOtherTimes(Files how) {
      List<Cue> cues = lines("Where were you?", "I'm sorry.", "The train was late.", "It doesn't matter.", "Thank you.");
      List<Cue> again = cues.stream().skip(1).map(c -> new Cue(c.from() + 0.5, c.to() + 0.5, c.text())).toList();
      playlist("a", 60, how, join(cues, again)).choice("A", "en", "a");
      assertOnly(Severity.WARNING, "SUBTITLES_DOUBLED", "a", "4 texts in the subtitles \"A\" (en) are there again before they have ended, with other times, "
          + "so viewers see them twice. The first one is at 0:15.");
    }

    @Test
    void inOneFile() {
      file("a", List.of(new Cue(10, 13, "One"), new Cue(10.2, 13.2, "One"), new Cue(20, 23, "two"), new Cue(20.2, 23, "two"), new Cue(30, 33, "three"),
          new Cue(30, 34, "three"))).choice("A", "und", "a");
      assertOnly(Severity.WARNING, "SUBTITLES_DOUBLED", "a", "3 texts in the subtitles \"A\" (und) are there again before they have ended, with other "
          + "times, so viewers see them twice. The first one is at 0:10.");
    }

    @Test
    void twoTimesOnly() {
      file("a", List.of(new Cue(10, 13, "One"), new Cue(10.2, 13.2, "One"), new Cue(20, 23, "two"), new Cue(20.2, 23, "two"))).choice("A", "und", "a");
      assertNothing();
    }

    /** Each text is in all segments that it touches, or ends with its segment and goes on in the next. */
    @ParameterizedTest
    @EnumSource(Files.class)
    void aTextThatGoesOnInTheNextSegments(Files how) {
      playlist("a", 120, how, IntStream.range(0, 12).mapToObj(i -> new Cue(i * 10, i * 10 + 9.5, "This one stays for a while: " + i)).toList()).choice("A", "en",
          "a");
      assertNothing();
    }

    /** The next segment has the same text, with times that were rounded another way. */
    @Test
    void timesThatDifferByAMillisecond() {
      file("a", IntStream.range(0, 20).boxed().flatMap(i -> Stream.of(new Cue(i * 5, i * 5 + 3, "Text " + i), new Cue(i * 5 + 0.001, i * 5 + 3.002, "Text " + i)))
          .toList()) .choice("A", "en", "a");
      assertNothing();
    }

    /** Players leave out what they already have, with exactly the same times. */
    @Test
    void theSameTimes() {
      file("a", IntStream.range(0, 20).mapToObj(i -> new Cue(i / 2 * 5, i / 2 * 5 + 3, "Text " + i / 2)).toList()).choice("A", "en", "a");
      assertNothing();
    }

    /** Somebody says the same again, a second later. */
    @Test
    void theSameWordsAgain() {
      file("a", IntStream.range(0, 40).mapToObj(i -> new Cue(i * 1.5, i * 1.5 + 1.5, "Help!")).toList()).choice("A", "en", "a");
      assertNothing();
      file("a", IntStream.range(0, 40).mapToObj(i -> new Cue(i * 1.5, i * 1.5 + 1.6, "Help!")).toList());
      assertNothing();
    }

    /** Two people speak at the same time, or a sign is there besides. */
    @Test
    void otherTextsAtTheSameTime() {
      file("a", IntStream.range(0, 20).boxed().flatMap(i -> Stream.of(new Cue(i * 5, i * 5 + 3, "- Yes, number " + i), new Cue(i * 5 + 0.5, i * 5 + 3.5,
          "- No, number " + i))).toList()).choice("A", "en", "a");
      assertNothing();
    }
  }

  // ---------------------------------------------------------------- SUBTITLES_TOO_FAST

  @Nested
  class TooFast {

    private static final String LINE = "This is a long line that nobody has the time to read.";

    /** 53 characters in a second. */
    @ParameterizedTest
    @EnumSource(Files.class)
    void goneBeforeAnybodyHasReadThem(Files how) {
      playlist("a", 60, how, IntStream.range(0, 10).mapToObj(i -> new Cue(i * 6 + 1, i * 6 + (i < 5 ? 2 : 4), LINE)).toList()).choice("A", "en", "a");
      assertOnly(Severity.INFO, "SUBTITLES_TOO_FAST", "a", "5 of 10 texts in the subtitles \"A\" (en) are gone before most people have read them: more than "
          + "25 characters a second.");
    }

    @Test
    void aFewOfThem() {
      file("a", IntStream.range(0, 10).mapToObj(i -> new Cue(i * 6, i * 6 + (i < 4 ? 1 : 3), LINE)).toList()).choice("A", "en", "a");
      assertNothing();
      file("a", IntStream.range(0, 80).mapToObj(i -> new Cue(i * 6, i * 6 + (i < 8 ? 1 : 3), LINE)).toList());
      assertNothing();
    }

    /** "What?" for a moment is easy to read. */
    @Test
    void shortTexts() {
      file("a", IntStream.range(0, 100).mapToObj(i -> new Cue(i, i + 0.2, i % 2 == 0 ? "What?" : "No, no!")).toList()).choice("A", "en", "a");
      assertNothing();
    }

    /** They have fewer characters for the same words, so the limit of other languages says nothing. */
    @ParameterizedTest
    @ValueSource(strings = {"ja", "zh", "zh-Hant", "ko"})
    void scriptsWithDenseCharacters(String language) {
      file("a", IntStream.range(0, 40).mapToObj(i -> new Cue(i * 2, i * 2 + 1, Dialogs.in(language).substring(i, i + 40))).toList()).choice("A", language, "a");
      assertNothing();
    }

    /** Each text begins half a second before its segment ends, and is there for three seconds. */
    @ParameterizedTest
    @EnumSource(Files.class)
    void cutAtTheEndOfASegment(Files how) {
      playlist("a", 120, how, IntStream.range(0, 18).mapToObj(i -> new Cue(i * 6 + 5.5, i * 6 + 8.5, LINE)).toList()).choice("A", "en", "a");
      assertNothing();
    }

    /** The line before stays above the new one, as in live captions, and is read already. */
    @Test
    void rollUp() {
      List<Cue> cues = IntStream.range(0, 30).mapToObj(i -> new Cue(i * 2, i * 2 + 2, (i == 0 ? "" : "This is line number " + (i - 1) + " of the news\n")
          + "This is line number " + i + " of the news")).toList();
      playlist("a", 60, cues).choice("A", "en", "a");
      assertNothing();
    }

    /** Subtitles of live programs grow word by word, as fast as people speak. */
    @ParameterizedTest
    @ValueSource(doubles = {0.2, 0.4, 0.6})
    void wordByWord(double seconds) {
      List<Cue> cues = new ArrayList<>();
      double t = 0;
      for (String sentence : ("Good evening ladies and gentlemen|we interrupt the program for the latest news|the international conference on "
          + "transportation ended yesterday|representatives from seventeen countries participated|environmental organizations criticized the "
          + "results|our correspondent is waiting outside the headquarters").split("\\|")) {
        String line = "";
        for (String word : sentence.split(" ")) {
          line = (line + " " + word).strip();
          cues.add(new Cue(t, t + seconds, line));
          t += seconds;
        }
      }
      file("a", cues).choice("A", "en", "a");
      assertNothing();
    }

    /** One text of 16 characters a second. In a long film, not every file is read, so half of it can be in one that isn't. */
    @ParameterizedTest
    @EnumSource(Files.class)
    void moreFilesThanAreRead(Files how) {
      playlist("a", 3600, how, IntStream.range(0, 970).mapToObj(i -> new Cue(1 + i * 3.7, 4.2 + i * 3.7, "This is line number " + i
          + ",\nand it takes a while to read.")).toList()).choice("A", "en", "a");
      assertNothing();
    }
  }

  // ---------------------------------------------------------------- what it reads

  @Nested
  class Reading {

    /** Spread over the film, with its beginning and its end. */
    @Test
    void moreThanThreeHundredFiles() {
      playlist("a", 6 * 900, dialog("en", 0, 5400)).choice("English", "en", "a");
      AnalysisReport report = check();
      assertEquals(List.of("--subtitles: read 300 files of each playlist that has more, spread from the first to the last."), notes(report));
      List<String> files = net.calledUris().stream().filter(u -> u.endsWith(".vtt")).distinct().toList();
      assertEquals(300, files.size());
      assertTrue(files.contains(BASE + "a0.vtt") && files.contains(BASE + "a899.vtt"));
      assertEquals(300, report.subtitles().tracks().get(0).files());
      assertEquals(900, report.subtitles().tracks().get(0).allFiles());
    }

    @Test
    void exactlyThreeHundredFiles() {
      playlist("a", 1800, dialog("en", 0, 1800)).choice("English", "en", "a");
      assertEquals(List.of(), notes(check()));
    }

    @Test
    void moreThanSixtyPlaylists() {
      for (int i = 0; i < 70; i++) {
        file("a" + i, lines("Good morning.")).choice("A" + i, "en", "a" + i);
      }
      AnalysisReport report = check();
      assertEquals(List.of("--subtitles: read 60 of 70 playlists."), notes(report));
      assertEquals(60, report.subtitles().tracks().size());
      assertEquals(0, net.callsTo(BASE + "a60.vtt"));
    }

    /** Several groups often have the same playlist. */
    @Test
    void theSamePlaylistInTwoGroups() {
      file("a", dialog("fr", 0, 600)).choice("English", "en", "a").choice("English for everybody", "en", "a", "FORCED=NO");
      renditions.add(renditions.get(1).replace("GROUP-ID=\"s\"", "GROUP-ID=\"t\""));
      assertEquals(List.of("The subtitles \"English\" (en) are in French, but LANGUAGE says English."), about(check()).stream().map(Finding::message).toList());
      assertEquals(1, net.callsTo(BASE + "a.vtt"));
    }

    /** A sound track is no text, although it is a rendition with a playlist. */
    @Test
    void soundIsNotRead() {
      playlist("sound", 60, dialog("fr", 0, 60)).file("a", dialog("en", 0, 600)).choice("English", "en", "a");
      renditions.add("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",URI=\"sound.m3u8\"");
      assertEquals(List.of("English"), check().subtitles().tracks().stream().map(Subtitles.Track::name).toList());
      assertEquals(0, net.callsTo(BASE + "sound0.vtt"));
    }

    @Test
    void aPlaylistThatIsMissing() {
      file("a", dialog("en", 0, 600)).choice("English", "en", "a").choice("Deutsch", "de", "b");
      AnalysisReport report = check();
      assertEquals(List.of(), about(report));
      assertEquals(1, report.subtitles().tracks().size());
    }

    /** Files that are something else, such as an error page with status 200. */
    @Test
    void aPageInsteadOfText() {
      file("a", dialog("en", 0, 600)).file("b", List.of()).choice("English", "en", "a").choice("Deutsch", "de", "b");
      net.ok(BASE + "b.vtt", "<html><body>Not found</body></html>".getBytes(StandardCharsets.UTF_8), "text/html");
      assertOnly(Severity.WARNING, "SUBTITLES_INCOMPLETE", "b", "The subtitles \"Deutsch\" (de) have no text at all. \"English\" (en) has 149 there.");
      assertEquals(List.of("--subtitles: some files of \"Deutsch\" (de) could not be read: they are neither WebVTT nor IMSC."), notes(check()));
    }

    /** A player may still show them, so nobody can say that they are empty. */
    @Test
    void webVttInsideOfMp4() {
      file("a", dialog("en", 0, 600)).choice("English", "en", "a").choice("Deutsch", "de", "b");
      net.ok(BASE + "wvtt.mp4", DrmMedia.init(CaptionMedia.track(1, "text", "wvtt")), "video/mp4");
      net.ok(BASE + "b.m4s", CaptionMedia.imsc(0, 600, CaptionMedia.ttml("", "")), "video/mp4");
      net.ok(BASE + "b.m3u8", "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:600\n#EXT-X-MAP:URI=\"wvtt.mp4\"\n#EXTINF:600,\nb.m4s\n#EXT-X-ENDLIST\n");
      AnalysisReport report = check();
      assertEquals(List.of(), about(report));
      assertEquals(List.of("--subtitles: some files of \"Deutsch\" (de) could not be read: they are WebVTT inside of MP4."), notes(report));
    }

    /** The server says that it doesn't have the second of three files. */
    private AnalysisReport withAGap() {
      playlist("a", 18, dialog("en", 0, 18)).choice("English", "en", "a");
      net.status(BASE + "a1.vtt", 404);
      net.ok(BASE + "a.m3u8", "#EXTM3U\n#EXT-X-VERSION:8\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na0.vtt\n#EXT-X-GAP\n#EXTINF:6,\na1.vtt\n"
          + "#EXTINF:6,\na2.vtt\n#EXT-X-ENDLIST\n");
      return check();
    }

    @Test
    void gaps() {
      assertEquals(2, withAGap().subtitles().tracks().get(0).files());
      assertEquals(0, net.callsTo(BASE + "a1.vtt"));
    }

    @Test
    void aGapDoesNotMakeAPlaylistLong() {
      assertEquals(List.of(), notes(withAGap()), "no playlist has more than 300 files");
    }

    // ---- a media playlist

    @Test
    void aSubtitlePlaylistOnItsOwn() {
      playlist("a", 60, lines("cafÃ©", "seÃ±or", "Good morning."));
      AnalysisReport report = check("a.m3u8");
      assertEquals(List.of("SUBTITLES_TEXT_BROKEN"), Fixtures.codes(about(report)));
      assertEquals(List.of(), notes(report));
      assertNull(report.subtitles().tracks().get(0).name());
      assertEquals("a.m3u8", report.subtitles().table().rows().get(0).get(0));
    }

    /** Then there is no name to put into the sentence. */
    @Test
    void sentenceAboutAPlaylistWithoutAName() {
      playlist("a", 60, lines("cafÃ©", "seÃ±or", "Good morning."));
      String message = about(check("a.m3u8")).get(0).message();
      assertTrue(message.startsWith("2 of 3 texts in the subtitles have ") || message.startsWith("2 of 3 texts in the playlist have ")
          || message.startsWith("2 of 3 texts have "), message);
    }

    /** Video isn't text. */
    @Test
    void aVideoPlaylistOnItsOwn() {
      AnalysisReport report = video(3);
      assertEquals(List.of("--subtitles: the stream has no subtitle playlists. Closed captions inside of the video aren't read."), notes(report));
      assertNull(report.subtitles());
    }

    /** A few files show that it is video: loading 300 of them takes minutes. */
    @Test
    void aLongVideoPlaylistOnItsOwn() {
      video(400);
      long loaded = net.calledUris().stream().filter(u -> u.endsWith(".ts")).count();
      assertTrue(loaded <= 20, "loaded " + loaded + " segments of video");
    }

    private AnalysisReport video(int segments) {
      StringBuilder p = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
      for (int i = 0; i < segments; i++) {
        net.ok(BASE + "v" + i + ".ts", new byte[] {0x47, 0x40, 0x11, 0x10}, "video/mp2t");
        p.append("#EXTINF:6,\nv").append(i).append(".ts\n");
      }
      net.ok(BASE + "v.m3u8", p + "#EXT-X-ENDLIST\n");
      return check("v.m3u8");
    }
  }

  // ---------------------------------------------------------------- the table

  /** A text of 15 s is in four files here, whole or in parts. The same words after a pause are another text. */
  @ParameterizedTest
  @EnumSource(Files.class)
  void aTextInSeveralFilesIsOneText(Files how) {
    playlist("a", 60, how, List.of(new Cue(4, 19, "To be continued"), new Cue(30, 33, "Go!"), new Cue(37, 40, "Go!"))).choice("English", "en", "a");
    Subtitles.Track track = check().subtitles().tracks().get(0);
    assertEquals(3, track.texts());
    assertEquals(1.0, track.charactersPerSecond(), "15 characters in 15 s");
  }

  /** Java has them in two parts, and the example in the message begins and ends in the middle of a long word. */
  @ParameterizedTest
  @ValueSource(ints = {5, 6, 7})
  void noHalfCharactersInTheExample(int before) {
    String smile = "\uD83D\uDE00";
    String word = "x".repeat(before % 2) + smile.repeat(before) + "caf\u00C3\u00A9" + "x".repeat(before % 2) + smile.repeat(before + 3);
    playlist("a", 60, lines(word, word, "Good morning.")).choice("A", "en", "a");
    String message = about(check()).get(0).message();
    assertEquals(message, new String(message.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8), "half of a character becomes a question mark");
    assertTrue(message.contains(smile + "caf\u00C3\u00A9"), message);
  }

  @Nested
  class Overview {

    @Test
    void columns() {
      file("a", dialog("en", 0, 600)).file("b", lines("Guten Morgen.")).file("c", List.of()).choice("English", "en-US", "a").choice("Deutsch", "de", "b")
          .choice("Italiano", null, "c", "FORCED=YES");
      Table table = check().subtitles().table();
      assertEquals("Subtitles", table.title());
      assertEquals(List.of("Track", "LANGUAGE", "Text is in", "Texts", "Last text", "Reading speed"), table.header());
      assertEquals(List.of("English", "en-US", "English", "150 texts", "until 9:56"), table.rows().get(0).subList(0, 5));
      assertEquals(List.of("Deutsch", "de", "not clear", "1 text", "until 0:07", "4 characters/s"), table.rows().get(1));
      assertEquals(List.of("Italiano", "none", "not clear", "0 texts", "", ""), table.rows().get(2));
    }

    /** Texts in these can't be told from those in a language next to it. That is no reason to name the other one beside a track that is right. */
    @ParameterizedTest
    @CsvSource({"da,Danish", "sk,Slovak", "sr,Serbian", "mk,Macedonian", "ms,Malay", "nb,Norwegian", "cs,Czech", "hr,Croatian", "bg,Bulgarian", "id,Indonesian",
        "en,English"})
    void theLanguageOfACorrectTrack(String language, String name) {
      file("a", dialog(language, 0, 600)).choice(name, language, "a");
      String found = check().subtitles().table().rows().get(0).get(2);
      assertTrue(found.equals("not clear") || found.contains(name), name + " subtitles, and the table says: " + found);
    }

    /** X-TIMESTAMP-MAP says where the times are in the media, and not when viewers see a text. */
    @ParameterizedTest
    @ValueSource(strings = {"", "X-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:900000\n", "X-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n"})
    void timesInOneFile(String map) {
      file("a", 600, map, lines("One", "two", "three")).choice("English", "en", "a");
      assertEquals(19.0, check().subtitles().tracks().get(0).lastText());
    }

    /** Files don't have to be in order. */
    @Test
    void theLastTextIsTheLatest() {
      file("a", List.of(new Cue(500, 503, "The end"), new Cue(10, 13, "CENTRAL STATION"), new Cue(20, 23, "Good morning."))).choice("English", "en", "a");
      assertEquals(500.0, check().subtitles().tracks().get(0).lastText());
    }

    @Test
    void readingSpeedIsTheMedian() {
      file("a", List.of(new Cue(10, 11, "x".repeat(200)), new Cue(20, 21, "x".repeat(10)), new Cue(30, 31, "x".repeat(15)))).choice("English", "en", "a");
      assertEquals(15.0, check().subtitles().tracks().get(0).charactersPerSecond());
    }

    /** A signed address has a slash in its query, and the name of the file is before that. */
    @Test
    void nameOfAPlaylistWithAQuery() {
      file("subtitles", lines("Good morning."));
      net.ok(BASE + "subtitles.m3u8?acl=/film/*~hmac=0123/45", "#EXTM3U\n#EXT-X-TARGETDURATION:600\n#EXTINF:600,\nsubtitles.vtt\n#EXT-X-ENDLIST\n");
      String name = check("subtitles.m3u8?acl=/film/*~hmac=0123/45").subtitles().table().rows().get(0).get(0);
      assertTrue(name.startsWith("subtitles.m3u8"), name);
    }

    /** The analysis reports the missing NAME. Here the file has to do. */
    @Test
    void withoutAName() {
      file("a", dialog("en", 0, 600)).choice(null, "de", "a");
      AnalysisReport report = check();
      assertEquals("a.m3u8", report.subtitles().table().rows().get(0).get(0));
      assertTrue(!about(report).get(0).message().contains("null"), about(report).get(0).message());
    }
  }
}
