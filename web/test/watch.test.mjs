// watch() of the module: a live stream from load to load.  node --test web/test/*.mjs
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const { watch, version } = await import(new URL("../target/hls-checker.js", import.meta.url));
const url = "https://example.com/live/720p.m3u8", NOW = 1797780000000;
const codes = (step) => step.findings.map((f) => f.code);

/** A playlist that starts with segment `first`. */
const live = (first, { count = 4, target = 6, seconds = 6, head = [], end = false } = {}) => ["#EXTM3U", "#EXT-X-VERSION:6", `#EXT-X-TARGETDURATION:${target}`, `#EXT-X-MEDIA-SEQUENCE:${first}`, ...head,
  ...Array.from({ length: count }, (_, i) => `#EXTINF:${seconds},\n${first + i}.ts`), ...(end ? ["#EXT-X-ENDLIST"] : []), ""].join("\n");
const segment = (sequence, more) => ({ sequence, seconds: 6, uri: `${sequence}.ts`, discontinuity: false, gap: false, ...more });

test("what each load says", () => {
  const w = watch();
  assert.deepEqual(Object.keys(w), ["load"]);
  assert.deepEqual(w.load({ url, text: live(10) }, NOW), { ok: true, live: true, ended: false, changed: true, wait: 6000, targetDuration: 6, first: 10,
    newSeconds: 0, newSegments: 0, segments: [10, 11, 12, 13].map((n) => segment(n)), findings: [] });
  assert.deepEqual(w.load({ url, text: live(10) }, NOW + 6000), { ok: true, live: true, ended: false, changed: false, wait: 3000, targetDuration: 6, first: 10,
    newSeconds: 0, newSegments: 0, segments: [], findings: [] });
  assert.deepEqual(w.load({ url, text: live(12) }, NOW + 9000), { ok: true, live: true, ended: false, changed: true, wait: 6000, targetDuration: 6, first: 12,
    newSeconds: 12, newSegments: 2, averageUpdate: 9, segments: [14, 15].map((n) => segment(n)), findings: [] });
  const last = w.load({ url, text: live(13, { end: true }) }, NOW + 15000);
  assert.deepEqual([last.live, last.ended, last.newSegments, last.newSeconds, last.averageUpdate, last.segments.map((s) => s.sequence)], [false, true, 3, 18, 7.5, [16]]);
  assert.deepEqual(last.findings.map((f) => [f.severity, f.code, f.source]), [["INFO", "STREAM_ENDED", url]]);
});

test("segments with a date, a gap and a discontinuity", () => {
  const text = live(1, { count: 3 }).replace("#EXTINF:6,\n2.ts", "#EXT-X-DISCONTINUITY\n#EXT-X-PROGRAM-DATE-TIME:2026-12-20T13:20:00.250+01:00\n#EXTINF:6,\n2.ts").replace("#EXTINF:6,\n3.ts", "#EXT-X-GAP\n#EXTINF:6,\n3.ts");
  assert.deepEqual(watch().load({ url, text }, NOW).segments, [segment(1), segment(2, { discontinuity: true, date: Date.parse("2026-12-20T12:20:00.250Z") }), segment(3, { gap: true })]);
});

test("a recording is not live", () => {
  const step = watch().load({ url, text: live(0, { end: true }) }, NOW);
  assert.deepEqual([step.ok, step.live, step.ended, step.findings], [true, false, false, []]);
});

test("a master playlist by mistake, and text that is no playlist", () => {
  for (const text of ["#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow.m3u8\n", "<html>not found</html>", "", "#EXTINF:6,\na.ts\n", "#EXTM3U\n"]) {
    const w = watch(), step = w.load({ url, text }, NOW);
    assert.deepEqual([step.ok, step.live, step.ended, step.changed, step.wait, step.segments, step.newSeconds, step.newSegments], [false, true, false, false, 3000, [], 0, 0], text);
    assert.ok(!("targetDuration" in step) && !("first" in step) && !("averageUpdate" in step), text);
    assert.deepEqual(step.findings.map((f) => [f.severity, f.code, f.message, f.source]), [["WARNING", "PLAYLIST_RELOAD_FAILED", "The playlist couldn't be loaded: the answer is not a media playlist.", url]]);
    assert.deepEqual(codes(w.load({ url, text }, NOW + 3000)), [], "once is enough");
    assert.ok(w.load({ url, text: live(0) }, NOW + 6000).ok, "it goes on when the playlist comes");
  }
});

