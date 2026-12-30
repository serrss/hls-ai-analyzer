# What to change in the packager

```sh
hls-analyzer --no-ai https://example.com/master.m3u8
```

A finding says what is wrong in the stream. Below the findings, the report says what to change in the program that made it: FFmpeg, Shaka Packager, Bento4 or AWS Elemental MediaConvert.

This film comes from FFmpeg 7.1.1, with `-c:v libx265 -hls_segment_type fmp4` and nothing else for HEVC. It plays in Chrome, but Safari doesn't open it:

```text
Made with FFmpeg 7.1 (libavformat 61.7.100), says the initialization section.

Findings
  ERROR    FMP4_SDTP_EMPTY  init.mp4
           The initialization section has an 'sdtp' box without entries. Neither
           Safari nor an app on an Apple device opens the stream because of it.
           FFmpeg writes it for HEVC from x265; versions 8.0 and 7.1.6 have the
           fix. (AVPlayer, macOS 26.5)
  WARNING  CODECS_MISSING  master.m3u8:3
           EXT-X-STREAM-INF should include CODECS so players can skip variants
           they cannot decode. (RFC 8216 §4.3.4.2)

What to change in FFmpeg
  FMP4_SDTP_EMPTY   Version 8.0 or later, or an update of an older one: 7.1.6,
                      6.1.7, 5.1.11 or 4.4.9. Until then, -x265-params bframes=0
                      avoids it. Finished files only need
                      perl -pi -e 's/sdtp/free/g' init.mp4.
  CODECS_MISSING    HEVC needs -tag:v hvc1. For AV1, VP9, Opus and FLAC, FFmpeg
                      writes CODECS from version 8.1.
```

Nothing has to be switched on for this. Most programs leave their name in the stream, and the settings are those of the program that is found. What `--ignore` or `--baseline` leaves out gets no advice either.

## How the program is recognized

| Program | Where its name is |
|---|---|
| FFmpeg | In the initialization section, and at the beginning of each MPEG-TS segment. |
| Shaka Packager | In a comment of its playlists, and in the initialization section. |
| Bento4 | In a comment of its playlists, and in the initialization section. |
| Unified Streaming Platform | In a comment of its playlists. |
| Apple's `mediafilesegmenter` | In the initialization section. |
| Encoders of AWS Elemental | In the initialization section, as the name of the encoder. |

