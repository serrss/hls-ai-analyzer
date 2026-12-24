<!-- {"date": "2026-12-24", "about": "Three language models looked for the mistake in 117 short HLS playlists, and at the same playlists without it. What they found, what they missed, where they were better than the rules, and how much depends on asking twice."} -->

# What a language model sees in a playlist

You can paste an HLS playlist into a chat and ask what is wrong with it. The answer sounds good. Is it right? And if it is, why write hundreds of rules in code?

Both can be measured. The [examples](../EXAMPLES.md) of this project are pairs: a short playlist with one mistake, and the same playlist without it. 117 of them break the specification itself. Three Claude models got all 234 playlists, one at a time, with a number before each line. They were told that the rules are RFC 8216 and the draft of its next edition, that many playlists are correct, and to name each mistake with its line. They didn't know what the analyzer says.

## The result

A mistake counts as found when the model names its line, or the one next to it:

<!-- table: alone -->
| Model | Mistakes it found | Correct playlists with an error that it saw | Median time |
|---|---|---|---|
| Claude Haiku 5.5 | 92 of 117 | 5 of 117 | 5.2 s |
| Claude Opus 5.6 | 115 of 117 | 1 of 117 | 3.9 s |
| Claude Sonnet 5.6 | 110 of 117 | 12 of 117 | 3.4 s |
<!-- end -->

The table counts what a model called an error, a broken rule. Warnings about possible trouble in some players come on top: between 7 and 15 of the correct playlists got one, depending on the model.

The best one is very good at this. That isn't true for every model. Llama 2, a small one from 2023, called [five of six flawless playlists broken](../ai-review.md#how-often-is-a-model-wrong), even with an empty list of findings next to them.

## What they missed

All three passed over this line:

```text
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="sound",NAME="English",AUTOSELECT=TRUE,URI="en.m3u8"
```

The only values that the specification allows here are `YES` and `NO`. `TRUE` reads well, everybody understands what is meant, and a player that compares the text ignores it. `INDEPENDENT=NO` on a partial segment is of the same kind: only `YES` exists. A model reads for the meaning, and here the meaning is fine. A parser has no such patience, and neither has a player.

## What they saw and the rules didn't

The more useful surprise was in the playlists that were supposed to be correct. In the first run, two of the models objected to an example of a playlist delta update, in which a server leaves out old segments. In the words of Opus:

> A delta update may only skip segments older than the Skip Boundary (CAN-SKIP-UNTIL=24 seconds from the end), but only about 13 seconds of media follow this tag, so the most recent of the 7 skipped segments lie inside the boundary; at most 4 could be skipped here.

That is right, down to the 4, and the example was wrong. The [draft](https://datatracker.ietf.org/doc/html/draft-pantos-hls-rfc8216bis) says so, and no check had noticed. Sonnet also pointed out that a low-latency playlist had no dates, which the draft asks for in all of them. Both are checks now, [`LL_SKIP_WITHIN_BOUNDARY`](https://hls-ai-analyzer.com/checks/LL_SKIP_WITHIN_BOUNDARY) and [`LL_PROGRAM_DATE_TIME_MISSING`](https://hls-ai-analyzer.com/checks/LL_PROGRAM_DATE_TIME_MISSING), and the examples are corrected. The table shows the second run, with the corrected ones.

That is a good way to use a model: let it look for what the rules don't know yet, check each claim against the text of the specification, and write a rule for what turns out to be true.

## What they saw that isn't there

Other claims didn't survive that check. The one error that Opus saw in a correct playlist is a rule about `EXT-X-KEY` in media playlists, applied to a tag in a master playlist.

Sonnet's are more interesting. All of them are about one question: do finished segments near the live edge need their partial segments in the playlist? The draft says when a server should remove those, and not that it must keep them until then, so one can argue. But 23 of the correct playlists are alike in this point. Sonnet called it an error in 12 of them and a warning in the other 11.

## Asked twice

94 pairs were exactly the same in both runs. For the playlists with a mistake, this is how many answers changed between "found" and "not found" within half an hour:

| Model | Answers that changed |
|---|---:|
| Claude Haiku 5.5 | 10 of 94 |
| Claude Sonnet 5.6 | 2 of 94 |
| Claude Opus 5.6 | 0 of 94 |

In a chat, that hardly matters. In a build that fails or passes, a check that finds the same mistake on Monday and not on Tuesday is worse than none, because people stop believing it.

## What this doesn't show

- The playlists have 3 to 22 lines and one mistake. A real one has thousands, and a stream has many of them.
- The mistakes come from the documentation of a program, one per rule. How often they happen in real streams is another question.
- A playlist is only text. Whether a segment is as long as it says, whether all qualities show the same picture, and whether a live stream stops for a minute at night is something nobody can see in it.
- The models were asked through Claude Code, at medium effort, once in each run. Other instructions would give other numbers.
- The rules need 0.15 seconds for all 234 playlists together. A model takes some seconds for each.

## So who does what?

Rules for everything that has a clear answer: they are the same every time, cost nothing, and can stop a release. A model for what comes after: which of twelve findings is the cause of the others, what to change first, and how to say it to somebody who has never read the RFC. In [the AI review](../ai-review.md) of this project the model gets the findings and explains them, and its answer is compared with them before anybody sees it.

To repeat the test, or to try it with another model:

```sh
mvn -q install -DskipTests && mvn -q -f web/pom.xml package
node evaluation/alone.mjs --model claude-opus-5-6
node evaluation/alone.mjs --provider ollama --model qwen3
```

The [script](../../evaluation/alone.mjs) and [all results](../../evaluation/README.md#what-a-model-finds-alone) are in the repository.
