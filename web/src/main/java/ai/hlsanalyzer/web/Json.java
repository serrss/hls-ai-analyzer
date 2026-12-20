package ai.hlsanalyzer.web;

import java.util.List;

/** Writes JSON. Jackson needs reflection, which the JavaScript version doesn't have. */
final class Json {

  private final StringBuilder out = new StringBuilder();
  private boolean first = true;

  Json open(char bracket) {
    separate();
    out.append(bracket);
    first = true;
    return this;
  }

  Json close(char bracket) {
    out.append(bracket);
    first = false;
    return this;
  }

  /** The name of the next value. */
  Json name(String name) {
    separate();
    quote(name);
    out.append(':');
    first = true;
    return this;
  }

  /** Leaves out what is null, like the report of the command line. */
  Json put(String name, Object value) {
    if (value == null) {
      return this;
    }
    name(name);
    if (value instanceof String s) {
      quote(s);
    } else {
      out.append(value);
    }
    first = false;
    return this;
  }

  Json strings(List<String> values) {
    open('[');
    for (String s : values) {
      separate();
      quote(s);
    }
    return close(']');
  }

  private void separate() {
    if (!first) {
      out.append(',');
    }
    first = false;
  }

  private void quote(String s) {
    out.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '"' || c == '\\') {
        out.append('\\').append(c);
      } else if (c < ' ' || c == '\u2028' || c == '\u2029' || Character.isSurrogate(c)) {
        out.append("\\u");
        for (int shift = 12; shift >= 0; shift -= 4) {
          out.append(Character.forDigit(c >> shift & 0xF, 16));
        }
      } else {
        out.append(c);
      }
    }
    out.append('"');
  }

  @Override
  public String toString() {
    return out.toString();
  }
}
