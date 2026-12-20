#!/usr/bin/env bash
# Runs the analyzer for the GitHub Action (action.yml). Inputs arrive as environment variables so
# workflow values are never interpolated into shell code.
#
#   INPUT_URL        playlist URL or path (required)
#   INPUT_FAIL_ON    error | warning | info
#   INPUT_SEGMENTS   segments to probe per media playlist
#   INPUT_PROFILE    none | apple
#   INPUT_ARGS       extra command-line arguments (word-split on purpose)
#   INPUT_REDACT     "false" to keep tokens in URLs readable in the reports
#   HLS_HEADERS      optional request headers, one per line; the analyzer reads them itself
#   INPUT_SUMMARY    "true" to append the Markdown report to the job summary
#   OPENAI_API_KEY, ANTHROPIC_API_KEY, GEMINI_API_KEY
#                    optional; without any of them the AI review is skipped
#   HLS_AI_PROVIDER  optional provider name ("ollama" needs no key)
#   ANALYZER_JAR     path to hls-analyzer.jar
set -uo pipefail

if [ -z "${INPUT_URL:-}" ]; then
  echo "::error::The 'url' input is required."
  exit 2
fi

# A directory per run: a job may use the action for several streams.
tmp=$(mktemp -d "${RUNNER_TEMP:-/tmp}/hls-analyzer.XXXXXX") || exit 2
report_json="$tmp/hls-report.json"
report_md="$tmp/hls-report.md"
report_sarif="$tmp/hls-report.sarif"

# Split INPUT_ARGS into words, over all its lines, without glob expansion.
read -r -d '' -a extra <<< "${INPUT_ARGS:-}"

ai_flag=()
if [ -z "${OPENAI_API_KEY:-}${ANTHROPIC_API_KEY:-}${GEMINI_API_KEY:-}${HLS_AI_PROVIDER:-}" ]; then
  ai_flag=(--no-ai)
  for arg in ${extra[@]+"${extra[@]}"}; do
    case "$arg" in
      --ai-provider | --ai-provider=*) ai_flag=() ;; # chosen in the extra arguments, e.g. ollama
    esac
  done
fi

redact_flag=(--redact)
if [ "${INPUT_REDACT:-true}" = "false" ]; then
  redact_flag=()
fi

# The last of two equal options wins, so the extra arguments can change the defaults before them but not
# where the reports go. ${arr[@]+"${arr[@]}"} keeps empty arrays from tripping `set -u` on older bash.
java -jar "${ANALYZER_JAR:?}" ${ai_flag[@]+"${ai_flag[@]}"} ${redact_flag[@]+"${redact_flag[@]}"} -q \
  --segments "${INPUT_SEGMENTS:-1}" \
  --profile "${INPUT_PROFILE:-none}" \
  --fail-on "${INPUT_FAIL_ON:-error}" \
  ${extra[@]+"${extra[@]}"} \
  -f markdown -o "$report_md" --json "$report_json" --sarif "$report_sarif" "$INPUT_URL"
code=$?

status="ERROR"
if [ -f "$report_json" ]; then
  status=$(grep -m1 -o '"status" *: *"[A-Z]*"' "$report_json" | sed 's/.*"\([A-Z]*\)"$/\1/')
fi

if [ "${INPUT_SUMMARY:-true}" = "true" ] && [ -f "$report_md" ] && [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  cat "$report_md" >> "$GITHUB_STEP_SUMMARY"
fi

if [ -n "${GITHUB_OUTPUT:-}" ]; then
  {
    echo "status=$status"
    echo "report=$report_json"
    echo "markdown=$report_md"
    if [ -f "$report_sarif" ]; then
      echo "sarif=$report_sarif"
    fi
  } >> "$GITHUB_OUTPUT"
fi

echo "hls-analyzer: $status (exit code $code)"
exit "$code"