There are settings for [FFmpeg](#ffmpeg), [Shaka Packager](#shaka-packager), [Bento4](#bento4) and [AWS Elemental MediaConvert](#aws-elemental-mediaconvert). Of the others, the report only says the name.

Nothing more is loaded for this. A comment in a playlist counts more than a name in the media, because it comes from the program that wrote the playlist. FFmpeg names itself only in the media. Other programs use its library for that, so somebody else may have written the playlists.

## Name the program

Some streams don't say who made them: a server can write new playlists, and MediaConvert has no comment in its playlists. Then name the program. Two are fine too, such as the encoder and the packager:

```sh
hls-analyzer --no-ai --packager shaka-packager,ffmpeg https://example.com/master.m3u8
```

| Name | Program |
|---|---|
| `ffmpeg` | FFmpeg, as an encoder and as a packager. |
| `shaka-packager` | Shaka Packager. `shaka` means the same. |
| `bento4` | `mp4-dash.py`, `mp4-hls.py`, `mp42hls` and `mp4fragment` of Bento4. |
| `mediaconvert` | AWS Elemental MediaConvert. |

`--packager auto` is the default and shows the settings of the program that the stream names. `--packager none` shows none.

`--explain` lists the settings of all four for one check, without a stream:

```sh
hls-analyzer --explain APPLE_IFRAMES_MISSING
```

In the JSON report, they are in `packagers`:

```sh
jq -r '.packagers[]? | .name as $program | .settings[]? | "\(.codes | join(", ")): \(.text) (\($program))"' report.json
```

## FFmpeg

From the [documentation of its HLS muxer](https://ffmpeg.org/ffmpeg-formats.html#hls-2). Each of them was tried with FFmpeg 7.1.1: without it the finding is there, with it the finding is gone. What other versions do is from the source code.

| Finding | What to change |
|---|---|
| `APPLE_TARGET_DURATION`, `APPLE_KEY_FRAMES_RARE`, `TARGETDURATION_CHANGED`, `VARIANT_TARGET_DURATIONS_DIFFER`, `APPLE_TARGET_DURATIONS_DIFFER`, `CMAF_SEGMENTS_NOT_ALIGNED` | `-hls_time 6 -force_key_frames "expr:gte(t,n_forced*2)"` writes a key frame every two seconds in each quality, so that every segment can end after six. With `-c copy`, FFmpeg can only cut where the input has key frames. |
| `APPLE_SEGMENT_START`, `INDEPENDENT_SEGMENT_NO_KEYFRAME`, `CMAF_SEGMENT_NO_KEY_FRAME` | No `split_by_time` in `-hls_flags`: it also cuts where there is no key frame. `-force_key_frames "expr:gte(t,n_forced*2)"` puts key frames where the segments should end. |
| `APPLE_FMP4_REQUIRED`, `TS_PAT_NOT_FIRST` | `-hls_segment_type fmp4`. In MPEG-TS, FFmpeg writes its own name before the PAT, and no option changes that. |
| `CMAF_BRAND_MISSING`, `CMAF_EDIT_LIST_INVALID` | `-hls_segment_type fmp4 -hls_segment_options movflags=+cmaf+negative_cts_offsets:use_editlist=0`. Before version 5.0, the second option is `-hls_ts_options`. |
| `CMAF_SEVERAL_TRACKS`, `APPLE_AUDIO_TRACKS`, `APPLE_SURROUND_WITH_VIDEO` | Audio in segments of its own: `-var_stream_map "v:0,agroup:audio a:0,agroup:audio,language:en,default:yes"` |
| `APPLE_LANGUAGE_MISSING`, `MEDIA_MULTIPLE_DEFAULTS` | A `language:` for each audio track, and `default:yes` for one of them: `-var_stream_map "v:0,agroup:audio a:0,agroup:audio,language:en,default:yes a:1,agroup:audio,language:de,default:no"` |
| `CODECS_MISSING`, `APPLE_PARAMETER_SETS_IN_SAMPLES` | HEVC needs `-tag:v hvc1`. For AV1, VP9, Opus and FLAC, FFmpeg writes `CODECS` from version 8.1. |
| `BANDWIDTH_EXCEEDED`, `APPLE_PEAK_TOO_HIGH`, `PLAYBACK_STALLS` | `-b:v` together with `-maxrate` and `-bufsize`, such as `-b:v 5000k -maxrate 5000k -bufsize 5000k`. In a live stream, and in all streams before version 7.1, FFmpeg measures nothing: `BANDWIDTH` is what `-b:v` says, plus 10%. The peaks have to stay below that. |
| `APPLE_BANDWIDTH_INACCURATE` | From version 7.1, FFmpeg measures the segments, but not the sound of an `agroup`: add its bitrate to `BANDWIDTH` and `AVERAGE-BANDWIDTH` by hand. Older versions write what `-b:v` says, plus 10%. |
| `APPLE_PLAYLIST_TYPE_MISSING` | `-hls_playlist_type vod`. FFmpeg leaves it out of the playlists of subtitles: add `#EXT-X-PLAYLIST-TYPE:VOD` there by hand. |
| `VOD_WITHOUT_ENDLIST` | No `omit_endlist` in `-hls_flags`. FFmpeg writes `EXT-X-ENDLIST` when it ends, so let it finish. |
| `APPLE_FIRST_VARIANT`, `STARTUP_SLOW` | The order in `-var_stream_map` is the order in the playlist. Put the quality with about 2 Mbit/s first. |
| `APPLE_ONE_BITRATE`, `APPLE_CELLULAR_VARIANT_MISSING` | More qualities in the same run, each with its own `-map 0:v` and its own place in `-var_stream_map`. The smallest needs less than 192 kbit/s with its sound: `-b:a 64k -filter:v:2 scale=-2:180 -b:v:2 70k -maxrate:v:2 80k -bufsize:v:2 80k` |
| `APPLE_TOP_RESOLUTION_ONCE` | One more quality as large as the best one, with a lower bitrate, such as `-filter:v:3 scale=-2:1080 -b:v:3 3500k -maxrate:v:3 4200k -bufsize:v:3 4200k`. |
| `APPLE_LEVEL_ONLY_HIGH` | One more quality with 1080 lines or fewer and `-r 30`: that is level 4.0 or lower. |
| `APPLE_LEVEL_TOO_HIGH` | `-pix_fmt yuv420p` for H.264, when the input has 10 bits or more color (4:2:2, 4:4:4). If the level itself is too high, fewer lines or fewer pictures per second lower it. |
| `APPLE_STEREO_AAC_MISSING` | One more audio track with `-c:a aac -ac 2`. |
| `APPLE_ASPECT_RATIOS_DIFFER` | `scale=-2:360` instead of a fixed width: `-2` keeps the shape of the picture. |
| `CAPTIONS_NOT_DECLARED` | `-cc_stream_map "ccgroup:cc,instreamid:CC1,language:en"`, and `ccgroup:cc` for each video in `-var_stream_map`. |
| `CAPTIONS_MISSING` | `-a53cc 1` keeps the captions of the input. libx264 does that by itself, libx265 only in the versions 6.0 to 7.0, and before that not at all. SVT-AV1 and `hevc_videotoolbox` lose them. |
| `APPLE_CAPTIONS_MISSING` | A file with subtitles as one more input, and `-c:s webvtt -var_stream_map "v:0,a:0,s:0,sgroup:subs,language:en"`. Captions that are in the video only have to be declared, with `-cc_stream_map`. |
| `WEBVTT_NO_TIMESTAMP_MAP` | FFmpeg doesn't write this header. Add it below `WEBVTT` in each file: `X-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000` for fMP4, and with `MPEGTS:126000` for MPEG-TS, which FFmpeg starts at 1.4 seconds. |
| `AD_LOUDER`, `LOUDNESS_DIFFERS` | The same `-af loudnorm=I=-24:TP=-2 -ar 48000` for the program, for each ad and for each quality. |
| `RENDITION_DURATION_MISMATCH` | `-shortest` ends all of them with the first one that is over. |
| `TIMESTAMPS_JUMP` | All segments in one run. For parts that come from several runs, `-output_ts_offset` with the seconds of the parts before. |
| `LIVE_WINDOW_TOO_SHORT`, `APPLE_LIVE_WINDOW_SHORT` | `-hls_list_size 150` keeps 15 minutes of six-second segments in the playlist. The default is five segments. |
| `APPLE_LIVE_DATE_MISSING`, `DATERANGE_WITHOUT_PROGRAM_DATE_TIME` | `-hls_flags program_date_time` |
| `MEDIA_SEQUENCE_REGRESSED` | `-hls_flags append_list`: after a restart, FFmpeg goes on where the old playlist ended. |
| `SEC_KEY_IV_REUSED` | `-hls_flags periodic_rekey`, and only two lines in the file for `-hls_key_info_file`. The number of each segment is then its IV. |
| `SEC_KEY_OVER_HTTP` | The first line in the file for `-hls_key_info_file` is the address that players load the key from. Write it with `https`. |
| `DEPRECATED_TAG` | No `-hls_allow_cache`, and `-f hls` instead of `-f segment`, which always writes `EXT-X-ALLOW-CACHE`. |
| `FMP4_SDTP_EMPTY` | Version 8.0 or later, or an update of an older one: 7.1.6, 6.1.7, 5.1.11 or 4.4.9. Until then, `-x265-params bframes=0` avoids it. Finished files only need `perl -pi -e 's/sdtp/free/g' init.mp4`. |
| `APPLE_ATTRIBUTE_MISSING`, `FRAME_RATE_MISSING` | FFmpeg doesn't write `FRAME-RATE`. Add it to each `EXT-X-STREAM-INF` by hand, such as `FRAME-RATE=25.000`. It writes `AVERAGE-BANDWIDTH` from version 7.1, when the stream ends. |
| `VIDEO_RANGE_MISMATCH`, `APPLE_VIDEO_RANGE_MISSING` | FFmpeg doesn't write `VIDEO-RANGE`. Add what the video has to each `EXT-X-STREAM-INF` by hand: `VIDEO-RANGE=PQ` for HDR10, `VIDEO-RANGE=HLG` for HLG, else `VIDEO-RANGE=SDR`. |
| `APPLE_INDEPENDENT_SEGMENTS_MISSING` | `-hls_flags independent_segments` writes it into the playlists of the qualities. Add `#EXT-X-INDEPENDENT-SEGMENTS` to the master playlist by hand. |
| `APPLE_IFRAMES_MISSING` | FFmpeg can't announce I-frame playlists. Let it write MP4 files, and make the stream from them with Shaka Packager or Bento4. |

### All in one command

This makes three qualities and a sound track of its own from a film with 1080 lines. It needs version 7.1 or later, which measures the bitrates:

```sh
ffmpeg -i input.mp4 \
  -map 0:v -map 0:v -map 0:v -map 0:a \
  -c:v libx264 -preset veryfast -pix_fmt yuv420p \
  -force_key_frames "expr:gte(t,n_forced*2)" \
  -filter:v:0 scale=-2:540 -b:v:0 1800k -maxrate:v:0 2200k -bufsize:v:0 2200k \
  -filter:v:1 scale=-2:1080 -b:v:1 5000k -maxrate:v:1 6000k -bufsize:v:1 6000k \
  -filter:v:2 scale=-2:180 -b:v:2 70k -maxrate:v:2 80k -bufsize:v:2 80k \
  -c:a aac -ac 2 -b:a 64k \
  -f hls -hls_time 6 -hls_playlist_type vod \
  -hls_segment_type fmp4 \
  -hls_segment_options movflags=+cmaf+negative_cts_offsets:use_editlist=0 \
  -hls_flags independent_segments -master_pl_name master.m3u8 \
  -var_stream_map "v:0,agroup:audio v:1,agroup:audio v:2,agroup:audio a:0,agroup:audio,language:en,default:yes" \
  quality_%v.m3u8
```

The analyzer finds nothing in the result, and nothing with `--profile cmaf`. With `--profile apple`, it still wants subtitles or captions, a second quality with 1080 lines, and three things that FFmpeg can't write.

### What FFmpeg doesn't write

No option helps with these, up to version 9.1. Add them by hand, or package with another program.

| Missing | What it is for |
|---|---|
| `EXT-X-I-FRAME-STREAM-INF` | Pictures while the viewer seeks. |
| `FRAME-RATE` | Players that choose by frame rate. Apple requires it. |
| `VIDEO-RANGE` | Tells HDR from SDR. Without it, players take the video for SDR. |
| `EXT-X-INDEPENDENT-SEGMENTS` in the master playlist | Players switch faster between qualities. |
| `AUTOSELECT` | Lets players choose a sound or subtitle track by the language of the device. |
| `EXT-X-DISCONTINUITY-SEQUENCE` | Keeps the qualities of a live stream together after a break. |
| `X-TIMESTAMP-MAP` in WebVTT | Subtitles that appear at the right time. |

Two values are too low: from version 7.1, `BANDWIDTH` and `AVERAGE-BANDWIDTH` leave out the sound of an `agroup` when the stream has ended. Add its bitrate to both.

## Shaka Packager

From its [documentation](https://shaka-project.github.io/shaka-packager/html/tutorials/hls.html) and the source code of version 3.9.3. They weren't tried here. A descriptor is what the command has for each input, such as `'in=video.mp4,stream=video,output=video.mp4'`.

| Finding | What to change |
|---|---|
| `APPLE_IFRAMES_MISSING` | `iframe_playlist_name=iframes.m3u8` in the descriptor of each video. |
| `APPLE_TARGET_DURATION`, `APPLE_KEY_FRAMES_RARE`, `CMAF_SEGMENTS_NOT_ALIGNED` | `--segment_duration 6` is the default, but segments only end at key frames. Write one every two seconds in the encoder, in FFmpeg with `-force_key_frames "expr:gte(t,n_forced*2)"`. |
| `APPLE_TARGET_DURATIONS_DIFFER`, `VARIANT_TARGET_DURATIONS_DIFFER` | All inputs in one run, and no `--per_playlist_target_duration`. |
| `APPLE_SEGMENT_START`, `INDEPENDENT_SEGMENT_NO_KEYFRAME`, `CMAF_SEGMENT_NO_KEY_FRAME` | Leave `--segment_sap_aligned` on, as it is by default. |
| `APPLE_INDEPENDENT_SEGMENTS_MISSING`, `APPLE_ATTRIBUTE_MISSING`, `FRAME_RATE_MISSING`, `VIDEO_RANGE_MISMATCH`, `APPLE_VIDEO_RANGE_MISSING` | Version 2.5.0 or later. It writes `EXT-X-INDEPENDENT-SEGMENTS`, `FRAME-RATE` and `VIDEO-RANGE`. |
| `BANDWIDTH_EXCEEDED`, `APPLE_BANDWIDTH_INACCURATE` | No `bandwidth=` in the descriptors. The packager then writes the highest bitrate that it measured. |
| `APPLE_PEAK_TOO_HIGH`, `PLAYBACK_STALLS` | The packager doesn't change the video. Limit its bitrate in the encoder, in FFmpeg with `-maxrate` and `-bufsize`. |
| `APPLE_ONE_BITRATE`, `APPLE_CELLULAR_VARIANT_MISSING` | The packager makes no qualities of its own. Encode one more video, and give it a descriptor. The smallest needs less than 192 kbit/s with its sound, in FFmpeg `-vf scale=-2:180 -b:v 70k -maxrate 80k -bufsize 80k` and `-b:a 64k`. |
| `APPLE_TOP_RESOLUTION_ONCE` | Encode the largest video once more with a lower bitrate, and give it a descriptor. |
| `APPLE_STEREO_AAC_MISSING` | One more audio input, encoded as stereo AAC. In FFmpeg, that is `-c:a aac -ac 2`. |
| `RENDITION_DURATION_MISMATCH` | The packager doesn't cut its inputs. Give them the same length in the encoder, in FFmpeg with `-shortest`. |
| `APPLE_LANGUAGE_MISSING` | `language=en` in the descriptor of each audio and subtitle track. |
| `MEDIA_DUPLICATE_NAME` | Another `hls_name=` in the descriptor of each track of the group. |
| `APPLE_FIRST_VARIANT`, `STARTUP_SLOW` | From version 3.0.0, the order of the descriptors is the order in the playlist. Put the quality with about 2 Mbit/s first. |
| `APPLE_NO_USABLE_KEY`, `DRM_METHODS_DIFFER` | `--protection_scheme cbcs --protection_systems Widevine,PlayReady,FairPlay`. FairPlay needs cbcs, and the default is cenc. |
| `SEC_PARTLY_ENCRYPTED` | `--clear_lead 0`. By default, the first five seconds aren't encrypted. |
| `WEBVTT_IN_MP4` | Subtitles as text: `'in=en.vtt,stream=text,segment_template=text/$Number$.vtt,playlist_name=text/main.m3u8'` |
| `APPLE_CAPTIONS_MISSING` | Subtitles as one more input: `'in=en.vtt,stream=text,language=en,segment_template=text/$Number$.vtt,playlist_name=text/main.m3u8'`. Captions that are in the video only have to be declared, with `--closed_captions`. |
| `WEBVTT_NO_TIMESTAMP_MAP` | The packager only writes this header next to MPEG-TS. Next to fMP4 that starts at 0, the subtitles are in time without it. |
| `CAPTIONS_NOT_DECLARED` | `--closed_captions "channel=CC1,name=English,lang=eng"`, from version 3.5.0. |
| `APPLE_SDH_INCOMPLETE`, `CHARACTERISTIC_UNKNOWN` | `hls_characteristics=public.accessibility.transcribes-spoken-dialog;public.accessibility.describes-music-and-sound` in the descriptor of the subtitles, and `hls_characteristics=public.accessibility.describes-video` in that of an audio description. |
| `APPLE_FORCED_NOT_SELECTED` | `forced_subtitle=1` in the descriptor writes `FORCED=YES` and `AUTOSELECT=YES`. |
| `APPLE_LIVE_DATE_MISSING`, `DATERANGE_WITHOUT_PROGRAM_DATE_TIME` | `--add_program_date_time`, from version 3.5.0. |
| `LIVE_WINDOW_TOO_SHORT`, `APPLE_LIVE_WINDOW_SHORT` | `--time_shift_buffer_depth 1800` keeps half an hour in the playlist, which is the default. |
| `MEDIA_SEQUENCE_REGRESSED` | After a restart, `--hls_media_sequence_number` with the number that comes next. |

## Bento4

From its [documentation](https://www.bento4.com/documentation/) and the source code of version 1.6.0-641. They weren't tried here.

| Finding | What to change |
|---|---|
| `APPLE_TARGET_DURATION`, `APPLE_KEY_FRAMES_RARE`, `APPLE_TARGET_DURATIONS_DIFFER`, `VARIANT_TARGET_DURATIONS_DIFFER`, `CMAF_SEGMENTS_NOT_ALIGNED` | Write a key frame every two seconds in the encoder, in FFmpeg with `-force_key_frames "expr:gte(t,n_forced*2)"`. Then `mp4fragment --fragment-duration 6000` before `mp4-dash.py`, or `mp4-hls.py --segment-duration 6`. |
| `APPLE_IFRAMES_MISSING` | `mp4-dash.py --hls` writes them, and `mp4-hls.py` does with `--hls-version 4` or a later one. |
| `APPLE_ATTRIBUTE_MISSING`, `FRAME_RATE_MISSING` | `mp4-dash.py --hls` instead of `mp4-hls.py`, which doesn't write `FRAME-RATE`. |
| `VIDEO_RANGE_MISMATCH`, `APPLE_VIDEO_RANGE_MISSING` | `mp4-dash.py --hls` writes `VIDEO-RANGE` from version 1.6.0-640. `mp4-hls.py` doesn't. |
| `APPLE_INDEPENDENT_SEGMENTS_MISSING` | Bento4 writes it into the playlists of the qualities. Add `#EXT-X-INDEPENDENT-SEGMENTS` to the master playlist by hand. |
| `APPLE_PEAK_TOO_HIGH`, `PLAYBACK_STALLS` | Bento4 doesn't change the video. Limit its bitrate in the encoder, in FFmpeg with `-maxrate` and `-bufsize`. |
| `APPLE_ONE_BITRATE`, `APPLE_CELLULAR_VARIANT_MISSING` | Bento4 makes no qualities of its own. Encode one more video, and add its file to the command. The smallest needs less than 192 kbit/s with its sound, in FFmpeg `-vf scale=-2:180 -b:v 70k -maxrate 80k -bufsize 80k` and `-b:a 64k`. |
| `APPLE_TOP_RESOLUTION_ONCE` | Encode the largest video once more with a lower bitrate, and add its file to the command. |
| `APPLE_STEREO_AAC_MISSING` | One more audio file, encoded as stereo AAC. In FFmpeg, that is `-c:a aac -ac 2`. |
| `APPLE_CAPTIONS_MISSING` | Subtitles as one more file: `[+format=webvtt,+language=en]en.vtt`. Declare captions that are in the video by hand: `EXT-X-MEDIA` with `TYPE=CLOSED-CAPTIONS`, and its group in each `EXT-X-STREAM-INF`. |
| `RENDITION_DURATION_MISMATCH` | Bento4 doesn't cut its inputs. Give them the same length in the encoder, in FFmpeg with `-shortest`. |
| `FMP4_BRAND_MISSING` | `mp4fragment` keeps the brands of its input and only adds `iso5`. Give the input a later one, in FFmpeg with `-brand iso6`. |
| `APPLE_LANGUAGE_MISSING` | The language before the name of the file: `[+language=en]audio.mp4` |
| `APPLE_NO_USABLE_KEY`, `DRM_SCHEME_MISMATCH` | `mp4-dash.py --hls --encryption-cenc-scheme=cbcs --fairplay-key-uri=skd://example`. FairPlay needs cbcs, and the default is cenc. |
| `SEC_KEY_IV_REUSED` | `mp4-hls.py --encryption-iv-mode sequence`, which is the default. |
| `DEPRECATED_TAG` | No `--allow-cache` for `mp42hls`. |
| `ATTRIBUTE_MISSPELLED` | `+hls_characteristic` writes `CHARACTERISTIC`, without the S at the end (in version 1.6.0-641). Correct it in the master playlist by hand. |

## AWS Elemental MediaConvert

From the [reference of its API](https://docs.aws.amazon.com/mediaconvert/latest/apireference/jobs.html), with the names that a job has in JSON. They weren't tried here.

| Finding | What to change |
|---|---|
| `APPLE_IFRAMES_MISSING` | `IFrameOnlyManifest: INCLUDE` for each video, in `HlsSettings` or `CmfcSettings`. |
| `APPLE_TARGET_DURATION` | `SegmentLength: 6` in the settings of the output group. The default is 10 for HLS and 30 for CMAF. |
| `APPLE_KEY_FRAMES_RARE` | `GopSize: 2` with `GopSizeUnits: SECONDS` in the settings of the codec. |
| `APPLE_TARGET_DURATIONS_DIFFER`, `VARIANT_TARGET_DURATIONS_DIFFER`, `CMAF_SEGMENTS_NOT_ALIGNED` | `SegmentLengthControl: EXACT` in the settings of the output group, and the same `GopSize` in each output. |
| `BANDWIDTH_EXCEEDED`, `APPLE_PEAK_TOO_HIGH`, `PLAYBACK_STALLS` | `MaxBitrate` and `HrdBufferSize` in the settings of the codec limit the peaks. `RateControlMode: CBR` has none. |
| `APPLE_ONE_BITRATE`, `APPLE_CELLULAR_VARIANT_MISSING` | One more output in the same output group. The smallest needs less than 192 kbit/s with its sound. |
| `APPLE_TOP_RESOLUTION_ONCE` | One more output in the same output group, as large as the best one and with a lower `MaxBitrate`. |
| `APPLE_STEREO_AAC_MISSING` | One more output with sound: `Codec: AAC`, and `CodingMode: CODING_MODE_2_0` in `AacSettings`. |
| `APPLE_CAPTIONS_MISSING` | Subtitles in an output of their own, with `DestinationType: WEBVTT`. |
| `APPLE_FMP4_REQUIRED` | An output group for CMAF (`CMAF_GROUP_SETTINGS`) instead of the one for Apple HLS. |
| `APPLE_PARAMETER_SETS_IN_SAMPLES` | `WriteMp4PackagingType: HVC1` in `H265Settings`. The default is `HEV1`. |
| `CMAF_COMPOSITION_INVALID` | `VideoCompositionOffsets: SIGNED` in `CmafGroupSettings`. |
| `RESOLUTION_MISSING` | `StreamInfResolution: INCLUDE` in the settings of the output group. |
| `SEGMENT_DURATION_MISMATCH` | `ManifestDurationFormat: FLOATING_POINT` in the settings of the output group. `INTEGER` rounds the durations. |
| `APPLE_LANGUAGE_MISSING` | `LanguageCode` with `LanguageCodeControl: USE_CONFIGURED` for each audio track, and `LanguageCode` for each caption track. |
| `MEDIA_MULTIPLE_DEFAULTS` | `AudioTrackType: ALTERNATE_AUDIO_AUTO_SELECT_DEFAULT` for one audio track, and `ALTERNATE_AUDIO_AUTO_SELECT` for the others. |
| `CAPTIONS_NOT_DECLARED` | `CaptionLanguageSetting: INSERT` with `CaptionLanguageMappings` in `HlsGroupSettings`. |
| `APPLE_SDH_INCOMPLETE`, `APPLE_ACCESSIBILITY_NOT_SELECTED` | `Accessibility: ENABLED` in `WebvttDestinationSettings` for subtitles. For an audio description, `AudioTrackType: ALTERNATE_AUDIO_AUTO_SELECT` with `DescriptiveVideoServiceFlag: FLAG`. |
| `AD_LOUDER`, `LOUDNESS_DIFFERS` | `AudioNormalizationSettings` with `AlgorithmControl: CORRECT_AUDIO` and the same `TargetLkfs` in all jobs, such as `-24`. |
| `APPLE_NO_USABLE_KEY`, `DRM_SCHEME_MISMATCH` | `EncryptionMethod: SAMPLE_AES` instead of `AES_CTR` in the encryption of the CMAF group. |
| `SEC_KEY_IV_REUSED` | No `ConstantInitializationVector`. The number of each segment is then its IV. |
| `DATERANGE_WITHOUT_PROGRAM_DATE_TIME` | `ProgramDateTime: INCLUDE` in `HlsGroupSettings`. |
| `DEPRECATED_TAG` | `ClientCache: ENABLED`, which is the default. `DISABLED` writes `EXT-X-ALLOW-CACHE`. |

## How it was checked

On December 30, 2026:

- **FFmpeg**: with version 7.1.1 on a Mac. Each row above was a pair of commands and a check of both results. A test of the analyzer runs them again with every change, on Linux with the version of Ubuntu.
- **Shaka Packager, Bento4 and MediaConvert**: read in the documentation, in the source code of the two packagers, and in the description of the API. None of them ran here. So check the stream again after a change, as you would anyway.

The advice for FFmpeg is about its own HLS output. If a stream was only encoded with it, the packager behind it decides about segments and playlists.

Other programs have no settings here yet, such as GPAC, GStreamer, Apple's tools and AWS Elemental MediaPackage. If you know which of their options corrects a finding, [say so in an issue](https://github.com/serrss/hls-ai-analyzer/issues/new/choose).
