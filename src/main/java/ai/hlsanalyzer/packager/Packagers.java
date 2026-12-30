package ai.hlsanalyzer.packager;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Table;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.probe.Maker;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Finding;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Which program made a stream, and which of its settings correct what was found. The settings are the tables of {@code docs/packagers.md}, of
 * which a copy is in the jar.
 */
public final class Packagers {

  /**
   * The programs whose settings somebody wants to see.
   *
   * @param ids those that were named, or null for the one that the stream names
   */
  public record Wanted(List<String> ids) {}

  /** The program that the stream names. */
  public static final Wanted AUTO = new Wanted(null);

  /**
   * @param comment       what it writes into its playlists, with its version, or null when it writes nothing
   * @param basis         where the settings come from, or null when there are none for this program
   * @param documentation the same as an address
   */
  private record Program(String id, String name, Pattern comment, String basis, String documentation) {}

  /** What a stream says about who made it. */
  private record Named(String id, String version, String in) {}

  private static final String VERSION = "[\\w.+-]{1,60}";
  /** The beginning of a comment. Whole sentences follow: a playlist can also name a program because it was used to test it. */
  private static final String COMMENT = "(?m)^#+[ \\t]*";

  private static final List<Program> PROGRAMS = List.of(
      new Program("ffmpeg", "FFmpeg", null, "Each of them was tried with FFmpeg 7.1.1, except for updates.",
          "https://ffmpeg.org/ffmpeg-formats.html#hls-2"),
      new Program("shaka-packager", "Shaka Packager", Pattern.compile(COMMENT + "Generated with https://github\\.com/(?:shaka-project|google)/shaka-packager "
          + "version (" + VERSION + ")"),
          "From the documentation and the source code of version 3.9.3, not tried here.",
          "https://shaka-project.github.io/shaka-packager/html/tutorials/hls.html"),
      new Program("bento4", "Bento4", Pattern.compile(COMMENT + "Created with Bento4 (mp4-(?:dash|hls)\\.py,? (?:VERSION=|version )" + VERSION + ")"),
          "From the documentation and the source code of version 1.6.0-641, not tried here.", "https://www.bento4.com/documentation/"),
      new Program("mediaconvert", "AWS Elemental MediaConvert", null, "From the reference of its API, not tried here.",
          "https://docs.aws.amazon.com/mediaconvert/latest/apireference/jobs.html"),
      new Program("unified-streaming", "Unified Streaming Platform", Pattern.compile(COMMENT + "Created with Unified Streaming Platform ?"
          + "\\(version=(" + VERSION + ")\\)"), null, null),
      new Program("mediafilesegmenter", "Apple's mediafilesegmenter", null, null, null),
      new Program("elemental", "an encoder of AWS Elemental", null, null, null));

  private static final String GUIDE = "https://hls-ai-analyzer.com/docs/packagers";

  /** The comments are at the beginning, and a playlist can have megabytes. */
  private static final int BEGINNING = 8_192;

  /** Each release of FFmpeg has its own version of the library that writes files. */
  private static final Map<String, String> FFMPEG = Map.ofEntries(Map.entry("58.12", "4.0"), Map.entry("58.20", "4.1"), Map.entry("58.29", "4.2"),
      Map.entry("58.45", "4.3"), Map.entry("58.76", "4.4"), Map.entry("59.16", "5.0"), Map.entry("59.27", "5.1"), Map.entry("60.3", "6.0"),
      Map.entry("60.16", "6.1"), Map.entry("61.1", "7.0"), Map.entry("61.7", "7.1"), Map.entry("62.3", "8.0"), Map.entry("62.12", "8.1"),
      Map.entry("63.1", "9.0"), Map.entry("63.16", "9.1"));

  private static final Pattern CODE = Pattern.compile("`([A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+)`");
  private static final Pattern FROM = Pattern.compile("^Version ([\\d.]+) or later");

  /** By the name of the program. Behind the patterns, because reading the tables needs them. */
  private static final Map<String, List<Setting>> SETTINGS = load();

  private Packagers() {
  }

