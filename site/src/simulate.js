// The page that simulates playback. The player is the analyzer's own code, see /web in the repository. This file loads the
// playlists, asks for the sizes of the segments, and draws. Everything from a stream is written as text.
import { load, sizes } from "/playlists.js";
import { example } from "/play-example.js";
import { COLUMN, boxes, buffer, bufferAt, columns, corners, ends, height, line, loading, speed, speedAt, written } from "/timeline.js";

const $ = (id) => document.getElementById(id);
const el = (name, text, className) => {
  const e = document.createElement(name);
  if (text !== undefined) e.textContent = text;
  if (className) e.className = className;
  return e;
};
const plural = (n, one) => `${n} ${one}${n === 1 ? "" : "s"}`;
const clock = (s) => `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, "0")}`;
const rate = (kbps) => (kbps >= 1000 ? `${(kbps / 1000).toFixed(1)} Mbps` : `${Math.round(kbps)} kbps`);
const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
const module = import("/hls-checker.js");

const EXAMPLE = `${location.origin}/example/play/master.m3u8`, EXAMPLE_PATH = "/example/play/master.m3u8";
const NAMES = { "3g": "3G", "4g": "4G", wifi: "Wi-Fi", train: "In a train", elevator: "In an elevator" };
const ON = { "3g": "On 3G", "4g": "On 4G", wifi: "On Wi-Fi", train: "In a train", elevator: "In an elevator" };
const WHY = {
  insecure: "Browsers don't let this page load http addresses. Use https, or the command at the end of this page.",
  unreadable: "Your browser got no answer it may show to this page. Either the server can't be reached, or it doesn't allow other websites to read its playlists (CORS). The command at the end of this page doesn't have this limit.",
  slow: "The server didn't answer within 15 seconds.",
  big: "The file is larger than 10 MB, so it's probably not a playlist.",
};

let now = null; // what is on the page: { url, stream, length, known, net, play, own }
let checker = null;

