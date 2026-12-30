# HLS AI Analyzer

[![License](https://img.shields.io/badge/license-Apache%202-blue.svg)](https://opensource.org/licenses/Apache-2.0)
[![Java](https://img.shields.io/badge/java-17+-red.svg)](https://jdk.java.net/)
[![Maven](https://img.shields.io/badge/maven-build-blue.svg)](https://maven.apache.org/)

**[Documentation](docs/README.md)** · [website](https://hls-ai-analyzer.com) · [check a playlist in the browser](https://hls-ai-analyzer.com/check) · [all checks](docs/CHECKS.md) · [articles](docs/articles/README.md) · [changelog](CHANGELOG.md)

![The analyzer finds three mistakes in a stream, explains one, and passes the stream once they are fixed](docs/demo.gif)

## Overview

**HLS AI Analyzer** checks an HLS stream against **RFC 8216** and explains what's wrong in plain language.

It validates the playlist itself and, for a master playlist, every variant, alternative rendition and I-frame playlist. It downloads and probes segments with `ffprobe` to compare what the playlists *declare* with what the media *contains*, can watch a live stream to check that it updates correctly, and can optionally ask an AI model (OpenAI, Claude, Gemini or a local one) to prioritize and explain the findings.

The checks are deterministic, cite the RFC section they enforce, and work without an API key. The AI review is an extra layer on top: it explains, it doesn't decide.

## What it checks

Every check has a page with what it means, such as [EXTINF_EXCEEDS_TARGET](https://hls-ai-analyzer.com/checks/EXTINF_EXCEEDS_TARGET). 200 of them have [an example](docs/EXAMPLES.md): a playlist with the mistake, and the same playlist without it. `--explain` prints it:

```
$ java -jar hls-analyzer.jar --explain MEDIA_DEFAULT_WITHOUT_AUTOSELECT
MEDIA_DEFAULT_WITHOUT_AUTOSELECT  ERROR  RFC 8216 §4.3.4.1
When DEFAULT=YES, AUTOSELECT (if present) must be YES.
--fix DIR can correct this where only one correction makes sense.

    #EXTM3U
  - #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="sound",NAME="English",DEFAULT=YES,AUTOSELECT=NO,URI="en.m3u8"
  + #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="sound",NAME="English",DEFAULT=YES,AUTOSELECT=YES,URI="en.m3u8"
    #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2",AUDIO="sound"
    360p.m3u8

https://hls-ai-analyzer.com/checks/MEDIA_DEFAULT_WITHOUT_AUTOSELECT
```

| Area | What it finds |
|---|---|
| **Playlists** | Tags and attributes that break the rules, segments longer than the target duration, wrong versions, encryption keys, byte ranges, dates |
| **Master playlists** | Missing or wrong `BANDWIDTH`, `CODECS` and `RESOLUTION`, groups that don't exist, qualities that don't fit together or can't be loaded |
| **Segments** | Durations, codecs, sizes, frame rates, HDR, channels and bitrates that aren't what the playlist says, timestamps that jump, and broken fragmented MP4, CMAF, MPEG-TS or packed audio |
| **Captions and subtitles** | Closed captions (CEA-608, CEA-708) that are promised and missing, or there and not mentioned; WebVTT and IMSC with wrong times. With `--subtitles`, also text in the wrong language, with a missing part or with broken characters |
| **Live streams** | Stalls, a quality that falls behind the others, published segments that change, playlists that caches keep too long |
| **Low latency, steering, ads** | Partial segments, blocking reloads and delta updates; content steering; interstitials and SCTE-35 (from the draft of the next version of the RFC) |
| **Encryption and DRM** | Wrong keys for AES-128; FairPlay, Widevine and PlayReady that ask for different keys, without a license |
| **Security** | Keys anyone can download, expired tokens that still work, plain `http`, secrets and internal hosts in playlists. It only looks at what the analysis loads anyway |
| **Players**, with `--players` | Which of eight players can't play the stream or leave a part out, by their documentation: hls.js, Shaka Player, Video.js, Apple, Android, Google Cast, LG and Samsung TVs |
| **Web pages**, with `--origin` | Servers that don't let a page load the stream (CORS), which is why it plays in an app and not in the browser |
| **Ads**, with `--loudness` | Ads that are louder than the program |
| **Apple devices**, with `--profile apple` | More than 50 rules of Apple's [HLS authoring specification](https://developer.apple.com/streaming/hls-authoring-specification-for-apple-devices.html) |

Each finding has a severity (`ERROR`, `WARNING`, `INFO`), a stable code such as `EXTINF_EXCEEDS_TARGET`, the playlist and line it's about, and the section of the specification. [docs/CHECKS.md](docs/CHECKS.md) lists all 430.

The report also says what to change in the program that made the stream: [the settings](docs/packagers.md) of FFmpeg, Shaka Packager, Bento4 and AWS Elemental MediaConvert.

## Installation

| | |
|---|---|
| **Homebrew** (macOS, Linux) | `brew install serrss/tap/hls-analyzer`, then `hls-analyzer <url>` |
| **Docker** | `docker run --rm ghcr.io/serrss/hls-ai-analyzer:1 --no-ai <url>` |
| **Jar** (Java 17+) | `curl -LO https://github.com/serrss/hls-ai-analyzer/releases/latest/download/hls-analyzer.jar`, then `java -jar hls-analyzer.jar <url>` |
| **GitHub Actions** | `uses: serrss/hls-ai-analyzer@v1`, [see below](#in-ci) |

Homebrew and Docker bring **FFmpeg** along. With the jar, install it yourself (`brew install ffmpeg` or `sudo apt install ffmpeg`). Without it, segments are still downloaded and their structure is checked. [SECURITY.md](SECURITY.md#how-releases-are-built) shows how to check where a jar or an image comes from.

**What stays the same**: check codes, options, exit codes and the JSON report keep working [until 2.0](docs/COMPATIBILITY.md).

### Build it yourself

```sh
git clone https://github.com/serrss/hls-ai-analyzer.git
cd hls-ai-analyzer
mvn clean package        # makes target/hls-analyzer.jar, with all dependencies
```

## Usage

```sh
hls-analyzer --no-ai https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
```

```
hls-analyzer 1.6.0  https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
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
  WARNING  FRAME_RATE_MISSING  url_0/url_462/193039199_mp4_h264_aac_hd_7.ts
           The video has 60 pictures per second, but the variant has no FRAME-RATE. Above 30 it should
           be there, because not every device can play that many. Also seen in 2 other place(s).
           (RFC 8216 §4.3.4.2)
  ...

Result: WARN — 0 error(s), 2 warning(s), 2 info
```

Local files work too, including their segments: `hls-analyzer ./out/master.m3u8`. More than that takes one more option:

| To | Add | Guide |
|---|---|---|
| look at several segments, spread over the stream | `--segments 5 --sample spread` | [Segments and CMAF](docs/segments.md) |
| see whether all qualities show the same picture and sound as loud | `--content` | [Picture and sound](docs/segments.md#look-at-picture-and-sound) |
| find qualities that need more bandwidth and look no better | `--quality` | [Compare the qualities](docs/segments.md#compare-the-qualities) |
| get corrected copies of playlists | `--fix corrected` | [Correct what is obvious](docs/compare-and-correct.md#correct-what-is-obvious) |
| see what to change in a packager that the stream doesn't name | `--packager mediaconvert` | [What to change in the packager](docs/packagers.md) |
| compare staging with production | `--compare <other url>` | [Compare two streams](docs/compare-and-correct.md) |
| know on which players and TVs it plays | `--players all` | [Where a stream plays](docs/players.md) |
| find out why it doesn't play on a web page | `--origin https://www.example.com` | [On a web page](docs/players.md#on-a-web-page) |
| know how it plays on 3G or in a train | `--simulate 3g,4g,train` | [Slow connections](docs/playback.md) |
| find ads that are louder than the program | `--loudness` | [Ads louder than the program](docs/loudness.md) |
| find subtitles in the wrong language or with a missing part | `--subtitles` | [Subtitles](docs/subtitles.md) |
| find out what a viewer's player really got | a `.har` file in place of the URL | [Recordings of a player](docs/recordings.md) |
| watch a live stream, with metrics and alerts | `--watch 5m` | [Live streams](docs/live.md) |
| check a whole list of channels | `--streams channels.txt` | [Many streams](docs/many-streams.md) |
| check for iPhone and Apple TV | `--profile apple` | [Apple devices](docs/apple.md) |
| let an AI assistant call it | `--mcp` | [In an AI assistant](docs/assistants.md) |
| write a report for people or scripts | `--html FILE`, `--json FILE` | [Reports](docs/reports.md) |

[Build your command](https://hls-ai-analyzer.com/command) puts the right options together from a few questions. The checks also run [in JavaScript](docs/javascript.md), in a web page or in Node.

### Options

`hls-analyzer --help` lists them. [docs/options.md](docs/options.md) has all options, environment variables and settings with links to the guides.

### Exit codes

| Code | Meaning |
|---|---|
| `0` | No findings at or above `--fail-on` (default: `error`). |
| `1` | Findings at or above `--fail-on`. |
| `2` | Invalid usage or configuration. |
| `3` | The playlist, or one of `--streams`, could not be fetched. Findings in the others have priority: then it is `1`. |
| `4` | Unexpected error. |

### In CI

```yaml
- uses: serrss/hls-ai-analyzer@v1
  with:
    url: out/master.m3u8          # or an https:// URL
    fail-on: warning
```

The action installs FFmpeg if needed and writes the report to the job summary. [In CI](docs/ci.md) has the rest: lists of streams, findings on the lines of a pull request, GitLab and Jenkins, streams behind a login, and how to fail only on [what is new](docs/ci.md#only-new-findings).

## AI review

The checks find what is wrong. If you like, a model from OpenAI, Claude, Gemini or your own machine (Ollama) then says what matters most and what to change first:

```sh
export ANTHROPIC_API_KEY=...        # or OPENAI_API_KEY, or GEMINI_API_KEY
hls-analyzer <url>
hls-analyzer --ai-provider ollama --model qwen3 <url>    # local, no key
```

It explains, and it doesn't decide. Each point has to name findings, a severity comes from the checks, and a code that no check reported is dropped. [AI review](docs/ai-review.md) says how, what is sent to the provider, and [how often models are wrong](docs/ai-review.md#how-often-is-a-model-wrong).

> The playlist URL, excerpts and findings are sent to the provider. Tokens, signatures and passwords in URLs are replaced with `REDACTED` first. For streams you can't share, use `--no-ai` or a local model.

## Safety with untrusted streams

The analyzer is meant to be pointed at streams you don't control. A playlist from the web can't make it read local files or addresses in your network, and no text in a playlist can change the findings or the exit code. [How it works](docs/how-it-works.md#safety-with-untrusted-streams) has the list of protections.

## Development

```sh
mvn verify            # build and run the tests (those that need ffprobe are skipped if it's missing)
```

[How it works](docs/how-it-works.md) explains a run and the packages. [`web/`](web/README.md) compiles the checks to a JavaScript module, the source of [hls-ai-analyzer.com](https://hls-ai-analyzer.com) is in [`site/`](site/README.md), and [`evaluation/`](evaluation/README.md) has what the analyzer finds in 41 public test streams, with the scripts to measure it again.

## License

This project is licensed under **Apache License 2.0**.  
See [LICENSE](https://opensource.org/licenses/Apache-2.0) for details.

## Contributing

Found a security problem? See [SECURITY.md](SECURITY.md).

Bug reports, wrong findings and pull requests are welcome. [CONTRIBUTING.md](CONTRIBUTING.md) says what helps, how to build and test, and what a new check needs.

## 📬 Contact

**Author:** Serhii Romanov  
**GitHub:** [serrss](https://github.com/serrss)  
Questions and bug reports: [open an issue](https://github.com/serrss/hls-ai-analyzer/issues).
