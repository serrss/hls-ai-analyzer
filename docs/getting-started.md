# Getting started

You need the address of a stream, or its files. The analyzer reads the playlists, downloads a few segments, and lists what is wrong, where it is, and which section of the specification says so.

To try it without installing anything, [check a playlist in the browser](https://hls-ai-analyzer.com/check).

Is HLS new to you? [How to read an HLS playlist](articles/how-to-read-a-playlist.md) explains the files line by line.

## Install it

| | |
|---|---|
| **Homebrew** (macOS, Linux) | `brew install serrss/tap/hls-analyzer` |
| **Docker** | `docker pull ghcr.io/serrss/hls-ai-analyzer:1` |
| **Jar** (Java 17 or newer) | `curl -LO https://github.com/serrss/hls-ai-analyzer/releases/latest/download/hls-analyzer.jar` |
| **GitHub Actions** | `uses: serrss/hls-ai-analyzer@v1`, see [In CI](ci.md) |

Homebrew and Docker bring FFmpeg along. With the jar, install it yourself (`brew install ffmpeg` or `sudo apt install ffmpeg`). Without FFmpeg, segments are still downloaded and their structure is checked, but not their codecs, picture size and exact duration.

These pages write `hls-analyzer`. With the jar, that is `java -jar hls-analyzer.jar`. With Docker, it is `docker run --rm ghcr.io/serrss/hls-ai-analyzer:1`.

## Check a stream

```sh
hls-analyzer --no-ai https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
```

```text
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

Local files work the same way: `hls-analyzer --no-ai ./out/master.m3u8` also checks the segments next to it. With Docker, share the folder first:

```sh
docker run --rm -v "$PWD:/data:ro" ghcr.io/serrss/hls-ai-analyzer:1 --no-ai /data/out/master.m3u8
```

`--no-ai` leaves out the [AI review](ai-review.md), which needs a key or a local model. All checks work without it.

## Read the result

Each finding has a severity, a code, the file and line it is about, and the section of the specification:

| Severity | What it means |
|---|---|
| `ERROR` | A rule is broken. Some players refuse the stream, stop, or show something wrong. |
| `WARNING` | It works in many players, but the specification advises against it, or something doesn't fit together. |
| `INFO` | Good to know. Nothing has to change. |

The result is `FAIL` with an error, `WARN` with a warning and `OK` with neither. A code such as `EXTINF_EXCEEDS_TARGET` never changes its meaning, so you can search for it. The analyzer explains each one, most of them with an example:

```text
$ hls-analyzer --explain EXTINF_EXCEEDS_TARGET
EXTINF_EXCEEDS_TARGET  ERROR  RFC 8216 §4.3.3.1
A segment is longer than EXT-X-TARGETDURATION. Each EXTINF, rounded to the nearest integer, must be at most the target duration.
--fix DIR can correct this where only one correction makes sense.

    #EXTM3U
    #EXT-X-VERSION:3
  - #EXT-X-TARGETDURATION:6
  + #EXT-X-TARGETDURATION:8
    #EXTINF:6.006,
    1.ts
    #EXTINF:8.342,
    2.ts
    #EXT-X-ENDLIST
```

The website has [the same for all checks](https://hls-ai-analyzer.com/checks).

## Where to go next

| You want to | Add this |
|---|---|
| look at more than one segment of each playlist | `--segments 3 --sample spread`, see [Segments and CMAF](segments.md) |
| see whether all qualities show the same picture | `--content`, see [Segments and CMAF](segments.md#look-at-picture-and-sound) |
| get corrected copies of the playlists | `--fix DIR`, see [Compare and correct](compare-and-correct.md) |
| know what to change in FFmpeg or another packager | nothing, or `--packager NAME` when it isn't recognized, see [What to change in the packager](packagers.md) |
| know on which players and TVs it plays | `--players all`, see [Where a stream plays](players.md) |
| know how it plays on a slow connection | `--simulate 3g,4g,train`, see [Slow connections](playback.md) |
| check a live stream for some minutes | `--watch 5m`, see [Live streams](live.md) |
| check a whole list of channels | `--streams FILE`, see [Many streams](many-streams.md) |
| fail a build when something breaks | an exit code, see [In CI](ci.md) |
| send somebody a report | `--html report.html`, see [Reports](reports.md) |

[Build your command](https://hls-ai-analyzer.com/command) puts the right options together from a few questions.
