// The page that watches a live stream. What is wrong with it says the analyzer's own code, see /web in the repository. This file
// loads the playlists, draws what arrived, and stops after a while. Everything from a stream is written as text.
import { get, load } from "/playlists.js";
import { example } from "/live-example.js";

const $ = (id) => document.getElementById(id);
const el = (name, text, className) => {
  const e = document.createElement(name);
  if (text !== undefined) e.textContent = text;
  if (className) e.className = className;
  return e;
};
const plural = (n, one) => `${n} ${one}${n === 1 ? "" : "s"}`;
const clock = (s) => `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, "0")}`;
const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
const module = import("/hls-checker.js");

const LANES = 16, LIMIT = 600, EXAMPLE = `${location.origin}/example/live/master.m3u8`;
const WHY = {
  insecure: "Browsers don't let this page load http addresses. Use https, or the command at the end of this page.",
  unreadable: "Your browser got no answer it may show to this page. Either the server can't be reached, or it doesn't allow other websites to read its playlists (CORS). The command at the end of this page doesn't have this limit.",
  slow: "The server didn't answer within 15 seconds.",
  big: "The file is larger than 10 MB, so it's probably not a playlist.",
};
const SHORT = { insecure: "it has an http address", unreadable: "the server gave no answer that this page may read", slow: "the server didn't answer within 15 seconds", big: "it is larger than 10 MB" };

let now = null; // what is being watched: { url, lanes, found, start, loads, failed, timers, stopped }

