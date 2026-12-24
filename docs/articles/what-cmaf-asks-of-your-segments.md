<!-- {"date": "2026-12-24", "about": "One set of files for HLS and DASH works only when the segments follow CMAF. What it asks for beyond fragmented MP4, where FFmpeg's CMAF option stops short, and how to look inside a segment."} -->

# What CMAF asks of your segments

HLS and DASH can share their video files. Each has its own kind of playlist, and both can point to the same segments, so a CDN stores and caches them once. The format for this is CMAF, the Common Media Application Format, ISO/IEC 23000-19.

CMAF segments are fragmented MP4, but not every fragmented MP4 is CMAF. The playlist looks the same in both cases, so the difference only shows inside the files.

## What it asks for

- **One track in each file.** Audio and video are apart, so that a player can combine any quality with any language.
- **A name.** The `ftyp` box at the start of the initialization section lists the brand `cmfc` or `cmf2`.
- **A key frame at the start of each video segment,** marked as one in the container.
- **The same cuts in every quality.** Segments that belong together start at the same time, so a player can switch between them.
- **A plain start.** An edit list, which moves a track in time, has at most one entry. The brand `cmf2` allows none for video.

## FFmpeg writes fragmented MP4

With `-hls_segment_type fmp4`, FFmpeg writes segments that play in HLS. They don't claim to be CMAF. The option `--profile cmaf` measures them against it anyway:

```sh
ffmpeg -i film.mp4 -an -c:v libx264 -g 50 -hls_time 2 \
  -hls_playlist_type vod -hls_segment_type fmp4 video.m3u8

java -jar hls-analyzer.jar --no-ai --segments 4 --profile cmaf video.m3u8
```

```text
Findings
  WARNING  CMAF_BRAND_MISSING  init.mp4
           The initialization section doesn't say that it is CMAF: 'ftyp' has
           neither the brand 'cmfc' nor 'cmf2', but iso5, iso6, mp41. (ISO/IEC
           23000-19 §7.2)
  WARNING  CMAF_EDIT_LIST_INVALID  init.mp4
           The edit list of the video isn't one of CMAF: it has 2 entries, and
           only one is allowed. Players may shift this track against the others.
           (ISO/IEC 23000-19 §7.5.13)

Result: WARN — 0 error(s), 2 warning(s), 0 info
```

The second finding is about time. H.264 stores pictures in another order than it shows them, so the first picture isn't shown at zero. FFmpeg balances that with an edit list of two entries, and CMAF allows one.

## The CMAF option isn't enough

FFmpeg has a flag for CMAF. In version 7.1, it adds the brand and leaves the edit list with its two entries. Now the file says that it is CMAF, so the analyzer reports it without being asked:

```text
-hls_segment_options movflags=+cmaf+negative_cts_offsets
```

```text
Findings
  WARNING  CMAF_EDIT_LIST_INVALID  init.mp4
           The edit list of the video isn't one of CMAF: it has 2 entries, and
           only one is allowed. Players may shift this track against the others.
           (ISO/IEC 23000-19 §7.5.13)

Result: WARN — 0 error(s), 1 warning(s), 0 info
```

With `negative_cts_offsets`, the first picture is already at zero, so the edit list has nothing left to do. A third option leaves it out, and then nothing is reported:

```text
-hls_segment_options movflags=+cmaf+negative_cts_offsets:use_editlist=0
```

Audio is different. An AAC encoder adds a little silence at the start, and an edit list with one entry is how a file says how much of it to skip.

## When a segment is cut off

Some mistakes have nothing to do with CMAF. An upload that stops early leaves a file that begins correctly. The server delivers it with status 200, and the playlist can't show that anything is missing. The boxes inside can, because each one says how long it is. This is the same stream with the last third of one segment gone:

```text
Findings
  ERROR    FMP4_BOX_BROKEN  video2.m4s
           The segment is broken or cut off: the 'mdat' box at byte 584 says
           that it has 184481 bytes, but there are only 122792. (ISO/IEC
           14496-12 §4.2)
  WARNING  SEGMENT_DURATION_MISMATCH  video2.m4s
           EXTINF says 2.000s but the media lasts 1.320s. (RFC 8216 §4.3.2.1)

Result: FAIL — 1 error(s), 1 warning(s), 0 info
```

## Look for yourself

The first bytes of the initialization section are readable. The brands come right after `ftyp`:

```text
$ xxd -l 32 init.mp4
00000000: 0000 001c 6674 7970 6973 6f36 0000 0200  ....ftypiso6....
00000010: 6973 6f36 636d 6663 6d70 3431 0000 031f  iso6cmfcmp41....
```

FFprobe lists the boxes with `-v trace`. Look for `elst`, and for `moof` and `mdat` in the segments:

```sh
ffprobe -v trace init.mp4 2>&1 | grep -E "type:'|edit_count"
```

## What this can't tell you

- **Whether a file is certified CMAF.** The analyzer checks the structure that decides about playback. It doesn't check the media profiles, which set limits for codecs, sizes and frame rates.
- **Whether your DASH manifest is right.** It reads HLS playlists and the files they name.
- **That you need CMAF.** Fragmented MP4 without the brand is allowed in HLS. If nobody plays your stream with DASH, the first two findings here change nothing for viewers.

All rules are in the [list of checks](https://hls-ai-analyzer.com/checks#cmaf), each with its clause of the standard.
