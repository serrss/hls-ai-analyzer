package ai.hlsanalyzer.players;

import ai.hlsanalyzer.players.Docs.Answer;
import ai.hlsanalyzer.players.Docs.Level;
import ai.hlsanalyzer.players.Needs.Quality;
import ai.hlsanalyzer.players.Needs.Track;
import ai.hlsanalyzer.players.PlayerReport.Kind;
import ai.hlsanalyzer.players.PlayerReport.Plays;
import ai.hlsanalyzer.players.PlayerReport.Point;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.probe.SegmentReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * {@code --players}: where a stream plays. Nothing is played. This compares what the stream needs with what the makers of the players
 * write about them.
 */
public final class Players {

  public static final String ALL = "all";
  /** Of what isn't documented. A hostile playlist can have any number of codecs and key formats. */
  private static final int MAX_NAMES = 6;
  /** The findings that say more about a file that a page can't load. */
  private static final String REFUSED = " (CORS_BLOCKED or MIXED_CONTENT_BLOCKED)";

  /**
   * What the servers don't let a web page load: the kinds of files, such as "segments".
   *
   * @param top    of the playlist that a player opens first
   * @param lists  of the other playlists, by their address in the master playlist
   * @param others what belongs to no playlist
   */
  public record Refused(Set<String> top, Map<URI, Set<String>> lists, Set<String> others) {

    public static final String STEERING = "steering manifest";
    public static final Refused NOTHING = new Refused(Set.of(), Map.of(), Set.of());

    /** For the playlist with this address. A page that can't load the first one doesn't get to any other. */
    Set<String> of(URI playlist) {
      Set<String> all = new LinkedHashSet<>(top);
      all.addAll(playlist == null ? Set.of() : lists.getOrDefault(playlist, Set.of()));
      return all;
    }
  }

  /**
   * A player that somebody asks for.
   *
   * @param year     the oldest model year of a TV that has to play it, or null
   * @param required whether it is a mistake when it can't play the stream
   */
  public record Wanted(String id, Integer year, boolean required) {}

  /**
   * A player that the analyzer knows.
   *
   * @param version the version, or the range of versions, that the answers are about, or null
   * @param oldest  the first model year of a TV, or null
   * @param newest  the last one, or null
   */
  public record Known(String id, String name, String version, Integer oldest, Integer newest) {}

  private Players() {}

  public static List<Known> known() {
    return KnownPlayers.ALL.stream().map(d -> new Known(d.id, d.name, d.version, d.tv() ? d.oldest() : null, d.tv() ? d.newest() : null)).toList();
  }

  /** The names for {@code --players}. */
  public static List<String> names() {
    return KnownPlayers.ALL.stream().map(d -> d.id).toList();
  }

  /**
   * @param list {@code all}, or names with commas between them. A TV can have the oldest model year that has to play it: {@code tizen:2019}
   * @throws IllegalArgumentException when one isn't known, with a message for the user
   */
  public static List<Wanted> wanted(String list) {
    Map<String, Wanted> named = new LinkedHashMap<>();
    boolean all = false;
    for (String item : list.split(",", -1)) {
      String name = item.strip().toLowerCase(Locale.ROOT);
      int colon = name.indexOf(':');
      String id = colon < 0 ? name : name.substring(0, colon);
      if (id.equals(ALL) && colon < 0) {
        all = true;
        continue;
      }
      Docs d = KnownPlayers.ALL.stream().filter(x -> x.id.equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException(
          "there is no player \"" + id + "\". Known are " + String.join(", ", names()) + " and " + ALL));
      // The year is that of the oldest model that has to play the stream, so of two years the earlier one counts.
      named.merge(id, new Wanted(id, colon < 0 ? null : year(d, name.substring(colon + 1)), true),
          (one, two) -> one.year() == null || two.year() != null && two.year() < one.year() ? two : one);
    }
    if (!all) {
      return List.copyOf(named.values());
    }
    return KnownPlayers.ALL.stream().map(d -> named.getOrDefault(d.id, new Wanted(d.id, null, false))).toList();
  }

