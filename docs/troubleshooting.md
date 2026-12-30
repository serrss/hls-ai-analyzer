# When something doesn't work

## The stream can't be loaded

| Message | What to do |
|---|---|
| `could not fetch …: HTTP 401` or `403` | The server wants a login or a signed address. Send what your player sends, such as `--header 'Authorization: Bearer …'` or `--header 'Referer: https://example.com/'`. Signed addresses run out, so take a fresh one. |
| `could not fetch …: HTTP 404` | The address is wrong, or the live stream has ended. Open it in a browser. |
| `cannot resolve host …` | The name doesn't exist, or your network can't see it. A CI job often can't reach what your office can. |
| `refusing to fetch …: it resolves to a private, loopback or link-local address` | A public playlist named an address in a private network. The analyzer doesn't follow that, because a hostile playlist could use it to look around in your network. Start from an address in that network, and it works. |
| `timed out` | The server was silent for 15 seconds. `--timeout 60` waits longer. |
| `MISSING_EXTM3U`, together with `PLAYLIST_CONTENT_TYPE` | The answer isn't a playlist but a web page, often a login or an error message with status 200. Open the address in a browser. |

The exit code is 3 when the stream couldn't be loaded, so a script can tell this from a stream with mistakes. A web page in its place gives 1.

## It works in my browser, but the analyzer finds errors

Players forgive a lot, and each one forgives something else. What hls.js skips can stop an iPhone, and what one player shows after a second can take ten in another. An `ERROR` means that a rule is broken which players may rely on. `--explain CODE` says which.

If you decide to live with it, `--ignore CODE` leaves it out.

## It plays in an app or in VLC, but not on my web page

Then the servers probably don't let the page load it. Browsers ask for that permission (CORS), and nothing else does. `--origin https://www.example.com`, with the address of your page, says [which server is missing it](players.md#on-a-web-page). [An article](articles/plays-in-vlc-not-on-your-page.md) shows what players say about it, and how to look for it with curl.

If the servers are fine, it can be the format. `--players hls.js,shaka,video.js` says whether the player on the page [knows what the stream needs](players.md).

## It plays everywhere, but not on Apple devices

`--players apple` compares the stream with [what Apple's player knows](players.md). HEVC in fragmented MP4 is supported, but two habits of FFmpeg get in its way:

- **The codec is called `hev1`**, and some Apple devices show no picture. `-tag:v hvc1` gives it the name that they know.
- **The initialization section has an empty `sdtp` box** (`FMP4_SDTP_EMPTY`), and neither Safari nor an app opens the stream. FFmpeg wrote it for HEVC from x265 and for AV1 from SVT-AV1, with their default settings. [The fix](https://github.com/FFmpeg/FFmpeg/commit/4b6f6af384a76b8ca1cbb4fdde734ffaf111a934) is in 8.0, 7.1.6, 6.1.7, 5.1.11 and 4.4.9, so an update is enough for new streams.

For the streams that you have, nothing has to be encoded again. Players skip a box with the name `free`, which has the same length:

```sh
perl -pi -e 's/sdtp/free/g' init.mp4
```

That changes four bytes, and only the initialization sections have to be uploaded again. [An article](articles/twelve-bytes-that-keep-hevc-off-apple-devices.md) shows what the players say, which encoders are affected, and how to repair a whole folder. [What to change in the packager](packagers.md#ffmpeg) has more settings of FFmpeg, and one command with all of them.

## I think a finding is wrong

That can happen, and it is a bug. Please [report it](https://github.com/serrss/hls-ai-analyzer/issues/new/choose) with the smallest playlist that shows it, `example.com` in place of your addresses, and what you expected. Wrong findings are fixed first, because they cost the most trust.

## Segments aren't checked

- `ffprobe was not found or didn't start`: install FFmpeg, or name the program with `--ffprobe /path/to/ffprobe`. When `ffprobe -version` works, run the check once more: it had no answer within 30 seconds. Without ffprobe, durations, codecs and picture sizes aren't compared.
- Only the first segment of each playlist is downloaded unless you ask for more: `--segments 3 --sample spread`.
- With DRM, the picture itself can't be decoded, so `--content` and `--quality` leave those segments out.
- `--quality` without VMAF: the FFmpeg of Debian, Ubuntu and the Docker image is built without it. The one from Homebrew has it.

## It takes long

Most of the time goes into downloads. These options make a run shorter:

- `--variants first` checks one quality, `--segments 0` only the playlists.
- `--jobs 8` checks more playlists at the same time. The default is 4.
- `--content` and `--quality` decode video, which takes seconds to minutes. `--loudness` loads up to ten minutes of sound, and `--subtitles` up to 300 files of each language. Leave them out when you don't need them.

## The AI review is missing

The end of the report says why:

- `AI review skipped: set OPENAI_API_KEY …`: no provider has a key. Set one, use a [local model](ai-review.md#choose-a-model), or add `--no-ai`.
- `the checks found nothing to explain`: a stream without findings isn't sent. There is nothing to explain, and a small model [made problems up](ai-review.md#how-often-is-a-model-wrong) when it was asked.
- `returned HTTP 404`: the provider doesn't know the model. It may have been retired, so choose another one with `--model`.
- `returned HTTP 401` or `429`: the key is wrong, or its limit is used up.

## The pages on the website can't load my stream

A browser only lets a page read another server's playlist if that server allows it (CORS, the header `Access-Control-Allow-Origin`). Paste the text of the playlist or drop the files on [the page](https://hls-ai-analyzer.com/check) instead, or use the command line, which has no such limit.

## Something else

[Open an issue](https://github.com/serrss/hls-ai-analyzer/issues/new/choose) with the command, the version (`hls-analyzer --version`) and what you see. Please leave out tokens and addresses that aren't public. For a security problem, read [SECURITY.md](../SECURITY.md) first.
