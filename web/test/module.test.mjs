// What the module offers to other programs, see web/README.md.  node --test web/test/*.mjs
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const { check, drm, fix, links } = await import(new URL("../target/hls-checker.js", import.meta.url));
const MASTER = '#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",URI="audio/en.m3u8"\n#EXT-X-STREAM-INF:BANDWIDTH=800000,AUDIO="a"\nlow.m3u8?token=1\n';
const MEDIA = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:9,\na.ts\n#EXT-X-ENDLIST\n";
const codes = (report) => report.findings.map((f) => f.code);

test("links() lists the media playlists with their addresses", () => {
  const url = "https://example.com/a/master.m3u8";
  assert.deepEqual(links({ url, text: MASTER }).map((l) => [l.role, l.url]), [["variant", "https://example.com/a/low.m3u8?token=1"], ["audio", "https://example.com/a/audio/en.m3u8"]]);
  assert.equal(links({ url, finalUrl: "https://cdn.example.com/master.m3u8", text: MASTER })[0].url, "https://cdn.example.com/low.m3u8?token=1");
  assert.deepEqual(links({ url, text: MEDIA }), []);
  assert.deepEqual(links({ text: "something else" }), []);
});

test("check() names the line and the rule", () => {
  const report = check([{ url: "https://example.com/a.m3u8", text: MEDIA }]);
  assert.equal(report.status, "FAIL");
  const long = report.findings.find((f) => f.code === "EXTINF_EXCEEDS_TARGET");
  assert.deepEqual([long.severity, long.source, long.line, long.reference], ["ERROR", "https://example.com/a.m3u8", 3, "RFC 8216 §4.3.3.1"]);
});

test("fix() corrects what has only one sensible correction", () => {
  const url = "https://example.com/a.m3u8";
  const [fixed] = fix([{ url, text: MEDIA }]);
  assert.equal(fixed.url, url);
  assert.equal(fixed.text, MEDIA.replace("TARGETDURATION:6", "TARGETDURATION:9"));
  assert.deepEqual(fixed.changes, [{ codes: ["EXTINF_EXCEEDS_TARGET"], line: 2, newLine: 2, before: "#EXT-X-TARGETDURATION:6", after: "#EXT-X-TARGETDURATION:9" }]);
  assert.deepEqual(fix([{ url, text: fixed.text }]), [], "nothing is left to correct");
  assert.deepEqual(fix([{ text: MASTER }, { text: "<html>\nnot found\n</html>" }]), []);
});

test("drm() says what the keys name and whether they fit the media", () => {
  const sample = (f) => readFileSync(new URL(`../../site/samples/drm/${f}`, import.meta.url)), init = new Int8Array(sample("init.mp4"));
  const good = drm(sample("keys.txt").toString(), init), id = "6d0f3a52-c1b8-4e7f-9a2d-5c80e1f7b346";
  assert.deepEqual(good.keys.map((k) => [k.line, k.system, k.scheme, k.data?.keyIds[0]]), [[1, "FairPlay", "cbcs", undefined], [2, "Widevine", "cbcs", id], [3, "PlayReady", "cbcs", id]]);
  assert.deepEqual(good.tracks, [{ type: "video", format: "avc1", scheme: "cbcs", keyId: id, pattern: "1:9", encrypted: true }]);
  assert.deepEqual([good.findings, good.problem], [[], undefined]);
  const bad = drm(sample("old-key.txt").toString());
  assert.deepEqual(bad.findings.map((f) => [f.code, f.line]), [["DRM_KEY_IDS_DIFFER", 3]]);
  assert.match(drm("hello world!").problem, /neither/);
  for (const nothing of [["", null], [], [undefined, undefined], [null]]) assert.deepEqual(drm(...nothing), { keys: [], drm: [], tracks: [], findings: [] });
});

test("a playlist without an address", () => assert.ok(codes(check([{ text: MEDIA }])).includes("EXTINF_EXCEEDS_TARGET")));

test("a playlist that the server didn't send", () => {
  const url = "https://example.com/master.m3u8";
  const report = check([{ url, text: MASTER }, { url: "https://example.com/low.m3u8?token=1", problem: "HTTP 404" }]);
  assert.ok(report.findings.some((f) => f.code === "PLAYLIST_UNREACHABLE" && f.message.includes("HTTP 404")));
  assert.equal(report.notes.length, 1, "the audio playlist wasn't given, which is a note and not a mistake");
});

test("the profile for Apple devices", () => {
  const its = (profile) => codes(check([{ text: MASTER }], { profile })).filter((c) => c.startsWith("APPLE_"));
  assert.equal(its("none").length, 0);
  assert.ok(its("apple").length > 0);
});

test("wrong arguments", () => {
  assert.throws(() => check([]), /at least one playlist/);
  assert.throws(() => check([{ text: MEDIA }], { profile: "android" }), /Unknown profile android/);
  assert.throws(() => check([{ url: "no t", text: MEDIA }]), /Not a valid URL/);
});