test("a playlist that the server didn't send", () => {
  const w = watch();
  w.load({ url, text: live(10) }, NOW);
  const failed = w.load({ url, problem: "HTTP 503" }, NOW + 6000);
  assert.deepEqual([failed.ok, failed.live, failed.wait, failed.segments], [false, true, 3000, []]);
  assert.match(failed.findings[0].message, /HTTP 503/);
  const next = w.load({ url, text: live(13) }, NOW + 9000);
  assert.deepEqual([next.ok, next.newSegments, next.newSeconds, next.segments.map((s) => s.sequence), codes(next)], [true, 3, 18, [14, 15, 16], []]);
});

test("nothing has changed when the playlist couldn't be loaded", () => {
  const w = watch();
  assert.equal(w.load({ url, text: live(10) }, NOW).changed, true);
  assert.equal(w.load({ url, problem: "HTTP 503" }, NOW + 6000).changed, false);
});

test("the first loads fail", () => {
  const w = watch();
  for (let t = 0; t < 24; t += 3) w.load({ url, problem: "HTTP 503" }, NOW + t * 1000);
  assert.deepEqual(codes(w.load({ url, text: live(10) }, NOW + 24000)), [], "nobody knows when the last segment was published");
  assert.equal(w.load({ url, text: live(11) }, NOW + 30000).averageUpdate, 6);
});

test("a final address, for what is relative to it", () => {
  const w = watch(), text = live(10, { head: ['#EXT-X-MAP:URI="init.mp4"'] });
  const step = w.load({ url, finalUrl: "https://cdn.example.com/a/720p.m3u8", text }, NOW);
  assert.deepEqual(step.segments.map((s) => s.uri), ["10.ts", "11.ts", "12.ts", "13.ts"], "as in the playlist");
  assert.equal(w.load({ url, finalUrl: "https://cdn2.example.com/a/720p.m3u8", text }, NOW + 6000).changed, false);
  assert.equal(w.load({ url, text: live(2) }, NOW + 9000).findings[0].source, url);
});

test("two streams don't know each other", () => {
  const a = watch(), b = watch();
  a.load({ url, text: live(100) }, NOW);
  assert.deepEqual(b.load({ url, text: live(0) }, NOW + 1000).segments.length, 4);
  assert.deepEqual(codes(b.load({ url, text: live(1) }, NOW + 7000)), []);
  const step = a.load({ url, text: live(101) }, NOW + 8000);
  assert.deepEqual([step.newSegments, step.averageUpdate, codes(step)], [1, 8, []]);
});

test("the playlists of one stream, and one that falls behind", () => {
  const w = watch(), audio = "https://example.com/live/audio.m3u8", found = [];
  for (let n = 0; n <= 6; n++) {
    const now = NOW + n * 6000;
    assert.deepEqual(codes(w.load({ url, name: "720p", text: live(n) }, now)), [], `720p at ${n}`);
    for (const f of w.load({ url: audio, name: "English", text: live(Math.min(n, 2)) }, now + 100).findings) found.push([n, f.code, f.source, f.severity]);
  }
  assert.deepEqual(found, [[6, "STREAM_STALLED", audio, "WARNING"], [6, "PLAYLIST_FALLS_BEHIND", audio, "ERROR"]]);
});

test("the message names the other playlist", () => {
  for (const [name, said] of [["1080p", "1080p"], [undefined, "another playlist"], ['"a"\n😀', '"a"\n😀']]) {
    const w = watch(), other = "https://example.com/live/b.m3u8";
    w.load({ url, name, text: live(0) }, NOW);
    w.load({ url: other, text: live(0) }, NOW);
    w.load({ url, name, text: live(10) }, NOW + 60000);
    const late = [60000, 66000].map((ms) => w.load({ url: other, text: live(1) }, NOW + ms).findings.find((f) => f.code === "PLAYLIST_FALLS_BEHIND"));
    assert.equal(late[0], undefined, "it may get the rest in a moment");
    const f = late[1];
    assert.ok(f?.message.includes(`while ${said} got 60 s`), f?.message);
  }
});

test("segments after the numbers started again, or from an old copy", () => {
  const w = watch();
  w.load({ url, text: live(100) }, NOW);
  const again = w.load({ url, text: live(0) }, NOW + 6000);
  assert.deepEqual([again.first, again.segments.map((s) => s.sequence), codes(again)], [0, [0, 1, 2, 3], ["MEDIA_SEQUENCE_REGRESSED"]]);
  assert.deepEqual(w.load({ url, text: live(1) }, NOW + 12000).segments.map((s) => s.sequence), [4]);
});

