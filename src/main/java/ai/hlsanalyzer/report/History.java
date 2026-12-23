package ai.hlsanalyzer.report;

import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** What happened while a live stream was watched, for the reports that people read. */
final class History {

  /** Reports go to others, so their times don't depend on where they were made. */
  static final String TITLE = "History (UTC)";

  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);
  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);

  private History() {}

  static List<WatchEvent> of(AnalysisReport r) {
    return r.watch() == null || r.watch().events() == null ? List.of() : r.watch().events();
  }

  /** With the date when the events are from more than one day. */
  static String time(WatchEvent e, List<WatchEvent> all) {
    return (day(all.get(0).time()).equals(day(all.get(all.size() - 1).time())) ? TIME : DATE).format(e.time());
  }

  private static LocalDate day(Instant t) {
    return LocalDate.ofInstant(t, ZoneOffset.UTC);
  }
}
