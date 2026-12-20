// The page that compares two streams. The comparison is the analyzer's own, see /web in the repository. Everything from a
// stream is written as text.
import { arrange, dropped, load, texts } from "/playlists.js";
import { rows } from "/diff.js";

const $ = (id) => document.getElementById(id);
const el = (name, text, className) => {
  const e = document.createElement(name);
  if (text !== undefined) e.textContent = text;
  if (className) e.className = className;
  return e;
};
const plural = (n, one) => `${n} ${one}${n === 1 ? "" : "s"}`;
const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
const module = import("/hls-checker.js");
const SIDES = ["before", "after"], NAMES = { before: "Before", after: "After" };
const text = Object.fromEntries(SIDES.map((s) => [s, $(`${s}-text`)]));

const files = { before: null, after: null }; // the playlists of files, the master playlist first
let result = null;
let run = 0;

const say = (what, busy) => { $("say").textContent = what; $("say").classList.toggle("busy", !!busy); $("go").disabled = !!busy; };
const address = (value) => {
  const v = value.trim();
  if (!v || /\s/.test(v) || v.startsWith("#")) return null;
  try { return (/^\/example\//.test(v) ? new URL(v, location.origin) : new URL(/^[a-z][a-z0-9+.-]*:/i.test(v) ? v : `https://${v}`)).href; } catch { return null; }
};

const WHY = {
  insecure: "Browsers don't let this page load http addresses. Use https, or paste the text of the playlist.",
  unreadable: "Your browser got no answer it may show to this page. Either the server can't be reached, or it doesn't allow other websites to read its playlists (CORS). Paste the text of the playlist, or run the command at the end of this page: it doesn't have this limit.",
  slow: "The server didn't answer within 15 seconds.",
  big: "The file is larger than 10 MB, so it's probably not a playlist.",
};

/** The playlists of one side, or an Error that says why there are none. */
async function playlists(side, links) {
  if (files[side]) return { docs: files[side] };
  const value = text[side].value, url = address(value);
  if (!value.trim()) throw new Error(`${NAMES[side]}: give it an address, or paste a playlist. It starts with #EXTM3U`);
  if (!url) return { docs: [{ url: `file:///${side}.m3u8`, text: value }] };
  const got = await load(url, links);
  if (!got.docs.length) throw new Error(`${NAMES[side]}: ${got.top.problem ? `the server answered with ${got.top.problem}.` : WHY[got.top.blocked]}`);
  return { docs: got.docs, url };
}

async function compare(focus = true) {
  const mine = ++run;
  say("Loading the playlists…", true);
  $("result").hidden = true;
  let m;
  try { m = await module; } catch { return say("The checks didn't load. Reload the page to try again."); }
  const got = await Promise.allSettled(SIDES.map((s) => playlists(s, m.links)));
  if (mine !== run) return;
  const wrong = got.filter((g) => g.status === "rejected");
  if (wrong.length) return say(wrong.map((g) => g.reason.message).join("\n"));
  const [a, b] = got.map((g) => g.value), plain = (docs) => docs.map(({ url, finalUrl, text, problem }) => ({ url, finalUrl, text, problem }));
  try { result = m.compare(plain(a.docs), plain(b.docs), {}); } catch (e) {
    console.error(e);
    return say("The comparison stopped, and that's a mistake in it. Please report it on GitHub, with the playlists if you may share them.");
  }
  say("");
  const link = a.url && b.url;
  $("link").hidden = !link;
  history.replaceState(null, "", link ? `${location.pathname}#before=${encodeURIComponent(a.url)}&after=${encodeURIComponent(b.url)}` : location.pathname);
  const word = (v, side) => { const s = v.url ?? (files[side] ? `${side}/${files[side][0].name}` : `${side}.m3u8`); return /^[\w./:?=&%~+,@-]+$/.test(s) && !/^-/.test(s) ? s : `'${s.replaceAll("'", `'\\''`)}'`; };
  const quoted = (w) => /[?&]/.test(w) && !w.startsWith("'") ? `'${w}'` : w;
  $("command").textContent = `java -jar hls-analyzer.jar --no-ai ${quoted(word(b, "after"))} --compare ${quoted(word(a, "before"))}`;
  show(focus);
}

function show(focus) {
  const r = result, n = r.differences.length, broken = r.notes.some((x) => x.includes("#EXTM3U"));
  $("verdict").textContent = broken ? "There is nothing to compare" : n ? plural(n, "difference") : r.mistakes.length ? "The same stream, with other mistakes" : "No differences";
  $("scope").textContent = broken ? "" : r.playlists ? `${plural(r.playlists, "media playlist")} compared, with ${r.playlists === 1 ? "its" : "their"} segments` : "Only the master playlists were compared";
  $("differences").hidden = !n;
  $("rows").replaceChildren(...rows(r.differences).map((row) => {
    const tr = el("tr", undefined, row.change);
    if (row.subject) { const th = el("th", row.subject); th.scope = "rowgroup"; th.rowSpan = row.span; tr.append(th); }
    const what = el("td", row.what), cell = (label, value) => { const td = el("td"); td.dataset.side = label; td.append(el("span", value)); return td; };
    if (row.effect) what.append(el("span", row.effect, "note"));
    tr.append(what, cell("Before", row.before), cell("After", row.after));
    return tr;
  }));
  $("mistakes").hidden = !r.mistakes.length;
  $("checks").replaceChildren(...r.mistakes.map((m) => {
    const li = el("li", undefined, m.severity.toLowerCase()), b = el("b"), a = el("a", m.code);
    a.href = `/checks#${m.code}`; b.append(a);
    li.append(b, el("span", m.before && m.after ? `${m.before} → ${m.after}` : m.after ? "Only after" : "Only before"), el("p", m.message));
    return li;
  }));
  $("notes").replaceChildren(...r.notes.map((x) => el("li", x)));
  $("result").hidden = false;
  if (focus) { $("verdict").focus({ preventScroll: true }); $("result").scrollIntoView({ behavior: calm ? "auto" : "smooth", block: "start" }); }
}

