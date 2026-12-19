# hls-ai-analyzer.com

A static site. Its only dependency is [hls.js](https://github.com/video-dev/hls.js), which the player page uses. The numbers, the list of checks and the sample results on it come from the repository, so it can't drift away from the tool:

- the checks and their count: [`docs/CHECKS.md`](../docs/CHECKS.md)
- the version: `pom.xml`
- the numbers from public test streams: [`evaluation/results`](../evaluation/README.md)
- the playlists in the header and in the game: `samples/`, with what the analyzer really reports for them

```sh
node site/tools/build.mjs                      # builds site/dist
cd site && npx wrangler dev --host localhost   # shows it on http://localhost:8787
cd site && npx wrangler deploy                 # puts it online (Cloudflare Workers)
```

The build stops when the page names a check that doesn't exist, when a sample comes from another version than the rest, or when inline scripts or styles would break the content security policy in `src/_headers`.

After a change to the checks or the version, refresh the samples:

```sh
mvn -q -DskipTests package && node site/tools/samples.mjs
```

The demo on the home page and in the README is a real session of the program, recorded and drawn by a script. It needs ffmpeg and Chrome:

```sh
node site/tools/demo.mjs
```

## The player

`src/player.js` shows what hls.js does, `src/recorder.js` keeps what it received and writes the HAR file. The files in `src/vendor` are hls.js as published on npm, unchanged. The build compares them with the checksums in `tools/build.mjs`. To update them:

```sh
npm pack hls.js@VERSION    # then copy dist/hls.min.js, dist/hls.worker.js and LICENSE to src/vendor
shasum -a 256 site/src/vendor/*
```

and change the version and the checksums in `tools/build.mjs` and the file names in `src/player.html`.

`src/og.png` is the picture in link previews. To change it, edit `tools/og.html` and take a 1200x630 screenshot of it.
