<!-- {"date": "2026-12-24", "about": "A stream stopped for one viewer an hour ago and is fine now. How to record what the player really got as a HAR file, read it with jq, and tell a slow connection from a broken cache."} -->

# It stopped for one viewer. What now?

"The picture froze at about six." You open the stream, and it plays. The monitoring shows nothing. A live playlist from an hour ago is gone, and so is the proof of what went wrong.

It isn't gone if somebody records it. Every browser can save what a page loaded, with the time, the status and often the content of each answer. That file says what this viewer's player got, which no check from your office can.

## Record it

1. Open the page with the player, then the developer tools, tab *Network*.
2. Reload the page and play until the problem shows.
3. Export the list as a HAR file. Chrome, Edge, Firefox and Safari all have a button or a menu for it.

> A HAR file can contain cookies and tokens of the person who recorded it. Handle it like a password, and delete it when you're done.

## Read it

A HAR file is JSON, so [jq](https://jqlang.org) can make a list of it. The recording here is an example made for this page, with a live stream in segments of six seconds:

```sh
jq -r '.log.entries[] | "\(.startedDateTime[11:19])  \(.response.status)  \(.time / 1000)s  \(.request.url | split("/") | last)"' session.har
```

```text
18:00:00  200  0.14s  index.m3u8
18:00:00  200  1.1s  102.ts
18:00:01  200  1.2s  103.ts
18:00:02  200  1s  104.ts
18:00:06  200  0.12s  index.m3u8
18:00:06  200  1.3s  105.ts
18:00:12  200  0.13s  index.m3u8
18:00:12  200  6.9s  106.ts
18:00:18  200  0.12s  index.m3u8
18:00:19  200  7.4s  107.ts
18:00:24  200  0.15s  index.m3u8
18:00:26  200  0.12s  index.m3u8
18:00:26  503  0.3s  108.ts
18:00:30  200  0.13s  index.m3u8
18:00:30  200  1.2s  109.ts
```

Three things are in there, and only one of them has a red status.

**Two slow segments.** 106.ts took 6.9 seconds and 107.ts took 7.4. Each has six seconds of video, so the player used up more than it got. One such segment is no problem, because there is a buffer. Several in a row use it up.

**A failed segment.** 108.ts was answered with 503. Players try again or leave it out, and with a full buffer nobody notices. After two slow segments, there is less time left to wait.

**A playlist from the past.** This one has no wrong status at all. It only shows when you look into the playlists.

## Look into the playlists

Each playlist of a live stream has a number for its first segment, and it may only grow:

```sh
jq -r '.log.entries[] | select(.request.url | test("[.]m3u8")) | .response.content as $c
  | (if $c.encoding == "base64" then $c.text | @base64d else $c.text end) as $text
  | "\(.startedDateTime[11:19])  \($text | capture("MEDIA-SEQUENCE:(?<n>[0-9]+)").n)"' session.har
```

```text
18:00:00  100
18:00:06  101
18:00:12  102
18:00:18  103
18:00:24  101
18:00:26  104
18:00:30  105
```

At 18:00:24 it goes back from 103 to 101. The server didn't rewind the stream. An answer like this usually comes from another cache or another origin that is some seconds behind, and the next request reaches the right one again. For the player it is a playlist without anything new, and it has to ask again.

That can also be why your own test looks fine: your requests may go to another cache.

## Let a program do it

The analyzer reads the same file, compares every playlist with the one before, and requests nothing from the network:

```sh
hls-analyzer --no-ai --redact session.har
```

```text
ERROR    RECORDED_REQUEST_FAILED  108.ts
         1 of 8 segment request(s) of the player failed with HTTP 503, the first at 2026-12-20 18:00:26 UTC.
ERROR    MEDIA_SEQUENCE_REGRESSED  index.m3u8
         EXT-X-MEDIA-SEQUENCE went backwards from 103 to 101. (RFC 8216 §6.2.2)
WARNING  RECORDED_SEGMENTS_SLOW  107.ts
         2 of 7 segments took longer to download than to play, which empties the player's buffer.
         The slowest took 7.4s for 6.0s of media.
```

`--redact` keeps the tokens it recognizes out of the report, so you can send that instead of the recording. [Recordings of a player](../recordings.md) has the details.

## Whose fault is it?

| What the recording shows | Where to look |
|---|---|
| Segments are slow, playlists are fast | The viewer's connection, or a CDN that has to fetch segments from far away. Compare with somebody else at the same time. |
| Only the first request for each segment is slow | The CDN: the segment wasn't in its cache yet. |
| 404 for the newest segment | The packager publishes the playlist before the segment is there. |
| The sequence number goes back, or the same playlist comes again | Caches or origins that aren't in step. [A live stream can stop while every request succeeds](when-a-live-stream-stops.md) is about that. |
| Everything is fast and complete | The player or the device. The recording clears the network, which is worth knowing. |

If you can't reach the viewer's page, the [player on this project's website](https://hls-ai-analyzer.com/player) plays any stream that allows it and saves the session as a HAR file. Nothing is uploaded, so you can send somebody the link and ask for the file.
