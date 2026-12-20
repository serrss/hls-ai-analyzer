// Builds site/dist from site/src, docs/CHECKS.md, evaluation/results and the saved analyzer results. No dependencies
// but hls.js for the player, which is in src/vendor as its authors published it.
//   node site/tools/build.mjs
import { createHash } from "node:crypto";
import { cpSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const site = join(dirname(fileURLToPath(import.meta.url)), "..");
const repo = join(site, "..");
const read = (...p) => readFileSync(join(...p), "utf8");
const esc = (s) => String(s).replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
const fail = (why) => { console.error(`site: ${why}`); process.exit(1); };

// ---- the list of checks, from the same table the analyzer reads
const sections = [];
for (const line of read(repo, "docs", "CHECKS.md").split("\n")) {
  if (line.startsWith("## ")) {
    sections.push({ name: line.slice(3).replace(/\s*\(.*/, "").trim(), checks: [] });
  } else if (line.startsWith("| `")) {
    const cells = line.split(/(?<!\\)\|/).map((c) => c.replace(/\\\|/g, "|").trim());
    sections.at(-1).checks.push({
      code: cells[1].replaceAll("`", ""), severity: cells[2], reference: cells[3], text: cells[4].replaceAll("`", ""),
    });
  }
}
const groups = sections.filter((s) => s.checks.length);
const checks = groups.flatMap((g) => g.checks);
const total = Number(read(repo, "docs", "CHECKS.md").match(/(\d+) checks in total/)?.[1]);
if (checks.length !== total) fail(`docs/CHECKS.md says ${total} checks but lists ${checks.length}`);
const known = new Set(checks.map((c) => c.code));

const level = (s) => s.split(/\W+/)[0].toLowerCase(); // "ERROR / WARNING" is styled as its first
const slug = (s) => s.toLowerCase().replace(/[^a-z]+/g, "-").replace(/^-|-$/g, "");

// ---- playlists with the analyzer's real findings
const sample = (folder, name) => {
  const result = JSON.parse(read(site, "samples", folder, `${name}.json`));
  for (const f of result.findings) if (!known.has(f.code)) fail(`${name}.json has unknown code ${f.code}`);
  return { name, lines: read(site, "samples", folder, `${name}.m3u8`).trimEnd().split("\n"), ...result };
};

const tagName = (l) => esc(l).replace(/^(#EXT[A-Z0-9-]*)/, "<b>$1</b>");

const SINGLE = [
  ["vod", "VOD"], ["master", "Master"], ["low-latency", "Low latency"], ["security", "Security"], ["apple", "Apple"], ["clean", "Clean"],
].map(([name, label]) => ({ label, ...sample("single", name) }));

const tabs = (list) => list.map(({ name, label }, i) =>
  `<button role="tab" type="button" id="tab-${name}" aria-controls="s-${name}" aria-selected="${i === 0}"${i ? ' tabindex="-1"' : ""}>${label}</button>`).join("");
const plural = (n, word) => `${n} ${word}${n === 1 ? "" : "s"}`;
const summary = (c) => [c.errors && plural(c.errors, "error"), c.warnings && plural(c.warnings, "warning"), c.info && plural(c.info, "hint")]
  .filter(Boolean).join(", ").replace(/, (?=[^,]*$)/, " and ") || "nothing";
const playlist = (lines, from, marks, id = "") => `<ol class="pl">${lines.map((l, i) => {
  const n = from + i;
  return `<li data-n="${n}"${id ? ` id="${id}-${n}"` : ""}${marks.has(n) ? ` class="${marks.get(n)}"` : ""}><code>${tagName(l)}</code></li>`;
}).join("")}</ol>`;

const samplePanels = SINGLE.map((s, i) => {
  const worst = new Map();
  for (const f of s.findings) if (f.line && !worst.has(f.line)) worst.set(f.line, level(f.severity));
  const found = s.findings.map((f) => `
        <li class="${level(f.severity)}"><button type="button"${f.line ? ` data-line="${s.name}-${f.line}"` : ""}>
          <span class="f-top"><b>${f.code}</b>${f.line ? `<em>line ${f.line}</em>` : ""}</span>
          <span class="f-msg">${esc(f.message)}</span>${f.reference ? `<span class="f-ref">${esc(f.reference)}</span>` : ""}
        </button></li>`).join("");
  return `
    <div class="sample" role="tabpanel" id="s-${s.name}" aria-labelledby="tab-${s.name}"${i ? " hidden" : ""}>
      <div class="file"><p class="bar"><span>${s.name}.m3u8</span><span class="res ${s.status}">${s.status}</span></p>${playlist(s.lines, 1, worst, s.name)}</div>
      <div class="found"><p class="bar"><span>Findings</span><span>${summary(s.counts)}</span></p>
        <ul>${found || '<li class="none">No problems found.</li>'}</ul></div>
    </div>`;
}).join("");

// ---- the stream at the top of the home page: its playlists as lanes, and where in them each finding is
const LANES = ["1080p", "720p", "360p", "audio", "subs"].map((name) => {
  const lane = { name, file: `${name}.m3u8`, blocks: [], cuts: 0, key: 0, total: 0 };
  lane.lines = read(site, "samples", "stream", lane.file).trimEnd().split("\n");
  let next = {};
  lane.lines.forEach((l, i) => {
    if (l.startsWith("#EXT-X-KEY")) lane.key = i + 1;
    else if (l === "#EXT-X-DISCONTINUITY") { next.cut = true; lane.cuts++; }
    else if (l.startsWith("#EXTINF:")) next = { ...next, line: i + 1, seconds: parseFloat(l.slice(8)) };
    else if (!l.startsWith("#")) { lane.blocks.push({ ...next, at: lane.total, marks: [] }); lane.total += next.seconds; next = {}; }
  });
  return lane;
});
const length = Math.max(...LANES.map((l) => l.total));
const [adStart, adEnd] = LANES[0].blocks.filter((b) => b.cut).map((b) => b.at);
for (const lane of LANES) { // what the others have and this one doesn't
  const missing = length - lane.total, step = LANES[0].blocks.at(-1).seconds;
  for (let at = lane.total; at < length - 0.01; at += step) lane.blocks.push({ missing, at, seconds: step, marks: [] });
}
const VIDEO = LANES.filter((l) => /^\d/.test(l.name)), seconds = (s) => `${s.toFixed(1)} s`;
const stream = JSON.parse(read(site, "samples", "stream", "master.json"));
// For findings without a line: the blocks they are about, and the facts to compare.
const ABOUT = {
  VARIANT_DURATION_MISMATCH: { lanes: VIDEO, fact: (l) => seconds(l.total), bad: (l) => l.total < length, marks: (b) => b.missing },
  RENDITION_DURATION_MISMATCH: { lanes: [LANES[0], ...LANES.slice(VIDEO.length)], fact: (l) => seconds(l.total), bad: (l) => l.total < length, marks: (b) => b.missing },
  VARIANT_DISCONTINUITIES_DIFFER: { lanes: VIDEO, fact: (l) => plural(l.cuts, "discontinuity").replace(/ys$/, "ies"), bad: (l) => l.cuts < LANES[0].cuts, marks: (b) => Math.abs(b.at - adEnd) < 0.01 },
  SEC_VARIANTS_PARTLY_ENCRYPTED: { lanes: VIDEO, fact: (l) => l.key ? "AES-128" : "not encrypted", bad: (l) => !l.key, marks: () => true },
};
stream.findings.forEach((f, i) => {
  if (!known.has(f.code)) fail(`stream/master.json has unknown code ${f.code}`);
  const lane = LANES.find((l) => l.file === f.file);
  if (lane && f.line) {
    const marked = f.line === lane.key ? lane.blocks : lane.blocks.filter((b) => b.line === f.line);
    if (!marked.length) fail(`${f.code} is on line ${f.line} of ${f.file}, where no segment is`);
    marked.forEach((b) => b.marks.push(i));
    const from = Math.max(1, f.line - 2);
    f.where = `${f.file}, line ${f.line}`;
    f.proof = playlist(lane.lines.slice(from - 1, f.line + 2), from, new Map([[f.line, level(f.severity)]]));
  } else {
    const about = ABOUT[f.code] ?? fail(`the home page can't show ${f.code} yet, see ABOUT in build.mjs`);
    const bad = about.lanes.filter(about.bad);
    bad.forEach((l) => l.blocks.filter(about.marks).forEach((b) => b.marks.push(i)));
    f.where = bad.map((l) => l.file).join(" and ");
    f.proof = `<dl class="facts">${about.lanes.map((l) => `<div${about.bad(l) ? ` class="${level(f.severity)}"` : ""}><dt>${l.file}</dt><dd>${about.fact(l)}</dd></div>`).join("")}</dl>`;
  }
});
const lanes = LANES.map((l) => `
      <div class="lane l-${l.name}${l.key ? " locked" : ""}"><b>${l.name}</b>${l.blocks.map((b) =>
    `<i class="${[b.missing ? "missing" : b.at >= adStart && b.at < adEnd ? "ad" : "", b.cut ? "cut" : "", b.marks.includes(0) ? "hit" : ""].filter(Boolean).join(" ")}" data-s="${b.seconds}"${b.marks.length ? ` data-f="${b.marks.join(" ")}"` : ""}></i>`).join("")}</div>`).join("");
const streamTabs = stream.findings.map((f, i) => `
        <button role="tab" type="button" class="${level(f.severity)}" id="find-${i}" aria-controls="proof-${i}" aria-selected="${i === 0}"${i ? ' tabindex="-1"' : ""}><b>${f.code}</b><span>${f.where}</span></button>`).join("");
const streamPanels = stream.findings.map((f, i) => `
      <div class="proof ${level(f.severity)}" role="tabpanel" id="proof-${i}" aria-labelledby="find-${i}"${i ? " hidden" : ""}>
        ${f.proof}
        <p>${esc(f.message)}</p>
        <p class="rule"><a data-check="${f.code}" href="/checks#${f.code}">${f.reference ? esc(f.reference) : "About this check"}</a></p>
      </div>`).join("");
// Inline styles are off, so the widths of the segments go into the style sheet.
const widths = [...new Set(LANES.flatMap((l) => l.blocks.map((b) => b.seconds)))].map((s) => `.lane i[data-s="${s}"]{flex-grow:${s}}`).join("");

const ROUNDS = readdirSync(join(site, "samples", "game")).filter((f) => f.endsWith(".m3u8")).sort()
  .map((f) => sample("game", f.replace(".m3u8", "")));
const rounds = ROUNDS.map((s, i) => {
  const bug = s.findings[0];
  if (!bug?.line) fail(`game/${s.name} needs a first finding with a line`);
  return `
      <div class="round" data-answer="${bug.line}"${i ? " hidden" : ""}>
        <ol class="pl">${s.lines.map((l, n) => `<li data-n="${n + 1}"><button type="button"><code>${tagName(l)}</code></button></li>`).join("")}</ol>
        <div class="reveal" hidden><p class="r-code ${level(bug.severity)}"><b>${bug.code}</b> <span>line ${bug.line}</span></p>
          <p>${esc(bug.message)}</p>${bug.reference ? `<p class="f-ref">${esc(bug.reference)}</p>` : ""}</div>
      </div>`;
}).join("");

// ---- pieces made from the list of checks
const wide = (g) => g.name === "Apple devices"; // the widest after the first, so it gets a row of its own at the end
const wall = [...groups].sort((a, b) => wide(a) - wide(b)).map((g) => `
      <section class="wall-g"><h3><a href="/checks#${slug(g.name)}">${esc(g.name)}</a> <span>${g.checks.length}</span></h3>
        <p aria-hidden="true">${g.checks.map((c) => `<a class="${level(c.severity)}" href="/checks#${c.code}" tabindex="-1" data-t="${esc(c.text)}" data-c="${c.code}"></a>`).join("")}</p></section>`).join("");
const checkRows = groups.map((g) => `
      <section class="cg" id="${slug(g.name)}" data-group="${slug(g.name)}"><h2>${esc(g.name)} <sup>${g.checks.length}</sup></h2>
        <ul>${g.checks.map((c) => `
          <li class="ck ${level(c.severity)}" id="${c.code}" data-sev="${esc(c.severity.toLowerCase())}">
            <a class="ck-code" href="#${c.code}">${c.code}</a><span class="sev">${esc(c.severity[0] + c.severity.slice(1).toLowerCase().replace(" / ", " or "))}</span>
            <p>${esc(c.text)}</p>${c.reference ? `<span class="f-ref">${esc(c.reference)}</span>` : ""}</li>`).join("")}
        </ul></section>`).join("");
// A check with two severities counts once, as the higher one, which is listed first.
const count = (sev) => checks.filter((c) => c.severity.startsWith(sev)).length;

const version = read(repo, "pom.xml").match(/<artifactId>hls-analyzer<\/artifactId>\s*<version>([^<]+)/)?.[1] ?? fail("no version in pom.xml");
const versions = new Set([stream, ...SINGLE, ...ROUNDS].map((s) => s.version));
if (versions.size !== 1) fail(`samples come from different versions: ${[...versions]}`);

// ---- the latest evaluation
const results = join(repo, "evaluation", "results");
const run = JSON.parse(read(results, readdirSync(results).filter((f) => f.endsWith(".json")).sort().at(-1)));

const strip = [["fail", run.status.FAIL], ["warn", run.status.WARN], ["ok", run.status.OK], ["gone", run.notFetched]]
  .map(([kind, n]) => `<i class="${kind}"></i>`.repeat(n)).join("");
if (run.status.FAIL + run.status.WARN + run.status.OK + run.notFetched !== run.streams) fail("the numbers of the evaluation don't add up");

// ---- the player: exactly the files of the npm package hls.js, checked again on each build
const HLSJS = "1.7.5";
const VENDOR = {
  [`hls-${HLSJS}.min.js`]: "99a4302fc2142d36c221ab34a88a0804efe1f4670b4420da8e2a712f4f77d85a",
  [`hls-${HLSJS}.worker.js`]: "189e7975252973e1c1ca9f108b33575a0b490227119b136e06e4a2af4a86876c",
};
for (const [f, hash] of Object.entries(VENDOR)) {
  const actual = createHash("sha256").update(readFileSync(join(site, "src", "vendor", f))).digest("hex");
  if (actual !== hash) fail(`src/vendor/${f} isn't the published file`);
}

const values = {
  hlsjs: HLSJS,
  evalStreams: run.streams, evalFail: run.status.FAIL, evalWarn: run.status.WARN, evalClean: run.status.OK, evalGone: run.notFetched, strip,
  evalSeconds: run.medianSeconds, evalVersion: run.version,
  evalDate: new Date(`${run.date}T12:00:00Z`).toLocaleDateString("en-US", { dateStyle: "long", timeZone: "UTC" }),
  version, total, errors: count("ERROR"), warnings: count("WARNING"), infos: count("INFO"),
  security: groups.find((g) => g.name === "Security")?.checks.length ?? fail("no Security section"),
  apple: groups.find((g) => g.name === "Apple devices")?.checks.length ?? fail("no Apple devices section"),
  sampleVersion: [...versions][0], sampleTabs: tabs(SINGLE), samplePanels, lanes, streamTabs, streamPanels, streamSeconds: length,
  streamSummary: summary(stream.counts), rounds, roundCount: ROUNDS.length, wall, checkRows,
  groupButtons: groups.map((g) => `<button type="button" data-g="${slug(g.name)}" aria-pressed="false">${esc(g.name)}</button>`).join(""),
};

// ---- write dist
const dist = join(site, "dist");
rmSync(dist, { recursive: true, force: true });
mkdirSync(dist, { recursive: true });
cpSync(join(site, "src"), dist, { recursive: true });
const parts = { head: read(site, "src", "_head.html"), top: read(site, "src", "_top.html"), foot: read(site, "src", "_foot.html") };
for (const f of readdirSync(dist)) {
  if (f.startsWith("_") && f.endsWith(".html")) { rmSync(join(dist, f)); continue; }
  if (f === "player.js") writeFileSync(join(dist, f), read(dist, f).replace(/{{(\w+)}}/g, (_, k) => values[k] ?? fail(`${f} uses unknown value ${k}`)));
  if (f === "style.css") writeFileSync(join(dist, f), `${read(dist, f)}${widths}\n`);
  if (!f.endsWith(".html")) continue;
  const here = `<a href="/${f.replace(".html", "")}"`;
  const html = read(dist, f)
    .replace(/{{(head|top|foot)}}/g, (_, k) => k === "top" ? parts.top.replace(here, `${here} aria-current="page"`) : parts[k])
    .replace(/{{(\w+)}}/g, (_, k) => values[k] ?? fail(`${f} uses unknown value ${k}`));
  for (const [, code] of html.matchAll(/data-check="([^"]+)"/g)) if (!known.has(code)) fail(`${f} names unknown check ${code}`);
  if (/<script(?![^>]*\bsrc=)|\son\w+=|style="/i.test(html)) fail(`${f} has inline script or style, which the CSP blocks`);
  writeFileSync(join(dist, f), html);
}
console.log(`site: built version ${version} with ${total} checks, ${SINGLE.length} samples and ${ROUNDS.length} rounds`);
