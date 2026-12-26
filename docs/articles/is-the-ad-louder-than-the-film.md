<!-- {"date": "2026-12-26", "about": "Two sounds with the same peak can be ten decibels apart for your ears. How to measure loudness with FFmpeg, what to compare an ad with, the trap in mono files, and how to do it for an ad inside of an HLS stream."} -->

# Is the ad louder than the film?

Everybody on the sofa knows the answer. A volume meter often doesn't. This is how to get a number for it with FFmpeg, first for two files, and then for an ad in the middle of a stream.

To follow along, make two sounds. The film is quiet for a minute, and a door slams after 20 seconds. The ad is loud from the first to the last second:

```sh
ffmpeg -f lavfi -i "anoisesrc=color=pink:seed=1:sample_rate=48000:duration=60,tremolo=f=3:d=0.8,volume='if(between(t,20,20.1),1.1,0.34)':eval=frame,alimiter=limit=0.9:level=false" -ac 2 film.wav
ffmpeg -f lavfi -i "anoisesrc=color=pink:seed=2:sample_rate=48000:duration=15,tremolo=f=5:d=0.3,volume=0.85,alimiter=limit=0.9:level=false" -ac 2 ad.wav
```

## The peak says nothing

| File | Peak | Average | Loudness |
|---|---|---|---|
| `film.wav` | -7.1 dB | -30.0 dB | -27.4 LUFS |
| `ad.wav` | -6.6 dB | -19.9 dB | -17.4 LUFS |

By their peaks, the two are nearly the same. The door reaches as high as the ad does. But it takes a tenth of a second, and the ad is there for all of its fifteen seconds.

The average comes closer, and it has two mistakes of its own:

- **It counts silence.** With a minute of silence behind it, the same film has an average of -33.1 dB instead of -30.0. No part of it got quieter. Its loudness is -27.5 LUFS, almost as before.
- **It counts what people hardly hear.** A tone of 40 Hz and one of 3000 Hz can have the same average, here -26.0 dB. One is a faint hum, and the other one hurts. Their loudness is -29.3 and -19.9 LUFS.

## Loudness

LUFS is the unit that broadcasters use, and [ITU-R BS.1770](https://www.itu.int/rec/R-REC-BS.1770/en) says how to measure it. It weighs each frequency by how well people hear it, adds up the channels, and leaves out silence and very quiet parts. FFmpeg can do that:

```sh
ffmpeg -hide_banner -nostats -i ad.wav -af ebur128 -f null - 2>&1 | grep 'I:' | tail -1
```

```text
    I:         -17.4 LUFS
```

`I` is the integrated loudness, one number for the whole file. A difference of 1 LU is 1 dB, so this ad is 10 LU louder than the film.

## Measure both

European broadcasters [ask for -23 LUFS](https://tech.ebu.ch/publications/r128). An ad with exactly that number fits a program that has it, too. After the film above, it is 4 LU too loud. The number of the ad alone can't tell you that, and neither can its delivery note.

Measure all of the film, or a lot of it. The minute before the ads may be the quietest scene, or a car chase.

How much is too much? In the United States, a law from 2010 is against louder ads on TV, and [California has the same rule for streaming](https://california.public.law/codes/business_and_professions_code_section_22776) since July 2026. For your own tests, pick a limit and keep it. The analyzer warns from 2 LU.

## The trap in mono files

Many ads have only one channel. Make one from the ad above, and measure it:

```sh
ffmpeg -i ad.wav -af "pan=mono|c0=c0" mono.wav
ffmpeg -hide_banner -nostats -i mono.wav -af ebur128 -f null - 2>&1 | grep 'I:' | tail -1
ffmpeg -hide_banner -nostats -i mono.wav -af ebur128=dualmono=true -f null - 2>&1 | grep 'I:' | tail -1
```

```text
    I:         -20.4 LUFS
    I:         -17.4 LUFS
```

The first number says that it got 3 LU quieter. In the living room it didn't, because the TV plays one channel on both speakers. `dualmono=true` counts it that way.

## An ad inside of a stream

In HLS, an ad is a few segments like all others. The playlist usually says where they are:

```sh
grep -nE 'CUE|DISCONTINUITY|DATERANGE' stream.m3u8
```

```text
15:#EXT-X-DISCONTINUITY
16:#EXT-X-CUE-OUT:15
25:#EXT-X-DISCONTINUITY
26:#EXT-X-CUE-IN
```

Load the segments between these lines. If they are MPEG-TS, put them into one file and measure that:

```sh
cat ad/*.ts > ad.ts
ffmpeg -hide_banner -nostats -i ad.ts -af ebur128 -f null - 2>&1 | grep 'I:' | tail -1
```

```text
    I:         -17.9 LUFS
```

It isn't -17.4 because the sound is AAC now, and that changes it a little. The film has -28.0 in the stream. For fragmented MP4, the file from `EXT-X-MAP` has to come first: `cat init.mp4 1.m4s 2.m4s > ad.mp4`. Encrypted segments have to be decrypted before.

## Let a program do it

The analyzer finds the ads in the playlist, loads them and a good part of the program, decrypts them if it has to, and compares:

```sh
hls-analyzer --no-ai --loudness stream.m3u8
```

```text
WARNING  AD_LOUDER  stream.m3u8:18
         The ad break at 0:30 is 10.1 LU louder than the program: -17.9 LUFS,
         and the program has -28.0 LUFS. (ITU-R BS.1770, EBU R 128)

Loudness
  Program                        1:00 measured   -28.0 LUFS
  Break at 0:30, EXT-X-CUE-OUT   0:15            -17.9 LUFS   +10.1 LU
```

With several ads in a break, it shows each one. That matters: an ad that is 5 LU too loud, next to three that are right, makes the whole break less than 2 LU louder. [Ads louder than the program](../loudness.md) has the details.

## Make it quieter

```sh
ffmpeg -i ad.wav -af loudnorm=I=-27:TP=-1:dual_mono=true -ar 48000 quieter.wav
```

Now the ad has -27.0 LUFS, and so does the mono file with the same command. Without `dual_mono=true`, the mono file ends at -24.0, which is the trap from above again. `-ar 48000` is there because the filter works with 192 kHz inside and would leave the file like that.

Do this before the ad goes into the stream, and once for each program level that you have. Better still, give your programs the same level. Then one version of the ad is enough, and nobody has to reach for the remote when the next film begins, either.
