package ai.hlsanalyzer.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.testutil.Dialogs;
import java.lang.Character.UnicodeScript;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * In which language a text is. The answer may be missing, but it must not be wrong: the report would tell somebody that good subtitles
 * are in another language.
 */
class LanguagesTest {

  /** Too little of what makes it different from Portuguese and Spanish. */
  private static final Set<String> NOT_CLEAR = Set.of("gl");

  static Set<String> languages() {
    return Dialogs.languages();
  }

  /** Those with Latin letters. */
  static List<String> latin() {
    return Dialogs.languages().stream().filter(l -> UnicodeScript.of(Dialogs.in(l).codePoints().filter(Character::isLetter).findFirst()
        .orElseThrow()) == UnicodeScript.LATIN).toList();
  }

  /** Twice the dialog, because short texts in some languages have too few letters. */
  private static String text(String language) {
    return Dialogs.in(language) + "\n" + Dialogs.in(language);
  }

  /** The report must not say that a text in {@code language} is in another one. */
  private static void assertNoFalseAlarm(String language, String text) {
    String found = Languages.of(text);
    assertFalse(Languages.differ(language, found), "The text is " + Languages.name(language) + ", and not " + found);
  }

  // ---------------------------------------------------------------- texts that are right

  @Nested
  class Recognized {

    @ParameterizedTest
    @MethodSource("ai.hlsanalyzer.analysis.LanguagesTest#languages")
    void aDialogOfAHundredWords(String language) {
      assertNoFalseAlarm(language, Dialogs.in(language));
      assertNoFalseAlarm(language, text(language));
      assertEquals(NOT_CLEAR.contains(language), Languages.of(text(language)) == null, "found " + Languages.of(text(language)));
    }

    /** Any other declared language is noticed, except for those that are too much alike. */
    @ParameterizedTest
    @MethodSource("ai.hlsanalyzer.analysis.LanguagesTest#languages")
    void aWrongLanguageIsNoticed(String language) {
      List<Set<String>> alike = List.of(Set.of("nb", "da"), Set.of("cs", "sk"), Set.of("hr", "sr"), Set.of("id", "ms"), Set.of("pt", "gl"), Set.of("bg", "mk"),
          Set.of("zh", "zh-Hant"));
      String found = Languages.of(text(language));
      for (String other : Dialogs.languages()) {
        if (!NOT_CLEAR.contains(language) && !other.equals(language) && alike.stream().noneMatch(a -> a.contains(language) && a.contains(other))) {
          assertTrue(Languages.differ(other, found), language + " in subtitles that are declared as " + other);
        }
      }
    }

    @ParameterizedTest
    @MethodSource("ai.hlsanalyzer.analysis.LanguagesTest#languages")
    void inCapitals(String language) {
      assertNoFalseAlarm(language, text(language).toUpperCase(Locale.ROOT));
      assertNoFalseAlarm(language, text(language).toUpperCase(Locale.forLanguageTag(language)));
    }

    /** Old files often have none, because their format didn't allow them. */
    @ParameterizedTest
    @MethodSource("ai.hlsanalyzer.analysis.LanguagesTest#latin")
    void withoutAccents(String language) {
      String plain = Normalizer.normalize(text(language), Normalizer.Form.NFD).replaceAll("\\p{Mn}+", "").replace('ł', 'l').replace('ı', 'i').replace('đ', 'd')
          .replace('ø', 'o').replace("æ", "ae").replace("ß", "ss").replace('ð', 'd').replace("þ", "th");
      assertNoFalseAlarm(language, plain);
      assertNoFalseAlarm(language, plain.toUpperCase(Locale.ROOT));
    }

    /** The same text for a viewer: each accent is a character of its own. */
    @ParameterizedTest
    @MethodSource("ai.hlsanalyzer.analysis.LanguagesTest#languages")
    void decomposedLetters(String language) {
      assertNoFalseAlarm(language, Normalizer.normalize(text(language), Normalizer.Form.NFD));
    }

    /** What WebVTT leaves in a text: numbers, signs, notes and the names of speakers. */
    @ParameterizedTest
    @MethodSource("ai.hlsanalyzer.analysis.LanguagesTest#languages")
    void betweenOtherCharacters(String language) {
      assertNoFalseAlarm(language, "- " + text(language).replace(". ", ".\n\n- \u266A 12:30 (100 %) \u2026 #7 \u266A\n").replace("? ", "?!\uD83D\uDE00\n>> "));
    }

