package ai.hlsanalyzer.packager;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * A program that made the stream, and which of its settings correct what was found.
 *
 * @param id            its name for {@code --packager}
 * @param version       as the stream says it, or null
 * @param namedIn       where the stream names it, such as "a comment in the playlist", or null when only the user did
 * @param documentation where its settings are described, or null when there are none for it here
 * @param settings      in the order of the findings, or null when there is nothing to change or no setting is known
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PackagerReport(String id, String name, String version, String namedIn, String documentation, List<Setting> settings) {
}
