# Reports and exit codes

The report goes to the terminal as text. Other formats are for scripts, for people and for the tools of a CI system. One run can write several of them:

```sh
hls-analyzer --no-ai --json report.json --html report.html --junit report.xml https://example.com/master.m3u8
```

| Option | Format | Made for |
|---|---|---|
| `--json FILE` | Everything the analyzer knows, with a [schema](report.schema.json) | scripts, baselines, dashboards |
| `--html FILE` | One page without scripts that loads nothing | sending to somebody, keeping as an artifact |
| `--sarif FILE` | SARIF 2.1.0 | GitHub code scanning and other viewers |
| `--junit FILE` | JUnit XML; findings at or above `--fail-on` are failed tests | GitLab, Jenkins, Azure DevOps |
| `-f markdown -o FILE` | Markdown | job summaries, tickets, pull requests |

`-f FORMAT` chooses what goes to the terminal, or to the file named with `-o`. The other options write a file in addition.

## Exit codes

| Code | Meaning |
|---|---|
| `0` | No findings at or above `--fail-on`. |
| `1` | Findings at or above `--fail-on`. |
| `2` | Invalid usage or configuration. |
| `3` | The playlist, or one of `--streams`, could not be fetched. Findings in the others have priority: then it is `1`. |
| `4` | Unexpected error. |

`--fail-on` is `error` unless you say otherwise. With `--fail-on warning`, warnings give the exit code 1, too.

## The JSON report

```json
{
  "schemaVersion": 1,
  "version": "1.6.0",
  "url": "https://example.com/master.m3u8",
  "status": "FAIL",
  "counts": { "errors": 1, "warnings": 0, "info": 0 },
  "playlists": [ { "role": "variant", "uri": "…", "targetDuration": 6, "segments": [ … ] } ],
  "findings": [
    {
      "severity": "ERROR",
      "code": "EXTINF_EXCEEDS_TARGET",
      "message": "1 segment(s) are longer than EXT-X-TARGETDURATION 6 once rounded …",
      "source": "https://example.com/1080p.m3u8",
      "line": 12,
      "reference": "RFC 8216 §4.3.3.1"
    }
  ],
  "notes": []
}
```

### What is in it

| Field | What it has |
|---|---|
| `status`, `counts` | `OK`, `WARN` or `FAIL`, and how many errors, warnings and infos there are. |
| `findings` | What was found, the most severe first. |
| `playlists` | Each playlist with its segments: what `EXTINF` says, and what the file really has. |
| `accessibility` | The captions, subtitles and audio descriptions that the stream offers. |
| `watch` | With [`--watch`](live.md): reloads, new segments, and what happened when. |
| `simulation` | With [`--simulate`](playback.md): start, stops and qualities on each connection. |
| `comparison` | With [`--compare`](compare-and-correct.md): what is different. |
| `packagers` | The [program that made the stream](packagers.md), where it is named, and what to change in it for which findings. |
| `players` | With [`--players`](players.md): for each player whether it plays the stream, and what to know. |
| `loudness` | With [`--loudness`](loudness.md): the loudness of the program and of each ad. |
| `subtitles` | With [`--subtitles`](subtitles.md): the language, the number of texts and the reading speed of each track. |
| `quality` | With [`--quality`](segments.md#compare-the-qualities): how good each quality looks. |
| `fixes` | With [`--fix`](compare-and-correct.md#correct-what-is-obvious): each change, before and after. |
| `ai` | The [AI review](ai-review.md), when there is one. |
| `notes` | Remarks about the run, such as what wasn't checked and why. |
| `url`, `playlistType`, `startedAt`, `durationMs` | What was checked, when, and how long that took. |
| `schemaVersion`, `tool`, `version` | Which kind of report this is, and what wrote it. |

With [`--streams`](many-streams.md), the report is an overview of all of them. `totals` counts the streams, `checks` says in which of them each check found something, and every entry of `streams` has the whole `report` of one stream.

Fields can be missing when there is nothing to say, and later versions can add new ones. None is removed or renamed [before 2.0](COMPATIBILITY.md).

### With jq

The errors, one per line:

```sh
jq -r '.findings[] | select(.severity == "ERROR") | "\(.code)  \(.source):\(.line // "-")  \(.message)"' report.json
```

How often each code was found:

```sh
jq -r '.findings | group_by(.code)[] | "\(length)  \(.[0].code)"' report.json | sort -rn
```

What the segments really are, compared with what the playlist says:

```sh
jq -r '.playlists[] | select(.segments) | .uri as $p | .segments[] | "\($p)  EXTINF \(.extinf)  media \(.probe.mediaDuration)  \(.bitrateKbps) kbps"' report.json
```

## The HTML report

`--html` writes one file with everything in it: findings, playlists, segments, and with `--content` the pictures. It has no scripts, and a policy that forbids them, so it is safe to open even if the stream is hostile. [This one](https://hls-ai-analyzer.com/example/report) is an example.

## Hide addresses and tokens

Signed addresses give access to a stream, and reports are easy to forward. `--redact` replaces tokens, signatures and passwords in all formats with `REDACTED`. They are recognized by their names and formats, so a token that is just a part of the path stays.

## Leave findings out

`--ignore CODE` leaves a check out of the report and the exit code. It can be repeated, takes several codes with commas, and `SEC_*` stands for all that begin with `SEC_`. The report says what was ignored.

To keep old findings from failing a build and still see new ones, use a [baseline](ci.md#only-new-findings) instead.
