# Documentation

HLS AI Analyzer checks an HTTP Live Streaming (HLS) stream against the specification: its playlists, its segments, and how the server delivers them. These pages say how to use it. They are the same on [GitHub](https://github.com/serrss/hls-ai-analyzer/blob/main/docs/README.md) and on [hls-ai-analyzer.com](https://hls-ai-analyzer.com/docs).

## Start here

- [Getting started](getting-started.md): Install it, check a first stream, and read what it says.
- [Reports and exit codes](reports.md): Text, JSON, HTML, SARIF and JUnit, with examples for scripts.
- [All options](options.md): Every option, environment variable and setting in one place.
- [When something doesn't work](troubleshooting.md): Error messages, wrong findings and slow runs.

## Look closer

- [Segments and CMAF](segments.md): What is checked inside the media, and how to look at picture and sound.
- [Compare and correct](compare-and-correct.md): Staging against production, and corrected copies of playlists.
- [What to change in the packager](packagers.md): Which setting of FFmpeg, Shaka Packager, Bento4 or MediaConvert corrects a finding.
- [Where a stream plays](players.md): Eight players and their documentation, compared with what the stream needs.
- [Slow connections](playback.md): How a stream plays on 3G or in a train, without going there.
- [Recordings of a player](recordings.md): Find out later what a viewer really got.
- [DRM](drm.md): FairPlay, Widevine and PlayReady, checked without a license.
- [Security](security.md): Who else can get your key or your stream, and what to do about it.
- [Ads and content steering](ads-and-steering.md): What the ad server and the steering server answer, checked as a player gets it.
- [Ads louder than the program](loudness.md): Measure both the way broadcasters do.
- [Subtitles](subtitles.md): The wrong language, missing parts and broken text.
- [Apple devices](apple.md): The rules of Apple's authoring specification.

## Run it all the time

- [In CI](ci.md): GitHub Actions, GitLab and others, and how to fail only on what is new.
- [Live streams](live.md): Watch all qualities, write metrics, and send alerts.
- [Many streams](many-streams.md): One run and one report for a whole list of channels.

## With other tools

- [AI review](ai-review.md): What a model adds, what it is sent, and how often it is wrong.
- [In an AI assistant](assistants.md): The analyzer as an MCP server for Claude, Cursor or VS Code.
- [In JavaScript](javascript.md): The same checks in a web page or in Node.

## Background

- [How it works](how-it-works.md): What happens in a run, how the code is organized, and how hostile streams are handled.
- [What stays the same](COMPATIBILITY.md): What you can rely on until version 2.0.

The reference lists [all checks](CHECKS.md) and [examples of mistakes](EXAMPLES.md) with their corrections. [Articles](articles/README.md) explain how streams break and how to find out why.
