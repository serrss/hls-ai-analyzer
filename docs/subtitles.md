# Subtitles

```sh
hls-analyzer --no-ai --subtitles https://example.com/master.m3u8
```

Without an option, the analyzer checks that every subtitle playlist can be loaded and is as long as the video. Nobody notices there that the German subtitles are French. `--subtitles` reads their text and looks for what viewers would see at once:

```text
Findings
  WARNING  SUBTITLES_LANGUAGE_DIFFERS  de/index.m3u8
           The subtitles "Deutsch" (de) are in French, but LANGUAGE says German. It looks as if they were swapped with "Français" (fr).
  WARNING  SUBTITLES_LANGUAGE_DIFFERS  fr/index.m3u8
           The subtitles "Français" (fr) are in German, but LANGUAGE says French. It looks as if they were swapped with "Deutsch" (de).

Subtitles
  English    en   English   120 texts   until 11:54   13 characters/s
  Deutsch    de   French    120 texts   until 11:54   15 characters/s
  Français   fr   German    120 texts   until 11:54   15 characters/s
  The language is recognized by the words and letters of the text. The reading speed is the median.
```

| Finding | What it means |
|---|---|
| `SUBTITLES_LANGUAGE_DIFFERS` | The text is in another language than the playlist says. Usually two files were given to the packager in the wrong order. |
| `SUBTITLES_INCOMPLETE` | A long part has no text, and the other languages have a lot there. The file of an older cut, or the first half only. Songs and sounds in brackets don't count, because not every translation has them. |
| `SUBTITLES_TEXT_BROKEN` | Viewers see `mÃ¼ssen` instead of `müssen`, `&amp;` instead of `&`, or codes of another format, such as `{\an8}`. |
| `SUBTITLES_DOUBLED` | The same text is there twice with slightly different times, often on both sides of a segment boundary. Players leave out a repeated text only if its times are the same. |
| `SUBTITLES_TOO_FAST` | Many texts are gone before most people have read them. Guides for subtitles allow 15 to 20 characters a second, and this begins at 25. Live captions that grow word by word don't count. |

## How the language is recognized

By letters, for languages such as Greek, Hebrew, Thai or Korean, and by the words that everybody uses all the time for those that share an alphabet. It takes no AI and no network.

The analyzer would rather say nothing than something wrong:

- A text needs at least 80 words, or 300 letters in an alphabet of its own. Subtitles for signs and songs often have less.
- Languages that are much alike count as one, such as Norwegian and Danish, Croatian and Serbian, or Indonesian and Malay.
- A text in two languages at once, for example French over Dutch, counts as neither.
- When it isn't clear, the table shows no language, and there is no finding.

It can't tell Brazilian from European Portuguese, or subtitles for the deaf from others.

## What is read

WebVTT, and IMSC (TTML) in fragmented MP4. Of a playlist with more than 300 files, 300 are read, spread from the first to the last. Closed captions inside of the video (CEA-608 and CEA-708) aren't read; [where captions get lost](articles/where-captions-get-lost.md) says how to find those. Pictures aren't, either.

In a live stream, only what is in the playlist right now can be read. That is often too short to recognize the language. For a channel, use it on a recording of the program, or on the playlist for rewinding.

It works with a [recording of a player](recordings.md), too, as far as the player has loaded the subtitles.

## In CI

All five are warnings or hints, so they don't fail a build by default. For a catalog, `--fail-on warning` stops a title with swapped subtitles before it is published:

```sh
hls-analyzer --no-ai --subtitles --fail-on warning --json report.json https://example.com/master.m3u8
jq -r '.subtitles.tracks[] | "\(.name)  \(.language)  \(.foundLanguage // "not clear")"' report.json
```
