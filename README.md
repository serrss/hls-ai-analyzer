# HLS AI Analyzer

[![License](https://img.shields.io/badge/license-Apache%202-blue.svg)](https://opensource.org/licenses/Apache-2.0)
[![Java](https://img.shields.io/badge/java-17+-red.svg)](https://jdk.java.net/)
[![Maven](https://img.shields.io/badge/maven-build-blue.svg)](https://maven.apache.org/)
[![OpenAI](https://img.shields.io/badge/openai-api-blue.svg)](https://platform.openai.com/docs/guides/authentication)

## Overview

**HLS AI Analyzer** checks an HLS stream against **RFC 8216** and explains what's wrong in plain language.

It validates the playlist itself and, for a master playlist, every variant, alternative rendition and I-frame playlist. It downloads and probes segments with `ffprobe` to compare what the playlists *declare* with what the media *contains*, can watch a live stream to check that it updates correctly, and can optionally ask an OpenAI model to prioritize and explain the findings.

The checks are deterministic, cite the RFC section they enforce, and work without an API key. The AI review is an extra layer on top: it explains, it doesn't decide.

## What it checks

- **Playlist rules**: `#EXTM3U`, BOM and control characters, attribute-list syntax, quoted vs. enumerated values, protocol version requirements (§7), target duration vs. every `EXTINF`, sequence tags, `EXT-X-KEY`, `EXT-X-MAP`, `EXT-X-BYTERANGE`, `EXT-X-DATERANGE`, `EXT-X-START`, live window length (§6.2.2).
- **Master playlists**: `BANDWIDTH`/`CODECS`/`RESOLUTION`/`FRAME-RATE` on every variant, `AUDIO`/`VIDEO`/`SUBTITLES`/`CLOSED-CAPTIONS` group references, `EXT-X-MEDIA` rendition rules (names, defaults, `INSTREAM-ID`), I-frame playlists, session data.
- **Across playlists**: every variant reachable and really a media playlist, live/VOD mix, variant durations that don't match, I-frame playlists without `EXT-X-I-FRAMES-ONLY`.
- **Segments** (first N per playlist, or N spread across it): reachability, MPEG-TS sync and PAT/PMT placement (§3.2), fMP4 init sections, real duration vs. `EXTINF`, codecs vs. `CODECS`, picture size vs. `RESOLUTION`, segment bitrate vs. peak `BANDWIDTH`, WebVTT headers and `X-TIMESTAMP-MAP` (§3.5). **AES-128** segments are decrypted with the key from `EXT-X-KEY` (§5.2) and checked like clear ones; a wrong key length, unreachable key or failed decryption is reported.
- **Low-Latency HLS** (RFC 8216bis draft): partial segments against `PART-TARGET` and their parent segment's duration, required `EXT-X-PART`/`EXT-X-PART-INF` attributes, `EXT-X-SERVER-CONTROL` (blocking reload, `HOLD-BACK` ≥ 3 × target duration, `PART-HOLD-BACK` ≥ 2–3 × part target, `CAN-SKIP-UNTIL` ≥ 6 × target duration), preload hints, rendition reports, and delta updates with `EXT-X-SKIP` (sequence numbers stay correct). LL-HLS playlists show their part target in the report.
- **Live streams** (`--watch`): segments only appended at the end and removed from the start, published segments never change, media and discontinuity sequence numbers move correctly, target duration stays put, stalls.

Each finding has a severity (`ERROR`, `WARNING`, `INFO`), a stable code such as `EXTINF_EXCEEDS_TARGET`, the playlist and line it's about, and the RFC section. See [docs/CHECKS.md](docs/CHECKS.md) for the full list.

---

## Installation & Setup

### Requirements

- **Java 17+** and **Maven** to build.
- **FFmpeg** (`ffprobe`) for segment media checks. Without it, segments are still downloaded and checked for reachability and MPEG-TS structure.

```sh
brew install ffmpeg            # macOS
sudo apt install ffmpeg        # Ubuntu / Debian
```

### Build

```sh
git clone https://github.com/serrss/hls-ai-analyzer.git
cd hls-ai-analyzer
mvn clean package
```

This produces one runnable jar with all dependencies: `target/hls-analyzer.jar`.

### Docker

The image includes FFmpeg:

```sh
docker build -t hls-analyzer .
docker run --rm hls-analyzer --no-ai https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
docker run --rm -v "$PWD:/data:ro" hls-analyzer --no-ai /data/out/master.m3u8
```

---

## Usage

```sh
java -jar target/hls-analyzer.jar https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
```

```
hls-analyzer 0.2.0-SNAPSHOT  https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
Master playlist with 5 variant(s) and 0 rendition(s). Checked 6 playlist(s) and 5 segment(s) in 2.4s.

Playlists
  master    x36xhzz.m3u8
  variant   url_0/193039199_mp4_h264_aac_hd_7.m3u8
            1280x720 2.15 Mbps · v3 · VOD · 64 segments · 634.6s · target 11s · probed: aac+h264 · 1532 kbit/s
  ...

Findings
  WARNING  TS_PAT_NOT_FIRST  url_0/url_462/193039199_mp4_h264_aac_hd_7.ts
           The first TS packet is PID 0x0011 (SDT), not the PAT; the first two packets should be the PAT
           and PMT so the segment can be decoded on its own. Also seen in 4 other place(s). (RFC 8216 §3.2)

Result: WARN — 0 error(s), 1 warning(s), 1 info
```

Local files work too, including their segments: `java -jar target/hls-analyzer.jar ./out/master.m3u8`.

### Options

| Option | Description |
|---|---|
| `URL` | Playlist URL (`http`, `https`, `file:`) or a local path. |
| `-f, --format text\|json\|markdown` | Output format (default `text`). |
| `-o, --output FILE` | Write the report to a file instead of stdout. |
| `--json FILE` | Also write the full JSON report to a file, whatever `--format` is. |
| `--no-ai` | Skip the AI review; deterministic checks only. |
| `--model MODEL` | OpenAI model for the AI review (default `gpt-4.1-nano`). |
| `--variants all\|first\|none` | Which media playlists of a master playlist to check (default `all`). |
| `--segments N` | Segments to download and probe per media playlist; `0` disables (default `1`). |
| `--sample first\|spread` | Probe the first N segments, or N spread from first to last (default `first`). |
| `-j, --jobs N` | Media playlists to check in parallel, 1–32 (default `4`). |
| `--watch DURATION` | Also watch a live playlist for e.g. `90s` or `5m`. |
| `--fail-on error\|warning\|info` | Exit with code 1 when a finding is at least this severe (default `error`). |
| `--timeout SECONDS` | Network timeout per request (default `15`). |
| `--config FILE` | Properties file with `openai.*` settings. |
| `--ffprobe PATH` | `ffprobe` executable (default `ffprobe`). |
| `-q, --quiet` | No progress output on stderr. |

### Exit codes

| Code | Meaning |
|---|---|
| `0` | No findings at or above `--fail-on`. |
| `1` | Findings at or above `--fail-on`. |
| `2` | Invalid usage or configuration. |
| `3` | The playlist could not be fetched. |
| `4` | Unexpected error. |

### In CI

As a GitHub Action (it builds the analyzer, installs FFmpeg if needed, and writes the report to the job summary):

```yaml
- uses: serrss/hls-ai-analyzer@main
  id: hls
  with:
    url: out/master.m3u8          # or an https:// URL
    fail-on: warning
    args: --sample spread --segments 3
    # openai-api-key: ${{ secrets.OPENAI_API_KEY }}   # optional AI review
- run: echo "HLS status ${{ steps.hls.outputs.status }}, report at ${{ steps.hls.outputs.report }}"
  if: always()
```

Or with the jar directly:

```yaml
- run: java -jar hls-analyzer.jar --no-ai --fail-on warning -f markdown -o hls-report.md --json hls-report.json out/master.m3u8
- run: cat hls-report.md >> "$GITHUB_STEP_SUMMARY"
  if: always()
```

`-f json` (or `--json FILE` next to any other format) gives the full report (findings, playlists, probe results) for scripts.

---

## AI review

When an OpenAI API key is configured, the analyzer sends the findings, short playlist excerpts (the first 80 lines of the master and 40 of one variant) and the ffprobe results to the model, and prints a prioritized review with a fix per issue. The response is constrained to a JSON schema. Without a key, the review is skipped with a note; use `--no-ai` to skip it explicitly.

> The playlist URL, excerpts and findings are sent to the OpenAI API. Use `--no-ai` for streams you can't share.

### Configuration

Each setting is taken from the environment first, then from a `--config` file.

| Environment | Property | Default |
|---|---|---|
| `OPENAI_API_KEY` | `openai.api.key` | none (AI review skipped) |
| `OPENAI_PROJECT_ID` | `openai.project.id` | none |
| `OPENAI_MODEL` | `openai.model` | `gpt-4.1-nano` |
| `OPENAI_BASE_URL` | `openai.base.url` | `https://api.openai.com` |

```sh
export OPENAI_API_KEY="sk-your-api-key-here"
# or
cp config.properties.example my-openai.properties   # fill in, keep it out of git
java -jar target/hls-analyzer.jar --config my-openai.properties <url>
```

### Safety with untrusted streams

The analyzer is meant to be pointed at streams you don't control, so it treats playlists as hostile input:

- `file:` URIs are only followed when the input itself is a local file, so a remote playlist can't make it read local files.
- When the input is a public URL, it won't fetch private, loopback or link-local addresses (including cloud metadata endpoints), on any redirect hop.
- A response that isn't an HLS playlist is reported, and nothing from its body is followed, printed or sent to the AI.
- Control characters from playlists, servers or the model are escaped in text and Markdown output.
- A `config.properties` in the current directory is **not** loaded automatically, and the OpenAI base URL must use `https` (plain `http` only for `localhost`), so a checkout can't redirect your API key.

---

## Development

```sh
mvn verify            # build and run the tests (ffprobe-based tests are skipped if it's missing)
```

| Package | Responsibility |
|---|---|
| `playlist` | RFC 8216 parser: attribute lists, segments, variants, renditions, line numbers |
| `validate` | Deterministic playlist rules (`PlaylistValidator`) |
| `fetch` | HTTP and local-file fetching with timeouts and size limits |
| `probe` | `ffprobe` runner and segment checks |
| `analysis` | Orchestrates a run across all playlists; the report model |
| `watch` | Live playlist monitoring |
| `ai` | OpenAI review with structured output |
| `report` | Text, JSON and Markdown output |
| `cli` | Command line |

---

## License

This project is licensed under **Apache License 2.0**.  
See [LICENSE](https://opensource.org/licenses/Apache-2.0) for details.

---

## Contributing

**Contributions are welcome!** If you find a bug or have a feature request:

1. **Fork the repository** on GitHub.
2. **Create a feature branch** (`git checkout -b feature-new`).
3. **Commit your changes** (`git commit -m "Add new feature"`).
4. **Push to GitHub** (`git push origin feature-new`).
5. **Open a Pull Request**.

---

## 📬 Contact

**Author:** Serhii Romanov  
**Email:** sergey.romanov.kh@gmail.com  
**GitHub:** [serrss](https://github.com/serrss)
