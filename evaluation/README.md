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

## Results of December 19, 2026 (version 0.3.0)

| | |
|---|---|
| Streams in the list | 41 |
| Analyzed | 36 |
| Could not be fetched | 5 |
| Playlists checked | 257 |
| Result OK / WARN / FAIL | 10 / 23 / 3 |
| Errors, warnings, info | 9, 75, 59 |
| Median time per stream | 2.6 s |

| Check | Severity | Streams | Findings |
|---|---|---|---|
| `DEPRECATED_TAG` | INFO | 10 | 26 |
| `BANDWIDTH_EXCEEDED` | WARNING | 7 | 35 |
| `TS_PAT_NOT_FIRST` | WARNING | 6 | 6 |
| `TAB_CHARACTER` | INFO | 5 | 5 |
| `SEC_KEY_CACHEABLE` | INFO | 4 | 4 |
| `SEC_KEY_PUBLIC` | WARNING | 3 | 3 |
| `WEBVTT_NO_TIMESTAMP_MAP` | WARNING | 3 | 3 |
| `AV_START_OFFSET` | WARNING | 2 | 7 |
| `CODECS_MISSING` | WARNING | 2 | 8 |
| `SEC_PARTLY_ENCRYPTED` | INFO | 2 | 12 |
| `SEGMENT_DURATION_MISMATCH` | WARNING | 2 | 2 |
| `SEGMENT_ENCRYPTED` | INFO | 2 | 2 |
| `CLOSED_CAPTIONS_NONE_INCONSISTENT` | ERROR | 1 | 1 |
| `KEY_INVALID_METHOD` | ERROR | 1 | 6 |
| `LL_PART_HOLD_BACK_LOW` | WARNING | 1 | 6 |
| `PLAYLIST_UNREACHABLE` | ERROR | 1 | 2 |
| `PROGRAM_DATE_TIME_DRIFT` | WARNING | 1 | 1 |
| `PROGRAM_DATE_TIME_INVALID` | WARNING | 1 | 3 |
| `RESOLUTION_MISMATCH` | WARNING | 1 | 1 |
| `SEC_KEY_IV_REUSED` | INFO | 1 | 1 |
| `SEC_TOKEN_LONG_LIVED` | INFO | 1 | 7 |
| `UNKNOWN_TAG` | INFO | 1 | 1 |
| `VARIANT_TARGET_DURATIONS_DIFFER` | INFO | 1 | 1 |

## What this doesn't show

- **Test streams aren't production streams.** Some of them are broken on purpose, to see how a player copes. The shares above say nothing about how common these problems are elsewhere.
- **Nobody has labelled these streams.** There is no list of the problems they really have, so this run can't give a rate of false or missed findings.
- **The sample is small and gets smaller.** Addresses disappear: 5 of 41 no longer answered.
- **Time depends on the network.** It was measured on one laptop.
