// Whatever a server sends, a check answers with findings and never throws.  node --test web/test/*.mjs
import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const { check, watch } = await import(new URL("../target/hls-checker.js", import.meta.url));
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
  for (let i = 0; i < 5000; i++) {
    const text = damage(playlists[random(playlists.length)]);
    assert.doesNotThrow(() => check(text, url), () => JSON.stringify(text));
  }
});

test("1,000 live playlists that are damaged between reloads", () => {
  for (let i = 0; i < 1000; i++) {
    const text = playlists[random(playlists.length)].replace("#EXT-X-ENDLIST", ""), loads = [text, damage(text), damage(text)];
    assert.doesNotThrow(() => { const w = watch(); loads.forEach((t, n) => w.load({ url, text: t }, 1797780000000 + n * 6000)); }, () => JSON.stringify(loads));
  }
});
