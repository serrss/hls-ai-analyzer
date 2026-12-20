package ai.hlsanalyzer.validate;

import ai.hlsanalyzer.playlist.AttributeList;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Text;
import ai.hlsanalyzer.playlist.Uris;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Corrects a playlist where a mistake has only one sensible correction. What takes a decision or a look at the media,
 * such as a missing BANDWIDTH, stays as it is. So does everything in a live playlist that mustn't change over time.
 *
 * <p>Every correction is checked: the playlist is validated again, and a correction that doesn't help, or that brings a
 * new problem, is dropped.
 */
public final class Fixer {

  /**
   * One line that changed.
   *
   * @param codes   the findings it corrects
   * @param line    the line in the original, or null when the line is new
   * @param newLine the line in the corrected playlist, or null when the line was removed
   * @param before  the original line, or null when the line is new
   * @param after   the corrected line, or null when the line was removed
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Change(List<String> codes, Integer line, Integer newLine, String before, String after) {}

  /** @param text the corrected playlist; the original one when nothing changed */
  public record Result(String text, List<Change> changes) {}

  private static final String BOM = "\uFEFF";
  /** A correction can make another one possible. */
  private static final int MAX_ROUNDS = 4;
  /** Segments far longer than the target duration are more likely a wrong EXTINF than a wrong target duration. */
  private static final int MAX_TARGET_FACTOR = 2;

  private static final Map<String, Function<Draft, Boolean>> RULES = rules();

  /** The codes of the findings it can correct, at least in some cases. */
  public static final Set<String> CODES = Set.copyOf(RULES.keySet());

  private static Map<String, Function<Draft, Boolean>> rules() {
    Map<String, Function<Draft, Boolean>> m = new LinkedHashMap<>();
    m.put("BOM", Draft::dropByteOrderMark);
    m.put("WHITESPACE", Draft::strip);
    m.put("MISSING_EXTM3U", Draft::addHeader);
    for (String tag : List.of("EXT-X-VERSION", "EXT-X-TARGETDURATION", "EXT-X-PLAYLIST-TYPE", "EXT-X-MEDIA-SEQUENCE",
        "EXT-X-DISCONTINUITY-SEQUENCE", "EXT-X-PART-INF", "EXT-X-SERVER-CONTROL", "EXT-X-ENDLIST")) {
      m.put(duplicateCode(tag), d -> d.dropRepeated(tag));
    }
    m.put("MEDIA_SEQUENCE_AFTER_SEGMENT", d -> d.moveUp("EXT-X-MEDIA-SEQUENCE"));
    m.put("DISCONTINUITY_SEQUENCE_MISPLACED", d -> d.moveUp("EXT-X-DISCONTINUITY-SEQUENCE"));
    m.put("ATTRIBUTE_NOT_QUOTED", d -> d.quotes(true));
    m.put("ATTRIBUTE_QUOTED", d -> d.quotes(false));
    m.put("MEDIA_INVALID_TYPE", d -> d.upperCase("EXT-X-MEDIA", "TYPE", "AUDIO", "VIDEO", "SUBTITLES", "CLOSED-CAPTIONS"));
    m.put("MEDIA_INVALID_DEFAULT", d -> d.upperCase("EXT-X-MEDIA", "DEFAULT", "YES", "NO"));
    m.put("MEDIA_INVALID_AUTOSELECT", d -> d.upperCase("EXT-X-MEDIA", "AUTOSELECT", "YES", "NO"));
    m.put("MEDIA_INVALID_FORCED", d -> d.upperCase("EXT-X-MEDIA", "FORCED", "YES", "NO"));
    m.put("MEDIA_DEFAULT_WITHOUT_AUTOSELECT", Draft::selectDefaults);
    m.put("MEDIA_CLOSED_CAPTIONS_WITH_URI", Draft::dropCaptionUris);
    m.put("KEY_INVALID_METHOD", d -> d.upperCase("EXT-X-KEY", "METHOD", "NONE", "AES-128", "SAMPLE-AES", "SAMPLE-AES-CTR",
        "AES-256-GCM"));
    m.put("KEY_NONE_WITH_ATTRIBUTES", Draft::emptyNoneKeys);
    m.put("START_INVALID_PRECISE", d -> d.upperCase("EXT-X-START", "PRECISE", "YES", "NO"));
    m.put("PLAYLIST_TYPE_INVALID", Draft::playlistType);
    m.put("INVALID_URI", Draft::encodeUris);
    m.put("TARGETDURATION_INVALID", Draft::targetDuration);
    m.put("TARGETDURATION_MISSING", Draft::targetDuration);
    m.put("EXTINF_EXCEEDS_TARGET", Draft::targetDuration);
    m.put("VERSION_INVALID", Draft::version);
    m.put("VERSION_TOO_LOW", Draft::version);
    m.put("PROGRAM_ID_REMOVED", d -> d.eachTag("EXT-X-STREAM-INF", a -> a.remove("PROGRAM-ID") != null));
    m.put("DEPRECATED_TAG", Draft::dropDeprecated);
    m.put("VOD_WITHOUT_ENDLIST", Draft::endList);
    return m;
  }

