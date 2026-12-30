// Builds site/dist from site/src, docs/CHECKS.md, evaluation/results and the saved analyzer results. No dependencies
// but hls.js for the player, which is in src/vendor as its authors published it.
//   node site/tools/build.mjs
import { createHash } from "node:crypto";
import { cpSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from "node:fs";
import { basename, dirname, join, relative } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { WAYS, own } from "../../evaluation/mutate.mjs";
import { results as reviewResults, title as modelName } from "../../evaluation/review.mjs";
import { anchor, render } from "./markdown.mjs";

const site = join(dirname(fileURLToPath(import.meta.url)), "..");
const repo = join(site, "..");
const read = (...p) => readFileSync(join(...p), "utf8");
const esc = (s) => String(s).replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
/** A browser would break --profile after its hyphens. */
// Short code stays in one piece: a browser would break --no-ai after its hyphens. Longer code breaks between its words and its choices. A long word begins
// a new line when that is enough for it, and only the longest ones break inside.
const inCode = (html) => {
  const size = (t) => t.replace(/&#\d+;/g, "x").length, broken = (w, at) => w.replace(at, "$&<wbr>");
  if (size(html) <= 32) return `<code class="nb">${html}</code>`;
  return `<code>${html.split(" ").map((w) => w.includes("|") ? broken(w, /\|/g) : size(w) <= 32 ? `<span class="nb">${w}</span>` : size(w) <= 44 ? `<span class="long">${w}</span>`
    : broken(w, w.includes(",") ? /,/g : /(?<!&#\d+)[;:.]/g)).join(" ")}</code>`;
};
const whole = (html) => html.replace(/--[a-z]+(?:-[a-z]+)*/g, '<span class="nb">$&</span>');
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
const fixable = new Set(read(repo, "docs", "CHECKS.md").match(/^These codes can be corrected.*$/m)?.[0].match(/(?<=`)[A-Z0-9_]+(?=`)/g));
for (const c of fixable) if (!known.has(c)) fail(`docs/CHECKS.md says that ${c} can be corrected, but doesn't list it`);
if (!fixable.size) fail("docs/CHECKS.md doesn't say what can be corrected");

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
  ["vod", "VOD"], ["master", "Master"], ["low-latency", "Low latency"], ["apple", "Apple"], ["clean", "Clean"],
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

const marked = (s) => {
  const worst = new Map();
  for (const f of s.findings) if (f.line && !worst.has(f.line)) worst.set(f.line, level(f.severity));
  return playlist(s.lines, 1, worst, s.name);
};
const found = (s) => s.findings.map((f) => `
        <li class="${level(f.severity)}"><button type="button"${f.line ? ` data-line="${s.name}-${f.line}"` : ""}>
          <span class="f-top"><b>${f.code}</b>${f.line ? `<em>line ${f.line}</em>` : ""}</span>
          <span class="f-msg">${esc(f.message)}</span>${f.reference ? `<span class="f-ref">${esc(f.reference)}</span>` : ""}
        </button></li>`).join("");
const samplePanels = SINGLE.map((s, i) => `
    <div class="sample" role="tabpanel" id="s-${s.name}" aria-labelledby="tab-${s.name}"${i ? " hidden" : ""}>
      <div class="file"><p class="bar"><span>${s.name}.m3u8</span><span class="res ${s.status}">${s.status}</span></p>${marked(s)}</div>
      <div class="found"><p class="bar"><span>Findings</span><span>${summary(s.counts)}</span></p>
        <ul>${found(s) || '<li class="none">No problems found.</li>'}</ul></div>
    </div>`).join("");
const SECURITY = sample("single", "security");
const securitySample = `<p class="bar"><span class="name">security.m3u8</span><span>${summary(SECURITY.counts)}</span></p>${marked(SECURITY)}<div class="found"><ul>${found(SECURITY)}</ul></div>`;

// ---- the recorded session: one row for each request, and what the analyzer says about them
const SESSION = JSON.parse(read(site, "samples", "session", "session.json"));
const requests = JSON.parse(read(site, "samples", "session", "session.har")).log.entries.map((e) => ({
  name: e.request.url.split("/").at(-1), status: e.response.status, at: Date.parse(e.startedDateTime) / 1000, seconds: e.time / 1000,
  first: Number(e.response.content.text?.match(/MEDIA-SEQUENCE:(\d+)/)?.[1]),
}));
const PLAYS = 6, zero = requests[0].at, sessionSeconds = Math.ceil(Math.max(...requests.map((r) => r.at + r.seconds)) - zero);
const WRONG = { // which requests a finding is about, and what to write next to them
  RECORDED_REQUEST_FAILED: [(r) => r.status >= 400, (r) => `failed, ${r.status}`],
  RECORDED_SEGMENTS_SLOW: [(r) => r.seconds > PLAYS, (r) => `${r.seconds.toFixed(1)} s to load ${PLAYS} s`],
  MEDIA_SEQUENCE_REGRESSED: [(r, i) => requests.slice(0, i).some((p) => p.first > r.first), () => "older than the last one"],
};
for (const f of SESSION.findings) {
  if (!WRONG[f.code]) fail(`the recorded session can't show ${f.code}`);
  const its = requests.filter((r, i) => WRONG[f.code][0](r, i));
  if (!its.length) fail(`the recorded session has no request for ${f.code}`);
  for (const r of its) { r.level = level(f.severity); r.note = WRONG[f.code][1](r); }
}
const share = (s) => `${+(s / sessionSeconds * 100).toFixed(2)}%`;
const sessionRows = requests.map((r) => {
  const left = r.at - zero, end = left + r.seconds, before = end > sessionSeconds * 0.55;
  return `
        <p${r.level ? ` class="${r.level}"` : ""}><span>${r.name}</span><svg width="100%" height="20"><rect x="${share(left)}" y="6" width="${share(Math.max(r.seconds, 0.3))}" height="8" rx="2"/>${r.note
    ? `<text x="${share(before ? left : end)}" dx="${before ? -8 : 8}" y="14.5"${before ? ' text-anchor="end"' : ""}>${esc(r.note)}</text>` : ""}</svg></p>`;
}).join("");
const sessionFindings = SESSION.findings.map((f) => `
        <li class="${level(f.severity)}"><p class="f-top"><b><a data-check="${f.code}" href="/checks/${f.code}">${f.code}</a></b></p><p class="f-msg">${esc(f.message)}</p></li>`).join("");

// ---- what a stream offers to people who can't hear or see it, and the quality that lost its captions
const HEARD = JSON.parse(read(site, "samples", "captions", "report.json"));
if (HEARD.findings.length !== 1) fail("the stream with captions should have one finding");
const language = new Intl.DisplayNames(["en"], { type: "language" });
const offers = [["closedCaptions", "Closed captions"], ["sdhSubtitles", "Subtitles with sounds"], ["subtitles", "Other subtitles"], ["audioDescription", "Audio description"]].map(([key, label]) => `
        <div><dt>${label}</dt><dd>${HEARD.accessibility[key].map((r) => `${esc(language.of(r.language))}${r.channel ? `, channel ${esc(r.channel)}` : ""}`).join(", ") || "None"}</dd></div>`).join("");
const captionFinding = HEARD.findings.map((f) => `
        <li class="${level(f.severity)}"><p class="f-top"><b><a data-check="${f.code}" href="/checks/${f.code}">${f.code}</a></b><em>line ${f.line}</em></p><p class="f-msg">${esc(f.message)}</p></li>`).join("");

// ---- the example on the home page: a stream drawn over time, and where in it each finding is
const LANES = [["1080p", "Video 1080p", "film"], ["720p", "Video 720p", "film"], ["360p", "Video 360p", "film"], ["audio", "Sound", "sound"], ["subs", "Subtitles", "text"]].map(([name, label, kind]) => {
  const lane = { name, label, kind, file: `${name}.m3u8`, blocks: [], cuts: 0, key: 0, total: 0 };
  lane.lines = read(site, "samples", "stream", lane.file).trimEnd().split("\n");
  let next = {};
  lane.lines.forEach((l, i) => {
    if (l.startsWith("#EXT-X-KEY")) lane.key = i + 1;
    else if (l.startsWith("#EXT-X-TARGETDURATION:")) lane.target = Number(l.split(":")[1]);
    else if (l === "#EXT-X-DISCONTINUITY") { next.cut = true; lane.cuts++; }
    else if (l.startsWith("#EXTINF:")) next = { ...next, line: i + 1, seconds: parseFloat(l.slice(8)) };
    else if (!l.startsWith("#")) { lane.blocks.push({ ...next, at: lane.total, marks: [], pins: [] }); lane.total += next.seconds; next = {}; }
  });
  return lane;
});
const length = Math.max(...LANES.map((l) => l.total)), step = LANES[0].blocks.at(-1).seconds, columns = length / step;
const [adStart, adEnd] = LANES[0].blocks.filter((b) => b.cut).map((b) => b.at);
for (const lane of LANES) { // what the others have and this one doesn't
  lane.missing = length - lane.total;
  for (let at = lane.total; at < length - 0.01; at += step) lane.blocks.push({ missing: true, at, seconds: step, marks: [], pins: [] });
  if (lane.blocks.length !== columns) fail(`${lane.file} has ${lane.blocks.length} segments, the example needs ${columns} to keep the lanes in line`);
}
const VIDEO = LANES.filter((l) => /^\d/.test(l.name)), seconds = (s) => `${s.toFixed(1)} s`;
const stream = JSON.parse(read(site, "samples", "stream", "master.json"));
const ends = { fact: (l) => seconds(l.total), bad: (l) => l.missing > 0, marks: (b) => b.missing };
// What each finding means in plain words: a title, a note for its place in the picture, and what comes of it. The ones
// without a line also say which blocks they are about and which facts to compare.
const STORY = {
  EXTINF_EXCEEDS_TARGET: { say: ([l], [b]) => ["One segment is too long", `${seconds(b.seconds)} long, ${l.target} s allowed`,
    `This playlist allows segments of up to ${l.target} seconds. A longer one can make playback stall.`] },
  SEC_VARIANTS_PARTLY_ENCRYPTED: { lanes: VIDEO, fact: (l) => l.key ? "AES-128" : "not encrypted", bad: (l) => !l.key, marks: (b) => !b.missing,
    say: ([l]) => ["Only one quality is encrypted", "Not encrypted", `${VIDEO.find((v) => v.key).name} needs a key. Anyone without it can simply watch ${l.name}.`] },
  VARIANT_DURATION_MISMATCH: { lanes: VIDEO, ...ends,
    say: ([l]) => [`${l.name} ends ${l.missing} seconds early`, `${l.missing} s missing`, `On a slow connection the player picks ${l.name}, and the viewer never sees the end.`] },
  VARIANT_DISCONTINUITIES_DIFFER: { lanes: VIDEO, fact: (l) => plural(l.cuts, "discontinuity").replace(/ys$/, "ies"), bad: (l) => l.cuts < LANES[0].cuts, marks: (b) => Math.abs(b.at - adEnd) < 0.01,
    say: ([l]) => [`${l.name} doesn't mark the end of the ad`, "Marker missing", `The other qualities mark where the ad starts and where it ends. ${l.name} marks only the start, so a player that switches to it can get out of step.`] },
  SEC_KEY_OVER_HTTP: { say: ([l]) => [`The key for ${l.name} isn't protected`, "Key sent over plain http", `${l.name} is encrypted, but its key travels in the open. Whoever sees it can decrypt the video.`] },
  RENDITION_DURATION_MISMATCH: { lanes: [LANES[0], ...LANES.slice(VIDEO.length)], ...ends,
    say: ([l]) => [`The subtitles stop ${l.missing} seconds early`, `${l.missing} s missing`, `The video goes on for another ${l.missing} seconds without them.`] },
};
stream.findings.forEach((f, i) => {
  if (!known.has(f.code)) fail(`stream/master.json has unknown code ${f.code}`);
  const story = STORY[f.code] ?? fail(`the home page can't explain ${f.code} yet, see STORY in build.mjs`);
  const lane = LANES.find((l) => l.file === f.file), named = lane && f.line;
  const bad = named ? [lane] : story.lanes.filter(story.bad);
  f.where = named ? `${lane.file}:${f.line}` : bad[0].file;
  const places = bad.map((l) => l.blocks.filter(!named ? story.marks : f.line === l.key ? () => true : (b) => b.line === f.line));
  if (!places.length || places.some((m) => !m.length)) fail(`the example has no segment for ${f.code}`);
  for (const m of places) { m[0].pins.push(i); m.forEach((b) => b.marks.push(i)); }
  [f.title, f.note, f.why] = story.say(bad, places[0]);
  if (named) {
    const from = Math.max(1, f.line - 2);
    f.proof = `<div><p class="p-file">${lane.file}</p>${playlist(lane.lines.slice(from - 1, f.line + 2), from, new Map([[f.line, level(f.severity)]]))}</div>`;
  } else {
    f.proof = `<dl class="facts">${story.lanes.map((l) => `<div${story.bad(l) ? ` class="${level(f.severity)}"` : ""}><dt>${l.file}</dt><dd>${story.fact(l)}</dd></div>`).join("")}</dl>`;
  }
});
const pin = (i) => `<b class="pin ${level(stream.findings[i].severity)}${i ? "" : " on"}">${i + 1}</b>`;
const clock = (s) => `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
const TICK = 12, ticks = Array.from({ length: length / TICK }, (_, i) => clock(i * TICK));
// What a block looks like: frames of a film (tools/frames.mjs draws them), a wave for sound, short lines for subtitles.
const chance = (n) => { const s = Math.sin(n * 127.1) * 43758.5453; return s - Math.floor(s); };
const isAd = (b) => b.at >= adStart && b.at < adEnd;
const inside = { film: () => "", sound: (b, i) => {
  const bars = Array.from({ length: 24 }, (_, k) => {
    const n = i * 24 + k, size = (isAd(b) ? 5 + 4 * chance(n) : (2 + 6 * chance(n)) * (0.45 + 0.55 * Math.abs(Math.sin(n / 5.3)))).toFixed(1);
    return `M${k * 2 + 1} ${(10 - size).toFixed(1)}v${size * 2}`;
  }).join("");
  return `<svg viewBox="0 0 48 20" preserveAspectRatio="none"><path d="${bars}"/></svg>`;
}, text: (b, i) => isAd(b) ? "" : `<svg viewBox="0 0 100 20" preserveAspectRatio="none"><path d="M${[8, 14, 11][i % 3]} 7H${58 + Math.round(34 * chance(i + 3))}M8 13H${30 + Math.round(40 * chance(i + 40))}"/></svg>` };
const LOCK = '<svg viewBox="0 0 12 14" aria-hidden="true"><path d="M3 6V4a3 3 0 0 1 6 0v2h1.2c.4 0 .8.4.8.8v5.4c0 .4-.4.8-.8.8H1.8c-.4 0-.8-.4-.8-.8V6.8c0-.4.4-.8.8-.8zm1.4 0h3.2V4a1.6 1.6 0 0 0-3.2 0z"/></svg>';
const block = (lane) => (b, i) => {
  const kind = [b.missing ? "missing" : isAd(b) ? "ad" : "", b.marks.includes(0) ? "hit" : ""].filter(Boolean).join(" ");
  return `<i${kind ? ` class="${kind}"` : ""} data-s="${b.seconds}"${b.marks.length ? ` data-f="${b.marks.join(" ")}"` : ""}>${b.missing ? "" : inside[lane.kind](b, i)}${b.pins.map(pin).join("")}</i>`;
};
const lanes = `
        <div class="lane ruler"><span></span><p class="segs">${ticks.map((t, i) => `<span>${t}${i === ticks.length - 1 ? `<em>${clock(length)}</em>` : ""}</span>`).join("")}</p></div>
        <div class="lane over"><span></span><p class="segs"><span class="ad-label">Ad break</span></p></div>${LANES.map((l) => `
        <div class="lane"><span class="name">${l.label}${l.key ? `<small>${LOCK}encrypted</small>` : ""}</span><div class="segs ${l.kind} q${l.name}">${l.blocks.map(block(l)).join("")}</div></div>`).join("")}`;
const streamTabs = stream.findings.map((f, i) => `
        <button role="tab" type="button" class="${level(f.severity)}" id="find-${i}" aria-controls="proof-${i}" aria-selected="${i === 0}"${i ? ' tabindex="-1"' : ""} data-note="${esc(f.note)}">${pin(i)}<span>${esc(f.title)}</span><code>${f.where}</code></button>`).join("");
const streamPanels = stream.findings.map((f, i) => `
      <div class="proof ${level(f.severity)}" role="tabpanel" id="proof-${i}" aria-labelledby="find-${i}"${i ? " hidden" : ""}>
        <p class="why">${esc(f.why)}</p>
        ${f.proof}
        <div class="says"><h3>The analyzer's report</h3>
          <p class="f-top"><b>${f.code}</b></p>
          <p>${esc(f.message)}</p>
          <p class="rule"><a data-check="${f.code}" href="/checks/${f.code}">${f.reference ? esc(f.reference) : "About this check"}</a></p></div>
      </div>`).join("");
// Inline styles are off, so what depends on the stream goes into the style sheet.
const drawn = [
  ...[...new Set(LANES.flatMap((l) => l.blocks.map((b) => b.seconds)))].map((s) => `.segs i[data-s="${s}"]{flex-grow:${s}}`),
  ...Array.from({ length: columns }, (_, i) => `.film i:nth-child(${i + 1}){background-position-y:${+(i / (columns - 1) * 100).toFixed(2)}%}`),
  `.t-rows p a{flex:0 0 ${+(100 / Math.max(...groups.map((g) => g.checks.length))).toFixed(4)}%}`,
  `.over .segs,.ruler .segs{grid-template-columns:repeat(${columns},minmax(0,1fr))}`,
  `.ad-label{grid-column:${adStart / step + 1}/${adEnd / step + 1}}`,
  `.ruler .segs span{grid-column:span ${TICK / step}}`,
].join("");
const WORDS = ["No", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine"];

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
const RANK = { error: 0, warning: 1, info: 2 };
const tally = [...groups].sort((a, b) => b.checks.length - a.checks.length).map((g) => `
        <section><h3><a href="/checks#${slug(g.name)}">${esc(g.name)}</a></h3><p aria-hidden="true">${[...g.checks].sort((a, b) => RANK[level(a.severity)] - RANK[level(b.severity)]).map((c) =>
    `<a class="${level(c.severity)}" href="/checks/${c.code}" tabindex="-1" data-t="${esc(c.text)}" data-c="${c.code}"></a>`).join("")}</p><span>${g.checks.length}</span></section>`).join("");
const about = (code) => { const c = checks.find((x) => x.code === code) ?? fail(`no check ${code}`); return `<b>${c.code}</b><p>${esc(c.text)}</p>`; };
const GROUP_NOTES = { "DRM and sample encryption": `<p class="cg-note">A key tag, a pssh box or a PlayReady header alone is easier to read on <a href="/drm">its own page</a>.</p>` };
for (const name in GROUP_NOTES) if (!groups.some((g) => g.name === name)) fail(`no section ${name} in docs/CHECKS.md`);
const checkRows = groups.map((g) => `
      <section class="cg" id="${slug(g.name)}" data-group="${slug(g.name)}"><h2>${esc(g.name)} <sup>${g.checks.length}</sup></h2>${GROUP_NOTES[g.name] ?? ""}
        <ul>${g.checks.map((c) => `
          <li class="ck ${level(c.severity)}" id="${c.code}" data-sev="${esc(c.severity.toLowerCase())}${fixable.has(c.code) ? " fix" : ""}">
            <a class="ck-code" href="/checks/${c.code}">${c.code}</a><span class="sev">${esc(c.severity[0] + c.severity.slice(1).toLowerCase().replace(" / ", " or "))}</span>
            <p>${whole(esc(c.text))}</p>${c.reference ? `<span class="f-ref">${esc(c.reference)}</span>` : ""}</li>`).join("")}
        </ul></section>`).join("");
// A check with two severities counts once, as the higher one, which is listed first.
const count = (sev) => checks.filter((c) => c.severity.startsWith(sev)).length;

const version = read(repo, "pom.xml").match(/<artifactId>hls-analyzer<\/artifactId>\s*<version>([^<]+)/)?.[1] ?? fail("no version in pom.xml");
const versions = new Set([SESSION, SECURITY, stream, JSON.parse(read(site, "samples", "quality", "report.json")), ...SINGLE, ...ROUNDS].map((s) => s.version));
if (versions.size !== 1) fail(`samples come from different versions: ${[...versions]}`);

// ---- the latest evaluation
const results = join(repo, "evaluation", "results");
const run = JSON.parse(read(results, readdirSync(results).filter((f) => /^\d{4}-.*\.json$/.test(f)).sort().at(-1)));

const strip = [["fail", run.status.FAIL], ["warn", run.status.WARN], ["ok", run.status.OK], ["gone", run.notFetched]]
  .map(([kind, n]) => `<i class="${kind}"></i>`.repeat(n)).join("");
if (run.status.FAIL + run.status.WARN + run.status.OK + run.notFetched !== run.streams) fail("the numbers of the evaluation don't add up");

const evalTop = Object.entries(run.codes).filter(([, c]) => c.severity !== "INFO").sort((a, b) => b[1].streams - a[1].streams).slice(0, 6)
  .map(([code, c]) => `<li><a href="/checks/${code}">${code}</a><span>${c.streams}</span></li>`).join("");

// ---- what a model made of known findings, from evaluation/review.mjs
const measured = reviewResults(), reviews = measured.filter((r) => r.modelAlone && !("saidFail" in r)).sort((a, b) => b.modelAlone.statusRight - a.modelAlone.statusRight || a.model.localeCompare(b.model));
for (const { model, shown: held, modelAlone: alone, answered, validSentToTheModel } of reviews)
  if (held.statusRight !== answered || held.severitiesRight !== held.issues || held.codesInvented || validSentToTheModel || held.issues !== alone.issues || answered !== reviews[0].answered || alone.errors !== reviews[0].modelAlone.errors) fail(`the results of ${model} aren't what /tested says`);
const alones = measured.filter((r) => "found" in r).sort((a, b) => b.found - a.found);
const cells = (name, values) => `<tr><th scope="row">${esc(name)}</th>${values.map(([label, v]) => `<td data-side="${label}">${v}</td>`).join("")}</tr>`;
const reviewRows = reviews.map((r) => cells(modelName(r.model), [["Right result", `${r.modelAlone.statusRight} of ${r.answered}`], ["Errors it names", `${r.modelAlone.errorsNamed} of ${r.modelAlone.errors}`], ["Checks it made up", r.modelAlone.codesInvented]])).join("\n          ");
const aloneRows = alones.map((r) => cells(modelName(r.model), [["Mistakes it found", `${r.found} of ${r.examples}`], ["Saw one where there is none", `${r.correctedWithErrors} of ${r.corrected}`]])).join("\n          ");
if (new Set(alones.map((r) => r.examples)).size !== 1) fail("the models were asked about different examples");

// ---- the demo: where each step of the recording starts, as tools/demo.mjs wrote it down
const demo = JSON.parse(read(site, "samples", "demo.json"));
const SCENES = [
  ["Check the stream", "Two errors, a warning and a hint, each with its file and line."],
  ["Ask about a finding", "One command explains any code and the rule behind it."],
  ["Fix the playlists", "Three mistakes, two changed lines."],
  ["Check it again", "The stream passes, so the build passes too."],
];
if (demo.starts.length !== SCENES.length) fail(`the demo has ${demo.starts.length} steps, the home page describes ${SCENES.length}`);
const scenes = SCENES.map(([title, text], i) => `
            <li><button type="button" data-at="${demo.starts[i]}" data-to="${demo.starts[i + 1] ?? demo.seconds}"><b>${title}</b><span>${text}</span><i></i></button></li>`).join("");

// ---- the checker: the analyzer's checks as a JavaScript module, which web/ builds from the same classes
const module = join(repo, "web", "target", "hls-checker.js");
const checker = await import(pathToFileURL(module)).catch(() => fail("web/target/hls-checker.js is missing. Build it with: mvn -q install -DskipTests && mvn -q -f web package"));
if (checker.version() !== version) fail(`web/target/hls-checker.js is version ${checker.version()}, not ${version}. Build it again`);

// ---- the playlists that evaluation/mutate.mjs broke, with one of them for each way
const damage = JSON.parse(read(results, "mutations.json")), sets = Object.values(damage.sets), sum = (list, key) => list.reduce((n, x) => n + x[key], 0);
const num = (n) => n.toLocaleString("en-US");
if (damage.version !== version) fail(`evaluation/results/mutations.json is from ${damage.version}. Run node evaluation/mutate.mjs`);
const weight = (n, all) => Math.max(1, Math.round(n / all * 200)); // a class instead of a style, which the CSP blocks
const bar = (r) => [["t-seen", r.noticed], ["t-valid", r.valid], ["t-lost", r.missed]].filter(([, n]) => n).map(([kind, n]) => `<i class="${kind} g${weight(n, r.tried)}"></i>`).join("");
const brokenSum = Object.fromEntries(["playlists", "tried", "noticed", "valid", "missed"].map((k) => [k, sum(sets, k)]));
if (brokenSum.noticed + brokenSum.valid + brokenSum.missed !== brokenSum.tried) fail("the numbers of the broken playlists don't add up");
// Which line shows a way best.
const SHOW = {
  "a line is missing": ["vod", /^#EXTINF/], "a line is there twice": ["vod", /^#EXT-X-TARGET/], "two lines are swapped": ["master", /^#EXT-X-STREAM-INF/], "a letter of a tag is wrong": ["vod", /^#EXT-X-TARGET/],
  "the value of a tag is missing": ["vod", /^#EXT-X-TARGET/], "an attribute is missing": ["master", /^#EXT-X-STREAM-INF/], "an attribute is there twice": ["master", /^#EXT-X-STREAM-INF/], "a letter of an attribute's name is wrong": ["vod", /^#EXT-X-START/],
  "the value of an attribute is missing": ["encrypted", /^#EXT-X-KEY/], "a text is empty": ["encrypted", /^#EXT-X-KEY/], "quotes are missing or too many": ["encrypted", /^#EXT-X-KEY/], "a number is negative": ["low-latency", /^#EXT-X-PART-INF/],
  "a number is zero": ["low-latency", /^#EXT-X-PART-INF/], "a number is a thousand times as large": ["low-latency", /^#EXT-X-SERVER/], "a number has a unit": ["low-latency", /^#EXT-X-PART-INF/], "a word is unknown": ["encrypted", /^#EXT-X-KEY/],
  "the value of a tag is a word": ["vod", /^#EXT-X-TARGET/], "the value of a tag is negative": ["live", /^#EXT-X-MEDIA-SEQ/], "the value of a tag is a thousand times as large": ["vod", /^#EXT-X-TARGET/], "the file is cut off": ["vod", /^#EXTINF/],
};
const brokenRows = Object.keys(WAYS).map((way) => {
  const all = sets.map((s) => s.ways[way]).filter(Boolean), r = Object.fromEntries(["tried", "noticed", "valid", "missed"].map((k) => [k, sum(all, k)]));
  const [name, pattern] = SHOW[way] ?? fail(`no example for playlists where ${way}`), lines = own.find(([n]) => n === `${name}.m3u8`)[1];
  const cut = way === "the file is cut off";
  for (const [i, damaged] of WAYS[way](lines)) {
    if (!pattern.test(lines[cut ? i - 1 : i])) continue;
    const f = checker.check([{ url: "https://example.com/stream/playlist.m3u8", text: `${damaged.join("\n")}\n` }], { now: Date.parse("2026-01-01T12:00:00Z") }).findings[0];
    if (!f) continue;
    const was = lines[i], is = way === "a line is missing" ? "" : way === "a line is there twice" ? `${was}\n${was}` : way === "two lines are swapped" ? `${lines[i + 1]}\n${was}` : cut ? "" : damaged[i];
    const shown = [["Before", way === "two lines are swapped" ? `${was}\n${lines[i + 1]}` : cut ? `${lines[i - 1]}\n${was}` : was], ["After", cut ? lines[i - 1] : is]];
    return `<details class="t-way"><summary><span>${esc(way[0].toUpperCase() + way.slice(1))}</span><span class="t-row" aria-hidden="true">${bar(r)}</span><span>${num(r.tried)}</span><span${r.missed ? ' class="some"' : ""}>${num(r.missed)}</span></summary>
      <div class="t-case"><ol>${shown.map(([k, text]) => `<li data-k="${k}"><code>${text ? esc(text) : "(nothing)"}</code></li>`).join("")}</ol><p><a href="/checks/${f.code}">${f.code}</a> ${esc(f.message)}</p></div></details>`;
  }
  return fail(`the analyzer doesn't notice the example where ${way}`);
}).join("\n      ");

// ---- a playlist that corrects itself, with the same code as on the page
const { replaced, visible } = await import(pathToFileURL(join(site, "src", "playlists.js")));
const broken = { url: "https://example.com/broken.m3u8", text: read(site, "samples", "fix", "broken.m3u8") };
const [mended] = checker.fix([broken]);
const left = (text) => { const { errors, warnings } = checker.check([{ ...broken, text }]).counts; return errors + warnings; };
if (!mended || left(mended.text)) fail("samples/fix/broken.m3u8 should have nothing but mistakes that can be corrected");
const mendedLines = mended.text.trimEnd().split("\n"), olds = replaced(mendedLines.length, mended.changes), fresh = new Set(mended.changes.map((c) => c.newLine));
const row = (n, text, name) => `<li${name ? ` class="${name}"` : ""} data-n="${n}"><code>${esc(text).replace(/^(&#35;|#)EXT[A-Z0-9-]*/, "<b>$&</b>")}</code></li>`;
const fixRows = mendedLines.map((l, i) => [...(olds.get(i + 1) ?? []).map((t) => row("", visible(t), "old")), row(i + 1, l, fresh.has(i + 1) ? "new" : "")].join("")).join("");
const fixSummary = `${left(broken.text)} mistakes, none left`;

// ---- the example of the DRM page has to show what its buttons say
const drmInit = new Int8Array(readFileSync(join(site, "samples", "drm", "init.mp4")));
for (const [f, codes] of [["keys.txt", ""], ["old-key.txt", "DRM_KEY_IDS_DIFFER"]]) {
  const found = checker.drm(read(site, "samples", "drm", f), drmInit).findings.map((x) => x.code).join();
  if (found !== codes) fail(`samples/drm/${f} should give ${codes || "no findings"}, not ${found}`);
}

// ---- two versions of one stream, with the same table as on /compare
const { rows: diffRows } = await import(pathToFileURL(join(site, "src", "diff.js")));
const pair = (name) => ["before", "after"].map((side) => {
  const get = (url) => ({ url, text: read(site, "samples", "compare", name, side, url.split("/").at(-1)) });
  const top = get(`https://example.com/${side}/master.m3u8`);
  return [top, ...checker.links(top).map((l) => get(l.url))];
});
const [encoder, cdn] = ["encoder", "cdn"].map((name) => checker.compare(...pair(name)));
if (!encoder.differences.some((d) => d.effect) || encoder.mistakes.length !== 1 || !cdn.differences.some((d) => /behind/.test(d.effect)) || encoder.notes.length + cdn.notes.length) fail("samples/compare doesn't show what it should");
const compareRows = diffRows(encoder.differences).map((r) => `
          <tr>${r.subject ? `<th scope="rowgroup"${r.span > 1 ? ` rowspan="${r.span}"` : ""}>${esc(r.subject)}</th>` : ""}<td>${esc(r.what)}${r.effect ? `<span class="note">${esc(r.effect)}</span>` : ""}</td><td data-side="Before">${esc(r.before)}</td><td data-side="After">${esc(r.after)}</td></tr>`).join("");
const [only] = encoder.mistakes;
// The pictures of all qualities, with what the analyzer says about each, from site/tools/content.mjs.
const content = JSON.parse(read(site, "samples", "content", "report.json"));
for (const f of content.findings) if (!known.has(f.code)) fail(`samples/content has unknown code ${f.code}`);
if (content.rows.filter((r) => r.findings.length === 1).length !== 3 || content.findings.length !== 3) fail("samples/content doesn't show what it should");
const sheet = content.rows.map((r) => {
  const f = r.findings[0];
  return `
        <div class="row${f ? ` ${f.severity.toLowerCase()}` : ""}"><div><h3>${esc(r.size)}</h3>${f
    ? `<p>${esc(f.message.split(/\. |, although/)[0].replace(/ \d+\.\d+ Mbps/g, "").replace(/\.$/, ""))}.</p><p class="codes"><a data-check="${f.code}" href="/checks/${f.code}">${f.code}</a></p>` : "<p>Nothing wrong here.</p>"}</div>
          <div class="shots">${[1, 2, 3, 4].map((n) => `<img src="/sheet/${r.name}-${n}.jpg" width="240" height="136" loading="lazy" decoding="async" alt="">`).join("")}</div></div>`;
}).join("");
// ---- what each quality of a ladder adds, from site/tools/quality.mjs
const ladder = JSON.parse(read(site, "samples", "quality", "report.json")), rungs = ladder.quality.variants;
const small = ladder.findings.filter((f) => f.code === "QUALITY_GAIN_SMALL").map((f) => f.source);
if (ladder.findings.length !== small.length || small.length !== 2 || small[1] !== "720p-high/index.m3u8") fail("samples/quality doesn't show what it should");
const mbps = (r) => (r.bitrateKbps / 1000).toFixed(1), points = (x) => (Math.round(x * 10) / 10).toFixed(1), shape = (r) => `${r.height}p`;
const quality = (() => {
  const W = 720, H = 300, left = 44, right = 22, top = 26, bottom = 44, low = 70, most = 8;
  const x = (r) => +(left + (r.bitrateKbps / 1000 / most) * (W - left - right)).toFixed(1), y = (v) => +(H - bottom - ((v - low) / (100 - low)) * (H - top - bottom)).toFixed(1);
  if (rungs.some((r) => r.score < low || r.bitrateKbps > most * 1000)) fail("the chart of samples/quality needs another scale");
  const lines = [70, 80, 90, 100].map((v) => `<line x1="${left}" x2="${W - right}" y1="${y(v)}" y2="${y(v)}"/><text x="${left - 12}" y="${y(v) + 4.5}" text-anchor="end">${v}</text>`).join("");
  const marks = [0, 2, 4, 6, 8].map((v) => `<text x="${x({ bitrateKbps: v * 1000 })}" y="${H - 16}" text-anchor="${v === most ? "end" : "middle"}">${v}${v === most ? " Mbps" : ""}</text>`).join("");
  const dots = rungs.map((r) => `<circle cx="${x(r)}" cy="${y(r.score)}" r="5.5"${small.includes(r.uri) ? ' class="less"' : ""}/><text class="q-name" x="${x(r)}" y="${y(r.score) + 26}" text-anchor="middle">${shape(r)}</text>`).join("");
  const rows = rungs.map((r, i) => `<tr${small.includes(r.uri) ? ' class="less"' : ""}><th scope="row">${r.width}x${r.height}</th><td>${mbps(r)}</td><td>${i ? `+${Math.round((r.bitrateKbps / rungs[i - 1].bitrateKbps - 1) * 100)}%` : ""}</td><td>${points(r.score)}</td><td>${i ? `+${points(r.score - rungs[i - 1].score)}` : ""}</td></tr>`).join("");
  return `<figure class="window q-fig">
  <p class="bar"><span>Picture quality (VMAF)</span><span>by bandwidth</span></p>
  <svg viewBox="0 0 ${W} ${H}" aria-hidden="true"><g class="q-grid">${lines}${marks}</g><polyline points="${rungs.map((r) => `${x(r)},${y(r.score)}`).join(" ")}"/>${dots}</svg>
  <table><thead><tr><th scope="col">Quality</th><th scope="col">Mbps</th><th scope="col">Extra</th><th scope="col">VMAF</th><th scope="col">Gain</th></tr></thead><tbody>${rows}</tbody></table>
  <figcaption>The two marked steps gain less than three points.</figcaption>
</figure>`;
})();
const spare = rungs.findIndex((r) => r.uri === small[1]), under = rungs[spare - 1];

// ---- one stream on three connections, played by the module like on /simulate
const { example: playExample } = await import(pathToFileURL(join(site, "src", "play-example.js")));
const playUrl = "https://example.com/master.m3u8", playTop = { url: playUrl, text: await (await playExample(playUrl)).text() };
const played = checker.simulate([playTop, ...await Promise.all(checker.links(playTop).map(async ({ url }) => ({ url, text: await (await playExample(url)).text() })))], {});
const RUNS = [["3g", "On 3G"], ["4g", "On 4G"], ["train", "In a train"]].map(([name, title]) => ({ title, p: played.play(name) }));
if (!RUNS[0].p.findings.some((f) => f.code === "PLAYBACK_STALLS") || RUNS[1].p.stalls.length || !RUNS[2].p.stalls.length) fail("src/play-example.js doesn't show what it should");
const runSeconds = Math.max(...RUNS.map(({ p }) => p.startup + p.stalled + p.seconds)), runShare = (s) => `${+(s / runSeconds * 100).toFixed(2)}%`;
const runRows = [...played.qualities].reverse().map((q) => q.name), times = (n) => (n === 1 ? "once" : n === 2 ? "twice" : `${n} times`);
const runs = RUNS.map(({ title, p }) => `
        <div class="row"><div><h3>${title}</h3><p>Starts in ${p.startup.toFixed(1)} s and ${p.stalls.length ? `<b>stops ${times(p.stalls.length)}, for ${p.stalled.toFixed(1)} s</b>` : "never stops"}.</p></div>
          <div class="graph" aria-hidden="true"><ul>${runRows.map((q) => `<li>${esc(q.split("x")[1])}p</li>`).join("")}</ul><svg>${p.stalls.map((s) => `<rect class="stall" x="${runShare(s.at)}" y="0" width="${runShare(s.seconds)}" height="80"/>`).join("")}${
  runRows.map((_, i) => `<rect class="line" x="0" y="${i * 20 + 19}" width="100%" height="1"/>`).join("")}${
  p.loads.map((l) => `<rect class="${l.abandoned ? "gone" : "load"}" x="${runShare(l.from)}" y="${runRows.indexOf(l.quality) * 20 + 5}" width="${runShare(Math.max(0.4, l.to - l.from - 0.35))}" height="9"/>`).join("")}</svg></div></div>`).join("");

// ---- loud ads and swapped subtitles: what the guides show, which is what the analyzer printed
const printed = (guide) => read(repo, "docs", guide).match(/```text\n(Findings\n[^]*?)\n```/)?.[1] ?? fail(`docs/${guide} doesn't show a report`);
const table = (text, title) => { const rows = text.split("\n"), at = rows.indexOf(title); return rows.slice(at + 1).map((r) => r.trim().split(/ {2,}/)); };
const foundIn = (text) => [...text.matchAll(/^ {2}(ERROR|WARNING|INFO) +(\w+) +(\S+)\n +(.+?)(?: \([^()]*\))?$/gm)].map(([, severity, code, at, message]) => ({ severity, code, at, message }));
const shownFinding = (f) => `
        <li class="${level(f.severity)}"><p class="f-top"><b><a data-check="${f.code}" href="/checks/${f.code}">${f.code}</a></b>${/:(\d+)$/.test(f.at) ? `<em>line ${f.at.match(/\d+$/)[0]}</em>` : ""}</p><p class="f-msg">${esc(f.message)}</p></li>`;

const loudText = printed("loudness.md"), [LOUD] = foundIn(loudText), [loudProgram, loudBreak, ...loudAds] = table(loudText, "Loudness").slice(0, 4);
if (LOUD?.code !== "AD_LOUDER" || loudProgram[0] !== "Program" || loudProgram[1] !== "1:00 measured" || !loudBreak[0].startsWith("Break at 0:30") || loudAds.map((a) => a[1]).join() !== "0:15,0:15") fail("docs/loudness.md shows another stream than /features draws");
const lufs = (text) => parseFloat(text) || fail(`${text} is no loudness`), programLoud = lufs(loudProgram[2]);
const high = (value) => (lufs(String(value)) + 38) * 8; // from -38 LUFS up, 8 pixels for 1 LU
const loudBlock = (x, width, from, to, kind) => `<rect class="${kind}" x="${x}%" y="${(160 - to).toFixed(1)}" width="${width}%" height="${(to - from).toFixed(1)}"/>`;
const minus = (text) => text.replace(/^-/, "\u2212");
const loudPlot = `<svg>${loudBlock(0, 33, 0, high(programLoud), "calm")}${loudAds.map((a, i) => loudBlock(33.4 + i * 16.7, 16.3, 0, high(programLoud), "calm") + loudBlock(33.4 + i * 16.7, 16.3, high(programLoud), high(a[2]), "over")).join("")}${loudBlock(66.8, 33.2, 0, high(programLoud), "calm")}</svg>`;
const loudSay = `The program has ${programLoud} LUFS. After 30 seconds, ${loudAds.map((a) => `an ad with ${lufs(a[2])} LUFS`).join(" and ")} follow.`;
const loudParts = `<li>Program<b>${minus(loudProgram[2])}</b></li>${loudAds.map((a) => `<li class="over">${a[0]}<b>${a[3]}</b></li>`).join("")}<li>Program</li>`;

const swapped = printed("subtitles.md"), swappedFound = foundIn(swapped), tracks = table(swapped, "Subtitles").slice(0, 3);
if (swappedFound.map((f) => f.code).join() !== "SUBTITLES_LANGUAGE_DIFFERS,SUBTITLES_LANGUAGE_DIFFERS" || tracks.some((t) => t.length !== 6)) fail("docs/subtitles.md shows another stream than /features");
const trackRows = tracks.map(([name, code, found]) => `
        <div><dt>${esc(name)}</dt><dd${swappedFound.some((f) => f.at.startsWith(`${code}/`)) ? ' class="wrong"' : ""}>${esc(found)}</dd></div>`).join("");

// ---- what to change in the packager
// What to change in a packager so that a check finds nothing: the rows of the tables in docs/packagers.md, by the name of the program above them.
const settings = new Map();
for (const part of read(repo, "docs", "packagers.md").split(/^## /m).slice(1)) for (const [, codes, text] of part.matchAll(/^\| ((?:`[A-Z\d]+(?:_[A-Z\d]+)+`(?:, )?)+) \| (.+) \|$/gm)) for (const [, code] of codes.matchAll(/`(\w+)`/g)) {
  if (!known.has(code)) fail(`docs/packagers.md says what to change for the unknown check ${code}`);
  settings.set(code, [...settings.get(code) ?? [], { program: part.split("\n")[0], text }]);
}
const withCode = (text) => text.split("`").map((t, i) => i % 2 ? inCode(esc(t)) : esc(t)).join("");
// A film from FFmpeg, as a terminal shows it in docs/packagers.md: with long texts in several lines.
const [, packedBy, packedText] = read(repo, "docs", "packagers.md").match(/```text\nMade with (.+?) \(.*\n\n(Findings\n[^]*?)\n\nWhat to change in FFmpeg\n/) ?? fail("docs/packagers.md doesn't show a report");
const packedFound = foundIn(packedText.split(/\n(?= {2}\S)/).map((f) => f.replace(/\n +/g, (_, i) => i === f.indexOf("\n") ? "\n           " : " ")).join("\n"));
if (packedFound.map((f) => f.code).join() !== "FMP4_SDTP_EMPTY,CODECS_MISSING") fail("docs/packagers.md shows another film than /features");
const packedRows = packedFound.map((f) => `
        <div><dt>${f.code}</dt><dd>${withCode(settings.get(f.code).find((x) => x.program === "FFmpeg").text)}</dd></div>`).join("");

// ---- where the film of docs/players.md plays, asked for each model year of a TV like on /players
const { SAYS, later, verdict, years } = await import(pathToFileURL(join(site, "src", "players-words.js")));
const filmOf = (url) => ({ url, text: read(site, "samples", "film", url.slice(url.lastIndexOf("/") + 1)) }), filmTop = filmOf("https://example.com/master.m3u8");
const filmDocs = [filmTop, ...checker.links(filmTop).map(({ url }) => filmOf(url))], askFilm = (names) => checker.players(filmDocs, names);
const knownPlayers = new Map(checker.knownPlayers().map((p) => [p.id, p])), filmAnswers = ["hls.js", "apple", "webos", "tizen"].map((id) => askFilm(id)[0]);
if (checker.check(filmDocs).findings.length) fail("samples/film should have no mistakes");
if (filmAnswers.map((r) => r.plays).join() !== "YES,YES,YES,NO" || filmAnswers[2].year !== 2020) fail("samples/film doesn't show what /features and the guide say about it");
const yearsOf = (r, p) => p.oldest ? `<div class="w-years" role="img" aria-label="${years(p, askFilm).map((y) => `${y.year}: ${SAYS[y.plays]}`).join(", ")}">${"<i></i>".repeat(later(p, knownPlayers))}${
  years(p, askFilm).map((y) => `<i class="${y.plays.toLowerCase()}"><b>${String(y.year).slice(0, 2)}</b>${String(y.year).slice(2)}</i>`).join("")}</div>` : "";
const where = filmAnswers.map((r) => `
        <li class="${r.plays.toLowerCase()}"><h3 class="w-name">${esc(r.name)}</h3><p class="w-says">${verdict(r, knownPlayers.get(r.id))}</p><div class="w-text">${yearsOf(r, knownPlayers.get(r.id))}<p>${
  r.points.map((p) => esc(p.text)).join(" ") || "It knows everything that the stream needs."}</p></div></li>`).join("");
const compareSame = `It also compares the findings: <a data-check="${only.code}" href="/checks/${only.code}">${only.code}</a> is new in this one.`;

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

// ---- a page for each check, with the example from docs/EXAMPLES.md and what the analyzer says about it
const examples = new Map([...read(repo, "docs", "EXAMPLES.md").matchAll(/^### `(\w+)`\n\n```diff\n([^]*?)\n```$/gm)].map(([, code, text]) =>
  [code, text.split("\n").map((l) => ({ mark: l[0] ?? " ", text: l.slice(1) }))]));
for (const code of examples.keys()) if (!known.has(code)) fail(`docs/EXAMPLES.md has an example for the unknown check ${code}`);
const SPECS = [
  [/^RFC 8216 §([\d.]+)/, (m) => `https://www.rfc-editor.org/rfc/rfc8216#section-${m[1].replace(/\.$/, "")}`],
  [/^RFC 8216bis/, () => "https://datatracker.ietf.org/doc/html/draft-pantos-hls-rfc8216bis"],
  [/^Apple /, () => "https://developer.apple.com/documentation/http-live-streaming/hls-authoring-specification-for-apple-devices"],
  [/^ISO\/IEC 13818-1 /, () => "https://www.itu.int/rec/T-REC-H.222.0"],
  [/^WebVTT /, () => "https://www.w3.org/TR/webvtt1/"],
  [/^Fetch standard/, () => "https://fetch.spec.whatwg.org/#http-cors-protocol"],
  [/^W3C Mixed Content/, () => "https://www.w3.org/TR/mixed-content/"],
  [/^ITU-R BS\.1770/, () => "https://www.itu.int/rec/R-REC-BS.1770/en"],
];
const specLink = (ref) => {
  const [pattern, url] = SPECS.find(([p]) => p.test(ref)) ?? [];
  return url ? `<a href="${url(ref.match(pattern))}">${esc(ref)}</a>` : esc(ref);
};
// What a check needs besides the playlist, by section.
const NEEDS = {
  "Across playlists": ["", "The analyzer compares the playlists of a stream, or how the server sends them."], Segments: ["", "The analyzer downloads segments and looks into them."],
  CMAF: ["--profile cmaf", "Checks fragmented MP4 against CMAF, even when it doesn't have the brand."],
  "Picture and sound": ["--content", "Decodes segments with ffmpeg, to look at the picture and listen to the sound."],
  "Quality ladder": ["--quality", "Compares the picture of each quality with the best one, with ffmpeg."],
  Players: ["--players hls.js,apple,tizen:2019", "Compares the stream with the documentation of the players that you name."],
  "Web pages": ["--origin https://www.example.com", "Asks the servers like a browser does for a page at this address."],
  "Loudness of the ads": ["--loudness", "Measures the program and the ads in it, with ffmpeg."], Subtitles: ["--subtitles", "Reads the subtitles of all languages, and recognizes the languages."],
  Playback: ["--simulate 3g,4g,train", "Plays the stream on these connections, without downloading it."], "Live streams": ["--watch 5m", "Follows the live stream for five minutes."],
  Recordings: ["session.har", "Reads a recording of the browser's network tab instead of an address."], "Apple devices": ["--profile apple", "Adds Apple's rules to those of the RFC."],
};
// What to read about the checks of a section, or about one of them. Articles that mention a check come before these by themselves.
const READ = {
  "Playlist rules": ["/articles/how-to-read-a-playlist"], "Across playlists": ["/articles/how-to-read-a-playlist"],
  Segments: ["/docs/segments#inside-the-segments"], CMAF: ["/articles/what-cmaf-asks-of-your-segments", "/docs/segments#check-against-cmaf"],
  "Picture and sound": ["/docs/segments#look-at-picture-and-sound"], "Quality ladder": ["/articles/is-the-top-quality-worth-it", "/docs/segments#compare-the-qualities"],
  "DRM and sample encryption": ["/docs/drm"], Playback: ["/docs/playback"], Players: ["/docs/players"], "Web pages": ["/docs/players#on-a-web-page"],
  "Loudness of the ads": ["/docs/loudness"], Subtitles: ["/docs/subtitles"], "Live streams": ["/articles/when-a-live-stream-stops", "/docs/live"],
  Recordings: ["/articles/what-one-viewer-got", "/docs/recordings"], "Apple devices": ["/docs/apple"], Security: ["/docs/security"],
  Interstitials: ["/docs/ads-and-steering#ads-as-interstitials"], "Content steering": ["/docs/ads-and-steering#content-steering"],
  MISSING_EXTM3U: ["/docs/troubleshooting#the-stream-cant-be-loaded"], PLAYLIST_CONTENT_TYPE: ["/docs/troubleshooting#the-stream-cant-be-loaded"],
};
for (const name of Object.keys(READ)) if (!known.has(name) && !groups.some((g) => g.name === name)) fail(`something to read about ${name}, which docs/CHECKS.md doesn't have`);
const reading = (code, group) => {
  const named = articles.filter((a) => a.parts.some((p) => p.text.split(/\W+/).includes(code))).map((a) => `/articles/${a.slug}`);
  const rows = [...new Set([...named, ...READ[code] ?? READ[group.name] ?? []])].map((to) => {
    const [path, id] = to.split("#"), article = articles.find((a) => `/articles/${a.slug}` === path), doc = article ?? docs.find((d) => d.href === path) ?? fail(`something to read about ${code} at ${path}, which the site doesn't have`);
    const title = article?.title ?? esc(id ? doc.headings.find((h) => h.id === id)?.text ?? fail(`${path} has no section ${id}`) : doc.name);
    return `
      <div><dt><a href="${to}">${title}</a></dt><dd>${article?.about ?? esc(doc.about)}</dd></div>`;
  });
  return rows.length ? `<section class="r-use">
    <h2>Read more</h2>
    <dl>${rows.join("")}
    </dl>
  </section>` : "";
};
// A line in its attributes, and those of them that the line it replaces doesn't have.
const pieces = (line) => line.match(/^(#EXT[A-Z0-9-]*:)?(.*)$/).slice(1).flatMap((part, i) => i ? part?.match(/(?:[^,"]|"[^"]*"?)+,?|,/g) ?? [] : part ?? []);
const changed = (line, other) => {
  const bare = (x) => x.replace(/,$/, ""), all = pieces(line), old = new Set(pieces(other ?? "").map(bare)), isNew = all.map((x) => !old.has(bare(x)));
  if (!/^#EXT[A-Z0-9-]*:.*=/.test(line)) return tagName(line);
  const mark = other && isNew.includes(false); // not when everything is new
  return all.map((x, i) => i ? `<span>${mark && isNew[i] ? `<mark>${esc(bare(x))}</mark>${x.endsWith(",") ? "," : ""}` : esc(x)}</span>` : `<b>${x.slice(0, -1)}</b>:`).join("");
};
const wrap = (code) => code.replaceAll("_", "_<wbr>");
const word = (s) => s[0] + s.slice(1).toLowerCase().replace(" / ", " or ");
const rulePage = (c, group) => {
  const example = examples.get(c.code), i = group.checks.indexOf(c), profile = group.name === "Apple devices" ? "apple" : "none";
  let shown = "";
  if (example) {
    const [wrong, right] = ["+", "-"].map((skip) => example.filter((l) => l.mark !== skip));
    const ask = (lines) => checker.check([{ url: "https://example.com/stream/playlist.m3u8", text: `${lines.map((l) => l.text).join("\n")}\n` }], { profile, now: Date.parse("2026-01-01T12:00:00Z") }).findings;
    const found = ask(wrong).find((f) => f.code === c.code) ?? fail(`docs/EXAMPLES.md: the check ${c.code} doesn't find anything`), rest = ask(right);
    if (rest.length) fail(`docs/EXAMPLES.md: the corrected playlist for ${c.code} still has ${rest[0].code}`);
    const gone = wrong.filter((l) => l.mark === "-"), fresh = right.filter((l) => l.mark === "+");
    const rows = (lines, mark, own, others, name) => `<ol class="pl">${lines.map((l, i) => {
      const n = own.indexOf(l), hit = l.mark === mark || (!own.length && mark === "-" && found.line === i + 1);
      return `<li data-n="${i + 1}"${hit ? ` class="${name}"` : ""}><code>${changed(visible(l.text), n >= 0 && own.length === others.length ? visible(others[n].text) : undefined)}</code></li>`;
    }).join("")}</ol>`;
    shown = `<div class="r-pair">
    <section><h2>Wrong</h2><div class="window">${rows(wrong, "-", gone, fresh, level(found.severity))}</div>
      <p class="r-says">${found.line ? `<b>Line ${found.line}.</b> ` : ""}${esc(found.message)}</p>
      <p class="r-says"><a class="btn" href="/check${profile === "apple" ? "?apple" : ""}#text=${encodeURIComponent(`${wrong.map((l) => l.text).join("\n")}\n`).replaceAll("'", "%27")}">Open the wrong one in the checker</a></p></section>
    <section><h2>Right</h2><div class="window">${rows(right, "+", fresh, gone, "new")}</div>
    </section>
  </div>`;
  }
  const needs = NEEDS[group.name] ?? (example ? null : ["", "The analyzer needs the stream for it, because a playlist alone doesn't show it."]);
  const side = (n, name) => n ? `<a href="/checks/${n.code}">${name}<b>${wrap(n.code)}</b></a>` : "<span></span>";
  return {
    code: c.code, title: wrap(c.code), text: esc(c.text), lede: whole(esc(c.text)), section: esc(group.name), group: slug(group.name), example: shown, robots: example || settings.has(c.code) ? "" : '\n<meta name="robots" content="noindex, follow">',
    facts: `<li class="sev ${level(c.severity)}">${word(c.severity)}</li>${c.reference ? `<li>${specLink(c.reference)}</li>` : ""}`,
    explains: example ? "Prints this explanation and the example." : "Prints this explanation.",
    fixes: fixable.has(c.code) ? `
      <div><dt><code>--fix corrected/</code></dt><dd>Writes a corrected playlist into this folder, when only one correction makes sense.</dd></div>` : "",
    needs: needs ? `
      <div><dt><code>${whole(`java -jar hls-analyzer.jar --no-ai ${needs[0] === "session.har" ? "session.har" : `${needs[0] ? `${needs[0]} ` : ""}https://example.com/master.m3u8`}`)}</code></dt><dd>${needs[1]}</dd></div>` : "",
    settings: settings.has(c.code) ? `<section class="r-use">
    <h2>What to change</h2>
    <dl>${settings.get(c.code).map(({ program, text }) => `
      <div><dt><a href="/docs/packagers#${anchor(program)}">${esc(program)}</a></dt><dd>${withCode(text)}</dd></div>`).join("")}
    </dl>
  </section>` : "",
    reading: reading(c.code, group), neighbours: side(group.checks[i - 1], "Previous") + side(group.checks[i + 1], "Next"),
  };
};

// ---- the documentation and the articles: Markdown in docs/, the same files that GitHub shows
const HOME = "https://hls-ai-analyzer.com", GITHUB = "https://github.com/serrss/hls-ai-analyzer";
const lower = (f) => f.replace(/\.md$/, "").toLowerCase();
/** Where the website shows a file of the repository, or null for those that only GitHub has. */
const pageOf = (file) => file === "docs/README.md" ? "/docs" : /^docs\/(CHECKS|EXAMPLES)\.md$/.test(file) ? "/checks" : file === "docs/articles/README.md" ? "/articles"
  : file === "docs/report.schema.json" ? "/report.schema.json" : /^docs\/[^/]+\.md$/.test(file) ? `/docs/${lower(basename(file))}` : /^docs\/articles\/[^/]+\.md$/.test(file) ? `/articles/${lower(basename(file))}` : null;
const linker = (from) => (to) => {
  if (to.startsWith("#")) return to;
  if (/^https?:\/\//.test(to)) return to === HOME || to.startsWith(`${HOME}/`) ? to.slice(HOME.length) || "/" : to;
  if (/^[^/]*:/.test(to)) fail(`${from} links to ${to}, which isn't a page`); // javascript:, data: and the like
  const [path, hash = ""] = to.split("#"), file = relative(repo, join(repo, dirname(from), path)).replaceAll("\\", "/");
  if (!existsSync(join(repo, file))) fail(`${from} links to ${to}, which doesn't exist`);
  if (file === "docs/CHECKS.md" && hash) {
    const name = read(repo, file).split("\n").find((l) => l.startsWith("## ") && anchor(l.slice(3)) === hash) ?? fail(`${from} links to a section that CHECKS.md doesn't have: ${hash}`);
    const id = slug(name.slice(3).replace(/\s*\(.*/, ""));
    return groups.some((g) => slug(g.name) === id) ? `/checks#${id}` : "/checks";
  }
  const page = pageOf(file);
  return page ? `${page}${hash && `#${hash}`}` : `${GITHUB}/${statSync(join(repo, file)).isDirectory() ? "tree" : "blob"}/main/${file}${hash && `#${hash}`}`;
};
const markdown = (file) => {
  const text = read(repo, file);
  try {
    const page = render(text, { link: linker(file), check: (w) => known.has(w) });
    return { ...page, html: page.html.replace(/(?<!<pre>)<code>([^<]+)<\/code>/g, (_, c) => inCode(c)), source: text };
  } catch (e) { return fail(`${file}: ${e.message}`); }
};

// The index in docs/README.md is the menu, too: its headings are the sections, its lists the pages.
const guide = [...read(repo, "docs", "README.md").matchAll(/^## (.+)\n\n((?:- .+\n)+)/gm)].map(([, name, list]) => ({ name, pages: [...list.matchAll(/^- \[(.+?)\]\((.+?\.md)\): (.+)$/gm)].map(([, title, file, about]) => ({ title, about, file: `docs/${file}`, href: pageOf(`docs/${file}`) })) }));
const docs = guide.flatMap((g) => g.pages.map((p) => ({ ...p, ...markdown(p.file), name: p.title, section: g.name })));
for (const f of readdirSync(join(repo, "docs"))) if (f.endsWith(".md") && !/^(README|CHECKS|EXAMPLES)\.md$/.test(f) && !docs.some((d) => d.file === `docs/${f}`)) fail(`docs/README.md doesn't list ${f}`);
const docsMenu = (here) => guide.map((g) => `<section><h2>${esc(g.name)}</h2><ul>${g.pages.map((p) => `<li><a href="${p.href}"${p.href === here ? ' aria-current="page"' : ""}>${esc(p.title)}</a></li>`).join("")}</ul></section>`).join("");
const docsIndex = guide.map((g) => `
      <section><h2>${esc(g.name)}</h2><ul>${g.pages.map((p) => `<li><a href="${p.href}"><b>${esc(p.title)}</b><span>${esc(p.about)}</span></a></li>`).join("")}</ul></section>`).join("");
const docPage = (d, i) => {
  const side = (n, word) => n ? `<a href="${n.href}">${word}<b>${esc(n.name)}</b></a>` : "<span></span>", parts = d.headings.filter((h) => h.level === 2);
  return { slug: d.href.slice(6), title: esc(d.title), about: esc(d.about), text: d.html, menu: docsMenu(d.href), file: d.file,
    contents: parts.length > 1 ? `<nav class="d-here" aria-label="On this page"><h2>On this page</h2><ul>${parts.map((h) => `<li><a href="#${h.id}">${esc(h.text)}</a></li>`).join("")}</ul></nav>` : "",
    neighbours: side(docs[i - 1], "Previous") + side(docs[i + 1], "Next") };
};

const articleFiles = readdirSync(join(repo, "docs", "articles")).filter((f) => f.endsWith(".md") && f !== "README.md");
const articleIndex = read(repo, "docs", "articles", "README.md");
const articles = articleFiles.map((f) => {
  const { title, html, source, parts } = markdown(`docs/articles/${f}`);
  const { date, about } = JSON.parse(source.match(/^<!-- ({.*}) -->\n/)?.[1] ?? fail(`docs/articles/${f} has no date`));
  if (!articleIndex.includes(`- [${title}](${f}): ${about}`)) fail(`docs/articles/README.md doesn't list ${f} with its title and what it is about`);
  const words = source.replace(/```[^]*?```|<!--[^]*?-->/g, " ").split(/\s+/).length;
  return { slug: f.replace(".md", ""), title: esc(title), about: esc(about), date, day: new Date(`${date}T12:00:00Z`).toLocaleDateString("en-US", { dateStyle: "long", timeZone: "UTC" }), minutes: Math.max(1, Math.round(words / 220)), text: html, parts };
}).sort((a, b) => b.date.localeCompare(a.date) || articleIndex.indexOf(`(${a.slug}.md)`) - articleIndex.indexOf(`(${b.slug}.md)`));
const articleList = articles.map((a) => `
    <li><a href="/articles/${a.slug}"><h2>${a.title}</h2><p>${a.about}</p><span><time datetime="${a.date}">${a.day}</time>, ${a.minutes} min read</span></a></li>`).join("");
const docsArticles = articles.slice(0, 4).map((a) => `<li><a href="/articles/${a.slug}"><b>${a.title}</b></a></li>`).join("");

// What the search of the documentation looks through: each section of each page, and the codes of the checks.
const searched = [...docs.flatMap((d) => d.parts.filter((p) => p.text || !p.id).map((p) => [p.id ? `${d.href}#${p.id}` : d.href, d.title, p.id ? p.title : "", p.text])),
  ...articles.flatMap((a) => a.parts.filter((p) => p.text).map((p) => [`/articles/${a.slug}${p.id ? `#${p.id}` : ""}`, "Article", p.id ? p.title : a.parts[0].title, p.text])),
  ...checks.map((c) => [`/checks/${c.code}`, "Check", c.code, c.text])];

const values = {
  quality, qualityA: mbps(rungs[spare]), qualityAMore: Math.round((rungs[spare].bitrateKbps / under.bitrateKbps - 1) * 100), qualityAGain: points(rungs[spare].score - under.score), qualityTopMore: Math.round((rungs.at(-1).bitrateKbps / rungs.at(-2).bitrateKbps - 1) * 100), qualityTopGain: points(rungs.at(-1).score - rungs.at(-2).score), articleList, docsIndex, docsArticles, docsCount: docs.length,
  aiPlaylists: reviews[0].answered, reviewRows, aloneRows, aloneExamples: alones[0].examples,
  examples: examples.size, evalTop, brokenRows, brokenBar: bar(brokenSum), brokenWays: Object.keys(WAYS).length,
  ...Object.fromEntries(Object.entries(brokenSum).map(([k, n]) => [`broken${k[0].toUpperCase()}${k.slice(1)}`, num(n)])),
  hlsjs: HLSJS,
  evalStreams: run.streams, evalFail: run.status.FAIL, evalWarn: run.status.WARN, evalClean: run.status.OK, evalGone: run.notFetched, strip,
  evalSeconds: run.medianSeconds, evalVersion: run.version,
  evalDate: new Date(`${run.date}T12:00:00Z`).toLocaleDateString("en-US", { dateStyle: "long", timeZone: "UTC" }),
  version, total, errors: count("ERROR"), warnings: count("WARNING"), infos: count("INFO"),
  security: groups.find((g) => g.name === "Security")?.checks.length ?? fail("no Security section"),
  apple: groups.find((g) => g.name === "Apple devices")?.checks.length ?? fail("no Apple devices section"),
  sampleVersion: [...versions][0], sampleTabs: tabs(SINGLE), samplePanels, securitySample, sessionRows, sessionFindings, offers, captionFinding, captionSummary: summary(HEARD.counts), sessionSeconds, sessionSummary: summary(SESSION.counts), lanes, streamTabs, streamPanels, streamSeconds: length, streamSummary: summary(stream.counts), scenes, demoVersion: demo.version,
  streamCount: WORDS[stream.findings.length], rounds, roundCount: ROUNDS.length, tally, tallySay: about("EXTINF_EXCEEDS_TARGET"), checkRows, fixable: fixable.size, fixRows, fixSummary, compareRows, compareSame, sheet, runs, where, loudPlot, loudSay, loudParts, loudFinding: shownFinding(LOUD), trackRows, trackFinding: shownFinding(swappedFound[0]), packedBy, packedRows, packedFound: packedFound.map(shownFinding).join(""),
  groupButtons: groups.map((g) => `<button type="button" data-g="${slug(g.name)}" aria-pressed="false">${esc(g.name)}</button>`).join(""),
};

// ---- write dist
const dist = join(site, "dist");
rmSync(dist, { recursive: true, force: true });
mkdirSync(dist, { recursive: true });
cpSync(join(site, "src"), dist, { recursive: true });
cpSync(module, join(dist, "hls-checker.js"));
cpSync(join(repo, "docs", "report.schema.json"), join(dist, "report.schema.json"));
for (const f of readdirSync(join(site, "samples", "stream")).filter((f) => f.endsWith(".m3u8"))) cpSync(join(site, "samples", "stream", f), join(dist, "example", f));
cpSync(join(site, "samples", "fix", "broken.m3u8"), join(dist, "example", "broken.m3u8"));
for (const f of readdirSync(join(site, "samples", "drm"))) cpSync(join(site, "samples", "drm", f), join(dist, "example", `drm-${f}`));
mkdirSync(join(dist, "sheet"));
for (const f of readdirSync(join(site, "samples", "content"))) if (f.endsWith(".jpg")) cpSync(join(site, "samples", "content", f), join(dist, "sheet", f));
cpSync(join(site, "samples", "content", "report.html"), join(dist, "example", "report.html"));
for (const s of ["compare", "film"]) cpSync(join(site, "samples", s), join(dist, "example", s), { recursive: true });
const parts = { head: read(site, "src", "_head.html"), top: read(site, "src", "_top.html"), foot: read(site, "src", "_foot.html"), tools: read(site, "src", "_tools.html").trimEnd() };
for (const f of readdirSync(dist)) {
  if (f.startsWith("_") && f.endsWith(".html")) { rmSync(join(dist, f)); continue; }
  if (f === "player.js") writeFileSync(join(dist, f), read(dist, f).replace(/{{(\w+)}}/g, (_, k) => values[k] ?? fail(`${f} uses unknown value ${k}`)));
  if (f === "sitemap.xml") writeFileSync(join(dist, f), read(dist, f).replace("</urlset>", `${checks.filter((c) => examples.has(c.code) || settings.has(c.code)).map((c) => `  <url><loc>https://hls-ai-analyzer.com/checks/${c.code}</loc></url>\n`).concat(docs.map((d) => `  <url><loc>https://hls-ai-analyzer.com${d.href}</loc></url>\n`), articles.map((a) => `  <url><loc>https://hls-ai-analyzer.com/articles/${a.slug}</loc><lastmod>${a.date}</lastmod></url>\n`)).join("")}</urlset>`));
  if (f === "tested.css") writeFileSync(join(dist, f), `${read(dist, f)}${[...new Set(brokenRows.concat(values.brokenBar).match(/(?<= g)\d+(?=")/g))].map((n) => `i.g${n}{flex-grow:${n}}`).join("")}\n`);
  if (f === "style.css") writeFileSync(join(dist, f), `${read(dist, f)}${drawn}\n`);
  if (!f.endsWith(".html")) continue;
  const here = `<a href="/${f.replace(".html", "")}"`;
  const html = read(dist, f)
    .replace(/{{(head|top|foot|tools)}}/g, (_, k) => k === "top" || k === "tools" ? parts[k].replace(here, `${here} aria-current="page"`) : parts[k])
    .replace(/{{(\w+)}}/g, (_, k) => values[k] ?? fail(`${f} uses unknown value ${k}`));
  for (const [, code] of html.matchAll(/data-check="([^"]+)"/g)) if (!known.has(code)) fail(`${f} names unknown check ${code}`);
  if (/<script(?![^>]*\bsrc=)|\son\w+=|style="/i.test(html)) fail(`${f} has inline script or style, which the CSP blocks`);
  writeFileSync(join(dist, f), html);
}
const fill = (page, all, name) => {
  const html = page.replace("{{text}}", () => all.text).replace(/{{(\w+)}}/g, (_, k) => all[k] ?? fail(`${name} uses unknown value ${k}`));
  for (const [, code] of html.matchAll(/data-check="([^"]+)"/g)) if (!known.has(code)) fail(`${name} names unknown check ${code}`);
  if (/<script(?![^>]*\bsrc=)|\son\w+=|style="/i.test(html)) fail(`${name} has inline script or style, which the CSP blocks`);
  return html;
};
const framed = (f, here) => read(site, "src", f).replace(/{{(head|top|foot)}}/g, (_, k) => k === "top" ? parts.top.replace(`<a href="${here}"`, `<a href="${here}" aria-current="page"`) : parts[k]);
const articlePage = framed("_article.html", "/articles"), docTemplate = framed("_doc.html", "/docs");
mkdirSync(join(dist, "articles"));
// for feed readers: what is new, with a link and not the whole text
writeFileSync(join(dist, "articles", "feed.xml"), `<?xml version="1.0" encoding="utf-8"?>
<feed xmlns="http://www.w3.org/2005/Atom">
  <title>Articles about HLS</title>
  <subtitle>How HTTP Live Streaming breaks, and how to find out why</subtitle>
  <id>${HOME}/articles</id>
  <link href="${HOME}/articles"/>
  <link rel="self" href="${HOME}/articles/feed.xml"/>
  <updated>${articles[0].date}T12:00:00Z</updated>
  <author><name>HLS AI Analyzer</name></author>
${articles.map((a) => `  <entry>
    <title>${a.title}</title>
    <id>${HOME}/articles/${a.slug}</id>
    <link href="${HOME}/articles/${a.slug}"/>
    <updated>${a.date}T12:00:00Z</updated>
    <summary>${a.about}</summary>
  </entry>`).join("\n")}
</feed>
`);
articles.forEach((a, i) => {
  const next = articles[(i + 1) % articles.length];
  writeFileSync(join(dist, "articles", `${a.slug}.html`), fill(articlePage, { ...values, ...a, nextSlug: next.slug, nextTitle: next.title }, `articles/${a.slug}`));
});
mkdirSync(join(dist, "docs"));
docs.forEach((d, i) => writeFileSync(join(dist, "docs", `${docPage(d, i).slug}.html`), fill(docTemplate, { ...values, ...docPage(d, i) }, d.file)));
writeFileSync(join(dist, "docs", "index.js"), `export default ${JSON.stringify(searched)};\n`);
mkdirSync(join(dist, "checks"));
const template = read(site, "src", "_rule.html").replace(/{{(head|top|foot)}}/g, (_, k) => parts[k]);
for (const g of groups) for (const c of g.checks) {
  const all = { ...values, ...rulePage(c, g) };
  const html = template.replace(/{{(\w+)}}/g, (_, k) => all[k] ?? fail(`_rule.html uses unknown value ${k}`));
  if (/<script(?![^>]*\bsrc=)|\son\w+=|style="/i.test(html)) fail(`the page of ${c.code} has inline script or style, which the CSP blocks`);
  writeFileSync(join(dist, "checks", `${c.code}.html`), html);
}

// ---- every link inside the site leads to a page that exists, and to a heading that it has
const built = new Map();
const pageAt = (path) => {
  if (!built.has(path)) {
    const file = [path === "/" ? "/index.html" : `${path}.html`, path].map((f) => join(dist, f)).find((f) => existsSync(f) && statSync(f).isFile());
    built.set(path, file ? { ids: new Set([...readFileSync(file, "utf8").matchAll(/\sid="([^"]+)"/g)].map((m) => m[1])) } : null);
  }
  return built.get(path);
};
for (const f of readdirSync(dist, { recursive: true })) {
  if (!f.endsWith(".html") || f.startsWith("example")) continue;
  const own = `/${f.replaceAll("\\", "/").replace(/\.html$/, "").replace(/^index$/, "")}`;
  for (const [, to] of readFileSync(join(dist, f), "utf8").matchAll(/<a\b[^>]*?\shref="([/#][^"]*)"/g)) {
    const [path, hash] = to.split("#"), page = pageAt((path || own).split("?")[0]);
    if (!page) fail(`${f} links to ${to}, which the site doesn't have`);
    if (hash && /^\/(docs|articles|checks|$)/.test(path || own) && !page.ids.has(hash)) fail(`${f} links to ${to}, and that page has no such heading`);
  }
}

// ---- a page that loads playlists from anywhere needs the permission for it, or it works nowhere but in a test without headers
const permissions = read(site, "src", "_headers");
for (const f of readdirSync(dist).filter((f) => f.endsWith(".html"))) {
  const page = `/${f.slice(0, -5)}`, scripts = [...readFileSync(join(dist, f), "utf8").matchAll(/<script src="\/([\w-]+\.js)"/g)].map(([, s]) => readFileSync(join(dist, s), "utf8"));
  if (scripts.some((s) => /import {[^}]*\bload\b[^}]*} from "\/playlists\.js"/.test(s)) && !permissions.includes(`\n${page}\n  ! Content-Security-Policy\n  Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self' https:;`)) fail(`${page} loads playlists, and _headers doesn't allow it`);
}
console.log(`site: built version ${version} with ${total} checks, ${SINGLE.length + 1} samples and ${ROUNDS.length} rounds, ${docs.length} guides and ${articles.length} articles`);
