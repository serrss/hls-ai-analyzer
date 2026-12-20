package ai.hlsanalyzer.report;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.analysis.PlaylistReport;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * JUnit XML, which GitLab, Jenkins, Azure DevOps and most other CI systems show as test results. Every
 * file is a suite and every finding a test. A finding fails its test when it also fails the run
 * ({@code --fail-on}); the others pass with their message as output. A playlist without findings is
 * one passed test, so a clean report isn't an empty one, and one that couldn't be read a skipped test.
 */
public final class JunitRenderer implements ReportRenderer {

  private final Severity failOn;

  public JunitRenderer(Severity failOn) {
    this.failOn = failOn;
  }

  @Override
  public String render(AnalysisReport report) {
    StringBuilder body = new StringBuilder();
    return document(suites(body, report, ""), report.durationMs(), body);
  }

  @Override
  public String render(Overview overview) {
    StringBuilder body = new StringBuilder();
    Tests all = new Tests(0, 0, 0, 0);
    for (Overview.Stream s : overview.streams()) {
      if (s.report() != null) {
        all = all.plus(suites(body, s.report(), s.name() + ": "));
        continue;
      }
      Tests one = new Tests(1, 0, 1, 0);
      body.append("  <testsuite").append(attribute("name", s.name())).append(one.attributes()).append(">\n    <testcase")
          .append(attribute("classname", s.name())).append(attribute("name", "could not be loaded")).append("><error")
          .append(attribute("message", s.error())).append(">").append(escape(s.url())).append("</error></testcase>\n  </testsuite>\n");
      all = all.plus(one);
    }
    return document(all, overview.durationMs(), body);
  }

  private static String document(Tests tests, long durationMs, StringBuilder body) {
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<testsuites" + attribute("name", "HLS AI Analyzer") + tests.attributes()
        + attribute("time", String.format(Locale.ROOT, "%.3f", durationMs / 1000.0)) + ">\n" + body + "</testsuites>\n";
  }

  private record Tests(int count, long failures, int errors, int skipped) {
    Tests plus(Tests t) {
      return new Tests(count + t.count, failures + t.failures, errors + t.errors, skipped + t.skipped);
    }

    String attributes() {
      return attribute("tests", String.valueOf(count)) + attribute("failures", String.valueOf(failures))
          + attribute("errors", String.valueOf(errors)) + attribute("skipped", String.valueOf(skipped));
    }
  }

  /** @param stream what comes before each file name */
  private Tests suites(StringBuilder body, AnalysisReport report, String stream) {
    Map<String, List<Finding>> suites = new LinkedHashMap<>();
    Map<String, String> unread = new HashMap<>();
    for (PlaylistReport p : report.playlists()) {
      String file = ReportRenderer.shortSource(p.uri(), report.url());
      suites.put(file, new ArrayList<>());
      if (p.error() != null) {
        unread.put(file, p.error());
      }
    }
    for (Finding f : report.findings()) {
      suites.computeIfAbsent(ReportRenderer.shortSource(f.source(), report.url()), s -> new ArrayList<>()).add(f);
    }

    Tests all = new Tests(0, 0, 0, 0);
    for (Map.Entry<String, List<Finding>> suite : suites.entrySet()) {
      String file = stream + (suite.getKey().isEmpty() ? "(input)" : suite.getKey());
      List<Finding> findings = suite.getValue();
      int count = Math.max(1, findings.size());
      // The failure itself belongs to the playlist that has the URI.
      String error = findings.isEmpty() ? unread.get(suite.getKey()) : null;
      int skipped = error == null ? 0 : 1;
      Tests tests = new Tests(count, findings.stream().filter(f -> f.severity().atLeast(failOn)).count(), 0, skipped);
      all = all.plus(tests);
      body.append("  <testsuite").append(attribute("name", file)).append(tests.attributes()).append(">\n");
      if (error != null) {
        body.append("    <testcase").append(attribute("classname", file)).append(attribute("name", "not checked"))
            .append("><skipped").append(attribute("message", error)).append("/></testcase>\n");
      } else if (findings.isEmpty()) {
        body.append("    <testcase").append(attribute("classname", file)).append(attribute("name", "no findings"))
            .append("/>\n");
      }
      for (Finding f : findings) {
        test(body, file, f);
      }
      body.append("  </testsuite>\n");
    }
    return all;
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
