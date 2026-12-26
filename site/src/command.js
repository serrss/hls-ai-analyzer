// The page that puts a command together. What goes into it is in compose.js.
import { DEFAULTS, TARGETS, compose, obstacle, settle } from "/compose.js";

const $ = (id) => document.getElementById(id);
const el = (name, text, className) => {
  const e = document.createElement(name);
  if (text !== undefined) e.textContent = text;
  if (className) e.className = className;
  return e;
};
const form = $("form"), field = form.elements;
const CHECKS = ["players", "origin", "apple", "content", "quality", "subtitles", "loudness", "slow", "live", "compare", "login", "fix"];
const TARGET_NAMES = { one: "Its address", list: "The file with their addresses", files: "The main playlist", har: "The file" };

const wanted = () => ({
  ...Object.fromEntries(["where", "what", "fail", "ai", "target", "other", "page"].map((n) => [n, field[n].value])),
  ...Object.fromEntries(CHECKS.map((n) => [n, field[n].checked])),
  live: field.live.checked ? field.minutes.value : "",
  players: field.players.checked ? field.which.value : "",
});

/** The choices are in the address of the page, so it can be linked. What somebody typed isn't. */
function remember(c) {
  const p = new URLSearchParams();
  for (const [k, v] of Object.entries(c)) if (k !== "target" && k !== "other" && k !== "page" && v !== DEFAULTS[k]) p.set(k, v === true ? "1" : v);
  history.replaceState(null, "", p.size ? `#${p}` : location.pathname);
}
function recall() {
  const p = new URLSearchParams(location.hash.slice(1));
  for (const n of ["where", "what", "fail"]) for (const r of field[n]) if (r.value === p.get(n)) r.checked = true;
  for (const n of CHECKS) field[n].checked = p.has(n);
  for (const [n, v] of [["ai", p.get("ai")], ["minutes", p.get("live")], ["which", p.get("players")]]) if ([...field[n].options].some((o) => o.value === v)) field[n].value = v;
}

function block({ name, text }, i) {
  const box = el("div", undefined, "window code"), bar = el("p", undefined, "bar"), copy = el("button", "Copy", "copy"), pre = el("pre");
  bar.append(el("span", name, "name"));
  copy.type = "button";
  copy.setAttribute("aria-label", `Copy: ${name}`);
  copy.addEventListener("click", async () => {
    try { await navigator.clipboard.writeText(text); copy.textContent = "Copied"; $("said").textContent = "Copied"; }
    catch { copy.textContent = "Press ⌘C"; getSelection().selectAllChildren(pre); }
    setTimeout(() => { copy.textContent = "Copy"; $("said").textContent = ""; }, 1800);
  });
  pre.append(el("code", text));
  pre.tabIndex = 0;
  pre.setAttribute("aria-label", name);
  box.append(bar, copy, pre);
  return box;
}

function show() {
  const c = settle(wanted());
  // What doesn't go together can't be chosen, and says why.
  for (const n of CHECKS) {
    const why = obstacle(n, c), label = field[n].closest("label"), small = label.querySelector("small");
    small.dataset.text ??= small.textContent;
    small.textContent = why || small.dataset.text;
    field[n].disabled = !!why;
    label.classList.toggle("off", !!why);
  }
  const off = (n, inputs, say) => {
    const why = obstacle(n, c);
    for (const i of inputs) i.disabled = !!why;
    $(say).textContent = why ? `${why}.` : "";
    $(say).hidden = !why;
  };
  off("list", [...field.what].filter((r) => r.value === "list"), "why-list");
  off("fail", [...field.fail], "why-fail");
  off("ai", [field.ai], "why-ai");
  const ollama = field.ai.querySelector('[value="ollama"]');
  ollama.disabled = !!obstacle("ollama", c);
  for (const n of ["what", "fail"]) for (const r of field[n]) r.checked = r.value === c[n];
  if (!field.ai.disabled) field.ai.value = c.ai;
  for (const more of form.querySelectorAll("[data-for]")) more.hidden = !c[more.dataset.for];
  $("target-name").textContent = TARGET_NAMES[c.what];
  field.target.placeholder = TARGETS[c.what];

  const { files, parts, needs } = compose(c);
  $("files").replaceChildren(...files.map(block));
  $("parts").replaceChildren(...parts.map(({ code, text }) => { const d = el("div"), t = el("dt"); t.append(el("code", code)); d.append(t, el("dd", text)); return d; }));
  $("needs").textContent = `You need ${needs.length > 1 ? `${needs.slice(0, -1).join(", ")} and ${needs.at(-1)}` : needs[0]}.`;
  $("needs").hidden = !needs.length;
  remember(c);
}

recall();
show();
form.addEventListener("input", show);
form.addEventListener("submit", (e) => e.preventDefault());
addEventListener("hashchange", () => { recall(); show(); });
