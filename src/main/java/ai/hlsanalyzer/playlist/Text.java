package ai.hlsanalyzer.playlist;

/**
 * {@link String#strip} and {@link String#trim}, written out. The compiler for JavaScript uses the browser's {@code trim()} for
 * both, which also removes non-breaking spaces. In a playlist, these are mistakes that must be found.
 */
public final class Text {

  private Text() {}

  public static String strip(String s) {
    int from = 0;
    int to = s.length();
    while (from < to && Character.isWhitespace(s.charAt(from))) {
      from++;
    }
    while (to > from && Character.isWhitespace(s.charAt(to - 1))) {
      to--;
    }
    return s.substring(from, to);
  }

  public static String trim(String s) {
    int from = 0;
    int to = s.length();
    while (from < to && s.charAt(from) <= ' ') {
      from++;
    }
    while (to > from && s.charAt(to - 1) <= ' ') {
      to--;
    }
    return s.substring(from, to);
  }
}
