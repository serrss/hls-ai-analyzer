# Live streams

A live playlist can be correct each time you look and still go wrong from one load to the next. `--watch` loads all live playlists of the stream again and again, as a player would, and compares each answer with the one before:

```sh
hls-analyzer --no-ai --watch 5m https://example.com/live/master.m3u8
```

A fault appears the moment it happens, with the time:

```text
· 13:14:49 WARNING STREAM_STALLED, 1280x720 3.00 Mbps: No new segment for 6s (more than 3 x the 2s target duration).
· 13:14:51 ERROR PLAYLIST_FALLS_BEHIND, 1280x720 3.00 Mbps: This playlist got 8 s of new media while 640x360 0.90 Mbps got 16 s. Playback stops when the player needs the rest.
· 13:15:09 ERROR SEGMENT_CHANGED, English (a): Segment with media sequence 415 changed between reloads (audio/415.ts -> audio/415-new.ts); published segments must not change.
```

Up to 16 playlists are watched at the same time: video, audio and subtitles. So it shows when a single quality stops while the rest goes on, which somebody who watches another quality never sees. The report at the end has all findings once, how often each playlist was updated, and a history: when each problem began, and when a stall or failed reloads were over.

The [page to watch a stream](https://hls-ai-analyzer.com/live) does the same in the browser and draws each quality as it arrives, when the server lets other sites read its playlists (CORS). It has an example to try.

## What is watched

- Segments are only added at the end and removed at the start, and published ones never change.
- Media sequence and discontinuity numbers move correctly, and the target duration stays put.
- New segments arrive in time, and no quality falls behind the others.
- Dates and announced ad breaks stay as they were published.
- **Low latency:** servers with `CAN-BLOCK-RELOAD=YES` are asked for the next segment or part, as a player does, and must hold back the answer until they have it. Parts may not change or disappear, preload hints have to come true, and a delta update (`_HLS_skip=YES`) has to fit the full playlist.

The [list of checks](CHECKS.md#live-streams---watch) has all of them. [What it costs to rewind a live stream](articles/what-rewinding-costs.md) shows why delta updates are worth having without low latency, too.

## Get an alert

`--webhook URL` sends each warning and error when it begins, and again when it is over. Slack and Discord get a message. Any other address gets the JSON that [`--events`](#write-a-history) writes, one object for each request. Whoever has such an address can write to your channel, so take it from an environment variable, here `HLS_WEBHOOK`:

```sh
hls-analyzer --no-ai --watch 24h --webhook env:HLS_WEBHOOK https://example.com/live/master.m3u8
```

Tokens in the addresses of streams are always replaced in these messages.

## Write a history

`--events FILE` writes one JSON object per line while it happens. With `--streams`, each line names its stream:

```json
{"time":"2026-12-22T13:15:20Z","severity":"WARNING","code":"STREAM_STALLED","playlist":"1280x720 3.00 Mbps","uri":"https://example.com/live/720p.m3u8","message":"New segments again after 37s.","over":true,"seconds":37.0}
```

`over` is `false` when a problem begins and `true` when it has ended. `seconds` says how long it had lasted by then. It is missing when something happens only once, such as a segment that changes.

## Prometheus and Grafana

`--metrics FILE` writes numbers after each reload: reloads and failures, new segments, the time of the last one, and whether a playlist is stalled. The node exporter of [Prometheus](https://prometheus.io) reads the file when its name ends in `.prom` and its folder is the one of `--collector.textfile.directory`:

```sh
hls-analyzer --no-ai --streams channels.txt --watch 24h --metrics /var/lib/node_exporter/hls.prom
```

| Metric | What it says |
|---|---|
| `hls_watch_running` | 1 while the analyzer is watching, 0 after it has ended. |
| `hls_findings` | Findings of the check before the watch, by `severity`. |
| `hls_problems_total` | Problems that began while watching, by `code` and `severity`. It appears with the first one. |
| `hls_playlist_stalled` | 1 while new segments are overdue. |
| `hls_playlist_failing` | 1 while the playlist can't be loaded. |
| `hls_playlist_ended` | 1 after `EXT-X-ENDLIST` appeared. |
| `hls_playlist_reloads_total`, `hls_playlist_reload_failures_total` | How often the playlist was loaded, and how often that failed. |
| `hls_playlist_segments_total`, `hls_playlist_media_seconds_total` | New segments since the start, and how long they are together. |
| `hls_playlist_media_sequence`, `hls_playlist_target_duration_seconds` | What the last playlist says. |
| `hls_playlist_last_load_timestamp_seconds`, `hls_playlist_last_segment_timestamp_seconds` | When the playlist was last loaded, and when a new segment was last seen. |

The label `stream` has the name of the stream, and `playlist` the quality, sound or subtitles.

The number that says most is how much new media a playlist gets per second. For a healthy live stream it is 1, so this finds the others:

```text
rate(hls_playlist_media_seconds_total[5m]) < 0.9
```

[`examples/prometheus`](../examples/prometheus) has alert rules and a dashboard for Grafana (Dashboards, New, Import): a quality that stalls, can't be loaded or grows too slowly, reloads that fail, and a watch that has ended itself. Let one process watch all streams of a machine with `--streams`, because its node exporter can't read two such files.

## Without a break

One run lasts as long as `--watch` says. For a channel that is always on, let a service manager start it again. With systemd:

```ini
[Unit]
Description=Watch the live channels
After=network-online.target

[Service]
EnvironmentFile=/etc/hls-analyzer.env
ExecStart=/usr/bin/java -jar /opt/hls-analyzer.jar --no-ai -q --streams /etc/channels.txt --watch 24h --metrics /var/lib/node_exporter/hls.prom --webhook env:HLS_WEBHOOK
Restart=always

[Install]
WantedBy=multi-user.target
```

`Restart=always` matters, because the exit code is 1 when something was found.

In a scheduled job, a few minutes are enough: `--watch 3m` with the usual [exit codes](reports.md#exit-codes) fails the job when something is wrong.
