# Security

## Reporting a problem

Please don't describe a vulnerability in a public issue. Open an issue that only says you found one, and I'll set up a private channel for the details.

Fixes go into the latest release. Older versions don't get separate updates.

## What counts

The analyzer reads playlists, segments and server responses that may be hostile. These are bugs I want to hear about:

- A remote playlist makes the analyzer read a local file, or reach a private, loopback or link-local address.
- A playlist, a server or an AI model puts working escape sequences, markup or scripts into a report.
- A credential shows up where it shouldn't: in a report made with `--redact`, in an error message, or at an AI provider.
- Text in a playlist changes findings, the status or the exit code through the AI review.
- With `--mcp`, an assistant that was tricked gets more out of the analyzer than a redacted report: the text of a file that isn't a playlist, a credential, or an answer from a cloud metadata address (link-local, `fd00:ec2::254`, `100.100.100.200`), which it must not even request.
- The [player](https://hls-ai-analyzer.com/player) or the [checker](https://hls-ai-analyzer.com/check) sends a stream, its address, a playlist or a recording anywhere else than to the stream's own servers, or runs something that a stream brings along.
- A small input makes the analyzer use unreasonable time or memory.

[Safety with untrusted streams](docs/how-it-works.md#safety-with-untrusted-streams) describes the protections.

## How releases are built

GitHub Actions builds each release from its tag, with actions pinned to a commit. From 0.4.0 on, the jar comes with a SHA-256 checksum and a signed attestation that names the commit and the workflow. So does `hls-checker.js` from 0.10.0 on:

```sh
gh attestation verify hls-analyzer.jar --repo serrss/hls-ai-analyzer
```

The Docker image has one, too, from 1.0.0 on:

```sh
gh attestation verify oci://ghcr.io/serrss/hls-ai-analyzer:1 --repo serrss/hls-ai-analyzer
```

CodeQL checks every pull request, and Dependabot proposes dependency updates once a month.
