// node --test site/tools/live-example.test.mjs, after building web/target/hls-checker.js
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const code = readFileSync(new URL("../src/live-example.js", import.meta.url), "utf8"); // a module without a package.json to say so
const { example, FAULTS } = await import(`data:text/javascript;base64,${Buffer.from(code).toString("base64")}`);
const { check, links, watch } = await import(new URL("../../web/target/hls-checker.js", import.meta.url));

const BASE = "https://example.com/example/live/", MASTER = `${BASE}master.m3u8`, START = 1797780000000;
const LANES = ["1080p", "720p", "360p", "audio"];
const text = async (fetch, name) => (await fetch(`${BASE}${name}.m3u8`)).text();

/** The stream with a clock that only goes when the test says so. `at(seconds)` sets it. */
const server = () => {
  let now = START;
  const fetch = example(() => now);
  return { fetch, at: (seconds) => { now = START + seconds * 1000; } };
};

test("the master playlist lists the four others", async () => {
  const { fetch } = server(), answer = await fetch(MASTER);
  assert.equal(answer.status, 200);
  const list = links({ url: MASTER, text: await answer.text() });
  assert.deepEqual(list.map((l) => l.url).sort(), LANES.map((l) => `${BASE}${l}.m3u8`).sort());
  for (const { url } of list) assert.equal((await fetch(url)).status, 200, url);
});

test("every playlist is valid at any time", async () => {
  const { fetch, at } = server();
  for (let s = 0; s <= 700; s += s < 80 ? 0.5 : 31.3) {
    at(s);
    const docs = [{ url: MASTER, text: await text(fetch, "master") }];
    for (const l of LANES) docs.push({ url: `${BASE}${l}.m3u8`, text: await text(fetch, l) });
    for (const d of docs.slice(1)) {
      const { findings } = check([d], { now: START + s * 1000 });
      assert.deepEqual(findings.filter((f) => f.severity !== "INFO"), [], `${d.url} at ${s} s`);
    }
    if (s < Math.min(...Object.values(FAULTS))) assert.deepEqual(check(docs, { now: START + s * 1000 }).findings.filter((f) => f.severity !== "INFO"), [], `all at ${s} s`);
  }
});

test("a new segment every two seconds, and the date of the newest one is now", async () => {
  const { fetch, at } = server();
  const sequence = async (l) => Number((await text(fetch, l)).match(/MEDIA-SEQUENCE:(\d+)/)[1]);
  const first = await sequence("1080p");
  for (const [s, more] of [[1.999, 0], [2, 1], [3.9, 1], [60, 30], [600, 300]]) {
    at(s);
    assert.equal(await sequence("1080p"), first + more, `${s} s`);
    const p = await text(fetch, "1080p"), count = p.match(/#EXTINF:2\.000/g).length;
    const end = Date.parse(p.match(/DATE-TIME:(.*)/)[1]) + count * 2000;
    assert.ok(START + s * 1000 - end >= 0 && START + s * 1000 - end < 2000, `at ${s} s the newest segment ends at ${new Date(end).toISOString()}`);
  }
});

/** What a player hears about the stream that starts to watch it `late` seconds after the page has made it. */
async function follow(seconds, late = 0) {
  const { fetch, at } = server(), w = watch(), found = [];
  const next = LANES.map((lane, i) => ({ lane, time: late + i * 0.03 }));
  while (true) {
    const n = next.reduce((a, b) => (b.time < a.time ? b : a));
    if (n.time > seconds) return found;
    at(n.time);
    const step = w.load({ url: `${BASE}${n.lane}.m3u8`, name: n.lane, text: await text(fetch, n.lane) }, START + n.time * 1000);
    assert.ok(step.ok && step.live, `${n.lane} at ${n.time} s`);
    for (const f of step.findings) found.push({ lane: n.lane, time: n.time, code: f.code });
    n.time += step.wait / 1000;
  }
}

test("each fault is found when it happens, and only in its playlist", async () => {
  const EXPECTED = { "720p": ["PLAYLIST_FALLS_BEHIND", "STREAM_STALLED"], "360p": ["MEDIA_SEQUENCE_REGRESSED"], audio: ["SEGMENT_CHANGED"] };
  for (let late = 0; late < 4; late += 0.35) {
    const found = await follow(120, late), say = `from ${late} s: ${JSON.stringify(found)}`;
    assert.deepEqual(found.filter((f) => f.lane === "1080p"), [], say);
    for (const [lane, codes] of Object.entries(EXPECTED)) {
      const its = found.filter((f) => f.lane === lane);
      for (const c of codes) assert.equal(its.filter((f) => f.code === c).length, 1, `${c} in ${lane}, ${say}`);
      assert.deepEqual(its.filter((f) => !codes.includes(f.code)).map((f) => f.code).filter((c) => !(lane === "360p" && c === "PLAYLIST_FALLS_BEHIND")), [], say);
      for (const f of its) assert.ok(f.time >= FAULTS[lane] && f.time < FAULTS[lane] + 10, `${f.code} in ${lane}, ${say}`);
    }
  }
});

test("addresses that the stream doesn't have", async () => {
  const { fetch } = server();
  for (const path of ["480p.m3u8", "", "720p/404.ts", "720p.m3u8/x", "720P.m3u8", "constructor.m3u8", "toString", "__proto__.m3u8", "hasOwnProperty.m3u8"]) {
    const answer = await fetch(BASE + path);
    assert.deepEqual([answer.status, answer.ok, await answer.text()], [404, false, ""], path);
  }
  await assert.rejects(fetch("720p.m3u8"), TypeError, "fetch doesn't take a relative address outside of a page either");
});

test("what follows the name doesn't matter", async () => {
  const { fetch } = server();
  assert.equal(await (await fetch(`${BASE}audio.m3u8?a=1#x`)).text(), await text(fetch, "audio"));
});

test("each stream has its own start", async () => {
  let now = START;
  const clock = () => now, a = example(clock);
  now += 60_000;
  const b = example(clock);
  assert.notEqual(await text(a, "720p"), await text(b, "720p"));
  assert.ok((await text(a, "audio")).includes("-new.ts"));
  assert.ok(!(await text(b, "audio")).includes("-new.ts"));
  assert.match(await text(example(), "1080p"), /^#EXTM3U\n/, "with the real clock");
});
