# Ads louder than the program

```sh
hls-analyzer --no-ai --loudness https://example.com/master.m3u8
```

Viewers notice at once when an ad is much louder than the film. In the United States, a law from 2010 is against it on TV. California has had [the same rule for streaming](https://california.public.law/codes/business_and_professions_code_section_22776) since July 1, 2026, and [is extending it](https://www.gov.ca.gov/2026/09/28/governor-newsom-signs-commonsense-legislation-to-make-your-life-easier/) to music and podcasts. `--loudness` measures the program and each ad in the stream the way broadcasters do, and compares them. It needs `ffmpeg`.

```text
Findings
  WARNING  AD_LOUDER  720p.m3u8:18
           The ad break at 0:30 is 9.0 LU louder than the program: -21.8 LUFS, and the program has -30.8 LUFS. (ITU-R BS.1770, EBU R 128)

Loudness
  Program                        1:00 measured   -30.8 LUFS
  Break at 0:30, EXT-X-CUE-OUT   0:30            -21.8 LUFS   +9.0 LU
    Ad 1                         0:15            -22.9 LUFS   +7.9 LU
    Ad 2                         0:15            -21.2 LUFS   +9.6 LU
  Integrated loudness, as ITU-R BS.1770 and EBU R 128 define it. A difference of 1 LU is 1 dB.
```

The first ad has -23 LUFS, which is just what [European broadcasters](https://tech.ebu.ch/publications/r128) ask for. It is still far too loud here, because the program is quiet. Only the comparison shows that.

## What is measured

- **The program**: up to ten minutes, in pieces from the whole playlist. What counts is its average, and not the scene before the ads.
- **The ads**: each one in full, up to three minutes. Of a video on demand, these are the first five breaks. Of a live stream, they are the last five that are still in the playlist.
- **The sound that most viewers hear**: AAC, in the language that players choose by themselves. How loud Dolby Digital gets depends on the device.

The number is the integrated loudness by [ITU-R BS.1770](https://www.itu.int/rec/R-REC-BS.1770/en), in LUFS. Silence and very quiet parts don't count. More than 2 LU above the program is a finding, for a whole break or for one ad in it. These 2 LU are the analyzer's own limit, and not that of a law or a standard. The table shows every difference, so you can use your own.

Streams with AES-128 are decrypted for it. A stream with DRM can't be measured.

## How the ads are found

| Sign in the playlist | |
|---|---|
| `EXT-X-CUE-OUT` and `EXT-X-CUE-IN` | Most packagers write these tags, although no standard has them. If a live playlist begins in the middle of a break, `EXT-X-CUE-OUT-CONT` says how much of it is over. |
| `EXT-X-DATERANGE` with `SCTE35-OUT` | The way of the specification. |
| [Interstitials](ads-and-steering.md#ads-as-interstitials) | The ads are loaded from the ad server, as a player does. The server may count that. `--interstitials` says how many. |
| Files from another folder between two discontinuities | For streams that don't say where their ads are. |

If the markers are only in the playlists of the video, the same time in the sound is measured. A break without an end is as long as its first tag says. If the tag has no length either, and more than ten minutes follow, it is left out. When no ads are found, a note says so.

## What to do about it

Bring each ad to the loudness of your program before it goes into the stream. This is one way with FFmpeg, for a program with -31 LUFS:

```sh
ffmpeg -i ad.mp4 -c:v copy -af loudnorm=I=-31:TP=-1:dual_mono=true -ar 48000 ad-31.mp4
```

After that, the two ads above have -31.1 and -31.0 LUFS, and the finding is gone.

- **Mind mono files.** One channel comes out of two speakers, so a mono ad is 3 LU louder than a measurement of the file says. The analyzer counts that, and so does `dual_mono=true`.
- **Ask for the loudness of your ads, not only for a limit.** Ads from several sources differ among themselves. The table shows each one.
- **Better, bring the program to a common level, too.** Then viewers don't have to reach for the volume when they change the channel.

[Is the ad louder than the film?](articles/is-the-ad-louder-than-the-film.md) goes through the measurement by hand, with FFmpeg only.

## What it can't say

This is a measurement for your own tests. It doesn't prove that you keep a law or a contract, and it isn't legal advice.

For long programs, the American guide ATSC A/85 [measures the part that people listen to](https://www.nab.org/documents/resources/CALMBestPractices.pdf), which is usually the dialog. The analyzer measures all of the sound. A film with loud music can get a higher number that way, and its ads a smaller difference. It also doesn't look at how loud a single moment is.

## In CI

A louder ad is a warning. `--fail-on warning` makes it the end of a build, and the JSON report has all numbers:

```sh
hls-analyzer --no-ai --loudness --fail-on warning --json report.json https://example.com/master.m3u8
jq -r '.loudness.breaks[].ads[] | "\(.louderBy) LU  \(.uri)"' report.json
```
