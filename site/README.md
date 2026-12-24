# hls-ai-analyzer.com

A static site. Its only dependency is [hls.js](https://github.com/video-dev/hls.js), which the player page uses. The numbers, the list of checks and the sample results on it come from the repository, so it can't drift away from the tool:

- the checks and their count: [`docs/CHECKS.md`](../docs/CHECKS.md)
- the documentation: [`docs`](../docs/README.md), with its index as the menu, and the [articles](../docs/articles/README.md)
- the examples on the pages of the checks: [`docs/EXAMPLES.md`](../docs/EXAMPLES.md). The build runs each one through the analyzer and shows what it says
- the version: `pom.xml`
- the numbers from public test streams: [`evaluation/results`](../evaluation/README.md)
- the example stream on the home page (`samples/stream`), the single playlists (`samples/single`), the recorded session of a player (`samples/session`) and the game (`samples/game`), with what the analyzer really reports for them

```sh
mvn -q install -DskipTests && mvn -q -f web/pom.xml package   # the checks as a JavaScript module
node site/tools/build.mjs                      # builds site/dist, with Node 22
cd site && npx wrangler dev --host localhost   # shows it on http://localhost:8787
cd site && npx wrangler deploy                 # puts it online (Cloudflare Workers)
```

`worker.js` redirects http and www to one address and sends videos in parts, so that browsers can jump in them. `node --test site/tools/*.test.mjs` tests it, and the script that collects playlists.

The build stops when the page names a check that doesn't exist, when a sample comes from another version than the rest, when the playlist that corrects itself (`samples/fix`) has a mistake left, or when inline scripts or styles would break the content security policy in `src/_headers`.

After a change to the checks or the version, refresh the samples:

```sh
mvn -q -DskipTests package && node site/tools/samples.mjs
node site/tools/content.mjs
node site/tools/captions.mjs
node site/tools/quality.mjs
```

The demo on the home page and in the README is a real session of the program, recorded and drawn by a script, once for wide screens and once for phones. `samples/demo.json` keeps when each of its steps starts. It shows the version it was recorded with. Record it again when the output it shows has changed, not for each release: the videos take 4 MB in the repository. It needs ffmpeg and Chrome:

```sh
node site/tools/demo.mjs
```

## The design

One quiet page around one thing to look at: the product. Everything that shows the analyzer at work sits in a window (`.window`), and the rest is type and space. There are three sizes of headings, one size of text and one of notes. Red and amber mean a mistake and nothing else.

A picture has to explain itself to somebody who has never seen a playlist. So the example stream is drawn like the timeline of a video editor: each quality shows its film, sound has a waveform, subtitles have lines, the ad is an ad, and what is missing is empty. The mistakes have numbers and are told in plain words. These words are in `STORY` in `tools/build.mjs`, one entry for each finding in `samples/stream`. The same script draws the timeline, the recorded session, the chart of the checks and the findings from the data; `src/style.css` holds the colors, the type and the spacing for all pages.

The film is drawn by a script, too (it needs `cwebp`):

```sh
node site/tools/frames.mjs
```

The fonts are [Mona Sans](https://github.com/github/mona-sans) and [Martian Mono](https://github.com/evilmartians/mono), both under the SIL Open Font License (see `src/fonts`). They are the Latin files of `@fontsource-variable/mona-sans` and `@fontsource-variable/martian-mono` 5.3.1, unchanged.

## The documentation

`tools/markdown.mjs` turns the Markdown in `docs` into pages. It knows what these files use: headings, lists, tables, code, quotes and links, and nothing raw, so a file can't bring its own HTML. The build changes links between the files into links on the site, and those to the rest of the repository into links to GitHub. It stops when a guide isn't in the index, when the index says something else than the article, or when a link or a heading doesn't exist.

`/articles/feed.xml` is an Atom feed of the articles.

The search on these pages is in `src/docs.js`. The build writes what it searches, the sections of all guides and articles and the list of checks, to `docs/index.js`, and a browser loads it only when somebody uses the search.

## The checker

`/check` runs the analyzer's checks in the browser, with the module from [`web/`](../web/README.md). `src/playlists.js` gets the playlists: from their server, from files or from a text. `src/check.js` shows them with the findings. The page loads playlists from any https address, so it has its own content security policy in `src/_headers`. An address in a link follows the `#`, as in `/check#https://example.com/master.m3u8`, so it never reaches this site's server.

Its Fix button corrects what `--fix` corrects, with the same code, and shows the old lines crossed out. Several corrected playlists are saved as a zip file, which `src/playlists.js` writes.

The build copies `samples/stream`, `samples/fix`, `samples/compare` and `samples/drm` to `/example`, for a stream with mistakes to try, a playlist to correct, two pairs of streams to compare and DRM tags to read. `tools/drm-sample.mjs` makes the last ones: a picture without content, encrypted with ffmpeg, and keys that belong to nothing.

`tools/content.mjs` makes the stream for the section about picture and sound: 24 seconds of Big Buck Bunny in four qualities, three of them with a fault that no playlist shows. It runs the analyzer with `--content` and saves the report and its pictures in `samples/content`. The build puts the pictures in `/sheet` and the report at `/example/report`. The script needs ffmpeg and a network.

`tools/quality.mjs` makes the ladder for the section about qualities and for an article, from the same film, and saves the scores in `samples/quality`. It needs ffmpeg with libvmaf and a network.

`tools/captions.mjs` makes the stream for the section about captions, whose largest quality lost them, and saves what the analyzer says in `samples/captions`. It needs ffmpeg.

`/compare` compares two streams with the module's `compare()`. `src/diff.js` turns the differences into rows of a table, for this page and for the section of the home page that the build makes from `samples/compare/encoder`.

`/live` watches a live stream with the module's `watch()`. `src/live.js` loads each playlist when the module says so and draws its segments. `src/live-example.js` is the example: a stream that exists only in the page, with four faults at fixed times. Their times are in `FAULTS`.

`/simulate` plays a stream on a slow connection with the module's `simulate()`. `src/playlists.js` asks for the sizes of the segments, `src/timeline.js` turns the result into shapes, and `src/simulate.js` draws them again with each movement of the hand. `src/play-example.js` is the example: a stream with one scene that its encoder didn't limit. The build draws it on the home page, too.

`/command` puts a command or a CI job together. What goes into it is in `src/compose.js`, which knows nothing about the page: `tools/compose.test.mjs` checks that each option and each input of the action exists and that what somebody types stays one word.

## The player

`src/player.js` shows what hls.js does, `src/recorder.js` keeps what it received and writes the HAR file. The files in `src/vendor` are hls.js as published on npm, unchanged. The build compares them with the checksums in `tools/build.mjs`. To update them:

```sh
npm pack hls.js@VERSION    # then copy dist/hls.min.js, dist/hls.worker.js and LICENSE to src/vendor
shasum -a 256 site/src/vendor/*
```

and change the version and the checksums in `tools/build.mjs` and the file names in `src/player.html`.

`src/og.png` is the picture in link previews. To change it, edit `tools/og.html` and take a 1200x630 screenshot of it.

## Articles

`src/articles` has one file per article: a comment with the title, the date and one sentence about it, then the text in HTML. The build puts it into `src/_article.html`, lists it on `/articles` and in the sitemap, and fails when it names a check that doesn't exist. Numbers and findings in an article come from `samples`, like everywhere on the site.
