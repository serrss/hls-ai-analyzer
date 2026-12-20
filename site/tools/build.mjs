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

const HERO = [
  ["vod", "VOD"], ["master", "Master"], ["low-latency", "Low latency"], ["security", "Security"], ["apple", "Apple"], ["clean", "Clean"],
].map(([name, label]) => ({ label, ...sample("hero", name) }));

const heroTabs = HERO.map((s, i) =>
  `<button role="tab" type="button" id="tab-${s.name}" aria-controls="s-${s.name}" aria-selected="${i === 0}"${i ? ' tabindex="-1"' : ""}>${s.label}</button>`).join("");

const heroPanels = HERO.map((s, i) => {
  const worst = new Map();
  for (const f of s.findings) if (f.line && !worst.has(f.line)) worst.set(f.line, level(f.severity));
  const lines = s.lines.map((l, n) =>
    `<li id="${s.name}-${n + 1}"${worst.has(n + 1) ? ` class="${worst.get(n + 1)}"` : ""}><code>${tagName(l)}</code></li>`).join("");
  const found = s.findings.map((f) => `
        <li class="${level(f.severity)}"><button type="button"${f.line ? ` data-line="${s.name}-${f.line}"` : ""}>
          <span class="f-top"><i></i><b>${f.code}</b>${f.line ? `<em>line ${f.line}</em>` : ""}</span>
          <span class="f-msg">${esc(f.message)}</span>${f.reference ? `<span class="f-ref">${esc(f.reference)}</span>` : ""}
        </button></li>`).join("");
  const c = s.counts;
  return `
    <div class="sample" role="tabpanel" id="s-${s.name}" aria-labelledby="tab-${s.name}"${i ? " hidden" : ""}>
      <div class="screen"><div class="scr-top"><span>${s.name}.m3u8</span><span class="res ${s.status}">${s.status}</span></div>
        <ol class="pl">${lines}</ol><span class="beam"></span></div>
      <div class="found"><div class="found-top"><strong>Findings</strong><span>${c.errors} errors · ${c.warnings} warnings · ${c.info} info</span></div>
        <ul>${found || '<li class="none">No problems found.</li>'}</ul></div>
    </div>`;
}).join("");

const ROUNDS = readdirSync(join(site, "samples", "game")).filter((f) => f.endsWith(".m3u8")).sort()
  .map((f) => sample("game", f.replace(".m3u8", "")));
const rounds = ROUNDS.map((s, i) => {
  const bug = s.findings[0];
  if (!bug?.line) fail(`game/${s.name} needs a first finding with a line`);
  return `
      <div class="round" data-answer="${bug.line}"${i ? " hidden" : ""}>
        <ol class="pl">${s.lines.map((l, n) => `<li><button type="button" data-n="${n + 1}"><code>${tagName(l)}</code></button></li>`).join("")}</ol>
        <div class="reveal" hidden><p class="r-code ${level(bug.severity)}"><b>${bug.code}</b> <span>line ${bug.line}</span></p>
          <p>${esc(bug.message)}</p>${bug.reference ? `<p class="f-ref">${esc(bug.reference)}</p>` : ""}</div>
      </div>`;
}).join("");

// ---- pieces made from the list of checks
const groupTiles = groups.map((g) => `
        <a class="g" href="/checks#${slug(g.name)}"><b>${g.checks.length}</b><span>${esc(g.name)}</span></a>`).join("");
const checkRows = groups.map((g) => `
      <section class="cg" id="${slug(g.name)}" data-group="${slug(g.name)}"><h2>${esc(g.name)} <sup>${g.checks.length}</sup></h2>
        <ul>${g.checks.map((c) => `
          <li class="ck ${level(c.severity)}" id="${c.code}" data-sev="${esc(c.severity.toLowerCase())}">
            <a class="ck-code" href="#${c.code}">${c.code}</a><span class="sev">${esc(c.severity)}</span>
            <p>${esc(c.text)}</p>${c.reference ? `<span class="f-ref">${esc(c.reference)}</span>` : ""}</li>`).join("")}
        </ul></section>`).join("");
// A check with two severities counts once, as the higher one, which is listed first.
const count = (sev) => checks.filter((c) => c.severity.startsWith(sev)).length;

const version = read(repo, "pom.xml").match(/<artifactId>hls-analyzer<\/artifactId>\s*<version>([^<]+)/)?.[1] ?? fail("no version in pom.xml");
const versions = new Set([...HERO, ...ROUNDS].map((s) => s.version));
if (versions.size !== 1) fail(`samples come from different versions: ${[...versions]}`);

// ---- the latest evaluation
const results = join(repo, "evaluation", "results");
const run = JSON.parse(read(results, readdirSync(results).filter((f) => f.endsWith(".json")).sort().at(-1)));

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
  evalStreams: run.streams, evalAnalyzed: run.analyzed, evalProblems: run.status.WARN + run.status.FAIL, evalClean: run.status.OK,
  evalSeconds: run.medianSeconds, evalVersion: run.version,
  evalDate: new Date(`${run.date}T12:00:00Z`).toLocaleDateString("en-US", { dateStyle: "long", timeZone: "UTC" }),
  version, total, errors: count("ERROR"), warnings: count("WARNING"), infos: count("INFO"),
  security: groups.find((g) => g.name === "Security")?.checks.length ?? fail("no Security section"),
  apple: groups.find((g) => g.name === "Apple devices")?.checks.length ?? fail("no Apple devices section"),
  sampleVersion: [...versions][0], heroTabs, heroPanels, rounds, roundCount: ROUNDS.length, groupTiles, checkRows,
  groupButtons: groups.map((g) => `<button type="button" data-g="${slug(g.name)}" aria-pressed="false">${esc(g.name)}</button>`).join(""),
};

// ---- write dist
const dist = join(site, "dist");
rmSync(dist, { recursive: true, force: true });
mkdirSync(dist, { recursive: true });
cpSync(join(site, "src"), dist, { recursive: true });
const parts = { head: read(site, "src", "_head.html"), foot: read(site, "src", "_foot.html") };
for (const f of readdirSync(dist)) {
  if (f.startsWith("_") && f.endsWith(".html")) { rmSync(join(dist, f)); continue; }
  if (f === "player.js") writeFileSync(join(dist, f), read(dist, f).replace(/{{(\w+)}}/g, (_, k) => values[k] ?? fail(`${f} uses unknown value ${k}`)));
  if (!f.endsWith(".html")) continue;
  const html = read(dist, f)
    .replace(/{{(head|foot)}}/g, (_, k) => parts[k])
    .replace(/{{(\w+)}}/g, (_, k) => values[k] ?? fail(`${f} uses unknown value ${k}`));
  for (const [, code] of html.matchAll(/data-check="([^"]+)"/g)) if (!known.has(code)) fail(`${f} names unknown check ${code}`);
  if (/<script(?![^>]*\bsrc=)|\son\w+=|style="/i.test(html)) fail(`${f} has inline script or style, which the CSP blocks`);
  writeFileSync(join(dist, f), html);
}
console.log(`site: built version ${version} with ${total} checks, ${HERO.length} samples and ${ROUNDS.length} rounds`);
