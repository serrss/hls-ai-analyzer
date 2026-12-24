# Many streams

`--streams` takes a file with one URL or path per line, and a name behind it if you like. An M3U list of channels works, too.

```sh
hls-analyzer --no-ai --streams channels.txt --html report.html
```

```text
hls-analyzer 1.5.0  4 streams: 1 could not be loaded, 2 have errors, 1 is fine

Streams
  GONE  Music   not loaded: HTTP 404
  FAIL  News    EXTINF_EXCEEDS_TARGET, SEC_VARIANTS_PARTLY_ENCRYPTED, VARIANT_DURATION_MISMATCH and 3 more
  FAIL  Sports  EXTINF_EXCEEDS_TARGET
  OK    Film    no problems found

Findings in all streams
  ERROR    EXTINF_EXCEEDS_TARGET  in 2 streams: News, Sports
           e.g. 1 segment(s) are longer than EXT-X-TARGETDURATION 6 once rounded (first: 8.342s at line 12, longest: 8.342s). …
```

- The worst stream is at the top, and a problem that many streams have is one line, so a wrong setting of the packager stands out.
- The HTML and the Markdown report have the full report of each stream to open. JUnit has a test suite for each one, and SARIF has the findings of all.
- Four streams are checked at a time; `--jobs` changes that. One that can't be loaded doesn't stop the others.
- `--watch`, `--content`, `--quality`, `--simulate`, `--profile`, `--baseline` and `--fix` work for all streams of the list. `--fix DIR` makes a folder for each. `--compare` and the AI review are for one stream at a time.
- `--streams -` reads the list from stdin. Paths in a file are relative to that file.

## Every night

With a baseline, a nightly run only speaks up when something new is wrong:

```sh
hls-analyzer --no-ai -q --streams channels.txt --json last-night.json
hls-analyzer --no-ai -q --streams channels.txt --baseline last-night.json --fail-on warning --html report.html
```

Make the first report once, and again whenever you accept what it says. The second line can run from cron, from a [scheduled job in CI](ci.md), or by hand after a release of the packager.
