package ai.hlsanalyzer.report;

/**
 * Makes untrusted text (anything derived from a playlist, a server or the AI) safe to print:
 * control characters are shown as {@code \xNN} so a crafted playlist can't inject terminal escape
 * sequences into the report.
 */
public final class Sanitize {

  private Sanitize() {}

  public static String text(String s) {
    if (s == null) {
      return "";
    }
    StringBuilder out = null;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      boolean control = (c < 0x20 && c != '\n') || (c >= 0x7F && c <= 0x9F);
      if (control || c == '\t') {
        if (out == null) {
          out = new StringBuilder(s.length() + 8).append(s, 0, i);
        }
        out.append(c == '\t' ? " " : String.format("\\x%02x", (int) c));
      } else if (out != null) {
        out.append(c);
      }
    }
    return out == null ? s : out.toString();
  }
}
