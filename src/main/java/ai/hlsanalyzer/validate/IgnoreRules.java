package ai.hlsanalyzer.validate;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Codes given to {@code --ignore}: exact ({@code TAB_CHARACTER}) or by prefix ({@code SEC_*}). */
public final class IgnoreRules {

  private final List<String> rules;

  private IgnoreRules(List<String> rules) {
    this.rules = rules;
  }

  /**
   * @throws IllegalArgumentException for a rule that matches no check, so a typo can't silently
   *                                  leave a finding in (or make someone believe it is ignored)
   */
  public static IgnoreRules parse(List<String> values) {
    List<String> rules = new ArrayList<>();
    for (String value : values) {
      for (String part : value.split(",")) {
        String rule = part.strip().toUpperCase(Locale.ROOT);
        if (rule.isEmpty()) {
          continue;
        }
        if (CheckCatalog.get().all().stream().noneMatch(c -> matches(rule, c.code()))) {
          throw new IllegalArgumentException("no check matches '" + part.strip() + "'");
        }
        rules.add(rule);
      }
    }
    return new IgnoreRules(List.copyOf(rules));
  }

  public boolean isEmpty() {
    return rules.isEmpty();
  }

  public boolean ignores(Finding f) {
    return rules.stream().anyMatch(r -> matches(r, f.code()));
  }

  private static boolean matches(String rule, String code) {
    return rule.endsWith("*") ? code.startsWith(rule.substring(0, rule.length() - 1)) : code.equals(rule);
  }
}