const say = (what, busy) => { $("say").textContent = what; $("say").classList.toggle("busy", !!busy); $("go").disabled = !!busy; };
const address = (value) => {
  const v = value.trim();
  if (!v || /\s/.test(v)) return null;
  try { return (/^\/example\//.test(v) ? new URL(v, location.origin) : new URL(/^[a-z][a-z0-9+.-]*:/i.test(v) ? v : `https://${v}`)).href; } catch { return null; }
};

async function watch(value, focus = true) {
  stop();
  const url = address(value);
  $("result").hidden = true;
  if (!url) return say("Give it the address of a live playlist. It usually ends with .m3u8.");
  const mine = now = { url, lanes: [], found: 0, loads: 0, failed: 0, timers: new Set(), stopped: false };
  say("Loading the playlists…", true);
  let m;
  try { m = await module; } catch { return say("The checks didn't load. Reload the page to try again."); }
  const fetch = url === EXAMPLE ? example() : undefined;
  const got = await load(url, m.links, undefined, fetch);
  if (mine !== now) return;
  if (!got.docs.length) return say(got.top.problem ? `The server answered with ${got.top.problem}.` : WHY[got.top.blocked]);
  if (!got.top.text.startsWith("#EXTM3U")) return say("This is not an HLS playlist: its first line is not #EXTM3U.");

  const links = [...new Map(m.links(got.top).filter((l) => l.role !== "iframe").map((l) => [l.url, l])).values()];
  const all = links.length ? links.map((l) => ({ url: l.url, name: l.label || l.role, doc: got.docs.find((d) => d.url === l.url) })) : [{ url, name: "Stream", doc: got.top }];
  const follow = m.watch();
  mine.start = Date.now();
  const first = all.map((l) => ({ ...l, step: l.doc && follow.load({ ...l.doc, name: l.name }, mine.start) }));
  const live = first.filter((l) => l.step?.live);
  if (!live.length) {
    const ended = first.some((l) => l.step?.ok);
    return say(ended ? "This stream is not live: its playlists have an end (EXT-X-ENDLIST), so nothing will change. Use “Check a stream” for it."
      : "None of its media playlists could be loaded, so there is nothing to watch. “Check a stream” says why.");
  }
  say("");
  mine.lanes = live.slice(0, LANES).map((l) => ({ url: l.url, name: l.name, blocks: [], last: null, end: 0, target: l.step.targetDuration || 6, loadedAt: mine.start }));
  const target = Math.max(...mine.lanes.map((l) => l.target));
  mine.span = Math.min(240, Math.max(30, target * 15));
  draw(mine);
  const dated = live.slice(0, LANES).map((l) => endDate(l.step.segments));
  mine.lanes.forEach((lane, i) => {
    lane.end = dated[i] && dated[0] ? (dated[i] - dated[0]) / 1000 : 0;
    const seconds = live[i].step.segments.reduce((n, s) => n + (s.seconds ?? 0), 0);
    let at = lane.end - seconds;
    for (const s of live[i].step.segments) { put(mine, lane, s, at, false); at += s.seconds ?? 0; }
    lane.date = dated[i];
  });
  for (const l of live) tell(mine, l.name, l.step.findings);
  mine.loads = live.length;
  $("notes").replaceChildren(...[
    live.length > LANES && `Only the first ${LANES} of ${live.length} live playlists are watched.`,
    live.length < all.length && `${plural(all.length - live.length, "playlist")} of this stream ${all.length - live.length === 1 ? "is" : "are"} not watched, because ${all.length - live.length === 1 ? "it isn't live or it" : "they aren't live or"} couldn't be loaded.`,
  ].filter(Boolean).map((x) => el("li", x)));
  const open = url !== EXAMPLE;
  history.replaceState(null, "", `${location.pathname}#url=${encodeURIComponent(open ? url : "/example/live/master.m3u8")}`);
  if (open) $("command").textContent = `java -jar hls-analyzer.jar --no-ai --watch 8h --events live.jsonl ${/^[\w./:%~+,@-]+$/.test(url) ? url : `'${url.replaceAll("'", "%27")}'`}`;
  $("stop").textContent = "Stop";
  $("result").hidden = false;
  move(mine); tick(mine);
  if (focus) { $("verdict").focus({ preventScroll: true }); $("result").scrollIntoView({ behavior: calm ? "auto" : "smooth", block: "start" }); }

  mine.lanes.forEach((lane, i) => later(mine, () => reload(mine, lane, follow, fetch), live[i].step.wait));
  const every = setInterval(() => (mine.stopped ? clearInterval(every) : tick(mine)), 1000);
}

/** When the newest segment ends, in milliseconds, if the playlist has dates. */
function endDate(segments) {
  let later = 0;
  for (const s of [...segments].reverse()) {
    later += (s.seconds ?? 0) * 1000;
    if (s.date) return s.date + later;
    if (s.discontinuity) return null;
  }
  return null;
}

const later = (w, what, ms) => { const t = setTimeout(() => { w.timers.delete(t); what(); }, ms); w.timers.add(t); };

async function reload(w, lane, follow, fetch) {
  const doc = await get(lane.url, fetch);
  if (w.stopped) return;
  const at = Date.now();
  w.loads++;
  if (doc.text === undefined) { w.failed++; doc.problem ??= SHORT[doc.blocked]; }
  const step = follow.load({ ...doc, name: lane.name }, at);
  if (step.ok) {
    lane.loadedAt = at;
    lane.update = step.averageUpdate;
    for (const s of step.segments) {
      const again = lane.blocks.find((b) => b.sequence === s.sequence);
      if (again) continue; // the numbers started again, or an old playlist came back
      put(w, lane, s, lane.end, true);
      lane.end += s.seconds ?? 0;
      // A date may only be on the first segment of the playlist, and the others follow from it.
      lane.date = s.date ? s.date + (s.seconds ?? 0) * 1000 : lane.date && !s.discontinuity ? lane.date + (s.seconds ?? 0) * 1000 : null;
    }
    if (step.findings.some((f) => f.code === "SEGMENT_CHANGED")) {
      const n = Number(step.findings.find((f) => f.code === "SEGMENT_CHANGED").message.match(/media sequence (\d+)/)?.[1]);
      lane.blocks.find((b) => b.sequence === n)?.node.classList.add("changed");
    }
  }
  tell(w, lane.name, step.findings);
  move(w); tick(w);
  if (step.live) later(w, () => reload(w, lane, follow, fetch), step.wait);
  else { lane.over = true; if (w.lanes.every((l) => l.over)) stop("The stream ended"); }
}

// ---- the picture: seconds of media from left to right, the newest of all playlists at the right edge

function draw(w) {
  $("lanes").replaceChildren(...w.lanes.map((lane) => {
    const row = el("div", undefined, "lv-lane"), about = el("p"), track = el("div", undefined, "lv-track");
    lane.row = row; lane.small = el("small", "waiting for the next segment"); lane.move = el("div", undefined, "lv-move");
    lane.late = el("i", undefined, "late"); lane.late.hidden = true;
    const name = el("b", lane.name); name.title = lane.name;
    about.append(name, lane.small); lane.move.append(lane.late); track.append(lane.move); row.append(about, track);
    return row;
  }));
  const marks = 3;
  $("axis").replaceChildren(...Array.from({ length: marks + 1 }, (_, i) => {
    const e = el("span", i === marks ? "newest" : `−${Math.round(w.span * (1 - i / marks))} s`);
    e.style.left = `${i / marks * 100}%`;
    return e;
  }));
  $("span").textContent = `${w.span} seconds of media`;
  $("found").replaceChildren(el("li", "Nothing so far.", "none"));
  $("count").textContent = "";
}

const share = (w, s) => `${s / w.span * 100}%`;

function put(w, lane, s, at, fresh) {
  const node = el("i", undefined, [fresh && "new", s.discontinuity && "cut", s.gap && "gap"].filter(Boolean).join(" "));
  node.style.left = share(w, at); node.style.width = share(w, s.seconds ?? 0);
  node.title = `${s.uri.split(/[?#]/)[0].split("/").at(-1)}, ${(s.seconds ?? 0).toFixed(1)} s`;
  lane.move.append(node);
  lane.blocks.push({ sequence: s.sequence, end: at + (s.seconds ?? 0), node });
}

function move(w) {
  const edge = Math.max(...w.lanes.map((l) => l.end));
  for (const lane of w.lanes) {
    lane.move.style.transform = `translateX(${-(edge - w.span) / w.span * 100}%)`;
    while (lane.blocks.length && lane.blocks[0].end < edge - w.span - 30) lane.blocks.shift().node.remove();
    const missing = edge - lane.end, bad = missing > 2.5 * lane.target && !lane.over;
    lane.late.hidden = !bad;
    if (bad) { lane.late.style.left = share(w, lane.end); lane.late.style.width = share(w, missing); }
    lane.row.classList.toggle("bad", bad);
    lane.small.textContent = lane.over ? "ended" : bad ? `${Math.round(missing)} s behind` : lane.update ? `new every ${lane.update.toFixed(1)} s` : "waiting for the next segment";
  }
}

function tick(w) {
  if (w.stopped) return;
  const passed = (Date.now() - w.start) / 1000, dates = w.lanes.map((l) => l.date).filter(Boolean);
  const age = dates.length ? (Date.now() - Math.max(...dates)) / 1000 : null;
  $("verdict").textContent = w.found ? plural(w.found, "problem") : "No problems so far";
  $("scope").textContent = [`${clock(passed)} watched`, plural(w.lanes.length, "playlist"), `${plural(w.loads, "load")}${w.failed ? `, ${w.failed} failed` : ""}`,
    age !== null && age > -5 && age < 3600 && `newest media ${Math.max(0, Math.round(age))} s old`].filter(Boolean).join(", ");
  if (passed >= LIMIT) stop("Stopped after ten minutes");
}

function tell(w, name, findings) {
  for (const f of findings) {
    const level = f.severity.toLowerCase();
    if (level !== "info") w.found++;
    const li = el("li", undefined, level), b = el("b"), a = el("a", f.code);
    a.href = `/checks/${f.code}`; b.append(a);
    li.append(b, el("span", `at ${clock((Date.now() - w.start) / 1000)}`), el("p", f.message.replaceAll(f.source ?? "\0", name)), el("p", name, "where"));
    $("found").querySelector(".none")?.remove();
    $("found").prepend(li);
    $("count").textContent = "Newest first";
  }
}

function stop(why) {
  const w = now;
  if (!w || w.stopped || !w.start) { if (w) w.stopped = true; now = null; return; }
  w.stopped = true;
  for (const t of w.timers) clearTimeout(t);
  if (!why) { now = null; return; }
  $("verdict").textContent = `${why}, ${w.found ? `with ${plural(w.found, "problem")}` : "without problems"}`;
  $("stop").textContent = "Watch again";
}

$("form").addEventListener("submit", (e) => { e.preventDefault(); watch($("url").value); });
for (const b of document.querySelectorAll("[data-url]")) b.addEventListener("click", () => { $("url").value = b.dataset.url; watch(b.dataset.url); });
$("stop").addEventListener("click", () => (now && !now.stopped ? stop("Stopped") : watch($("url").value, false)));
$("link").addEventListener("click", async () => {
  try { await navigator.clipboard.writeText(location.href); $("link").textContent = "Copied"; setTimeout(() => { $("link").textContent = "Copy link"; }, 1800); } catch { prompt("The link:", location.href); }
});

function start() {
  const url = new URLSearchParams(location.hash.slice(1)).get("url");
  if (url) { $("url").value = url; watch(url, false); }
}
addEventListener("hashchange", start);
start();
