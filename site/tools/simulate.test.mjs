// node --test site/tools/simulate.test.mjs
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const module = async (name) => import(`data:text/javascript;base64,${readFileSync(new URL(`../src/${name}`, import.meta.url)).toString("base64")}`);
const { COLUMN, boxes, buffer, bufferAt, columns, corners, ends, height, line, loading, speed, speedAt, written } = await module("timeline.js");
const { example } = await module("play-example.js");
const { sizes } = await module("playlists.js");

test("the scale of speeds", () => {
  assert.equal(height(0), 0);
  assert.equal(height(-1), 0);
  assert.equal(height(50000), 1);
  assert.equal(height(1e9), 1);
  assert.equal(height(1), height(100), "very slow is not nothing");
  const step = height(10000) - height(1000);
  assert.ok(Math.abs(height(1000) - height(100) - step) < 1e-9, "equally far apart");
  for (let k = 100, last = 0; k <= 50000; k *= 1.1) { assert.ok(height(k) > last); last = height(k); }
});

test("the speed at a height is the one that has this height", () => {
  assert.equal(speed(0), 0);
  assert.equal(speed(-3), 0);
  assert.equal(speed(1), 50000);
  assert.equal(speed(7), 50000);
  assert.equal(speed(0.1), 100);
  for (let k = 100; k <= 50000; k *= 1.07) assert.ok(Math.abs(speed(height(k)) / k - 1) < 0.051, `${k} became ${speed(height(k))}`);
  for (let s = 0, last = 0; s <= 1; s += 0.001) { assert.ok(speed(s) >= last); last = speed(s); }
});

test("a connection begins again after its last span", () => {
  const spans = [{ seconds: 12, kbps: 9000 }, { seconds: 0.5, kbps: 0 }, { seconds: 7.5, kbps: 300 }];
  for (const [t, kbps] of [[0, 9000], [11.9, 9000], [12, 0], [12.4, 0], [12.5, 300], [19.9, 300], [20, 9000], [32.1, 0], [2000, 9000]]) assert.equal(speedAt(spans, t), kbps, `at ${t}`);
  assert.deepEqual(columns(spans, 23), [9000, 9000, 300, 300, 9000]);
  assert.equal(columns(spans, 60).length, 60 / COLUMN);
});

test("a drawn connection in words", () => {
  assert.equal(written([4000, 4000, 4000], 0.1), "4mbps/100ms");
  assert.equal(written([4000, 4000, 0, 750], 0.05), "4mbps*10s+0*5s+750kbps*5s/50ms");
  assert.equal(written([0], 0), "0/0ms");
  assert.equal(written([1250, 999, 1000], 0.3), "1.25mbps*5s+999kbps*5s+1mbps*5s/300ms");
  assert.doesNotMatch(written(Array.from({ length: 1001 }, (_, i) => speed(i / 1000)), 0.02), /\d{9}|e|NaN/);
});

test("the outline of a connection", () => {
  const spans = [{ seconds: 10, kbps: 5000 }, { seconds: 5, kbps: 0 }];
  assert.deepEqual(corners(spans, 22), [[0, 5000], [10, 5000], [10, 0], [15, 0], [15, 5000], [22, 5000]]);
  assert.deepEqual(corners([{ seconds: 60, kbps: 5 }], 20), [[0, 5], [20, 5]]);
  assert.ok(corners([{ seconds: 0.1, kbps: 5 }, { seconds: 0.1, kbps: 6 }], 200).length <= 4002);
});

const load = (from, to, at, seconds, abandoned = false) => ({ quality: "a", from, to, at, seconds, bytes: 1, abandoned });
const PLAY = { startup: 2, stalls: [{ at: 8, seconds: 3 }], stalled: 3, seconds: 12, loads: [load(0, 2, 0, 6), load(2, 5, 6, 6, true), load(5, 11, 6, 6)] };

test("the buffer", () => {
  assert.equal(ends(PLAY), 17);
  for (const [t, seconds] of [[0, 0], [1.9, 0], [2, 6], [5, 3], [8, 0], [10, 0], [11, 6], [14, 3], [17, 0], [30, 0]]) assert.equal(bufferAt(PLAY, t), seconds, `at ${t}`);
  assert.deepEqual(buffer(PLAY), [[0, 0], [0, 0], [2, 0], [2, 6], [8, 0], [8, 0], [11, 0], [11, 6], [17, 0], [17, 0]]);
  assert.equal(loading(PLAY, 1), PLAY.loads[0]);
  assert.equal(loading(PLAY, 2), PLAY.loads[1]);
  assert.equal(loading(PLAY, 11), undefined);
});

