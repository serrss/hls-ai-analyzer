package ai.hlsanalyzer.validate;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.describe;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static ai.hlsanalyzer.testutil.Fixtures.withCode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.playlist.PlaylistParser;
import ai.hlsanalyzer.testutil.Fixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Low-Latency HLS rules (RFC 8216bis): one focused test (or a few) per {@code LL_} code, plus the
 * numeric boundaries (2x / 3x / 6x, 85%, the 0.001s epsilon) and the LL-HLS attribute syntax.
 */
class LowLatencyValidatorTest {

  private static final String SRC = Fixtures.BASE.toString();

  static final String CONTROL =
      "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,CAN-SKIP-UNTIL=24.0";
  static final String PART_INF = "#EXT-X-PART-INF:PART-TARGET=1.0";
  /** The profile for low latency asks for a date in every media playlist. */
  static final String DATE = "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T12:00:00Z";
  /** A comment in place of an omitted header tag, so line numbers stay the same in every test. */
  static final String OMITTED = "# (tag omitted)";

  static String control(String attributes) {
    return "#EXT-X-SERVER-CONTROL:" + attributes;
  }

  static String partInf(String partTarget) {
    return "#EXT-X-PART-INF:PART-TARGET=" + partTarget;
  }

  /**
   * A live LL-HLS media playlist (target duration 4s, media sequence 100). Line 4 is
   * {@code control}, line 5 is {@code partInf}, line 7 the date; lines 8-13 are three 4s segments without parts
   * (seg100-seg102, so the live window is always long enough); {@code body} starts at line 14.
   * Body items are strings or lists of strings.
   */
  static String[] ll(String control, String partInf, Object... body) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:9", "#EXT-X-TARGETDURATION:4", control,
        partInf, "#EXT-X-MEDIA-SEQUENCE:100", DATE, "#EXTINF:4.0,", "seg100.ts", "#EXTINF:4.0,", "seg101.ts",
        "#EXTINF:4.0,", "seg102.ts"));
    flatten(l, body);
    return l.toArray(String[]::new);
  }

  /**
   * A delta update: line 4 is {@code control}, line 5 PART-TARGET=1.0, line 6 media sequence 50;
   * {@code body} starts at line 7.
   */
  static String[] delta(String control, Object... body) {
    List<String> l = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:9", "#EXT-X-TARGETDURATION:4", control,
        PART_INF, "#EXT-X-MEDIA-SEQUENCE:50"));
    flatten(l, body);
    return l.toArray(String[]::new);
  }

  /** {@code count} segments of 4s, from {@code seg<first>.ts} on. With CAN-SKIP-UNTIL=24, a delta update has to list five. */
  static List<String> segments(int first, int count) {
    List<String> l = new ArrayList<>();
    for (int i = first; i < first + count; i++) {
      l.addAll(List.of("#EXTINF:4.0,", "seg" + i + ".ts"));
    }
    return l;
  }

  private static void flatten(List<String> into, Object... items) {
    for (Object o : items) {
      if (o instanceof String s) {
        into.add(s);
      } else if (o instanceof List<?> list) {
        list.forEach(x -> into.add((String) x));
      } else {
        throw new IllegalArgumentException("unsupported body item " + o);
      }
    }
  }

  /** One EXT-X-PART line. */
  static String part(String attributes) {
    return "#EXT-X-PART:" + attributes;
  }

  /** EXT-X-PART lines {@code name.0.ts, name.1.ts, ...} with the given DURATIONs; the first is INDEPENDENT. */
  static List<String> parts(String name, String... durations) {
    List<String> l = new ArrayList<>();
    for (int i = 0; i < durations.length; i++) {
      l.add(part("DURATION=" + durations[i] + ",URI=\"" + name + "." + i + ".ts\"" + (i == 0 ? ",INDEPENDENT=YES" : "")));
    }
    return l;
  }

  /** The parts of a parent segment followed by its EXTINF and URI ({@code name.ts}). */
  static List<String> parent(String name, String extinf, String... partDurations) {
    List<String> l = parts(name, partDurations);
    l.add("#EXTINF:" + extinf + ",");
    l.add(name + ".ts");
    return l;
  }

  static List<Finding> validate(String... lines) {
    return PlaylistValidator.validate(Fixtures.parse(lines));
  }

  /** {@link #ll} with the default (valid) server control and PART-TARGET=1.0. */
  static List<Finding> validateLl(Object... body) {
    return validate(ll(CONTROL, PART_INF, body));
  }

  static List<Finding> fixture(String resource) {
    return PlaylistValidator.validate(PlaylistParser.parse(Fixtures.text(resource), Fixtures.uri(resource)));
  }

  /** Asserts the exact multiset of finding codes. */
  static void assertCodes(List<Finding> findings, String... expected) {
    assertEquals(List.of(expected).stream().sorted().toList(), codes(findings).stream().sorted().toList(),
        describe(findings));
  }

  static void assertNone(List<Finding> findings, String code) {
    assertTrue(withCode(findings, code).isEmpty(), "unexpected " + code + " in " + describe(findings));
  }

  static void assertClean(List<Finding> findings) {
    assertTrue(findings.isEmpty(), describe(findings));
  }

  /** The single finding with {@code code}: severity, line, RFC 8216bis tag reference and source. */
  static Finding assertLl(List<Finding> findings, String code, Severity severity, Integer line, String tag) {
    Finding f = single(findings, code);
    assertEquals(severity, f.severity(), code + " severity");
    assertEquals(line, f.line(), code + " line");
    assertEquals("RFC 8216bis, " + tag, f.reference(), code + " reference");
    assertEquals(SRC, f.source(), code + " source");
    return f;
  }

  static void assertContains(Finding f, String text) {
    assertTrue(f.message().contains(text), "'" + text + "' not in: " + f.message());
  }

  // ------------------------------------------------------------------ fixtures and baselines

  @Nested
  class FixturesAndBaselines {

    @Test
    void validLlHlsFixtureHasNoFindings() {
      assertClean(fixture("llhls/valid-llhls.m3u8"));
    }

    @Test
    void deltaUpdateFixtureHasNoFindings() {
      assertClean(fixture("llhls/delta-update.m3u8"));
    }

    @Test
    void brokenFixtureHasElevenErrorsAndFourWarnings() {
      List<Finding> f = fixture("llhls/broken-llhls.m3u8");
      assertEquals(11, f.stream().filter(x -> x.severity() == Severity.ERROR).count(), describe(f));
      assertEquals(4, f.stream().filter(x -> x.severity() == Severity.WARNING).count(), describe(f));
      assertEquals(15, f.size(), describe(f));
      assertCodes(f, "LL_PART_MISSING_URI", "LL_PART_EXCEEDS_TARGET", "LL_PARTS_DURATION_MISMATCH",
          "LL_PART_TOO_SHORT", "LL_BLOCKING_RELOAD_MISSING", "LL_SERVER_CONTROL_INVALID", "LL_HOLD_BACK_TOO_SMALL",
          "LL_PART_HOLD_BACK_TOO_SMALL", "LL_CAN_SKIP_UNTIL_TOO_SMALL", "LL_SKIP_INVALID", "LL_SKIP_MISPLACED",
          "LL_PRELOAD_HINT_INVALID_TYPE", "LL_PRELOAD_HINT_MISSING_URI", "LL_RENDITION_REPORT_MISSING_URI",
          "LL_RENDITION_REPORT_INVALID");
      // Spot-check lines: the second parent (seg201.ts, line 18) is not the oldest, so its short sum counts.
      assertEquals(18, single(f, "LL_PARTS_DURATION_MISMATCH").line());
      assertEquals(14, single(f, "LL_PART_EXCEEDS_TARGET").line());
      assertEquals(15, single(f, "LL_PART_TOO_SHORT").line());
      assertEquals(13, single(f, "LL_SKIP_INVALID").line());
    }

    @Test
    void everyLowLatencyFindingCitesRfc8216bisAndATagOrASection() {
      Set<String> tags = Set.of("EXT-X-PART", "EXT-X-PART-INF", "EXT-X-SERVER-CONTROL", "EXT-X-SKIP",
          "EXT-X-PRELOAD-HINT", "EXT-X-RENDITION-REPORT");
      List<Finding> all = new ArrayList<>(fixture("llhls/broken-llhls.m3u8"));
      all.addAll(fixture("llhls/parts-without-info.m3u8"));
      all.addAll(validate(delta(CONTROL, "#EXT-X-SKIP:SKIPPED-SEGMENTS=10", segments(60, 2))));
      assertTrue(all.stream().allMatch(f -> f.code().startsWith("LL_")), describe(all));
      // These two are about the playlist as a whole, so they cite where the draft asks for it.
      Map<String, String> sections = Map.of("LL_PROGRAM_DATE_TIME_MISSING", "RFC 8216bis, Appendix B.1",
          "LL_SKIP_WITHIN_BOUNDARY", "RFC 8216bis §6.2.5.1");
      assertTrue(codes(all).containsAll(sections.keySet()), describe(all));
      for (Finding f : all) {
        if (sections.containsKey(f.code())) {
          assertEquals(sections.get(f.code()), f.reference(), f.code());
          continue;
        }
        assertTrue(f.reference().startsWith("RFC 8216bis, "), f.code() + ": " + f.reference());
        assertTrue(tags.contains(f.reference().substring("RFC 8216bis, ".length())), f.code() + ": " + f.reference());
      }
    }

    @Test
    void partsWithoutInfo() {
      List<Finding> f = fixture("llhls/parts-without-info.m3u8");
      assertCodes(f, "LL_PART_INF_MISSING", "LL_SERVER_CONTROL_MISSING", "LL_PARTS_DURATION_MISMATCH",
          "LL_PROGRAM_DATE_TIME_MISSING");
      assertEquals(11, single(f, "LL_PARTS_DURATION_MISMATCH").line());
      assertEquals(Severity.ERROR, single(f, "LL_PART_INF_MISSING").severity());
      assertEquals(9, single(f, "LL_PART_INF_MISSING").line());
      assertEquals(Severity.WARNING, single(f, "LL_SERVER_CONTROL_MISSING").severity());
      assertNull(single(f, "LL_SERVER_CONTROL_MISSING").line(), "no server control and no part-inf to point at");
    }

    @Test
    void cleanBuiltPlaylistHasNoFindings() {
      assertClean(validateLl(parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0"),
          parent("seg104", "4.0", "1.0", "1.0", "1.0", "1.0"), parts("part105", "1.0", "1.0"),
          "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"part105.2.ts\"",
          "#EXT-X-PRELOAD-HINT:TYPE=MAP,URI=\"init.mp4\",BYTERANGE-START=0,BYTERANGE-LENGTH=720",
          "#EXT-X-RENDITION-REPORT:URI=\"../audio/live.m3u8\",LAST-MSN=105,LAST-PART=1"));
    }

    @Test
    void lowLatencyRulesDoNotApplyToRegularPlaylists() {
      // A regular live playlist may use EXT-X-SERVER-CONTROL (e.g. CAN-SKIP-UNTIL) without being LL-HLS.
      assertClean(validate("#EXTM3U", "#EXT-X-VERSION:9", "#EXT-X-TARGETDURATION:4",
          control("CAN-SKIP-UNTIL=24.0,HOLD-BACK=12.0"), "#EXTINF:4.0,", "a.ts", "#EXTINF:4.0,", "b.ts",
          "#EXTINF:4.0,", "c.ts"));
    }

    @Test
    void masterPlaylistsAreNotCheckedForLowLatency() {
      List<Finding> f = validate("#EXTM3U", "#EXT-X-VERSION:7", control("HOLD-BACK=1.0"), partInf("9.0"),
          "#EXT-X-STREAM-INF:BANDWIDTH=1280000,CODECS=\"avc1.64001f,mp4a.40.2\",RESOLUTION=1280x720", "v.m3u8");
      assertCodes(f, "MIXED_PLAYLIST");
    }
  }

  // ------------------------------------------------------------------ EXT-X-PART-INF

  @Nested
  class PartInf {

    @Test
    void partsWithoutPartInf() {
      List<Finding> f = validate(ll(CONTROL, OMITTED, parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0")));
      assertCodes(f, "LL_PART_INF_MISSING");
      Finding m = assertLl(f, "LL_PART_INF_MISSING", Severity.ERROR, 14, "EXT-X-PART-INF");
      assertContains(m, "no EXT-X-PART-INF");
    }

    @Test
    void duplicatePartInf() {
      List<Finding> f = validateLl(partInf("1.0"), parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0"));
      assertCodes(f, "LL_PART_INF_DUPLICATE");
      assertLl(f, "LL_PART_INF_DUPLICATE", Severity.ERROR, 14, "EXT-X-PART-INF");
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-PART-INF:PART-TARGET=abc", "#EXT-X-PART-INF:PART-TARGET=",
        "#EXT-X-PART-INF:", "#EXT-X-PART-INF"})
    void missingOrMalformedPartTarget(String partInfLine) {
      List<Finding> f = validate(ll(CONTROL, partInfLine));
      assertCodes(f, "LL_PART_TARGET_INVALID");
      assertLl(f, "LL_PART_TARGET_INVALID", Severity.ERROR, 5, "EXT-X-PART-INF");
    }

    /** Two mistakes: the quotes, and no number in them. */
    @Test
    void emptyTextAsPartTarget() {
      List<Finding> f = validate(ll(CONTROL, "#EXT-X-PART-INF:PART-TARGET=\"\""));
      assertCodes(f, "ATTRIBUTE_QUOTED", "LL_PART_TARGET_INVALID");
      assertLl(f, "LL_PART_TARGET_INVALID", Severity.ERROR, 5, "EXT-X-PART-INF");
    }

    @Test
    void aQuotedPartTargetIsOneMistake() {
      assertCodes(validate(ll(CONTROL, "#EXT-X-PART-INF:PART-TARGET=\"1.0\"")), "ATTRIBUTE_QUOTED");
    }

    @ParameterizedTest(name = "PART-TARGET={0} with target 4s -> flagged={1}")
    @CsvSource({"4.0, true", "4, true", "4.5, true", "3.999, false", "0.5, false"})
    void partTargetMustBeShorterThanTargetDuration(String partTarget, boolean flagged) {
      List<Finding> f = validate(ll(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=14.0"), partInf(partTarget)));
      if (flagged) {
        assertCodes(f, "LL_PART_TARGET_TOO_LARGE");
        Finding w = assertLl(f, "LL_PART_TARGET_TOO_LARGE", Severity.WARNING, 5, "EXT-X-PART-INF");
        assertContains(w, "EXT-X-TARGETDURATION (4s)");
      } else {
        assertClean(f);
      }
    }
  }

  // ------------------------------------------------------------------ EXT-X-PART attributes

  @Nested
  class PartAttributes {

    @Test
    void partWithoutUri() {
      List<Finding> f = validateLl(part("DURATION=1.0,URI=\"a.0.ts\",INDEPENDENT=YES"), part("DURATION=1.0"),
          part("DURATION=1.0,URI=\"a.2.ts\""), part("DURATION=1.0,URI=\"a.3.ts\""), "#EXTINF:4.0,", "a.ts");
      assertCodes(f, "LL_PART_MISSING_URI");
      assertLl(f, "LL_PART_MISSING_URI", Severity.ERROR, 15, "EXT-X-PART");
    }

    @ParameterizedTest
    @ValueSource(strings = {"URI=\"p.ts\"", "DURATION=abc,URI=\"p.ts\"", "DURATION=-1.0,URI=\"p.ts\"",
        "DURATION=.5,URI=\"p.ts\"", "DURATION=1.0s,URI=\"p.ts\"", "DURATION=,URI=\"p.ts\""})
    void missingOrMalformedDuration(String attributes) {
      // A trailing part (no parent yet), so no parent-sum check gets involved.
      List<Finding> f = validateLl(part(attributes));
      assertCodes(f, "LL_PART_INVALID_DURATION");
      assertLl(f, "LL_PART_INVALID_DURATION", Severity.ERROR, 14, "EXT-X-PART");
    }

    @ParameterizedTest(name = "{0}={1}")
    @CsvSource({"INDEPENDENT, NO", "GAP, NO", "INDEPENDENT, yes", "GAP, TRUE"})
    void independentAndGapMayOnlyBeYes(String flag, String value) {
      List<Finding> f = validateLl(part("DURATION=1.0,URI=\"p.ts\"," + flag + "=" + value));
      assertCodes(f, "LL_PART_INVALID_ATTRIBUTE");
      Finding a = assertLl(f, "LL_PART_INVALID_ATTRIBUTE", Severity.ERROR, 14, "EXT-X-PART");
      assertContains(a, flag + " may only be YES, got '" + value + "'");
    }

    @Test
    void independentAndGapYesAreFine() {
      assertClean(validateLl(part("DURATION=1.0,URI=\"p.ts\",INDEPENDENT=YES,GAP=YES")));
    }

    @Test
    void byteRange() {
      List<Finding> bad = validateLl(part("DURATION=1.0,URI=\"p.mp4\",BYTERANGE=\"abc\""));
      assertCodes(bad, "LL_PART_INVALID_BYTERANGE");
      assertLl(bad, "LL_PART_INVALID_BYTERANGE", Severity.ERROR, 14, "EXT-X-PART");
      assertClean(validateLl(part("DURATION=1.0,URI=\"p.mp4\",BYTERANGE=\"1000@0\""),
          part("DURATION=1.0,URI=\"p.mp4\",BYTERANGE=\"1000\"")));
    }

    @Test
    void partsLongerThanPartTargetAreAggregated() {
      List<Finding> f = validateLl(part("DURATION=1.2,URI=\"a.ts\""), part("DURATION=1.0,URI=\"b.ts\""),
          part("DURATION=1.5,URI=\"c.ts\""));
      assertCodes(f, "LL_PART_EXCEEDS_TARGET");
      Finding e = assertLl(f, "LL_PART_EXCEEDS_TARGET", Severity.ERROR, 14, "EXT-X-PART");
      assertContains(e, "2 partial segment(s)");
      assertContains(e, "PART-TARGET 1s");
      assertContains(e, "first at line 14");
      assertContains(e, "longest 1.5s");
    }

    @ParameterizedTest(name = "DURATION={0} with PART-TARGET=1.0 -> flagged={1}")
    @CsvSource({"1.0, false", "1.0005, false", "1.001, false", "1.0011, true", "1.002, true"})
    void exceedsTargetHasAMillisecondEpsilon(String duration, boolean flagged) {
      List<Finding> f = validateLl(part("DURATION=" + duration + ",URI=\"a.ts\""));
      if (flagged) {
        assertCodes(f, "LL_PART_EXCEEDS_TARGET");
      } else {
        assertClean(f);
      }
    }

    @Test
    void partDurationsAreNotCheckedAgainstAMissingPartTarget() {
      List<Finding> f = validate(ll(CONTROL, OMITTED, part("DURATION=9.0,URI=\"a.ts\"")));
      assertCodes(f, "LL_PART_INF_MISSING");
    }
  }

  // ------------------------------------------------------------------ parts vs. their parent segment

  @Nested
  class PartsAndParents {

    /** Oldest parent seg103 (lines 14-19, complete), second parent seg104 (parts 20-23, URI 25). */
    private List<Finding> secondParentWithExtinf(String extinf) {
      return validateLl(parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0"),
          parent("seg104", extinf, "1.0", "1.0", "1.0", "1.0"));
    }

    @ParameterizedTest(name = "parts sum 4.0, EXTINF {0} -> flagged={1}")
    @CsvSource({"4.0, false", "3.95, false", "4.05, false", "4.15, true", "4.4, true", "3.85, true", "3.5, true"})
    void partsMustAddUpToTheirParentWithinATenthOfASecond(String extinf, boolean flagged) {
      List<Finding> f = secondParentWithExtinf(extinf);
      if (flagged) {
        assertCodes(f, "LL_PARTS_DURATION_MISMATCH");
        Finding m = assertLl(f, "LL_PARTS_DURATION_MISMATCH", Severity.WARNING, 25, "EXT-X-PART");
        assertContains(m, "seg104.ts");
        assertContains(m, String.format("add up to %.3fs, but its EXTINF is %.3fs", 4.0, Double.parseDouble(extinf)));
      } else {
        assertClean(f);
      }
    }

    @Test
    void oldestParentMayBeTrimmedSoAShortSumIsFine() {
      // Only the two newest parts of seg103 are still listed.
      assertClean(validateLl(parent("seg103", "4.0", "1.0", "1.0"), parent("seg104", "4.0", "1.0", "1.0", "1.0",
          "1.0")));
    }

    @Test
    void oldestParentWithATooLongSumIsStillReported() {
      List<Finding> f = validateLl(parent("seg103", "3.5", "1.0", "1.0", "1.0", "1.0"),
          parent("seg104", "4.0", "1.0", "1.0", "1.0", "1.0"));
      assertCodes(f, "LL_PARTS_DURATION_MISMATCH");
      Finding m = assertLl(f, "LL_PARTS_DURATION_MISMATCH", Severity.WARNING, 19, "EXT-X-PART");
      assertContains(m, "seg103.ts");
    }

    @Test
    void onlyTheOldestParentGetsTheTrimmingAllowance() {
      // seg104 is not the oldest parent with parts, so its short sum counts.
      List<Finding> f = validateLl(parent("seg103", "4.0", "1.0", "1.0"), parent("seg104", "4.0", "1.0", "1.0"));
      assertCodes(f, "LL_PARTS_DURATION_MISMATCH");
      assertLl(f, "LL_PARTS_DURATION_MISMATCH", Severity.WARNING, 21, "EXT-X-PART");
    }

    /** Parts stay for three target durations, so those of the last segment can't be gone. */
    @Test
    void theLastSegmentIsNeverTrimmed() {
      for (String[] listed : List.of(new String[] {"1.0"}, new String[] {"1.0", "1.0", "1.0"})) {
        List<Finding> f = validateLl(parent("seg103", "4.0", listed));
        assertCodes(f, "LL_PARTS_DURATION_MISMATCH");
        assertContains(assertLl(f, "LL_PARTS_DURATION_MISMATCH", Severity.WARNING, 15 + listed.length, "EXT-X-PART"),
            String.format("seg103.ts add up to %.3fs, but its EXTINF is 4.000s", (double) listed.length));
      }
      assertCodes(validateLl(parent("seg103", "4.0", "1.0", "1.0"), parts("seg104", "1.0", "1.0")), "LL_PARTS_DURATION_MISMATCH");
      assertClean(validateLl(parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0")));
    }

    /** All of these are streams as servers make them. */
    @Test
    void segmentsThatMayLackParts() {
      List<String> plain = List.of("#EXTINF:4.0,", "seg104.ts");
      assertClean(validateLl(parent("seg103", "4.0", "1.0"), plain));
      assertClean(validateLl(parent("seg103", "4.0", "1.0"), plain, parts("seg105", "1.0")));
      assertClean(validateLl(plain, parts("seg105", "1.0")));
      assertClean(validateLl(parent("seg103", "4.0", "1.0"), parent("seg104", "4.0", "1.0", "1.0", "1.0", "1.0"), "#EXT-X-ENDLIST"));
      assertClean(validateLl(parent("seg103", "2.5", "1.0", "1.0", "0.5")));
    }

    @Test
    void sumIsSkippedWhenAPartOrTheParentHasNoDuration() {
      List<Finding> badPart = validateLl(parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0"),
          part("DURATION=x,URI=\"seg104.0.ts\""), "#EXTINF:4.0,", "seg104.ts");
      assertCodes(badPart, "LL_PART_INVALID_DURATION");
      List<Finding> badExtinf = validateLl(parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0"),
          parent("seg104", "abc", "1.0"));
      assertNone(badExtinf, "LL_PARTS_DURATION_MISMATCH");
      assertEquals(1, withCode(badExtinf, "EXTINF_INVALID").size(), describe(badExtinf));
    }

    @Test
    void partsOfTheSegmentStillBeingProducedAreNotSummedOrLengthChecked() {
      // Short, uneven trailing parts: no parent yet, so neither the sum nor the 85% rule applies.
      assertClean(validateLl(parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0"),
          parts("part104", "0.5", "0.2", "1.0")));
    }

    @Test
    void shortPartsOtherThanTheLastAreAggregated() {
      // seg103: 0.5 is not last -> short. seg104: 0.6 is not last -> short; its last part may be short.
      List<Finding> f = validateLl(parent("seg103", "3.5", "1.0", "0.5", "1.0", "1.0"),
          parent("seg104", "2.9", "1.0", "0.6", "1.0", "0.3"));
      assertCodes(f, "LL_PART_TOO_SHORT");
      Finding s = assertLl(f, "LL_PART_TOO_SHORT", Severity.WARNING, 15, "EXT-X-PART");
      assertContains(s, "2 partial segment(s)");
      assertContains(s, "85% of PART-TARGET 1s");
      assertContains(s, "first at line 15");
    }

    @Test
    void theLastPartOfAParentMayBeShort() {
      assertClean(validateLl(parent("seg103", "3.4", "1.0", "1.0", "1.0", "0.4"),
          parent("seg104", "0.1", "0.1")));
    }

    @ParameterizedTest(name = "non-last part {0} with PART-TARGET=1.0 -> flagged={1}")
    @CsvSource({"0.85, false", "0.8495, false", "0.849, false", "0.848, true", "0.5, true"})
    void tooShortBoundaryIs85PercentWithEpsilon(String duration, boolean flagged) {
      // The first part is INDEPENDENT and may be short, so the second one is tested.
      double extinf = Double.parseDouble(duration) + 2.0;
      List<Finding> f = validateLl(parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0"),
          parent("seg104", String.valueOf(extinf), "1.0", duration, "1.0"));
      if (flagged) {
        assertCodes(f, "LL_PART_TOO_SHORT");
        assertEquals(21, single(f, "LL_PART_TOO_SHORT").line());
      } else {
        assertClean(f);
      }
    }

    @Test
    void exactly85PercentIsNotFlaggedDespiteFloatingPointNoise() {
      // 0.85 * 1.12 evaluates to 0.9520000000000001 in double arithmetic; the epsilon keeps 0.952 legal.
      List<Finding> f = validate(ll(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=4.0"), partInf("1.12"),
          parent("seg103", "3.192", "1.12", "0.952", "1.12")));
      assertClean(f);
    }

    /** Parts such as {@code 0.5:GAP}, from line 14 on; with {@code complete} they are followed by their segment. */
    private List<Finding> partList(String list, boolean complete) {
      List<String> l = new ArrayList<>();
      double sum = 0;
      for (String item : list.split(" ")) {
        String[] of = item.split(":");
        sum += Double.parseDouble(of[0]);
        l.add(part("DURATION=" + of[0] + ",URI=\"seg103." + l.size() + ".ts\"" + (of.length > 1 ? "," + of[1] + "=YES" : "")));
      }
      return complete ? validateLl(l, "#EXTINF:" + sum + ",", "seg103.ts") : validateLl(l);
    }

    @ParameterizedTest(name = "{0} -> line {1}")
    @CsvSource({"1.0 0.5:INDEPENDENT 1.0, 0", "1.0 0.5:GAP 1.0, 0", "1.0 0.5 1.0:GAP 1.0, 0", "0.5:INDEPENDENT 0.5:GAP 0.5, 0",
        "0.5 1.0 1.0, 14", "1.0 0.5 1.0:INDEPENDENT, 15", "1.0:GAP 0.5 1.0, 15", "0.5 1.0 1.0:GAP, 14",
        "0.5:INDEPENDENT 0.5 1.0, 15"})
    void shortPartsThatTheDraftAllows(String list, int line) {
      List<Finding> f = partList(list, true);
      if (line == 0) {
        assertClean(f);
      } else {
        assertCodes(f, "LL_PART_TOO_SHORT");
        assertContains(assertLl(f, "LL_PART_TOO_SHORT", Severity.WARNING, line, "EXT-X-PART"), "1 partial segment(s)");
      }
    }

    @ParameterizedTest(name = "{0}, complete={1} -> {2} from line {3}")
    @CsvSource({"1.0 0 1.0, true, 1, 15", "1.0 1.0 0.000, true, 1, 16", "0:INDEPENDENT 1.0, true, 1, 14", "1.0 0 1.0:GAP, true, 1, 15",
        "1.0 0 0, true, 2, 15", "1.0 0 1.0, false, 1, 15", "1.0 0, false, 1, 15",
        "1.0 0:GAP 1.0, true, 0, 0", "1.0 0:GAP, false, 0, 0", "1.0 0.001, true, 0, 0", "1.0 0.001 1.0, false, 0, 0"})
    void partsWithoutDurationAreReportedOnce(String list, boolean complete, int count, int line) {
      List<Finding> f = partList(list, complete);
      if (count == 0) {
        assertClean(f);
      } else {
        assertCodes(f, "LL_PART_TOO_SHORT");
        assertContains(assertLl(f, "LL_PART_TOO_SHORT", Severity.WARNING, line, "EXT-X-PART"),
            count + " partial segment(s) have a DURATION of 0");
      }
    }

    @Test
    void anEmptyPartAndAShortPartAreTwoFindings() {
      List<Finding> f = partList("1.0 0 0.5 1.0", true);
      assertCodes(f, "LL_PART_TOO_SHORT", "LL_PART_TOO_SHORT");
      assertEquals(Set.of(15, 16), f.stream().map(Finding::line).collect(Collectors.toSet()), describe(f));
    }
  }

  // ------------------------------------------------------------------ order of the parts of a segment

  @Nested
  class PartOrder {

    /** Parts such as {@code a.ts} or {@code a.ts@100}, a range of 100 bytes from there. */
    private static List<String> named(String list) {
      List<String> l = new ArrayList<>();
      for (String item : list.trim().split(" +")) {
        String[] of = item.split("@");
        l.add(part("DURATION=1.0,URI=\"" + of[0] + "\"" + (of.length == 1 ? ""
            : ",BYTERANGE=\"100" + (of[1].equals("next") ? "" : "@" + of[1]) + "\"")));
      }
      return l;
    }

    /** The same parts, followed by the segment that they make up. */
    private static List<Finding> complete(String list) {
      List<String> parts = named(list);
      return validateLl(parts, "#EXTINF:" + parts.size() + ".0,", "seg103.ts");
    }

    @ParameterizedTest(name = "{0} -> line {1}")
    @CsvSource({"p1.ts p0.ts, 15", "p0.ts p2.ts p1.ts, 16", "p2.ts p1.ts p0.ts, 15", "p10.ts p9.ts, 15", "p010.ts p009.ts, 15",
        "s7/p1.ts?v=3 s7/p0.ts?v=3, 15", "p999999999999999999.ts p999999999999999998.ts, 15",
        "a.ts@100 a.ts@0, 15", "a.ts@0 a.ts@500 a.ts@200, 16"})
    void outOfOrder(String list, int line) {
      for (List<Finding> f : List.of(validateLl(named(list)), complete(list))) {
        assertCodes(f, "LL_PARTS_OUT_OF_ORDER");
        assertLl(f, "LL_PARTS_OUT_OF_ORDER", Severity.WARNING, line, "EXT-X-PART");
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"p0.ts p1.ts p2.ts", "p9.ts p10.ts p11.ts", "p1.ts",
        "c.ts b.ts a.ts", "9f3c.ts 1b7e.ts 04ad.ts", "7d1f0c52-3b9e.ts 2a8e41b7-90cd.ts",
        "s2p1.ts s1p0.ts", "p3.ts p1.ts", "p4.ts p2.ts p1.ts", "p1.ts q0.ts",
        "p1000000000000000001.ts p1000000000000000000.ts", "p99999999999999999999.ts p99999999999999999998.ts",
        "a.ts@0 a.ts@100 a.ts@200", "a.ts@100 a.ts@next", "a.ts@200 a.ts@next a.ts@0", "a.ts@100 b.ts@0"})
    void inOrderOrUnknown(String list) {
      assertClean(validateLl(named(list)));
      assertClean(complete(list));
    }

    @Test
    void aPartWithoutUri() {
      List<Finding> f = validateLl(named("p2.ts p1.ts"), part("DURATION=1.0"));
      assertCodes(f, "LL_PART_MISSING_URI");
    }

    @Test
    void aNumberThatIsThereTwice() {
      assertCodes(validateLl(named("p2.ts p1.ts p1.ts")), "TAG_DUPLICATE");
    }

    @Test
    void numbersAndRangesMayStartAgainWithTheNextSegment() {
      assertClean(validateLl(named("p2.ts p3.ts p4.ts p5.ts"), "#EXTINF:4.0,", "seg103.ts", named("p0.ts p1.ts")));
      assertClean(validateLl(named("a.ts@200 a.ts@300 a.ts@400 a.ts@500"), "#EXTINF:4.0,", "seg103.ts",
          named("a.ts@0 a.ts@100")));
    }

    @Test
    void onceForEachSegment() {
      List<Finding> f = validateLl(named("p3.ts p2.ts p1.ts p0.ts"), "#EXTINF:4.0,", "seg103.ts", named("q1.ts q0.ts"));
      assertCodes(f, "LL_PARTS_OUT_OF_ORDER", "LL_PARTS_OUT_OF_ORDER");
      assertEquals(Set.of(15, 21), f.stream().map(Finding::line).collect(Collectors.toSet()), describe(f));
    }
  }

  // ------------------------------------------------------------------ EXT-X-SERVER-CONTROL

  @Nested
  class ServerControl {

    @Test
    void duplicateServerControl() {
      List<Finding> f = validateLl(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0"));
      assertCodes(f, "LL_SERVER_CONTROL_DUPLICATE");
      assertLl(f, "LL_SERVER_CONTROL_DUPLICATE", Severity.ERROR, 14, "EXT-X-SERVER-CONTROL");
    }

    @Test
    void onlyTheFirstServerControlIsEvaluated() {
      List<Finding> f = validate(ll(control("PART-HOLD-BACK=3.0"), PART_INF, CONTROL));
      assertCodes(f, "LL_SERVER_CONTROL_DUPLICATE", "LL_BLOCKING_RELOAD_MISSING");
      assertLl(f, "LL_BLOCKING_RELOAD_MISSING", Severity.WARNING, 4, "EXT-X-SERVER-CONTROL");
    }

    @Test
    void missingServerControlPointsAtPartInf() {
      List<Finding> f = validate(ll(OMITTED, PART_INF, parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0")));
      assertCodes(f, "LL_SERVER_CONTROL_MISSING", "LL_PART_HOLD_BACK_MISSING");
      Finding m = assertLl(f, "LL_SERVER_CONTROL_MISSING", Severity.WARNING, 5, "EXT-X-SERVER-CONTROL");
      assertContains(m, "CAN-BLOCK-RELOAD=YES");
      assertLl(f, "LL_PART_HOLD_BACK_MISSING", Severity.ERROR, 5, "EXT-X-SERVER-CONTROL");
    }

    @Test
    void missingServerControlWithoutPartInfHasNoLine() {
      List<Finding> f = validate(ll(OMITTED, OMITTED, parts("part103", "1.0")));
      assertCodes(f, "LL_PART_INF_MISSING", "LL_SERVER_CONTROL_MISSING");
      assertLl(f, "LL_SERVER_CONTROL_MISSING", Severity.WARNING, null, "EXT-X-SERVER-CONTROL");
    }

    @Test
    void partInfAloneMakesAPlaylistLowLatency() {
      assertCodes(validate(ll(OMITTED, PART_INF)), "LL_SERVER_CONTROL_MISSING", "LL_PART_HOLD_BACK_MISSING");
    }

    @Test
    void blockingReloadMissing() {
      List<Finding> f = validate(ll(control("PART-HOLD-BACK=3.0"), PART_INF));
      assertCodes(f, "LL_BLOCKING_RELOAD_MISSING");
      assertLl(f, "LL_BLOCKING_RELOAD_MISSING", Severity.WARNING, 4, "EXT-X-SERVER-CONTROL");
    }

    @Test
    void partHoldBackMissing() {
      List<Finding> f = validate(ll(control("CAN-BLOCK-RELOAD=YES"), PART_INF));
      assertCodes(f, "LL_PART_HOLD_BACK_MISSING");
      assertLl(f, "LL_PART_HOLD_BACK_MISSING", Severity.ERROR, 4, "EXT-X-SERVER-CONTROL");
    }

    @Test
    void partHoldBackIsOnlyRequiredWithPartInf() {
      List<Finding> f = validate(ll(control("CAN-BLOCK-RELOAD=YES"), OMITTED, parts("part103", "1.0")));
      assertCodes(f, "LL_PART_INF_MISSING");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
        "CAN-BLOCK-RELOAD=NO,PART-HOLD-BACK=3.0 | CAN-BLOCK-RELOAD may only be YES, got 'NO'",
        "CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,CAN-SKIP-UNTIL=24.0,CAN-SKIP-DATERANGES=NO "
            + "| CAN-SKIP-DATERANGES may only be YES, got 'NO'",
        "CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,HOLD-BACK=abc | HOLD-BACK must be a non-negative decimal",
        "CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=abc | PART-HOLD-BACK must be a non-negative decimal",
        "CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,CAN-SKIP-UNTIL=soon | CAN-SKIP-UNTIL must be a non-negative decimal",
        "CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,CAN-SKIP-UNTIL=NaN | CAN-SKIP-UNTIL must be a non-negative decimal"})
    void invalidServerControlValues(String attributes, String message) {
      List<Finding> f = validate(ll(control(attributes), PART_INF));
      Finding i = assertLl(f, "LL_SERVER_CONTROL_INVALID", Severity.ERROR, 4, "EXT-X-SERVER-CONTROL");
      assertContains(i, message);
      if (attributes.startsWith("CAN-BLOCK-RELOAD=NO")) {
        assertCodes(f, "LL_SERVER_CONTROL_INVALID", "LL_BLOCKING_RELOAD_MISSING");
      } else {
        assertCodes(f, "LL_SERVER_CONTROL_INVALID");
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-SERVER-CONTROL", "#EXT-X-SERVER-CONTROL:"})
    void withoutAnyAttribute(String tag) {
      List<Finding> f = validate(ll(tag, OMITTED));
      assertCodes(f, "LL_SERVER_CONTROL_INVALID");
      assertContains(assertLl(f, "LL_SERVER_CONTROL_INVALID", Severity.WARNING, 4, "EXT-X-SERVER-CONTROL"), "has no attribute");
      assertCodes(validate(ll(tag, PART_INF)), "LL_BLOCKING_RELOAD_MISSING", "LL_PART_HOLD_BACK_MISSING");
    }

    /** They are as useful without parts. */
    @ParameterizedTest
    @ValueSource(strings = {"CAN-BLOCK-RELOAD=YES", "CAN-SKIP-UNTIL=24.0", "HOLD-BACK=12", "X-COM-EXAMPLE=1"})
    void oneAttributeIsEnoughWithoutLowLatency(String attributes) {
      assertClean(validate(ll(control(attributes), OMITTED)));
    }

    @Test
    void negativeHoldBackIsInvalid() {
      List<Finding> f = validate(ll(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=-1.0"), PART_INF));
      assertContains(assertLl(f, "LL_SERVER_CONTROL_INVALID", Severity.ERROR, 4, "EXT-X-SERVER-CONTROL"),
          "PART-HOLD-BACK must be a non-negative decimal");
    }

    @Test
    void canSkipDateRangesWithoutCanSkipUntil() {
      List<Finding> f = validate(ll(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,CAN-SKIP-DATERANGES=YES"),
          PART_INF));
      assertCodes(f, "LL_CAN_SKIP_DATERANGES_WITHOUT_SKIP");
      assertLl(f, "LL_CAN_SKIP_DATERANGES_WITHOUT_SKIP", Severity.WARNING, 4, "EXT-X-SERVER-CONTROL");
      assertClean(validate(ll(control(
          "CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,CAN-SKIP-UNTIL=24.0,CAN-SKIP-DATERANGES=YES"), PART_INF)));
    }
  }

  // ------------------------------------------------------------------ hold-back / skip boundaries

  @Nested
  class Boundaries {

    @ParameterizedTest(name = "HOLD-BACK={0} with target 4s -> flagged={1}")
    @CsvSource({"12, false", "12.0, false", "11.9995, false", "11.99, true", "8.0, true", "0, true"})
    void holdBackAtLeastThreeTargetDurations(String holdBack, boolean flagged) {
      List<Finding> f = validate(ll(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,HOLD-BACK=" + holdBack),
          PART_INF));
      if (flagged) {
        assertCodes(f, "LL_HOLD_BACK_TOO_SMALL");
        Finding h = assertLl(f, "LL_HOLD_BACK_TOO_SMALL", Severity.ERROR, 4, "EXT-X-SERVER-CONTROL");
        assertContains(h, "at least 3 x the target duration (12s)");
      } else {
        assertClean(f);
      }
    }

    @Test
    void holdBackIsCheckedInRegularPlaylistsToo() {
      List<Finding> f = validate("#EXTM3U", "#EXT-X-VERSION:9", "#EXT-X-TARGETDURATION:4",
          control("HOLD-BACK=6.0"), "#EXTINF:4.0,", "a.ts", "#EXTINF:4.0,", "b.ts", "#EXTINF:4.0,", "c.ts");
      assertCodes(f, "LL_HOLD_BACK_TOO_SMALL");
    }

    @ParameterizedTest(name = "PART-HOLD-BACK={0} with PART-TARGET=1.0 -> {1}")
    @CsvSource({"3.0, none", "3, none", "2.9995, none", "2.99, LL_PART_HOLD_BACK_LOW", "2.0, LL_PART_HOLD_BACK_LOW",
        "1.9995, LL_PART_HOLD_BACK_LOW", "1.99, LL_PART_HOLD_BACK_TOO_SMALL", "1.0, LL_PART_HOLD_BACK_TOO_SMALL",
        "0, LL_PART_HOLD_BACK_TOO_SMALL"})
    void partHoldBackAtLeastTwoAndPreferablyThreePartTargets(String partHoldBack, String expected) {
      List<Finding> f = validate(ll(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=" + partHoldBack), PART_INF));
      switch (expected) {
        case "none" -> assertClean(f);
        case "LL_PART_HOLD_BACK_LOW" -> {
          assertCodes(f, expected);
          Finding w = assertLl(f, expected, Severity.WARNING, 4, "EXT-X-SERVER-CONTROL");
          assertContains(w, "at least 3 x PART-TARGET (3s)");
        }
        default -> {
          assertCodes(f, expected);
          Finding e = assertLl(f, expected, Severity.ERROR, 4, "EXT-X-SERVER-CONTROL");
          assertContains(e, "at least 2 x PART-TARGET (2s)");
        }
      }
    }

    @Test
    void partHoldBackEpsilonAbsorbsFloatingPointNoise() {
      // 3 * 0.1 evaluates to 0.30000000000000004; PART-HOLD-BACK=0.3 is exactly three part targets.
      assertClean(validate(ll(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=0.3"), partInf("0.1"))));
      // 2 * 0.1 is exactly 0.2: low (warning), not too small (error).
      assertCodes(validate(ll(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=0.2"), partInf("0.1"))),
          "LL_PART_HOLD_BACK_LOW");
    }

    @ParameterizedTest(name = "CAN-SKIP-UNTIL={0} with target 4s -> flagged={1}")
    @CsvSource({"24, false", "24.0, false", "23.9995, false", "23.99, true", "12.0, true"})
    void canSkipUntilAtLeastSixTargetDurations(String skipUntil, boolean flagged) {
      List<Finding> f = validate(ll(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,CAN-SKIP-UNTIL=" + skipUntil),
          PART_INF));
      if (flagged) {
        assertCodes(f, "LL_CAN_SKIP_UNTIL_TOO_SMALL");
        Finding c = assertLl(f, "LL_CAN_SKIP_UNTIL_TOO_SMALL", Severity.ERROR, 4, "EXT-X-SERVER-CONTROL");
        assertContains(c, "at least 6 x the target duration (24s)");
      } else {
        assertClean(f);
      }
    }
  }

  // ------------------------------------------------------------------ EXT-X-SKIP

  @Nested
  class Skip {

    private static final String SKIP_CONTROL = CONTROL;

    @Test
    void validDeltaUpdate() {
      assertClean(validate(delta(SKIP_CONTROL, "#EXT-X-SKIP:SKIPPED-SEGMENTS=10", segments(60, 6))));
    }

    @Test
    void duplicateSkip() {
      List<Finding> f = validate(delta(SKIP_CONTROL, "#EXT-X-SKIP:SKIPPED-SEGMENTS=10",
          "#EXT-X-SKIP:SKIPPED-SEGMENTS=2", segments(62, 6)));
      assertCodes(f, "LL_SKIP_DUPLICATE");
      assertLl(f, "LL_SKIP_DUPLICATE", Severity.ERROR, 8, "EXT-X-SKIP");
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-SKIP:SKIPPED-SEGMENTS=x", "#EXT-X-SKIP:SKIPPED-SEGMENTS=-1",
        "#EXT-X-SKIP:SKIPPED-SEGMENTS=1.5", "#EXT-X-SKIP:SKIPPED-SEGMENTS=", "#EXT-X-SKIP:", "#EXT-X-SKIP"})
    void missingOrMalformedSkippedSegments(String skipLine) {
      // Three segments, so the live-window check (which applies again when nothing was skipped) passes.
      List<Finding> f = validate(delta(SKIP_CONTROL, skipLine, "#EXTINF:4.0,", "a.ts", "#EXTINF:4.0,", "b.ts",
          "#EXTINF:4.0,", "c.ts"));
      assertCodes(f, "LL_SKIP_INVALID");
      assertLl(f, "LL_SKIP_INVALID", Severity.ERROR, 7, "EXT-X-SKIP");
    }

    @Test
    void skipAfterTheFirstSegmentIsMisplaced() {
      List<Finding> f = validateLl("#EXT-X-SKIP:SKIPPED-SEGMENTS=2", segments(105, 3));
      assertCodes(f, "LL_SKIP_MISPLACED");
      assertLl(f, "LL_SKIP_MISPLACED", Severity.WARNING, 14, "EXT-X-SKIP");
    }

    @Test
    void skipWithoutCanSkipUntil() {
      List<Finding> f = validate(delta(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0"),
          "#EXT-X-SKIP:SKIPPED-SEGMENTS=10", "#EXTINF:4.0,", "seg60.ts"));
      assertCodes(f, "LL_SKIP_WITHOUT_CAN_SKIP");
      assertLl(f, "LL_SKIP_WITHOUT_CAN_SKIP", Severity.WARNING, 7, "EXT-X-SKIP");
    }

    @Test
    void skipWithoutAnyServerControl() {
      List<Finding> f = validate(delta(OMITTED, "#EXT-X-SKIP:SKIPPED-SEGMENTS=10", "#EXTINF:4.0,", "seg60.ts"));
      assertCodes(f, "LL_SKIP_WITHOUT_CAN_SKIP", "LL_SERVER_CONTROL_MISSING", "LL_PART_HOLD_BACK_MISSING");
    }

    @Test
    void deltaUpdateDoesNotTriggerTheLiveWindowCheck() {
      // Two 4s segments (8s) is less than 3 x 4s, but the skipped segments are part of the window. They were skipped too early.
      assertCodes(validate(delta(SKIP_CONTROL, "#EXT-X-SKIP:SKIPPED-SEGMENTS=10", segments(60, 2))), "LL_SKIP_WITHIN_BOUNDARY");
      List<Finding> full = validate(delta(SKIP_CONTROL, DATE, segments(50, 2)));
      assertCodes(full, "LIVE_WINDOW_TOO_SHORT");
    }

    @Test
    void zeroSkippedSegmentsStillGetsTheLiveWindowCheck() {
      // Documents current behaviour: the live-window exemption keys off skippedSegments() > 0.
      List<Finding> f = validate(delta(SKIP_CONTROL, "#EXT-X-SKIP:SKIPPED-SEGMENTS=0", "#EXTINF:4.0,", "seg50.ts"));
      assertCodes(f, "LIVE_WINDOW_TOO_SHORT");
    }

    /** Each segment that is listed lasts 4s, and each skipped one counts as 4s; one more target duration is allowed. */
    @ParameterizedTest(name = "{0} skipped, {1} listed, {2} -> flagged={3}")
    @CsvSource({"7, 5, HOLD-BACK=52, false", "7, 5, HOLD-BACK=52.1, true", "7, 5, PART-HOLD-BACK=52, false",
        "7, 5, PART-HOLD-BACK=52.1, true", "1, 5, HOLD-BACK=28.1, true", "0, 3, HOLD-BACK=16, false", "0, 3, HOLD-BACK=16.1, true"})
    void holdBackLongerThanADeltaUpdateCanBe(int skipped, int listed, String holdBack, boolean flagged) {
      String control = "CAN-BLOCK-RELOAD=YES,CAN-SKIP-UNTIL=24.0," + holdBack
          + (holdBack.startsWith("PART") ? "" : ",PART-HOLD-BACK=3.0");
      List<Finding> f = validate(delta(control(control), "#EXT-X-SKIP:SKIPPED-SEGMENTS=" + skipped, segments(50 + skipped, listed)));
      if (flagged) {
        assertCodes(f, "LL_HOLD_BACK_TOO_LONG");
        assertContains(assertLl(f, "LL_HOLD_BACK_TOO_LONG", Severity.WARNING, 4, "EXT-X-SERVER-CONTROL"),
            (skipped == 0 ? "lasts only " : "can't last longer than ") + (skipped + listed) * 4 + "s");
      } else {
        assertClean(f);
      }
    }

    /** With less than three target durations in total, the length of the playlist is the mistake, not HOLD-BACK. */
    @Test
    void holdBackIsNotComparedWithAWindowThatIsTooShort() {
      List<Finding> f = validate(delta(control("CAN-BLOCK-RELOAD=YES,CAN-SKIP-UNTIL=24.0,HOLD-BACK=60,PART-HOLD-BACK=3.0"),
          "#EXT-X-SKIP:SKIPPED-SEGMENTS=1", segments(51, 1)));
      assertCodes(f, "LL_SKIP_WITHIN_BOUNDARY");
    }
  }

  // ------------------------------------------------------------------ segments that a delta update has to keep

  @Nested
  class SkipBoundary {

    private static final String CODE = "LL_SKIP_WITHIN_BOUNDARY";
    private static final String SKIP = "#EXT-X-SKIP:SKIPPED-SEGMENTS=10";

    private static String canSkipUntil(String value) {
      return control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0" + (value == null ? "" : ",CAN-SKIP-UNTIL=" + value));
    }

    /** The last skipped segment began up to 4.5s before the first listed one: a duration is rounded to the target duration. */
    @ParameterizedTest(name = "{1} segments of 4s, CAN-SKIP-UNTIL={0} -> flagged={2}")
    @CsvSource({"24, 1, true", "24, 3, true", "24, 4, true", "24, 5, false", "24, 6, false", "24.0, 4, true", "24.499, 5, false",
        "24.5, 5, true", "36, 7, true", "36, 8, false"})
    void whatIsListedHasToReachTheBoundary(String boundary, int listed, boolean flagged) {
      List<Finding> f = validate(delta(canSkipUntil(boundary), SKIP, segments(60, listed)));
      if (flagged) {
        assertCodes(f, CODE);
      } else {
        assertClean(f);
      }
    }

    /** One segment without a readable duration may be the one that reaches the boundary. */
    @Test
    void aDurationThatCannotBeReadIsNotTakenForNothing() {
      assertCodes(validate(delta(CONTROL, SKIP, segments(60, 4), "#EXTINF:abc,", "seg64.ts")), "EXTINF_INVALID");
    }

    @Test
    void theFindingSaysWhatIsLeft() {
      Finding f = single(validate(delta(CONTROL, SKIP, segments(60, 4))), CODE);
      assertEquals(Severity.ERROR, f.severity());
      assertEquals(7, f.line());
      assertEquals("RFC 8216bis §6.2.5.1", f.reference());
      assertEquals(SRC, f.source());
      assertContains(f, "leaves out segments from the last 24s: only 16s of segments follow it");
    }

    /** 16s and the last segment: with 3.5s the sum is exactly at the boundary. */
    @ParameterizedTest(name = "16s and a segment of {0}s -> flagged={1}")
    @CsvSource({"3.499, true", "3.5, true", "3.501, false", "4.4, false"})
    void theDurationsCountAndNotTheNumberOfSegments(String last, boolean flagged) {
      List<Finding> f = validate(delta(CONTROL, SKIP, segments(60, 4), "#EXTINF:" + last + ",", "seg64.ts"));
      if (flagged) {
        assertCodes(f, CODE);
      } else {
        assertClean(f);
      }
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "2", "1000000"})
    void theNumberOfSkippedSegmentsDoesNotMatter(String skipped) {
      String skip = "#EXT-X-SKIP:SKIPPED-SEGMENTS=" + skipped;
      assertCodes(validate(delta(CONTROL, skip, segments(60, 4))), CODE);
      assertClean(validate(delta(CONTROL, skip, segments(60, 5))));
    }

    /** The boundary is measured from the end of the last complete segment, so the parts of the next one don't help. */
    @Test
    void partsAfterTheLastSegmentDoNotCount() {
      assertCodes(validate(delta(CONTROL, SKIP, segments(60, 4), parts("seg64", "1.0", "1.0", "1.0", "1.0"))), CODE);
      assertClean(validate(delta(CONTROL, SKIP, segments(60, 5), parts("seg65", "1.0"))));
    }

    /** Delta updates don't need parts. */
    @Test
    void regularPlaylistsToo() {
      String[] playlist = delta(control("CAN-SKIP-UNTIL=24"), SKIP, segments(60, 4));
      playlist[4] = OMITTED;
      assertCodes(validate(playlist), CODE);
    }

    @Test
    void withoutCanSkipUntilThereIsNoBoundary() {
      assertCodes(validate(delta(canSkipUntil(null), SKIP, segments(60, 1))), "LL_SKIP_WITHOUT_CAN_SKIP");
    }

    @ParameterizedTest
    @ValueSource(strings = {"soon", "NaN", "Infinity", "1e2", "-24", ""})
    void anInvalidBoundaryIsOneMistake(String value) {
      assertCodes(validate(delta(canSkipUntil(value), SKIP, segments(60, 1))), "LL_SERVER_CONTROL_INVALID");
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-SKIP:SKIPPED-SEGMENTS=0", "#EXT-X-SKIP:SKIPPED-SEGMENTS=x", "#EXT-X-SKIP"})
    void nothingWasSkipped(String skip) {
      assertNone(validate(delta(CONTROL, skip, segments(50, 3))), CODE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"# (tag omitted)", "#EXT-X-TARGETDURATION:x"})
    void withoutATargetDuration(String line) {
      String[] playlist = delta(CONTROL, SKIP, segments(60, 1));
      playlist[2] = line;
      List<Finding> f = validate(playlist);
      assertFalse(f.isEmpty(), "the target duration is missing");
      assertNone(f, CODE);
    }

    /** Servers ignore the request for a delta update when the stream has ended. */
    @Test
    void anEndedPlaylist() {
      assertNone(validate(delta(CONTROL, SKIP, segments(60, 1), "#EXT-X-ENDLIST")), CODE);
    }
  }

  // ------------------------------------------------------------------ EXT-X-PROGRAM-DATE-TIME in the low-latency profile

  @Nested
  class Dates {

    private static final String CODE = "LL_PROGRAM_DATE_TIME_MISSING";

    /** {@link #ll} without its date. */
    private static String[] undated(String control, String partInf, Object... body) {
      String[] playlist = ll(control, partInf, body);
      assertEquals(DATE, playlist[6]);
      playlist[6] = OMITTED;
      return playlist;
    }

    @Test
    void missingWithPartInf() {
      List<Finding> f = validate(undated(CONTROL, PART_INF, parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0")));
      assertCodes(f, CODE);
      assertContains(assertLl(f, CODE, Severity.WARNING, 5, "Appendix B.1"), "without EXT-X-PROGRAM-DATE-TIME");
    }

    @Test
    void partInfAloneIsEnough() {
      assertCodes(validate(undated(CONTROL, PART_INF)), CODE);
    }

    @Test
    void withPartsOnlyItPointsAtTheFirstPart() {
      List<Finding> f = validate(undated(CONTROL, OMITTED, parts("seg103", "1.0", "1.0")));
      assertCodes(f, "LL_PART_INF_MISSING", CODE);
      assertLl(f, CODE, Severity.WARNING, 14, "Appendix B.1");
    }

    @Test
    void oneDateIsEnoughWhereverItIs() {
      assertClean(validate(undated(CONTROL, PART_INF, DATE, segments(103, 1))));
      assertClean(validate(ll(CONTROL, PART_INF, segments(103, 1))));
    }

    @Test
    void anEventIsLiveToo() {
      assertCodes(validate(undated(CONTROL, PART_INF, "#EXT-X-PLAYLIST-TYPE:EVENT")), CODE);
    }

    /** The date can be among the tags that were skipped. */
    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-SKIP:SKIPPED-SEGMENTS=10", "#EXT-X-SKIP:SKIPPED-SEGMENTS=0", "#EXT-X-SKIP:SKIPPED-SEGMENTS=x"})
    void aDeltaUpdateMayLackIt(String skip) {
      assertNone(validate(delta(CONTROL, skip, segments(60, 6))), CODE);
    }

    @Test
    void anEndedPlaylistMayLackIt() {
      assertClean(validate(undated(CONTROL, PART_INF, parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0"), "#EXT-X-ENDLIST")));
    }

    @Test
    void aRegularLivePlaylistMayLackIt() {
      assertClean(validate(undated(CONTROL, OMITTED)));
      assertClean(validate(undated(OMITTED, OMITTED)));
    }

    @Test
    void withoutSegmentsThereIsNothingToDate() {
      assertNone(validate("#EXTM3U", "#EXT-X-VERSION:9", "#EXT-X-TARGETDURATION:4", CONTROL, PART_INF), CODE);
      assertNone(validate("#EXTM3U", "#EXT-X-VERSION:9", "#EXT-X-TARGETDURATION:4", CONTROL, PART_INF,
          part("DURATION=1.0,URI=\"seg0.0.ts\",INDEPENDENT=YES")), CODE);
    }
  }

  // ------------------------------------------------------------------ EXT-X-PRELOAD-HINT

  @Nested
  class PreloadHints {

    @Test
    void invalidType() {
      List<Finding> f = validateLl("#EXT-X-PRELOAD-HINT:TYPE=FOO,URI=\"p.ts\"");
      assertCodes(f, "LL_PRELOAD_HINT_INVALID_TYPE");
      Finding t = assertLl(f, "LL_PRELOAD_HINT_INVALID_TYPE", Severity.ERROR, 14, "EXT-X-PRELOAD-HINT");
      assertContains(t, "PART, MAP or KEY, got 'FOO'");
    }

    @Test
    void missingType() {
      List<Finding> f = validateLl("#EXT-X-PRELOAD-HINT:URI=\"p.ts\"");
      assertCodes(f, "LL_PRELOAD_HINT_INVALID_TYPE");
      Finding t = assertLl(f, "LL_PRELOAD_HINT_INVALID_TYPE", Severity.ERROR, 14, "EXT-X-PRELOAD-HINT");
      assertTrue(t.message().endsWith("PART, MAP or KEY."), t.message());
    }

    @Test
    void typeIsCaseSensitive() {
      assertCodes(validateLl("#EXT-X-PRELOAD-HINT:TYPE=part,URI=\"p.ts\""), "LL_PRELOAD_HINT_INVALID_TYPE");
    }

    @Test
    void duplicateTypeIsAWarningOnTheSecondHint() {
      List<Finding> f = validateLl("#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"a.ts\"",
          "#EXT-X-PRELOAD-HINT:TYPE=MAP,URI=\"init.mp4\"", "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"b.ts\"");
      assertCodes(f, "LL_PRELOAD_HINT_DUPLICATE");
      Finding d = assertLl(f, "LL_PRELOAD_HINT_DUPLICATE", Severity.WARNING, 16, "EXT-X-PRELOAD-HINT");
      assertContains(d, "TYPE=PART");
    }

    @Test
    void invalidTypesAreNotCountedAsDuplicates() {
      List<Finding> f = validateLl("#EXT-X-PRELOAD-HINT:TYPE=FOO,URI=\"a.ts\"",
          "#EXT-X-PRELOAD-HINT:TYPE=FOO,URI=\"b.ts\"");
      assertCodes(f, "LL_PRELOAD_HINT_INVALID_TYPE", "LL_PRELOAD_HINT_INVALID_TYPE");
    }

    @Test
    void missingUri() {
      List<Finding> f = validateLl("#EXT-X-PRELOAD-HINT:TYPE=PART");
      assertCodes(f, "LL_PRELOAD_HINT_MISSING_URI");
      assertLl(f, "LL_PRELOAD_HINT_MISSING_URI", Severity.ERROR, 14, "EXT-X-PRELOAD-HINT");
    }

    private static List<Finding> hinted(String lastPart, String hint) {
      return validateLl(part("DURATION=1.0,INDEPENDENT=YES,URI=\"p.mp4\",BYTERANGE=\"100@0\""), part("DURATION=1.0," + lastPart),
          "#EXT-X-PRELOAD-HINT:TYPE=PART," + hint);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {"URI=\"p.mp4\",BYTERANGE-START=299 | 299", "URI=\"p.mp4\",BYTERANGE-START=0 | 0",
        "URI=\"p.mp4\",BYTERANGE-START=100,BYTERANGE-LENGTH=200 | 100", "URI=\"p.mp4\" | 0", "URI=\"p.mp4\",BYTERANGE-LENGTH=50 | 0"})
    void theNextPartStartsWhereTheLastOneEnds(String hint, long start) {
      List<Finding> f = hinted("URI=\"p.mp4\",BYTERANGE=\"200@100\"", hint);
      assertCodes(f, "LL_PRELOAD_HINT_INVALID_BYTERANGE");
      assertContains(assertLl(f, "LL_PRELOAD_HINT_INVALID_BYTERANGE", Severity.WARNING, 16, "EXT-X-PRELOAD-HINT"),
          "starts at byte " + start + ", but the last part of the same file ends at 300.");
    }

    @Test
    void hintedRangesThatAreRightOrCantBeCompared() {
      String last = "URI=\"p.mp4\",BYTERANGE=\"200@100\"";
      assertClean(hinted(last, "URI=\"p.mp4\",BYTERANGE-START=300"));
      assertClean(hinted(last, "URI=\"next.mp4\""));
      assertClean(hinted(last, "URI=\"next.mp4\",BYTERANGE-START=20"));
      assertClean(hinted("URI=\"p.mp4\",BYTERANGE=\"200\"", "URI=\"p.mp4\",BYTERANGE-START=300"));
      assertClean(hinted("URI=\"q.mp4\"", "URI=\"q.mp4\",BYTERANGE-START=7"));
      assertClean(validateLl("#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"p.mp4\",BYTERANGE-START=300"));
      assertClean(validateLl(part("DURATION=1.0,INDEPENDENT=YES,URI=\"p.mp4\",BYTERANGE=\"200@100\""), "#EXT-X-PRELOAD-HINT:TYPE=MAP,URI=\"p.mp4\""));
      assertClean(validateLl(part("DURATION=1.0,INDEPENDENT=YES,URI=\"all.ts\",BYTERANGE=\"200@100\""), "#EXTINF:1.0,", "#EXT-X-BYTERANGE:200@100", "all.ts",
          "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"all.ts\",BYTERANGE-START=300"));
    }

    /** No file is that long, and the sum of both doesn't fit into a number. */
    @Test
    void aRangeBeyondAllNumbers() {
      List<Finding> f = hinted("URI=\"p.mp4\",BYTERANGE=\"9223372036854775807@9223372036854775807\"", "URI=\"p.mp4\",BYTERANGE-START=5");
      assertTrue(f.stream().noneMatch(x -> x.message().contains("ends at -")), describe(f));
    }

    @Test
    void byteRangeStartAndLengthMustBeDecimalIntegers() {
      List<Finding> f = validateLl("#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"p.mp4\",BYTERANGE-START=abc,"
          + "BYTERANGE-LENGTH=-5");
      List<Finding> invalid = withCode(f, "LL_PRELOAD_HINT_INVALID_BYTERANGE");
      assertEquals(2, invalid.size(), describe(f));
      assertCodes(f, "LL_PRELOAD_HINT_INVALID_BYTERANGE", "LL_PRELOAD_HINT_INVALID_BYTERANGE");
      assertTrue(invalid.stream().allMatch(i -> i.severity() == Severity.ERROR && i.line() == 14
          && i.reference().equals("RFC 8216bis, EXT-X-PRELOAD-HINT")), describe(f));
      assertEquals(Set.of("BYTERANGE-START", "BYTERANGE-LENGTH"), invalid.stream()
          .map(i -> i.message().contains("BYTERANGE-START") ? "BYTERANGE-START" : "BYTERANGE-LENGTH")
          .collect(Collectors.toSet()));
      assertClean(validateLl("#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"p.mp4\",BYTERANGE-START=0,BYTERANGE-LENGTH=100"));
    }
  }

  // ------------------------------------------------------------------ EXT-X-RENDITION-REPORT

  @Nested
  class RenditionReports {

    @Test
    void missingUri() {
      List<Finding> f = validateLl("#EXT-X-RENDITION-REPORT:LAST-MSN=105,LAST-PART=1");
      assertCodes(f, "LL_RENDITION_REPORT_MISSING_URI");
      assertLl(f, "LL_RENDITION_REPORT_MISSING_URI", Severity.ERROR, 14, "EXT-X-RENDITION-REPORT");
    }

    @Test
    void lastMsnAndLastPartMustBeDecimalIntegers() {
      List<Finding> f = validateLl("#EXT-X-RENDITION-REPORT:URI=\"../audio/live.m3u8\",LAST-MSN=abc,LAST-PART=-1");
      assertCodes(f, "LL_RENDITION_REPORT_INVALID", "LL_RENDITION_REPORT_INVALID");
      List<Finding> invalid = withCode(f, "LL_RENDITION_REPORT_INVALID");
      assertTrue(invalid.get(0).message().contains("LAST-MSN"), describe(f));
      assertTrue(invalid.get(1).message().contains("LAST-PART"), describe(f));
      assertTrue(invalid.stream().allMatch(i -> i.severity() == Severity.ERROR && i.line() == 14
          && i.reference().equals("RFC 8216bis, EXT-X-RENDITION-REPORT")), describe(f));
    }

    @Test
    void uriOnlyIsFine() {
      assertClean(validateLl("#EXT-X-RENDITION-REPORT:URI=\"../audio/live.m3u8\""));
    }
  }

  // ------------------------------------------------------------------ attribute-list syntax for LL-HLS tags

  @Nested
  class AttributeSyntax {

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "INDEPENDENT | 14 | #EXT-X-PART:DURATION=1.0,URI=\"p.ts\",INDEPENDENT=\"YES\"",
        "GAP | 14 | #EXT-X-PART:DURATION=1.0,URI=\"p.ts\",GAP=\"YES\"",
        "CAN-BLOCK-RELOAD | 4 | #EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=\"YES\",PART-HOLD-BACK=3.0",
        "CAN-SKIP-DATERANGES | 4 | #EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,"
            + "CAN-SKIP-UNTIL=24.0,CAN-SKIP-DATERANGES=\"YES\"",
        "TYPE | 14 | #EXT-X-PRELOAD-HINT:TYPE=\"PART\",URI=\"p.ts\""})
    void enumeratedValuesMustNotBeQuoted(String attribute, int line, String tagLine) {
      String[] playlist = tagLine.startsWith("#EXT-X-SERVER-CONTROL") ? ll(tagLine, PART_INF) : ll(CONTROL, PART_INF,
          tagLine);
      List<Finding> f = validate(playlist);
      assertCodes(f, "ATTRIBUTE_QUOTED");
      Finding q = single(f, "ATTRIBUTE_QUOTED");
      assertEquals(Severity.ERROR, q.severity());
      assertEquals(line, q.line());
      assertEquals("RFC 8216 §4.2", q.reference());
      assertContains(q, attribute + " is an enumerated-string and must not be quoted");
    }

    @ParameterizedTest
    @ValueSource(strings = {"#EXT-X-PART:DURATION=1.0,URI=p.ts", "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=p.ts",
        "#EXT-X-RENDITION-REPORT:URI=../audio/live.m3u8,LAST-MSN=105"})
    void urisMustBeQuoted(String tagLine) {
      List<Finding> f = validateLl(tagLine);
      assertCodes(f, "ATTRIBUTE_NOT_QUOTED");
      Finding n = single(f, "ATTRIBUTE_NOT_QUOTED");
      assertEquals(14, n.line());
      assertContains(n, "URI must be a quoted-string");
    }

    @Test
    void partByteRangeMustBeQuoted() {
      List<Finding> f = validateLl("#EXT-X-PART:DURATION=1.0,URI=\"p.mp4\",BYTERANGE=1000@0");
      assertCodes(f, "ATTRIBUTE_NOT_QUOTED");
      assertContains(single(f, "ATTRIBUTE_NOT_QUOTED"), "BYTERANGE must be a quoted-string");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "EXT-X-PART | 14 | #EXT-X-PART:DURATION=1.0,DURATION=1.0,URI=\"p.ts\"",
        "EXT-X-PRELOAD-HINT | 14 | #EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"p.ts\",URI=\"q.ts\"",
        "EXT-X-RENDITION-REPORT | 14 | #EXT-X-RENDITION-REPORT:URI=\"r.m3u8\",lower=1",
        "EXT-X-SKIP | 14 | #EXT-X-SKIP:SKIPPED-SEGMENTS=2,junk",
        "EXT-X-SERVER-CONTROL | 4 | #EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,PART-HOLD-BACK=3.0",
        "EXT-X-PART-INF | 5 | #EXT-X-PART-INF:PART-TARGET=1.0,PART-TARGET=1.0"})
    void malformedAttributeListsOnLowLatencyTags(String tag, int line, String tagLine) {
      String[] playlist = switch (tag) {
        case "EXT-X-SERVER-CONTROL" -> ll(tagLine, PART_INF);
        case "EXT-X-PART-INF" -> ll(CONTROL, tagLine);
        default -> ll(CONTROL, PART_INF, tagLine);
      };
      List<Finding> f = validate(playlist);
      Finding m = single(f, "ATTRIBUTE_LIST_MALFORMED");
      assertEquals(Severity.ERROR, m.severity());
      assertEquals(line, m.line());
      assertTrue(m.message().startsWith(tag + ": "), m.message());
    }

    @Test
    void invalidUrisInLowLatencyTagsAreReported() {
      List<Finding> f = validateLl("#EXT-X-PART:DURATION=1.0,URI=\"p 1.ts\"",
          "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"h 1.ts\"", "#EXT-X-RENDITION-REPORT:URI=\"r 1.m3u8\"");
      assertCodes(f, "INVALID_URI", "INVALID_URI", "INVALID_URI");
      assertEquals(List.of(14, 15, 16), withCode(f, "INVALID_URI").stream().map(Finding::line).toList());
    }
  }

  // ------------------------------------------------------------------ app bugs (failing, disabled)

  @Nested
  class AppBugs {

    /**
     * {@code Playlist.partTarget()} is documented as "null when absent or malformed", and
     * LL_PART_TARGET_INVALID says PART-TARGET must be "a decimal number of seconds" (RFC 8216 §4.2
     * decimal-floating-point: digits and '.'), but it is parsed with Double.parseDouble. "NaN" disables
     * every part-target check without a finding, "-1.0" turns every part into LL_PART_EXCEEDS_TARGET
     * instead of reporting the bad attribute, and "1e0" / "Infinity" are accepted.
     */
    @ParameterizedTest
    @ValueSource(strings = {"NaN", "-1.0", "Infinity", "1e0", "1.0f"})
    void malformedPartTargetIsReported(String partTarget) {
      List<Finding> f = validate(ll(CONTROL, partInf(partTarget), parts("part103", "1.0")));
      assertLl(f, "LL_PART_TARGET_INVALID", Severity.ERROR, 5, "EXT-X-PART-INF");
    }

    /**
     * LL_SERVER_CONTROL_INVALID says HOLD-BACK / PART-HOLD-BACK / CAN-SKIP-UNTIL "must be a
     * non-negative decimal number of seconds", but values Double.parseDouble accepts (exponents,
     * "Infinity", a trailing 'f'/'d') pass silently; RFC 8216bis defines them as decimal-floating-point.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1e2", "Infinity", "12.0f"})
    void nonDecimalServerControlNumbersAreReported(String holdBack) {
      List<Finding> f = validate(ll(control("CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=3.0,HOLD-BACK=" + holdBack),
          PART_INF));
      assertLl(f, "LL_SERVER_CONTROL_INVALID", Severity.ERROR, 4, "EXT-X-SERVER-CONTROL");
    }

    /**
     * APP BUG (low severity): LL_PARTS_DURATION_MISMATCH uses {@code Math.abs(diff) > 0.1}, i.e. a
     * difference of exactly 0.1s is tolerated, but without the EPSILON the neighbouring checks use:
     * parts summing to 4.0 against EXTINF:3.9 give diff 0.10000000000000009 and are flagged, while
     * EXTINF:4.1 (diff -0.0999999999999996) is not. The tolerance is asymmetric at its boundary.
     */
    @ParameterizedTest
    @ValueSource(strings = {"3.9", "4.1"})
    void mismatchOfExactlyATenthIsToleratedOnBothSides(String extinf) {
      assertClean(validateLl(parent("seg103", "4.0", "1.0", "1.0", "1.0", "1.0"),
          parent("seg104", extinf, "1.0", "1.0", "1.0", "1.0")));
    }
  }

  /** Hints for the next key are new in the draft of June 2026. */
  @Nested
  class KeyHints {

    private static final String KEY = "#EXT-X-PRELOAD-HINT:TYPE=KEY,URI=\"k2\",METHOD=";

    private static void assertKey(String code, Severity severity, String part, String... hints) {
      List<Finding> f = validateLl((Object[]) hints);
      assertCodes(f, code);
      assertEquals(severity, f.get(0).severity());
      assertEquals(14, f.get(0).line());
      assertEquals("RFC 8216bis, June 2026 preview, EXT-X-PRELOAD-HINT", f.get(0).reference());
      assertContains(f.get(0), part);
    }

    @Test
    void goodHints() {
      for (String method : List.of("AES-128", "SAMPLE-AES", "SAMPLE-AES-CTR")) {
        assertClean(validateLl(KEY + method + ",DATE-OF-FIRST-USE=\"2026-06-08T10:00:00.000Z\""));
      }
      assertClean(validateLl("#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"p.ts\",DATE-OF-FIRST-USE=\"2026-06-08T10:00:00Z\"", KEY + "AES-128"));
    }

    @Test
    void eachDrmSystemHasItsKey() {
      String playReady = KEY + "SAMPLE-AES,KEYFORMAT=\"com.microsoft.playready\",KEYFORMATVERSIONS=\"1\"";
      assertClean(validateLl(KEY + "SAMPLE-AES", playReady, KEY + "SAMPLE-AES,KEYFORMAT=\"com.apple.streamingkeydelivery\",KEYFORMATVERSIONS=\"1\""));
      List<Finding> f = validateLl(playReady, playReady);
      assertCodes(f, "LL_PRELOAD_HINT_DUPLICATE");
      assertContains(f.get(0), "TYPE=KEY and the same KEYFORMAT");
      assertCodes(validateLl(KEY + "AES-128", KEY + "AES-128,KEYFORMAT=\"identity\""), "LL_PRELOAD_HINT_DUPLICATE");
    }

    @Test
    void methodsThatCantBe() {
      assertKey("LL_PRELOAD_HINT_INVALID_KEY", Severity.ERROR, "TYPE=KEY needs the METHOD", "#EXT-X-PRELOAD-HINT:TYPE=KEY,URI=\"k2\"");
      assertKey("LL_PRELOAD_HINT_INVALID_KEY", Severity.ERROR, "METHOD is 'NONE'", KEY + "NONE");
      assertKey("LL_PRELOAD_HINT_INVALID_KEY", Severity.ERROR, "METHOD is 'AES-256'", KEY + "AES-256");
    }

    @Test
    void attributesOfAKeyInAnotherHint() {
      assertKey("LL_PRELOAD_HINT_INVALID_KEY", Severity.ERROR, "METHOD is only allowed with TYPE=KEY", "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"p.ts\",METHOD=AES-128");
      assertKey("LL_PRELOAD_HINT_INVALID_KEY", Severity.ERROR, "METHOD, KEYFORMAT are only allowed", "#EXT-X-PRELOAD-HINT:TYPE=MAP,URI=\"i.mp4\",METHOD=AES-128,"
          + "KEYFORMAT=\"identity\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-06-08", "2026-06-08T10:00:00", "soon", ""})
    void datesThatCantBeRead(String date) {
      assertKey("LL_PRELOAD_HINT_INVALID_DATE", Severity.WARNING, "'" + date + "' is not an ISO 8601", KEY + "AES-128,DATE-OF-FIRST-USE=\"" + date + "\"");
    }

    @Test
    void anAddressIsNeeded() {
      assertCodes(validateLl("#EXT-X-PRELOAD-HINT:TYPE=KEY,METHOD=AES-128"), "LL_PRELOAD_HINT_MISSING_URI");
    }
  }
}