  private static String duplicateCode(String tag) {
    return switch (tag) {
      case "EXT-X-PART-INF", "EXT-X-SERVER-CONTROL" -> "LL_" + tag.substring("EXT-X-".length()).replace('-', '_') + "_DUPLICATE";
      default -> tag.substring("EXT-X-".length()).replace('-', '_') + "_DUPLICATE";
    };
  }

  private Fixer() {}

  /** @param uri where the playlist came from, or null */
  public static Result fix(String text, URI uri) {
    String original = text == null ? "" : text;
    Draft draft = new Draft(original, uri);
    if (Text.strip(original).startsWith("<") || draft.playlist.tags().stream().noneMatch(
        t -> Playlist.MEDIA_TAGS.contains(t.name()) || Playlist.MASTER_TAGS.contains(t.name()))) {
      return new Result(original, List.of()); // an error page, for example
    }
    for (int round = 0; round < MAX_ROUNDS; round++) {
      boolean changed = false;
      for (String code : RULES.keySet()) {
        Draft next = draft.count(code) == 0 ? null : corrected(draft, code);
        if (next != null) {
          draft = next;
          changed = true;
        }
      }
      if (!changed) {
        break;
      }
    }
    List<Change> changes = draft.changes();
    return new Result(changes.isEmpty() ? original : draft.text(), changes);
  }

  /**
   * Corrects {@code code}, and what only shows after that: once a target duration is a number, segments can be too long for it.
   * Returns null when that doesn't work out, so that no problem ever becomes more frequent.
   */
  private static Draft corrected(Draft draft, String code) {
    Draft next = draft;
    Set<String> tried = new HashSet<>();
    for (String c = code; c != null; c = next.firstNewProblem(draft)) {
      Function<Draft, Boolean> rule = RULES.get(c);
      next = new Draft(next, c);
      if (rule == null || !tried.add(c) || !rule.apply(next)) {
        return null;
      }
      next.check();
    }
    return next.count(code) < draft.count(code) ? next : null;
  }

  /** A line of the playlist, with its number and content in the original. */
  private static final class Line {
    private final Integer number;
    private final String before;
    private final String end;
    private final Set<String> codes;
    private String text;
    private boolean removed;

    private Line(Integer number, String before, String text, String end, Set<String> codes) {
      this.number = number;
      this.before = before;
      this.text = text;
      this.end = end;
      this.codes = codes;
    }

    private Line copy() {
      Line l = new Line(number, before, text, end, new LinkedHashSet<>(codes));
      l.removed = removed;
      return l;
    }
  }

  /** A version of the playlist, and what is wrong with it. */
  private static final class Draft {
    private final URI uri;
    private final String code;
    private final List<Line> lines = new ArrayList<>();
    /** Whether the last line has no line end. */
    private final boolean open;
    /** The lines that the findings and tags of {@code playlist} count. */
    private final List<Line> numbered;
    private Playlist playlist;
    /** How often each error and warning occurs. */
    private final Map<String, Integer> problems = new TreeMap<>();

