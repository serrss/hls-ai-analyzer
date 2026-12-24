<!-- {"date": "2026-12-24", "about": "Viewers can go back in a live stream as far as its playlist reaches, and players load that playlist again every few seconds. What four hours cost a real player on a slow connection, and how to pay almost nothing."} -->

# What it costs to rewind a live stream

Viewers can go back in a live stream as far as its playlist reaches. With segments of six seconds, four hours are 2,400 of them. Such a list would be no problem if a player loaded it once. But as long as a stream is live, the player [asks for it again](https://datatracker.ietf.org/doc/html/rfc8216#section-6.3.4) after each segment. It gets all 2,400 entries to learn about a single new one.

## How large the list gets

That depends on what it says about each segment. A name like `segment_97606.ts` is short. Some packagers add a date, and many CDNs want a signature, so that an address stops working after a while:

```text
#EXT-X-PROGRAM-DATE-TIME:2026-12-24T08:00:36.000Z
#EXTINF:6.00000,
segment_97606.ts?expires=1798200000&signature=0449d1971e63c244591332a5a11375ef552f14d7fe604d07761b819edc095bb4
```

This is the size of a playlist with such entries, and the bitrate it takes to load it every six seconds:

| Window | Segments | Size | Bitrate |
|---|---:|---:|---:|
| 10 minutes | 100 | 18 KB | 0.02 Mbps |
| 1 hour | 600 | 107 KB | 0.14 Mbps |
| 4 hours | 2,400 | 427 KB | 0.57 Mbps |
| 12 hours | 7,200 | 1.3 MB | 1.7 Mbps |
| 24 hours | 14,400 | 2.6 MB | 3.4 Mbps |

When the sound has a playlist of its own, it is just as long and comes on top.

## What the viewer sees of it

To find out, hls.js played such a stream in Chrome for 100 seconds: a window of four hours, video of 640x360 with 0.85 Mbps, and a connection of 1.2 Mbps. That is 40% more than the video needs.

| How the playlist came | Playlists | First picture | Stops | Stopped for |
|---|---:|---:|---:|---:|
| as it is | 7.3 MB | 8.7 s | 11 | 26 s |
| with gzip | 1.9 MB | 5.4 s | 0 | 0 s |
| with gzip and delta updates | 0.1 MB | 5.4 s | 0 | 0 s |

Without compression, almost half of all bytes were playlists. The picture stopped every few seconds, and at the end the viewer was 44 seconds behind the live edge in place of 20. The player also measured a connection of 0.63 Mbps, because the rest was busy with the list. In a stream with several qualities, it would have to take a smaller one.

On a fast connection, nobody notices. The bytes are the same, though: 7.7 MB of playlists came with 12.1 MB of video.

## Compress it

[RFC 8216](https://datatracker.ietf.org/doc/html/rfc8216#section-6.2.1) says that servers should send playlists with gzip to players that accept it, and Apple's [authoring specification](https://developer.apple.com/documentation/http-live-streaming/hls-authoring-specification-for-apple-devices) requires it. To see whether yours does, count the bytes twice:

```sh
curl -s -o /dev/null -w '%{size_download}\n' https://example.com/live/720p.m3u8
curl -s -o /dev/null -w '%{size_download}\n' -H 'Accept-Encoding: gzip' https://example.com/live/720p.m3u8
```

For the stream above, the answers are 427281 and 105614. When you get the same number twice, nothing is compressed. In nginx that is easy to miss, because `gzip on` alone [is only for HTML](https://nginx.org/en/docs/http/ngx_http_gzip_module.html#gzip_types):

```text
gzip on;
gzip_types application/vnd.apple.mpegurl audio/mpegurl;
gzip_proxied any;
gzip_vary on;
```

`gzip_proxied` matters behind a CDN. Without it, nginx doesn't compress when a request comes through a proxy that says so in a `Via` header.

## Give all segments the same signature

gzip shortens what repeats, and a signature doesn't. These are the same four hours with other entries:

| Each segment has | Size | With gzip |
|---|---:|---:|
| a name | 82 KB | 6 KB |
| a name and a date | 202 KB | 14 KB |
| a name, a date and the signature that all have | 427 KB | 15 KB |
| a name, a date and a signature of its own | 427 KB | 106 KB |

So the dates can stay, and even a long signature costs next to nothing when it is the same on each line. It is the 2,400 different ones that remain. In Amazon CloudFront, for example, one signature covers a whole folder when its [policy has a wildcard](https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/private-content-creating-signed-url-custom-policy.html). For the files of an HLS stream, Amazon recommends [signed cookies](https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/private-content-choosing-signed-urls-cookies.html). Then the addresses need no signature at all.

## Send only what is new

A player that loaded the list six seconds ago knows all of it except for one segment. The [draft of the next HLS edition](https://datatracker.ietf.org/doc/html/draft-pantos-hls-rfc8216bis#section-6.2.5.1) lets it say so. A server that supports this writes `CAN-SKIP-UNTIL` into the playlist. The player then adds `_HLS_skip=YES` to the address and gets one line for everything old:

```text
#EXTM3U
#EXT-X-VERSION:9
#EXT-X-TARGETDURATION:6
#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=36
#EXT-X-MEDIA-SEQUENCE:97604
#EXT-X-SKIP:SKIPPED-SEGMENTS=2394
```

The last six segments follow. That makes 513 bytes in place of 105,614, and a window of 24 hours needs no more. Only the first load is still the whole list. These delta updates came together with low latency, but every live playlist may offer them. hls.js asked for them each time after the first load without any setting.

The packager has to support them, because a plain web server can't leave out segments. A cache in front of it must keep the answers with and without `_HLS_skip` apart.

## Check your stream

The analyzer asks for the largest playlist a second time and looks whether it comes compressed. This is one of Apple's rules, so it needs the profile for them:

```sh
hls-analyzer --no-ai --profile apple https://example.com/live/master.m3u8
```

```text
ERROR    APPLE_PLAYLIST_NOT_COMPRESSED  main.m3u8
         The server doesn't compress playlists. This one has 417 KB,
         and players load live playlists again and again. Apple requires gzip.
```

It counts 1,024 bytes as one KB, so these are the 427 KB from above. With `--watch 5m`, it also asks for delta updates and compares them with the full playlist. A wrong number in `SKIPPED-SEGMENTS` would move every segment for the viewers.

## How this was measured

- A script made the playlists. The signatures are HMAC-SHA256 with 64 characters, and the compression is gzip at level 6. nginx uses level 1 unless you change it, which makes 107 KB in place of 106.
- The player was hls.js 1.7.5 with its default settings. Chrome slowed the connection down. A real one also changes from second to second and loses packets.
- Each run on the slow connection was done twice. The playlist as it is led to 11 stops and 26 seconds both times.