  private static Integer year(Docs d, String text) {
    if (!d.tv()) {
      throw new IllegalArgumentException(d.id + " has no model years. Only " + String.join(" and ", KnownPlayers.ALL.stream().filter(Docs::tv).map(x -> x.id).toList())
          + " have them");
    }
    if (!text.matches("\\d{4}") || Integer.parseInt(text) < d.oldest() || Integer.parseInt(text) > d.newest()) {
      throw new IllegalArgumentException("the model year of " + d.id + " has to be from " + d.oldest() + " to " + d.newest());
    }
    return Integer.parseInt(text);
  }

  /**
   * @param top      the playlist that a player opens
   * @param media    the playlists by the address in the master playlist, null for one that isn't known
   * @param segments what was learned about some segments of these playlists, null for nothing
   * @param refused  what a page can't load
   */
  public static List<PlayerReport> check(Playlist top, Function<URI, Playlist> media, Function<URI, List<SegmentReport>> segments, List<Wanted> wanted,
                                         Refused refused) {
    Needs needs = Needs.of(top, media, segments, refused);
    return wanted.stream().map(w -> report(KnownPlayers.ALL.stream().filter(d -> d.id.equals(w.id())).findFirst().orElseThrow(), needs, w.year(), refused.others())).toList();
  }

  /** Those that the user asked for by name, and that can't play the stream or surely leave out a part of it. */
  public static List<Finding> findings(List<PlayerReport> reports, List<Wanted> wanted, String source) {
    List<Finding> out = new ArrayList<>();
    for (int i = 0; i < reports.size(); i++) {
      PlayerReport r = reports.get(i);
      String why = String.join(" ", r.points().stream().filter(p -> p.kind() == Kind.NOT_PLAYED).map(Point::text).toList());
      if (!wanted.get(i).required() || why.isEmpty()) {
        continue;
      }
      out.add(r.plays() == Plays.NO
          ? new Finding(Severity.ERROR, "PLAYER_CANNOT_PLAY", name(r) + " can't play the stream. " + why, source, null, "Documentation of " + r.name())
          : new Finding(Severity.WARNING, "PLAYER_LEAVES_OUT", name(r) + (r.plays() == Plays.MAYBE ? " plays at most" : " plays only") + " a part of the stream. " + why,
              source, null, "Documentation of " + r.name()));
    }
    return out;
  }

  /** For the reports: a row for each player. */
  public static List<List<String>> rows(List<PlayerReport> reports) {
    return reports.stream().map(r -> List.of(name(r), r.verdict(), String.join("\n", r.points().stream().map(Point::text).toList()))).toList();
  }

  /** With the version of a player, or the model year of a TV that somebody asked for. */
  private static String name(PlayerReport r) {
    return r.name() + (r.modelYear() != null ? " (" + r.modelYear() + ")" : r.version() == null || r.version().contains(" to ") ? "" : " " + r.version());
  }

  // ---------------------------------------------------------------- one player

  /**
   * @param level   the worst of the answers
   * @param year    the first model year that plays it, or 0
   * @param answers those about a year, and those that aren't YES
   */
  private record Judged(Level level, int year, List<Answer> answers) {

    boolean plays() {
      return level != Level.NO;
    }

    /** All reasons, because somebody who removes one wants to know the next. */
    List<String> why() {
      return answers.stream().filter(a -> a.level() == Level.NO).map(Answer::why).distinct().toList();
    }
  }

