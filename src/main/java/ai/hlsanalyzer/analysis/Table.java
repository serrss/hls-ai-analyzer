package ai.hlsanalyzer.analysis;

import java.util.List;

/**
 * A part of a report that is a table in every format. A cell can have several lines.
 *
 * @param explained one or two sentences about what the values are
 * @param marked    whether the rows have code between backticks. Only for texts of the program: names in a stream can have backticks too
 */
public record Table(String title, String explained, List<String> header, List<List<String>> rows, boolean marked) {

  public Table(String title, String explained, List<String> header, List<List<String>> rows) {
    this(title, explained, header, rows, false);
  }
}
