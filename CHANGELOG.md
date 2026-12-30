# Changelog

## Unreleased

### New
- **What to change in the packager**: the report recognizes the program that made a stream, and says which setting corrects what was found. It knows FFmpeg, Shaka Packager and Bento4 by the names that they leave in playlists and media, without one more request. `--packager mediaconvert` shows the settings of AWS Elemental MediaConvert, which has no name in its playlists. There is advice for 73 checks, also with `--explain`, in the JSON report (`packagers`), for assistants, and on the pages of the checks. [The guide](docs/packagers.md) lists all of it, says what was tried and what comes from documentation, and has one FFmpeg command that leaves nothing to find. (#85)

### Fixed
Six false alarms, found with public test streams of Dolby, Apple, Microsoft and the demos of players:
- **Segments of more than 64 MB**: only their beginning is loaded, and `SEGMENT_DURATION_MISMATCH` said that the rest was missing. With AES-128, `DECRYPTION_FAILED` said that the key was wrong. The report no longer has a bitrate for them, because it was too low.
- **Dolby Vision without a base layer** (`dav1`, for example), which FFmpeg can't decode: `INDEPENDENT_SEGMENT_NO_KEYFRAME` said that no segment begins with a key frame. The container says which ones do.
- **Encrypted Dolby Digital sound**: `SEGMENT_DURATION_MISMATCH` reported segments as too short, because ffprobe can't count encrypted frames. Their length now comes from the container.
- **A key ID of only zeros** in the media means that the playlist names the key, and is no `DRM_KEY_ID_MISMATCH`.
- **LCEVC** (MPEG-5 part 2): `RESOLUTION_MISMATCH` compared `RESOLUTION` with the smaller pictures inside, and not with those that LCEVC makes from them.
- **Encrypted Dolby Vision** (`dvh1`), which ffprobe takes for the DV of camcorders: `RESOLUTION_MISMATCH` reported a size that ffprobe had guessed, and `--players` said that no documentation mentions `dvvideo`. The size now comes from the container.

When ffprobe can't read several segments for the same reason, `PROBE_FAILED` is there once, and no longer once for each segment.

When the first start of ffprobe took more than 10 seconds, the report said that ffprobe is missing, and checked no segment. It waits for 30 seconds now.

## 1.6.0 (2026-12-26)

The analyzer says what viewers get on their own device: whether it plays there at all, how loud the ads are, and what the subtitles say.

### New
- **`--players`** says where a stream plays: hls.js, Shaka Player, Video.js, Apple devices, Android, Google Cast, and the TVs of LG and Samsung with their model years. It compares the containers, codecs, encryption and tags of the stream with what the makers write about their players. A player that you name, such as `tizen:2019`, has to play it, or the check fails (`PLAYER_CANNOT_PLAY`, `PLAYER_LEAVES_OUT`). [The guide](docs/players.md) lists the sources. It also runs [in the browser](https://hls-ai-analyzer.com/players). (#77)
- **`--origin`** asks the servers the way a browser does for your web page, and finds the one that keeps it out: missing or wrong CORS headers, plain `http` on an encrypted page, and answers that a cache can give to the wrong page (`CORS_BLOCKED`, `MIXED_CONTENT_BLOCKED`, `CORS_VARY_MISSING`). Together with `--players`, it says what such a player does then. (#78)
- **`--loudness`** measures the program and each ad by ITU-R BS.1770, and finds ads that are more than 2 LU louder (`AD_LOUDER`). It knows ads by cue tags, SCTE-35 date ranges, interstitials, and files from another folder. [The guide](docs/loudness.md) says how to correct them. (#80)
- **`--subtitles`** reads WebVTT and IMSC subtitles and finds what viewers would see: the wrong language, a long part without text, broken characters, texts that are there twice, and texts that are gone too fast (`SUBTITLES_*`). It recognizes the language without AI. [More](docs/subtitles.md). (#81)
- **Declared and real** (#79): the checked segments are also compared with `VIDEO-RANGE`, `FRAME-RATE` and `CHANNELS`: `VIDEO_RANGE_MISMATCH` finds HDR that is declared as SDR and the other way around, `FRAME_RATE_MISMATCH` and `FRAME_RATE_MISSING` a video with another frame rate, `CHANNELS_MISMATCH` stereo that is declared as surround. `VIDEO_RANGE_INVALID` and `CHANNELS_INVALID` find values that players don't know.
- `FMP4_SDTP_EMPTY` finds an empty box that keeps a stream from opening in Safari and on Apple devices. FFmpeg writes it for HEVC from x265; versions 8.0 and 7.1.6 have the fix. [What to do](docs/troubleshooting.md#it-plays-everywhere-but-not-on-apple-devices). (#82)
- `WEBVTT_IN_MP4` finds subtitles as WebVTT inside of MP4, which HLS doesn't have.
- Assistants can ask for all of it with `players`, `origin`, `loudness` and `subtitles`, and the JavaScript module has `players()`.

### Fixed
- **Recordings with ads**: when the player had loaded more of an ad than of the program, the ad was checked instead, and the report said that everything was fine. Ads that a playlist schedules now belong to its stream, and the report no longer lists them as other streams. (#75)
- A live playlist with `EXT-X-PLAYLIST-TYPE` but without a value stopped the program with an error. The missing value is a finding now, `PLAYLIST_TYPE_INVALID`.
- An address whose host name starts with a dot stopped the website and the JavaScript module. It is `INVALID_URI` now, also on the command line.

## 1.5.0 (2026-12-24)

### New
- **Documentation**: [18 guides](docs/README.md), from the first check to a channel that is watched day and night, with examples for GitHub, GitLab, Jenkins, Prometheus and jq. They are here and on [hls-ai-analyzer.com/docs](https://hls-ai-analyzer.com/docs), with a search over guides, articles and all checks. The README is now an overview.
- **Four articles**: [how to read an HLS playlist](docs/articles/how-to-read-a-playlist.md), [what a language model sees in one](docs/articles/what-a-model-sees-in-a-playlist.md), [which quality should come first](docs/articles/which-quality-comes-first.md), and [how to find out why a stream stopped for one viewer](docs/articles/what-one-viewer-got.md). All [articles](docs/articles/README.md) are now in the repository, too, and the website has a feed of them.
- **Two checks** for Low-Latency HLS, 411 in all. `LL_SKIP_WITHIN_BOUNDARY` finds a playlist delta update that leaves out segments which players may not have yet. `LL_PROGRAM_DATE_TIME_MISSING` finds a low-latency playlist without dates.
- **The AI review is measured with current models.** Three Claude models named all 50 errors in 24 broken playlists and made none up. [The documentation](docs/ai-review.md#how-often-is-a-model-wrong) has the numbers, also of a test without the help of the checks, and the scripts to measure other models.

### Changed
- The default models are `gpt-6-luna` for OpenAI and `claude-opus-5-6` for Claude. `--model` takes any other one.
- When a provider no longer knows a model, the message says how to choose another one.

### Fixed
- **The AI review with OpenAI failed** unless a model was named: OpenAI had shut the old default model down in October.
- With OpenAI, the report names the model that answered, and not only the one that was asked for.
- Four [examples](docs/EXAMPLES.md) of delta updates skipped more segments than allowed, and those for Low-Latency HLS had no dates.
- On GitHub, the [list of checks](docs/CHECKS.md) left out what four of them ask for, such as `<n>[@<o>]` for a byte range.

## 1.4.0 (2026-12-24)

The analyzer looks inside the media segments: 40 new checks for fragmented MP4, CMAF, MPEG-TS and packed audio. They need no FFmpeg.

### Added
- **CMAF** (ISO/IEC 23000-19) is checked when the initialization section has the brand `cmfc` or `cmf2`, and for all fragmented MP4 with **`--profile cmaf`**: one track in each file, box order, edit lists, fragments, key frames, encryption schemes, event messages, and segments that start at the same time in every quality (`CMAF_*`). (#65)
- **Fragmented MP4** (`FMP4_*`): files that were cut off, initialization sections that are incomplete or don't fit, missing `tfdt`, samples outside the file, missing parameter sets of H.264 and HEVC, wrong NAL unit lengths, key frames marked wrongly, encrypted samples without initialization vectors, a missing `EXT-X-MAP`, and gaps of more than 2 ms between fragments and segments. (#66)
- **MPEG-TS** (`TS_*`): lost, damaged and scrambled packets, a file that ends early, wrong checksums, several programs, a missing PMT or clock, decoding times that go back, and streams that are announced and empty or not announced. (#67)
- **Packed audio** (`AUDIO_*`): a missing or invalid timestamp, and AAC frames that are broken. (#67)
- `SEGMENT_NOT_MEDIA`: the server answered with a web page or an error message instead of a segment, and with status 200. (#67)
- `container` in the JSON report says what each segment is: its format, brands and number of fragments. The text report shows CMAF next to the codecs.
- An [article](https://hls-ai-analyzer.com/articles/what-cmaf-asks-of-your-segments) about CMAF, and why FFmpeg's CMAF option isn't enough.

### Changed
- `TS_SYNC_LOST` also reports segments that stop being MPEG-TS in the middle.

Streams that were fine with 1.3.0 can get new findings. To start with those that are new to you, compare with an earlier report with `--baseline`, or leave codes out with `--ignore`.

## 1.3.0 (2026-12-23)

The analyzer now says what each quality is worth, and the numbers it writes while watching come with a dashboard and alerts.

### Added
- **`--quality`** compares the picture of each quality with the best one, with VMAF, or SSIM where `ffmpeg` has no libvmaf. `QUALITY_NOT_BETTER` finds a quality that needs more bandwidth and looks no better, `QUALITY_GAIN_SMALL` one that gains less than anybody is likely to notice. The scores are in every report format, and assistants can ask for them with `quality`. (#61)
- **A Grafana dashboard and alert rules for Prometheus** in [`examples/prometheus`](examples/prometheus), for the numbers of `--metrics`: playlists that stall, fail or grow too slowly, and a watch that has ended itself. The rules are tested with `promtool`. (#62)
- [Articles](https://hls-ai-analyzer.com/articles) on the website about finding problems in HLS streams, with commands to try. (#63)

### Changed
- **More broken playlists are noticed** (#50): 21 of 8,886 damaged ones are missed now, and 38 were before.
  - `LL_PARTS_DURATION_MISMATCH` also reports missing parts in the last complete segment. Older ones may have lost some.
  - `LL_PRELOAD_HINT_INVALID_BYTERANGE` also reports a hint that starts inside the last part of the same file, or far behind it.
  - `LL_SERVER_CONTROL_INVALID` also reports an `EXT-X-SERVER-CONTROL` without any attribute.
  - `PRELOAD_RANGE_INVALID` also reports a target that is empty or not in quotes.
- The tests that use a stand-in for FFmpeg also run on Windows, except six that have to stop a running program. (#48)

## 1.2.0 (2026-12-23)

Captions and subtitles are checked inside the media, alerts go where people see them, and the changes that Apple published for HLS in June 2026 are supported.

### Added
- **Closed captions are read from the video**, in H.264 and HEVC, MPEG-TS and fMP4, also from a caption track of its own. `CAPTIONS_MISSING`: the playlist promises them, but a transcoder lost them. `CAPTIONS_NOT_DECLARED`: they are there and players don't offer them. `CAPTIONS_NOT_IN_ALL_QUALITIES`: they disappear when the player switches. `CAPTIONS_EMPTY`: there is caption data without any text. (#56)
- **IMSC subtitles** (TTML in fMP4) are checked like WebVTT: `IMSC_INVALID`, `IMSC_TIMES_OUTSIDE`, `IMSC_TIME_INVALID`, `IMSC_STYLE_UNDEFINED`, `IMSC_IMAGE_PROFILE` and `IMSC_CODECS_MISSING`. `SUBTITLES_OUT_OF_SYNC` works for them, too. (#57)
- **Accessibility** is a section of every report of a master playlist: closed captions, subtitles for deaf and hard-of-hearing viewers, other subtitles and audio description, by language. It says what is there, not whether that is enough for any law. `CHARACTERISTIC_UNKNOWN` finds a mistyped name that would hide a rendition from the people who need it. (#59)
- **`--metrics FILE`** writes numbers about the watched playlists for Prometheus after each reload. (#51)
- **`--webhook URL`** sends each warning and error to Slack, Discord or any other address when it begins, and again when it is over. (#58)
- **Date Range Schedules**: the JSON file with the ad breaks of an evening is loaded and checked, with the interstitials in it (`SCHEDULE_*`), and so are date ranges that announce what to load early (`PRELOAD_RANGE_*`). (#54)
- **Names and menus** for audio and subtitles in `EXT-X-SESSION-DATA`: `RENDITION_NAMES_*`, `MEDIA_SELECTION_*` and `SESSION_DATA_*`. (#55)
- `KEY_HINT_WRONG`: while watching, the next key isn't the one that `EXT-X-PRELOAD-HINT` announced. (#53)
- **Broken playlists that nothing noticed before**: `LL_PARTS_OUT_OF_ORDER`, when partial segments are in another order than their numbers or byte ranges, and `BYTERANGE_WITHOUT_URI`, when an `EXT-X-BYTERANGE` comes after the last segment, where it applies to nothing. (#50)

Checks that follow Apple's draft of June 2026 say "June 2026 preview" in their reference, because it can still change.

### Changed
- `LL_PART_TOO_SHORT` also reports partial segments with a duration of 0.
- `VALUE_IMPLAUSIBLE` also reports I-frame playlists with more than ten times the bitrate of the video in the same resolution, and byte ranges of more than 500 Mbit/s.
- `LL_HOLD_BACK_TOO_LONG` works in delta updates, too.

### Fixed
- `EXT-X-PRELOAD-HINT` with `TYPE=KEY` was an error. It is new in the draft of June 2026, and its attributes are checked now. (#53)
- `SEGMENT_DURATION_MISMATCH` was a false alarm for IMSC subtitles.
- `LL_PART_TOO_SHORT` was a false alarm for partial segments that the current draft allows to be short: those with `INDEPENDENT=YES`, gaps, and the one before a gap.
- The [test with damaged playlists](evaluation/README.md#broken-playlists) counted some that are still valid as missed, such as one with a preload hint in another place. With that corrected, this version misses 38 of 8,886.

## 1.1.0 (2026-12-22)

Low-latency streams are checked from one reload to the next, and `--watch` says when things happened.

### Added
- **`PART_CHANGED`** and **`PART_REMOVED`**: a part that was already published changed, or disappeared from the segment in production. Players have loaded it by then. (#44)
- **`PRELOAD_HINT_WRONG`**: `EXT-X-PRELOAD-HINT` announced another part than the one that came, three times in a row. Players ask for the announced one and wait in vain. (#45)
- **`DELTA_UPDATE_WRONG`** and **`DELTA_UPDATE_MISSING`**: `--watch` asks servers with `CAN-SKIP-UNTIL` for a delta update once and compares it with the full playlist. (#46)
- **A history** in every report of a watched stream: when each problem began, each stall and each time the playlist couldn't be loaded, and how long it took. The JSON report has it in `watch.events`. (#47)
- **`--events FILE`** writes the history as JSON lines while it happens, for a dashboard or an alert.
- Forms for issues, a template for pull requests, and a [code of conduct](CODE_OF_CONDUCT.md). [Open issues](https://github.com/serrss/hls-ai-analyzer/issues) say what is planned and where help is welcome.

The checks for parts and hints also work in recorded sessions and on the live page of the website.

### Changed
- While watching, a playlist that can't be loaded is reported at once, with the reason, and not only at the end.

### Fixed
- `SEGMENT_CHANGED` was a false alarm when a CDN signs the addresses anew, for example each hour. Another signature and another end of it are the same file now.

## 1.0.1 (2026-12-22)

Live streams that change what they already said, and tests on Windows and macOS.

### Added
- **`PROGRAM_DATE_TIME_CHANGED`**: the date of a segment moved between reloads. Players that find their position by date can jump or stop.
- **`DATERANGE_CHANGED`**: an attribute of a date range, such as the length of an ad break, changed between reloads. An update can only add attributes. Another token in an address, another time zone and `30.000` for `30` are the same value.
- **`RESERVED_QUERY_PARAMETER`**: an address has a query parameter of its own whose name begins with `_HLS_`. The current draft reserves these names.

The first two work with `--watch`, in recorded sessions and on the live page of the website.

### Changed
- `PROBE_FAILED` says which format a segment has when it's one that HLS doesn't know, such as an MPEG program stream.
- Each change is tested on Windows and macOS, too, not only on Linux.

### Fixed
- `--redact` with `--fix` showed a token that is part of a path in the names of the corrected files on Windows. These names are written with `/` there now.
- Output to a file or a pipe is UTF-8 on every system. On Windows and in containers without a locale, characters such as § were wrong in reports that were redirected to a file.

## 1.0.0 (2026-12-22)

The first version with a promise: what you build on it keeps working until 2.0.

### Added
- **What stays the same**: check codes, options, exit codes, the JSON report and the JavaScript module are stable for all 1.x versions. [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md) says what that includes and what can still change. Tests compare each build with what 1.0.0 had.
- **A schema for the JSON report**: [report.schema.json](docs/report.schema.json). Reports start with `schemaVersion`.
- **Homebrew**: `brew install serrss/tap/hls-analyzer` brings Java and FFmpeg along.
- **Docker image**: `ghcr.io/serrss/hls-ai-analyzer`, for Intel and ARM, with FFmpeg. It is signed like the jar.
- **`uses: serrss/hls-ai-analyzer@v1`**: the GitHub Action can follow the newest 1.x version. Full versions such as `@v1.0.0` still work.
- **19 checks**, 326 in all. They come from damaging 96 valid playlists in 7,826 ways and looking at what went unnoticed: misspelled, unknown, empty and repeated attributes, tags that are there twice, byte ranges that overlap or don't exist, a missing `EXT-X-MAP`, a start outside the playlist, and values that can't be meant. 0.18.0 missed 1,080 of these playlists, this version misses 84.
- [How it's tested](https://hls-ai-analyzer.com/tested), with what it misses, [features](https://hls-ai-analyzer.com/features) and [installation](https://hls-ai-analyzer.com/install) are pages of their own on the website. The home page is shorter.
- [CONTRIBUTING.md](CONTRIBUTING.md).

### Changed
- **The AI review is held to the findings.** Each point names the findings it is based on. Its severity and the status come from the checks, a code that no check reported is dropped, and what no check confirms is marked as an observation. Errors that the review leaves out are listed in a note.
- **A stream without findings isn't sent to a model.** In [a test](evaluation/README.md#the-ai-review), a small model called flawless playlists broken.
- `VERSION_TOO_LOW` knows the features of versions 8 to 12, too, and from version 13 on, `INSTREAM-ID` is allowed for other renditions than closed captions.

### Upgrading from 0.18.0
- A stream that passed can have new findings. `--baseline` with an earlier report shows only what is new, and `--ignore` leaves a check out.

## 0.18.0 (2026-12-20)

### Added
- **Examples**: 168 checks have [an example](docs/EXAMPLES.md), a playlist with the mistake and the same playlist without it. `--explain CODE` prints it, and the MCP tool `explain_check` gives it to the assistant. The tests run each one through the analyzer.
- **A page for each check** on the website, such as [hls-ai-analyzer.com/checks/EXTINF_EXCEEDS_TARGET](https://hls-ai-analyzer.com/checks/EXTINF_EXCEEDS_TARGET), with the example, what the analyzer says about it and the section of the specification. The example opens in the checker with one click.
- **A playlist in a link**: "Copy link" on [hls-ai-analyzer.com/check](https://hls-ai-analyzer.com/check) works for a playlist that you pasted, too. It's in the part of the address after the #, which browsers don't send to a server.

### Changed
- HTML reports, SARIF and `--explain` link to the page of a check. The old addresses, such as `/checks#EXTINF_EXCEEDS_TARGET`, still work.

## 0.17.0 (2026-12-20)

### Added
- **Check many streams**: `--streams channels.txt` checks a list of streams, four at a time, and writes one report in any format. The worst stream is at the top, and a problem that many streams have is one line with their names. One that can't be loaded doesn't stop the others. The list is a text file with a URL or path per line and a name behind it, an M3U list of channels, or stdin.
- `--baseline`, `--fix`, `--watch`, `--content`, `--simulate` and `--profile` work with a list, too.
- The GitHub Action has an input `streams` for a list, in the workflow itself or in a file.
- Website: [Build a command](https://hls-ai-analyzer.com/command) asks what you want to check and where, and gives you the command for a terminal, the workflow for GitHub Actions, the job for GitLab CI or the setup for an AI assistant, with each option explained.

### Changed
- The exit code is 3 when a stream of a list can't be loaded and the others have no findings to fail on.
- GitHub Action: quotes in `args` keep the spaces in one argument, as in `--compare "my folder/master.m3u8"`.

## 0.16.0 (2026-12-20)

### Added
- **Simulate playback**: `--simulate 3g,4g,train` plays the stream on these connections, or on any other such as `5mbps*30s+0*10s`. It says when the first picture comes, where playback stops and how long each quality is on screen. Nothing is downloaded, the analyzer only asks for the size of each segment. [How to use it](docs/playback.md).
- Three checks: `PLAYBACK_STALLS`, when a steady connection is fast enough for the declared bandwidth and playback stops anyway, `STARTUP_SLOW`, when another first variant would start much sooner, and `CONNECTION_TOO_SLOW`. 307 checks in all.
- The HTML report draws each connection: which segment was loaded when, in which quality, and where playback stopped.
- **In the browser**: [hls-ai-analyzer.com/simulate](https://hls-ai-analyzer.com/simulate) shows the same, and lets you draw your own connection with the mouse, a finger or the keyboard. The JavaScript module has it as `simulate()`, and MCP clients as `simulate`.

## 0.15.0 (2026-12-20)

### Added
- **Watch all qualities of a live stream**: `--watch` follows every live video, audio and subtitle playlist at the same time, not only one. A fault in a single quality is found, and it appears in the terminal the moment it happens, with the time. [How to use it](docs/live.md).
- `PLAYLIST_FALLS_BEHIND` finds a playlist that gets less new media than the others. The player stops when it changes to that quality. 304 checks in all.
- **In the browser**: [hls-ai-analyzer.com/live](https://hls-ai-analyzer.com/live) watches a stream and draws each quality as it arrives. An example stream with four faults shows what that looks like. The JavaScript module has it as `watch()`.

### Changed
- In JSON, `watch` has `newSeconds`, and in `others` the same numbers for the other playlists.
- A wrong SCTE-35 checksum is one finding with the number of messages, not one finding for each message.

### Fixed
- The GitHub Action stopped when a package source of the runner was down, even one that has nothing to do with FFmpeg.

## 0.14.0 (2026-12-20)

### Added
- **Look at the picture**: `--content` decodes the checked segments with ffmpeg. It compares the pictures of all qualities and finds the one that runs ahead or behind, shows something else, or is black while the others aren't. It also finds steps in loudness between qualities, black, frozen and silent segments, and broken data. [How to use it](docs/segments.md#look-at-picture-and-sound). Eight new checks, 303 in all.
- The HTML report shows a picture of each decoded segment, with the same time in the same column.
- MCP clients have it as `content`.

### Security
- ffprobe and ffmpeg only read media formats now, and only the downloaded file. With some FFmpeg versions, a server could have sent a playlist or a script for FFmpeg in place of a segment and made it open other files or addresses.

## 0.13.0 (2026-12-20)

### Added
- **Compare two streams**: `--compare URL` says what is different between staging and production, before and after a change of the encoder, or between two CDNs: lost qualities and languages, bitrates, codecs, DRM, containers, segments that no longer start at the same time, and how far one live stream is behind the other. Qualities and languages are matched by what they are, so other file names make no difference. Each difference says what it means for viewers, where that isn't obvious. [How to use it](docs/compare-and-correct.md).
- The findings of both streams are compared as well: which checks found something new, and which no longer do.
- **In the browser**: [hls-ai-analyzer.com/compare](https://hls-ai-analyzer.com/compare) compares two addresses, files or pasted playlists, and the result can be shared as a link. Nothing is uploaded. The JavaScript module has it as `compare()`, and MCP clients as `compare_with`.

## 0.12.0 (2026-12-20)

### Added
- **DRM without a license**: what FairPlay, Widevine and PlayReady are told in a playlist is compared with the media, without a key. 9 new checks, `DRM_*`: systems that ask for different keys, segments encrypted with another key or scheme than the playlist says, broken Widevine and PlayReady data, and media that should be encrypted and isn't.
- **Encrypted segments are measured**: segments with `SAMPLE-AES` and `SAMPLE-AES-CTR` were skipped until now. Their containers stay readable, so duration, bitrate, codecs, resolution, timestamps and key frames are checked like those of others.
- **A page for DRM tags**: [hls-ai-analyzer.com/drm](https://hls-ai-analyzer.com/drm) reads key tags, pssh boxes and PlayReady headers, and compares them with an init segment. Nothing is uploaded. The JavaScript module has it as `drm()`.
- The JSON report has the encryption of each probed segment as `protection`.

### Changed
- `SEGMENT_ENCRYPTED` is only about what encryption keeps the analyzer from checking.

## 0.11.0 (2026-12-20)

### Added
- **Corrections**: `--fix DIR` writes corrected copies of playlists to a folder, where a mistake has only one sensible correction: missing or superfluous quotes, a version or target duration that is too low, spaces in URIs, tags in the wrong place or twice, a missing `EXT-X-ENDLIST` and more, [34 checks in all](docs/CHECKS.md#what---fix-corrects). The originals stay as they are. Each correction is checked, and one that would bring a new problem is dropped. The report lists every changed line, in JSON as `fixes`.
- **Fix in the browser**: [hls-ai-analyzer.com/check](https://hls-ai-analyzer.com/check) has a button for it, which shows the old and the new lines and saves the result. The JavaScript module has it as `fix()`.
- `--explain CODE` says whether `--fix` can correct the mistake.

## 0.10.0 (2026-12-20)

### Added
- **In the browser**: [hls-ai-analyzer.com/check](https://hls-ai-analyzer.com/check) checks the playlists of a stream from an address, a pasted text or dropped files, and shows each finding on its line. Edit a playlist there and the findings follow. Nothing is uploaded.
- **A JavaScript module**: `hls-checker.js` has all checks that need only the text of playlists, compiled from the same Java classes. A test breaks the sample playlists in thousands of ways and makes sure that both say the same. [How to use it](web/README.md).

### Changed
- Whether a host is internal no longer depends on the computer: an IPv6 link-local address with the name of a network interface, such as `fe80::1%eth0`, always is.

## 0.9.0 (2026-12-19)

### Added
- **Apple devices**: `--profile apple` checks a stream against Apple's HLS authoring specification, on top of the RFC. 53 new checks, `APPLE_*`: codecs and levels, HDR, captions and audio descriptions, I-frame playlists, live windows, FairPlay and HDCP, low latency, and how the server delivers playlists and segments. Each finding has the number of the rule. MCP clients have it as `profile`.
- The real average and peak bitrate of a VOD stream, when its segments are byte ranges: `APPLE_BANDWIDTH_INACCURATE` compares them with what the master playlist declares, without downloading the segments.
- **Subtitles**: the cues of WebVTT segments are read and compared with the video. `SUBTITLES_OUT_OF_SYNC` finds subtitles that appear at the wrong time, `WEBVTT_CUE_INVALID` times that players can't read (such as those copied from an .srt file), `WEBVTT_TIMESTAMP_MAP_INVALID` an unusable `X-TIMESTAMP-MAP`, and `WEBVTT_NOT_UTF8` a wrong encoding.
- `RENDITION_DURATION_MISMATCH`: audio or subtitles that are longer or shorter than the video.
- The JSON report has more about each probed segment: whether it starts with a key frame, the longest time between key frames (`keyFrames`), its `contentType` where a redirect led (`redirectedTo`), and the `cues` of subtitles.

### Fixed
- A WebVTT segment without its own header was reported as `WEBVTT_INVALID` although `EXT-X-MAP` named the header.

## 0.8.0 (2026-12-19)

### Added
- **Recordings**: `hls-analyzer session.har` checks what a player really got, from a HAR file that any browser exports. Every reload of a live playlist is compared with the one before, the recorded segments are measured, and failed or slow requests are reported. It requests nothing from the network. 2 new checks, `RECORDED_*`.
- `--stream TEXT` chooses the stream when a recording has several.
- **A player that records**: [hls-ai-analyzer.com/player](https://hls-ai-analyzer.com/player) plays a stream with hls.js, shows every request and explains errors, and saves the session for the analyzer. Nothing is uploaded.
- **MCP**: with `--mcp`, AI assistants such as Claude or Cursor can call the analyzer as a tool. Reports are always redacted.
- **Content steering**: the tag, the pathways, the manifest from the steering server and the clones in it. 8 new checks, `STEERING_*`.
- **Timestamps**: `TIMESTAMPS_JUMP` when the media of one segment doesn't go on where the one before ended, and `VARIANT_TIMESTAMPS_DIFFER` when variants don't start at the same time.
- `LIVE_PLAYLIST_CACHED`: a live playlist that caches may keep, or did keep, longer than a new segment takes.
- **SCTE-35**: the ad signals in `SCTE35-OUT`, `SCTE35-IN` and `SCTE35-CMD` are decoded and compared with their date range. The analyzer reports messages that are cut, quoted or Base64, wrong checksums, a start where the end belongs, a `PLANNED-DURATION` that differs from the announced one, an end without a duration, an end that has another `ID` than its start, and canceled breaks. 7 new checks, `SCTE35_*`.

### Changed
- In a terminal, long lines of the report are wrapped between words.

### Fixed
- `--watch` reported `SEGMENT_REMOVED_OUT_OF_ORDER` when the same ad or filler segment was used twice.
- `--watch` could report a finding as new only because its line number had moved.
- `--watch` missed a stalled stream and a media sequence that goes backwards when the server sends delta updates, and a byte range that changes.
- A playlist with the header `Content-Type: ;` ended the program with an error.

## 0.7.0 (2026-12-19)

### Added
- **Interstitials**: ads and other content that an `EXT-X-DATERANGE` with the class `com.apple.hls.interstitial` inserts. The analyzer checks the tag, requests the asset list from the ad server, and loads and checks the playlist of each asset. It finds broken lists, ads that can't be loaded, never end or last longer than declared, and breaks scheduled where a recording has no content. 12 new checks, `INTERSTITIAL_*`.
- `--interstitials N` sets how many to load (default 3). `0` sends nothing to the ad server.
- `VARIANT_DATERANGES_DIFFER`: variants that don't schedule the same ad breaks.
- More checks of date ranges: tags with the same ID that contradict each other, an `END-DATE` that doesn't fit the `DURATION`, `END-ON-NEXT` together with an end, invalid dates and `CUE` values.
- The security checks look at the URIs of interstitials too.

### Fixed
- A later `EXT-X-DATERANGE` with the same `ID` may leave out `START-DATE`. `DATERANGE_MISSING_START_DATE` reported it.

### Security
- `--redact` and the AI prompts also hide parameters such as `token[]`, `access_key_id` and `st`, and those of a URL that is percent-encoded more than once.

## 0.6.1 (2026-12-19)

### Changed
- GitHub Action: with a release tag, it runs the released jar instead of building it, after checking its checksum and build attestation. That is faster and no longer fails when Maven Central is busy. Pinned to a commit, it still builds from source.

## 0.6.0 (2026-12-19)

### Added
- **Blocking playlist reloads.** With `--watch`, a server that advertises `CAN-BLOCK-RELOAD=YES` is asked for the next segment or part, the way low-latency players do it (`_HLS_msn`, `_HLS_part`). `BLOCKING_RELOAD_IGNORED` reports an answer that comes too early, `BLOCKING_RELOAD_FAILED` an HTTP error. The stream is followed part by part, so the report shows how often it really updates.

## 0.5.1 (2026-12-19)

### Security
- `--redact` and the AI prompts hide more credentials: JSON Web Tokens anywhere in a URL, Wowza token hashes, names that end in `_key`, and tokens of a URL that is the parameter of another URL.
- `--timeout` also covers the body of a response. A server that stopped halfway could hold up the analyzer forever.
- Text from a playlist or a model can't put links, images or HTML into the Markdown report, or links into the SARIF report.
- Very long messages and playlist lines are cut before they reach a report or an AI provider.
- The security checks look at the steering server (`EXT-X-CONTENT-STEERING`) too.

### Added
- **Variables** (`EXT-X-DEFINE`) are filled in, with `NAME`, `IMPORT` and `QUERYPARAM`. Before, valid playlists that use them failed with `INVALID_URI`. Two new checks report undefined variables and those whose value isn't available.

### Fixed
- GitHub Action: `args` can repeat an option the action sets itself, such as `--segments`, and can have several lines. The example in the README failed with exit code 2.
- GitHub Action: several uses in one job no longer overwrite each other's reports.
- On the command line, the last of two equal options wins.
- A segment path such as `/v1.0/12` no longer stops the analysis.
- A redirect to `?query` keeps the path.
- The AI review works with local servers that can't handle an HTTP/2 upgrade.
- JUnit: a playlist that couldn't be read is a skipped test, no longer a passed one.
- `SEC_KEY_PUBLIC` is no longer reported for a key whose path contains a token.

## 0.5.0 (2026-12-19)

### Added
- **JUnit reports** (`--junit FILE` or `-f junit`) for GitLab, Jenkins, Azure DevOps and other CI systems. Every finding at or above `--fail-on` is a failed test; a clean playlist is a passed one.

## 0.4.1 (2026-12-19)

### Security
- A playlist can no longer keep the analyzer busy with one long line. A path with a million slashes, or an attribute list of a million commas, took up to 48 seconds per megabyte; now it takes less than one.
- The analyzer fetches at most 500 media playlists of one master playlist, so a hostile one can't use it to flood a server. The report says when some were left out.
- A malformed attribute list is reported with its first 20 problems and the number of the others.
- `--redact` and the AI prompts also hide parameters whose names end like a credential, such as `cdn_token` or `X-Plex-Token`, and passwords in percent-encoded URLs.

## 0.4.0 (2026-12-19)

### Added
- `--baseline FILE` reports only what's new since an earlier JSON report, so CI can fail on new problems and leave known ones alone.
- `--header 'Name: value'` (or the environment variable `HLS_HEADERS`) for streams behind a login. The header goes to the host of the URL only, also after a redirect; the report names it but never shows its value. The GitHub Action has a matching `headers` input.
- When one finding stands for the same problem in several places, the JSON report lists them all in `alsoIn`.
- [`evaluation/`](evaluation/README.md): what the analyzer finds in 41 public test streams, and a script to measure it again.
- Releases come with a SHA-256 checksum and a build attestation: `gh attestation verify hls-analyzer.jar --repo serrss/hls-ai-analyzer` shows which commit and workflow built the jar.

### Security
- Jackson is now 2.23.1. 2.17.2, which earlier releases contain, has known vulnerabilities; update if you use one of them.
- CodeQL checks every pull request, and [SECURITY.md](https://github.com/serrss/hls-ai-analyzer/blob/main/SECURITY.md) says how to report a problem.

## 0.3.0 (2026-12-19)

The AI review works with the model you choose, 20 new checks look at security, and the findings can go to GitHub code scanning. The project has a website: [hls-ai-analyzer.com](https://hls-ai-analyzer.com).

### Added
- **More AI providers**: Claude (Anthropic), Gemini and local models through Ollama, next to OpenAI. Set `ANTHROPIC_API_KEY` or `GEMINI_API_KEY`, or choose with `--ai-provider`. Existing `OPENAI_*` settings work as before. The GitHub Action has matching `anthropic-api-key`, `gemini-api-key` and `ai-provider` inputs.
- **Security checks**: 20 passive checks with `SEC_` codes, covering transport (plain http, mixed content, redirects to http, expiring certificates, CORS and cookie flags), encryption (keys over http, public or cacheable keys, reused IVs, unencrypted variants) and exposure (secrets, passwords, internal hosts and `file:`-style URIs in playlists; expired, long-lived or unenforced URL tokens). See [docs/CHECKS.md](docs/CHECKS.md#security). They report WARNING or INFO, so `--fail-on error` behaves as before.
- `--redact` replaces credentials in URLs with `REDACTED` in every report. The GitHub Action does this by default, because job summaries of public repositories are public (`redact: 'false'` turns it off).
- **SARIF reports** (`--sarif FILE` or `-f sarif`) for GitHub code scanning, with a link to the description of each check. The GitHub Action writes one and returns its path as `sarif`.
- **HTML reports** (`--html FILE` or `-f html`): one self-contained page without scripts, to attach or archive.
- `--ignore CODE` leaves findings out of the report and the exit code, by code or prefix (`SEC_*`). A code that doesn't exist is an error, and the report notes what was ignored.
- `--list-checks` and `--explain CODE` describe the checks on the command line.
- `AV_START_OFFSET` (WARNING): audio and video in the same segment start more than 1 s apart.
- `KEY_IV_NOT_ALLOWED` (ERROR): an IV attribute on a `SAMPLE-AES-CTR` or `AES-256-GCM` key, which RFC 8216bis forbids.
- JSON reports include each probed segment's `mediaDuration` and `avOffset`.
- All 186 checks are described in full sentences in [docs/CHECKS.md](docs/CHECKS.md) and on [hls-ai-analyzer.com/checks](https://hls-ai-analyzer.com/checks).

### Fixed
- `--no-ai` no longer needs valid AI settings, and an OpenAI answer that was cut off is reported as such.
- **Segment duration** now comes from packet timing. ffprobe's container duration is a bitrate estimate for raw (packed) audio, which halved the duration of some AAC renditions, and in MPEG-TS it also spans data streams such as timed ID3, which reported a 10 s segment as lasting 4,910 s. Container duration remains the fallback.
- `SAMPLE-AES-CTR` and `AES-256-GCM` key methods (RFC 8216bis) are accepted instead of reported as `KEY_INVALID_METHOD`.

### Security
- Tokens, signatures and passwords in URLs are replaced with `REDACTED` before anything is sent to an AI provider.
- The model is told to treat playlist text as data and never follow instructions in it.
- An API key with characters that can't be in a key, or a base URL with a password, no longer appears in an error message.

## 0.2.0 (2026-12-01)

A rewrite. The analyzer used to send the playlist to ChatGPT and print the reply; it now checks the stream itself against RFC 8216 and uses the model only to explain and prioritize what it found.

### Added
- **Command line**: `java -jar target/hls-analyzer.jar <url-or-path>` with `--format text|json|markdown`, `-o`, `--json`, `--variants`, `--segments`, `--sample`, `--jobs`, `--watch`, `--fail-on`, `--no-ai`, `--model`, `--timeout`, `--config`, `--ffprobe`, `-q`. Documented exit codes (0 ok, 1 findings, 2 usage, 3 fetch, 4 unexpected).
- **Deterministic validation**: 163 checks with stable codes, severities and RFC 8216 section references ([docs/CHECKS.md](docs/CHECKS.md)). Covers file format, attribute lists, version requirements, media and master playlist tags, rendition groups, keys, maps, byte ranges, date ranges and live window length.
- **Whole-stream analysis**: every variant, rendition and I-frame playlist is fetched (in parallel) and validated, and the variants are cross-checked (live/VOD mix, duration and discontinuity alignment).
- **Segment checks**: reachability, MPEG-TS sync and PAT/PMT, fMP4 init sections, WebVTT headers, AES-128 decryption, key frames when `EXT-X-INDEPENDENT-SEGMENTS` is declared, and duration, CODECS, RESOLUTION and peak BANDWIDTH compared with what ffprobe sees.
- **Live monitoring** (`--watch`): checks playlist updates against RFC 8216 §6.2.2 and detects stalls.
- **Low-Latency HLS validation** (RFC 8216bis draft): partial segments (`EXT-X-PART`) against `PART-TARGET` and their parent's EXTINF, `EXT-X-PART-INF`, `EXT-X-SERVER-CONTROL` minimums (`HOLD-BACK`, `PART-HOLD-BACK`, `CAN-SKIP-UNTIL`) and blocking reload, `EXT-X-PRELOAD-HINT`, `EXT-X-RENDITION-REPORT`, and `EXT-X-SKIP` delta updates, whose segments keep their real media sequence numbers. The report shows each LL-HLS playlist's part target. (`--watch` reloads normally; it doesn't exercise blocking reloads.)
- **AI review**: OpenAI Chat Completions with a strict JSON schema (falls back to JSON mode); optional and skipped cleanly without a key.
- **Reports**: text (colour when interactive), JSON and Markdown.
- **CI and distribution**: GitHub Actions CI (Java 17 and 21, Docker image), a release workflow publishing the jar on `v*` tags, a composite GitHub Action (`action.yml`), and a Dockerfile with FFmpeg.

### Changed
- Configuration comes from `OPENAI_API_KEY` / `OPENAI_PROJECT_ID` / `OPENAI_MODEL` / `OPENAI_BASE_URL`, then a `--config` properties file (see `config.properties.example`). The default model is still `gpt-4.1-nano`.
- Java 17 `HttpClient` replaces Apache HttpClient; all code lives in the `ai.hlsanalyzer` package.

### Removed
- Unused dependencies `azure-ai-openai` and `open-m3u8`, the Apache HttpClient dependency, the committed `src/main/resources/config.properties`, the `OpenAIModel` enum (non-chat models such as `davinci-002` could never work), and the network-dependent tests.

### Security
- Playlists are treated as untrusted input. `file:` URIs are only followed for local inputs; public inputs can't reach private, loopback or link-local addresses on any redirect hop; non-playlist responses are never followed or sent to the AI; control characters are escaped in output.
- `./config.properties` is no longer loaded implicitly, and the OpenAI base URL must use https (http only for localhost).