    /** Scripts that only one large language uses. */
    @ParameterizedTest
    @CsvSource({"TAMIL,ta", "TELUGU,te", "KANNADA,kn", "MALAYALAM,ml", "GUJARATI,gu", "GURMUKHI,pa", "SINHALA,si", "GEORGIAN,ka", "ARMENIAN,hy", "KHMER,km",
        "LAO,lo", "MYANMAR,my", "ETHIOPIC,am"})
    void ownLetters(UnicodeScript script, String language) {
      int[] letters = IntStream.rangeClosed(0, 0xFFFF).filter(c -> UnicodeScript.of(c) == script && Character.isAlphabetic(c)).toArray();
      StringBuilder b = new StringBuilder();
      for (int i = 0; i < 400; i++) {
        b.appendCodePoint(letters[i % letters.length]).append(i % 5 == 4 ? " " : "");
      }
      assertEquals(language, Languages.of(b.toString()));
      assertFalse(Languages.differ(language, language));
      assertTrue(Languages.differ("en", language));
    }

    /** Serbian has six letters that Bulgarian doesn't have, but two of them can be missing in a short text. */
    @Test
    void serbianWithoutTwoOfItsLetters() {
      assertNoFalseAlarm("sr", Dialogs.misleading("sr"));
    }
  }

  // ---------------------------------------------------------------- languages that it doesn't know

  /** They look like one that it knows. */
  @Nested
  class Unknown {

    private static String text(String language) {
      return Dialogs.misleading(language) + "\n" + Dialogs.misleading(language);
    }

    /** Often declared as German. */
    @ParameterizedTest
    @ValueSource(strings = {"nds", "de"})
    void lowGerman(String declared) {
      assertNoFalseAlarm(declared, text("nds"));
    }

    @Test
    void occitan() {
      assertNoFalseAlarm("oc", text("oc"));
    }

    /** Kazakh and Mongolian have the letters of Russian and some more, and Azerbaijani those of Turkish. */
    @ParameterizedTest
    @ValueSource(strings = {"kk", "mn", "az"})
    void moreLettersThanTheOneThatItKnows(String language) {
      assertNull(Languages.of(text(language)));
    }

    /** For viewers who speak a language, but can't read its letters. */
    @ParameterizedTest
    @ValueSource(strings = {"ja-Latn", "zh-Latn", "hi-Latn", "ru-Latn", "el-Latn"})
    void inLatinLetters(String language) {
      assertNoFalseAlarm(language, text(language));
    }
  }

  // ---------------------------------------------------------------- texts that could fool it

  @Nested
  class Misleading {

    private static final String ENGLISH = "What are you reading? It is a book about %1$s. My sister gave it to me last week. Is it any good? Yes, I like it "
        + "a lot. I am only at the second part, but I already know that I will read it again. Tell me more. When %1$s came to London, nobody knew the "
        + "name. There was no money, and the winter was cold. But every day there was a letter from home, and that helped. Did %1$s ever go back? I "
        + "don't know yet. You have to read it when I am done. All right, but don't tell me how it ends. I won't. Do you want some tea? Yes, please, "
        + "and then we have to go.";

    /** One name with letters that English doesn't have, three times in 119 words: a program about somebody says the name all the time. */
    @ParameterizedTest
    @ValueSource(strings = {"Mary", "Erdős", "Győző", "Dvořák", "Jiří", "Łódź", "Łukasz", "Þórður", "Guðrún", "Erdoğan", "Ceaușescu", "Žižka", "Björk", "Nguyễn",
        "Kārlis", "Vytautė", "Müller", "Françoise", "José", "Søren", "Ångström", "Достоевский", "黒澤明"})
    void aNameFromAnotherCountry(String name) {
      assertNoFalseAlarm("en", ENGLISH.formatted(name));
    }

    /** A character sings or prays in another language for a while. */
    @ParameterizedTest
    @MethodSource("ai.hlsanalyzer.analysis.LanguagesTest#latin")
    void aFewSentencesInAnotherLanguage(String other) {
      String few = Dialogs.in(other).substring(0, 60);
      assertNoFalseAlarm("en", ENGLISH.formatted("Mary").repeat(4) + few);
      assertNoFalseAlarm("de", text("de").repeat(2) + few);
    }

    /** Subtitles for people who learn a language, or for a country with two of them, have both in each text. Whatever LANGUAGE says, it is right. */
    @ParameterizedTest
    @CsvSource({"en,es", "en,fr", "en,de", "en,it", "en,pt", "en,vi", "en,pl", "en,cs", "en,hu", "en,ro", "en,ru", "en,ar", "en,hi", "en,th", "en,ja", "en,zh",
        "en,ko", "fr,nl", "de,fr", "de,it", "fi,sv", "es,ca", "ru,uk", "et,ru", "lv,ru", "hu,ro", "pl,cs",
        "ru,bg", "uk,bg", "ru,be", "sr,mk", "sr,bg", "ar,fa", "ar,ur", "fa,ur", "ja,zh", "ja,zh-Hant", "ko,ja", "he,ru", "he,ar", "el,en", "hi,ur", "th,zh"})
    void twoLanguagesAtOnce(String one, String two) {
      String[] a = Dialogs.in(one).split("(?<=[.?!।۔؟。？]) *");
      String[] b = Dialogs.in(two).split("(?<=[.?!।۔؟。？]) *");
      StringBuilder both = new StringBuilder();
      for (int i = 0; i < Math.max(a.length, b.length); i++) {
        both.append(i < a.length ? a[i] : "").append('\n').append(i < b.length ? b[i] : "").append("\n\n");
      }
      assertNoFalseAlarm(one, both.toString());
      assertNoFalseAlarm(two, both.toString());
    }

