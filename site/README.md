# hls-ai-analyzer.com

A static site without dependencies. The numbers, the list of checks and the sample results on it come from the repository, so it can't drift away from the tool:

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

`src/og.png` is the picture in link previews. To change it, edit `tools/og.html` and take a 1200x630 screenshot of it.
