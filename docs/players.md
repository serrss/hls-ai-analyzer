# Where a stream plays

```sh
hls-analyzer --no-ai --players all https://example.com/master.m3u8
```

No player knows all of HLS. So a stream can follow every rule and still stay black on a TV. `--players` compares what the stream needs, its containers, codecs, encryption and tags, with what the makers of eight players write about them.

This film has no mistakes. It is fragmented MP4, encrypted with AES-128, and its better qualities are HEVC:

```text
No problems found.

Where it plays
  hls.js 1.7                 yes              HEVC depends on the browser (2 of 3 qualities).
                                              E-AC-3 depends on the browser (1 of 3 qualities).
  Shaka Player 5.4           yes              HEVC depends on the browser (2 of 3 qualities).
                                              E-AC-3 depends on the browser (1 of 3 qualities).
  Video.js 8                 yes              HEVC depends on the browser (2 of 3 qualities).
                                              E-AC-3 depends on the browser (1 of 3 qualities).
  Apple devices and Safari   yes
  Android (Media3) 1.11      yes              HEVC depends on the device (2 of 3 qualities).
                                              E-AC-3 depends on the device (1 of 3 qualities).
  Google Cast                yes              HEVC needs a Chromecast Ultra, a Chromecast with Google TV or a Google TV Streamer (2 of 3 qualities).
                                              E-AC-3 is only passed on, so the TV or the receiver has to play it (1 of 3 qualities).
                                              The app has to say that the segments are fMP4 (hlsSegmentFormat, hlsVideoSegmentFormat).
  LG webOS TV                yes, from 2020   HLS version 7 and fMP4 need webOS TV 5.0 (2020).
  Samsung Tizen TV           no               AES-128 in fMP4 isn't supported.
```

Nothing is played for this, and nothing but the stream is loaded. It is a comparison with documentation, and it can't replace a test on the device. It says where such a test is worth the time.

| Answer | What it means |
|---|---|
| `yes` | At least one quality plays with its sound. The points next to it say what else to expect. |
| `yes, from 2020` | The same for TVs of 2020 and later. The TV has the player, so older models don't get better. |
| `partly` | Some qualities, sound tracks or subtitles don't play. |
| `maybe` | It depends on the browser or the device, or nothing says it: the documentation doesn't, or the stream has no `CODECS` and no segment was read with ffprobe. |
| `no` | The stream needs something that isn't supported, in every quality. |

