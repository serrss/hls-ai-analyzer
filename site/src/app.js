const $ = (s, el = document) => el.querySelector(s);
const $$ = (s, el = document) => [...el.querySelectorAll(s)];
const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;

// The menu on small screens.
{
  const menu = $(".menu"), nav = $("#nav");
  const open = (on) => { nav.classList.toggle("open", on); menu.setAttribute("aria-expanded", on); menu.textContent = on ? "Close" : "Menu"; };
  menu?.addEventListener("click", () => open(!nav.classList.contains("open")));
  nav?.addEventListener("click", (e) => { if (e.target.closest("a")) open(false); });
  addEventListener("keydown", (e) => { if (e.key === "Escape" && nav?.classList.contains("open")) { open(false); menu.focus(); } });
}

// Tabs, with the arrow keys.
for (const list of $$('[role="tablist"]')) {
  const tabs = $$('[role="tab"]', list);
  const pick = (tab, focus) => {
    for (const t of tabs) {
      const on = t === tab;
      t.setAttribute("aria-selected", on);
      t.tabIndex = on ? 0 : -1;
      const panel = document.getElementById(t.getAttribute("aria-controls"));
      panel.hidden = !on;
    }
    if (focus) tab.focus();
    list.dispatchEvent(new CustomEvent("pick", { detail: tab }));
  };
  tabs.forEach((t, i) => {
    t.addEventListener("click", () => pick(t));
    t.addEventListener("keydown", (e) => {
      const step = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }[e.key];
      if (step) { e.preventDefault(); pick(tabs[(i + step + tabs.length) % tabs.length], true); }
    });
  });
}

// The stream at the top: a finding marks its segments, and a marked segment opens its finding. When the page opens,
// the line runs along the stream and stops at the first mistake.
if ($("#stream")) {
  const lanes = $(".lanes"), line = $(".head", lanes), list = $(".find-list");
  const tabs = $$('[role="tab"]', list), blocks = $$("[data-f]", lanes);
  const about = (b) => b.dataset.f.split(" ").map(Number);
  let now = 0;
  const left = (i) => Math.max(0, Math.min(...blocks.filter((b) => about(b).includes(i)).map((b) => b.offsetLeft)) - 2);
  const place = () => { line.style.transform = `translateX(${left(now)}px)`; };
  const mark = (i) => {
    now = i;
    lanes.classList.remove("error", "warning", "info");
    lanes.classList.add(tabs[i].className);
    for (const b of blocks) b.classList.toggle("hit", about(b).includes(i));
  };
  list.addEventListener("pick", ({ detail: tab }) => {
    mark(tabs.indexOf(tab));
    place();
    list.scrollTo({ left: tab.offsetLeft - (list.clientWidth - tab.clientWidth) / 2, behavior: calm ? "auto" : "smooth" }); // a row on small screens
  });
  // A segment with several mistakes shows the next one with each click.
  for (const b of blocks) b.addEventListener("click", () => { const all = about(b); tabs[all[(all.indexOf(now) + 1) % all.length]].click(); });
  mark(0);
  if (!calm && line.animate && scrollY < innerHeight / 2) {
    for (const b of blocks) b.classList.remove("hit");
    line.animate([{ transform: "translateX(0)" }, { transform: `translateX(${left(0)}px)` }], { duration: 900, delay: 250, easing: "cubic-bezier(.45, 0, .2, 1)", fill: "backwards" })
      .finished.then(() => mark(now));
  }
  place();
  addEventListener("resize", place);
}

// A finding points at its line.
for (const b of $$("[data-line]")) b.addEventListener("click", () => {
  const line = document.getElementById(b.dataset.line), box = line.parentElement;
  box.scrollTo({ top: line.offsetTop - box.offsetTop - box.clientHeight / 2, behavior: calm ? "auto" : "smooth" });
  line.classList.remove("seen"); void line.offsetWidth; line.classList.add("seen");
});

// The wall of checks says what a block is.
$("#wall")?.addEventListener("pointerover", (e) => {
  const { c, t } = e.target.dataset;
  if (!c) return;
  const name = document.createElement("b");
  name.textContent = c;
  $("#wall-say").replaceChildren(name, t);
});

