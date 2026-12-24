# Compare and correct

## Compare two streams

```sh
hls-analyzer --no-ai https://staging.example.com/master.m3u8 --compare https://example.com/master.m3u8
```

Staging and production, before and after a change of the encoder, or one stream from two CDNs: `--compare` lists what isn't the same, and what it means for viewers.

```text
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

## Correct what is obvious

```sh
hls-analyzer --no-ai --fix corrected https://example.com/master.m3u8
```

Some mistakes have only one sensible correction: a missing quote, a version number that is too low, a space in a file name, a tag in the wrong place. `--fix DIR` writes corrected copies of those playlists to a folder and lists each changed line:

```text
Corrected  corrected/1080p.m3u8
  line 3  EXTINF_EXCEEDS_TARGET
    - #EXT-X-TARGETDURATION:6
    + #EXT-X-TARGETDURATION:8
```

- The originals are never changed, and the findings and the exit code are still about them.
- Each correction is checked, and one that would bring a new problem is dropped. Durations, the order of segments and the encryption stay as they are.
- What needs a decision or a look at the media, such as a missing `BANDWIDTH`, stays in the report for you. [These checks](CHECKS.md#what---fix-corrects) can be corrected.
- Only playlists with corrections are written. They keep their places relative to each other, so you can copy the folder over the originals.

The [page to check a playlist](https://hls-ai-analyzer.com/check) has the same as a button, and offers the corrected file as a download.
