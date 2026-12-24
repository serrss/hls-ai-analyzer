# HLS AI Analyzer

[![License](https://img.shields.io/badge/license-Apache%202-blue.svg)](https://opensource.org/licenses/Apache-2.0)
[![Java](https://img.shields.io/badge/java-17+-red.svg)](https://jdk.java.net/)
[![Maven](https://img.shields.io/badge/maven-build-blue.svg)](https://maven.apache.org/)

**Website: [hls-ai-analyzer.com](https://hls-ai-analyzer.com)** · [check a playlist](https://hls-ai-analyzer.com/check) · [watch a live stream](https://hls-ai-analyzer.com/live) · [simulate playback](https://hls-ai-analyzer.com/simulate) · [all checks](https://hls-ai-analyzer.com/checks) · [player](https://hls-ai-analyzer.com/player) · [changelog](CHANGELOG.md)

![The analyzer finds three mistakes in a stream, explains one, and passes the stream once they are fixed](docs/demo.gif)

## Overview

**HLS AI Analyzer** checks an HLS stream against **RFC 8216** and explains what's wrong in plain language.

It validates the playlist itself and, for a master playlist, every variant, alternative rendition and I-frame playlist. It downloads and probes segments with `ffprobe` to compare what the playlists *declare* with what the media *contains*, can watch a live stream to check that it updates correctly, and can optionally ask an AI model (OpenAI, Claude, Gemini or a local one) to prioritize and explain the findings.

The checks are deterministic, cite the RFC section they enforce, and work without an API key. The AI review is an extra layer on top: it explains, it doesn't decide.

## What it checks

Every check has a page with what it means, such as [EXTINF_EXCEEDS_TARGET](https://hls-ai-analyzer.com/checks/EXTINF_EXCEEDS_TARGET). 196 of them have [an example](docs/EXAMPLES.md): a playlist with the mistake, and the same playlist without it. `--explain` prints it:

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

- **Playlist rules**: `#EXTM3U`, BOM and control characters, attribute-list syntax, quoted vs. enumerated values, protocol version requirements (§7), target duration vs. every `EXTINF`, sequence tags, `EXT-X-KEY`, `EXT-X-MAP`, `EXT-X-BYTERANGE`, `EXT-X-DATERANGE`, `EXT-X-START`, live window length (§6.2.2).
- **Master playlists**: `BANDWIDTH`/`CODECS`/`RESOLUTION`/`FRAME-RATE` on every variant, `AUDIO`/`VIDEO`/`SUBTITLES`/`CLOSED-CAPTIONS` group references, `EXT-X-MEDIA` rendition rules (names, defaults, `INSTREAM-ID`), I-frame playlists, session data.
- **Across playlists**: every variant reachable and really a media playlist, live/VOD mix, variant durations and media timestamps that don't match, I-frame playlists without `EXT-X-I-FRAMES-ONLY`.
- **Segments** (first N per playlist, or N spread across it): reachability, real duration vs. `EXTINF`, codecs vs. `CODECS`, picture size vs. `RESOLUTION`, segment bitrate vs. peak `BANDWIDTH`, timestamps that jump from one segment to the next, WebVTT headers, cue times and `X-TIMESTAMP-MAP` (§3.5), and subtitles that don't appear at the same time as the video they belong to. **AES-128** segments are decrypted with the key from `EXT-X-KEY` (§5.2) and checked like clear ones; a wrong key length, unreachable key or failed decryption is reported.
- **Inside the segments**: the structure of fragmented MP4, CMAF (ISO/IEC 23000-19), MPEG-TS and packed audio. Files that were cut off, initialization sections that don't fit, missing times, lost or damaged packets, gaps between segments, key frames marked wrongly, and error pages delivered as a segment, [see below](#inside-the-segments).
- **Captions and subtitles**: whether the closed captions that the playlist promises (CEA-608 and CEA-708) are really in the video, in every quality, and whether there are any that it doesn't mention. IMSC subtitles (TTML in fMP4) are read like WebVTT: broken XML, times that belong to another segment, styles that aren't there. Each report of a master playlist lists what the stream offers to people who are deaf, hard of hearing or blind, by language.
- **Names and menus** for audio and subtitles (RFC 8216bis draft, Appendix E and G): the JSON files behind `EXT-X-SESSION-DATA` load, and fit the renditions of the playlist.
- **Picture and sound** (only with `--content`): black, frozen and silent segments, broken data, steps in loudness, and qualities that don't show the same picture at the same time, [see below](#look-at-the-picture).
- **Quality ladder** (only with `--quality`): qualities that need more bandwidth and look no better, [see below](#compare-the-qualities).
- **DRM** with FairPlay, Widevine and PlayReady, without a license: systems that ask for different keys, segments encrypted with another key or scheme than the playlist says, data that can't be read, and media that should be encrypted and isn't, [see below](#with-drm).
- **Low-Latency HLS** (RFC 8216bis draft): partial segments against `PART-TARGET` and their parent segment's duration, required `EXT-X-PART`/`EXT-X-PART-INF` attributes, `EXT-X-SERVER-CONTROL` (blocking reload, `HOLD-BACK` ≥ 3 × target duration, `PART-HOLD-BACK` ≥ 2–3 × part target, `CAN-SKIP-UNTIL` ≥ 6 × target duration), preload hints, rendition reports, and delta updates with `EXT-X-SKIP` (sequence numbers stay correct). LL-HLS playlists show their part target in the report.
- **Content steering** (RFC 8216bis draft): the tag, pathways that don't offer the same variants, and the steering manifest from the server. It must name pathways that exist, and the clones it describes must lead to playlists that load.
- **Live streams**: a playlist that caches keep too long. With `--watch`, all qualities and languages at the same time: segments only appended at the end and removed from the start, published segments, their dates and announced ad breaks never change, media and discontinuity sequence numbers move correctly, target duration stays put, stalls, and a quality that falls behind the others, [see below](#watch-a-live-stream). Servers with `CAN-BLOCK-RELOAD=YES` are asked for the next segment or part, like a low-latency player does, and must hold back the answer until they have it. Their parts may not change or disappear, preload hints for parts and keys have to come true, and a delta update (`_HLS_skip=YES`) has to fit the full playlist.
- **Playback** (only with `--simulate`): how the stream plays on 3G, in a train or on any other connection, with the real size of each segment. When the first picture comes, which quality is on screen, and where playback stops, [see below](#simulate-playback).
- **Interstitials** (ads and other content that `EXT-X-DATERANGE` inserts, RFC 8216bis draft): the tag's attributes, the schedule, and the same breaks in every variant. The asset list is requested from the ad server and the playlist of each asset is loaded and checked like any other: it must be complete and as long as declared. A Date Range Schedule, the JSON file with many breaks that Apple's draft of June 2026 introduced, is loaded and checked with everything in it.
- **SCTE-35** ad signals in `EXT-X-DATERANGE`: `SCTE35-OUT`, `SCTE35-IN` and `SCTE35-CMD` are decoded. The message must be complete, with a correct checksum, in the attribute for its direction, and agree with `PLANNED-DURATION`.
- **Recordings** (`.har` files): what a player really got, [see below](#recordings-of-a-player). Every reload of a live playlist against the one before, failed requests, and segments that took longer to download than to play.
- **Apple devices** (only with `--profile apple`): more than 50 rules from Apple's [HLS authoring specification](https://developer.apple.com/streaming/hls-authoring-specification-for-apple-devices.html), [see below](#for-apple-devices). Among them: codecs and levels that iPhone and Apple TV can play, captions and audio descriptions, I-frame playlists, key frames every two seconds, declared against real bitrates, FairPlay and HDCP, and playlists that the server compresses.
- **Security**: content and keys delivered over plain `http` or redirected to it, decryption keys anyone can download or that caches may keep, expired tokens the CDN still accepts, signed URLs that live too long, secrets and internal hosts in playlists, `file:` and `concat:` URIs, variants left unencrypted, TLS certificates about to expire. The checks are passive: they only look at what the analysis fetches anyway.

Each finding has a severity (`ERROR`, `WARNING`, `INFO`), a stable code such as `EXTINF_EXCEEDS_TARGET`, the playlist and line it's about, and the RFC section. See [docs/CHECKS.md](docs/CHECKS.md) for the full list.

---

## Installation

| | |
|---|---|
| **Homebrew** (macOS, Linux) | `brew install serrss/tap/hls-analyzer`, then `hls-analyzer <url>` |
| **Docker** | `docker run --rm ghcr.io/serrss/hls-ai-analyzer:1 --no-ai <url>` |
| **Jar** (Java 17+) | `curl -LO https://github.com/serrss/hls-ai-analyzer/releases/latest/download/hls-analyzer.jar`, then `java -jar hls-analyzer.jar <url>` |
| **GitHub Actions** | `uses: serrss/hls-ai-analyzer@v1`, [see below](#in-ci) |

Homebrew and Docker bring **FFmpeg** along. With the jar, install it yourself (`brew install ffmpeg` or `sudo apt install ffmpeg`). Without it, segments are still downloaded and their structure is checked.

To check files with Docker, share their folder:

```sh
docker run --rm -v "$PWD:/data:ro" ghcr.io/serrss/hls-ai-analyzer:1 --no-ai /data/out/master.m3u8
```

[SECURITY.md](SECURITY.md#how-releases-are-built) shows how to check where a jar or an image comes from.

**What stays the same**: check codes, options, exit codes and the JSON report keep working until 2.0. [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md) has the details, and [a schema](docs/report.schema.json) describes the report.

### Build it yourself

```sh
git clone https://github.com/serrss/hls-ai-analyzer.git
cd hls-ai-analyzer
mvn clean package        # makes target/hls-analyzer.jar, with all dependencies
```

---

## Usage

```sh
java -jar hls-analyzer.jar https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
```

```
hls-analyzer 1.4.0  https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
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

Local files work too, including their segments: `java -jar hls-analyzer.jar ./out/master.m3u8`.

### Correct what is obvious

```sh
java -jar hls-analyzer.jar --no-ai --fix corrected https://example.com/master.m3u8
```

Some mistakes have only one sensible correction: a missing quote, a version number that is too low, a space in a file name, a tag in the wrong place. `--fix DIR` writes corrected copies of those playlists to a folder and lists each changed line:

```
Corrected  corrected/1080p.m3u8
  line 3  EXTINF_EXCEEDS_TARGET
    - #EXT-X-TARGETDURATION:6
    + #EXT-X-TARGETDURATION:8
```

- The originals are never changed, and the findings and the exit code are still about them.
- Each correction is checked, and one that would bring a new problem is dropped. Durations, the order of segments and the encryption stay as they are.
- What needs a decision or a look at the media, such as a missing `BANDWIDTH`, stays in the report for you. [These checks](docs/CHECKS.md#what---fix-corrects) can be corrected.
- Only playlists with corrections are written. They keep their places relative to each other, so you can copy the folder over the originals.

### Compare two streams

```sh
java -jar hls-analyzer.jar --no-ai https://staging.example.com/master.m3u8 --compare https://example.com/master.m3u8
```

Staging and production, before and after a change of the encoder, or one stream from two CDNs: `--compare` lists what isn't the same, and what it means for viewers.

```
Compared with  https://example.com/master.m3u8
  5 differences, and 1 check that finds something more or less often.
  - 426x240  removed
    Connections slower than 820 kbps have no quality that fits.
  - audio Español  removed
    No longer there for viewers to choose.
  ~ all qualities  Segment duration: 6 s → 4 s
  ~ 1920x1080  Bandwidth: 6.2 Mbps → 5.4 Mbps
  ~ audio English  Segment duration: 6 s → 4 s
  + ERROR    EXTINF_EXCEEDS_TARGET  new
```

- Qualities and languages are matched by what they are, so other file names, hosts and tokens make no difference.
- Compared are qualities, codecs, bitrates (from 5 % on), frame rates and HDR, audio, subtitles and captions, DRM systems and encryption, containers, segment durations and where segments start, ad breaks, and for live streams the window and how far one is behind the other.
- The findings of both are compared, too. The report itself is only about the first stream, and differences don't change the exit code. In JSON they are in `comparison`.
- Headers from `-H` go to the second stream only when it is on the same host.

[hls-ai-analyzer.com/compare](https://hls-ai-analyzer.com/compare) does the same in the browser, from addresses, files or pasted text.

### Check many streams

`--streams` takes a file with one URL or path per line, and a name behind it if you like. An M3U list of channels works, too.

```sh
java -jar hls-analyzer.jar --no-ai --streams channels.txt --html report.html
```

```
hls-analyzer 1.4.0  4 streams: 1 could not be loaded, 2 have errors, 1 is fine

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

### Look at the picture

```sh
java -jar hls-analyzer.jar --no-ai --content --segments 5 --sample spread -f html -o report.html https://example.com/master.m3u8
```

A stream can follow every rule and still show a black screen. `--content` decodes the checked segments with `ffmpeg` and looks at what viewers get:

- **Qualities that don't show the same thing.** The pictures of all qualities are compared at the same time. A quality that runs half a second or more ahead or behind, shows something else, or is black while the others aren't, is an error: viewers see it whenever the player changes the quality.
- **Loudness steps** of 3 LU or more between qualities, measured as in broadcasting (ITU-R BS.1770).
- **Black, frozen or silent** segments, and **broken data** that shows as blocks or clicks.

The HTML report has a picture of each checked segment, with the same time in the same column. A few segments say little about a long film, so use `--segments 5 --sample spread` or more. It takes a few seconds longer. Segments with DRM can't be decoded.

### Compare the qualities

```sh
java -jar hls-analyzer.jar --no-ai --quality --segments 4 --sample spread https://example.com/master.m3u8
```

Each quality costs storage and bandwidth. `--quality` measures what viewers get for it: it compares the picture of each quality with the best one that has the same codec, in the same segments, with `ffmpeg`.

```
Picture quality
  768x432 1.65 Mbps     h264      939 kbps     77.8
  960x540 3.00 Mbps     h264     1703 kbps     86.2  +8.3
  1280x720 4.50 Mbps    h264     2587 kbps     92.1  +5.9
  1280x720 6.75 Mbps    h264     3910 kbps     93.5  +1.4
  1920x1080 9.00 Mbps   h264     5241 kbps     96.7  +3.2
  1920x1080 11.70 Mbps  h264     6860 kbps     99.0  +2.3, best
```

- `QUALITY_NOT_BETTER`: a quality needs at least 15% more bandwidth than another one and looks no better.
- `QUALITY_GAIN_SMALL`: it needs at least 25% more than the one below and gains less than 3 points.
- The score is [VMAF](https://github.com/Netflix/vmaf), from 0 to 100, when your `ffmpeg` has libvmaf, as the one from Homebrew does. Those of Debian, Ubuntu, the Docker image and the GitHub Action don't. Then it is SSIM, which only finds qualities that are no better at all.
- It can't say how good the best quality is, because it doesn't have your source. HDR is left out, since the usual model of VMAF doesn't know it.
- It decodes all qualities, so a few segments take a minute or more.

### Watch a live stream

```sh
java -jar hls-analyzer.jar --no-ai --watch 5m https://example.com/live/master.m3u8
```

A live playlist can be correct each time you look and still go wrong from one load to the next. `--watch` loads all live playlists of the stream again and again, as a player would, and compares each answer with the one before. A fault appears the moment it happens, with the time:

```
· 13:14:49 WARNING STREAM_STALLED, 1280x720 3.00 Mbps: No new segment for 6s (more than 3 x the 2s target duration).
· 13:14:51 ERROR PLAYLIST_FALLS_BEHIND, 1280x720 3.00 Mbps: This playlist got 8 s of new media while 640x360 0.90 Mbps got 16 s. Playback stops when the player needs the rest.
· 13:15:09 ERROR SEGMENT_CHANGED, English (a): Segment with media sequence 415 changed between reloads (audio/415.ts -> audio/415-new.ts); published segments must not change.
```

- Up to 16 playlists are watched at the same time: video, audio and subtitles. So it shows when a single quality stops while the rest goes on, which somebody who watches another quality never sees.
- The report at the end has all findings once, how often each playlist was updated, and a history: when each problem began, and when a stall or failed reloads were over.
- `--events FILE` writes the same history as JSON lines while it happens, for a dashboard or an alert. With `--streams`, each line names its stream:

```json
{"time":"2026-12-22T13:15:20Z","severity":"WARNING","code":"STREAM_STALLED","playlist":"1280x720 3.00 Mbps","uri":"https://example.com/live/720p.m3u8","message":"New segments again after 37s.","over":true,"seconds":37.0}
```

- `--webhook URL` sends each warning and error to a chat or an alerting system when it begins, and again when it is over. Slack and Discord get a message, any other address the JSON above. `--webhook env:NAME` takes the address from an environment variable, because whoever has it can write to your channel. Tokens in stream addresses are always replaced.
- `--metrics FILE` writes numbers for [Prometheus](https://prometheus.io) after each reload: reloads and failures, new segments, the time of the last one, and whether a playlist is stalled. Its node exporter reads the file when the name ends in `.prom` (`--collector.textfile.directory`). [`examples/prometheus`](examples/prometheus) has a dashboard for Grafana (Dashboards, New, Import) and alert rules: a quality that stalls, can't be loaded or grows too slowly, reloads that fail, and a watch that has ended itself. Let one process watch all streams of a machine with `--streams`, because its node exporter can't read two such files.
- The exit code is the same as without `--watch`, so a scheduled job can watch a stream for a few minutes and fail when something is wrong.

[hls-ai-analyzer.com/live](https://hls-ai-analyzer.com/live) does the same in the browser and draws each quality as it arrives, when the server lets other sites read its playlists (CORS). It has an example stream to try.

### Simulate playback

```sh
java -jar hls-analyzer.jar --no-ai --simulate 3g,4g,train -f html -o report.html https://example.com/master.m3u8
```

On an office connection every stream plays well. `--simulate` plays it on others, without downloading it: the analyzer asks the server for the size of each segment in the first three minutes and lets a model of a player load them. The report says for each connection when the first picture comes, how often and how long playback stops, and how long each quality is on screen. The HTML report draws it.

```
Playback, simulated
  5 qualities from 246 kbps to 6.2 Mbps, starting with 1280x720. 180 s of the stream.
  3g (1.6 Mbps)  starts after 7.1s, no stalls, 844 kbps on average
                 848x480 94%, 320x184 6%
  4g (9.0 Mbps)  starts after 1.9s, no stalls, 4.9 Mbps on average
                 1920x1080 89%, 1280x720 11%
  train          starts after 1.9s, 2 stalls (11.0s), 766 kbps on average
                 1280x720 11%, 848x480 39%, 512x288 17%, 320x184 33%
```

| Connection | What it is |
|---|---|
| `3g`, `4g`, `wifi` | Steady, with 1.6, 9 and 30 Mbps. Round numbers for what people often have, not measurements. |
| `train`, `elevator` | They change. The train goes through a tunnel, and in the elevator there is nothing for 25 seconds. |
| `5mbps`, `800kbps/100ms` | Your own speed, with a latency if you like. |
| `5mbps*30s+0*10s` | 30 seconds with 5 Mbps and 10 seconds without a connection, again and again. |

Three checks come from it. `PLAYBACK_STALLS` is a warning: on a steady connection that is faster than the lowest quality declares, playback must not stop. It usually means that an encoder has no limit in difficult scenes. `STARTUP_SLOW` and `CONNECTION_TOO_SLOW` are hints. Connections that change say nothing about the stream, so they give numbers and no findings.

The player is a model. It starts with the first variant, keeps 30 seconds in the buffer, picks the highest quality that fits and gives up on a segment that would come too late. Real players decide in their own ways, so take the numbers as an estimate. They are the same each time, which makes them useful for comparing two encodings. [hls-ai-analyzer.com/simulate](https://hls-ai-analyzer.com/simulate) does the same in the browser, and there you can draw the connection.

### Recordings of a player

A stream can be fine now and still have failed for a viewer an hour ago. Browsers save what a page loaded as a HAR file, and the analyzer checks that:

```sh
java -jar hls-analyzer.jar --no-ai --redact session.har
```

1. Open the developer tools on the *Network* tab, then load the page and play until the problem shows.
2. Export the list as a HAR file. Chrome, Edge, Firefox and Safari can all do that, and so can proxies such as Charles or mitmproxy.

Nothing is requested from the network. The report covers the playlists and segments in the recording, and all reloads of live playlists with their real times. It lists failed requests, segments that arrived too slowly, and which quality the player loaded when. Without the content of the segments (browsers drop it when there is much), the media checks are skipped and the rest still works.

No page at hand? The [player on the website](https://hls-ai-analyzer.com/player) plays any stream that allows it (hls.js), shows each request and saves the session as a HAR file. Nothing is uploaded.

When a page plays several streams, such as an ad first, the one with the most requests is checked. `--stream TEXT` chooses the one with `TEXT` in its URL.

> A HAR file can contain cookies and tokens of the person who recorded it. Handle it like a password. `--redact` keeps the ones it recognizes out of the report.

### With DRM

Streams with FairPlay, Widevine or PlayReady need no extra option, and no key or license either. Only the samples are encrypted. Everything around them stays readable, so the analyzer

- reads what the playlist gives each system, a Widevine `pssh` box or a PlayReady header, and finds systems that ask for different keys,
- compares that with the segments: the key ID, the scheme (`cbcs` or `cenc`), and whether they are encrypted at all,
- still checks duration, bitrate, codecs, resolution and key frames.

A clear beginning before the encrypted part is recognized and isn't a mistake. Whether a license server answers is something only a player with a license can tell. To read a single key tag or a `pssh` box, use the [page on the website](https://hls-ai-analyzer.com/drm). It works in the browser and uploads nothing.

### Inside the segments

A playlist can be correct while the files it names are broken. The analyzer reads the structure of each downloaded segment itself, so this works without FFmpeg:

- **Fragmented MP4**: boxes that are cut off, segments without `moof` or `tfdt`, tracks that the initialization section doesn't describe, samples that point outside the file, missing parameter sets of H.264 and HEVC, gaps of a few milliseconds between segments, and encrypted samples without their initialization vectors.
- **CMAF**, when the initialization section has the brand `cmfc` or `cmf2`: one track in each file, the order of the boxes, edit lists, key frames at the start, encryption schemes, and segments that start at the same time in every quality.
- **MPEG-TS**: packets that are lost, damaged or scrambled, tables with a wrong checksum, several programs, timestamps that go back, and streams that are announced and missing, or there and not announced.
- **Packed audio** (AAC, MP3, AC-3): the timestamp that each segment must begin with, and broken AAC frames.

If your files should be CMAF and don't have the brand yet, ask for it:

```sh
hls-analyzer --profile cmaf --segments 3 https://example.com/master.m3u8
```

The CMAF rules are about structure. The media profiles, with their limits for codecs, sizes and frame rates, aren't checked. The report names the format of each segment in `container`.

### For Apple devices

```sh
hls-analyzer --profile apple https://example.com/master.m3u8
```

A stream can follow the RFC and still play badly on an iPhone or an Apple TV. Apple describes what it expects in its [HLS authoring specification](https://developer.apple.com/streaming/hls-authoring-specification-for-apple-devices.html). With `--profile apple`, the analyzer checks the rules in it that can be checked from outside, on top of everything else. What Apple requires is an error, what it recommends is a warning, and each finding has the number of the rule.

- It measures key frames, audio tracks and channels in the downloaded segments, so `--segments 3 --sample spread` finds more than the default.
- When the segments are byte ranges, their sizes are in the playlist. Then the average and the peak bitrate of the whole stream are compared with `AVERAGE-BANDWIDTH` and `BANDWIDTH`, without downloading it.
- One extra request finds out whether the server compresses playlists.
- `--ignore APPLE_CAPTIONS_MISSING,APPLE_CELLULAR_VARIANT_MISSING` leaves out rules that don't apply to you.

The check doesn't replace Apple's own tools or a test on a device, and it isn't connected with Apple.

### In an AI assistant

With `--mcp`, the analyzer is an [MCP](https://modelcontextprotocol.io) server on stdin and stdout, so assistants such as Claude, Cursor or VS Code can call it. No API key is needed. In Claude Code:

```sh
claude mcp add hls -- java -jar /path/to/hls-analyzer.jar --mcp
```

Other assistants take the same command in their list of servers:

```json
{ "mcpServers": { "hls": { "command": "java", "args": ["-jar", "/path/to/hls-analyzer.jar", "--mcp"] } } }
```

Three tools: `analyze_stream` (a URL, a local path or a recording, also with `watch_seconds` for live streams and `profile` for Apple devices or CMAF), `explain_check` and `list_checks`. They only read. Since the assistant picks the URL, reports are always redacted, a file that isn't a playlist is never quoted, and the addresses where cloud servers keep credentials (link-local and two others) are refused, also when a playlist or a redirect leads there. Local files and your own network can be reached, as from the command line.

### In the browser and in JavaScript

[hls-ai-analyzer.com/check](https://hls-ai-analyzer.com/check) checks the playlists of a stream without an installation. Give it an address, a text or files. You can edit a playlist there and see what changes. Everything stays in your browser.

The checks behind it are a JavaScript module, compiled from the same Java classes. Each release has it as `hls-checker.js`, for your own pages and tools:

```js
import { check } from "./hls-checker.js";
const { findings } = check([{ url, text }]);
```

`fix()`, `compare()`, `drm()` and `watch()` are in it as well. It sees only the text of playlists. Segments, keys and servers need the command line. [web/README.md](web/README.md) has the details.

### Options

| Option | Description |
|---|---|
| `URL` | Playlist URL (`http`, `https`, `file:`), a local path, or a [recording](#recordings-of-a-player) (`.har`). |
| `-f, --format text\|json\|markdown\|html\|sarif\|junit` | Output format (default `text`). |
| `-o, --output FILE` | Write the report to a file instead of stdout. |
| `--json FILE` | Also write the full JSON report to a file, whatever `--format` is. |
| `--html FILE` | Also write a self-contained HTML report: one page, no scripts, loads nothing. |
| `--sarif FILE` | Also write a SARIF 2.1.0 report, for [GitHub code scanning](#in-ci) and other dashboards. |
| `--junit FILE` | Also write JUnit XML, which GitLab, Jenkins, Azure DevOps and others show as test results. Findings at or above `--fail-on` are failed tests. |
| `--ignore CODE` | Leave findings with this code out of the report, the AI review and the exit code. Repeatable and comma-separated; `SEC_*` ignores every code that starts with `SEC_`. The report notes what was ignored. |
| `--fix DIR` | Write corrected copies of the playlists to this folder, where a mistake has only one sensible correction, [see above](#correct-what-is-obvious). |
| `--streams FILE` | Check all streams of a list and write one report, [see above](#check-many-streams). `-` reads the list from stdin. |
| `--compare URL` | Also list what is different from this stream, [see above](#compare-two-streams). |
| `--quality` | Also compare the picture of each quality with the best one, [see above](#compare-the-qualities). Needs `ffmpeg`. |
| `--content` | Also decode the checked segments and look at picture and sound, [see above](#look-at-the-picture). Needs `ffmpeg`. |
| `--baseline FILE` | Report only what's new since an earlier JSON report, [see below](#only-new-findings). |
| `-H, --header 'NAME: VALUE'` | Send a header, such as `Authorization` or `Cookie`, to the host of the URL. Other hosts in the playlist don't get it. Repeatable. The environment variable `HLS_HEADERS` (one header per line) does the same without showing the value in the process list. |
| `--mcp` | Run as a server for [AI assistants](#in-an-ai-assistant). Takes no URL. |
| `--list-checks` | List every check and exit. |
| `--explain CODE` | Describe one check, with an example if it has one, and exit. |
| `--redact` | Replace tokens, signatures and passwords in URLs with `REDACTED` in every report. They are recognized by their names and formats, so a token that is just a part of the path stays. |
| `--no-ai` | Skip the AI review; deterministic checks only. |
| `--ai-provider NAME` | Who does the AI review: `openai`, `anthropic` (Claude), `gemini` or `ollama` (local). Default: the first with an API key. |
| `--model MODEL` | Model for the AI review (defaults [below](#configuration)). |
| `--variants all\|first\|none` | Which media playlists of a master playlist to check (default `all`). |
| `--segments N` | Segments to download and probe per media playlist; `0` disables (default `1`). |
| `--interstitials N` | Interstitials (scheduled ads) to load; the first N of a recording, the last N of a live playlist. This sends requests to the ad server; `0` sends none (default `3`). |
| `--sample first\|spread` | Probe the first N segments, or N spread from first to last (default `first`). |
| `-j, --jobs N` | Media playlists to check in parallel, 1–32 (default `4`). |
| `--profile NAME` | `apple` also checks Apple's HLS authoring specification, [see above](#for-apple-devices). `cmaf` checks all fragmented MP4 against CMAF, even without its brand, [see above](#inside-the-segments) (default `none`). |
| `--stream TEXT` | With a recording that has several streams: check the one with `TEXT` in its URL. |
| `--simulate CONNECTIONS` | Also [simulate playback](#simulate-playback) on these connections, e.g. `3g,4g,train,5mbps/100ms`. |
| `--watch DURATION` | Also [watch a live stream](#watch-a-live-stream) for e.g. `90s` or `5m`. |
| `--events FILE` | With `--watch`: write what happens to `FILE` while it does, one JSON object per line. Adds to a file that exists. |
| `--metrics FILE` | With `--watch`: write numbers about the playlists to `FILE` after each reload, in the text format of Prometheus. |
| `--webhook URL` | With `--watch`: send warnings and errors to `URL` when they begin and when they are over. `env:NAME` takes it from an environment variable. |
| `--fail-on error\|warning\|info` | Exit with code 1 when a finding is at least this severe (default `error`). |
| `--timeout SECONDS` | How long to wait for an answer, and for more data once it has begun (default `15`). A response may take 10 times as long in all. |
| `--config FILE` | Properties file with AI settings. |
| `--ffprobe PATH` | `ffprobe` executable (default `ffprobe`). |
| `-q, --quiet` | No progress output on stderr. |

### Exit codes

| Code | Meaning |
|---|---|
| `0` | No findings at or above `--fail-on`. |
| `1` | Findings at or above `--fail-on`. |
| `2` | Invalid usage or configuration. |
| `3` | The playlist, or one of `--streams`, could not be fetched. Findings in the others have priority: then it is `1`. |
| `4` | Unexpected error. |

### In CI

As a GitHub Action (it installs FFmpeg if needed and writes the report to the job summary):

```yaml
- uses: serrss/hls-ai-analyzer@v1
  id: hls
  with:
    url: out/master.m3u8          # or an https:// URL
    fail-on: warning
    args: --sample spread --segments 3
    # optional AI review, with any one of:
    # openai-api-key: ${{ secrets.OPENAI_API_KEY }}
    # anthropic-api-key: ${{ secrets.ANTHROPIC_API_KEY }}
    # gemini-api-key: ${{ secrets.GEMINI_API_KEY }}
- run: echo "HLS status ${{ steps.hls.outputs.status }}, report at ${{ steps.hls.outputs.report }}"
  if: always()
```

To check many streams in one job, give the action a list in place of `url`, or the name of a file with one:

```yaml
- uses: serrss/hls-ai-analyzer@v1
  with:
    streams: |
      https://example.com/news/master.m3u8    News
      https://example.com/sports/master.m3u8  Sports
```

[Build your command](https://hls-ai-analyzer.com/command) puts a whole workflow together for GitHub or GitLab, with a schedule, a token and the report as an artifact.

With a release tag, the action runs the released jar after checking its checksum and [build attestation](https://docs.github.com/en/actions/concepts/security/artifact-attestations). Pinned to a commit, it builds that commit from source.

Or with the jar directly:

```yaml
- run: java -jar hls-analyzer.jar --no-ai --fail-on warning -f markdown -o hls-report.md --json hls-report.json out/master.m3u8
- run: cat hls-report.md >> "$GITHUB_STEP_SUMMARY"
  if: always()
```

To see findings on the lines of your playlists in pull requests, upload the SARIF report to GitHub code scanning (the job needs `permissions: security-events: write`). This works for playlists that are files in the repository:

```yaml
- uses: github/codeql-action/upload-sarif@v3
  if: always() && steps.hls.outputs.sarif
  with:
    sarif_file: ${{ steps.hls.outputs.sarif }}
```

In GitLab CI, the JUnit report puts the findings into the merge request:

```yaml
hls:
  image: eclipse-temurin:17-jre
  script:
    - curl -sSLO https://github.com/serrss/hls-ai-analyzer/releases/latest/download/hls-analyzer.jar
    - java -jar hls-analyzer.jar --no-ai --fail-on warning --junit hls.xml out/master.m3u8
  artifacts:
    when: always
    reports:
      junit: hls.xml
```

#### Only new findings

An existing stream often has findings nobody will fix today. Save a report once and compare later runs with it:

```sh
java -jar hls-analyzer.jar --no-ai --json baseline.json out/master.m3u8
java -jar hls-analyzer.jar --no-ai --baseline baseline.json --fail-on warning out/master.m3u8
```

The second run reports, and fails on, only what wasn't there before. A finding is known when the same check already reported the same playlist or segment, so moved lines and new tokens don't matter. Local files are compared by their path relative to the playlist, so a baseline also works in another checkout. Make the baseline without `--baseline`: a report leaves out what it compared away.

#### Streams behind a login

```yaml
- uses: serrss/hls-ai-analyzer@v1
  with:
    url: https://example.com/live/master.m3u8
    headers: "Authorization: Bearer ${{ secrets.STREAM_TOKEN }}"
```

Other hosts in the playlist don't get the header, and the report names it without its value. With the jar, set `HLS_HEADERS` instead of `--header` to keep the value out of logs and the process list.

`-f json` (or `--json FILE` next to any other format) gives the full report (findings, playlists, probe results) for scripts.

---

## AI review

The AI review works with four providers:

| Provider | Key | Default model | Where the data goes |
|---|---|---|---|
| OpenAI | `OPENAI_API_KEY` | `gpt-4.1-nano` | OpenAI, or any OpenAI-compatible server set as `OPENAI_BASE_URL` |
| Claude | `ANTHROPIC_API_KEY` | `claude-opus-5-5` | Anthropic |
| Gemini | `GEMINI_API_KEY` | `gemini-flash-latest` | Google |
| Ollama | none | set one with `--model` | nowhere: the model runs on your machine |

```sh
export ANTHROPIC_API_KEY=...
java -jar hls-analyzer.jar <url>                                       # Claude
java -jar hls-analyzer.jar --model claude-haiku-5-5 <url>              # a cheaper Claude model
java -jar hls-analyzer.jar --ai-provider ollama --model qwen3 <url>    # local, no key
```

Each point of the review names the findings it is based on. The analyzer holds the model to them: a severity comes from the checks, a code that no check reported is dropped, and what no check confirms is marked as an observation. Errors that the review leaves out are listed. A stream without findings isn't sent at all, because models asked about it tend to make problems up ([measured](evaluation/README.md#the-ai-review)).

The analyzer sends the findings, short playlist excerpts (the first 80 lines of the master and 40 of one variant) and the ffprobe results to the model, and prints a prioritized review with a fix per issue. The answer is constrained to a JSON schema. Without a key, the review is skipped with a note; use `--no-ai` to skip it explicitly.

> The playlist URL, excerpts and findings are sent to the provider. Tokens, signatures and passwords in URLs are replaced with `REDACTED` first. For streams you can't share, use `--no-ai` or a local model.

### Configuration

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
java -jar hls-analyzer.jar --config my-ai.properties <url>
```

### Safety with untrusted streams

The analyzer is meant to be pointed at streams you don't control, so it treats playlists as hostile input:

- `file:` URIs are only followed when the input itself is a local file, so a remote playlist can't make it read local files.
- When the input is a public URL, it won't fetch private, loopback or link-local addresses (including cloud metadata endpoints), on any redirect hop.
- A response that isn't an HLS playlist is reported, and nothing from its body is followed, printed or sent to the AI.
- Playlist text is sent to the AI as data, with an instruction not to follow anything written in it, and the model's answer is only ever printed. It can't change findings, the status or the exit code.
- Long or repetitive input takes time in proportion to its size, and at most 500 media playlists of one master playlist are fetched.
- Control characters from playlists, servers or the model are escaped in text, Markdown and HTML output. The HTML report has no scripts and a Content-Security-Policy that blocks them.
- A `config.properties` in the current directory is **not** loaded automatically, and the AI base URL must use `https` (plain `http` only for `localhost`), so a checkout can't redirect your API key.

---

## Development

```sh
mvn verify            # build and run the tests (ffprobe-based tests are skipped if it's missing)
```

| Package | Responsibility |
|---|---|
| `playlist` | RFC 8216 parser: attribute lists, segments, variants, renditions, line numbers |
| `validate` | Deterministic playlist rules (`PlaylistValidator`), the list of checks, `--ignore` |
| `fetch` | HTTP and local-file fetching with timeouts and size limits |
| `probe` | `ffprobe` runner and segment checks |
| `analysis` | Orchestrates a run across all playlists; the report model |
| `watch` | Live streams: what changes from load to load, and between playlists |
| `play` | Simulated playback: connections, the qualities to choose from, and the model of a player |
| `ai` | AI review with structured output: one prompt, a client per provider |
| `security` | Passive security checks; recognizing and hiding credentials in URLs |
| `report` | Text, JSON, Markdown, HTML, SARIF and JUnit output |
| `cli` | Command line |

[`web/`](web/README.md) compiles the checks to a JavaScript module. Code in `playlist` and `validate` runs there too, and a test compares both. The source of [hls-ai-analyzer.com](https://hls-ai-analyzer.com) is in [`site/`](site/README.md). [`evaluation/`](evaluation/README.md) has what the analyzer finds in 41 public test streams, and the script to measure it again.

---

## License

This project is licensed under **Apache License 2.0**.  
See [LICENSE](https://opensource.org/licenses/Apache-2.0) for details.

---

## Contributing

Found a security problem? See [SECURITY.md](SECURITY.md).

Bug reports, wrong findings and pull requests are welcome. [CONTRIBUTING.md](CONTRIBUTING.md) says what helps, how to build and test, and what a new check needs.

---

## 📬 Contact

**Author:** Serhii Romanov  
**GitHub:** [serrss](https://github.com/serrss)  
Questions and bug reports: [open an issue](https://github.com/serrss/hls-ai-analyzer/issues).