test("a delta update", () => {
  const w = watch(), full = live(0, { count: 12, head: ["#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=36"] });
  w.load({ url, text: full }, NOW);
  const delta = live(1, { count: 12, head: ["#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=36", "#EXT-X-SKIP:SKIPPED-SEGMENTS=6"] }).replace(/(#EXTINF:6,\n[1-6]\.ts\n)+/, "");
  const step = w.load({ url, text: delta }, NOW + 6000);
  assert.deepEqual([step.segments.map((s) => s.sequence), step.newSegments, step.newSeconds, codes(step)], [[12], 1, 6, []]);
  assert.deepEqual([step.changed, step.wait], [true, 6000], "there is a new segment");
});

test("numbers that no playlist has", () => {
  const huge = "9".repeat(400), head = live(0).split("\n").slice(0, 2).join("\n");
  for (const text of [live(0, { seconds: huge }), live(0, { target: huge }), live(0, { seconds: -6 }), live(0, { seconds: "x" }), live("9007199254740993"), live("9223372036854775807"), live(huge), `${head}\n#EXTINF:1e400,\na.ts\n`]) {
    const w = watch();
    w.load({ url, text: live(0) }, NOW);
    for (let n = 1; n < 4; n++) {
      const step = w.load({ url, text }, NOW + n * 6000);
      assert.ok(step.wait >= 1000 && step.wait <= 3600_000, `${text}\nwait ${step.wait}`);
      assert.ok(step.newSegments >= 0 && step.newSeconds >= 0, `${text}\nnew: ${step.newSegments}, ${step.newSeconds} s`);
    }
  }
});

// The rules are the same classes as on the command line, so both have to say the same about the same loads.
test("the same as in Java", () => {
  let seed = 11;
  const pick = (n) => { seed = (seed * 1103515245 + 12345) & 0x7fffffff; return (seed >> 8) % n; };
  const BREAK = [(t) => t, (t) => t, (t) => t, (t) => t.replace("TARGETDURATION:6", "TARGETDURATION:8"), (t) => t.replace(/\n\d+\.ts/, "\nother.ts"), (t) => t.replace("#EXTINF:6,", "#EXTINF:9.5,"),
    (t) => t.replace(/#EXTINF:6,\n\d+\.ts\n/, ""), (t) => t.replace("#EXTINF:6,", "#EXT-X-DISCONTINUITY\n#EXTINF:6,"), (t) => t.replace(/#EXT-X-MEDIA-SEQUENCE.*\n/, ""), (t) => t.replace("#EXT-X-VERSION:6\n", "#EXT-X-VERSION:6\n#EXT-X-DISCONTINUITY-SEQUENCE:3\n")];
  const streams = Array.from({ length: 150 }, () => {
    let n = 20, at = NOW;
    const loads = [];
    for (let k = 3 + pick(8); k--;) {
      loads.push(k && !pick(9) && loads.length ? { at } : { at, text: BREAK[pick(BREAK.length)](live(pick(12) ? n : Math.max(0, n - pick(25)), { count: 2 + pick(6), end: !k && !pick(3) })) });
      n += pick(3); at += 1000 * (1 + pick(12));
    }
    return { url, loads };
  });
  const dir = mkdtempSync(join(tmpdir(), "watch-")), input = join(dir, "in.jsonl"), output = join(dir, "out.jsonl"), repo = fileURLToPath(new URL("../..", import.meta.url)), seen = new Set();
  try {
    writeFileSync(input, streams.map((s) => JSON.stringify({ watch: s })).join("\n"));
    execFileSync("java", ["-cp", join(repo, "target", "hls-analyzer.jar"), fileURLToPath(new URL("Reference.java", import.meta.url)), input, output, version()]);
    readFileSync(output, "utf8").trim().split("\n").forEach((line, i) => {
      const java = JSON.parse(line), w = watch(), found = [], say = JSON.stringify(streams[i]);
      let step;
      for (const { at, text } of streams[i].loads) {
        step = w.load(text ? { url, text } : { url, problem: "HTTP 503" }, at);
        found.push(...step.findings);
      }
      const bare = (list) => list.filter((f) => f.code !== "PLAYLIST_RELOAD_FAILED").map((f) => JSON.parse(JSON.stringify(f)));
      assert.deepEqual(bare(found), bare(java.findings), say);
      const s = java.summary;
      assert.deepEqual([step.newSegments, Math.round(step.newSeconds * 1000) / 1000, step.ended, step.averageUpdate], [s.newSegments, s.newSeconds, s.ended, s.averageUpdateSeconds], say);
      for (const f of found) seen.add(f.code);
    });
    for (const c of ["DISCONTINUITY_SEQUENCE_WRONG", "MEDIA_SEQUENCE_REGRESSED", "SEGMENT_CHANGED", "SEGMENTS_REMOVED_FROM_END", "STREAM_ENDED", "STREAM_STALLED", "TARGETDURATION_CHANGED"]) assert.ok(seen.has(c), `${c} never came up`);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
