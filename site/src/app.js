const $ = (s, el = document) => el.querySelector(s);
const $$ = (s, el = document) => [...el.querySelectorAll(s)];
const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;

// Sections fade in once. Without IntersectionObserver they are simply there.
{
  const items = $$(".rv");
  const show = (el) => el.classList.add("in");
  if (calm || !("IntersectionObserver" in window)) items.forEach(show);
  else {
    const io = new IntersectionObserver((es) => es.forEach((e) => { if (e.isIntersecting) { show(e.target); io.unobserve(e.target); } }), { rootMargin: "0px 0px -8% 0px" });
    items.forEach((el) => io.observe(el));
    addEventListener("beforeprint", () => items.forEach(show));
  }
}

// Progress line and the current section in the menu.
{
  const bar = $("#scrub");
  const links = $$('.nav a[href^="#"]');
  const targets = links.map((a) => $(a.getAttribute("href")));
  let queued = false;
  const update = () => {
    queued = false;
    const max = document.documentElement.scrollHeight - innerHeight;
    if (bar) bar.style.transform = `scaleX(${max > 0 ? Math.min(1, scrollY / max) : 0})`;
    let now = -1;
    targets.forEach((t, i) => { if (t && t.getBoundingClientRect().top < innerHeight * 0.4) now = i; });
    links.forEach((a, i) => a.classList.toggle("on", i === now));
  };
  if (bar) {
    addEventListener("scroll", () => { if (!queued) { queued = true; requestAnimationFrame(update); } }, { passive: true });
    update();
  }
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
      panel.classList.toggle("scan", on);
    }
    if (focus) tab.focus();
  };
  tabs.forEach((t, i) => {
    t.addEventListener("click", () => pick(t));
    t.addEventListener("keydown", (e) => {
      const step = { ArrowRight: 1, ArrowLeft: -1 }[e.key];
      if (step) { e.preventDefault(); pick(tabs[(i + step + tabs.length) % tabs.length], true); }
    });
  });
}

// Hero: a finding points at its line.
for (const s of $$(".sample")) {
  $$(".found li", s).forEach((li, i) => li.style.setProperty("--i", i));
  for (const b of $$("[data-line]", s)) b.addEventListener("click", () => {
    const line = document.getElementById(b.dataset.line);
    const box = line.parentElement;
    box.scrollTo({ top: line.offsetTop - box.offsetTop - box.clientHeight / 2, behavior: calm ? "auto" : "smooth" });
    line.classList.remove("hit"); void line.offsetWidth; line.classList.add("hit");
  });
}
$(".sample")?.classList.add("scan");

// Tiles glow under the pointer.
for (const t of $$(".tile")) t.addEventListener("pointermove", (e) => {
  const r = t.getBoundingClientRect();
  t.style.setProperty("--mx", `${e.clientX - r.left}px`);
  t.style.setProperty("--my", `${e.clientY - r.top}px`);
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
    const answer = $(`[data-n="${round.dataset.answer}"]`, round);
    answer.parentElement.classList.add("yes");
    $$("button", round).forEach((b) => { b.disabled = true; });
    $(".reveal", round).hidden = false;
    say.textContent = text;
    $("#g-score").textContent = `${found} found`;
    next.textContent = at + 1 < rounds.length ? "Next playlist" : "See the result";
    next.hidden = false; show.hidden = true;
  };
  for (const round of rounds) for (const b of $$("[data-n]", round)) b.addEventListener("click", () => {
    tries++;
    if (b.dataset.n === round.dataset.answer) {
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