    /** What is sung is often one word again and again. */
    @ParameterizedTest
    @ValueSource(strings = {"Ba ba ba, ba ba ba ba! Dance with me tonight. Ba ba ba, ba ba ba ba! Until the morning light.",
        "Yo, yo, yo! Hands up in the air. Yo, yo, yo! Jump around everywhere.", "Go, go, go, go! Run, run, faster! Go, go, go, go! Nobody can stop us now.",
        "Na na na na, na na na na, hey hey hey, goodbye.", "La la la la la, la la la la la, sing a song for me.",
        "Oh oh oh, oh oh oh, I can feel it. Oh oh oh, oh oh oh, all night long.", "Doo doo doo, doo doo doo, da da da da, da da da da, come on, everybody."})
    void aSong(String lines) {
      assertNoFalseAlarm("en", (lines + "\n").repeat(12));
    }

    /** Names of people and teams, numbers, and sounds in brackets. */
    @ParameterizedTest
    @ValueSource(strings = {"Directed by Jan van de Berg. Written by Piet van der Meer. Produced by Kees de Vries and Joris van den Broek. Camera: Sander "
        + "van de Ven. Sound: Bart van der Linden.", "Directed by Juan de la Cruz. Written by María del Carmen. Produced by José de la Fuente and Ana de "
        + "los Santos. Camera: Luis de la Torre. Music: Pablo del Río.", "FC Bayern 2 : 1 Real Madrid. AC Milan 0 : 0 Ajax. PSG 3 : 1 Porto.",
        "1 2 3 4 5 6 7 8 9 10", "[music playing] [door opens] [dog barks] [man coughs] [people are talking]", "\u266A \u266A \u266A", "... --- ...",
        "\uFFFD\uFFFD\uFFFD \uFFFD\uFFFD", "\uD83D\uDE00 \uD83D\uDE00", "x y z", "A.B.C. D.E.F. G.H.I."})
    void noSentences(String line) {
      assertNoFalseAlarm("en", (line + "\n").repeat(40));
    }
  }

  // ---------------------------------------------------------------- short texts

  @Nested
  class Short {

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n\n", "Hola", "No. No! ¡No!", "Gracias, señor. ¿Dónde está la casa de mi hermano? No lo sé."})
    void tooLittleToSay(String text) {
      assertNull(Languages.of(text));
    }

    /** A song in the program, or a sign in the street. */
    @Test
    void lessThanEightyWords() {
      String[] words = Dialogs.in("es").split(" ");
      assertNull(Languages.of(String.join(" ", Arrays.copyOf(words, 79))));
      assertEquals("es", Languages.of(String.join(" ", Arrays.copyOf(words, 90))));
    }

    /** One of their characters says as much as a few letters. */
    @Test
    void chineseAndJapanese() {
      assertNotNull(Languages.of(Dialogs.in("zh").substring(0, 120)));
      assertNull(Languages.of(Dialogs.in("zh").substring(0, 70)));
      assertNull(Languages.of(Dialogs.in("ja").substring(0, 70)));
    }

    /** Signs and names of products like to borrow one. */
    @Test
    void aFewJapaneseLettersInChinese() {
      assertEquals("zh", Languages.of(Dialogs.in("zh") + "鲜の每日，优の良品。"));
    }
  }

  // ---------------------------------------------------------------- what LANGUAGE says

  @Nested
  class Declared {