test("the buffer when nothing ever arrived", () => {
  for (const startup of [undefined, null]) {
    const never = { startup, stalls: [], stalled: 0, seconds: 0, loads: [load(0, 7, 0, 0, true)] };
    assert.equal(ends(never), 7);
    assert.deepEqual(buffer(never), [[0, 0], [0, 0], [7, 0], [7, 0]]);
    assert.equal(ends({ ...never, loads: [] }), 0);
  }
});

test("paths", () => {
  assert.equal(boxes([[1.26, 5, 10, 12], [20, 5, 0.2, 12]]), "M1.3 5h10.0v12h-10zM20.0 5h1.0v12h-1z");
  assert.equal(line([[0, 1], [2.25, 3.333]]), "M0.0 1.0L2.3 3.3");
  assert.equal(boxes([]) + line([]), "");
});

test("the example is a stream with the sizes of its segments", async () => {
  const text = async (name) => (await example(`https://example.com/example/play/${name}`)).text();
  const names = (await text("master.m3u8")).match(/^[^#\n].*$/gm);
  assert.deepEqual(names, ["1080p.m3u8", "720p.m3u8", "480p.m3u8", "360p.m3u8"]);
  for (const name of names) {
    const playlist = await text(name), ranges = [...playlist.matchAll(/^#EXT-X-BYTERANGE:(\d+)@(\d+)$/gm)].map((m) => [+m[1], +m[2]]);
    assert.equal(playlist.match(/^#EXTINF:6\.000,$/gm).length, 30);
    assert.equal(ranges.length, 30);
    ranges.reduce((at, [bytes, offset]) => { assert.equal(offset, at); assert.ok(bytes > 0); return at + bytes; }, 0);
    assert.ok(playlist.endsWith("#EXT-X-ENDLIST\n"));
  }
  assert.equal((await example("https://example.com/example/play/other.m3u8")).status, 404);
});

// ---------------------------------------------------------------- sizes()

const urls = (n) => Array.from({ length: n }, (_, i) => `https://a.example.com/${i}.ts`);
const server = (answer) => {
  const asked = [];
  const fetch = async (url, options) => { const n = asked.push(url); fetch.options = options; await null; return answer(url, n); };
  return Object.assign(fetch, { asked });
};
const says = (length, status = 200) => new Response(null, { status, headers: length === undefined ? {} : { "content-length": String(length) } });

test("sizes without loading", async () => {
  const fetch = server((url) => says(1000 + parseInt(url.split("/").at(-1))));
  const got = await sizes(urls(90), fetch);
  assert.equal(Object.keys(got).length, 90);
  assert.equal(got["https://a.example.com/7.ts"], 1007);
  assert.deepEqual([...fetch.asked].sort(), urls(90).sort(), "each one once");
  assert.deepEqual([fetch.options.method, fetch.options.credentials, fetch.options.referrerPolicy], ["HEAD", "omit", "no-referrer"]);
  assert.deepEqual(await sizes([], fetch), {});
});

test("a server that doesn't tell isn't asked for everything", async () => {
  for (const answer of [() => says(), () => says(1000, 404), () => says(0), () => says("abc"), () => { throw new TypeError("Failed to fetch"); }]) {
    const fetch = server(answer);
    assert.deepEqual(await sizes(urls(300), fetch), {});
    assert.ok(fetch.asked.length >= 12 && fetch.asked.length <= 24, `${fetch.asked.length} requests`);
  }
});

test("some sizes are missing", async () => {
  const fetch = server((url, n) => (n % 2 ? says(5) : says(undefined, 404)));
  assert.equal(Object.keys(await sizes(urls(100), fetch)).length, 50);
  assert.equal(fetch.asked.length, 100);
});

test("at most 12 at a time", async () => {
  let now = 0, most = 0;
  await sizes(urls(60), async () => { most = Math.max(most, ++now); await new Promise((ok) => setTimeout(ok, 2)); now--; return says(5); });
  assert.equal(most, 12);
});
