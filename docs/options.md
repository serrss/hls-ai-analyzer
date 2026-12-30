# All options

```sh
hls-analyzer [options] <URL, file or recording>
```

`hls-analyzer --help` prints the same list. [Build your command](https://hls-ai-analyzer.com/command) puts the options together from a few questions.

## Options

| Option | Description |
|---|---|
| `URL` | Playlist URL (`http`, `https`, `file:`), a local path, or a [recording](recordings.md) (`.har`). |
| `-f, --format text\|json\|markdown\|html\|sarif\|junit` | Output format (default `text`). |
| `-o, --output FILE` | Write the report to a file instead of stdout. |
| `--json FILE` | Also write the full JSON report to a file, whatever `--format` is. |
| `--html FILE` | Also write a self-contained HTML report: one page, no scripts, loads nothing. |
| `--sarif FILE` | Also write a SARIF 2.1.0 report, for [GitHub code scanning](ci.md) and other dashboards. |
| `--junit FILE` | Also write JUnit XML, which GitLab, Jenkins, Azure DevOps and others show as test results. Findings at or above `--fail-on` are failed tests. |
| `--ignore CODE` | Leave findings with this code out of the report, the AI review and the exit code. Repeatable and comma-separated; `SEC_*` ignores every code that starts with `SEC_`. The report notes what was ignored. |
| `--fix DIR` | Write corrected copies of the playlists to this folder, where a mistake has only one sensible correction, [more](compare-and-correct.md#correct-what-is-obvious). |
| `--streams FILE` | Check all streams of a list and write one report, [more](many-streams.md). `-` reads the list from stdin. |
| `--compare URL` | Also list what is different from this stream, [more](compare-and-correct.md). |
| `--quality` | Also compare the picture of each quality with the best one, [more](segments.md#compare-the-qualities). Needs `ffmpeg`. |
| `--content` | Also decode the checked segments and look at picture and sound, [more](segments.md#look-at-picture-and-sound). Needs `ffmpeg`. |
| `--packager NAMES` | Whose settings the report shows for what it found: `ffmpeg`, `shaka-packager`, `bento4` or `mediaconvert`, or several, separated by commas. `auto` takes the program that the stream names, `none` shows nothing, [more](packagers.md) (default `auto`). |
| `--players NAMES` | Also say in which players the stream plays: `all`, or some of them such as `hls.js,apple,tizen:2019`, [more](players.md). It is an error when a player named here can't play it. |
| `--origin URL` | Also ask the servers whether a web page at this address may load the stream (CORS), [more](players.md#on-a-web-page). |
| `--loudness` | Also measure how loud the ads are, compared with the program, [more](loudness.md). Needs `ffmpeg`. |
| `--subtitles` | Also read all subtitles and look for the wrong language, missing parts and broken text, [more](subtitles.md). |
| `--baseline FILE` | Report only what's new since an earlier JSON report, [more](ci.md#only-new-findings). |
| `-H, --header 'NAME: VALUE'` | Send a header, such as `Authorization` or `Cookie`, to the host of the URL. Other hosts in the playlist don't get it. Repeatable. The environment variable `HLS_HEADERS` (one header per line) does the same without showing the value in the process list. |
| `--mcp` | Run as a server for [AI assistants](assistants.md). Takes no URL. |
| `--list-checks` | List every check and exit. |
| `--explain CODE` | Describe one check, with an example if it has one and what to change in each packager, and exit. |
| `--redact` | Replace tokens, signatures and passwords in URLs with `REDACTED` in every report. They are recognized by their names and formats, so a token that is just a part of the path stays. |
| `--no-ai` | Skip the AI review; deterministic checks only. |
| `--ai-provider NAME` | Who does the AI review: `openai`, `anthropic` (Claude), `gemini` or `ollama` (local). Default: the first with an API key. |
| `--model MODEL` | Model for the AI review (defaults [below](#settings)). |
| `--variants all\|first\|none` | Which media playlists of a master playlist to check (default `all`). |
| `--segments N` | Segments to download and probe per media playlist; `0` disables (default `1`). |
| `--interstitials N` | Interstitials (scheduled ads) to load; the first N of a recording, the last N of a live playlist. This sends requests to the ad server; `0` sends none (default `3`). |
| `--sample first\|spread` | Probe the first N segments, or N spread from first to last (default `first`). |
| `-j, --jobs N` | Media playlists to check in parallel, 1–32 (default `4`). |
| `--profile NAME` | `apple` also checks Apple's HLS authoring specification, [more](apple.md). `cmaf` checks all fragmented MP4 against CMAF, even without its brand, [more](segments.md#inside-the-segments) (default `none`). |
| `--stream TEXT` | With a recording that has several streams: check the one with `TEXT` in its URL. |
| `--simulate CONNECTIONS` | Also [simulate playback](playback.md) on these connections, e.g. `3g,4g,train,5mbps/100ms`. |
| `--watch DURATION` | Also [watch a live stream](live.md) for e.g. `90s` or `5m`. |
| `--events FILE` | With `--watch`: write what happens to `FILE` while it does, one JSON object per line. Adds to a file that exists. |
| `--metrics FILE` | With `--watch`: write numbers about the playlists to `FILE` after each reload, in the text format of Prometheus. |
| `--webhook URL` | With `--watch`: send warnings and errors to `URL` when they begin and when they are over. `env:NAME` takes it from an environment variable. |
| `--fail-on error\|warning\|info` | Exit with code 1 when a finding is at least this severe (default `error`). |
| `--timeout SECONDS` | How long to wait for an answer, and for more data once it has begun (default `15`). A response may take 10 times as long in all. |
| `--config FILE` | Properties file with AI settings. |
| `--ffprobe PATH` | Where `ffprobe` is, when it isn't on the `PATH` (default `ffprobe`). |
| `--ffmpeg PATH` | Where `ffmpeg` is, for `--content`, `--quality` and `--loudness` (default `ffmpeg`). |
| `-q, --quiet` | No progress output on stderr. |
| `-h, --help` | Print the options and exit. |
| `-V, --version` | Print the version and exit. |

## Exit codes

`0` nothing at or above `--fail-on`, `1` findings, `2` wrong usage, `3` could not be fetched, `4` unexpected error. [Reports and exit codes](reports.md#exit-codes) has the details.

## Settings

Each setting is taken from the command line first, then the environment, then a `--config` file. `<P>` is `OPENAI`, `ANTHROPIC`, `GEMINI` or `OLLAMA`; properties use the same names in lower case.

| Environment | Property | Meaning |
|---|---|---|
| `HLS_AI_PROVIDER` | `ai.provider` | Provider, like `--ai-provider`. Without it, the first of OpenAI, Claude and Gemini that has a key. |
| `<P>_API_KEY` | `<p>.api.key` | API key. |
| `<P>_MODEL` | `<p>.model` | Model, like `--model`. |
| `<P>_BASE_URL` | `<p>.base.url` | API base URL, for gateways and OpenAI-compatible servers (OpenRouter, vLLM, LM Studio). |
| `OPENAI_PROJECT_ID` | `openai.project.id` | Optional OpenAI project. |

```sh
cp config.properties.example my-ai.properties   # fill in, keep it out of git
hls-analyzer --config my-ai.properties <url>
```

`HLS_HEADERS` holds headers for the stream, one per line, like `--header`. The value then doesn't show up in the process list or in a log.
