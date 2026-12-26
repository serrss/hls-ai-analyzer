# Ads and content steering

With both, a server decides something while the stream plays: which ad comes next, and which CDN delivers. So the playlist can be right and the answer of that server wrong. The analyzer asks both servers as a player does, without an option:

```sh
hls-analyzer --no-ai https://example.com/master.m3u8
```

The rules are from the [draft of the next version of the RFC](https://datatracker.ietf.org/doc/draft-pantos-hls-rfc8216bis/), because RFC 8216 has neither.

## Ads as interstitials

An `EXT-X-DATERANGE` with the class `com.apple.hls.interstitial` schedules an ad. It names either the playlist of the ad (`X-ASSET-URI`), or a list that the ad server writes for each viewer (`X-ASSET-LIST`):

```text
#EXT-X-PROGRAM-DATE-TIME:2026-12-24T20:00:00Z
#EXT-X-DATERANGE:ID="break-1",CLASS="com.apple.hls.interstitial",START-DATE="2026-12-24T20:00:12Z",DURATION=30,X-RESUME-OFFSET=0,X-ASSET-LIST="https://ads.example.com/break-1.json"
```

```json
{
  "ASSETS": [
    { "URI": "https://ads.example.com/car.m3u8", "DURATION": 15 },
    { "URI": "https://ads.example.com/coffee.m3u8", "DURATION": 15 }
  ]
}
```

The tag and the list are correct. What is wrong with the ads only shows when somebody loads them:

- `INTERSTITIAL_NOT_VOD`: the playlist `coffee.m3u8` has no `EXT-X-ENDLIST`. A player waits for the rest of the ad and doesn't return to the program.
- `INTERSTITIAL_DURATION_MISMATCH`: the list announces 15 seconds for `car.m3u8`, and it lasts 20. So the break takes 35 seconds instead of 30.

> The analyzer makes real requests, and an ad server may count them. It loads the first three interstitials of a video on demand, or the last three of a live stream. `--interstitials 10` loads more, and `--interstitials 0` none.

| Finding | What it means |
|---|---|
| `INTERSTITIAL_NOT_VOD` | The ad never ends. |
| `INTERSTITIAL_UNREACHABLE` | The list or an ad can't be loaded, so there is nothing to play. |
| `INTERSTITIAL_LIST_INVALID` | The list isn't what players expect. Names in JSON are case-sensitive: `Assets` isn't `ASSETS`. |
| `INTERSTITIAL_LIST_EMPTY` | The ad server had no ad. That is normal now and then. |
| `INTERSTITIAL_DURATION_MISMATCH` | An ad is shorter or longer than announced by more than a second. |
| `INTERSTITIAL_REPLACES_CONTENT` | Without `X-RESUME-OFFSET=0`, a video on demand goes on later by the length of the ad, and viewers miss that part. |

A schedule with the ad breaks of an evening is loaded and checked, too (`SCHEDULE_UNREACHABLE`, `SCHEDULE_INVALID`). Ad signals in `SCTE35-OUT`, `SCTE35-IN` and `SCTE35-CMD` are decoded and compared with their date range. [All checks for interstitials](CHECKS.md#interstitials-ads-and-other-content-that-is-inserted-with-ext-x-daterange) are in the list.

Whether an ad is louder than the program is a question for [`--loudness`](loudness.md), and which players know interstitials at all is one for [`--players`](players.md).

## Content steering

`EXT-X-CONTENT-STEERING` names a steering server. Its answer says which pathway a player should use, usually one for each CDN, and can move viewers while they watch:

```text
#EXT-X-CONTENT-STEERING:SERVER-URI="https://steering.example.com/movie.json",PATHWAY-ID="cdn-a"
```

```json
{
  "VERSION": 1,
  "TTL": 300,
  "PATHWAY-PRIORITY": ["cdn-B", "cdn-a"]
}
```

The master playlist has the pathway `cdn-a` with 720p and 1080p, and `cdn-b` with 720p:

- `STEERING_PRIORITY_UNKNOWN`: the server prefers `cdn-B`, which the playlist doesn't have. Because of one capital letter, it sends nobody to the second CDN.
- `STEERING_PATHWAYS_DIFFER`: `cdn-b` has no 1080p, so viewers who are moved there get a smaller picture.

| Finding | What it means |
|---|---|
| `STEERING_PRIORITY_UNKNOWN` | The server names a pathway that the master playlist doesn't have. When it names none that the playlist has, steering has no effect. |
| `STEERING_PATHWAYS_DIFFER` | A pathway lacks a quality, so viewers who are moved there get another one. |
| `STEERING_CLONE_UNREACHABLE` | The server adds a CDN (`PATHWAY-CLONES`), and its playlist can't be loaded. |
| `STEERING_SERVER_UNREACHABLE` | The server doesn't answer. Players stay where they started. |
| `STEERING_MANIFEST_INVALID` | The answer isn't what players expect. |

The playlists of all pathways are checked like any others. Whether two CDNs deliver the same stream is a question for [`--compare`](compare-and-correct.md). [All checks for content steering](CHECKS.md#content-steering) are in the list.

## What one viewer got

Ad servers and steering servers give each viewer another answer. A [recording of a player](recordings.md) has the one that this viewer got: the analyzer reads all interstitials in it and asks nobody again.
