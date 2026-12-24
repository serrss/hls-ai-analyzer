// The documentation: its search, the menu on small screens, and which part of the page is being read.
const $ = (id) => document.getElementById(id);
const q = $("d-q"), found = $("d-found"), list = $("d-list"), said = $("d-said");

const open = document.querySelector(".d-open");
open?.addEventListener("click", () => { const on = $("d-menu").classList.toggle("open"); open.setAttribute("aria-expanded", on); });

let sections; // the index is only loaded for somebody who searches
const load = async () => sections ??= (await import("/docs/index.js")).default.map(([href, page, title, text]) => ({ href, page, title, text, low: `${page} ${title} ${text}`.toLowerCase(), name: `${title || page}`.toLowerCase() }));

/** Sections that have all the words. Those with the words in their name come first, then those that have them early. */
export function search(all, words) {
  return all.flatMap((s) => {
    if (!words.every((w) => s.low.includes(w))) return [];
    const named = words.filter((w) => s.name.includes(w)).length, start = words.some((w) => s.name.startsWith(w));
    return [{ s, score: named * 10 + start * 5 + (s.page === "Check" ? 0 : 4) - Math.min(3, s.low.indexOf(words[0]) / 400) }];
  }).sort((a, b) => b.score - a.score).map((r) => r.s);
}

/** The part of a text around the first word, with the words marked. */
function piece(text, words) {
  const at = Math.max(0, ...words.map((w) => text.toLowerCase().indexOf(w)).filter((i) => i >= 0).slice(0, 1));
  let from = at > 60 ? text.indexOf(" ", at - 50) + 1 : 0;
  const part = `${from ? "… " : ""}${text.slice(from, from + 150)}${text.length > from + 150 ? " …" : ""}`, span = document.createElement("span");
  for (const [i, t] of part.split(new RegExp(`(${words.map((w) => w.replace(/[^\p{L}\p{N}]/gu, "\\$&")).join("|")})`, "gi")).entries()) {
    if (i % 2) { const mark = document.createElement("mark"); mark.textContent = t; span.append(mark); } else span.append(t);
  }
  return span;
}

async function show() {
  const words = q.value.toLowerCase().split(/\s+/).filter(Boolean);
  found.hidden = !words.length;
  list.hidden = !!words.length;
  if (!words.length) { said.textContent = ""; return; }
  const hits = search(await load(), words);
  if (words.join() !== q.value.toLowerCase().split(/\s+/).filter(Boolean).join()) return; // somebody typed on
  found.replaceChildren(...hits.slice(0, 12).map((s) => {
    const li = document.createElement("li"), a = document.createElement("a"), b = document.createElement("b"), small = document.createElement("small");
    a.href = s.href; b.textContent = s.title || s.page; small.textContent = s.title ? s.page : "Guide";
    a.append(b, small, piece(s.text, words));
    li.append(a);
    return li;
  }));
  if (!hits.length) { const li = document.createElement("li"); li.className = "none"; li.textContent = "Nothing found. Try one word, such as captions or baseline."; found.append(li); }
  said.textContent = hits.length === 1 ? "1 result" : `${hits.length} results`;
}
q.addEventListener("input", show);
q.addEventListener("focus", () => load(), { once: true });
q.addEventListener("keydown", (e) => {
  if (e.key === "Enter") found.querySelector("a")?.click();
  if (e.key === "Escape") { q.value = ""; show(); }
});
addEventListener("keydown", (e) => { if (e.key === "/" && !/^(INPUT|TEXTAREA)$/.test(document.activeElement?.tagName)) { e.preventDefault(); if (open?.offsetParent && open.getAttribute("aria-expanded") === "false") open.click(); q.focus(); } });
if (q.value) show(); // the browser keeps it when somebody goes back

// Which part is being read: the last heading above the upper third of the window.
const links = [...document.querySelectorAll(".d-here a")], heads = links.map((a) => document.getElementById(a.hash.slice(1)));
if (links.length) {
  let now;
  const mark = () => {
    const end = innerHeight + scrollY >= document.documentElement.scrollHeight - 2;
    const i = end ? heads.length - 1 : heads.findLastIndex((h) => h.getBoundingClientRect().top < innerHeight / 3);
    if (i === now) return;
    now = i;
    links.forEach((a, n) => n === i ? a.setAttribute("aria-current", "true") : a.removeAttribute("aria-current"));
  };
  addEventListener("scroll", mark, { passive: true });
  addEventListener("resize", mark);
  mark();
}
