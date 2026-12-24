<!-- {"date": "2026-12-23", "about": "Why a live HLS stream freezes although the server answers every request with 200, how to see it with curl, and how to get an alert before viewers notice."} -->

# A live stream can stop while every request succeeds

The server is up. Every request gets an answer with status 200, within milliseconds. The monitoring is green, and the picture stands still.

## A playlist that says nothing new

A live stream is a playlist that the player loads again and again. Each time it expects new segments at the end. If the same playlist comes back, nothing has failed as far as HTTP is concerned, but the player has nothing left to play once its buffer is empty.

[RFC 8216](https://www.rfc-editor.org/rfc/rfc8216#section-6.2.1) says how long that may take: a new version with at least one new segment has to appear no later than 1.5 times the target duration after the one before. With segments of six seconds, that is nine seconds. Players usually start about three segments before the end of the playlist, so they have some 18 seconds until the picture stops.

## Look twice

One look at a playlist can't show this. Two can:

```sh
curl -s https://example.com/live/720p.m3u8 | tail -2
sleep 10
curl -s https://example.com/live/720p.m3u8 | tail -2
```

If the last segment has the same name both times, find out who holds the old copy. The response headers help: an `Age` that is higher than the target duration, or a `Cache-Control` that allows more, means that a cache in between answers for an origin that has moved on. If the origin has the same old playlist, the packager has stopped.

## One quality of five

It is harder to see when only one playlist stops. The 1080p video goes on, and the 720p one doesn't. Somebody who watches at the office on a good connection sees nothing wrong. Viewers whose player steps down to 720p get a frozen picture. The same happens with sound: the picture goes on for a while, then everything stops.

So all playlists of a stream have to be watched together, and compared with each other. The analyzer does that:

```sh
java -jar hls-analyzer.jar --no-ai --watch 5m https://example.com/live/master.m3u8

· 13:14:49 WARNING STREAM_STALLED, 1280x720 3.00 Mbps: No new segment for 6s (more than 3 x the 2s target duration).
· 13:14:51 ERROR PLAYLIST_FALLS_BEHIND, 1280x720 3.00 Mbps: This playlist got 8 s of new media while 640x360 0.90 Mbps got 16 s. Playback stops when the player needs the rest.
```

[`STREAM_STALLED`](https://hls-ai-analyzer.com/checks/STREAM_STALLED) is the playlist that says nothing new. [`PLAYLIST_FALLS_BEHIND`](https://hls-ai-analyzer.com/checks/PLAYLIST_FALLS_BEHIND) also catches the one that still grows, but too slowly. [`LIVE_PLAYLIST_CACHED`](https://hls-ai-analyzer.com/checks/LIVE_PLAYLIST_CACHED) warns about the cache before anything stops. To try it without installing anything, [watch a stream in the browser](https://hls-ai-analyzer.com/live). The page has an example whose stream has problems.

## Get an alert

For a channel that is always on, let it run and write its numbers for Prometheus:

```sh
java -jar hls-analyzer.jar --no-ai --streams channels.txt --watch 24h \
  --metrics /var/lib/node_exporter/hls.prom
```

The number that matters most is how much new media each playlist gets per second. For a healthy live stream it is 1. Anything below means that players come closer and closer to a stop, even if no single reload looks wrong:

```text
rate(hls_playlist_media_seconds_total[5m]) < 0.9
```

The repository has [alert rules and a Grafana dashboard](../../examples/prometheus) with this and a few more, among them one that says when the watch itself has ended. Without that one, a monitor that was killed looks just like a stream without problems. If you don't use Prometheus, `--webhook` sends the same problems to Slack, Discord or any other address.