    private Draft(String text, URI uri) {
      this.uri = uri;
      this.code = null;
      int from = 0;
      while (from < text.length()) {
        int lf = text.indexOf('\n', from);
        int next = lf < 0 ? text.length() : lf + 1;
        int end = lf < 0 ? next : lf > from && text.charAt(lf - 1) == '\r' ? lf - 1 : lf;
        String line = text.substring(from, end);
        lines.add(new Line(lines.size() + 1, line, line, text.substring(end, next), new LinkedHashSet<>()));
        from = next;
      }
      this.open = !lines.isEmpty() && lines.get(lines.size() - 1).end.isEmpty();
      this.numbered = List.copyOf(lines);
      check();
    }

    /** A copy to change, in order to correct {@code code}. */
    private Draft(Draft other, String code) {
      this.uri = other.uri;
      this.code = code;
      this.open = other.open;
      other.lines.forEach(l -> lines.add(l.copy()));
      this.numbered = lines.stream().filter(l -> !l.removed).toList();
      this.playlist = other.playlist;
    }

    private String text() {
      StringBuilder out = new StringBuilder();
      String lineEnd = lines.isEmpty() || lines.get(0).end.isEmpty() ? "\n" : lines.get(0).end;
      List<Line> left = lines.stream().filter(l -> !l.removed).toList();
      for (int i = 0; i < left.size(); i++) {
        Line l = left.get(i);
        out.append(l.text);
        if (i < left.size() - 1 || !open) {
          out.append(l.end.isEmpty() ? lineEnd : l.end);
        }
      }
      return out.toString();
    }

    private Draft check() {
      playlist = PlaylistParser.parse(text(), uri);
      problems.clear();
      for (Finding f : PlaylistValidator.validate(playlist)) {
        if (f.severity() != Severity.INFO) {
          problems.merge(f.code(), 1, Integer::sum);
        }
      }
      return this;
    }

    private int count(String problem) {
      return problems.getOrDefault(problem, 0);
    }

    /** What occurs more often than in {@code old}, or null. */
    private String firstNewProblem(Draft old) {
      return problems.keySet().stream().filter(c -> count(c) > old.count(c)).findFirst().orElse(null);
    }

    private List<Change> changes() {
      List<Change> out = new ArrayList<>();
      int number = 0;
      for (Line l : lines) {
        if (!l.removed) {
          number++;
        }
        if (!l.codes.isEmpty() && !(l.removed && l.number == null)) {
          out.add(new Change(List.copyOf(l.codes), l.number, l.removed ? null : number, l.before, l.removed ? null : l.text));
        }
      }
      return List.copyOf(out);
    }

    // -------------------------------------------------------------- editing

    private Line line(int number) {
      return numbered.get(number - 1);
    }

    private boolean set(Line l, String text) {
      if (l.text.equals(text)) {
        return false;
      }
      l.text = text;
      l.codes.add(code);
      return true;
    }

    private boolean remove(Line l) {
      l.removed = true;
      l.codes.add(code);
      return true;
    }

    private boolean insert(int index, String text) {
      String end = lines.isEmpty() || lines.get(0).end.isEmpty() ? "\n" : lines.get(0).end;
      lines.add(index, new Line(null, null, text, end, new LinkedHashSet<>(List.of(code))));
      return true;
    }

    /** Where a tag about the whole playlist can go: after the first line and the version. */
    private int afterHeader() {
      int after = 0;
      for (int i = 0; i < lines.size(); i++) {
        String text = Text.strip(lines.get(i).text);
        if (!lines.get(i).removed && !text.isEmpty()) {
          // "#EXTM3U url-tvg=..." isn't HLS, but it has to stay the first line too.
          if (!text.toUpperCase(Locale.ROOT).startsWith("#EXTM3U") && !text.startsWith("#EXT-X-VERSION")) {
            break;
          }
          after = i + 1;
        }
      }
      return after;
    }

    // -------------------------------------------------------------- whole lines

