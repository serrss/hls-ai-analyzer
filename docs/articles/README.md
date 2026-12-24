# Articles

How HLS streams break, how to see it for yourself with free tools, and what to do about it. The numbers and outputs in them come from real runs. They are also on [hls-ai-analyzer.com/articles](https://hls-ai-analyzer.com/articles).

- [What it costs to rewind a live stream](what-rewinding-costs.md): Viewers can go back in a live stream as far as its playlist reaches, and players load that playlist again every few seconds. What four hours cost a real player on a slow connection, and how to pay almost nothing.
- [What a language model sees in a playlist](what-a-model-sees-in-a-playlist.md): Three language models looked for the mistake in 117 short HLS playlists, and at the same playlists without it. What they found, what they missed, where they were better than the rules, and how much depends on asking twice.
- [How to read an HLS playlist](how-to-read-a-playlist.md): An HLS stream is a few text files and many small pieces of video. What each line of a master and a media playlist says, what changes when a stream is live, and how to read one with curl.
- [Which quality should come first?](which-quality-comes-first.md): Many players begin with the first quality in the playlist, before they know how fast the connection is. What that choice costs on 3G, 4G and Wi-Fi, measured for five qualities and four segment lengths.
- [It stopped for one viewer. What now?](what-one-viewer-got.md): A stream stopped for one viewer an hour ago and is fine now. How to record what the player really got as a HAR file, read it with jq, and tell a slow connection from a broken cache.
- [What CMAF asks of your segments](what-cmaf-asks-of-your-segments.md): One set of files for HLS and DASH works only when the segments follow CMAF. What it asks for beyond fragmented MP4, where FFmpeg's CMAF option stops short, and how to look inside a segment.
- [A live stream can stop while every request succeeds](when-a-live-stream-stops.md): Why a live HLS stream freezes although the server answers every request with 200, how to see it with curl, and how to get an alert before viewers notice.
- [Where closed captions get lost](where-captions-get-lost.md): Closed captions travel inside the video, where no playlist shows them. How an encoder drops them, how to look for them with FFmpeg, and what the playlist has to say.
- [Is your top quality worth its bandwidth?](is-the-top-quality-worth-it.md): Measure what each step of an HLS bitrate ladder adds to the picture, with VMAF and FFmpeg, and find the ones that cost bandwidth and show nothing.
