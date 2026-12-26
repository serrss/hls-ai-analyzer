package ai.hlsanalyzer.analysis;

import java.util.List;

/**
 * A part of a report that is a table in every format. A cell can have several lines.
 *
 * @param explained one or two sentences about what the values are
 */
public record Table(String title, String explained, List<String> header, List<List<String>> rows) {}