  /**
   * Reads the value of {@code --packager}.
   *
   * @throws IllegalArgumentException with a text for the user
   */
  public static Wanted wanted(String names) {
    List<String> ids = new ArrayList<>();
    for (String n : names.split(",", -1)) {
      String name = n.strip().toLowerCase(Locale.ROOT);
      if ((name.equals("auto") || name.equals("none")) && names.strip().equalsIgnoreCase(name)) {
        return name.equals("auto") ? AUTO : new Wanted(List.of());
      }
      if (name.equals("auto") || name.equals("none")) {
        throw new IllegalArgumentException("'" + name + "' can't stand together with other names");
      }
      String id = name.equals("shaka") ? "shaka-packager" : name;
      if (PROGRAMS.stream().noneMatch(p -> p.basis() != null && p.id().equals(id))) {
        throw new IllegalArgumentException("'" + n.strip() + "' isn't one of auto, none, "
            + PROGRAMS.stream().filter(p -> p.basis() != null).map(Program::id).collect(Collectors.joining(", ")));
      }
      if (!ids.contains(id)) {
        ids.add(id);
      }
    }
    return new Wanted(List.copyOf(ids));
  }

  /** What to change so that this check finds nothing, by the name of each program that has such a setting. */
  public static Map<String, String> settings(String code) {
    Map<String, String> out = new LinkedHashMap<>();
    for (Program p : PROGRAMS) {
      of(p, code).ifPresent(s -> out.put(p.name(), s.text()));
    }
    return out;
  }

  /**
   * The same report with the program that made the stream, and what to change in it. This comes last, so that nothing is said about a finding
   * that somebody ignores.
   *
   * @param documents the playlists as they were loaded, the one that was asked for first
   */
  public static AnalysisReport describe(AnalysisReport r, List<Document> documents, Wanted wanted) {
    if (wanted.ids() != null && wanted.ids().isEmpty()) {
      return r;
    }
    Named named = named(r, documents);
    List<String> ids = wanted.ids() != null ? wanted.ids() : named == null ? List.of() : List.of(named.id());
    if (ids.isEmpty()) {
      return r;
    }
    List<PackagerReport> out = new ArrayList<>();
    for (String id : ids) {
      Program p = program(id);
      Named by = named != null && named.id().equals(id) ? named : new Named(id, null, null);
      List<Setting> settings = settings(p, r.findings(), by.version());
      out.add(new PackagerReport(id, p.name(), by.version(), by.in(), p.documentation(), settings.isEmpty() ? null : settings));
    }
    List<String> without = out.stream().filter(p -> wanted.ids() != null && p.settings() == null && !r.findings().isEmpty()).map(PackagerReport::name).toList();
    return (without.isEmpty() ? r : r.withExtra(List.of(), List.of("No setting of " + String.join(" or ", without) + " is known for what was found (--packager)."), null))
        .withPackagers(List.copyOf(out));
  }

  /** Who made the stream, as a sentence, or null when it doesn't say it. */
  public static String madeWith(AnalysisReport r) {
    PackagerReport p = r.packagers() == null ? null : r.packagers().stream().filter(x -> x.namedIn() != null).findFirst().orElse(null);
    if (p == null) {
      return null;
    }
    Program other = program("mediaconvert");
    return "Made with " + p.name() + (p.version() == null ? "" : " " + p.version()) + ", says " + p.namedIn() + "."
        + (p.id().equals("elemental") && !settings(other, r.findings(), null).isEmpty()
        ? " If that was MediaConvert, --packager mediaconvert shows what to change." : "");
  }

  /** What to change, as a table for each program. */
  public static List<Table> tables(AnalysisReport r) {
    return r.packagers() == null ? List.of() : r.packagers().stream().filter(p -> p.settings() != null).map(p -> new Table("What to change in " + p.name(),
        program(p.id()).basis() + (p.id().equals("ffmpeg") && p.namedIn() != null && r.packagers().size() == 1
            ? " If another program wrote the playlists, name it with --packager." : "") + " More: " + GUIDE + "#" + p.name().toLowerCase(Locale.ROOT).replace(' ', '-'),
        List.of("Finding", "What to change"),
        p.settings().stream().map(s -> List.of(s.codes().stream().map(c -> "`" + c + "`").collect(Collectors.joining("\n")), s.text())).toList(), true)).toList();
  }

