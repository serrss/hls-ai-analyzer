#!/usr/bin/env bash
# Runs the analyzer for the GitHub Action (action.yml). Inputs arrive as environment variables so
# workflow values are never interpolated into shell code.
#
#   INPUT_URL        playlist URL or path
#   INPUT_STREAMS    instead of INPUT_URL: a file with a list of streams, or the list itself
#   INPUT_FAIL_ON    error | warning | info
#   INPUT_SEGMENTS   segments to probe per media playlist
#   INPUT_PROFILE    none | apple
#   INPUT_ARGS       extra command-line arguments; quotes keep the spaces in one of them
#   INPUT_REDACT     "false" to keep tokens in URLs readable in the reports
#   HLS_HEADERS      optional request headers, one per line; the analyzer reads them itself
#   INPUT_SUMMARY    "true" to append the Markdown report to the job summary
#   OPENAI_API_KEY, ANTHROPIC_API_KEY, GEMINI_API_KEY
#                    optional; without any of them the AI review is skipped
#   HLS_AI_PROVIDER  optional provider name ("ollama" needs no key)
#   ANALYZER_JAR     path to hls-analyzer.jar
set -uo pipefail

if [ -z "${INPUT_URL:-}${INPUT_STREAMS:-}" ]; then
  echo "::error::Either the 'url' or the 'streams' input is required."
  exit 2
fi
if [ -n "${INPUT_URL:-}" ] && [ -n "${INPUT_STREAMS:-}" ]; then
  echo "::error::Use 'url' for one stream or 'streams' for a list, not both."
  exit 2
fi

# A directory per run: a job may use the action for several streams.
tmp=$(mktemp -d "${RUNNER_TEMP:-/tmp}/hls-analyzer.XXXXXX") || exit 2
report_json="$tmp/hls-report.json"
report_md="$tmp/hls-report.md"
report_sarif="$tmp/hls-report.sarif"

# Split INPUT_ARGS into words, over all its lines, without glob expansion. A part in quotes may have spaces.
extra=()
rest="${INPUT_ARGS:-}"
piece='^("[^"]*"|'"'[^']*'"'|[^[:space:]"'"'"']+|[[:space:]]+)'
unset word
while [[ $rest =~ $piece ]]; do
  part="${BASH_REMATCH[1]}"
  rest="${rest:${#part}}"
  case "$part" in
    [[:space:]]*) if [ -n "${word+x}" ]; then extra+=("$word"); fi; unset word ;;
    [\"\']*) word="${word-}${part:1:${#part}-2}" ;;
    *) word="${word-}$part" ;;
  esac
done
if [ -n "${word+x}" ]; then extra+=("$word"); fi
if [ -n "$rest" ]; then # a quote without its other half is one like any other character
  read -r -d '' -a extra <<< "${INPUT_ARGS:-}"
fi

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

# A list in the workflow itself goes through stdin, so that its paths start at the workspace like those of a URL.
target=("${INPUT_URL:-}")
list=""
if [ -n "${INPUT_STREAMS:-}" ]; then
  target=(--streams "$INPUT_STREAMS")
  if [ ! -f "$INPUT_STREAMS" ]; then
    target=(--streams -)
    list="$INPUT_STREAMS"
  fi
fi

# The last of two equal options wins, so the extra arguments can change the defaults before them but not
# where the reports go. ${arr[@]+"${arr[@]}"} keeps empty arrays from tripping `set -u` on older bash.
java -jar "${ANALYZER_JAR:?}" ${ai_flag[@]+"${ai_flag[@]}"} ${redact_flag[@]+"${redact_flag[@]}"} -q \
  --segments "${INPUT_SEGMENTS:-1}" \
  --profile "${INPUT_PROFILE:-none}" \
  --fail-on "${INPUT_FAIL_ON:-error}" \
  ${extra[@]+"${extra[@]}"} \
  -f markdown -o "$report_md" --json "$report_json" --sarif "$report_sarif" "${target[@]}" <<< "$list"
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
