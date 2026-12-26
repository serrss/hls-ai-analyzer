// The page that says where a stream plays. The answers are the analyzer's own, see /web in the repository. This file loads the
// playlists and shows them. Everything from a stream is written as text.
import { arrange, dropped, load, texts } from "/playlists.js";
import { PLACES, SAYS, later, summary, verdict, years } from "/players-words.js";
import { pack, unpack } from "/share.js";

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
const WHY = {
  insecure: "Browsers don't let this page load http addresses. Use https, paste the text of the playlist, or run the command at the end of this page.",
  unreadable: "Your browser got no answer it may show to this page. Either the server can't be reached, or it doesn't allow other websites to read its playlists (CORS). Paste the text of the playlist, or run the command at the end of this page: it doesn't have this limit.",
  slow: "The server didn't answer within 15 seconds.",
  big: "The file is larger than 10 MB, so it's probably not a playlist.",
};

let run = 0;
let shared = null; // what comes after the # in a link to this result, or null when it is about files

const say = (what, busy) => { $("say").textContent = what; $("say").classList.toggle("busy", !!busy); $("go").disabled = !!busy; };
const broken = (e) => { console.error(e); say("The analyzer stopped, and that's a mistake in it. Please report it on GitHub, with the playlist if you may share it."); };

async function useUrl(input, focus = true) {
  let url;
  try {
    if (/\s/.test(input)) throw new TypeError("a space");
    url = /^\/example\//.test(input) ? new URL(input, location.origin) : new URL(/^[a-z][a-z0-9+.-]*:/i.test(input) ? input : `https://${input}`);
  } catch { return say("That isn't an address. It looks like https://example.com/master.m3u8"); }
  if (url.protocol !== "https:" && url.protocol !== "http:") return say(`This page can't open ${url.protocol} addresses.`);
  const mine = ++run, href = url.href;
  $("url").value = href;
  command(href);
  say("Loading the playlists…", true);
  try {
    const { links } = await module, got = await load(href, links);
    if (mine !== run) return;
    if (!got.docs.length) {
      $("result").hidden = true; $("paste").hidden = false;
      return say(got.top.problem ? `The server answered with ${got.top.problem}, so there is nothing to look up.` : WHY[got.top.blocked]);
    }
    shared = href;
    history.replaceState(null, "", `${location.pathname}#${href}`);
    await show(got.docs, got.blocked, focus);
  } catch (e) { if (mine === run) broken(e); }
}

async function useText(text, link) {
  ++run;
  if (!text.trim()) { say("Paste a playlist first. It starts with #EXTM3U"); return $("text").focus(); }
  if (/^\s*https?:\/\/\S+\s*$/.test(text)) { $("text").value = ""; return useUrl(text.trim()); }
  $("url").value = "";
  command("playlist.m3u8");
  try {
    shared = link ?? await pack(text);
    history.replaceState(null, "", link ? `${location.pathname}#${link}` : location.pathname);
    await show([{ url: "file:///playlist.m3u8", text }], []);
  } catch (e) { broken(e); }
}

async function useFiles(found) {
  ++run;
  try {
    const files = await texts(found);
    if (!files.length) return say("There is no .m3u8 file in it.");
    const [stream, ...others] = arrange(files, (await module).links);
    $("url").value = "";
    command(stream[0].name);
    shared = null;
    history.replaceState(null, "", location.pathname);
    await show(stream, [], true, others.length ? `This is about ${stream[0].name}. There ${others.length === 1 ? "is another stream" : `are ${others.length} other streams`} in these files.` : "");
  } catch (e) { broken(e); }
}

/** @param docs the playlists, the one that a player opens first. {@code unread} are those that this page couldn't read. */
async function show(docs, unread, focus = true, also = "") {
  const checker = await module, stream = docs.map(({ url, finalUrl, text, problem }) => ({ url, finalUrl, text, problem }));
  if (!stream[0].text?.startsWith("#EXTM3U")) { $("result").hidden = true; $("paste").hidden = false; return say("This is not an HLS playlist: its first line is not #EXTM3U."); }
  const ask = (names) => checker.players(stream, names), reports = ask(), known = new Map(checker.knownPlayers().map((p) => [p.id, p]));
  if (!reports) { $("result").hidden = true; $("paste").hidden = false; return say("There is nothing to play in it: it lists no quality and no segment. “Check a stream” says why."); }
  const { title, rest } = summary(reports, known);
  $("verdict").textContent = title;
  $("scope").textContent = rest;
  $("list").replaceChildren(...PLACES.map(([place, ids]) => {
    const part = el("section"), list = el("ul");
    part.append(el("h3", place, "w-place"), list);
    list.append(...ids.map((id) => row(reports.find((r) => r.id === id), known, ask)));
    return part;
  }));
  const missing = unread.length + docs.filter((d) => d.problem).length, linked = checker.links(stream[0]).length;
  const notes = [also, missing ? `${plural(missing, "playlist")} of the stream couldn't be loaded, so the answers are about the rest.` : "",
    docs.length === 1 && linked ? "This is only the master playlist. The containers and the encryption are in the playlists that it lists." : "",
    stream.some((d) => d.text?.includes('CODECS="')) ? "" : "The stream has no CODECS, and this page doesn't read segments. The command below does, so it can say more."].filter(Boolean);
  $("notes").replaceChildren(...notes.map((n) => el("li", n)));
  $("link").hidden = !shared;
  $("paste").hidden = true;
  $("result").hidden = false;
  say("");
  if (focus) { $("verdict").focus({ preventScroll: true }); $("result").scrollIntoView({ behavior: calm ? "auto" : "smooth", block: "start" }); }
}

