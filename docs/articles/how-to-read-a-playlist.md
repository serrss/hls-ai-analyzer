<!-- {"date": "2026-12-24", "about": "An HLS stream is a few text files and many small pieces of video. What each line of a master and a media playlist says, what changes when a stream is live, and how to read one with curl."} -->

# How to read an HLS playlist

HTTP Live Streaming is about video, but a player reads text first. Open the address of a stream in a terminal, and you see a list of other addresses with notes between them. If you can read the notes, you can answer many questions without a player: which qualities there are, how long the stream is, whether it is live, and often why it doesn't play.

## Three kinds of lines

- A line that starts with `#EXT` is a **tag**. It says something about the stream, or about what follows.
- Any other line that starts with `#` is a comment, and players skip it.
- All the rest are **addresses**. One without `https://` belongs to the address of the playlist itself, as links on a web page do.

The first line is always `#EXTM3U`. If you see `<!DOCTYPE html>` there, the server sent a web page, and you have already found the problem.

## The master playlist

A stream starts with a list of its qualities. Newer texts call it the multivariant playlist:

```text
#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="sound",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="audio/en.m3u8"
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="sound",NAME="Deutsch",LANGUAGE="de",DEFAULT=NO,AUTOSELECT=YES,URI="audio/de.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=2400000,AVERAGE-BANDWIDTH=2000000,RESOLUTION=1280x720,FRAME-RATE=25.000,CODECS="avc1.4d401f,mp4a.40.2",AUDIO="sound"
720p.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=900000,AVERAGE-BANDWIDTH=750000,RESOLUTION=640x360,FRAME-RATE=25.000,CODECS="avc1.4d401e,mp4a.40.2",AUDIO="sound"
360p.m3u8
```

Each `EXT-X-STREAM-INF` describes the address on the next line:

- `BANDWIDTH` is the bitrate at its peak, in bits per second, with the sound. Players choose by this number. If it is too low, they take a quality that the connection can't carry.
- `RESOLUTION` and `FRAME-RATE` are the size of the picture and the number of pictures per second.
- `CODECS` says how video and sound are compressed. A device leaves out what it can't play, so a wrong value hides a good quality, or offers one that fails.
- `AUDIO="sound"` refers to the group with that name: here, two languages in playlists of their own.

## The media playlist

Behind each quality is a second list, with the pieces of the video. They are called segments, and most are 2 to 10 seconds long:

```text
#EXTM3U
#EXT-X-VERSION:3
#EXT-X-TARGETDURATION:6
#EXT-X-MEDIA-SEQUENCE:0
#EXT-X-PLAYLIST-TYPE:VOD
#EXTINF:6.000,
segment0.ts
#EXTINF:6.000,
segment1.ts
#EXTINF:3.200,
segment2.ts
#EXT-X-ENDLIST
```

- `EXTINF` is the length of the segment on the next line, in seconds. Add them up for the length of the stream: 15.2 seconds here.
- `EXT-X-TARGETDURATION` is the length that no segment may exceed, after rounding to whole seconds. Players plan with it.
- `EXT-X-MEDIA-SEQUENCE` is the number of the first segment in the list.
- `EXT-X-ENDLIST` says that nothing more will come. Without it, players take the stream for a live one.

## When it is live

A live playlist has no end. It is a window that moves over the stream:

```text
#EXTM3U
#EXT-X-VERSION:3
#EXT-X-TARGETDURATION:6
#EXT-X-MEDIA-SEQUENCE:1042
#EXTINF:6.000,
segment1042.ts
#EXTINF:6.000,
segment1043.ts
#EXTINF:6.000,
segment1044.ts
#EXTINF:6.000,
segment1045.ts
```

The player loads the same address again every few seconds. The next time, `segment1042.ts` is gone, `segment1046.ts` stands at the end, and the number has become 1043. From that number, the player knows where it was.

So the number has to go up by one for each segment that leaves the list. If it stands still, or falls back after an encoder restarts, players skip, repeat or stop. And if no new segment appears, they play what they have and then wait. [A live stream can stop while every request succeeds](when-a-live-stream-stops.md) shows how that looks.

## Lines you will meet

| Tag | What it says |
|---|---|
| `EXT-X-DISCONTINUITY` | What follows was encoded on its own, such as an ad. Formats and timestamps may change here |
| `EXT-X-MAP` | A file with the start that all segments after it need, as with fragmented MP4 |
| `EXT-X-KEY` | The segments that follow are encrypted, and this is where the key comes from |
| `EXT-X-PROGRAM-DATE-TIME` | The date and time at which the next segment begins |
| `EXT-X-DATERANGE` | Something with a date and a length: a program, an ad break |
| `EXT-X-BYTERANGE` | The segment is only a part of a larger file |
| `EXT-X-I-FRAME-STREAM-INF` | A playlist with key frames only, for the preview when somebody seeks |
| `EXT-X-PART`, `EXT-X-PRELOAD-HINT` | Low-Latency HLS: pieces of a segment that isn't finished yet |

## Read one yourself

The qualities of a public test stream, one line each:

```sh
curl -s https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8 \
  | awk -F'[:,]' '/^#EXT-X-STREAM-INF/ { b = r = "-"; for (i = 2; i <= NF; i++) { if ($i ~ /^BANDWIDTH=/) b = $i; if ($i ~ /^RESOLUTION=/) r = $i } print b, r }'
```

```text
BANDWIDTH=2149280 RESOLUTION=1280x720
BANDWIDTH=246440 RESOLUTION=320x184
BANDWIDTH=460560 RESOLUTION=512x288
BANDWIDTH=836280 RESOLUTION=848x480
BANDWIDTH=6221600 RESOLUTION=1920x1080
```

How many segments one of them has, how long they are together, and how long the longest is:

```sh
curl -s https://test-streams.mux.dev/x36xhzz/url_0/193039199_mp4_h264_aac_hd_7.m3u8 \
  | awk -F'[:,]' '/^#EXTINF/ { n++; s += $2; if ($2 > m) m = $2 } END { print n " segments, " s " s, longest " m " s" }'
```

```text
64 segments, 634.584 s, longest 10.050 s
```

That is enough for a first look. For the rules between the lines, of which there are hundreds, [paste the playlist here](https://hls-ai-analyzer.com/check): your browser checks it against [RFC 8216](https://datatracker.ietf.org/doc/html/rfc8216) and shows each mistake at its line.
