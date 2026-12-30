# How it works

The checks are rules in code. They give the same answer for the same input, name the section of the specification they come from, and need no network beyond the stream itself.

## What happens in a run

1. **Load the playlist.** A web address, a file, or the recording of a player. The answer has to be a playlist; anything else is reported and not followed.
2. **Read it.** The parser keeps every line with its number, also the broken ones, so a finding can point to them.
3. **Check it** against RFC 8216 and the draft of its successor, which has Low-Latency HLS, interstitials and content steering.
4. **Follow it.** For a master playlist, every variant, audio, subtitle and I-frame playlist is loaded, four at a time, and checked like the first. Then they are compared with each other.
5. **Look at the media.** Some segments of each playlist are downloaded and decrypted if they use AES-128. Their structure is read directly, their codecs and times with `ffprobe`.
6. **Look at the server**: redirects, certificates, caching of keys and live playlists, and tokens that should have run out.
7. **Do what was asked in addition**: decode pictures, compare qualities, measure ads, read subtitles, compare with the documentation of players, ask the servers as a web page does, simulate slow connections, watch a live stream, compare it with another one.
8. **Report.** The findings are sorted, equal ones are put together, and `--ignore` and `--baseline` are applied. For the rest, the settings of the program that made the stream [are added](packagers.md). If there is a key, a model [explains them](ai-review.md).

## How the code is organized

It is Java 17 with three libraries: picocli for the command line, and Jackson for JSON with its module for dates.

| Package | What it does |
|---|---|
| `playlist` | The parser: attribute lists, segments, variants, renditions, line numbers |
| `validate` | The rules for playlists, the list of checks, `--ignore` |
| `fetch` | Loading from the web and from files, with limits for time and size |
| `probe` | `ffprobe`, and the structure of MP4, MPEG-TS and packed audio |
| `analysis` | A whole run across all playlists, and the model of the report |
| `watch` | Live streams: what changes from load to load, and between playlists |
| `play` | Simulated playback: connections, qualities, and the model of a player |
| `players` | What the makers of eight players write about them, as data, and the comparison with a stream |
| `packager` | Which program made a stream, and which of its settings correct a finding: the tables of [this guide](packagers.md) |
| `drm` | Widevine, PlayReady and FairPlay data |
| `security` | Security checks that only look, and hiding credentials in addresses |
| `ai` | The AI review: one prompt, and a client for each provider |
| `mcp` | The server for AI assistants |
| `report` | Text, JSON, Markdown, HTML, SARIF and JUnit |
| `cli` | The command line |

[`web/`](../web/README.md) compiles the same classes to JavaScript for the website and [your own pages](javascript.md). A test breaks playlists in thousands of ways and compares both results.

## How it is tested

- Each check has tests for the mistake, and for valid playlists that come close to it.
- [Every example](EXAMPLES.md) in the documentation is run in the build, the wrong and the corrected version.
- `evaluation/mutate.mjs` damages valid playlists in 20 ways, 9,000 times, and counts what isn't noticed. The website [shows what is missed](https://hls-ai-analyzer.com/tested), and why.
- `evaluation/run.mjs` checks 41 public test streams. Each new finding there is looked at before a release.
- GitHub runs everything on Linux, Windows and macOS.

[The evaluation](../evaluation/README.md) has the numbers and what they can't say.

## Safety with untrusted streams

The analyzer is meant to be pointed at streams you don't control, so it treats playlists as hostile input:

- `file:` addresses are only followed when the input itself is a local file, so a remote playlist can't make it read local files.
- When the input is a public address, it won't fetch private, loopback or link-local addresses (including the metadata services of clouds), on any redirect.
- A response that isn't an HLS playlist is reported, and nothing from its body is followed or sent to the AI.
- Playlist text is sent to the AI as data, with an instruction not to follow anything written in it, and the model's answer is only ever printed. It can't change findings, the status or the exit code.
- Long or repetitive input takes time in proportion to its size, and at most 500 media playlists of one master playlist are fetched.
- Control characters from playlists, servers or the model are escaped in text, Markdown and HTML output. The HTML report has no scripts and a Content-Security-Policy that blocks them.
- A `config.properties` in the current folder is **not** loaded automatically, and the AI base URL must use `https` (plain `http` only for `localhost`), so a checkout can't redirect your API key.

[SECURITY.md](../SECURITY.md) says how to report a problem, and how to check where a release comes from.

## Add a check

[CONTRIBUTING.md](../CONTRIBUTING.md) has the steps. The short version: a row in [CHECKS.md](CHECKS.md), an example in [EXAMPLES.md](EXAMPLES.md), and tests for the mistake and for what only looks like one. A false alarm is worse than a missed hint.