    private boolean dropByteOrderMark() {
      Line first = line(1);
      return first.text.startsWith(BOM) && set(first, first.text.substring(BOM.length()));
    }

    private boolean strip() {
      boolean changed = false;
      for (int number : playlist.whitespaceLines()) {
        Line l = line(number);
        changed |= set(l, Text.strip(l.text));
      }
      return changed;
    }

    private boolean addHeader() {
      List<Line> before = new ArrayList<>();
      for (Line l : lines) {
        if (l.removed) {
          continue;
        }
        String text = Text.strip(l.text);
        if (text.equals("#EXTM3U")) { // it is there, but only after these
          if (before.stream().allMatch(b -> Text.strip(b.text).isEmpty())) {
            before.forEach(this::remove);
            return true;
          }
          remove(l);
          break;
        }
        if (text.toUpperCase(Locale.ROOT).startsWith("#EXTM3U")) {
          return false; // a spelling mistake, or attributes that only some players know
        }
        before.add(l);
      }
      return insert(0, "#EXTM3U");
    }

    /** Keeps the first of several equal tags. With different values, only the highest version is an obvious choice. */
    private boolean dropRepeated(String tag) {
      List<Tag> all = playlist.tags(tag);
      List<String> values = all.stream().map(t -> t.value() == null ? "" : Text.strip(t.value())).toList();
      int keep = tag.equals("EXT-X-ENDLIST") ? all.size() - 1 : 0;
      if (tag.equals("EXT-X-VERSION")) {
        for (int i = 1; i < values.size(); i++) {
          Long best = Playlist.parseLong(values.get(keep));
          Long other = Playlist.parseLong(values.get(i));
          if (other != null && (best == null || other > best)) {
            keep = i;
          }
        }
      } else if (values.stream().distinct().count() > 1) {
        return false;
      }
      List<Line> drop = new ArrayList<>();
      for (int i = 0; i < all.size(); i++) {
        if (i != keep) {
          drop.add(line(all.get(i).line()));
        }
      }
      drop.forEach(this::remove);
      return !drop.isEmpty();
    }

    private boolean moveUp(String tag) {
      List<Tag> all = playlist.tags(tag);
      if (all.size() != 1) {
        return false;
      }
      Line l = line(all.get(0).line());
      lines.remove(l);
      lines.add(afterHeader(), l);
      return l.codes.add(code);
    }

    private boolean dropDeprecated() {
      List<Line> drop = playlist.tags().stream().filter(t -> PlaylistValidator.DEPRECATED_TAGS.contains(t.name()))
          .map(t -> line(t.line())).toList();
      drop.forEach(this::remove);
      return !drop.isEmpty();
    }

    private boolean endList() {
      // Without the last URI, the playlist was probably cut off, and more than this tag is missing.
      return playlist.danglingExtinfLines().isEmpty() && insert(lines.size(), "#EXT-X-ENDLIST");
    }

    // -------------------------------------------------------------- values

    /** A number in place of a variable would be wrong as soon as the variable changes. */
    private boolean usesVariable(List<Tag> tags) {
      return !tags.isEmpty() && line(tags.get(0).line()).text.contains("{$");
    }

    private boolean playlistType() {
      List<Tag> types = playlist.tags("EXT-X-PLAYLIST-TYPE");
      String type = Text.strip(String.valueOf(types.get(0).value())).toUpperCase(Locale.ROOT);
      return !usesVariable(types) && (type.equals("VOD") || type.equals("EVENT")) && set(line(types.get(0).line()), "#EXT-X-PLAYLIST-TYPE:" + type);
    }

    private boolean version() {
      TreeMap<Integer, List<String>> needs = PlaylistValidator.versionNeeds(playlist);
      List<Tag> versions = playlist.tags("EXT-X-VERSION");
      long version = needs.isEmpty() ? 0 : needs.lastKey();
      if (versions.size() > 1 || usesVariable(versions)) {
        return false;
      }
      if (!versions.isEmpty()) {
        String value = Text.strip(String.valueOf(versions.get(0).value()));
        Long declared = Playlist.parseLong(withoutFraction(value));
        if (declared == null && value.chars().anyMatch(c -> c >= '0' && c <= '9')) {
          return false; // "v8" may mean more than what is needed
        }
        version = Math.max(version, declared == null ? 0 : declared);
        return version > 0 && set(line(versions.get(0).line()), "#EXT-X-VERSION:" + version);
      }
      return version > 0 && playlist.startsWithExtM3u() && insert(lines.indexOf(line(1)) + 1, "#EXT-X-VERSION:" + version);
    }