/** One player. A TV also has its model years, and a click on one of them asks about TVs of this year. */
function row(report, all, ask) {
  const known = all.get(report.id), li = el("li"), name = el("h4", report.name, "w-name"), says = el("p", undefined, "w-says"), text = el("div", undefined, "w-text"), points = el("ul");
  if (known.oldest) name.append(el("small", `${known.oldest} to ${known.newest}`)); else if (report.version) name.append(el("small", report.version));
  const tell = (r, words) => {
    li.className = r.plays.toLowerCase();
    says.textContent = words;
    points.replaceChildren(...(r.points.length ? r.points.map((p) => el("li", p.text)) : [el("li", "It knows everything that the stream needs.")]));
  };
  tell(report, verdict(report, known));
  if (known.oldest) {
    const strip = el("div", undefined, "w-years");
    strip.role = "group";
    strip.ariaLabel = `Model years of ${report.name}`;
    strip.append(...Array.from({ length: later(known, all) }, () => el("i")));
    points.setAttribute("aria-live", "polite");
    for (const y of years(known, ask)) {
      const b = el("button", undefined, y.plays.toLowerCase());
      b.type = "button";
      b.ariaPressed = "false";
      b.ariaLabel = `${y.year}: ${SAYS[y.plays]}`;
      b.append(el("b", String(y.year).slice(0, 2)), String(y.year).slice(2));
      b.addEventListener("click", () => {
        const on = b.ariaPressed !== "true";
        for (const other of strip.querySelectorAll("button")) other.ariaPressed = String(on && other === b);
        if (on) tell(y, `${y.year}: ${SAYS[y.plays]}`); else tell(report, verdict(report, known));
      });
      strip.append(b);
    }
    text.append(strip);
  }
  const from = el("p", "Documentation", "w-from");
  report.sources.forEach((s, i) => {
    const a = el("a", String(i + 1)), { host, pathname } = new URL(s);
    a.href = s;
    a.ariaLabel = `Documentation of ${report.name}, page ${i + 1}`;
    a.title = `${host}${pathname}`;
    from.append(" ", a);
  });
  text.append(points, from);
  li.append(name, says, text);
  return li;
}

/** The command for a stream, with an address or a file that the shell doesn't read as something else. */
function command(what) {
  const q = /^[\w./:@%+=,-]+$/.test(what) ? what : `'${what.replaceAll("'", "'\\''")}'`;
  $("command").textContent = `java -jar hls-analyzer.jar --no-ai --players hls.js,apple,tizen:2019 ${what.startsWith(`${location.origin}/example/`) ? "--segments 0 " : ""}${q}`; // the example has no segments
}

$("form").addEventListener("submit", (e) => {
  e.preventDefault();
  const value = $("url").value.trim();
  if (value) useUrl(value); else if ($("text").value.trim() && !$("paste").hidden) useText($("text").value); else $("url").focus();
});
for (const b of document.querySelectorAll("[data-url]")) b.addEventListener("click", () => useUrl(b.dataset.url));
$("use-text").addEventListener("click", () => useText($("text").value));
$("text").addEventListener("paste", () => setTimeout(() => useText($("text").value)));
$("url").addEventListener("paste", (e) => { // a playlist in the wrong field
  const text = e.clipboardData?.getData("text/plain") ?? "";
  if (/^\s*#EXT/.test(text) || text.trim().includes("\n")) { e.preventDefault(); $("text").value = text; useText(text); }
});
$("open").addEventListener("click", () => $("files").click());
$("files").addEventListener("change", () => { useFiles([...$("files").files].map((file) => ({ path: file.webkitRelativePath || file.name, file }))); $("files").value = ""; });

const hasFiles = (e) => e.dataTransfer?.types.includes("Files");
addEventListener("dragover", (e) => { if (hasFiles(e)) { e.preventDefault(); document.body.classList.add("dropping"); } });
addEventListener("dragleave", (e) => { if (!e.relatedTarget) document.body.classList.remove("dropping"); });
addEventListener("drop", async (e) => {
  if (!hasFiles(e)) return;
  e.preventDefault();
  document.body.classList.remove("dropping");
  const direct = [...e.dataTransfer.files], found = await dropped(e.dataTransfer).catch(() => []);
  useFiles(found.length ? found : direct.map((file) => ({ path: file.name, file })));
});

$("link").addEventListener("click", async () => {
  const link = `${location.origin}/players#${shared}`, tell = (text) => { $("link").textContent = text; setTimeout(() => { $("link").textContent = "Copy link"; }, 1800); };
  if (link.length > 30_000) return tell("Too long for a link");
  try { await navigator.clipboard.writeText(link); tell("Copied"); } catch { prompt("The link:", link); }
});

// /players#https://… is about that stream, /players#text=… and /players#z=… about that playlist. What follows the # never leaves the browser.
async function start() {
  let url = location.hash.slice(1);
  if (/^(text|z)=/.test(url)) {
    const text = await unpack(url).catch(() => null);
    if (text === null) return say("This link doesn't contain a whole playlist. Maybe its end is missing.");
    $("text").value = text;
    return useText(text, url);
  }
  if (/^https?%3a/i.test(url)) try { url = decodeURIComponent(url); } catch { return; }
  if (/^(https?:\/\/|\/example\/)/.test(url)) useUrl(url, false);
}
addEventListener("hashchange", start);
start();
