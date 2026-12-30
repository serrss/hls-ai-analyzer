package ai.hlsanalyzer.packager;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * What to change in a program, so that a finding is gone.
 *
 * @param codes the checks that this is about
 * @param text  what to change, with options and values between backticks
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Setting(List<String> codes, String text) {

  public Setting {
    codes = List.copyOf(codes);
  }
}
