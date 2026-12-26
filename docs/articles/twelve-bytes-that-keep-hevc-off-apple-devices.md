<!-- {"date": "2026-12-26", "about": "HEVC streams from many versions of FFmpeg play in Chrome and don't open in Safari. The reason is one empty box. How to see it, and how to repair the files without encoding again."} -->
# Twelve bytes that keep HEVC off Apple devices

This command makes a short HLS stream in HEVC. It even has the `-tag:v hvc1` that Apple devices ask for:

```sh
ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=25 \
  -f lavfi -i sine=frequency=440 -t 6 \
  -c:v libx265 -tag:v hvc1 -pix_fmt yuv420p -c:a aac \
  -f hls -hls_time 2 -hls_playlist_type vod -hls_segment_type fmp4 hevc.m3u8
```

With FFmpeg 7.1.1, the result plays in Chrome with hls.js. On the same Mac, Safari and apps don't open it:

| Player | What it says |
|---|---|
| Chrome with hls.js 1.7.5 | plays |
| Safari, `<video>` element | error code 3, "Media failed to decode" |
| Safari with hls.js 1.7.5 | `mediaSourceRequiresReset` |
| AVPlayer on macOS 26.5 | "Cannot Open", "This media may be damaged." |

None of them says what is damaged. It isn't the video: in a normal MP4 file, AVPlayer shows the same pictures.

## An empty table

In fragmented MP4, `init.mp4` describes the tracks, and the segments have the pictures and the sound. One place in `init.mp4` is odd:

```sh
xxd init.mp4 | grep -A1 -B1 sdtp
```

```text
00000bd0: 0000 1073 7474 7300 0000 0000 0000 0000  ...stts.........
00000be0: 0000 0c73 6474 7000 0000 0000 0000 1073  ...sdtp........s
00000bf0: 7473 6300 0000 0000 0000 0000 0000 1473  tsc............s
```

An MP4 file consists of boxes, each with its length and its name. The one in the middle is 12 bytes long (`0c`) and is called `sdtp`. In a normal file, it says for each picture whether others depend on it, so that a player that falls behind knows what it can skip. x265 marks these pictures, and FFmpeg writes the table.

Here, the table has no entries. The pictures are in the segments, so there is nothing to list. The boxes around it, `stts` and `stsc`, are just as empty, but they have to be there. `sdtp` doesn't, and Apple's player gives up when it finds one without entries.

A test needs no encoder. Players skip a box with the name `free`, and that name is as long as the other:

```sh
perl -pi -e 's/sdtp/free/g' init.mp4
```

Four bytes are different now, and Safari and AVPlayer play the stream. The other way around, it works as well: an H.264 stream that plays stops opening as soon as its `init.mp4` gets an empty `sdtp` box. With one entry in it, or with an empty `stss` or `ctts` box in its place, the stream plays.

## Which files have it

| Made with FFmpeg 7.1.1 | Empty `sdtp` box |
|---|---|
| `libx265` with its default settings | yes |
| `libx265` without B-frames (`bframes=0`) | no |
| MP4 with video from x265, packed with `-c copy` | yes |
| `libsvtav1` (AV1) | yes |
| `libx264` | no |
| `hevc_videotoolbox`, the encoder of the Mac | no |

FFmpeg [corrected this in July 2025](https://github.com/FFmpeg/FFmpeg/commit/4b6f6af384a76b8ca1cbb4fdde734ffaf111a934). Its note names Safari, QuickTime and AVFoundation, which is also what apps on iPhone, iPad and Apple TV play with. The tests here ran on a Mac. The correction is in 8.0, 7.1.6, 6.1.7, 5.1.11 and 4.4.9, and `ffmpeg -version` says which one you have. Streams that were made before keep the box until somebody repairs them.

## Repair what is there

The segments stay as they are, and nothing is encoded again. Only the initialization sections change, a few kilobytes for each quality. This lists the ones with the box, in a folder and all folders below it:

```sh
grep -rl sdtp --include='init*.mp4' .
```

And this repairs them:

```sh
find . -name 'init*.mp4' -exec perl -pi -e 's/sdtp/free/g' {} +
```

Try it with one stream first, and keep a copy. After the upload, the CDN has to forget the old files, or viewers go on getting them.

## Find it before viewers do

HLS AI Analyzer looks into the initialization sections of a stream:

```sh
hls-analyzer --no-ai hevc.m3u8
```

```text
Findings
  ERROR    FMP4_SDTP_EMPTY  init.mp4
           The initialization section has an 'sdtp' box without entries. Neither Safari nor an app on an Apple device opens the stream because of it. FFmpeg writes it for HEVC from x265; versions 8.0 and 7.1.6 have the fix. (AVPlayer, macOS 26.5)
```

[`--players`](../players.md) says the same about each player, and [in a CI job](../ci.md) it stops the release. That catches the next one as well: a server with an old FFmpeg is enough to bring the box back.
