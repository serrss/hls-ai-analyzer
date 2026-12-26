// Whatever a server sends, a check answers with findings and never throws.  node --test web/test/*.mjs
import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const { check, compare, fix, links, players, watch } = await import(new URL("../target/hls-checker.js", import.meta.url));
const samples = fileURLToPath(new URL("../../site/samples/", import.meta.url)), url = "https://example.com/a.m3u8";
const playlists = readdirSync(samples, { recursive: true }).filter((f) => f.endsWith(".m3u8")).sort().map((f) => readFileSync(join(samples, f), "utf8"));
const pieces = ['"', ",", "=", "\n", "\r", "\0", "@", "-", ":", ".", "#EXT", "#EXT-X-", '=""', "0x", "{$", "{$x}", "%zz", "[", "://", "\u2028", "\ud83d", "9223372036854775808", "1e999", "NaN", "-0", "+999999999-12-31T23:59:59Z"];

/** The same numbers in each run, so a failure can be repeated. */
let state = 1;
const random = (n) => (state = (state * 48271) % 2147483647) % n;

function damage(text) {
  for (let i = 1 + random(5); i > 0; i--) {
    const at = random(text.length + 1), piece = pieces[random(pieces.length)];
    text = text.slice(0, at) + [piece, "", piece][random(3)] + text.slice(at + random(12));
  }
  return text;
}

test("5,000 damaged playlists", () => {
  assert.ok(playlists.length > 5);
  const codes = new Set();
  for (let i = 0; i < 5000; i++) {
    const text = damage(playlists[random(playlists.length)]), all = [{ url, text }];
    assert.doesNotThrow(() => { check(all, { profile: i % 2 ? "apple" : "none" }).findings.forEach((f) => codes.add(f.code)); links(all[0]); fix(all); players(all); }, () => JSON.stringify(text));
  }
  assert.ok(codes.size > 100, `only ${codes.size} checks found something`);
});

test("500 streams with damaged playlists", () => {
  const load = (f) => ({ url: `https://example.com/${f}`, text: readFileSync(join(samples, f), "utf8") });
  const streams = [["film/master.m3u8", "film/h264.m3u8", "film/hevc.m3u8", "film/aac.m3u8", "film/ec3.m3u8", "film/subs.m3u8"], ["stream/master.m3u8", "stream/1080p.m3u8", "stream/720p.m3u8", "stream/360p.m3u8", "stream/audio.m3u8", "stream/subs.m3u8"]].map((s) => s.map(load));
  for (let i = 0; i < 500; i++) {
    const good = streams[i % 2], all = good.map((p) => random(2) ? { ...p, text: damage(damage(p.text)) } : p);
    assert.doesNotThrow(() => { check(all); compare(good, all); fix(all); players(all); }, () => JSON.stringify(all));
  }
});

test("1,000 live playlists that are damaged between reloads", () => {
  for (let i = 0; i < 1000; i++) {
    const text = playlists[random(playlists.length)].replace("#EXT-X-ENDLIST", ""), loads = [text, damage(text), damage(text)];
    assert.doesNotThrow(() => { const w = watch(); loads.forEach((t, n) => w.load({ url, text: t }, 1797780000000 + n * 6000)); }, () => JSON.stringify(loads));
  }
});