    /** 6 for 6.0, and 6.5 for 6.5. */
    private static String withoutFraction(String value) {
      int point = value.indexOf('.');
      return point > 0 && value.substring(point + 1).chars().allMatch(c -> c == '0') ? value.substring(0, point) : value;
    }

    private boolean targetDuration() {
      List<Tag> tags = playlist.tags("EXT-X-TARGETDURATION");
      List<Double> durations = playlist.segments().stream().map(MediaSegment::duration).filter(Objects::nonNull).toList();
      if (tags.size() > 1 || usesVariable(tags) || durations.size() < playlist.segments().size() || durations.isEmpty()) {
        return false;
      }
      String value = tags.isEmpty() ? "" : Text.strip(String.valueOf(tags.get(0).value()));
      if (!withoutFraction(value).equals(value)) {
        return set(line(tags.get(0).line()), "#EXT-X-TARGETDURATION:" + withoutFraction(value));
      }
      if (!playlist.hasEndList()) {
        return false; // it mustn't change from one version of a live playlist to the next
      }
      long needed = Math.max(1, durations.stream().mapToLong(Math::round).max().orElse(1));
      Long declared = playlist.targetDuration();
      if (declared != null && needed > declared * MAX_TARGET_FACTOR) {
        return false;
      }
      String text = "#EXT-X-TARGETDURATION:" + needed;
      return tags.isEmpty() ? insert(afterHeader(), text) : set(line(tags.get(0).line()), text);
    }

    // -------------------------------------------------------------- attributes

    /** Changes the attributes of a tag, whose values are as they were written, with their quotes. */
    private interface Edit {
      boolean apply(Map<String, String> attributes);
    }

    private boolean eachTag(String name, Edit edit) {
      boolean changed = false;
      for (Tag t : playlist.tags()) {
        if (t.name().equals(name)) {
          changed |= edit(t, edit);
        }
      }
      return changed;
    }

    /** A line that is malformed, or that uses variables, stays as it is. */
    private boolean edit(Tag t, Edit edit) {
      Line l = line(t.line());
      AttributeList list = t.attributes();
      if (!list.problems().isEmpty() || l.text.contains("{$")) {
        return false;
      }
      Map<String, String> attributes = new LinkedHashMap<>();
      list.asMap().forEach((k, v) -> attributes.put(k, v.quoted() ? '"' + v.raw() + '"' : v.raw()));
      if (!edit.apply(attributes)) {
        return false;
      }
      List<String> parts = new ArrayList<>();
      attributes.forEach((k, v) -> parts.add(k + "=" + v));
      return set(l, "#" + t.name() + ":" + String.join(",", parts));
    }

    private static boolean quoted(String value) {
      return value.length() > 1 && value.startsWith("\"") && value.endsWith("\"");
    }

    private static String unquoted(String value) {
      return quoted(value) ? value.substring(1, value.length() - 1) : value;
    }

    private boolean quotes(boolean add) {
      boolean changed = false;
      for (Tag t : playlist.tags()) {
        if (PlaylistValidator.ATTRIBUTE_LIST_TAGS.contains(t.name())) {
          changed |= edit(t, attributes -> {
            boolean any = false;
            for (Map.Entry<String, String> a : attributes.entrySet()) {
              boolean wrong = add ? !quoted(a.getValue()) && PlaylistValidator.mustBeQuoted(t.name(), a.getKey(), a.getValue())
                  : quoted(a.getValue()) && PlaylistValidator.UNQUOTED_ATTRIBUTES.contains(a.getKey());
              if (wrong) {
                // The only value of CLOSED-CAPTIONS without quotes is NONE, so "none" isn't the name of a group.
                a.setValue(!add ? unquoted(a.getValue()) : a.getKey().equals("CLOSED-CAPTIONS")
                    && a.getValue().equalsIgnoreCase("NONE") ? "NONE" : '"' + a.getValue() + '"');
                any = true;
              }
            }
            return any;
          });
        }
      }
      return changed;
    }

