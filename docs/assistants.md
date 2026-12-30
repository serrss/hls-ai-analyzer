# In an AI assistant

With `--mcp`, the analyzer is an [MCP](https://modelcontextprotocol.io) server on stdin and stdout, so assistants such as Claude, Cursor or VS Code can call it. No API key is needed. In Claude Code:

```sh
claude mcp add hls -- java -jar /path/to/hls-analyzer.jar --mcp
```

Other assistants take the same command in their list of servers:

```json
{ "mcpServers": { "hls": { "command": "java", "args": ["-jar", "/path/to/hls-analyzer.jar", "--mcp"] } } }
```

Then ask in your own words:

- "Check https://example.com/live/master.m3u8, watch it for two minutes, and tell me why it stops."
- "What is different between our staging stream and the one in production?"
- "Does this stream play on Samsung TVs from 2019, and if not, what do I have to change?"
- "What does `BANDWIDTH_EXCEEDED` mean, and what do I change in my FFmpeg command?"

## The tools

- `analyze_stream` checks a stream and returns the report.
- `explain_check` describes the check with this `code`, and says what to change in each packager.
- `list_checks` lists the codes of all checks, or only those with the text of `contains` in their code or description.

The assistant chooses the arguments of `analyze_stream` from what you ask for:

| Argument | What it does |
|---|---|
| `url` | The playlist or recording to check: an address or a local path. |
| `segments` | How many segments per playlist are downloaded and measured: one by default, ten at most. |
| `watch_seconds` | Follows a [live stream](live.md) for this long after the check, for five minutes at most. |
| `profile` | `apple` for [Apple's rules](apple.md), `cmaf` for segments that must [follow CMAF](segments.md#inside-the-segments). |
| `compare_with` | Another playlist. The report then lists what is different, [more](compare-and-correct.md). |
| `content` | Decodes the segments and looks for black, frozen, silent or broken parts, [more](segments.md#look-at-picture-and-sound). |
| `quality` | Compares how the qualities look, [more](segments.md#compare-the-qualities). |
| `packager` | Whose settings the report shows for what it found: `ffmpeg`, `shaka-packager`, `bento4` or `mediaconvert`. Without it, those of the program that the stream names, [more](packagers.md). |
| `players` | Says in which players the stream plays: `all`, or some of them such as `hls.js,tizen:2019`, [more](players.md). |
| `origin` | Asks the servers whether a web page at this address may load the stream, [more](players.md#on-a-web-page). |
| `subtitles` | Reads all subtitles and looks for the wrong language, missing parts and broken text, [more](subtitles.md). |
| `loudness` | Measures how loud the ads are, compared with the program, [more](loudness.md). |
| `simulate` | Simulates playback on connections such as `3g,wifi`, [more](playback.md). |
| `stream` | For a [recording](recordings.md) with several streams: a part of the address of the one to check. |

## What it can reach

The tools only read. Since the assistant picks the address, reports are always redacted, a file that isn't a playlist is never quoted, and the addresses where cloud servers keep credentials (link-local and two others) are refused, also when a playlist or a redirect leads there. Local files and your own network can be reached, as from the command line.