// ---- files

function named(side) {
  const box = $(side), these = files[side], area = box.querySelector(".m-files");
  area.hidden = !these; text[side].hidden = !!these;
  if (these) area.querySelector("p").textContent = these.length > 1 ? `${these[0].name} and ${plural(these.length - 1, "more playlist")}` : these[0].name;
}
async function take(side, found) {
  const list = await texts(found);
  if (!list.length) return say(`${NAMES[side]}: there is no .m3u8 file in it.`);
  const parts = list.map((f) => f.path.split("/"));
  while (parts.every((p) => p.length > 1 && p[0] === parts[0][0])) parts.forEach((p) => p.shift());
  list.forEach((f, i) => { f.path = parts[i].join("/"); });
  list.sort((a, b) => a.path.localeCompare(b.path));
  const streams = arrange(list, (await module).links);
  files[side] = streams[0]; text[side].value = "";
  named(side);
  say(streams.length > 1 ? `${NAMES[side]}: there is more than one stream in it. This is about ${streams[0][0].name}.` : "");
  if (SIDES.every((s) => files[s] || text[s].value.trim())) compare();
}
const open = (side) => $(side).querySelector("input");
for (const side of SIDES) {
  document.querySelector(`[data-open="${side}"]`).addEventListener("click", () => open(side).click());
  document.querySelector(`[data-remove="${side}"]`).addEventListener("click", () => { files[side] = null; named(side); text[side].focus(); });
  open(side).addEventListener("change", (e) => { const all = [...e.target.files].map((file) => ({ path: file.webkitRelativePath || file.name, file })); e.target.value = ""; if (all.length) take(side, all); });
  // In an address, Enter means go. In a playlist it's a new line.
  text[side].addEventListener("keydown", (e) => { if (e.key === "Enter" && !e.shiftKey && !e.isComposing && address(text[side].value)) { e.preventDefault(); $("form").requestSubmit(); } });
}
const hasFiles = (e) => e.dataTransfer?.types.includes("Files");
const over = (e) => SIDES.find((s) => $(s).contains(e.target)) ?? SIDES.find((s) => !files[s] && !text[s].value.trim()) ?? "after";
addEventListener("dragover", (e) => { if (!hasFiles(e)) return; e.preventDefault(); for (const s of SIDES) $(s).classList.toggle("target", s === over(e)); });
addEventListener("dragleave", (e) => { if (!e.relatedTarget) for (const s of SIDES) $(s).classList.remove("target"); });
addEventListener("drop", async (e) => {
  if (!hasFiles(e)) return;
  e.preventDefault();
  const side = over(e);
  for (const s of SIDES) $(s).classList.remove("target");
  take(side, await dropped(e.dataTransfer));
});

// ---- buttons

$("form").addEventListener("submit", (e) => { e.preventDefault(); compare(); });
$("swap").addEventListener("click", () => {
  [files.before, files.after] = [files.after, files.before];
  [text.before.value, text.after.value] = [text.after.value, text.before.value];
  SIDES.forEach(named); compare(false);
});
for (const b of document.querySelectorAll("[data-pair]")) b.addEventListener("click", () => {
  for (const s of SIDES) { files[s] = null; named(s); text[s].value = `${location.origin}/example/compare/${b.dataset.pair}/${s}/master.m3u8`; }
  compare();
});
$("link").addEventListener("click", async () => {
  try { await navigator.clipboard.writeText(location.href); $("link").textContent = "Copied"; setTimeout(() => { $("link").textContent = "Copy link"; }, 1800); } catch { prompt("The link:", location.href); }
});
$("json").addEventListener("click", () => {
  const a = el("a"); a.href = URL.createObjectURL(new Blob([JSON.stringify(result, null, 2)], { type: "application/json" })); a.download = "hls-comparison.json"; a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
});

function start() {
  const from = new URLSearchParams(location.hash.slice(1));
  if (!from.get("before") || !from.get("after")) return;
  for (const s of SIDES) { files[s] = null; named(s); text[s].value = from.get(s); }
  compare(false);
}
addEventListener("hashchange", start);
start();
