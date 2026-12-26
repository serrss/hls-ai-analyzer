package ai.hlsanalyzer.testutil;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** The same short dialog in many languages, about a hundred words in each. */
public final class Dialogs {

  private static final Map<String, String> TEXTS = read("subtitles/dialogs.txt");
  private static final Map<String, String> OTHERS = read("subtitles/other-dialogs.txt");

  private Dialogs() {}

  /** Their codes, such as "de" or "zh-Hant". */
  public static Set<String> languages() {
    return Collections.unmodifiableSet(TEXTS.keySet());
  }

  public static String in(String language) {
    return TEXTS.get(language);
  }

  /** A text that is easy to take for another language, such as "nds" for Low German or "ja-Latn" for Japanese in Latin letters. */
  public static String misleading(String language) {
    return OTHERS.get(language);
  }

  private static Map<String, String> read(String file) {
    Map<String, String> texts = new LinkedHashMap<>();
    Fixtures.text(file).lines().filter(l -> !l.startsWith("#")).forEach(l -> texts.put(l.substring(0, l.indexOf('|')), l.substring(l.indexOf('|') + 1)));
    return texts;
  }
}
