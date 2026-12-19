package ai.hlsanalyzer.security;

import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Rules that hold for every {@code SEC_} code, checked against the source, the docs and an example of each. */
class SecurityCodesTest {

  private static final Path SOURCE = Path.of("src/main/java/ai/hlsanalyzer/security/SecurityValidator.java");
  private static final Path DOCS = Path.of("docs/CHECKS.md");
  private static final Pattern ROW =
      Pattern.compile("(?m)^\\| `([A-Z0-9_]+)` \\| (ERROR|WARNING|INFO)[^|]*\\| ([^|]*)\\|");

  private record Row(Severity severity, String reference) {}

  private static String read(Path p) {
    try {
      return Files.readString(p, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Set<String> codesInSource() {
    Set<String> out = new TreeSet<>();
    Matcher m = Pattern.compile("\"(SEC_[A-Z0-9_]+)\"").matcher(read(SOURCE));
    while (m.find()) {
      out.add(m.group(1));
    }
    return out;
  }

  private static Map<String, Row> documented() {
    Map<String, Row> out = new TreeMap<>();
    Matcher m = ROW.matcher(read(DOCS));
    while (m.find()) {
      if (m.group(1).startsWith("SEC_")) {
        Row old = out.put(m.group(1), new Row(Severity.valueOf(m.group(2)), m.group(3).strip()));
        assertEquals(null, old, m.group(1) + " is documented twice");
      }
    }
    return out;
  }

  static Set<String> codes() {
    return codesInSource();
  }

  @Test
  void sourceDocsAndExamplesListTheSameCodes() {
    Set<String> source = codesInSource();
    assertEquals(20, source.size(), source.toString());
    assertEquals(source, documented().keySet(), "docs/CHECKS.md");
    assertEquals(source, new TreeSet<>(SecurityExamples.all().keySet()), "SecurityExamples");
  }

  @Test
  void documentedTotalMatchesTheTables() {
    String docs = read(DOCS);
    Matcher total = Pattern.compile("(\\d+) checks in total").matcher(docs);
    assertTrue(total.find());
    assertEquals(Integer.parseInt(total.group(1)), ROW.matcher(docs).results().count());
  }

  @ParameterizedTest
  @MethodSource("codes")
  void isReportedOnceAsDocumentedAndNeverAsAnError(String code) {
    List<Finding> findings = SecurityExamples.all().get(code);
    assertNotNull(findings, "no example for " + code);
    Finding f = single(findings, code);
    Row row = documented().get(code);
    assertNotEquals(Severity.ERROR, f.severity());
    assertEquals(row.severity(), f.severity(), "severity in docs/CHECKS.md");
    assertEquals(row.reference(), f.reference() == null ? "" : f.reference(), "reference in docs/CHECKS.md");
    assertNotNull(f.source());
  }

  @ParameterizedTest
  @MethodSource("codes")
  void messageNeverContainsTheSecret(String code) {
    List<Finding> findings = SecurityExamples.all().get(code);
    for (Finding f : findings) {
      assertFalse(f.message().contains(SecurityExamples.MARKER), describe(findings));
    }
  }
}
