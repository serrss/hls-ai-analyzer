package ai.hlsanalyzer.report;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * JUnit XML, which GitLab, Jenkins, Azure DevOps and most other CI systems show as test results. Every
 * file is a suite and every finding a test. A finding fails its test when it also fails the run
 * ({@code --fail-on}); the others pass with their message as output. A playlist without findings is
 * one passed test, so a clean report isn't an empty one.
 */
public final class JunitRenderer implements ReportRenderer {

  private final Severity failOn;

  public JunitRenderer(Severity failOn) {
    this.failOn = failOn;
  }

  @Override
  public String render(AnalysisReport report) {
    Map<String, List<Finding>> suites = new LinkedHashMap<>();
    for (PlaylistReport p : report.playlists()) {
      suites.put(ReportRenderer.shortSource(p.uri(), report.url()), new ArrayList<>());
    }
    for (Finding f : report.findings()) {
      suites.computeIfAbsent(ReportRenderer.shortSource(f.source(), report.url()), s -> new ArrayList<>()).add(f);
    }

    StringBuilder body = new StringBuilder();
    int tests = 0;
    for (Map.Entry<String, List<Finding>> suite : suites.entrySet()) {
      String file = suite.getKey().isEmpty() ? "(input)" : suite.getKey();
      List<Finding> findings = suite.getValue();
      int count = Math.max(1, findings.size());
      tests += count;
      body.append("  <testsuite").append(attribute("name", file)).append(counts(count, failures(findings)))
          .append(">\n");
      if (findings.isEmpty()) {
        body.append("    <testcase").append(attribute("classname", file)).append(attribute("name", "no findings"))
            .append("/>\n");
      }
      for (Finding f : findings) {
        test(body, file, f);
      }
      body.append("  </testsuite>\n");
    }
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<testsuites" + attribute("name", "HLS AI Analyzer")
        + counts(tests, failures(report.findings()))
        + attribute("time", String.format(Locale.ROOT, "%.3f", report.durationMs() / 1000.0)) + ">\n" + body
        + "</testsuites>\n";
  }

  private void test(StringBuilder out, String file, Finding f) {
    out.append("    <testcase").append(attribute("classname", file))
        .append(attribute("name", f.line() == null ? f.code() : f.code() + " line " + f.line())).append(">\n");
    String text = f.message() + (f.reference() == null ? "" : " (" + f.reference() + ")");
    if (f.severity().atLeast(failOn)) {
      out.append("      <failure").append(attribute("type", f.severity().name())).append(attribute("message", f.message()))
          .append('>').append(escape(file + (f.line() == null ? "" : ":" + f.line()) + "\n" + text)).append("</failure>\n");
    } else {
      out.append("      <system-out>").append(escape(f.severity() + " " + text)).append("</system-out>\n");
    }
    out.append("    </testcase>\n");
  }

  private long failures(List<Finding> findings) {
    return findings.stream().filter(f -> f.severity().atLeast(failOn)).count();
  }

  private static String counts(int tests, long failures) {
    return attribute("tests", String.valueOf(tests)) + attribute("failures", String.valueOf(failures))
        + attribute("errors", "0");
  }

  private static String attribute(String name, String value) {
    return " " + name + "=\"" + escape(value) + "\"";
  }

  /** XML 1.0 has no way to write most control characters, so one in a playlist would break the file. */
  private static String escape(String s) {
    StringBuilder out = new StringBuilder();
    s.codePoints().forEach(c -> {
      switch (c) {
        case '&' -> out.append("&amp;");
        case '<' -> out.append("&lt;");
        case '>' -> out.append("&gt;");
        case '"' -> out.append("&quot;");
        case '\n' -> out.append('\n');
        default -> out.appendCodePoint(
            (c >= 0x20 && c < 0x7F) || (c >= 0xA0 && c <= 0xD7FF) || (c >= 0xE000 && c <= 0xFFFD) || c >= 0x10000
                ? c : 0xFFFD);
      }
    });
    return out.toString();
  }
}
