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
  "version": "1.5.0",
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