  /** @param refused what a page can't load besides the playlists and their files */
  private static PlayerReport report(Docs d, Needs needs, Integer wantedYear, Set<String> refused) {
    int newest = wantedYear == null ? d.newest() : wantedYear;
    List<Point> points = new ArrayList<>();
    boolean lowLatency = needs.features().contains(Feature.LOW_LATENCY);
    Map<String, List<Judged>> sound = new LinkedHashMap<>();
    needs.sound().forEach((group, tracks) -> sound.put(group, tracks.stream().map(t -> t == Track.INSIDE ? judged(List.of()) : judge(d, t, newest, lowLatency)).toList()));
    Map<String, Judged> heard = new LinkedHashMap<>(); // often thousands of qualities have the same group
    sound.forEach((group, tracks) -> heard.put(group, heard(tracks)));
    List<Judged> qualities = needs.qualities().stream().map(q -> judge(d, q, heard, newest, lowLatency)).toList();
    List<Judged> playable = qualities.stream().filter(Judged::plays).toList();
    int since = playable.stream().mapToInt(Judged::year).min().orElse(0);

    // Sound that belongs to a quality that plays, while other sound of the same group plays.
    Set<String> used = new LinkedHashSet<>();
    for (int i = 0; i < qualities.size(); i++) {
      if (qualities.get(i).plays() && needs.qualities().get(i).group() != null) {
        used.add(needs.qualities().get(i).group());
      }
    }
    List<Judged> tracks = sound.entrySet().stream().filter(e -> used.contains(e.getKey())).flatMap(e -> e.getValue().stream()).toList();
    List<Judged> subtitles = needs.subtitles().stream().map(t -> subtitles(d, t, newest, lowLatency)).toList();

    boolean all = missing(qualities, "qualities", "doesn't play", "don't play", points);
    boolean part = !playable.isEmpty() && playable.size() < qualities.size();
    if (!all) {
      part |= tracks.stream().anyMatch(t -> !t.plays());
      missing(tracks, "sound tracks", "doesn't play", "don't play", points);
      part |= subtitles.stream().anyMatch(t -> !t.plays());
      missing(subtitles, "subtitle tracks", "isn't shown", "aren't shown", points);
      all = d.needsSubtitles && needs.subtitles().stream().anyMatch(t -> t.standard() && !t.refused().isEmpty());
    }
    if (d.web && !all) {
      List<String> ads = refused.stream().filter(k -> !k.equals(Refused.STEERING)).toList();
      if (!ads.isEmpty()) {
        points.add(new Point(Kind.NOT_PLAYED, "The page can't load the " + and(ads) + REFUSED + "."));
        part = true;
      }
      if (refused.contains(Refused.STEERING)) {
        points.add(new Point(Kind.IGNORED, "The page can't load the " + Refused.STEERING + REFUSED + ", so the player doesn't change to another CDN."));
      }
    }
    if (!all) {
      List<Judged> shown = new ArrayList<>(playable);
      tracks.stream().filter(Judged::plays).forEach(shown::add);
      subtitles.stream().filter(Judged::plays).forEach(shown::add);
      if (d.tv() && wantedYear == null) {
        newer(d, playable, since, "quality", "qualities", points);
        newer(d, tracks.stream().filter(Judged::plays).toList(), since, "sound track", "sound tracks", points);
        newer(d, subtitles.stream().filter(Judged::plays).toList(), since, "subtitle track", "subtitle tracks", points);
      }
      depends(playable, shown, points);
      apps(d, needs, points);
      features(d, needs, shown, newest, wantedYear == null ? since : newest, points);
    }
    boolean year = d.tv() && !all && wantedYear == null;
    // The answer is about the first model year that plays anything, and not about a quality that only newer ones play.
    Plays plays = all ? Plays.NO : playable.stream().filter(q -> !year || q.year() <= Math.max(since, d.oldest())).allMatch(q -> q.level() == Level.MAYBE) ? Plays.MAYBE
        : part ? Plays.PARTLY : Plays.YES;
    return new PlayerReport(d.id, d.name, d.version, wantedYear, plays, year ? d.release(Math.max(since, d.oldest())).version() : null,
        year ? (Integer) Math.max(since, d.oldest()) : null, List.copyOf(points), d.sources);
  }

  /** One of the sound tracks is enough. But a player starts with the first one, and doesn't try the others when it can't load that. */
  private static Judged heard(List<Judged> tracks) {
    return tracks.get(0).answers().stream().anyMatch(Players::blocked) ? tracks.get(0)
        : tracks.stream().reduce((a, b) -> b.level().compareTo(a.level()) < 0 || b.level() == a.level() && b.year() < a.year() ? b : a).orElseThrow();
  }

