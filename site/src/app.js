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

// The example: a mistake marks its segments, and a marked segment opens its mistake. When the picture comes into view, the
// line runs through the stream once, and each number appears where the line finds it.
if ($("#example")) {
  const lanes = $(".lanes"), line = $(".head", lanes), note = $("b", line), list = $(".find-list");
  const tabs = $$('[role="tab"]', list), blocks = $$("[data-f]", lanes), pins = $$("#example .pin");
  const about = (b) => b.dataset.f.split(" ").map(Number);
  let now = 0;
  const place = () => {
    const its = blocks.filter((b) => about(b).includes(now)), last = its.at(-1);
    const track = $(".segs", lanes), x = Math.min(...its.map((b) => b.offsetLeft)) - 2;
    line.style.transform = `translateX(${x}px)`;
    line.style.height = `${last.offsetTop + last.offsetHeight}px`;
    note.style.left = `${Math.min(0, track.offsetLeft + track.offsetWidth - x - note.offsetWidth)}px`;
  };
  const mark = (i) => {
    now = i;
    lanes.classList.remove("error", "warning", "info", "runs");
    lanes.classList.add(tabs[i].className);
    for (const b of blocks) b.classList.toggle("hit", about(b).includes(i));
    for (const p of pins) p.classList.toggle("on", p.textContent - 1 === i);
    note.textContent = tabs[i].dataset.note;
    place();
  };
  list.addEventListener("pick", ({ detail: tab }) => mark(tabs.indexOf(tab)));
  // A number opens its mistake. Next to it, a segment with several mistakes shows the next one with each click.
  for (const b of blocks) b.addEventListener("click", (e) => {
    const all = about(b), n = e.target.closest(".pin");
    tabs[n ? n.textContent - 1 : all[(all.indexOf(now) + 1) % all.length]].click();
  });
  mark(0);
  addEventListener("resize", place);
  if (!calm && line.animate && "IntersectionObserver" in window) {
    new IntersectionObserver(([e], seen) => {
      if (!e.isIntersecting) return;
      seen.disconnect();
      const track = $(".segs", lanes), from = track.offsetLeft, end = from + track.offsetWidth, time = 1500, height = `${lanes.clientHeight}px`;
      lanes.classList.add("runs");
      for (const x of [...blocks, ...pins]) x.classList.remove("hit", "on");
      for (const p of $$(".pin", lanes)) p.animate([{ opacity: 0, transform: "scale(.4)" }, { opacity: 1, transform: "none" }],
        { duration: 260, delay: time * (p.parentElement.offsetLeft - from) / (end - from), easing: "cubic-bezier(.23, 1, .32, 1)", fill: "backwards" });
      line.animate([{ transform: `translateX(${from}px)`, height }, { transform: `translateX(${end - 2}px)`, height }], { duration: time })
        .finished.then(() => mark(now));
    }, { threshold: 0.6 }).observe(lanes);
  }
}

// A finding points at its line.
for (const b of $$("[data-line]")) b.addEventListener("click", () => {
  const line = document.getElementById(b.dataset.line), box = line.parentElement;
  box.scrollTo({ top: line.offsetTop - box.offsetTop - box.clientHeight / 2, behavior: calm ? "auto" : "smooth" });
  line.classList.remove("seen"); void line.offsetWidth; line.classList.add("seen");
});

// The chart of checks says what a line is.
$("#tally")?.addEventListener("pointerover", (e) => {
  const { c, t } = e.target.dataset;
  if (!c) return;
  const name = document.createElement("b"), text = document.createElement("p");
  name.textContent = c; text.textContent = t;
  $("#tally-say").replaceChildren(name, text);
});

// The address on the home page goes to the checker, after the #, so that no server gets to see it.
$("#ask")?.addEventListener("submit", (e) => {
  e.preventDefault();
  const url = $("#ask-url").value.trim();
  location.href = url ? `/check#${encodeURIComponent(/^[a-z]+:/i.test(url) ? url : `https://${url}`)}` : "/check";
});

// Copy buttons.
for (const b of $$(".copy")) b.addEventListener("click", async () => {
  try { await navigator.clipboard.writeText($("code", b.parentElement).textContent); b.textContent = "Copied"; }
  catch { b.textContent = "Press ⌘C"; getSelection().selectAllChildren($("code", b.parentElement)); }
  setTimeout(() => { b.textContent = "Copy"; }, 1800);
});

// The demo plays while it is on the screen, and its steps lead through it. Whoever asked for less motion starts it by hand.
if ($(".demo")) {
  const demo = $(".demo video"), play = $("#demo-play"), full = $("#demo-full"), steps = $$(".scenes li");
  const buttons = steps.map((s) => $("button", s)), times = buttons.map((b) => [+b.dataset.at, +b.dataset.to]);
  let stopped = calm; // by hand
  demo.controls = false;
  if (matchMedia("(max-width: 640px)").matches) demo.poster = "/demo-small.webp";
  $(".knobs").hidden = false;
  const show = () => {
    const t = demo.currentTime;
    times.forEach(([from, to], i) => {
      const on = demo.played.length > 0 && t >= from && t < to;
      steps[i].classList.toggle("now", on);
      buttons[i].toggleAttribute("aria-current", on);
      $("i", steps[i]).style.transform = `scaleX(${on ? (t - from) / (to - from) : 0})`;
    });
  };
  const tick = () => { show(); if (!demo.paused) requestAnimationFrame(tick); };
  const start = () => demo.play().catch(() => { });
  const toggle = () => { stopped = !demo.paused; if (demo.paused) start(); else demo.pause(); };
  demo.addEventListener("play", () => { play.textContent = "Pause"; tick(); });
  demo.addEventListener("pause", () => { play.textContent = "Play"; });
  demo.addEventListener("seeked", show);
  demo.addEventListener("click", toggle);
  play.addEventListener("click", toggle);
  full.hidden = !(demo.requestFullscreen || demo.webkitEnterFullscreen);
  full.addEventListener("click", () => (demo.requestFullscreen ?? demo.webkitEnterFullscreen).call(demo));
  buttons.forEach((b, i) => b.addEventListener("click", () => {
    const go = () => { demo.currentTime = times[i][0] + 0.01; stopped = false; start(); };
    if (demo.readyState) go(); else { demo.addEventListener("loadedmetadata", go, { once: true }); demo.load(); }
  }));
  if ("IntersectionObserver" in window) new IntersectionObserver(([e]) => {
    if (!e.isIntersecting) demo.pause(); else if (!stopped) start();
  }, { threshold: 0.4 }).observe(demo);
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
