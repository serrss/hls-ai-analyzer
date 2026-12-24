<!-- {"date": "2026-12-23", "about": "Measure what each step of an HLS bitrate ladder adds to the picture, with VMAF and FFmpeg, and find the ones that cost bandwidth and show nothing."} -->

# Is your top quality worth its bandwidth?

An HLS stream offers the same film in several qualities, and the player takes the best one that the connection can carry. Every step up costs money at the CDN and time on a slow connection. Whether it also gives viewers a better picture is a question that no playlist answers.

## A ladder from the table

Many streams take their qualities from the table in [Apple's authoring specification](https://developer.apple.com/documentation/http-live-streaming/hls-authoring-specification-for-apple-devices), which calls it one possible set. Here are its six upper steps, made from 18 seconds of *Big Buck Bunny* with x264, and compared with the largest one:

| Quality | Bitrate | VMAF | Gain |
|---|---|---|---|
| 768x432 | 0.9 Mbps | 77.9 | |
| 960x540 | 1.7 Mbps | 86.3 | +8.4 |
| 1280x720 | 2.6 Mbps | 92.1 | +5.8 |
| 1280x720 | 3.9 Mbps | 93.5 | +1.4 |
| 1920x1080 | 5.2 Mbps | 96.7 | +3.2 |
| 1920x1080 | 6.9 Mbps | 99.0 | +2.3 |

The 720p step at 3.9 Mbps needs 51% more bandwidth than the one below it and gains 1.4 points. The step from there to 1080p gains more than twice as much for about the same extra bandwidth. For this scene, the ladder could do without the second 720p.

The top step costs another 31% for 2.3 points. The viewers with the best connections all get it, so it may well be the most expensive one of the whole ladder, for a difference that few of them will notice.

## What the score means

VMAF compares two videos picture by picture and gives a number from 0 to 100, trained on how people rated them. It was developed at Netflix and is [open source](https://github.com/Netflix/vmaf). How many points a viewer notices depends on the study: [six is the number quoted most often](https://streaminglearningcenter.com/blogs/finding-the-just-noticeable-difference-with-netflix-vmaf.html), and [a later study asks "Between two and six?"](https://athena.wp.itec.aau.at/wp-content/uploads/sites/12/2022/07/QoMEX_22__VMAF_JND_Poster.pdf) already in its title. A step that adds half to the bandwidth and one point to the score is hard to defend with either.

## Measure it with FFmpeg

You need a build of FFmpeg with libvmaf. Both files must show the same pictures at the same time, and the smaller one is scaled to the size of the larger one first:

```sh
ffmpeg -i 720p.mp4 -i 1080p.mp4 -lavfi \
  "[0:v]scale=1920:1080:flags=bicubic[a];[a][1:v]libvmaf" -f null -
```

The first input is the one that gets the score, and the second is what it is compared with. Swap them, and the number means nothing.

## Measure a whole stream

The analyzer does this for every quality of a stream, with segments that all of them have in common:

```sh
java -jar hls-analyzer.jar --no-ai --quality --segments 4 --sample spread \
  https://example.com/master.m3u8
```

It reports two things. [`QUALITY_NOT_BETTER`](https://hls-ai-analyzer.com/checks/QUALITY_NOT_BETTER) is a quality that costs at least 15% more and looks no better than a cheaper one. [`QUALITY_GAIN_SMALL`](https://hls-ai-analyzer.com/checks/QUALITY_GAIN_SMALL) is one that costs at least 25% more than the step below and gains less than three points.

## What these numbers can't tell you

- **How good the best quality is.** Everything is compared with it. If it was made from a poor source, or with too few bits, every score is flattering. For that you need the source file.
- **What another scene needs.** Eighteen seconds of a cartoon say little about a football match. Measure several parts, and films of different kinds, before you change a ladder.
- **What people see on a phone.** The usual model imagines a television. On a small screen, differences shrink further.
- **Anything about HDR.** The common models were trained without it, so the analyzer leaves those qualities out.

A step without a visible gain can still be right: a player with 5 Mbps can't use one that needs 6. That is why the analyzer reports it as a hint, not as a mistake.