  /** @param heard for each group, the sound that counts */
  private static Judged judge(Docs d, Quality q, Map<String, Judged> heard, int newest, boolean lowLatency) {
    Judged own = judge(d, q.media(), newest, lowLatency);
    if (q.group() == null) {
      return own;
    }
    List<Answer> answers = new ArrayList<>(own.answers());
    // When a page can load neither the pictures nor the sound, it is enough to say it once.
    boolean blocked = own.answers().stream().anyMatch(Players::blocked);
    heard.get(q.group()).answers().stream().filter(a -> !blocked || !blocked(a)).forEach(answers::add);
    return judged(answers);
  }

  private static Judged judge(Docs d, Track t, int newest, boolean lowLatency) {
    List<Answer> answers = loaded(d, t, !t.features().contains(Feature.SOUND_APART) ? "" : t.standard() ? " of the default sound track" : " of the sound", "");
    answers.add(d.version(t.version(), lowLatency));
    t.packed().forEach(p -> answers.add(d.container(p)));
    t.codecs().forEach(c -> answers.add(d.codec(t.mostly(), c)));
    if (t.codecs().isEmpty()) {
      String what = t.features().contains(Feature.SOUND_APART) ? "the codecs of the sound" : "the codecs";
      answers.add(new Answer(Level.MAYBE, 0, what, what + " aren't known: the playlists don't say them, and no segment was read with ffprobe"));
    }
    t.ciphers().forEach(keys -> answers.add(d.cipher(t.mostly(), keys)));
    t.features().forEach(f -> answers.add(d.feature(f)));
    return judged(at(d, answers, newest));
  }

  private static Judged subtitles(Docs d, Track t, int newest, boolean lowLatency) {
    List<Answer> answers = loaded(d, t, t.standard() ? " of the default subtitles" : " of the subtitles",
        !d.needsSubtitles ? "" : t.standard() ? ", and the player stops there" : ", and the player stops when a viewer turns them on");
    answers.add(d.version(t.version(), lowLatency));
    if (t.mostly() != null) {
      answers.add(d.subtitles(t.mostly()));
    }
    return judged(at(d, answers, newest));
  }

  /**
   * @param whose files they are, when it isn't clear
   * @param then  what the player does about it, when that is a surprise
   * @return a list to add to, with the reason why a page can't load the playlist or its files
   */
  private static List<Answer> loaded(Docs d, Track t, String whose, String then) {
    List<Answer> answers = new ArrayList<>();
    if (d.web && !t.refused().isEmpty()) {
      String what = and(t.refused().stream().map(kind -> kind.replace("subtitle segments", "segments")).toList()) + whose;
      answers.add(new Answer(Level.NO, 0, what, "the page can't load the " + what + REFUSED + then));
    }
    return answers;
  }

  private static boolean blocked(Answer a) {
    return a.why() != null && a.why().contains(REFUSED);
  }

  private static Judged judged(List<Answer> answers) {
    return new Judged(answers.stream().map(Answer::level).reduce(Level.YES, (a, b) -> b.compareTo(a) > 0 ? b : a), answers.stream().mapToInt(Answer::year).max().orElse(0),
        answers.stream().filter(a -> a.level() != Level.YES || a.year() > 0).toList());
  }

  /** What is true for a TV of this model year. */
  private static List<Answer> at(Docs d, List<Answer> answers, int year) {
    return answers.stream().map(a -> a.year() <= year ? a : new Answer(Level.NO, a.year(), a.what(), a.what() + " needs " + name(d, a.year()))).toList();
  }

  private static String name(Docs d, int year) {
    Docs.Release r = d.release(year);
    return r.version() + " (" + r.year() + ")";
  }

  // ---------------------------------------------------------------- the points

  /** @return whether none of them plays */
  private static boolean missing(List<Judged> all, String many, String doesnt, String dont, List<Point> points) {
    Map<String, Integer> reasons = new LinkedHashMap<>();
    all.stream().filter(j -> !j.plays()).forEach(j -> j.why().forEach(why -> reasons.merge(why, 1, Integer::sum)));
    reasons.forEach((why, count) -> points.add(new Point(Kind.NOT_PLAYED, all.size() == 1 || count == all.size() ? capital(why) + "."
        : count + " of " + all.size() + " " + many + " " + (count == 1 ? doesnt : dont) + ": " + why + ".")));
    return !all.isEmpty() && all.stream().noneMatch(Judged::plays);
  }

