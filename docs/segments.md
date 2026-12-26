# Segments and CMAF

A playlist can be correct while the files it names are broken. So the analyzer also downloads segments and looks inside.

## How many segments

One segment of each playlist is checked by default, the first. More of them, spread over the stream, find more:

```sh
hls-analyzer --no-ai --segments 5 --sample spread https://example.com/master.m3u8
```

`--segments 0` leaves the media alone, and `--variants first` checks only the first quality.

With FFmpeg's `ffprobe`, the analyzer compares what the playlist says with what the media is: the duration with `EXTINF`, codecs with `CODECS`, the picture size with `RESOLUTION`, the bitrate with `BANDWIDTH`. Timestamps have to go on from one segment to the next, a segment needs a key frame at its start when the playlist promises independent segments, and closed captions and subtitles have to be where the playlist says.

Segments encrypted with AES-128 are decrypted with the key from the playlist and checked like clear ones. [DRM](drm.md) is different: the samples stay encrypted, and everything around them is checked.

## Inside the segments

The analyzer reads the structure of each segment itself, so this works without FFmpeg:

- **Fragmented MP4**: boxes that are cut off, segments without `moof` or `tfdt`, tracks that the initialization section doesn't describe, samples that point outside the file, missing parameter sets of H.264 and HEVC, gaps of a few milliseconds between segments, encrypted samples without their initialization vectors, and an empty box that [keeps Apple devices from opening the stream](troubleshooting.md#it-plays-everywhere-but-not-on-apple-devices).
- **CMAF**, when the initialization section has the brand `cmfc` or `cmf2`: one track in each file, the order of the boxes, edit lists, key frames at the start, encryption schemes, and segments that start at the same time in every quality.
- **MPEG-TS**: packets that are lost, damaged or scrambled, tables with a wrong checksum, several programs, timestamps that go back, and streams that are announced and missing, or there and not announced.
- **Packed audio** (AAC, MP3, AC-3): the timestamp that each segment must begin with, and broken AAC frames.
- **No media at all**: a server that answers with a web page or an error message and status 200.

The JSON report names the format of each segment in `container`.

### Check against CMAF

If your files should be CMAF and don't have the brand yet, ask for it:

```sh
hls-analyzer --no-ai --profile cmaf --segments 3 https://example.com/master.m3u8
```

The rules are those of ISO/IEC 23000-19 about structure. The media profiles, with their limits for codecs, sizes and frame rates, aren't checked. [What CMAF asks of your segments](articles/what-cmaf-asks-of-your-segments.md) shows how to get such files out of FFmpeg.

## Look at picture and sound

A stream can follow every rule and still show a black screen. `--content` decodes the checked segments with `ffmpeg` and looks at what viewers get:

```sh
hls-analyzer --no-ai --content --segments 5 --sample spread --html report.html https://example.com/master.m3u8
```

- **Qualities that don't show the same thing.** The pictures of all qualities are compared at the same time. A quality that runs half a second or more ahead or behind, shows something else, or is black while the others aren't, is an error: viewers see it whenever the player changes the quality.
- **Loudness steps** of 3 LU or more between qualities, measured as in broadcasting (ITU-R BS.1770).
- **Black, frozen or silent** segments, and **broken data** that shows as blocks or clicks.

The HTML report has a picture of each checked segment, with the same time in the same column. It takes a few seconds longer. Segments with DRM can't be decoded.

## Compare the qualities

Each quality costs storage and bandwidth. `--quality` measures what viewers get for it: it compares the picture of each quality with the best one that has the same codec, in the same segments, with `ffmpeg`.

```sh
hls-analyzer --no-ai --quality --segments 4 --sample spread https://example.com/master.m3u8
```

```text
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

[Is your top quality worth its bandwidth?](articles/is-the-top-quality-worth-it.md) goes through the numbers of a real stream.
