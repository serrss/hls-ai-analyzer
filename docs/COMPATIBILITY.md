# What stays the same until 2.0

HLS AI Analyzer follows [semantic versioning](https://semver.org). What you build on 1.0 keeps working with every 1.x:

- **Check codes.** A code such as `EXTINF_EXCEEDS_TARGET` keeps its name and its meaning, so `--ignore`, baselines and links stay valid.
- **Command-line options**, their short forms, and the inputs and outputs of the GitHub Action.
- **Exit codes** 0 to 4.
- **The JSON report.** No field is removed or renamed, and none gets another type. [report.schema.json](report.schema.json) describes it, and `schemaVersion` in the report stays 1.
- **The functions of the JavaScript module**, as in [hls-checker.d.ts](../web/hls-checker.d.ts).

Tests compare each build with a list of what 1.0.0 had, and fail when something is missing.

## What can change in a 1.x version

- **New checks**, and better ones. A stream that passed can get a new finding. To keep a build from failing on it, use a fixed version, or `--baseline`, which only reports what is new since an earlier report.
- **The severity of a check**, when the specification changes or it was wrong. The changelog says so.
- **New fields and new values** in the JSON report. Ignore those that you don't know.
- **The words** of messages, and the text, HTML and Markdown reports. Read the JSON report in scripts, not these.
- **What `--players` says.** It follows the documentation of the players. When their makers change it, an answer can change, too.
- **The settings for packagers**, and which programs are recognized. They follow the packagers and their new versions.
- **The AI review.** It is written by a model and can be different each time.
- **The Java classes.** They are the inside of the program and no library.

An option that will go away in 2.0 prints a warning for at least one 1.x version first.
