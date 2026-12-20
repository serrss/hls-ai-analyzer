// The checker page. The checks are the analyzer's own, see /web in the repository. Everything from a stream is written as text.
import { arrange, dropped, excerpt, load, replaced, texts, visible, zip } from "/playlists.js";
import { pack, unpack } from "/share.js";

const $ = (id) => document.getElementById(id);
const el = (name, text, className) => {
  const e = document.createElement(name);
  if (text !== undefined) e.textContent = text;
  if (className) e.className = className;
  return e;
};
const plural = (n, one) => `${n} ${one}${n === 1 ? "" : "s"}`;
const list = (words) => words.length < 2 ? words.join("") : `${words.slice(0, -1).join(", ")} and ${words.at(-1)}`;
const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
const module = import("/hls-checker.js");

let streams = []; // lists of playlists that belong together, the master playlist first
let reports = []; // one for each of them
let blocked = [];
let from = null; // the address, when there is one
let shown = null; // the playlist on the left
let marks = new Map(); // playlist → line → severity
let better = new Map(); // playlist → its corrected text and the lines that change
let run = 0;

const say = (text, busy) => { $("say").textContent = text; $("say").classList.toggle("busy", !!busy); $("go").disabled = !!busy; };
const docs = () => streams.flat();
const pasted = () => from === null && docs().length === 1 ? docs()[0].text : undefined;
const at = (d) => d.finalUrl ?? d.url;

