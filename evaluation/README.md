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

## Results of December 24, 2026 (version 1.4.0)

| | |
|---|---|
| Streams in the list | 41 |
| Analyzed | 36 |
| Could not be fetched | 5 |
| Playlists checked | 257 |
| Result OK / WARN / FAIL | 9 / 25 / 2 |
| Errors, warnings, info | 7, 79, 73 |
| Median time per stream | 2.9 s |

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

`node evaluation/review.mjs --provider ollama --model llama2` plants three mistakes in each of 24 playlists and compares the model's own answer with what the checks found, before and after the analyzer holds it to them ([`results/review-llama2.json`](results/review-llama2.json)):

| 24 playlists with mistakes | The model alone | What the report shows |
|---|---|---|
| Right status | 22 of 24 | 24 of 24 |
| Kinds of errors it is about | 49 of 50 | 49 of 50, and the report names the missing one |
| Codes that no check reported | 2 | 0 |
| Points with the right severity | 73 of 75 | 75 of 75 |

Six more playlists have no mistakes. Version 0.18.0 sent them to the model, too, which answered FAIL for five and WARN for one, with nine errors that don't exist ([`results/review-llama2-valid-0.18.0.json`](results/review-llama2-valid-0.18.0.json)). Since 1.0, a stream without findings isn't sent.

- Llama 2 is a small model from 2023, run once on a laptop. Newer and larger models are likely to do better, but that isn't measured here. The script works with the other providers, too, and their requests cost money.
- The status and the severities are right by design: they come from the checks. What the numbers show is how often a model would have been wrong about them.
- Nobody rated whether the explanations are good.

## What the test streams don't show

- **Test streams aren't production streams.** Some of them are broken on purpose, to see how a player copes. The shares above say nothing about how common these problems are elsewhere.
- **Nobody has labelled these streams.** There is no list of the problems they really have, so this run can't give a rate of false or missed findings.
- **The sample is small and gets smaller.** Addresses disappear: 5 of 41 no longer answered.
- **Time depends on the network.** It was measured on one laptop.
