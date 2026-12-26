# In JavaScript

`hls-checker.js` is the part of the analyzer that needs only the text of playlists, for web pages and Node. It is compiled from the same Java classes with [TeaVM](https://teavm.org), so it says exactly what the command line says: same codes, same messages, same lines. The tools on [hls-ai-analyzer.com](https://hls-ai-analyzer.com/check) run on it.

It covers the rules for a playlist and its updates, Low-Latency HLS, `EXT-X-DATERANGE` with interstitials and SCTE-35, content steering, the comparison of variants and renditions, the security checks of playlists, and Apple's rules as far as they are about playlists. The module loads nothing itself. Segments, keys and response headers are only for the command line.

## Check a stream

Take `hls-checker.js` from the [latest release](https://github.com/serrss/hls-ai-analyzer/releases/latest): one file, without dependencies, 320 KB compressed. The types are in [`hls-checker.d.ts`](../web/hls-checker.d.ts).

```js
import { check, links } from "./hls-checker.js";

const get = async (url) => {
  const answer = await fetch(url);
  return answer.ok ? { url, finalUrl: answer.url, text: await answer.text() } : { url, problem: `HTTP ${answer.status}` };
};

const master = await get("https://example.com/master.m3u8");
const media = await Promise.all(links(master).map((l) => get(l.url)));

const { status, findings } = check([master, ...media]);
for (const f of findings) console.log(f.severity, f.code, f.source, f.line ?? "", f.message);
```

A web page can only read playlists of servers that allow it (CORS). Node can read all of them.

## The functions

- `links(playlist)` lists the media playlists of a master playlist as `{ role, label, url }`. For a media playlist, the list is empty.
- `check(playlists, options)` returns the report that `--format json` prints. The first playlist is the one to check, the others are those it lists. A playlist that isn't given is mentioned in `notes`. One with a `problem` instead of a `text` is reported as `PLAYLIST_UNREACHABLE`.
- `fix(playlists)` corrects mistakes that have only one sensible correction, like `--fix`. It returns the playlists that changed as `{ url, text, changes }`, and each change is `{ codes, line, newLine, before, after }`.
- `compare(before, after, options)` says what is different between two streams, like `--compare`. Both lists are like those of `check()`, with the master playlist first. The result has `differences`, `mistakes` (checks that found something more often in one of them) and `notes`. [hls-ai-analyzer.com/compare](https://hls-ai-analyzer.com/compare) runs on it.
- `players(playlists, names)` says where a stream plays, like `--players`: a list with one entry for each player, with `plays` (`YES`, `PARTLY`, `MAYBE` or `NO`), the `points` to know and the `sources`. Without names, it is about all players. The result is `null` when there is nothing to play. [hls-ai-analyzer.com/players](https://hls-ai-analyzer.com/players) runs on it. `knownPlayers()` lists the players, and the model years of the TVs.
- `drm(text, file)` says what is in DRM data and whether it fits together. The text is a playlist, some of its key tags, or a pssh box or PlayReady Object in Base64. The file, an `Int8Array`, is an init segment of fMP4 or an MPEG-TS segment, and either can be missing. The result has `keys`, `drm`, `tracks`, `findings` and, when something can't be read, `problem`. [hls-ai-analyzer.com/drm](https://hls-ai-analyzer.com/drm) runs on it.
- `watch()` follows a live stream, like `--watch`. It returns an object with one function, `load(playlist, now)`: give it each answer of each media playlist, with the time in milliseconds when it arrived. The result has the new `segments`, the `findings` that are new with this answer, and in `wait` the milliseconds until the playlist should be loaded again. [More](#watch-a-live-stream).
- `simulate(playlists, sizes)` plays a stream on slow connections, like `--simulate`. The list is like that of `check()`. `sizes` has the bytes of segments by address. Call it without sizes first, then `unknown` lists the segments to ask the server about. The result has the `qualities` and a function `play(connection)`, which takes the same text as `--simulate` and returns when playback starts and stops. [hls-ai-analyzer.com/simulate](https://hls-ai-analyzer.com/simulate) runs on it.
- `connections(text)` says what these texts mean: `{ name, latency, spans }` for each. Without a text, it lists those with a name.
- `options.profile` is `"none"` or `"apple"`. `options.now` (milliseconds since 1970) replaces the current time, for checks that compare with it.
- `version()` is the version of the analyzer.

## Watch a live stream

```js
import { links, watch } from "./hls-checker.js";

const live = watch(); // for all playlists of one stream, so that it sees when one falls behind the others
for (const { url, label } of links(master)) follow(url, label);

async function follow(url, name) {
  const step = live.load({ ...(await get(url)), name }, Date.now());
  for (const f of step.findings) console.log(new Date().toLocaleTimeString(), name, f.severity, f.code, f.message);
  if (step.live) setTimeout(follow, step.wait, url, name);
}
```

[hls-ai-analyzer.com/live](https://hls-ai-analyzer.com/live) runs on it.

## Play on a slow connection

```js
import { simulate } from "./hls-checker.js";

const sizes = {};
for (const url of simulate([master, ...media], {}).unknown)
  sizes[url] = Number((await fetch(url, { method: "HEAD" })).headers.get("content-length"));

const stream = simulate([master, ...media], sizes);
const { startup, stalls, kbps } = stream.play("5mbps*30s+0*10s");
```

## Build it yourself

[The folder `web`](../web/README.md) has the source and says how to build and test the module.
