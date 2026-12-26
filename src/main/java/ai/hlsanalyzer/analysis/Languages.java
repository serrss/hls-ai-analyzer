package ai.hlsanalyzer.analysis;

import java.lang.Character.UnicodeScript;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Tells which language a text is in: by its letters, and where many languages share them, by the words that everybody uses all the time.
 * It would rather say nothing than something wrong.
 */
final class Languages {

  /** Fewer words can be names, a song, or a sentence in another language. */
  static final int MIN_WORDS = 80;
  private static final int MIN_LETTERS = 300;
  /** Of the words, at least so many must be ones that are frequent in the language. In a real text, it's a third to a half. */
  private static final double MIN_SHARE = 0.2;
  /** How much better the best language must fit than the next one. */
  private static final double LEAD = 1.6;
  /** Of the different words, so many have letters that only one language has. A few can be names. */
  private static final double WITH_OWN = 0.03;
  /** The same for letters that the language doesn't have. */
  private static final double FOREIGN = 0.05;
  private static final int MORE_THAN_NAMES = 3;
  /** Of the words, so many are frequent ones of another language and not of this one, because the text is in both. */
  private static final double SECOND = 0.1;
  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}]+(?:['’][\\p{L}]+)?");

  /** Texts in these are too much alike, or it's a matter of names. The first one stands for all. */
  private static final List<List<String>> ALIKE = List.of(List.of("no", "da", "nb", "nn"), List.of("id", "ms"), List.of("hr", "sr", "bs", "sh", "cnr"),
      List.of("cs", "sk"), List.of("pt", "gl"), List.of("zh", "yue", "cmn", "nan", "wuu", "hak"), List.of("hi", "mr", "ne", "sa", "mai", "bho"),
      List.of("tl", "fil"), List.of("bn", "as"), List.of("ar", "arb", "arz", "apc", "ary"), List.of("he", "iw", "yi"), List.of("fa", "prs"), List.of("bg", "mk"),
      List.of("nl", "af"), List.of("de", "lb", "gsw", "nds"), List.of("ca", "oc"));

  /** Languages with letters of their own. */
  private static final Map<UnicodeScript, String> SCRIPTS = new EnumMap<>(Map.ofEntries(Map.entry(UnicodeScript.HANGUL, "ko"), Map.entry(UnicodeScript.THAI, "th"),
      Map.entry(UnicodeScript.HEBREW, "he"), Map.entry(UnicodeScript.GREEK, "el"), Map.entry(UnicodeScript.DEVANAGARI, "hi"), Map.entry(UnicodeScript.BENGALI, "bn"),
      Map.entry(UnicodeScript.TAMIL, "ta"), Map.entry(UnicodeScript.TELUGU, "te"), Map.entry(UnicodeScript.KANNADA, "kn"), Map.entry(UnicodeScript.MALAYALAM, "ml"),
      Map.entry(UnicodeScript.GUJARATI, "gu"), Map.entry(UnicodeScript.GURMUKHI, "pa"), Map.entry(UnicodeScript.SINHALA, "si"), Map.entry(UnicodeScript.GEORGIAN, "ka"),
      Map.entry(UnicodeScript.ARMENIAN, "hy"), Map.entry(UnicodeScript.KHMER, "km"), Map.entry(UnicodeScript.LAO, "lo"), Map.entry(UnicodeScript.MYANMAR, "my"),
      Map.entry(UnicodeScript.ETHIOPIC, "am")));

  private static final Set<UnicodeScript> DENSE = EnumSet.of(UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL);

  /** Latin letters that hardly any other language has. */
  private static final Map<String, String> OWN = Map.of("vi", "ơưạảấầẩẫậắằẳẵặẹẻẽếềểễệỉịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ", "tr", "ığş", "hu", "őű", "pl", "łżśźńąę", "cs", "řěůľĺŕťďň", "lt", "ėųįąę",
      "lv", "āēīķļņģ", "ro", "ășțţ", "is", "ðþ");
  /** The letters besides a to z that a language has. All others are in names and borrowed words only. */
  private static final Map<String, String> ALPHABETS = Map.ofEntries(Map.entry("en", ""), Map.entry("es", "áéíóúüñ"), Map.entry("pt", "áâãàçéêíóôõúü"),
      Map.entry("fr", "àâæçéèêëîïôœùûüÿ"), Map.entry("it", "àèéìíîòóùú"), Map.entry("de", "äöüß"), Map.entry("nl", "éèëêïóíáàç"), Map.entry("sv", "åäöé"),
      Map.entry("no", "æøåéèêóòôäö"), Map.entry("fi", "äöå"), Map.entry("pl", "ąćęłńóśźż"), Map.entry("cs", "áčďéěíňóřšťúůýžäľĺŕô"), Map.entry("hu", "áéíóöőúüű"),
      Map.entry("ro", "ăâîșşțţ"), Map.entry("tr", "çğıöşüâîû"), Map.entry("hr", "čćđšž"), Map.entry("sl", "čšž"), Map.entry("et", "äõöüšž"),
      Map.entry("lv", "āčēģīķļņšūž"), Map.entry("lt", "ąčęėįšųūž"), Map.entry("id", "é"), Map.entry("vi", "àáâãèéêìíòóôõùúýăđĩũơưạảấầẩẫậắằẳẵặẹẻẽếềểễệỉịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ"),
      Map.entry("tl", "ñ"), Map.entry("ca", "àçèéíïòóúü"), Map.entry("is", "áðéíóúýþæö"), Map.entry("sq", "çë"));

  /** Frequent words of the languages with Latin letters, from everyday dialog. */
  private static final Map<String, Set<String>> WORDS = new TreeMap<>();

  static {
    words("en", "the you i to a it and that is of what we in this me my your for have not be on do are was with just but know all he she they so can like here there "
        + "if get out up i'm it's that's don't you're his her him them from will would been who how why where when");
    words("es", "que de no la el es y en lo un por qué me una los se con para mi está si bien pero yo eso las su tu del al como le más esto ya todo esta vamos muy hay "
        + "ahora estoy tengo él ella nos te aquí gracias señor cuando porque son ser fue hacer nada sé puede");
    words("pt", "que o não de a é eu você um para uma se me com do isso em os por bem está mas ele na no da te sim vai como estou aqui ela ser minha meu muito tem são foi "
        + "nós vocês obrigado seu sua ao dos quando porque tudo nada então isto também tenho senhor");
    words("fr", "de je est pas le vous la tu que un il et à a ne les ce en on ça une ai pour des moi qui nous mais y me dans du bien elle si tout plus non mon suis te au "
        + "avec va oui toi fait ils as être faire c'est j'ai qu'il n'est d'un l'a sont votre quoi était cette où");
    words("it", "non di che è e la il un a per in una mi sono ho si lo ma ti cosa le con ha no se da come io ci questo bene tu qui del sei mio solo tutto della più perché "
        + "sì grazie c'è gli hai anche era lei lui molto quando chi quello stato mia essere fare nel");
    words("de", "ich sie das ist du nicht die und es der was wir zu ein er in ja mir mit wie den auf mich dass so eine wenn hier für haben sind von war hat nur aber noch "
        + "bin dich einen uns nein kann dir ihr habe auch hast im sich dem als bist schon muss gut mein da ihn");
    words("nl", "ik je het de dat is een niet en van we wat in ze op te hij zijn er maar me die heb voor met als ben was hebben mijn u dit hier naar weet goed ja wil nee "
        + "wel moet kan jij wij aan heeft hem nog dan om haar geen daar waar moeten jullie");
    words("sv", "jag det är du inte att en och har vi på i för han vad med mig som här om dig var den så till kan de ni ska ett men av vill nu hon nej honom ja från vet "
        + "måste där bara när då oss hur min alla varför något ut");
    words("no", "jeg det er du ikke i at en og har vi til på hva hvad med meg mig for de som så her den kan deg dig der var han av af et men vil skal hun nei nej ham hvor "
        + "oss os min noe noget være vet ved bare om fra dette går hvorfor når ut nå nu må ja");
    words("fi", "on ei en se että hän mitä ja minä sinä mutta niin olen olet oli nyt tämä hyvä kun jos me te ne he ole voi minun sinun mikä kuin vain täällä hänen kyllä miksi "
        + "sitä mitään minua sinua tuo kaikki joo missä siellä sen tiedän meidän pitää et");
    words("pl", "nie to się w na i z że co jest do jak mnie ja tak o ale a za ty jestem czy mam tego go wiem tu masz dla być już może jej mi po od tylko ma jesteś kiedy są "
        + "był jego gdzie dobrze pan coś bardzo teraz chcę przez jeśli");
    words("cs", "to je se sa a na v co čo že ne nie ale tak jsem som já mi jak ako ho si do tady tu pro pre mě ma jste ste jsi vás byl bol ty nebo alebo když keď už jen len "
        + "dobře dobre bude jsme sme proč prečo není nie by kde ten být byť nic nič teď teraz mám");
    words("hu", "a nem az és hogy egy ez van azt mi is csak de te én jó meg ki mit ha el kell vagyok itt volt igen most mert lesz nekem ezt vagy miért már még lehet tudom "
        + "ott minden vele őt hol nagyon neked akkor úgy");
    words("ro", "nu să de și şi a e o că la în ce un pe mai cu am te eu este pentru din mă ai da bine sunt asta dar fi ca aici cum le tu acum vă ne se lui ei când unde "
        + "știu ştiu foarte trebuie care mea îl dacă");
    words("tr", "bir bu ne ve mi o için ben evet da de var sen çok iyi hayır değil ama bunu şey nasıl daha burada kadar her ki gibi seni beni şimdi yok mı benim onu bana sana "
        + "biz neden tamam mu istiyorum olduğunu sadece senin");
    words("hr", "je da se ne i to u sam na što šta nije za ti si mi kako ja li ali sve samo imam bio ovo smo od su me te gdje gde može dobro hvala šta bi kad nisam ako nema "
        + "ovdje ovde znam jesi biti ga zašto će iz mogu");
    words("sl", "je in da se ne to v sem na si za pa kaj ni so mi bi kako te z tako lahko me ti ali tukaj bil zdaj smo če kot ker hvala dobro nisem kje ga vse samo zakaj ste "
        + "moram bom ja kdo tudi nič tega");
    words("et", "ei on ja see ma sa et mis mida ta kas oli aga nii siin me kui oma te mul sul olen hästi jah ole pole seda või teda nüüd tead minu sinu oled kõik peab miks "
        + "mind sind kus välja selle");
    words("lv", "ir un es ka ne tas tu kas man nav viņš bet kā par vai to uz tev mēs jā lai no ar viņa tagad labi te būs jūs esmu ko tikai kur mani tevi viss šeit kāpēc "
        + "ja bija nē");
    words("lt", "ir ne kad tai aš yra tu kas ką jis į su man bet ar taip tik mes iš jūs kaip buvo čia mano gerai dabar jei tau kur nėra ji mane kodėl jie viskas esu to o "
        + "reikia žinau turiu");
    words("id", "yang tidak aku itu kau dan ini di apa ada akan kita dia untuk dengan saya bisa kami dari ke anda sudah jangan adalah tak boleh awak mereka lagi harus semua "
        + "tahu orang seperti tapi pergi kamu ya baik hanya telah nak");
    words("vi", "không là tôi anh có và của cô một em cho đó này với được chúng ta đã người đi sẽ ông thì phải gì những các làm mình nó ở nào thế đến ra biết để rồi");
    words("tl", "ang ng sa na ako ko mo ka ay mga hindi ito ba ni kung para si siya nang namin natin niya oo tayo lang may at ikaw wala iyon kami yan yung dito");
    words("ca", "que de no la el és i a en un una per què em ho amb les els si però més ha del bé està molt això aquí vaig sóc jo tu són meva meu us va hi estic tot fer va "
        + "gràcies tinc vull has aquest aquesta");
    words("is", "ég þú að er ekki það og í við hann á þetta hvað sem ert en þá já mér þér hún um til var nei minn með af svo hér vera þeir okkur");
    words("sq", "të dhe një për është nuk që në me e i unë ti po ne kjo ky jam çfarë mund ka do si jo këtu shumë mirë kam");
  }

  /** How many languages have a word. */
  private static final Map<String, Double> SHARED = new HashMap<>();

  static {
    WORDS.values().forEach(l -> l.forEach(w -> SHARED.merge(w, 1.0, Double::sum)));
  }

  private Languages() {}

  private static void words(String language, String list) {
    WORDS.put(language, Set.of(new HashSet<>(Arrays.asList(list.split(" "))).toArray(new String[0])));
  }

  // ---------------------------------------------------------------- what is it?

  /** The code of the language, such as "en", or null when the text is too short or it isn't clear. */
  static String of(String all) {
    String text = clean(all);
    Map<UnicodeScript, Integer> letters = new EnumMap<>(UnicodeScript.class);
    text.codePoints().filter(Character::isAlphabetic).forEach(c -> letters.merge(UnicodeScript.of(c), 1, Integer::sum));
    int sum = letters.values().stream().mapToInt(Integer::intValue).sum();
    int kana = letters.getOrDefault(UnicodeScript.HIRAGANA, 0) + letters.getOrDefault(UnicodeScript.KATAKANA, 0);
    int han = letters.getOrDefault(UnicodeScript.HAN, 0);
    if (sum < MIN_LETTERS && kana + han < MIN_LETTERS / 4) {
      return null; // one Chinese character says as much as a few letters
    }
    if (kana + han > sum * 0.6) {
      // Japanese has none of these characters, which are everywhere in Chinese.
      boolean chinese = share(text, "你们們这這吗嗎么麼很吧呢她哪", kana + han) > 0.01;
      double share = kana / (double) (kana + han);
      return share < 0.05 ? "zh" : share > 0.35 && !chinese ? "ja" : null;
    }
    UnicodeScript most = letters.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(UnicodeScript.UNKNOWN);
    if (letters.getOrDefault(most, 0) < sum * 0.8) {
      return null;
    }
    return switch (most) {
      case LATIN -> latin(text);
      case CYRILLIC -> cyrillic(text, letters.get(most));
      case ARABIC -> arabic(text, letters.get(most));
      default -> SCRIPTS.get(most);
    };
  }

  /** In small letters, each with its accent in one character. A line that is sung again and again counts twice at most. */
  private static String clean(String text) {
    Map<String, Integer> seen = new HashMap<>();
    return Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replace("i\u0307", "i").replace('’', '\'').lines()
        .filter(l -> seen.merge(l.strip(), 1, Integer::sum) <= 2).collect(Collectors.joining("\n"));
  }

  private static String latin(String text) {
    Map<String, Integer> words = new HashMap<>();
    int all = 0;
    String before = "";
    Matcher m = WORD.matcher(text);
    while (m.find()) {
      if (!m.group().equals(before)) { // "la la la" is no language
        words.merge(m.group(), 1, Integer::sum);
        all++;
      }
      before = m.group();
    }
    if (all < MIN_WORDS) {
      return null;
    }
    // Some languages have letters that say it all.
    String own = OWN.keySet().stream().filter(l -> share(OWN.get(l), words) >= WITH_OWN).max(Comparator.comparingDouble(l -> share(OWN.get(l), words))).orElse(null);
    if (own != null && alone(own, words, all)) {
      return own;
    }
    String best = null;
    double first = 0;
    double second = 0;
    for (String language : WORDS.keySet()) {
      double score = score(language, words);
      if (score > first) {
        second = first;
        first = score;
        best = language;
      } else {
        second = Math.max(second, score);
      }
    }
    return best != null && first >= second * LEAD && known(words, WORDS.get(best)::contains) >= all * MIN_SHARE && alone(best, words, all) ? best : null;
  }

  /** Whether nothing in the text looks like a second language. */
  private static boolean alone(String language, Map<String, Integer> words, int all) {
    Set<String> frequent = WORDS.get(language);
    return share(others(ALPHABETS.get(language), words), words) < FOREIGN
        && WORDS.values().stream().noneMatch(o -> known(words, w -> o.contains(w) && !frequent.contains(w)) > all * SECOND);
  }

  /** Words that many languages have count less. */
  private static double score(String language, Map<String, Integer> words) {
    double score = 0;
    for (String word : WORDS.get(language)) {
      score += words.getOrDefault(word, 0) / SHARED.get(word);
    }
    return score;
  }

  private static int known(Map<String, Integer> words, Predicate<String> which) {
    return words.entrySet().stream().filter(w -> which.test(w.getKey())).mapToInt(Map.Entry::getValue).sum();
  }

  /** How many of the different words have one of these letters. When they are only a few, they can be names. */
  private static double share(String letters, Map<String, Integer> words) {
    long n = letters.isEmpty() ? 0 : words.keySet().stream().filter(w -> w.chars().anyMatch(c -> letters.indexOf(c) >= 0)).count();
    return n < MORE_THAN_NAMES ? 0 : n / (double) words.size();
  }

  /** The letters of the text that an alphabet doesn't have. */
  private static String others(String alphabet, Map<String, Integer> words) {
    return words.keySet().stream().flatMapToInt(String::chars).filter(c -> c > 127 && Character.isLetter(c) && alphabet.indexOf(c) < 0).distinct()
        .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
  }

  /** Each of these languages has letters that the others don't have, and a text in two of them has the letters of both. */
  private static String cyrillic(String text, int letters) {
    if (share(text, "абвгдеёжзийклмнопрстуфхцчшщъыьэюяіїєґўђћљњџјѓќѕѐѝ", letters) < 0.995) {
      return null; // Kazakh, Mongolian and many more
    }
    boolean south = share(text, "љњџјђћѓќѕ", letters) > 0.003;
    boolean serbian = share(text, "ђћ", letters) > 0.002;
    boolean macedonian = share(text, "ѓќѕ", letters) > 0.002;
    boolean belarusian = share(text, "ў", letters) > 0.003;
    boolean ukrainian = share(text, "їєґ", letters) > 0.003;
    boolean bulgarian = share(text, "ъ", letters) > 0.004;
    boolean east = share(text, "ыэё", letters) > 0.003; // Russian and Belarusian
    boolean russian = share(text, "ищ", letters) > 0.01; // not Belarusian
    if (south) {
      return east || ukrainian || bulgarian || serbian == macedonian ? null : serbian ? "sr" : "mk";
    }
    if (belarusian || ukrainian) {
      return bulgarian || belarusian && (russian || ukrainian) || ukrainian && east ? null : belarusian ? "be" : "uk";
    }
    if (east) {
      return russian && !bulgarian ? "ru" : null;
    }
    return bulgarian ? "bg" : null;
  }

  /** Persian and Urdu have some letters of their own, and write others in their own way. */
  private static String arabic(String text, int letters) {
    boolean arab = share(text, "ةيكى", letters) > 0.01;
    if (share(text, "ٹڈڑےں", letters) > 0.01) {
      return arab || share(text, "ه", letters) > 0.01 ? null : "ur";
    }
    boolean persian = share(text, "پچژگ", letters) > 0.01;
    return share(text, "ێۆەڕ", letters) > 0.01 || arab == persian ? null : persian ? "fa" : "ar";
  }

  private static double share(String text, String some, int all) {
    return text.chars().filter(c -> some.indexOf(c) >= 0).count() / (double) all;
  }

  /** Whether a few characters say a lot, as in Chinese, Japanese and Korean. */
  static boolean dense(String text) {
    long letters = text.codePoints().filter(Character::isLetter).count();
    return text.codePoints().filter(c -> Character.isLetter(c) && DENSE.contains(UnicodeScript.of(c))).count() > letters * 0.2;
  }

  // ---------------------------------------------------------------- the same language?

  /** Whether a text in {@code found} can't be what a playlist calls {@code declared}, such as "de-AT" or "ger". */
  static boolean differ(String declared, String found) {
    String a = first(primary(declared));
    return found != null && known(a) && !a.equals(first(found));
  }

  private static boolean known(String language) {
    return WORDS.containsKey(language) || SCRIPTS.containsValue(language) || Set.of("ja", "zh", "ru", "uk", "be", "bg", "ar", "fa", "ur").contains(language);
  }

  private static String first(String language) {
    return ALIKE.stream().filter(g -> g.contains(language)).findFirst().map(g -> g.get(0)).orElse(language);
  }

  /** The two letters of the language in a tag, also when it has three. */
  static String primary(String tag) {
    String language = tag.strip().split("[-_]", 2)[0].toLowerCase(Locale.ROOT);
    return language.length() == 3 ? THREE.getOrDefault(language, language) : language;
  }

  private static final Map<String, String> THREE = new HashMap<>();

  static {
    for (String two : Locale.getISOLanguages()) {
      THREE.putIfAbsent(new Locale.Builder().setLanguage(two).build().getISO3Language(), two);
    }
    // Some languages have an older code besides.
    THREE.putAll(Map.ofEntries(Map.entry("ger", "de"), Map.entry("fre", "fr"), Map.entry("dut", "nl"), Map.entry("cze", "cs"), Map.entry("slo", "sk"), Map.entry("rum", "ro"),
        Map.entry("gre", "el"), Map.entry("per", "fa"), Map.entry("chi", "zh"), Map.entry("may", "ms"), Map.entry("ice", "is"), Map.entry("alb", "sq"), Map.entry("arm", "hy"),
        Map.entry("bur", "my"), Map.entry("geo", "ka"), Map.entry("mac", "mk"), Map.entry("heb", "he"), Map.entry("ind", "id"), Map.entry("yid", "yi")));
  }

  /**
   * How to name the language that {@link #of} has found.
   *
   * @param declared what the playlist says, or null. When it can be right, it is the better name.
   */
  static String nameOfText(String found, String declared) {
    if (declared != null && first(primary(declared)).equals(first(found))) {
      return name(primary(declared));
    }
    return switch (found) {
      case "no" -> "Danish or Norwegian";
      case "id" -> "Indonesian or Malay";
      case "hr" -> "Croatian or Serbian";
      case "cs" -> "Czech or Slovak";
      default -> name(found);
    };
  }

  /** Such as "German". */
  static String name(String tag) {
    String language = primary(tag);
    String name = new Locale.Builder().setLanguage(language.matches("[a-z]{2,8}") ? language : "und").build().getDisplayLanguage(Locale.ENGLISH);
    return name.isEmpty() || name.equals(language) ? tag : name;
  }
}