  private static Program program(String id) {
    return PROGRAMS.stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow();
  }

  private static Optional<Setting> of(Program p, String code) {
    return SETTINGS.getOrDefault(p.name(), List.of()).stream().filter(s -> s.codes().contains(code)).findFirst();
  }

  /** The settings for these findings, each with the codes that it is for. */
  private static List<Setting> settings(Program p, List<Finding> findings, String version) {
    Map<String, List<String>> codes = new LinkedHashMap<>();
    for (String code : findings.stream().map(Finding::code).distinct().toList()) {
      of(p, code).filter(s -> !has(version, s.text())).ifPresent(s -> codes.computeIfAbsent(s.text(), k -> new ArrayList<>()).add(code));
    }
    return codes.entrySet().stream().map(e -> new Setting(e.getValue(), e.getKey())).toList();
  }

  /** Whether an update is all that a setting asks for, and this version is already late enough. A build without a version can be named by its commit. */
  static boolean has(String version, String setting) {
    Matcher from = FROM.matcher(setting);
    Matcher own = Pattern.compile("^v?(\\d{1,6}(?:\\.\\d{1,6})+)").matcher(version == null ? "" : version);
    return from.find() && own.find() && Arrays.compare(numbers(own.group(1)), numbers(from.group(1))) >= 0;
  }

  private static int[] numbers(String version) {
    return Pattern.compile("\\.").splitAsStream(version).mapToInt(Integer::parseInt).toArray();
  }

  // ---------------------------------------------------------------- who made it

  private static Named named(AnalysisReport r, List<Document> documents) {
    for (Document d : documents) {
      String text = d.text() == null ? "" : d.text().substring(0, Math.min(d.text().length(), BEGINNING));
      for (Program p : PROGRAMS) {
        Matcher m = p.comment() == null ? null : p.comment().matcher(text);
        if (m != null && m.find()) {
          return new Named(p.id(), m.group(1).replaceFirst(",? (?:VERSION=|version )", " "), "a comment in the playlist");
        }
      }
    }
    Maker maker = r.playlists().stream().filter(p -> p.segments() != null).flatMap(p -> p.segments().stream()).map(SegmentReport::maker)
        .filter(Objects::nonNull).findFirst().orElse(null);
    return maker == null ? null : new Named(maker.program(), maker.program().equals("ffmpeg") ? ffmpeg(maker.version()) : maker.version(),
        maker.segments() ? "the service information in the segments" : "the initialization section");
  }

  /** The version of FFmpeg for that of its library, such as {@code 61.7.100}. */
  static String ffmpeg(String library) {
    if (library == null) {
      return null;
    }
    String release = FFMPEG.get(library.substring(0, library.lastIndexOf('.')));
    return (release == null ? "" : release + " ") + "(libavformat " + library + ")";
  }

  // ---------------------------------------------------------------- the tables of the guide

  private static Map<String, List<Setting>> load() {
    try (InputStream in = CheckCatalog.class.getResourceAsStream("packagers.md")) {
      if (in == null) {
        throw new IllegalStateException("packagers.md is missing from the jar");
      }
      return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Reads the Markdown: the rows {@code | `CODE`, `CODE` | what to change |} below the heading with the name of the program. */
  static Map<String, List<Setting>> parse(String markdown) {
    Map<String, List<Setting>> out = new LinkedHashMap<>();
    String section = "";
    for (String line : markdown.lines().toList()) {
      if (line.startsWith("## ")) {
        section = line.substring(3).strip();
      } else if (line.startsWith("| `")) {
        String[] cells = line.split("(?<!\\\\)\\|", -1);
        List<String> codes = CODE.matcher(cells[1]).results().map(m -> m.group(1)).toList();
        if (!codes.isEmpty()) {
          out.computeIfAbsent(section, k -> new ArrayList<>()).add(new Setting(codes, cells[2].replace("\\|", "|").strip()));
        }
      }
    }
    return out;
  }
}
