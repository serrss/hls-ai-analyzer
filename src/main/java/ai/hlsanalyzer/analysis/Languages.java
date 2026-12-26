package ai.hlsanalyzer.analysis;

import java.lang.Character.UnicodeScript;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

  /** Latin letters that hardly any other language has, and how often they are there at least. */
  private record Letters(String language, String letters, double share) {}

  private static final List<Letters> LETTERS = List.of(new Letters("vi", "ơưạảấầẩẫậắằẳẵặẹẻẽếềểễệỉịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ", 0.05), new Letters("tr", "ığş", 0.03),
      new Letters("hu", "őű", 0.003), new Letters("pl", "łżśźń", 0.01), new Letters("cs", "řěůľĺŕ", 0.005), new Letters("lt", "ėųį", 0.012),
      new Letters("lv", "āēīķļņģ", 0.03), new Letters("ro", "ășțţ", 0.015), new Letters("is", "ðþ", 0.01));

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

  private Languages() {}

  private static void words(String language, String list) {
    WORDS.put(language, Set.of(new HashSet<>(Arrays.asList(list.split(" "))).toArray(new String[0])));
  }

  // ---------------------------------------------------------------- what is it?

  /** The code of the language, such as "en", or null when the text is too short or it isn't clear. */
  static String of(String text) {
    Map<UnicodeScript, Integer> letters = new EnumMap<>(UnicodeScript.class);
    text.codePoints().filter(Character::isAlphabetic).forEach(c -> letters.merge(UnicodeScript.of(c), 1, Integer::sum));
    int all = letters.values().stream().mapToInt(Integer::intValue).sum();
    int kana = letters.getOrDefault(UnicodeScript.HIRAGANA, 0) + letters.getOrDefault(UnicodeScript.KATAKANA, 0);
    int han = letters.getOrDefault(UnicodeScript.HAN, 0);
    if (all < MIN_LETTERS && kana + han < MIN_LETTERS / 4) {
      return null; // one Chinese character says as much as a few letters
    }
    if (kana + han > all * 0.6) {
      return kana > (kana + han) * 0.1 ? "ja" : "zh";
    }
    UnicodeScript most = letters.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(UnicodeScript.UNKNOWN);
    if (letters.getOrDefault(most, 0) < all * 0.8) {
      return null;
    }
    return switch (most) {
      case LATIN -> latin(text, letters.get(most));
      case CYRILLIC -> cyrillic(text, letters.get(most));
      case ARABIC -> arabic(text, letters.get(most));
      default -> SCRIPTS.get(most);
    };
  }

  private static String latin(String text, int letters) {
    Map<String, Integer> counts = new HashMap<>();
    int all = 0;
    Matcher m = WORD.matcher(text.toLowerCase(Locale.ROOT).replace('’', '\''));
    while (m.find()) {
      counts.merge(m.group(), 1, Integer::sum);
      all++;
    }
    if (all < MIN_WORDS || share(text, "ə", letters) > 0.01) { // the letter of Azerbaijani, which is a lot like Turkish
      return null;
    }
    List<String> own = LETTERS.stream().filter(l -> share(text, l.letters(), letters) > l.share()).map(Letters::language).toList();
    if (!own.isEmpty()) {
      return own.size() == 1 ? own.get(0) : null;
    }
    String best = null;
    double first = 0;
    double second = 0;
    for (Map.Entry<String, Set<String>> language : WORDS.entrySet()) {
      double score = 0;
      int known = 0;
      for (Map.Entry<String, Integer> word : counts.entrySet()) {
        if (language.getValue().contains(word.getKey())) {
          known += word.getValue();
          score += word.getValue() / (double) WORDS.values().stream().filter(w -> w.contains(word.getKey())).count();
        }
      }
      if (score > first) {
        second = first;
        first = score;
        best = known >= all * MIN_SHARE ? language.getKey() : null;
      } else {
        second = Math.max(second, score);
      }
    }
    return first >= second * LEAD ? best : null;
  }

  private static String cyrillic(String text, int letters) {
    if (share(text, "ғқңұһәөү", letters) > 0.005) {
      return null; // Kazakh, Mongolian and others
    }
    if (share(text, "ђћљњџј", letters) > 0.01) {
      return share(text, "ђћ", letters) > 0.002 ? "hr" : "bg"; // Serbian or Macedonian
    }
    if (share(text, "ў", letters) > 0.005) {
      return "be";
    }
    if (share(text, "іїєґ", letters) > 0.02) {
      return "uk";
    }
    if (share(text, "ыэё", letters) > 0.01) {
      return "ru"; // Belarusian has these as well, and ў
    }
    return share(text, "ъ", letters) > 0.01 && share(text, "ыэё", letters) == 0 ? "bg" : null;
  }

  private static String arabic(String text, int letters) {
    if (share(text, "ٹڈڑےں", letters) > 0.01) {
      return "ur";
    }
    return share(text, "ێۆەڕ", letters) > 0.01 ? null : share(text, "پچژگ", letters) > 0.01 ? "fa" : "ar";
  }

  private static double share(String text, String some, int all) {
    return text.toLowerCase(Locale.ROOT).chars().filter(c -> some.indexOf(c) >= 0).count() / (double) all;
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

  /** Such as "German". */
  static String name(String tag) {
    String language = primary(tag);
    String name = new Locale.Builder().setLanguage(language.matches("[a-z]{2,8}") ? language : "und").build().getDisplayLanguage(Locale.ENGLISH);
    return name.isEmpty() || name.equals(language) ? tag : name;
  }
}