const say = (what, busy) => { $("say").textContent = what; $("say").classList.toggle("busy", !!busy); $("go").disabled = !!busy; };
const address = (value) => {
  const v = value.trim();
  if (!v || /\s/.test(v)) return null;
  try { return (/^\/example\//.test(v) ? new URL(v, location.origin) : new URL(/^[a-z][a-z0-9+.-]*:/i.test(v) ? v : `https://${v}`)).href; } catch { return null; }
};

let turn = 0;
async function simulate(value, on, focus = true) {
  const mine = ++turn, url = address(value);
  $("result").hidden = true;
  now = null;
  if (!url) return say("Give it the address of a stream. It usually ends with .m3u8.");
  say("Loading the playlists…", true);
  try { checker = await module; } catch { return say("The player didn't load. Reload the page to try again."); }
  const got = await load(url, checker.links, undefined, url === EXAMPLE ? example : undefined);
  if (mine !== turn) return;
  if (!got.docs.length) return say(got.top.problem ? `The server answered with ${got.top.problem}.` : WHY[got.top.blocked]);
  if (!got.top.text.startsWith("#EXTM3U")) return say("This is not an HLS playlist: its first line is not #EXTM3U.");
  let stream = checker.simulate(got.docs, {});
  if (!stream.qualities.length) return say("There is nothing to play: none of its playlists with segments could be loaded. “Check a stream” says why.");
  if (stream.unknown.length) {
    say(`Asking for the size of ${plural(stream.unknown.length, "segment")}…`, true);
    const known = await sizes(stream.unknown);
    if (mine !== turn) return;
    stream = checker.simulate(got.docs, known);
  }
  say("");
  now = { url, stream, length: Math.max(60, Math.ceil((stream.seconds + 20) / 10) * 10), own: null };
  now.known = checker.connections().map((net) => ({ net, play: stream.play(net.name) }));
  let net = now.known[1].net;
  try { if (on) [net] = checker.connections(on); } catch { /* a damaged link */ }
  $("result").hidden = false;
  buttons(); names(); findings();
  choose(net);
  if (focus) { $("verdict").focus({ preventScroll: true }); $("result").scrollIntoView({ behavior: calm ? "auto" : "smooth", block: "start" }); }
}

/** @param net {name, latency, spans}, whose name is also what the analyzer calls it */
function choose(net, drawing) {
  const known = now.known.find((k) => k.net.name === net.name);
  if (!known) now.own = net;
  now.net = net;
  now.play = known ? known.play : now.stream.play(net.name);
  for (const b of $("nets").children) b.setAttribute("aria-pressed", String(known ? b.dataset.name === net.name : b.dataset.name === ""));
  if (now.own) {
    const own = $("nets").querySelector('[data-name=""]') ?? button("", "Your own");
    if (!known) { short(own.querySelector("small"), now.play); own.setAttribute("aria-pressed", "true"); }
  }
  tell(known, net);
  draw();
  if (!drawing) settle();
}

/** What doesn't have to follow every movement of a hand: the address and the command. */
function settle() {
  const own = !ON[now.net.name], shown = now.url === EXAMPLE ? EXAMPLE_PATH : now.url;
  history.replaceState(null, "", `${location.pathname}#url=${encodeURIComponent(shown)}&on=${encodeURIComponent(now.net.name)}`);
  const url = now.url === EXAMPLE ? "https://example.com/master.m3u8" : now.url;
  $("command").textContent = `java -jar hls-analyzer.jar --no-ai --simulate ${own ? `'${now.net.name}'` : now.net.name === "4g" ? "3g,4g,train" : now.net.name} ${/^[\w./:%~+,@-]+$/.test(url) ? url : `'${url.replaceAll("'", "%27")}'`}`;
}

const stops = (p) => (p.startup === undefined ? "never starts" : p.stalls.length ? `${plural(p.stalls.length, "stop")}, ${p.stalled.toFixed(1)} s` : "no stops");
function short(e, p) {
  e.replaceChildren(el("span", p.startup === undefined ? "" : `starts in ${p.startup.toFixed(1)} s`), document.createElement("br"), el("span", stops(p), p.stalls.length || p.startup === undefined ? "bad" : ""));
}

function button(name, label) {
  const b = el("button");
  b.type = "button"; b.dataset.name = name;
  b.append(el("b", label), el("small"));
  b.addEventListener("click", () => choose(name ? now.known.find((k) => k.net.name === name).net : now.own));
  $("nets").append(b);
  return b;
}

function buttons() {
  $("nets").replaceChildren();
  for (const { net, play } of now.known) short(button(net.name, NAMES[net.name] ?? net.name).querySelector("small"), play);
}

function names() {
  $("names").replaceChildren(...[...now.stream.qualities].reverse().map((q) => {
    const li = el("li"), name = el("span", q.name);
    name.title = `${q.name}, declared with ${rate(q.kbps)}, needs ${rate(q.averageKbps)} on average`;
    li.append(name, el("b"));
    return li;
  }));
}

function tell(known, net) {
  const { play: p, stream: s } = now, q = s.qualities;
  $("verdict").textContent = p.startup === undefined ? "It never starts" : !p.stalls.length ? "It plays without a stop"
    : p.stalls.length === 1 ? `It stops once, for ${p.stalled.toFixed(1)} seconds` : `It stops ${p.stalls.length === 2 ? "twice" : `${p.stalls.length} times`}, for ${p.stalled.toFixed(1)} seconds in total`;
  const where = known ? ON[net.name] ?? `On ${net.name}` : "On your own connection";
  $("scope").textContent = `${where}, with ${q.length === 1 ? `one quality of ${rate(q[0].kbps)}` : `${q.length} qualities from ${rate(q[0].kbps)} to ${rate(q.at(-1).kbps)}`}. The first ${clock(s.seconds)} of the stream.`;
  const speeds = net.spans.map((x) => x.kbps), low = Math.min(...speeds), high = Math.max(...speeds);
  $("which").replaceChildren(low === high ? rate(high) : `${low ? rate(low) : "0"} to ${rate(high)}`, el("span", `, ${Math.round(net.latency * 1000)} ms latency`, "wide"));
  $("f-start").textContent = p.startup === undefined ? "Never" : `${p.startup.toFixed(1)} s`;
  $("f-stalls").textContent = p.stalls.length ? `${p.stalls.length}, ${p.stalled.toFixed(1)} s` : "None";
  $("f-stalls").className = p.stalls.length ? "bad" : "";
  $("f-rate").textContent = rate(p.kbps);
  $("f-changes").textContent = p.switches;
  const all = p.watched.reduce((n, w) => n + w.seconds, 0);
  [...$("names").children].forEach((li, i) => {
    const part = all ? Math.round((p.watched.find((w) => w.quality === q.at(-1 - i).name)?.seconds ?? 0) / all * 100) : 0;
    li.lastChild.textContent = part ? `${part}%` : "";
  });
  const after = ends(p) - now.length;
  $("notes").replaceChildren(...[after > 1 && `Playback goes on for another ${clock(after)} after the end of the picture.`, ...s.notes].filter(Boolean).map((x) => el("li", x)));
}

function findings() {
  const all = new Map(now.known.flatMap((k) => k.play.findings).map((f) => [f.message, f]));
  $("found").replaceChildren(...[...all.values()].map((f) => {
    const li = el("li", undefined, f.severity.toLowerCase()), b = el("b"), a = el("a", f.code);
    a.href = `/checks#${f.code}`; b.append(a);
    li.append(b, el("span", f.severity === "INFO" ? "Hint" : "Warning"), el("p", f.message));
    return li;
  }), ...(all.size ? [] : [el("li", "Nothing. On 3G, 4G and Wi-Fi it starts quickly and doesn't stop.", "none")]));
}

// ---- the picture: three graphs above each other with the same time from left to right

const NS = "http://www.w3.org/2000/svg";
const part = (name, className) => { const e = document.createElementNS(NS, name); e.setAttribute("class", className); $("svg").append(e); return e; };
const shape = {}; // its elements, made once
for (const name of ["wait", "stall", "grid", "area", "edge", "load", "gone"]) shape[name] = part("path", name);
shape.full = part("path", "area"); shape.level = part("path", "edge");
shape.cross = part("line", "cross");
shape.texts = [["10 Mbps", 10000], ["1 Mbps", 1000], ["30 s", null]].map(([text, kbps]) => { const e = part("text", ""); e.textContent = text; return { e, kbps }; });

const size = {};
function measure() {
  const css = getComputedStyle($("svg")), px = (v) => parseFloat(css.getPropertyValue(v));
  Object.assign(size, { width: $("plot").clientWidth, speed: px("--speed"), row: px("--row"), buffer: px("--buffer"), space: px("--space") });
  size.rows = size.speed + size.space; size.low = size.rows + now.stream.qualities.length * size.row + size.space; size.height = size.low + size.buffer;
  $("svg").setAttribute("height", size.height);
  $("svg").setAttribute("viewBox", `0 0 ${size.width} ${size.height}`);
  const step = now.length / (size.width < 500 ? 60 : 30) > 1.5 ? (size.width < 500 ? 60 : 30) : 10;
  $("axis").replaceChildren(...Array.from({ length: Math.ceil((now.length - step * 0.3) / step) }, (_, i) => { const e = el("span", clock(i * step)); e.style.left = `${i * step / now.length * 100}%`; return e; }));
}

const x = (t) => Math.min(t, now.length) / now.length * size.width;
const yBuffer = (s) => size.height - Math.min(s, 40) / 40 * size.buffer;

function draw() {
  measure();
  const { play: p, net, stream } = now, row = new Map([...stream.qualities].reverse().map((q, i) => [q.name, size.rows + i * size.row]));
  const set = (name, d) => shape[name].setAttribute("d", d), seen = (l) => l.from < now.length;
  const bands = (list) => boxes(list.filter(([from]) => from < now.length).map(([from, to]) => [x(from), 0, x(to) - x(from), size.height]));
  set("wait", bands([[0, p.startup ?? now.length]]));
  set("stall", bands(p.stalls.map((s) => [s.at, s.at + s.seconds])));
  const levels = [size.speed, ...[...row.values()].map((y) => y + size.row), size.height, yBuffer(30), ...[1000, 10000].map((k) => size.speed * (1 - height(k)))];
  set("grid", levels.map((y) => `M0 ${Math.round(y) + 0.5}H${size.width}`).join(""));
  const top = corners(net.spans, now.length).map(([t, k]) => [x(t), size.speed * (1 - height(k))]);
  set("edge", line(top)); set("area", `${line([[0, size.speed], ...top, [size.width, size.speed]])}z`);
  const blocks = (gone) => boxes(p.loads.filter((l) => l.abandoned === gone && seen(l)).map((l) => [x(l.from) + (gone ? 1 : 0), row.get(l.quality) + 7, x(l.to) - x(l.from) - (gone ? 2 : 1), size.row - 13]));
  set("load", blocks(false)); set("gone", blocks(true));
  const level = buffer(p).filter(([t]) => t <= now.length).map(([t, s]) => [x(t), yBuffer(s)]);
  set("level", line(level)); set("full", `${line([[0, size.height], ...level, [level.at(-1)[0], size.height]])}z`);
  for (const { e, kbps } of shape.texts) { e.setAttribute("x", -8); e.setAttribute("y", (kbps ? size.speed * (1 - height(kbps)) : yBuffer(30)) + 4); }
  $("pad").setAttribute("aria-label", `Speed of the connection from ${clock(column * COLUMN)} to ${clock((column + 1) * COLUMN)}`);
  const k = speedAt(net.spans, (column + 0.5) * COLUMN);
  $("pad").setAttribute("aria-valuenow", k); $("pad").setAttribute("aria-valuetext", k ? rate(k) : "no connection");
}

// ---- reading it and drawing on it

let column = 0, last = null;

function point(t) {
  shape.cross.style.display = t === null ? "none" : "";
  $("tip").hidden = t === null;
  if (t === null) return;
  const at = x(t), { play: p, net } = now, k = speedAt(net.spans, t), l = loading(p, t), stall = p.stalls.some((s) => s.at <= t && t < s.at + s.seconds);
  for (const [a, v] of [["x1", at], ["x2", at], ["y1", 0], ["y2", size.height]]) shape.cross.setAttribute(a, v);
  const doing = t > ends(p) ? "over" : t < (p.startup ?? Infinity) ? "not started" : stall ? "stopped" : `${Math.round(bufferAt(p, t))} s in the buffer`;
  $("tip").textContent = `${clock(t)}  ${k ? rate(k) : "no connection"}, ${l && size.width > 500 ? `loading ${l.quality}, ` : ""}${doing}`;
  $("tip").style.transform = `translateX(${Math.min(Math.max(0, at - $("tip").offsetWidth / 2), Math.max(0, size.width - $("tip").offsetWidth))}px)`;
}

function paint(i, kbps) {
  const list = columns(now.net.spans, now.length);
  if (last && last.i !== i) { // a quick hand skips columns
    const step = Math.sign(i - last.i);
    for (let n = last.i + step; n !== i; n += step) list[n] = speed(height(last.kbps) + (height(kbps) - height(last.kbps)) * (n - last.i) / (i - last.i));
  }
  list[i] = kbps;
  choose(checker.connections(written(list, now.net.latency))[0], true);
}

const time = (e) => { const box = $("plot").getBoundingClientRect(); return Math.min(now.length - 0.01, Math.max(0, (e.clientX - box.left) / box.width * now.length)); };
$("pad").addEventListener("pointerdown", (e) => {
  if (e.button || last) return;
  $("pad").setPointerCapture(e.pointerId);
  $("verdict").setAttribute("aria-live", "off");
  stroke(e);
});
$("pad").addEventListener("pointermove", (e) => { if (last && $("pad").hasPointerCapture(e.pointerId)) stroke(e); });
for (const end of ["pointerup", "pointercancel"]) $("pad").addEventListener(end, () => { if (!last) return; last = null; settle(); $("verdict").setAttribute("aria-live", "polite"); });
function stroke(e) {
  const box = $("pad").getBoundingClientRect(), i = Math.floor(time(e) / COLUMN), kbps = speed(1 - (e.clientY - box.top) / box.height);
  if (last && last.i === i && last.kbps === kbps) return;
  paint(i, kbps);
  last = { i, kbps }; column = i;
}
$("pad").addEventListener("keydown", (e) => {
  const move = { ArrowLeft: -1, ArrowRight: 1 }[e.key], change = { ArrowUp: 1, ArrowDown: -1 }[e.key];
  if (!move && !change) return;
  e.preventDefault();
  const count = Math.ceil(now.length / COLUMN);
  if (move) { column = Math.min(count - 1, Math.max(0, column + move)); draw(); }
  else {
    const was = speedAt(now.net.spans, (column + 0.5) * COLUMN);
    paint(column, speed(was ? height(was) + change * 0.06 : change > 0 ? height(150) : 0));
    settle();
  }
  point((column + 0.5) * COLUMN);
});
$("pad").addEventListener("blur", () => point(null));
$("plot").addEventListener("pointermove", (e) => { if (now) point(time(e)); });
$("plot").addEventListener("pointerleave", () => { if (!last) point(null); });
new ResizeObserver(() => { if (now && $("plot").clientWidth !== size.width) draw(); }).observe($("plot"));
point(null);

$("form").addEventListener("submit", (e) => { e.preventDefault(); simulate($("url").value); });
for (const b of document.querySelectorAll("[data-url]")) b.addEventListener("click", () => { $("url").value = b.dataset.url; simulate(b.dataset.url, b.dataset.url === EXAMPLE_PATH ? "3g" : undefined); });
$("link").addEventListener("click", async () => {
  try { await navigator.clipboard.writeText(location.href); $("link").textContent = "Copied"; setTimeout(() => { $("link").textContent = "Copy link"; }, 1800); } catch { prompt("The link:", location.href); }
});

function start() {
  const hash = new URLSearchParams(location.hash.slice(1)), url = hash.get("url");
  if (url) { $("url").value = url; simulate(url, hash.get("on"), false); }
}
addEventListener("hashchange", start);
start();
