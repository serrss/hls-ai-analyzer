<!-- {"date": "2026-12-24", "about": "Many players begin with the first quality in the playlist, before they know how fast the connection is. What that choice costs on 3G, 4G and Wi-Fi, measured for five qualities and four segment lengths."} -->

# Which quality should come first?

A master playlist lists the same video in several qualities. The order looks like a detail, and packagers often write whatever order the encoder was given. But a player has to begin with one of them before it knows how fast the connection is, and many take the first in the list. That decides how long the viewer waits for a picture.

## Who takes the first one

Apple's [authoring specification](https://developer.apple.com/streaming/hls-authoring-specification-for-apple-devices.html) recommends to list the variant with about 2000 kbit/s first. hls.js starts with the first one unless you tell it otherwise. Its [documentation](https://github.com/video-dev/hls.js/blob/master/docs/API.md#testbandwidth) says that `startLevel = -1` makes it load a piece of the lowest quality first, to measure the connection. Without that, it takes the first level of the playlist.

## What it costs

To see how much the order matters, take one stream and change nothing else. This public test stream has five qualities from 0.25 to 6.2 Mbps and segments of about ten seconds. Each row puts another quality first. The numbers are the seconds until the first picture, simulated with the real sizes of the segments:

| First in the list | 0.8 Mbps | 3G, 1.6 Mbps | 4G, 9 Mbps | Wi-Fi, 30 Mbps |
|---|---:|---:|---:|---:|
| 320x184, 0.25 Mbps | 2.8 | 1.7 | 0.4 | 0.2 |
| 512x288, 0.46 Mbps | 5.8 | 3.2 | 0.7 | 0.3 |
| 848x480, 0.84 Mbps | 7.9 | 4.9 | 1.0 | 0.3 |
| 1280x720, 2.1 Mbps | 7.9 | 7.1 | 1.9 | 0.6 |
| 1920x1080, 6.2 Mbps | 7.9 | 7.1 | 4.9 | 1.5 |

On Wi-Fi hardly anybody notices. On 4G, the best quality in first place costs four and a half seconds more than the smallest. On a slow connection, the wait is so long that the simulated player gives up on the segment and loads the smallest quality after all. That is why the last rows are equal there: the time before was wasted.

## What the viewer gets for the wait

Almost nothing. The player looks at the connection again after the first segment and changes the quality. On 4G, all five orders end up with 4.8 to 5.0 Mbps on average over three minutes. The whole difference is one segment: ten seconds in a small picture at the start, or a few seconds of waiting.

So the first place is a question of taste within limits. The smallest quality starts fastest and looks poor for one segment. For this stream, 848x480 is a good middle: one second on 4G, and a picture that is good enough for ten seconds. The 2000 kbit/s that Apple recommends would be 1280x720 here.

## Shorter segments help as much

A player can't show a segment before it has enough of it, and the simulated one waits for all of it. So the length of the segments counts as much as the bitrate. Here is one encoding with 1280x720 at 2.9 Mbps in first place, cut four times from the same file:

| Segment length | 3G, 1.6 Mbps | 4G, 9 Mbps | Wi-Fi, 30 Mbps |
|---|---:|---:|---:|
| 2 s | 2.8 | 0.7 | 0.3 |
| 4 s | 5.0 | 1.3 | 0.5 |
| 6 s | 7.3 | 1.9 | 0.6 |
| 10 s | 11.6 | 3.2 | 1.0 |

Short segments have a price: more requests, and a key frame at the start of each, which costs bitrate. Apple recommends six seconds. With ten, moving a smaller quality to the front matters most.

## Try it with your stream

```sh
hls-analyzer --no-ai --simulate 3g,4g,wifi https://example.com/master.m3u8
```

The report has the time to the first picture for each connection. When another first quality would save at least two seconds, it says which one:

```text
INFO     STARTUP_SLOW  master.m3u8
         With 9.0 Mbps, the first picture takes 4.9s, because the first variant in the playlist needs 6.2 Mbps.
         If 1280x720 (2.1 Mbps) came first, it would take 1.9s. Many players start with the first one.
```

[The same in the browser](https://hls-ai-analyzer.com/simulate) lets you draw the connection yourself.

## Change the order

With FFmpeg, the order in `-var_stream_map` is the order in the master playlist. This puts the second quality first:

```sh
ffmpeg -i in.mp4 -filter_complex "[0:v]split=3[a][b][c];[a]scale=640:360[v0];[b]scale=960:540[v1];[c]scale=1280:720[v2]" \
  -map "[v0]" -map 0:a -map "[v1]" -map 0:a -map "[v2]" -map 0:a \
  -c:v libx264 -b:v:0 800k -b:v:1 2000k -b:v:2 4500k -g 50 -sc_threshold 0 -c:a aac \
  -f hls -hls_time 4 -hls_playlist_type vod \
  -var_stream_map "v:1,a:1 v:0,a:0 v:2,a:2" -master_pl_name master.m3u8 \
  -hls_segment_filename 's%v-%d.ts' 's%v.m3u8'
```

`-g 50` is a key frame every two seconds for a video with 25 frames per second. In a playlist that exists already, move the `#EXT-X-STREAM-INF` line together with the address below it. Nothing else depends on the order.

The times above come from a model of a player with a steady connection. A real one also needs time for names, certificates and its own work, so expect more, and look at the differences. The simulation is the same each time, which makes it good for comparing.
