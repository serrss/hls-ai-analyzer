// simulate() and connections(): the same numbers as in Java, and what the page on the site makes of them.
// After building both:  node --test web/test/*.mjs
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const repo = fileURLToPath(new URL("../..", import.meta.url));
const site = async (name) => import(`data:text/javascript;base64,${readFileSync(join(repo, "site", "src", name)).toString("base64")}`);
const { connections, links, simulate, version } = await import(new URL("../target/hls-checker.js", import.meta.url));
const { buffer, bufferAt, columns, corners, ends, loading, speedAt, written } = await site("timeline.js");
const { example } = await site("play-example.js");

const BASE = "https://cdn.example.com/v/";
const media = (name, count, seconds, bytes) => ({ url: `${BASE}${name}.m3u8`, text: ["#EXTM3U", "#EXT-X-TARGETDURATION:10",
  ...Array.from({ length: count }, (_, i) => `#EXTINF:${seconds},\n${bytes === undefined ? "" : `#EXT-X-BYTERANGE:${bytes}@0\n`}${name}-${i}.ts`), "#EXT-X-ENDLIST", ""].join("\n") });
const master = (...variants) => ({ url: `${BASE}m.m3u8`, text: `#EXTM3U\n${variants.map(([bandwidth, name, more = ""]) => `#EXT-X-STREAM-INF:BANDWIDTH=${bandwidth}${more}\n${name}.m3u8`).join("\n")}\n` });

let seed = 11; // the same streams on each run
const pick = (n) => { seed = (seed * 1103515245 + 12345) & 0x7fffffff; return (seed >> 8) % n; };
const one = (list) => list[pick(list.length)];
const near = (a, b, by, what) => assert.ok(Math.abs(a - b) <= by, `${what}: ${a} and ${b}`);

/** Java leaves out what is null, and so does the module. */
const same = (a, b, what) => assert.deepEqual(JSON.parse(JSON.stringify(a)), b, what);

test("simulate() tells the qualities, what isn't known, and plays", () => {
  const all = [master([3000000, "b", ",RESOLUTION=1280x720"], [900000, "a", ",RESOLUTION=640x360"]), media("a", 10, 6), media("b", 10, 6, 2000000)];
  const before = simulate(all, {});
  assert.deepEqual(before.unknown, Array.from({ length: 10 }, (_, i) => `${BASE}a-${i}.ts`));
  assert.deepEqual(before.notes, ["The size of 10 segments is not known, so the simulation takes it from the declared bandwidth."]);
  const s = simulate(all, Object.fromEntries(before.unknown.map((u) => [u, 600000])));
  assert.deepEqual([s.unknown, s.notes, s.first, s.seconds], [[], [], "1280x720", 60]);
  assert.deepEqual(s.qualities, [{ name: "640x360", kbps: 900, averageKbps: 800 }, { name: "1280x720", kbps: 3000, averageKbps: 2667 }]);
  const p = s.play("10mbps/100ms");
  assert.deepEqual([p.network, p.stalls, p.stalled, p.seconds, p.finished, p.findings, p.switches], ["10mbps/100ms", [], 0, 60, true, [], 0]);
  assert.equal(p.loads.length, 10);
  assert.deepEqual(s.play("10mbps/100ms"), p, "the same each time");
  assert.deepEqual(s.play({ name: "10mbps/100ms", latency: 0.1, spans: [{ seconds: 60, kbps: 10000 }] }), p);
  assert.equal(s.play("0").startup, undefined);
  assert.deepEqual(s.play("500kbps").findings.map((f) => [f.code, f.severity, f.source]), [["CONNECTION_TOO_SLOW", "INFO", `${BASE}m.m3u8`], ["STARTUP_SLOW", "INFO", `${BASE}m.m3u8`]]);
});

test("simulate() without a stream", () => {
  for (const all of [[{ url: BASE, text: "" }], [master([900000, "a"])], [master([900000, "a"]), { url: `${BASE}a.m3u8`, problem: "HTTP 404" }]]) {
    const s = simulate(all, {});
    assert.deepEqual([s.qualities, s.unknown, s.seconds, s.first], [[], [], 0, undefined]);
    assert.match(s.notes[0], /^Nothing to play/);
    assert.throws(() => s.play("4g"), /nothing to play/);
  }
  for (const wrong of [undefined, null, []]) assert.throws(() => simulate(wrong, {}));
});

test("sizes that make no sense don't count", () => {
  for (const size of [0, -5, NaN, null, undefined]) assert.equal(simulate([media("a", 2, 6)], { [`${BASE}a-0.ts`]: size, [`${BASE}a-1.ts`]: 5 }).unknown.length, 1, String(size));
  for (const none of [undefined, null, {}]) assert.equal(simulate([media("a", 2, 6)], none).unknown.length, 2);
});

test("connections() lists those with a name and reads others", () => {
  assert.deepEqual(connections().map((c) => c.name), ["3g", "4g", "wifi", "train", "elevator"]);
  assert.deepEqual(connections("5mbps*30s+0*10s/100ms"), [{ name: "5mbps*30s+0*10s/100ms", latency: 0.1, spans: [{ seconds: 30, kbps: 5000 }, { seconds: 10, kbps: 0 }] }]);
  assert.deepEqual(connections("train,3g").map((c) => c.name), ["train", "3g"]);
  for (const wrong of ["", "5", "5mbps,x", "5mbps*0s", "11gbps"]) assert.throws(() => connections(wrong), /not a connection|a span has/, wrong);
  const s = simulate([media("a", 10, 6, 600000)], {});
  for (const wrong of ["5", "", undefined, null, {}, { spans: [] }, { spans: [{ seconds: 0, kbps: 5 }] }, { spans: [{ seconds: 5, kbps: NaN }] }, { spans: [{ seconds: 5 }] }, { spans: [{ seconds: 5, kbps: 5 }], latency: -1 }]) {
    assert.throws(() => s.play(wrong), undefined, JSON.stringify(wrong));
  }
});

// ---------------------------------------------------------------- the same as in Java

const NETWORKS = ["3g", "4g", "wifi", "train", "elevator", "0", "900kbps", "1.6mbps/300ms", "10gbps/0", "2mbps*20s+0*7s+600kbps*13.5s/250ms", "5", "11gbps"];
const randomStream = (wild) => {
  const numbers = wild ? ["0", "1", "0.001", "6", "60", "-1", "abc", "", "9223372036854775807", "99999999999999999999", "1000000000000000000", "2500000"] : null;
  const names = ["a", "b", "c", "s"], lines = ["#EXTM3U"];
  if (pick(3)) lines.push(`#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="n",DEFAULT=YES,URI="s.m3u8"`);
  for (const v of names.slice(0, 1 + pick(3))) {
    lines.push(`#EXT-X-STREAM-INF:BANDWIDTH=${wild && !pick(3) ? one(numbers) : 300000 + pick(40) * 100000}${pick(4) ? `,RESOLUTION=${one(["640x360", "1280x720", "854x480"])}` : ""}${pick(3) ? ',AUDIO="g"' : ""}${pick(3) ? "" : ",AVERAGE-BANDWIDTH=250000"}`, `${v}.m3u8`);
  }
  const sizes = {}, length = 2 + pick(9);
  const playlists = names.map((name) => {
    const text = ["#EXTM3U", "#EXT-X-TARGETDURATION:10"], seconds = pick(3) ? length : 1 + pick(90) / 10;
    for (let i = 0, n = pick(40); i < n; i++) {
      const extinf = wild && !pick(5) ? one(numbers) : seconds;
      text.push(`#EXTINF:${String(extinf).length > 6 ? 7 : extinf},`);
      if (pick(2)) text.push(`#EXT-X-BYTERANGE:${wild && !pick(4) ? one(numbers) : 1000 + pick(2000000)}@0`);
      else if (pick(2)) sizes[`${BASE}${name}${i}.ts`] = 1000 + pick(2000000);
      if (!pick(12)) text.push(one(["#EXT-X-GAP", "#EXT-X-DISCONTINUITY"]));
      text.push(`${name}${i}.ts`);
    }
    if (pick(4)) text.push("#EXT-X-ENDLIST");
    return { url: `${BASE}${name}.m3u8`, text: text.join("\n") };
  });
  if (!pick(8)) return { playlists: [playlists[0]], sizes };
  if (!pick(6)) playlists.splice(pick(4), 1);
  return { playlists: [{ url: `${BASE}m.m3u8`, text: lines.join("\n") }, ...playlists], sizes };
};

const streams = Array.from({ length: Number(process.env.STREAMS ?? 250) }, (_, i) => ({ ...randomStream(i % 2 === 1), networks: NETWORKS }));

test(`the same playback as in Java for ${streams.length * NETWORKS.length} plays`, () => {
  const dir = mkdtempSync(join(tmpdir(), "simulate-"));
  try {
    const input = join(dir, "cases.jsonl"), output = join(dir, "plays.jsonl");
    writeFileSync(input, streams.map((c) => JSON.stringify({ simulate: c })).join("\n"));
    execFileSync("java", ["-cp", join(repo, "target", "hls-analyzer.jar"), fileURLToPath(new URL("Reference.java", import.meta.url)), input, output, version()]);
    const expected = readFileSync(output, "utf8").trim().split("\n").map((l) => JSON.parse(l));
    assert.equal(expected.length, streams.length);
    let played = 0;
    const rounded = [];
    streams.forEach((c, i) => {
      const e = expected[i], s = simulate(c.playlists, c.sizes), what = JSON.stringify(c.playlists);
      s.qualities.forEach((q, j) => near(q.averageKbps, e.simulation.qualities[j].averageKbps, q.averageKbps * 1e-12, what)); // of absurd sizes
      const average = (all) => all.map((q) => ({ ...q, averageKbps: 0 }));
      same({ qualities: average(s.qualities), first: s.first, seconds: s.seconds, connections: [] }, { ...e.simulation, qualities: average(e.simulation.qualities) }, what);
      same(s.unknown, e.unknown, what);
      same(s.notes, e.notes, what);
      NETWORKS.forEach((n, k) => {
        if (e.plays[k].failed) return assert.throws(() => s.play(n), undefined, `${n} ${what}`);
        const { stalled, findings, ...play } = s.play(n);
        same(play, e.plays[k].play, `${n} ${what}`);
        near(stalled, e.plays[k].stalled, 1e-9, "stalled");
        const [mine, java] = [findings, e.plays[k].findings].map((all) => all.map((f) => [f.severity, f.code, f.source, f.reference ?? null, f.message.replace(/\d+\.\d/g, "#")]));
        assert.deepEqual(mine, java, `${n} ${what}`);
        findings.forEach((f, j) => { if (f.message !== e.plays[k].findings[j].message) rounded.push([f.message, e.plays[k].findings[j].message]); });
        played++;
      });
    });
    assert.ok(played > streams.length * 5, `${played} plays`);
    assert.deepEqual(rounded, [], `${rounded.length} messages have other numbers than in Java`);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

// ---------------------------------------------------------------- the page

const load = async (url) => ({ url, text: await (await example(url)).text() });
const exampleStream = async () => {
  const top = await load("https://example.com/example/play/master.m3u8");
  return simulate([top, ...await Promise.all(links(top).map((l) => load(l.url)))], {});
};

test("the example of the page has a scene that stops playback", async () => {
  const s = await exampleStream();
  assert.deepEqual(s.qualities.map((q) => [q.name, q.kbps]), [["640x360", 900], ["854x480", 1600], ["1280x720", 3000], ["1920x1080", 5800]]);
  assert.deepEqual([s.first, s.seconds, s.unknown, s.notes], ["1920x1080", 180, [], []]);
  assert.deepEqual(s.play("wifi").stalls, []);
  const slow = s.play("3g");
  assert.ok(slow.stalls.length > 0);
  assert.ok(slow.findings.some((f) => f.code === "PLAYBACK_STALLS"), JSON.stringify(slow.findings));
});

/** What the buffer line must be like for any play. */
function drawn(p, what, longest) {
  const points = buffer(p);
  points.forEach(([t, b], i) => {
    assert.ok(Number.isFinite(t) && Number.isFinite(b) && b >= 0, what);
    assert.ok(i === 0 || t >= points[i - 1][0], `time goes on: ${what}`);
    assert.ok(b <= 30 + longest + 0.5, `${b} s in the buffer: ${what}`);
  });
  for (const s of p.stalls) near(bufferAt(p, s.at + s.seconds / 2), 0, 0.2 + 0.06 * p.stalls.length, `the buffer during a stall of ${what}`);
  if (p.startup !== undefined && p.finished) near(bufferAt(p, ends(p)), 0, 0.2 + 0.06 * p.stalls.length, `the buffer at the end of ${what}`);
  let sum = 0;
  for (const l of p.loads) {
    assert.equal(l.to > l.from ? loading(p, l.from) : l, l);
    if (!l.abandoned) sum += l.seconds;
    const played = p.startup === undefined || l.to <= p.startup ? 0 : l.to - p.startup - p.stalls.reduce((n, s) => n + Math.max(0, Math.min(l.to - s.at, s.seconds)), 0);
    if (l.to < ends(p)) near(bufferAt(p, l.to), sum - played, 0.3 + 0.06 * p.stalls.length, `the buffer at ${l.to} s of ${what}`);
  }
}

test("the buffer that the page draws for the example", async () => {
  const s = await exampleStream();
  for (const n of ["3g", "4g", "wifi", "train", "elevator", "1mbps", "2.5mbps*35s+0*15s"]) drawn(s.play(n), n, 6);
});

test("the buffer that the page draws when qualities are cut at different times", () => {
  const all = [master([500000, "a", ",RESOLUTION=640x360"], [2000000, "b", ",RESOLUTION=1280x720"]), media("a", 6, 10, 562500), media("b", 10, 6, 1350000)];
  for (const n of ["4mbps", "train", "elevator"]) drawn(simulate(all, {}).play(n), n, 10);
});

test("a connection that was drawn is the one that is played", () => {
  for (const net of connections("train,elevator,4g,0,2mbps*20s+0*5s+600kbps*15s")) {
    const list = columns(net.spans, 100), [again] = connections(written(list, net.latency));
    list.forEach((kbps, i) => assert.equal(speedAt(again.spans, i * 5 + 2.5), kbps, net.name));
    assert.equal(again.latency, net.latency);
    assert.equal(corners(net.spans, 100).at(-1)[0], 100);
  }
});