    private boolean upperCase(String tag, String attribute, String... allowed) {
      return eachTag(tag, a -> {
        String value = a.get(attribute);
        String upper = value == null ? null : value.toUpperCase(Locale.ROOT);
        return upper != null && !upper.equals(value) && List.of(allowed).contains(upper) && a.replace(attribute, upper) != null;
      });
    }

    private boolean selectDefaults() {
      return eachTag("EXT-X-MEDIA", a -> "YES".equals(a.get("DEFAULT")) && "NO".equals(a.get("AUTOSELECT"))
          && a.replace("AUTOSELECT", "YES") != null);
    }

    private boolean dropCaptionUris() {
      return eachTag("EXT-X-MEDIA", a -> "CLOSED-CAPTIONS".equals(a.get("TYPE")) && a.remove("URI") != null);
    }

    private boolean emptyNoneKeys() {
      return eachTag("EXT-X-KEY", a -> "NONE".equals(a.get("METHOD")) && a.keySet().retainAll(Set.of("METHOD")));
    }

    // -------------------------------------------------------------- URIs

    private boolean encodeUris() {
      boolean changed = false;
      Set<Integer> invalid = new HashSet<>(playlist.invalidUriLines());
      for (int number : invalid) {
        Line l = line(number);
        String text = Text.strip(l.text);
        String encoded = encode(text);
        if (!text.startsWith("#") && !text.contains("{$") && !encoded.equals(text)) {
          changed |= set(l, encoded);
        }
      }
      for (Tag t : playlist.tags()) {
        if (invalid.contains(t.line()) && PlaylistValidator.ATTRIBUTE_LIST_TAGS.contains(t.name())) {
          changed |= edit(t, a -> {
            String value = a.get("URI");
            String encoded = value == null ? null : encode(value);
            return encoded != null && !encoded.equals(value) && a.replace("URI", encoded) != null;
          });
        }
      }
      return changed;
    }

    private static final String HEX = "0123456789ABCDEF";

    /** Encodes what isn't allowed in a URI, keeps its quotes, and returns it unchanged when that isn't enough. */
    private static String encode(String value) {
      boolean quoted = quoted(value);
      String uri = Text.strip(unquoted(value));
      if (uri.matches("[A-Za-z]:[/\\\\].*")) {
        return value; // a file on somebody's disk, which no player can load
      }
      int start = uri.indexOf("://") < 0 ? 0 : uri.indexOf("://") + 3;
      while (start > 0 && start < uri.length() && "/?#\\".indexOf(uri.charAt(start)) < 0) {
        start++; // a server with such a name doesn't exist, whatever its characters look like
      }
      StringBuilder out = new StringBuilder(uri.substring(0, start));
      boolean path = true;
      for (int i = start; i < uri.length(); i++) {
        char c = uri.charAt(i);
        path &= c != '?' && c != '#';
        boolean escape = c == '%' && i + 2 < uri.length() && isHex(uri.charAt(i + 1)) && isHex(uri.charAt(i + 2));
        if (c == '\\' && path) {
          out.append('/'); // a path from Windows
        } else if (c == '%' && !escape || c <= ' ' || "\"<>[\\]^`{|}".indexOf(c) >= 0) {
          out.append('%').append(HEX.charAt(c >> 4)).append(HEX.charAt(c & 15));
        } else {
          out.append(c);
        }
      }
      String encoded = out.toString();
      return Uris.isValid(encoded) ? quoted ? '"' + encoded + '"' : encoded : value;
    }

    private static boolean isHex(char c) {
      return HEX.indexOf(Character.toUpperCase(c)) >= 0;
    }
  }
}