// Copy buttons.
for (const b of $$(".copy")) b.addEventListener("click", async () => {
  try { await navigator.clipboard.writeText($("code", b.parentElement).textContent); b.textContent = "Copied"; }
  catch { b.textContent = "Press ⌘C"; getSelection().selectAllChildren($("code", b.parentElement)); }
  setTimeout(() => { b.textContent = "Copy"; }, 1800);
});

// The demo plays while it is on the screen. Whoever asked for less motion starts it by hand.
{
  const demo = $(".demo video");
  if (demo && !calm && "IntersectionObserver" in window) {
    let stopped = false; // by hand
    new IntersectionObserver(([e]) => {
      if (!e.isIntersecting) { if (!demo.paused) { demo.dataset.auto = "1"; demo.pause(); } }
      else if (!stopped) demo.play().catch(() => { });
    }, { threshold: 0.4 }).observe(demo);
    demo.addEventListener("pause", () => { stopped = !demo.dataset.auto; delete demo.dataset.auto; });
    demo.addEventListener("play", () => { stopped = false; });
  }
}

// Find the bug.
if ($("#game")) {
  const rounds = $$(".round");
  const say = $("#g-say"), next = $("#g-next"), show = $("#g-show");
  let at = 0, found = 0, tries = 0;

  const finish = (text) => {
    const round = rounds[at];
    $(`[data-n="${round.dataset.answer}"]`, round).classList.add("yes");
    $$("button", round).forEach((b) => { b.disabled = true; });
    $(".reveal", round).hidden = false;
    say.textContent = text;
    $("#g-score").textContent = `${found} found`;
    next.textContent = at + 1 < rounds.length ? "Next playlist" : "See the result";
    next.hidden = false; show.hidden = true;
  };
  for (const round of rounds) for (const b of $$(".pl button", round)) b.addEventListener("click", () => {
    tries++;
    if (b.parentElement.dataset.n === round.dataset.answer) {
      found++;
      finish(tries === 1 ? "Found it at first sight." : `Found it, on try ${tries}.`);
    } else {
      b.parentElement.classList.add("no"); b.disabled = true;
      say.textContent = "That line is fine. Look again.";
    }
  });
  show.addEventListener("click", () => finish("Here it is. This is what the analyzer reports."));
  next.addEventListener("click", () => {
    rounds[at].hidden = true; at++; tries = 0;
    next.hidden = true;
    if (at < rounds.length) {
      rounds[at].hidden = false; show.hidden = false;
      $("#g-round").textContent = `Playlist ${at + 1} of ${rounds.length}`;
      say.textContent = "One line is wrong.";
      $("button", rounds[at]).focus({ preventScroll: true });
    } else {
      $("#g-total").textContent = found === rounds.length ? "You found every one." : `You found ${found} of ${rounds.length}.`;
      $(".g-end").hidden = false;
      $("#g-round").textContent = "Done";
      $("#g-done").hidden = false;
      say.textContent = "";
    }
  });
}

// The list of checks: search, severity and section.
if ($("#q")) {
  const q = $("#q"), rows = $$(".ck"), groups = $$(".cg");
  const text = new Map(rows.map((r) => [r, r.textContent.toLowerCase()]));
  let sev = "", group = "";
  const apply = () => {
    const words = q.value.toLowerCase().split(/\s+/).filter(Boolean);
    let n = 0;
    for (const g of groups) {
      let shown = 0;
      for (const r of $$(".ck", g)) {
        const ok = (!group || g.dataset.group === group) && (!sev || r.dataset.sev.includes(sev)) && words.every((w) => text.get(r).includes(w));
        r.hidden = !ok; if (ok) shown++;
      }
      g.hidden = !shown; n += shown;
    }
    $("#count").textContent = `${n} ${n === 1 ? "check" : "checks"}`;
    $("#empty").hidden = n > 0;
  };
  const choose = (box, set) => box.addEventListener("click", (e) => {
    const b = e.target.closest("button"); if (!b) return;
    $$("button", box).forEach((x) => x.setAttribute("aria-pressed", x === b));
    set(b); apply();
  });
  choose($("#sev"), (b) => { sev = b.dataset.s; });
  choose($("#groups"), (b) => { group = b.dataset.g; });
  q.addEventListener("input", apply);
  addEventListener("keydown", (e) => { if (e.key === "/" && document.activeElement !== q) { e.preventDefault(); q.focus(); } });
}
