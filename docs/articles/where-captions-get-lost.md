<!-- {"date": "2026-12-23", "about": "Closed captions travel inside the video, where no playlist shows them. How an encoder drops them, how to look for them with FFmpeg, and what the playlist has to say."} -->

# Where closed captions get lost

The button is there and the viewer turns captions on. Nothing appears. In the playlist everything is correct, because the playlist only promises captions. The captions themselves are somewhere else.

## Hidden in the pictures

Subtitles are files of their own, with a playlist of their own. Closed captions in the formats CEA-608 and CEA-708 come from television and travel inside the video: in H.264 and HEVC, a few bytes sit in a message in front of each picture. A tool that only copies the video keeps them. A tool that decodes the video and encodes it again has to carry these messages over on purpose.

So they get lost where a video is encoded again, and often for some qualities only, when two encoders or two settings share the work.

## What the playlist says

The master playlist declares them without an address, because there is no file:

```text
#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID="cc",NAME="English",LANGUAGE="en",INSTREAM-ID="CC1"
#EXT-X-STREAM-INF:BANDWIDTH=3000000,CODECS="avc1.42c01e",CLOSED-CAPTIONS="cc"
360p.m3u8
```

This can be wrong in both directions. Captions can be declared and missing, and then the button does nothing. Or they are in the video and nobody declared them, and then many players never show the button. If a stream has none, `CLOSED-CAPTIONS=NONE` says so.

## Look into a segment

FFprobe lists what comes with each picture. Closed captions are called ATSC A53 there:

```sh
ffprobe -v error -select_streams v -read_intervals "%+1" \
  -show_entries frame_side_data=side_data_type -of csv=p=0 segment.ts \
  | sort | uniq -c

  25 ATSC A53 Part 4 Closed Captions
```

This reads the first second. Here, all 25 pictures have caption data. For fragmented MP4, put the initialization segment in front of the segment first.

If they are gone after a step of your own with FFmpeg, look at the encoder. libx264 has the option `a53cc`, which copies captions and is on unless somebody turned it off. The [documentation](https://ffmpeg.org/ffmpeg-codecs.html) lists no such option for libx265.

One segment of one quality isn't enough, though. Captions can be in the 720p video and not in the 1080p one, and a segment without speech has none for a good reason.

## Every quality, at the same time

The analyzer reads captions from the segments of all qualities and compares the same moment in each. This stream lost them in the largest one:

```text
Findings
  WARNING  CAPTIONS_NOT_IN_ALL_QUALITIES  master.m3u8:13
           The closed captions are missing in this quality: 1920x1080 14.00 Mbps. In the same segment,
           640x360 3.00 Mbps has them. They disappear when the player switches. (RFC 8216 §4.3.4.2)

Result: WARN — 0 error(s), 1 warning(s), 0 info
```

It needs no option for that:

```sh
java -jar hls-analyzer.jar --no-ai https://example.com/master.m3u8
```

There are four checks: [`CAPTIONS_MISSING`](https://hls-ai-analyzer.com/checks/CAPTIONS_MISSING) when they are promised and not there, [`CAPTIONS_NOT_DECLARED`](https://hls-ai-analyzer.com/checks/CAPTIONS_NOT_DECLARED) when it is the other way round, [`CAPTIONS_NOT_IN_ALL_QUALITIES`](https://hls-ai-analyzer.com/checks/CAPTIONS_NOT_IN_ALL_QUALITIES) for the case above, and [`CAPTIONS_EMPTY`](https://hls-ai-analyzer.com/checks/CAPTIONS_EMPTY) when the data is there without a single letter in it.

What it can't judge is the text: whether the words are right, and whether they come at the right time. Somebody has to read them for that.