// What to call each playlist: its path from where the first one is, so that two index.m3u8 can be told apart.
function names() {
  const all = docs(), first = all[0];
  for (const d of all) {
    if (d.name) continue;
    if (!from) { d.name = "Your playlist"; continue; }
    const folder = at(first).split(/[?#]/)[0].replace(/[^/]*$/, ""), path = at(d).split(/[?#]/)[0];
    d.name = path.startsWith(folder) && path !== folder ? path.slice(folder.length) : path.replace(/^https?:\/\//, "");
  }
}

// ---- getting playlists

async function checkUrl(input) {
  let url;
  try {
    if (/\s/.test(input)) throw new TypeError("a space");
    url = /^\/example\//.test(input) ? new URL(input, location.origin) : new URL(/^[a-z][a-z0-9+.-]*:/i.test(input) ? input : `https://${input}`);
  } catch { return say("That isn't an address. It looks like https://example.com/master.m3u8"); }
  if (url.protocol === "http:" && url.origin !== location.origin) return refuse(url.href, "insecure");
  if (url.protocol !== "https:" && url.origin !== location.origin) return say(`This page can't open ${url.protocol} addresses.`);
  const mine = ++run;
  $("url").value = url.href;
  command(url.href);
  say("Loading the playlist…", true);
  try {
    const { links } = await module;
    const got = await load(url.href, links, (n) => { if (n && mine === run) say(`Loading ${plural(n, "more playlist")}…`, true); });
    if (mine !== run) return;
    if (!got.docs.length) return refuse(url.href, got.top.blocked, got.top.problem);
    history.replaceState(null, "", `${location.pathname}#${url.href}`);
    show([got.docs], url.href, got.blocked);
  } catch (e) { if (mine === run) broken(e); }
}

const WHY = {
  insecure: "Browsers don't let this page load http addresses. Use https, paste the text of the playlist, or run the command at the end of this page.",
  unreadable: "Your browser got no answer it may show to this page. Either the server can't be reached, or it doesn't allow other websites to read its playlists (CORS). Paste the text of the playlist, or run the command at the end of this page: it doesn't have this limit.",
  slow: "The server didn't answer within 15 seconds.",
  big: "The file is larger than 10 MB, so it's probably not a playlist.",
};
function refuse(url, why, problem) {
  command(url);
  $("result").hidden = true; $("paste").hidden = false;
  say(problem ? `The server answered with ${problem}, so there is nothing to check.` : WHY[why]);
}
function broken(e) {
  console.error(e);
  say("The checker stopped, and that's a mistake in the checker. Please report it on GitHub, with the playlist if you may share it.");
}

async function checkFiles(found) {
  ++run;
  try {
    const files = await texts(found);
    if (!files.length) return say("There is no .m3u8 file in it.");
    const { links } = await module;
    // Without the folder they all share.
    const parts = files.map((f) => f.path.split("/"));
    while (parts.every((p) => p.length > 1 && p[0] === parts[0][0])) parts.forEach((p) => p.shift());
    files.forEach((f, i) => { f.path = parts[i].join("/"); });
    files.sort((a, b) => a.path.localeCompare(b.path));
    forget();
    command(files.length === 1 ? files[0].path : "");
    show(arrange(files, links), null);
    if (files.length > 1) command(streams[0][0].name);
  } catch (e) { broken(e); }
}

async function checkText(text, link) {
  ++run;
  if (!text.trim()) { say("Paste a playlist first. It starts with #EXTM3U"); return $("text").focus(); }
  if (/^\s*https?:\/\/\S+\s*$/.test(text)) { $("text").value = ""; return checkUrl(text.trim()); }
  try {
    await module;
    forget();
    command("playlist.m3u8");
    if (link) history.replaceState(null, "", `${location.pathname}${location.search}#${link}`);
    show([[{ url: "file:///playlist.m3u8", text }]], null);
  } catch (e) { broken(e); }
}

function forget() { $("url").value = ""; history.replaceState(null, "", location.pathname); }

// ---- checking and showing

async function check() {
  const { check, fix } = await module, profile = $("apple").checked ? "apple" : "none";
  reports = streams.map((s) => check(s.map(({ url, finalUrl, text, problem }) => ({ url, finalUrl, text, problem })), { profile }));
  better = new Map(docs().flatMap((d) => d.text === undefined ? [] : fix([{ url: d.url, finalUrl: d.finalUrl, text: d.text }]).map((r) => [d, r])));
  marks = new Map();
  for (const f of findings()) {
    if (!f.line || !f.doc) continue;
    const lines = marks.get(f.doc) ?? marks.set(f.doc, new Map()).get(f.doc);
    if (!lines.has(f.line)) lines.set(f.line, f.severity.toLowerCase()); // the worst comes first
  }
}

function* findings() {
  for (const [i, r] of reports.entries()) for (const f of r.findings) yield { ...f, doc: streams[i].find((d) => at(d) === f.source) ?? streams[i].find((d) => d.url === f.source), stream: streams[i] };
}

async function show(all, url, notRead = []) {
  streams = all; from = url; blocked = notRead;
  edit(false);
  names();
  try { await check(); } catch (e) { return broken(e); }
  say("");
  const first = [...findings()].find((f) => f.doc)?.doc;
  shown = docs().find((d) => d === first) ?? docs()[0];
  $("paste").hidden = true;
  $("result").hidden = false;
  $("link").hidden = !from && !pasted();
  report();
  playlist();
  $("verdict").focus({ preventScroll: true });
  if ($("result").getBoundingClientRect().top > innerHeight * 0.6) $("result").scrollIntoView({ behavior: calm ? "auto" : "smooth" });
}

function report() {
  const sum = (k) => reports.reduce((n, r) => n + r.counts[k], 0), n = [sum("errors"), sum("warnings"), sum("info")];
  const words = [n[0] && plural(n[0], "error"), n[1] && plural(n[1], "warning"), n[2] && plural(n[2], "hint")].filter(Boolean);
  $("verdict").textContent = words.length ? list(words) : "No mistakes found";
  $("count").textContent = words.length ? String(n[0] + n[1] + n[2]) : "";
  const lines = [...better.values()].reduce((sum, r) => sum + r.changes.length, 0), fixed = docs().filter((d) => d.changes);
  $("fix").hidden = !lines;
  $("fix").textContent = `Fix ${plural(lines, "line")}`;
  $("fixed").hidden = !fixed.length;
  if (fixed.length) {
    $("fixed-say").textContent = `${plural(fixed.reduce((sum, d) => sum + d.changes.length, 0), "line")} corrected${docs().length > 1 ? ` in ${plural(fixed.length, "playlist")}` : ""}. ${n[0] + n[1] ? "The rest needs your decision, or a look at the media." : "No errors or warnings are left."}`;
    $("save").textContent = fixed.length > 1 ? "Save them as a zip file" : "Save the playlist";
  }
  const apple = $("apple").checked ? " and Apple's rules" : "";
  $("scope").textContent = `${docs().length === 1 ? "One playlist" : plural(docs().length, "playlist")} checked against RFC 8216${apple}${from ? `: ${from}` : ""}`;

  $("found").replaceChildren(...[...findings()].map((f) => {
    const li = el("li", undefined, f.severity.toLowerCase()), b = el("button"), top = el("span", undefined, "f-top");
    b.type = "button";
    top.append(el("b", f.code));
    if (f.line || docs().length > 1) top.append(el("em", [docs().length > 1 && f.doc ? short(f.doc.name) : "", f.line ? (docs().length > 1 && f.doc ? f.line : `line ${f.line}`) : ""].filter(Boolean).join(":")));
    b.append(top, el("span", f.message, "f-msg"));
    if (f.alsoIn) b.append(el("span", `Also in ${list(f.alsoIn.map((u) => short(f.stream.find((d) => at(d) === u)?.name ?? u)))}`, "f-ref"));
    b.addEventListener("click", () => { if (f.doc) point(f.doc, f.line); });
    const about = el("p", undefined, "about"), more = el("a", "About this check");
    more.href = `/checks/${f.code}`;
    if (f.reference) about.append(el("span", f.reference));
    about.append(more);
    li.append(b, about);
    return li;
  }));
  if (!words.length) $("found").append(el("li", "Nothing wrong in the text of these playlists.", "none"));

  const which = new Map(docs().map((d) => [d, 0]));
  for (const f of findings()) if (f.doc) which.set(f.doc, which.get(f.doc) + 1);
  $("which").replaceChildren(...docs().map((d, i) => { const o = el("option", `${d.name}${which.get(d) ? ` (${which.get(d)})` : ""}`); o.value = i; o.selected = d === shown; return o; }));

  const notes = reports.flatMap((r) => r.notes);
  if (blocked.length) notes.unshift(`Your browser couldn't read ${blocked.length === 1 ? "one playlist" : `${blocked.length} playlists`} for this page: ${list(blocked.slice(0, 3).map((b) => b.url))}${blocked.length > 3 ? " and others" : ""}. The server may not allow other websites to read them.`);
  if (streams.length > 1) notes.unshift(`These are ${streams.length} streams or single playlists, so each was checked on its own.`);
  $("notes").replaceChildren(...notes.map((n) => el("li", n)));
}
const short = (name) => name.length > 34 ? `…${name.slice(-32)}` : name;

function playlist() {
  if (shown.text === undefined) return $("lines").replaceChildren(line("", `Not loaded: ${shown.problem}`, "gap"));
  const lines = shown.text.split(/\r?\n/), marked = marks.get(shown) ?? new Map();
  if (lines.at(-1) === "") lines.pop();
  const was = shown.changes ? replaced(lines.length, shown.changes) : new Map(), fresh = new Set(shown.changes?.map((c) => c.newLine));
  const old = (n) => (was.get(n) ?? []).map((text) => line("", visible(text), "old"));
  $("lines").replaceChildren(...excerpt(lines.length, [...marked.keys(), ...fresh, ...was.keys()].filter(Boolean)).flatMap((n) => n
    ? [...old(n), line(n, lines[n - 1], marked.get(n) ?? (fresh.has(n) ? "new" : undefined))] : [line("", "…", "gap")]), ...old(lines.length + 1));
  $("lines").scrollTop = 0;
}
function line(n, text, className) {
  const li = el("li", undefined, className), code = el("code"), tag = text.match(/^#EXT[A-Z0-9-]*/)?.[0] ?? "";
  li.dataset.n = n;
  const rest = text.length > 2000 ? `${text.slice(tag.length, 2000)}…` : text.slice(tag.length);
  if (tag) code.append(el("b", tag));
  code.append(rest);
  li.append(code);
  return li;
}
function point(doc, n) {
  if (shown !== doc || editing()) { shown = doc; edit(false); $("which").value = docs().indexOf(doc); playlist(); }
  const box = $("lines"), it = n && box.querySelector(`[data-n="${n}"]`);
  if (!it) return;
  box.scrollTo({ top: it.offsetTop - box.offsetTop - box.clientHeight / 2, behavior: calm ? "auto" : "smooth" });
  it.classList.remove("seen"); void it.offsetWidth; it.classList.add("seen");
  if (matchMedia("(max-width: 900px)").matches) box.scrollIntoView({ block: "center", behavior: calm ? "auto" : "smooth" });
}

// ---- editing: the findings follow each change

const editing = () => !$("editor").hidden;
function edit(on) {
  $("edit").setAttribute("aria-pressed", on);
  $("edit").textContent = on ? "Done" : "Edit";
  $("editor").hidden = !on; $("lines").hidden = on;
}
$("edit").addEventListener("click", () => {
  if (editing()) { edit(false); playlist(); return; }
  $("editor").value = shown.text ?? "";
  const top = $("lines").scrollTop;
  edit(true);
  $("editor").scrollTop = top;
  $("editor").focus({ preventScroll: true });
});
let soon = 0;
$("editor").addEventListener("input", () => {
  clearTimeout(soon);
  soon = setTimeout(async () => {
    shown.text = $("editor").value;
    delete shown.problem; delete shown.changes; // what was corrected isn't what is there now
    try { await check(); report(); } catch (e) { broken(e); }
  }, 250);
});

// ---- correcting: only what has one sensible correction, see Fixer.java

$("fix").addEventListener("click", async () => {
  for (const [d, r] of better) { d.before = d.text; d.text = r.text; d.changes = r.changes; }
  await changed(docs().find((d) => d === shown && d.changes) ?? docs().find((d) => d.changes));
});
$("undo").addEventListener("click", async () => {
  for (const d of docs()) if (d.changes) { d.text = d.before; delete d.before; delete d.changes; }
  await changed(shown);
});
async function changed(doc) {
  shown = doc;
  edit(false);
  try { await check(); } catch (e) { return broken(e); }
  report();
  playlist();
  $("verdict").focus({ preventScroll: true });
  const first = $("lines").querySelector(".new, .old");
  if (first) $("lines").scrollTop = first.offsetTop - $("lines").offsetTop - $("lines").clientHeight / 3;
}
function download(blob, name) {
  const a = el("a");
  a.href = URL.createObjectURL(blob);
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}
$("save").addEventListener("click", () => {
  const fixed = docs().filter((d) => d.changes), taken = new Set();
  const files = fixed.map((d) => {
    const path = from || d.name !== "Your playlist" ? d.name.replace(/^(\.*\/)+/, "") : "playlist.m3u8";
    let name = path;
    for (let n = 2; taken.has(name); n++) name = path.replace(/(\.[^./]*)?$/, (end) => `-${n}${end}`);
    taken.add(name);
    return { path: name, text: d.text };
  });
  if (files.length === 1) download(new Blob([files[0].text], { type: "application/vnd.apple.mpegurl" }), files[0].path.split("/").at(-1));
  else download(zip(files), "corrected-playlists.zip");
});

// ---- controls

function command(what) {
  const q = /^[\w./:@%+=,-]+$/.test(what) ? what : `'${what.replaceAll("'", "'\\''")}'`;
  $("command").dataset.what = what;
  $("command").textContent = `java -jar hls-analyzer.jar --no-ai ${$("apple").checked ? "--profile apple " : ""}${what.startsWith(`${location.origin}/example/`) ? "--segments 0 " : ""}${q}`; // the example has no segments
}
$("form").addEventListener("submit", (e) => {
  e.preventDefault();
  const value = $("url").value.trim();
  if (value) checkUrl(value); else if ($("text").value.trim() && !$("paste").hidden) checkText($("text").value); else $("url").focus();
});
for (const b of document.querySelectorAll("[data-url]")) b.addEventListener("click", () => checkUrl(b.dataset.url));
$("apple").addEventListener("change", async () => {
  command($("command").dataset.what ?? "https://example.com/master.m3u8");
  if (!$("result").hidden) try { await check(); report(); if (!editing()) playlist(); } catch (e) { broken(e); }
});
$("check-text").addEventListener("click", () => checkText($("text").value));
$("text").addEventListener("paste", () => setTimeout(() => checkText($("text").value)));
$("url").addEventListener("paste", (e) => { // a playlist in the wrong field
  const text = e.clipboardData?.getData("text/plain") ?? "";
  if (/^\s*#EXT/.test(text) || text.trim().includes("\n")) { e.preventDefault(); $("text").value = text; checkText(text); }
});
$("open").addEventListener("click", () => $("files").click());
$("files").addEventListener("change", () => { checkFiles([...$("files").files].map((file) => ({ path: file.webkitRelativePath || file.name, file }))); $("files").value = ""; });
$("which").addEventListener("change", () => { shown = docs()[$("which").value]; if (editing()) $("editor").value = shown.text ?? ""; playlist(); });

const hasFiles = (e) => e.dataTransfer?.types.includes("Files");
addEventListener("dragover", (e) => { if (hasFiles(e)) { e.preventDefault(); document.body.classList.add("dropping"); } });
addEventListener("dragleave", (e) => { if (!e.relatedTarget) document.body.classList.remove("dropping"); });
addEventListener("drop", async (e) => {
  if (!hasFiles(e)) return;
  e.preventDefault();
  document.body.classList.remove("dropping");
  const direct = [...e.dataTransfer.files], found = await dropped(e.dataTransfer).catch(() => []);
  checkFiles(found.length ? found : direct.map((file) => ({ path: file.name, file })));
});

const done = (button, text) => { const was = button.textContent; button.textContent = text; setTimeout(() => { button.textContent = was; }, 1800); };
$("link").addEventListener("click", async () => {
  const link = `${location.origin}/check${$("apple").checked ? "?apple" : ""}#${from ?? await pack(pasted())}`;
  if (link.length > 30_000) return done($("link"), "Too long for a link");
  try { await navigator.clipboard.writeText(link); done($("link"), "Copied"); } catch { prompt("The link:", link); }
});
$("json").addEventListener("click", () => {
  download(new Blob([JSON.stringify(reports.length === 1 ? reports[0] : reports, null, 2)], { type: "application/json" }), "hls-report.json");
});

// /check#https://… checks that stream at once, /check#text=… and /check#z=… that playlist. What follows the # never leaves the browser.
async function start() {
  let url = location.hash.slice(1);
  if (/^(text|z)=/.test(url)) {
    const text = await unpack(url).catch(() => null);
    if (text === null) return say("This link doesn't contain a whole playlist. Maybe its end is missing.");
    $("text").value = text;
    return checkText(text, url);
  }
  if (/^https?%3a/i.test(url)) try { url = decodeURIComponent(url); } catch { return; } // from the home page
  if (/^(https?:\/\/|\/example\/)/.test(url)) checkUrl(url);
}
$("apple").checked = new URLSearchParams(location.search).has("apple");
addEventListener("hashchange", start);
start();