  /** What only newer models play, compared with the first model year that plays anything. */
  private static void newer(Docs d, List<Judged> all, int since, String one, String many, List<Point> points) {
    Map<Integer, List<Judged>> years = new LinkedHashMap<>();
    all.stream().filter(j -> j.year() > d.oldest()).forEach(j -> years.computeIfAbsent(j.year(), y -> new ArrayList<>()).add(j));
    years.forEach((year, some) -> {
      if (year < since || year == since && !one.equals("quality")) {
        return;
      }
      Set<String> what = new LinkedHashSet<>();
      some.forEach(j -> j.answers().stream().filter(a -> a.year() == year).forEach(a -> what.add(a.what())));
      points.add(new Point(Kind.NEWER, capital(and(List.copyOf(what))) + (what.size() == 1 ? " needs " : " need ") + name(d, year)
          + (some.size() == all.size() && one.equals("quality") ? "." : all.size() == 1 ? ": the only " + one + "." : ": " + some.size() + " of " + all.size() + " " + many + ".")));
    });
  }

  private static void depends(List<Judged> playable, List<Judged> shown, List<Point> points) {
    Set<String> reasons = new LinkedHashSet<>();
    shown.forEach(j -> j.answers().stream().filter(a -> a.level() == Level.MAYBE && a.why() != null).forEach(a -> reasons.add(a.why())));
    for (String why : reasons) {
      long count = playable.stream().filter(has(why)).count();
      points.add(new Point(Kind.DEPENDS, capital(why) + (count == 0 || count == playable.size() ? "." : " (" + count + " of " + playable.size() + " qualities).")));
    }
  }

  private static Predicate<Judged> has(String why) {
    return j -> j.answers().stream().anyMatch(a -> why.equals(a.why()));
  }

  private static void apps(Docs d, Needs needs, List<Point> points) {
    d.steps.forEach((when, what) -> {
      if (when instanceof Feature f && needs.features().contains(f) || when instanceof Packed p && (needs.qualities().stream().anyMatch(q -> q.media().packed().contains(p))
          || needs.sound().values().stream().flatMap(List::stream).anyMatch(t -> t.packed().contains(p)))) {
        points.add(new Point(Kind.APP, what));
      }
    });
  }

  private static void features(Docs d, Needs needs, List<Judged> shown, int newest, int since, List<Point> points) {
    List<String> ignored = new ArrayList<>();
    Set<String> unknown = new LinkedHashSet<>();
    shown.forEach(j -> j.answers().stream().filter(a -> a.level() == Level.MAYBE && a.why() == null).forEach(a -> unknown.add(a.what())));
    for (Feature f : needs.features()) {
      Answer a = d.feature(f);
      if (a.level() == Level.NO || a.year() > newest) {
        ignored.add(f.label() + " (" + f.without() + ")");
      } else if (a.level() == Level.MAYBE) {
        unknown.add(f.label());
      } else if (a.year() > since) {
        points.add(new Point(Kind.NEWER, capital(f.label()) + (f == Feature.LOW_LATENCY ? " needs " : " need ") + name(d, a.year()) + "."));
      }
    }
    if (!ignored.isEmpty()) {
      points.add(new Point(Kind.IGNORED, "It ignores " + and(ignored) + "."));
    }
    if (!unknown.isEmpty()) {
      points.add(new Point(Kind.NOT_DOCUMENTED, "Its documentation on HLS doesn't mention " + String.join(", ", unknown.stream().limit(MAX_NAMES).toList())
          + (unknown.size() > MAX_NAMES ? " and " + (unknown.size() - MAX_NAMES) + " more" : "") + "."));
    }
  }

  private static String and(List<String> items) {
    return items.size() < 2 ? String.join("", items) : String.join(", ", items.subList(0, items.size() - 1)) + " and " + items.get(items.size() - 1);
  }

  /** A name such as fMP4 keeps its letters. */
  private static String capital(String s) {
    String first = s.contains(" ") ? s.substring(0, s.indexOf(' ')) : s;
    return first.equals(first.toLowerCase(Locale.ROOT)) && !s.isEmpty() ? Character.toUpperCase(s.charAt(0)) + s.substring(1) : s;
  }
}
