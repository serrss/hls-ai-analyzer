# In CI

A wrong setting in the encoder or the packager shows up here before viewers see it. The analyzer ends with exit code 1 when it finds something at least as severe as `--fail-on`, so it works in every CI system.

[Build your command](https://hls-ai-analyzer.com/command) writes a whole workflow for GitHub or GitLab, with a schedule, a token and the report as an artifact.

## GitHub Actions

The action installs FFmpeg if it is missing and writes the report into the summary of the job:

```yaml
- uses: serrss/hls-ai-analyzer@v1
  id: hls
  with:
    url: out/master.m3u8          # or an https:// URL
    fail-on: warning
    args: --sample spread --segments 3
- run: echo "HLS status ${{ steps.hls.outputs.status }}, report at ${{ steps.hls.outputs.report }}"
  if: always()
```

To check many streams in one job, give it a list in place of `url`, or the name of a file with one:

```yaml
- uses: serrss/hls-ai-analyzer@v1
  with:
    streams: |
      https://example.com/news/master.m3u8    News
      https://example.com/sports/master.m3u8  Sports
```

With `openai-api-key`, `anthropic-api-key` or `gemini-api-key`, the report also gets an [AI review](ai-review.md).

`@v1` is the latest 1.x version. With a release tag, the action runs the released jar after checking its checksum and [build attestation](https://docs.github.com/en/actions/concepts/security/artifact-attestations). Pinned to a commit, it builds that commit from source.

### Findings on the lines of a pull request

Playlists that are files in the repository can get their findings in the code view. The job needs `permissions: security-events: write`:

```yaml
- uses: github/codeql-action/upload-sarif@v3
  if: always() && steps.hls.outputs.sarif
  with:
    sarif_file: ${{ steps.hls.outputs.sarif }}
```

## GitLab

The JUnit report puts the findings into the merge request:

```yaml
hls:
  image: eclipse-temurin:17-jre
  script:
    - curl -sSLO https://github.com/serrss/hls-ai-analyzer/releases/latest/download/hls-analyzer.jar
    - java -jar hls-analyzer.jar --no-ai --fail-on warning --junit hls.xml out/master.m3u8
  artifacts:
    when: always
    reports:
      junit: hls.xml
```

## Jenkins

```groovy
stage('HLS') {
  steps {
    sh 'java -jar hls-analyzer.jar --no-ai --junit hls.xml --html hls.html out/master.m3u8'
  }
  post {
    always {
      junit 'hls.xml'
      archiveArtifacts 'hls.html'
    }
  }
}
```

## Anything else

A shell is enough. With Docker, there is nothing to install:

```sh
docker run --rm -v "$PWD:/data:ro" ghcr.io/serrss/hls-ai-analyzer:1 --no-ai --fail-on warning /data/out/master.m3u8
```

## Only new findings

An existing stream often has findings nobody will fix today. Save a report once and compare later runs with it:

```sh
hls-analyzer --no-ai --json baseline.json out/master.m3u8
hls-analyzer --no-ai --baseline baseline.json --fail-on warning out/master.m3u8
```

The second run reports, and fails on, only what wasn't there before. A finding is known when the same check already reported the same playlist or segment, so moved lines and new tokens don't matter. Local files are compared by their path relative to the playlist, so a baseline also works in another checkout. Make the baseline without `--baseline`: a report leaves out what it compared away.

A new version of the analyzer can find more than the one before. A baseline takes care of that, and so does a fixed version such as `@v1.5.0`.

## Streams behind a login

```yaml
- uses: serrss/hls-ai-analyzer@v1
  with:
    url: https://example.com/live/master.m3u8
    headers: "Authorization: Bearer ${{ secrets.STREAM_TOKEN }}"
```

Other hosts in the playlist don't get the header, and the report names it without its value. On the command line, `--header 'Authorization: Bearer …'` does the same. The environment variable `HLS_HEADERS`, with one header per line, keeps the value out of logs and the process list.

Add `--redact` when more people can read the report than should see the stream.
