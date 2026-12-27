# Contributing

Bug reports, wrong findings and ideas are welcome as [issues](https://github.com/serrss/hls-ai-analyzer/issues). For a security problem, see [SECURITY.md](SECURITY.md).

Not sure where to start? Issues with the label [help wanted](https://github.com/serrss/hls-ai-analyzer/labels/help%20wanted) are open to everyone. Leave a comment before you begin, so that two people don't do the same work. For something larger that has no issue yet, please open one first.

## A finding is wrong, or one is missing

The most useful report is a playlist: the smallest one that shows it, with example.com instead of your addresses and without tokens. Say what the analyzer reports and what you expected, with the section of the specification if you know it.

## Change the code

You need Java 17, Maven and FFmpeg. Node 22 is for the JavaScript module and the website.

```sh
mvn verify                                              # builds the jar and runs all tests
mvn -q install -DskipTests && mvn -q -f web package     # compiles the checks to JavaScript
node --test web/test/*.test.mjs site/tools/*.test.mjs   # compares them with Java, and tests the site
```

Some tests have a strict time limit, to notice work that is done again and again. The limits are for a fast laptop. On a slower machine, `HLS_TEST_SLOWER=3` gives them three times as long, as on GitHub.

A new check needs:

1. a row in [docs/CHECKS.md](docs/CHECKS.md) with its code, severity, section and description. `--list-checks`, the reports and the website read this table;
2. an example in [docs/EXAMPLES.md](docs/EXAMPLES.md), if a playlist alone shows the mistake. The build runs both versions of it;
3. tests for the mistake and for valid playlists that come close to it. A false alarm is worse than a missed hint;
4. a run of `node evaluation/mutate.mjs`, which updates what is noticed and missed.

Codes, options, exit codes and fields of the JSON report can't be removed or renamed before 2.0, see [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md). `CompatibilityTest` fails when that happens. After adding one, run it with `mvn test -Dtest=CompatibilityTest -DargLine=-Dcompat.write=1`.

A new option, field of the report, metric, input of the Action or argument of an MCP tool also needs a row in the table of its guide. `GuidesTest` fails until it has one.

Use public test streams or made-up playlists only, never a stream of your company.

## Change the documentation

The guides in [docs](docs/README.md) and the [articles](docs/articles/README.md) are Markdown, and [hls-ai-analyzer.com/docs](https://hls-ai-analyzer.com/docs) is built from the same files. A new page needs a line in the index of its folder, which is also the menu of the website. `node site/tools/build.mjs` builds the site and stops at a link that leads nowhere.

Commands and outputs come from real runs. Tables between `<!-- table: … -->` and `<!-- end -->` are written by `node evaluation/review.mjs --table`, so change the measurement and not the table.

An article is about one problem: how to see it with free tools, what the numbers are, and what to do about it. If you have one in mind, open an issue first.

Pull requests go to `main`. GitHub runs the tests on Linux, Windows and macOS, and I look at every one. By contributing, you agree that your work is under the [license](LICENSE) of the project and that you follow the [code of conduct](CODE_OF_CONDUCT.md).
