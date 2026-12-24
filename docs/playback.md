# Slow connections

```sh
hls-analyzer --no-ai --simulate 3g,4g,train -f html -o report.html https://example.com/master.m3u8
```

On an office connection every stream plays well. `--simulate` plays it on others, without downloading it: the analyzer asks the server for the size of each segment in the first three minutes and lets a model of a player load them. The report says for each connection when the first picture comes, how often and how long playback stops, and how long each quality is on screen. The HTML report draws it.

```text
Playback, simulated
  5 qualities from 246 kbps to 6.2 Mbps, starting with 1280x720. 180 s of the stream.
  3g (1.6 Mbps)  starts after 7.1s, no stalls, 844 kbps on average
                 848x480 94%, 320x184 6%
  4g (9.0 Mbps)  starts after 1.9s, no stalls, 4.9 Mbps on average
                 1920x1080 89%, 1280x720 11%
  train          starts after 1.9s, 2 stalls (11.0s), 766 kbps on average
                 1280x720 11%, 848x480 39%, 512x288 17%, 320x184 33%
```

| Connection | What it is |
|---|---|
| `3g`, `4g`, `wifi` | Steady, with 1.6, 9 and 30 Mbps. Round numbers for what people often have, not measurements. |
| `train`, `elevator` | They change. The train goes through a tunnel, and in the elevator there is nothing for 25 seconds. |
| `5mbps`, `800kbps/100ms` | Your own speed, with a latency if you like. |
| `5mbps*30s+0*10s` | 30 seconds with 5 Mbps and 10 seconds without a connection, again and again. |

Three checks come from it. `PLAYBACK_STALLS` is a warning: on a steady connection that is faster than the lowest quality declares, playback must not stop. It usually means that an encoder has no limit in difficult scenes. `STARTUP_SLOW` and `CONNECTION_TOO_SLOW` are hints. Connections that change say nothing about the stream, so they give numbers and no findings.

The player is a model. It starts with the first variant, keeps 30 seconds in the buffer, picks the highest quality that fits and gives up on a segment that would come too late. Real players decide in their own ways, so take the numbers as an estimate. They are the same each time, which makes them useful for comparing two encodings. [hls-ai-analyzer.com/simulate](https://hls-ai-analyzer.com/simulate) does the same in the browser, and there you can draw the connection.

## What to do about it

- **It starts late.** Put a small quality first in the master playlist, because many players begin with the first one. Shorter segments help, too.
- **It stops on a steady connection.** Look at the peaks: an encoder without a limit writes some segments that are much larger than `BANDWIDTH` says. The checks `BANDWIDTH_EXCEEDED` and `PLAYBACK_STALLS` then name the quality.
- **It stops in the tunnel.** No stream survives that without a buffer. A lower smallest quality fills the buffer faster before and after.
