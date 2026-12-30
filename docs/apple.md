# Apple devices

```sh
hls-analyzer --profile apple https://example.com/master.m3u8
```

A stream can follow the RFC and still play badly on an iPhone or an Apple TV. Apple describes what it expects in its [HLS authoring specification](https://developer.apple.com/streaming/hls-authoring-specification-for-apple-devices.html). With `--profile apple`, the analyzer checks the rules in it that can be checked from outside, on top of everything else. What Apple requires is an error, what it recommends is a warning, and each finding has the number of the rule.

- It measures key frames, audio tracks and channels in the downloaded segments, so `--segments 3 --sample spread` finds more than the default.
- When the segments are byte ranges, their sizes are in the playlist. Then the average and the peak bitrate of the whole stream are compared with `AVERAGE-BANDWIDTH` and `BANDWIDTH`, without downloading it.
- One extra request finds out whether the server compresses playlists. For a live stream with a long window, that decides [whether it plays on a slow connection](articles/what-rewinding-costs.md).
- Below the findings is [what to change in the packager](packagers.md), when the stream names it. Otherwise, `--packager mediaconvert` or another name brings it.
- `--ignore APPLE_CAPTIONS_MISSING,APPLE_CELLULAR_VARIANT_MISSING` leaves out rules that don't apply to you.

The check doesn't replace Apple's own tools or a test on a device, and it isn't connected with Apple.