    /** Tags with two or three letters, with a region or a script, and codes from older lists. */
    @ParameterizedTest
    @CsvSource({"de,de", "de-AT,de", "de-DE,de", "DE,de", "de_CH,de", "ger,de", "deu,de", "deu-DE,de", "de-1996,de", "en-US,en", "eng,en", "es-419,es", "spa,es",
        "pt-BR,pt", "pt-PT,pt", "por,pt", "fr-CA,fr", "fre,fr", "fra,fr", "dut,nl", "nld,nl", "nl-BE,nl", "it-IT,it", "ita,it", "sv-SE,sv", "swe,sv", "no,nb",
        "nor,nb", "nob,nb", "nn,nb", "nb-NO,nb", "dan,da", "da-DK,da",
        "fin,fi", "pol,pl", "cze,cs", "ces,cs", "slo,sk", "slk,sk", "hun,hu", "rum,ro", "ron,ro", "tur,tr", "hrv,hr", "bs,hr", "sh,hr", "sr-Latn,hr",
        "sr-Cyrl,sr", "srp,sr", "cnr,hr", "slv,sl", "est,et", "lav,lv", "lit,lt", "ind,id", "id-ID,id", "may,ms", "msa,ms", "ms-MY,ms", "vie,vi", "vi-VN,vi",
        "fil,tl", "fil-PH,tl", "tgl,tl", "cat,ca", "ca-ES,ca", "ice,is", "isl,is", "alb,sq", "sqi,sq", "rus,ru", "ukr,uk", "bel,be", "bul,bg", "mac,mk", "mkd,mk",
        "gre,el", "ell,el", "iw,he", "heb,he", "he-IL,he", "ara,ar", "ar-SA,ar", "ar-EG,ar", "arb,ar", "per,fa", "fas,fa", "fa-AF,fa", "prs,fa", "urd,ur",
        "hin,hi", "ben,bn", "tha,th", "kor,ko", "ko-KR,ko", "jpn,ja", "ja-JP,ja", "zh-Hant,zh-Hant", "zh-Hans,zh", "zh-TW,zh-Hant", "zh-CN,zh", "zho,zh",
        "chi,zh", "cmn-Hans,zh", "cmn-Hant-TW,zh-Hant", "yue,zh-Hant", "yue-HK,zh-Hant", "zh-cmn-Hans,zh"})
    void otherSpellingsOfTheSameLanguage(String declared, String text) {
      assertNoFalseAlarm(declared, text(text));
      assertTrue(Languages.differ(declared, declared.startsWith("en") ? "fr" : "en"), "a known code");
    }

    /** What isn't the code of a language, or of one that nobody here knows. Codes of countries are a frequent mistake. */
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "-", "und", "mul", "zxx", "mis", "qaa", "qad-x-dub", "x-any", "i-klingon", "english", "Deutsch", "jp", "cz", "dk", "ua",
        "gr", "se", "tlh", "eu", "cy", "ga", "kk", "sw", "zu", "e", "123", "??"})
    void codesThatSayNothing(String declared) {
      for (String found : List.of("en", "de", "zh", "ar")) {
        assertFalse(Languages.differ(declared, found), declared + " and " + found);
      }
    }

    @Test
    void nothingFound() {
      assertFalse(Languages.differ("de", null));
    }
  }

  // ---------------------------------------------------------------- names

  @ParameterizedTest
  @CsvSource({"de,German", "de-AT,German", "ger,German", "deu,German", "zh-Hant,Chinese", "iw,Hebrew", "heb,Hebrew", "pt-BR,Portuguese", "es-419,Spanish",
      "EN,English", "qaa,qaa", "cmn-Hans,cmn-Hans"})
  void nameForAReader(String tag, String name) {
    assertEquals(name, Languages.name(tag));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "??", "-", "Deutsch (Österreich)", "e"})
  void noNameForWhatIsNoTag(String tag) {
    assertNotNull(Languages.name(tag));
  }

  /** Some texts can be in one of two languages. When the playlist names one of them, that is the one. */
  @ParameterizedTest
  @CsvSource({"no,,Danish or Norwegian", "no,da,Danish", "no,dan,Danish", "no,no-NO,Norwegian", "no,sv,Danish or Norwegian", "id,,Indonesian or Malay", "id,ms-MY,Malay",
      "id,ind,Indonesian", "hr,,Croatian or Serbian", "hr,sr-Latn,Serbian", "hr,sl,Croatian or Serbian", "cs,,Czech or Slovak", "cs,slo,Slovak", "cs,cs-CZ,Czech", "cs,pl,Czech or Slovak",
      "de,,German", "de,de-AT,German", "de,en,German", "zh,zh-Hant-TW,Chinese", "fr,,French", "ru,und,Russian"})
  void nameOfTheLanguageOfAText(String found, String declared, String name) {
    assertEquals(name, Languages.nameOfText(found, declared));
  }

  // ---------------------------------------------------------------- how much a character says

  @ParameterizedTest
  @CsvSource({"zh,true", "zh-Hant,true", "ja,true", "ko,true", "en,false", "th,false", "hi,false", "ar,false", "ru,false", "vi,false"})
  void denseScripts(String language, boolean dense) {
    assertEquals(dense, Languages.dense(Dialogs.in(language)));
    assertFalse(Languages.dense(""));
    assertFalse(Languages.dense(Dialogs.in("en") + " 黒澤明"), "one name");
  }
}
