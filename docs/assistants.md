# In an AI assistant

With `--mcp`, the analyzer is an [MCP](https://modelcontextprotocol.io) server on stdin and stdout, so assistants such as Claude, Cursor or VS Code can call it. No API key is needed. In Claude Code:

```sh
claude mcp add hls -- java -jar /path/to/hls-analyzer.jar --mcp
```

Other assistants take the same command in their list of servers:

```json
{ "mcpServers": { "hls": { "command": "java", "args": ["-jar", "/path/to/hls-analyzer.jar", "--mcp"] } } }
```

Three tools: `analyze_stream` (a URL, a local path or a recording, also with `watch_seconds` for live streams and `profile` for Apple devices or CMAF), `explain_check` and `list_checks`. They only read. Since the assistant picks the URL, reports are always redacted, a file that isn't a playlist is never quoted, and the addresses where cloud servers keep credentials (link-local and two others) are refused, also when a playlist or a redirect leads there. Local files and your own network can be reached, as from the command line.
