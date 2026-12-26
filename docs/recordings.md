# Recordings of a player

A stream can be fine now and still have failed for a viewer an hour ago. Browsers save what a page loaded as a HAR file, and the analyzer checks that:

```sh
hls-analyzer --no-ai --redact session.har
```

1. Open the developer tools on the *Network* tab, then load the page and play until the problem shows.
2. Export the list as a HAR file. Chrome, Edge, Firefox and Safari can all do that, and so can proxies such as Charles or mitmproxy.

Nothing is requested from the network. The report covers the playlists and segments in the recording, and all reloads of live playlists with their real times. It lists failed requests, segments that arrived too slowly, and which quality the player loaded when. Without the content of the segments (browsers drop it when there is much), the media checks are skipped and the rest still works.

No page at hand? The [player on the website](https://hls-ai-analyzer.com/player) plays any stream that allows it (hls.js), shows each request and saves the session as a HAR file. Nothing is uploaded.

`--players` works with a recording, too, and so does `--subtitles`, as far as the player has loaded them. `--origin` and `--loudness` need the network.

When a page plays several streams, the one with the most requests is checked. `--stream TEXT` chooses the one with `TEXT` in its URL. Ads that a playlist schedules [belong to its stream](ads-and-steering.md#ads-as-interstitials) and are checked with it, no matter how much of them the player loaded.

> A HAR file can contain cookies and tokens of the person who recorded it. Handle it like a password. `--redact` keeps the ones it recognizes out of the report.