[hls-ai-analyzer.com/players](https://hls-ai-analyzer.com/players) shows the same for a stream or a playlist, in the browser.

## Fail when a player that matters can't play it

```sh
hls-analyzer --no-ai --players hls.js,apple,tizen:2019,webos:2020 https://example.com/master.m3u8
```

A player that you name has to play the stream. If it can't, that is an error (`PLAYER_CANNOT_PLAY`), and the exit code is `1`, so a [CI job](ci.md) stops before viewers notice. If it is certain to leave something out, that is a warning (`PLAYER_LEAVES_OUT`):

```text
Findings
  ERROR    PLAYER_CANNOT_PLAY  master.m3u8
           Samsung Tizen TV (2019) can't play the stream. AES-128 in fMP4 isn't supported. (Documentation of Samsung Tizen TV)
```

| Name | Player |
|---|---|
| `hls.js` | hls.js 1.7, the full build. |
| `shaka` | Shaka Player 5.4. |
| `video.js` | Video.js 8 with its own HLS engine. Video.js 10 can also play HLS with hls.js: then use that name. |
| `apple` | Safari, and apps with AVPlayer on iPhone, iPad, Mac and Apple TV. |
| `android` | Apps with Media3 (ExoPlayer) 1.11. |
| `cast` | Google Cast: Chromecast, and TVs with Google Cast. |
| `webos` | The player of LG TVs, from webOS TV 1.0 (2014) to 26 (2026). |
| `tizen` | The player of Samsung TVs, from Tizen 2.3 (2015) to 10.0 (2026). |

The year after `webos` or `tizen` is the oldest model that has to play it. `all,tizen:2019` shows all players and makes one of them a condition.

With [a list of streams](many-streams.md), the reports in HTML and JSON have the table of each stream. The ones in text and Markdown stay short: they have the findings, so name the players there.

## On a web page

Browsers only let a page load what the servers allow (CORS). This has nothing to do with the playlist, so a stream can play in Safari and in an app, and fail in every player on a web page. `--origin` asks the servers the way a browser does for a page at this address:

```sh
hls-analyzer --no-ai --origin https://www.example.com --players hls.js https://cdn.example.com/master.m3u8
```

```text
Findings
  ERROR    CORS_BLOCKED  720p.m3u8:6
           Browsers don't let a page on https://www.example.com load the segments from https://media.example.com: the answer has no Access-Control-Allow-Origin. (Fetch standard, CORS check)
  ERROR    PLAYER_CANNOT_PLAY  master.m3u8
           hls.js 1.7 can't play the stream. The page can't load the segments (CORS_BLOCKED or MIXED_CONTENT_BLOCKED). (Documentation of hls.js)
```

| Finding | What it means |
|---|---|
| `CORS_BLOCKED` | A server doesn't let the page load a part of the stream. Usually it is the server of the segments or of the key that was forgotten. |
| `MIXED_CONTENT_BLOCKED` | The page is `https`, and a part of the stream is `http`. |
| `CORS_VARY_MISSING` | The server names the page that asks, but without `Vary: Origin`. Behind a CDN, the first page that asks then decides for all others. |

For each server, it is one request per kind of file: playlists, keys, initialization sections, segments, subtitles and ads. The simplest answer that works everywhere is `Access-Control-Allow-Origin: *`, as long as the player doesn't send cookies. Requests for DRM licenses aren't checked, and neither are players that send headers of their own.

If the page can load some qualities, sound tracks or subtitles and not others, `--players` says `partly`. Two cases are worse than they look, and get a `no`:

- **The default sound track is blocked.** Players start with it and don't try another one.
- **The default subtitles are blocked, and the player is hls.js.** It stops within a few seconds, although pictures and sound are fine. If they aren't the default, it stops when a viewer turns them on.

`--origin` works without `--players`, too. Safari doesn't need the permission when the page gives the address to a `<video>` element, and neither do apps. [It plays in VLC, but not on your web page](articles/plays-in-vlc-not-on-your-page.md) shows what these mistakes look like in a player, and how to find them with curl.

## What the answers are based on

This is what the documentation said on December 26, 2026. When a maker changes something, an update of the analyzer has to follow.

- **hls.js** ([README](https://github.com/video-dev/hls.js/blob/v1.7.5/README.md)). MPEG-TS with H.264, AAC and MP3, and with HEVC and AC-3 where the browser plays them, but not with E-AC-3. In fMP4, all that the browser plays. DRM only in fMP4. Knows Low-Latency HLS, content steering, interstitials and variables.
- **Shaka Player** ([README](https://github.com/shaka-project/shaka-player/blob/v5.4.0/README.md)). The same, and E-AC-3 and Opus in MPEG-TS where the browser plays them. `SAMPLE-AES` with a key from a file only in fMP4.
- **Video.js 8** ([supported features](https://github.com/videojs/http-streaming/blob/v3.17.6/docs/supported-features.md), [changelog](https://github.com/videojs/http-streaming/blob/v3.17.6/CHANGELOG.md)). MPEG-TS with H.264 and AAC only. No `SAMPLE-AES` with a key from a file, no I-frame playlists.
- **Apple** ([authoring specification](https://developer.apple.com/documentation/http-live-streaming/hls-authoring-specification-for-apple-devices)). HEVC and AV1 only in fMP4. FairPlay is the only DRM. All of HLS. [`--profile apple`](apple.md) checks the rest of that document. One thing isn't in it: an [empty `sdtp` box](troubleshooting.md#it-plays-everywhere-but-not-on-apple-devices), which older versions of FFmpeg write, keeps the stream from opening.
- **Android** ([Media3 and HLS](https://developer.android.com/media/media3/exoplayer/hls), [DRM](https://developer.android.com/media/media3/exoplayer/drm), [release notes](https://github.com/androidx/media/blob/1.11.2/RELEASENOTES.md)). Widevine only in fMP4, PlayReady only on Android TV, no `SAMPLE-AES` with a key from a file. Interstitials need a class that the app adds.
- **Google Cast** ([streaming protocols](https://developers.google.com/cast/docs/media/streaming_protocols), [media](https://developers.google.com/cast/docs/media)). HEVC only in fMP4, and not on older devices. No segments shorter than 0.1 seconds. The app has to name the format of the segments, or MPEG-TS is assumed.
- **LG** ([streaming and DRM](https://webostv.developer.lge.com/develop/specifications/streaming-protocol-drm), [codecs](https://webostv.developer.lge.com/develop/specifications/video-audio-260), [model years](https://webostv.developer.lge.com/develop/specifications/web-api-and-web-engine)). HLS version 3 before 2018, 5 until 2019 and 7 since 2020. AES-128 is the only encryption. The sound has to be cut like the video. LG doesn't mention fMP4: it needs version 6, so the answer is 2020.
- **Samsung** ([general specifications](https://developer.samsung.com/smarttv/develop/specifications/general-specifications.html), [media](https://developer.samsung.com/smarttv/develop/specifications/media-specifications.html)). HLS version 3 in 2015, 7 since 2016 and 10 since 2024. AES-128 only in MPEG-TS, Widevine and PlayReady only in fMP4, both since 2017. No variables, no content steering, no gaps.

Two of these players were also asked directly. 27 small streams, each with another container, codec or encryption, ran in Chrome with hls.js 1.7.5 and in AVPlayer on macOS 26.5. Wherever the answer is `yes` or `no`, the player did the same. With HEVC in MPEG-TS, AVPlayer plays the sound and shows no picture, and that is a `no` here. 24 more streams ran in Chrome on a page that wasn't allowed to load some part of them, with the same result.

For TVs, the answers are about the player of the TV. An app can bring another one, such as hls.js or Shaka Player, and then their answers count. A player must not play a stream whose `EXT-X-VERSION` is higher than what it knows ([RFC 8216, section 6.3.1](https://www.rfc-editor.org/rfc/rfc8216#section-6.3.1)), so the version alone can lead to a `no`, even if a real TV isn't that strict.

Roku isn't here, because its documentation doesn't allow programs to read it. The player that is built into Chrome has no list of what it supports.
