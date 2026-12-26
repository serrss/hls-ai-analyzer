// The module has to say exactly what the Java classes say. This breaks the sample playlists in thousands of ways and compares
// both reports. After building both:  node --test web/test/*.mjs
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";

const repo = fileURLToPath(new URL("../..", import.meta.url));
const { check, compare, drm, fix, version } = await import(new URL("../target/hls-checker.js", import.meta.url));
const samples = join(repo, "site", "samples");
const NOW = 1797780000000, EACH = Number(process.env.MUTATIONS ?? 60);

const read = (f) => readFileSync(join(samples, f), "utf8");
const files = ["game", "single", "stream"].flatMap((d) => readdirSync(join(samples, d)).filter((f) => f.endsWith(".m3u8")).map((f) => `${d}/${f}`));
const every = files.flatMap((f) => read(f).split("\n"));

let seed = 7; // the same playlists on each run
const pick = (n) => { seed = (seed * 1103515245 + 12345) & 0x7fffffff; return (seed >> 8) % n; };
const one = (list) => list[pick(list.length)];
const HOSTS = ["http://10.0.0.1", "https://user:pw@h.example.com", "http://[::1]", "//x.local", "file:///etc", "https://h.example.com:99999", "http://999.1.1.1", "https://h.example.com.", "https://.example.com", "http://u@..", "//.x"];
const ENDS = [" ", "\t", "\r", "\u00a0", "\u3000", "é", "😀", "\u0000", ",X=1"];
const CHANGES = [
  (lines, i) => lines.splice(i, 1),
  (lines, i) => lines.splice(i, 0, one(every)),
  (lines, i) => { lines[i] = lines[i].slice(0, pick(lines[i].length + 1)); },
  (lines, i) => { lines[i] = lines[i].replace(/\d+(\.\d+)?/, () => String(one([0, -1, 1e10, 3.5, 99999999999999999999n, 7]))); },
  (lines, i) => { const k = lines[i].indexOf('"'); if (k >= 0) lines[i] = lines[i].slice(0, k) + lines[i].slice(k + 1); },
  (lines, i) => { lines[i] = lines[i].replace(",", ",,"); },
  (lines, i) => { lines[i] += one(ENDS); },
  (lines, i) => { const k = pick(lines.length); [lines[i], lines[k]] = [lines[k], lines[i]]; },
  (lines, i) => { lines[i] = lines[i].replace(/=(YES|NO|NONE|VOD|AUDIO|AES-128)\b/, (t) => one([t.toLowerCase(), `="${t.slice(1)}"`])); },
  (lines, i) => { lines[i] = lines[i].replace(/(URI|CODECS|NAME|AUDIO)="([^",]+)"/, "$1=$2"); },
  (lines, i) => { if (lines[i] && !lines[i].startsWith("#")) lines[i] = one([` ${lines[i]}`, lines[i].replace("/", "\\"), `my ${lines[i]}`, `100%${lines[i]}`]); },
  (lines, i) => lines.unshift(one(["\ufeff", "", "#"])),
  (lines, i) => { const k = lines.findIndex((l) => l.startsWith("#EXT-X-MEDIA-SEQUENCE")); if (k > 0) lines.push(...lines.splice(k, 1)); },
  (lines, i) => { lines[i] = lines[i].replace(/https?:\/\/[^/"]+/, () => one(HOSTS)); },
];
const broken = (text) => {
  const lines = text.split("\n");
  for (let k = 1 + pick(4); k-- && lines.length;) one(CHANGES)(lines, pick(lines.length));
  return lines.join("\n");
};

const cases = [];
const add = (playlists) => { for (const profile of ["none", "apple"]) cases.push({ playlists, profile, now: NOW }); };
for (const f of files) {
  const url = `https://cdn.example.com/${f}`, text = read(f);
  add([{ url, text }]);
  for (let k = 0; k < EACH; k++) add([{ url, text: broken(text) }]);
}
for (let k = 0; k <= EACH * 5; k++) { // whole streams
  const all = ["master", "1080p", "720p", "360p", "audio", "subs"].map((f) => ({ url: `https://cdn.example.com/${f}.m3u8`, text: read(`stream/${f}.m3u8`) }));
  if (k) {
    for (const p of all) if (!pick(3)) p.text = broken(p.text);
    if (!pick(5)) { const p = all[1 + pick(5)]; delete p.text; p.problem = "HTTP 404"; }
    if (!pick(5)) all.splice(1 + pick(5), 1);
    if (!pick(6)) all[1].finalUrl = "http://other.example.com/x/y.m3u8?token=abc";
  }
  add(all);
}

const dir = mkdtempSync(join(tmpdir(), "parity-"));
after(() => rmSync(dir, { recursive: true, force: true }));

test("the version is the one of the analyzer", () => {
  assert.equal(version(), readFileSync(join(repo, "pom.xml"), "utf8").match(/<artifactId>hls-analyzer<\/artifactId>\s*<version>([^<]+)/)[1]);
});

test(`the same reports as in Java for ${cases.length} cases`, () => {
  const input = join(dir, "cases.jsonl"), output = join(dir, "reports.jsonl");
  writeFileSync(input, cases.map((c) => JSON.stringify(c)).join("\n"));
  execFileSync("java", ["-cp", join(repo, "target", "hls-analyzer.jar"), fileURLToPath(new URL("Reference.java", import.meta.url)), input, output, version()]);
  const reports = readFileSync(output, "utf8").trim().split("\n"), codes = new Set(), fixed = new Set();
  assert.equal(reports.length, cases.length);
  cases.forEach(({ playlists, ...options }, i) => {
    const { report: java, fixes } = JSON.parse(reports[i]);
    delete java.durationMs;
    for (const p of java.playlists) delete p.segments;
    for (const f of java.findings) codes.add(f.code);
    assert.deepEqual(check(playlists, options), java, `case ${i}: ${JSON.stringify(playlists)}`);
    for (const f of fixes) for (const c of f.changes) { c.codes.forEach((code) => fixed.add(code)); for (const k in c) if (c[k] === null) delete c[k]; }
    assert.deepEqual(fix(playlists.filter((p) => p.text !== undefined)), fixes, `corrections in case ${i}: ${JSON.stringify(playlists)}`);
  });
  assert.ok(codes.size > 90, `only ${codes.size} checks found something`);
  assert.ok(fixed.size > 20, `only ${fixed.size} of them were corrected: ${[...fixed]}`);
});

test("the same differences as in Java", () => {
  const folders = ["cdn/before", "cdn/after", "encoder/before", "encoder/after"].map((d) => readdirSync(join(samples, "compare", d)).filter((f) => f.endsWith(".m3u8"))
    .sort((a, b) => (b === "master.m3u8") - (a === "master.m3u8")).map((f) => ({ url: `https://cdn.example.com/${d}/${f}`, text: read(`compare/${d}/${f}`) })));
  const bent = (all) => all.map((p) => pick(2) ? { ...p, text: broken(p.text) } : p);
  const pairs = folders.flatMap((a) => folders.map((b) => [a, b])); // and then the broken ones, each with its neighbor
  for (let k = 0; k < EACH * 4; k++) { const n = pick(4); pairs.push([folders[n], bent(folders[pick(3) ? n ^ 1 : pick(4)])]); }
  const streams = cases.filter((c) => c.playlists.length > 1 && c.profile === "none").map((c) => c.playlists);
  streams.forEach((s, i) => pairs.push([streams[(i + 1) % streams.length], s], [streams[0], s]));
  cases.filter((c) => c.playlists.length === 1 && c.profile === "none").forEach((c, i, all) => { if (i) pairs.push([all[i - 1].playlists, c.playlists]); });

  const input = join(dir, "pairs.jsonl"), output = join(dir, "differences.jsonl"), seen = new Set(), failed = [];
  writeFileSync(input, pairs.map(([before, after]) => JSON.stringify({ compare: { before, after }, profile: "none", now: NOW })).join("\n"));
  execFileSync("java", ["-cp", join(repo, "target", "hls-analyzer.jar"), fileURLToPath(new URL("Reference.java", import.meta.url)), input, output, version()]);
  const results = readFileSync(output, "utf8").trim().split("\n");
  assert.equal(results.length, pairs.length);
  pairs.forEach(([before, after], i) => {
    const java = JSON.parse(results[i]), say = `pair ${i}: ${JSON.stringify([before, after])}`;
    let js;
    try { js = compare(before, after, { profile: "none", now: NOW }); } catch (e) { js = { failed: true }; }
    if (java.failed) failed.push(`${java.failed} in ${say}`.slice(0, 2000));
    assert.deepEqual(js, java.failed ? { failed: true } : java, say);
    for (const d of java.differences ?? []) seen.add(d.what?.replace(/\d+/, "N") ?? d.change);
  });
  assert.ok(seen.size > 30, `only ${seen.size} kinds of differences: ${[...seen]}`);
  assert.equal(failed.length, 0, `both failed for ${failed.length} of ${pairs.length} pairs, the first: ${failed[0]}`);
});

test("the same about DRM data as in Java", () => {
  const raw = (f) => readFileSync(join(samples, "drm", f)), init = raw("init.mp4"), texts = ["keys.txt", "old-key.txt"].map((f) => raw(f).toString());
  // The same tracks as they would be without encryption.
  const clear = Buffer.from(init.toString("latin1").replaceAll("encv", "avc1").replaceAll("enca", "mp4a").replaceAll("sinf", "free"), "latin1");
  const boxes = texts.flatMap((t) => [...t.matchAll(/base64,([^"]+)/g)].map((m) => m[1])), drmCases = [{ text: "", file: null }];
  const METHODS = ["SAMPLE-AES", "SAMPLE-AES-CTR", "AES-128", "NONE", "X"];
  const bent = (b) => { // some bytes are others, or the end is missing
    const c = Buffer.from(b);
    for (let k = pick(4); k--;) c[pick(c.length)] = one([0, 1, 7, 8, 16, 127, 128, 255, pick(256)]);
    return pick(3) ? c : c.subarray(0, pick(c.length + 1));
  };
  const text = () => {
    if (!pick(3)) { const b = bent(Buffer.from(one(boxes), "base64")); return one([b.toString("base64"), b.toString("hex"), `0x${b.toString("hex")}`, `data:text/plain;base64,${b.toString("base64")}`]); }
    let t = one(texts).split("\n").filter(() => pick(5)).map((l) => l.replace("SAMPLE-AES", () => pick(4) ? "SAMPLE-AES" : one(METHODS))).join("\n");
    if (!pick(2)) t = t.replace(/base64,([^"]+)/, (_, d) => `base64,${bent(Buffer.from(d, "base64")).toString("base64")}`);
    return pick(4) ? t : broken(t);
  };
  for (let k = 0; k < EACH * 60; k++) drmCases.push({ text: text(), file: pick(3) ? bent(pick(6) ? init : clear).toString("base64") : null });
  const input = join(dir, "drm.jsonl"), output = join(dir, "drm-out.jsonl"), codes = new Set();
  writeFileSync(input, drmCases.map((c) => JSON.stringify({ drm: c })).join("\n"));
  execFileSync("java", ["-cp", join(repo, "target", "hls-analyzer.jar"), fileURLToPath(new URL("Reference.java", import.meta.url)), input, output, version()]);
  const bare = (o) => JSON.parse(JSON.stringify(o, (_, v) => v === null ? undefined : v));
  readFileSync(output, "utf8").trim().split("\n").forEach((line, i) => {
    const java = bare(JSON.parse(line)), { text, file } = drmCases[i];
    for (const f of java.findings) codes.add(f.code);
    assert.deepEqual(drm(text, file === null ? null : new Int8Array(Buffer.from(file, "base64"))), java, `case ${i}: ${JSON.stringify(drmCases[i])}`);
  });
  for (const c of ["DRM_DATA_INVALID", "DRM_DATA_SCHEME_MISMATCH", "DRM_KEY_IDS_DIFFER", "DRM_KEY_ID_MISMATCH", "DRM_KEY_MISSING", "DRM_MEDIA_NOT_ENCRYPTED", "DRM_METHODS_DIFFER", "DRM_SCHEME_MISMATCH"]) assert.ok(codes.has(c), `${c} never came up`);
});

test("a corrected playlist has fewer problems and the same media", () => {
  const problems = (url, text) => check([{ url, text }], { now: NOW }).findings.filter((f) => f.severity !== "INFO" && !f.code.startsWith("SEC_"));
  const durations = (text) => text.split("\n").filter((l) => l.startsWith("#EXTINF")).map((l) => l.trim());
  let count = 0;
  for (const { playlists } of cases) for (const { url, finalUrl, text } of playlists) {
    if (text === undefined) continue;
    const [corrected] = fix([{ url, finalUrl, text }]);
    if (!corrected) continue;
    count++;
    const before = problems(url, text), after = problems(url, corrected.text), say = `${JSON.stringify(text)}\n-> ${JSON.stringify(corrected.text)}`;
    assert.ok(after.length < before.length, `${before.map((f) => f.code)} -> ${after.map((f) => f.code)} ${say}`);
    const known = new Set(before.map((f) => f.code));
    assert.deepEqual(after.map((f) => f.code).filter((c) => !known.has(c)), [], `new problems: ${say}`);
    assert.deepEqual(durations(corrected.text), durations(text), say);
    assert.deepEqual(fix([{ url, finalUrl, text: corrected.text }]), [], `a second run changes something: ${say}`);
  }
  assert.ok(count > 500, `only ${count} playlists were corrected`);
});
