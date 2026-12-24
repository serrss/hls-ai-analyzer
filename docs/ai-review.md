# AI review

The checks find what is wrong. The AI review reads their findings and says what matters most, which of them belong together, and what to change first. It explains, and it doesn't decide: findings, status and exit code are the same with and without it.

## Choose a model

| Provider | Key | Default model | Where the data goes |
|---|---|---|---|
| OpenAI | `OPENAI_API_KEY` | `gpt-6-luna` | OpenAI, or any OpenAI-compatible server set as `OPENAI_BASE_URL` |
| Claude | `ANTHROPIC_API_KEY` | `claude-opus-5-6` | Anthropic |
| Gemini | `GEMINI_API_KEY` | `gemini-flash-latest` | Google |
| Ollama | none | set one with `--model` | nowhere: the model runs on your machine |

```sh
hls-analyzer https://example.com/master.m3u8                                     # the first provider with a key
hls-analyzer --model claude-haiku-5-5 https://example.com/master.m3u8            # a cheaper Claude model
hls-analyzer --ai-provider ollama --model qwen3 https://example.com/master.m3u8  # local, no key
```

Without a key, the review is skipped with a note. `--no-ai` skips it without one. [All options](options.md#settings) lists the environment variables, the settings file, and how to use a gateway.

Providers retire models. When a name is no longer known, the report says so, and `--model` takes another one. An organization with zero data retention at Anthropic may need `--model claude-opus-5-5`, because newer models keep requests for 30 days.

## What is sent

- the findings, up to 80 of them,
- the first 80 lines of the master playlist and 40 of one variant,
- what `ffprobe` said about the checked segments,
- the address of the stream, with tokens, signatures and passwords replaced by `REDACTED`.

No segment is sent, and no key. For streams you can't share at all, use a local model or `--no-ai`.

## How the model is held to the facts

Models can be wrong and still sound sure. So the analyzer compares each answer with what the checks found before it shows it:

- The status is the one of the report, whatever the model says.
- Each point names the findings it is based on, and its severity comes from them.
- A code that no check reported is dropped. A point without a finding is shown as an observation, not as a mistake.
- Errors that the review leaves out are listed.
- A stream without findings isn't sent at all.
- Text in a playlist is passed on as data. If somebody hides an instruction for the model in it, the worst that can happen is a strange text in the review.

## How often is a model wrong?

[A script](../evaluation/review.mjs) plants three mistakes in each of 24 playlists, asks a model, and compares its own answer with what the checks found, before the analyzer corrects it:

<!-- table: reviews -->
| Model | Asked through | Right status | Errors it names | Codes that no check reported | Points with the right severity | Median time |
|---|---|---|---|---|---|---|
| Claude Haiku 5.5 | Claude Code | 24 of 24 | 50 of 50 | 0 | 79 of 80 | 12 s |
| Claude Opus 5.6 | Claude Code | 24 of 24 | 50 of 50 | 0 | 72 of 72 | 8 s |
| Claude Sonnet 5.6 | Claude Code | 24 of 24 | 50 of 50 | 0 | 57 of 57 | 6 s |
| Llama 2 (7B) | local | 22 of 24 | 49 of 50 | 2 | 73 of 75 | 19 s |
<!-- end -->

Another test used six playlists without any mistake. Version 0.18.0 still sent those to the model:

<!-- table: valid -->
| Model | Said OK | Said WARN | Said FAIL | Errors that don't exist |
|---|---|---|---|---|
| Claude Haiku 5.5 | 6 | 0 | 0 | 0 |
| Claude Opus 5.6 | 6 | 0 | 0 | 0 |
| Claude Sonnet 5.6 | 6 | 0 | 0 | 0 |
| Llama 2 (7B) | 0 | 1 | 5 | 9 |
<!-- end -->

What these two tests say, and what they don't:

- The three Claude models kept to the facts. The only slip was one error that the smallest of them called a hint, and the report shows it as an error.
- Llama 2, a small model from 2023, was wrong about the status twice, named two checks that hadn't found anything, and saw mistakes in every valid playlist. Local models differ a lot, so measure yours before you trust it.
- That is why the analyzer checks every answer, whichever model it comes from.
- The Claude models were asked through Claude Code instead of the API, with the same instructions, data and schema, at the effort that the API uses by default. Times and lengths can differ a little there.
- OpenAI and Gemini aren't measured yet. [Issue 49](https://github.com/serrss/hls-ai-analyzer/issues/49) has the command, and results are welcome.
- Each model was asked once. Nobody rated whether the explanations are good.

## Could a model do it alone?

For this test, the models got only the playlist and no findings: 117 short ones with one mistake each, and the same ones without it.

<!-- table: alone -->
| Model | Mistakes it found | Correct playlists with an error that it saw | Median time |
|---|---|---|---|
| Claude Haiku 5.5 | 92 of 117 | 5 of 117 | 5.2 s |
| Claude Opus 5.6 | 115 of 117 | 1 of 117 | 3.9 s |
| Claude Sonnet 5.6 | 110 of 117 | 12 of 117 | 3.4 s |
<!-- end -->

[What a language model sees in a playlist](articles/what-a-model-sees-in-a-playlist.md) looks at the answers: what the models missed, where they were better than the checks, and what changed when they were asked twice.

## Measure another model

Build the jar and run the script for the review. It makes 24 requests:

```sh
mvn -q -DskipTests package
node evaluation/review.mjs --provider openai --model gpt-6-luna --jobs 4
node evaluation/review.mjs --table
```

The second command writes a file to `evaluation/results`, the third one puts it into the tables. `evaluation/alone.mjs` is the script for the test without findings.
