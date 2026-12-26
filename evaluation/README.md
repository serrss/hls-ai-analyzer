# Evaluation

What the analyzer finds in public test streams, and how to measure it again.

## How it's measured

- **Streams**: [`streams.txt`](streams.txt), 41 public addresses: the list [hls.js](https://github.com/video-dev/hls.js) uses for its own tests, plus Apple's example streams.
- **Command**: `java -jar hls-analyzer.jar --no-ai -q --redact --segments 3 --sample spread <stream>`, one stream at a time. Every playlist of a stream is checked, and three segments spread over each media playlist are downloaded and probed. The AI review is off.
- **Time**: wall-clock time of the whole command, including the start of the JVM and all downloads.

```sh
mvn -q -DskipTests package
node evaluation/run.mjs        # writes evaluation/results/<date>.json
```

The results name checks, not streams. `--details FILE` keeps the full reports for yourself.

## Results of December 26, 2026 (version 1.6.0)

| | |
|---|---|
| Streams in the list | 41 |
| Analyzed | 36 |
| Could not be fetched | 5 |
| Playlists checked | 257 |
| Result OK / WARN / FAIL | 9 / 25 / 2 |
| Errors, warnings, info | 7, 80, 73 |
| Median time per stream | 2.8 s |

| Check | Severity | Streams | Findings |
|---|---|---|---|
| `DEPRECATED_TAG` | INFO | 10 | 26 |
| `BANDWIDTH_EXCEEDED` | WARNING | 7 | 35 |
| `TS_PAT_NOT_FIRST` | WARNING | 7 | 7 |
| `TAB_CHARACTER` | INFO | 5 | 5 |
| `ATTRIBUTE_UNKNOWN` | INFO | 4 | 14 |
| `SEC_KEY_CACHEABLE` | INFO | 4 | 4 |
| `SEC_KEY_PUBLIC` | WARNING | 3 | 3 |
| `WEBVTT_NO_TIMESTAMP_MAP` | WARNING | 3 | 3 |
| `AV_START_OFFSET` | WARNING | 2 | 7 |
| `CODECS_MISSING` | WARNING | 2 | 8 |
| `SEC_PARTLY_ENCRYPTED` | INFO | 2 | 12 |
| `SEGMENT_DURATION_MISMATCH` | WARNING | 2 | 2 |
| `SEGMENT_ENCRYPTED` | INFO | 2 | 2 |
| `CAPTIONS_NOT_DECLARED` | WARNING | 1 | 1 |
| `CLOSED_CAPTIONS_NONE_INCONSISTENT` | ERROR | 1 | 1 |
| `FRAME_RATE_MISSING` | WARNING | 1 | 1 |
| `KEY_INVALID_METHOD` | ERROR | 1 | 6 |
| `LL_PART_HOLD_BACK_LOW` | WARNING | 1 | 6 |
| `PROBE_FAILED` | WARNING | 1 | 1 |
| `PROGRAM_DATE_TIME_DRIFT` | WARNING | 1 | 1 |
| `PROGRAM_DATE_TIME_INVALID` | WARNING | 1 | 3 |
| `RESOLUTION_MISMATCH` | WARNING | 1 | 1 |
| `SEC_KEY_IV_REUSED` | INFO | 1 | 1 |
| `SEC_TOKEN_LONG_LIVED` | INFO | 1 | 7 |
| `SEGMENT_TAG_DUPLICATE` | WARNING | 1 | 1 |
| `UNKNOWN_TAG` | INFO | 1 | 1 |
| `VARIANT_TARGET_DURATIONS_DIFFER` | INFO | 1 | 1 |

## Broken playlists

`node evaluation/mutate.mjs` damages valid playlists in 20 ways and counts what the analyzer notices: [`results/mutations.json`](results/mutations.json). The website [shows them all](https://hls-ai-analyzer.com/tested), with what is missed and why.

## The AI review

`node evaluation/review.mjs --provider ollama --model llama2` plants three mistakes in each of 24 playlists and compares the model's own answer with what the checks found, before and after the analyzer holds it to them. `--table` puts the results into the tables here and in [the documentation](../docs/ai-review.md):

<!-- table: reviews -->
| Model | Asked through | Right status | Errors it names | Codes that no check reported | Points with the right severity | Median time |
|---|---|---|---|---|---|---|
| Claude Haiku 5.5 | Claude Code | 24 of 24 | 50 of 50 | 0 | 79 of 80 | 12 s |
| Claude Opus 5.6 | Claude Code | 24 of 24 | 50 of 50 | 0 | 72 of 72 | 8 s |
| Claude Sonnet 5.6 | Claude Code | 24 of 24 | 50 of 50 | 0 | 57 of 57 | 6 s |
| Llama 2 (7B) | local | 22 of 24 | 49 of 50 | 2 | 73 of 75 | 19 s |
<!-- end -->

The report always shows the right status, no code that wasn't found, and each severity as the checks have it. An error that the model leaves out is named, too.

Six more playlists have no mistakes. Version 0.18.0 sent them to the model, too. Since 1.0, a stream without findings isn't sent.

<!-- table: valid -->
| Model | Said OK | Said WARN | Said FAIL | Errors that don't exist |
|---|---|---|---|---|
| Claude Haiku 5.5 | 6 | 0 | 0 | 0 |
| Claude Opus 5.6 | 6 | 0 | 0 | 0 |
| Claude Sonnet 5.6 | 6 | 0 | 0 | 0 |
| Llama 2 (7B) | 0 | 1 | 5 | 9 |
<!-- end -->

- The Claude models were asked through Claude Code (`--provider claude-code`) with the instructions, the data and the schema that the analyzer sends to the API, at the effort that the API uses by default. The API may answer faster or slower.
- OpenAI and Gemini aren't measured yet, because their requests need a key and cost money. [Issue 49](https://github.com/serrss/hls-ai-analyzer/issues/49) has the commands.
- Llama 2 is a small model from 2023. It ran on a laptop.
- Each model was asked once about each playlist. A second run can differ by a few points.
- The status and the severities are right by design: they come from the checks. What the numbers show is how often a model would have been wrong about them.
- Nobody rated whether the explanations are good.

## What a model finds alone

`node evaluation/alone.mjs --model claude-opus-5-6` gives a model only a playlist, without findings. It takes the [examples of the documentation](../docs/EXAMPLES.md) whose check is an error by RFC 8216 or its draft, 117 of them, and asks about each one twice: with its mistake, and corrected. A mistake counts as found when the model names its line or the one next to it.

<!-- table: alone -->
| Model | Mistakes it found | Correct playlists with an error that it saw | Median time |
|---|---|---|---|
| Claude Haiku 5.5 | 92 of 117 | 5 of 117 | 5.2 s |
| Claude Opus 5.6 | 115 of 117 | 1 of 117 | 3.9 s |
| Claude Sonnet 5.6 | 110 of 117 | 12 of 117 | 3.4 s |
<!-- end -->

- [What a language model sees in a playlist](../docs/articles/what-a-model-sees-in-a-playlist.md) looks at the answers.
- The corrected playlists have nothing that the analyzer finds. An error that a model sees there can still be true: the first run showed two rules that were missing, `LL_SKIP_WITHIN_BOUNDARY` and `LL_PROGRAM_DATE_TIME_MISSING`. The table is from the second run, after both were added and the examples corrected.
- Asked again about 94 playlists that had stayed the same, Haiku found or missed another mistake in 10 of them, Sonnet in 2 and Opus in none.
- The playlists are short, have one mistake each and come from this project's documentation. Longer ones from real streams are likely to be harder.

## What the test streams don't show

- **Test streams aren't production streams.** Some of them are broken on purpose, to see how a player copes. The shares above say nothing about how common these problems are elsewhere.
- **Nobody has labelled these streams.** There is no list of the problems they really have, so this run can't give a rate of false or missed findings.
- **The sample is small and gets smaller.** Addresses disappear: 5 of 41 no longer answered.
- **Time depends on the network.** It was measured on one laptop.
