// The DRM page. The analyzer's own classes read the data, see /web in the repository. Everything that is pasted is written as text.
const $ = (id) => document.getElementById(id);
const el = (name, text, className) => {
  const e = document.createElement(name);
  if (text !== undefined) e.textContent = text;
  if (className) e.className = className;
  return e;
};
const module = import("/hls-checker.js");
const MAX = 8 * 1024 * 1024, HINT = $("file-say").textContent;
const SCHEMES = { cbcs: "AES-CBC", cenc: "AES-CTR" };

let file = null; // { name, bytes }
let run = 0;

async function update() {
  const text = $("text").value, mine = ++run;
  $("clear").hidden = !text;
  if (!text.trim() && !file) { $("result").hidden = true; $("say").textContent = ""; return; }
  let r;
  try {
    r = (await module).drm(text, file?.bytes ?? null);
  } catch {
    $("say").textContent = "The checks didn't load. Reload the page to try again.";
    return;
  }
  if (mine === run) show(r);
}

function show(r) {
  const rows = [
    ...r.keys.filter((k) => k.method !== "NONE").map((k) => ({
      where: k.system ?? (k.keyFormat === "identity" ? "The stream's own key" : "Another system"), at: `Line ${k.line}, ${k.tag === "EXT-X-KEY" ? "in the playlist" : "session key"}`,
      ids: k.data?.keyIds.length ? k.data.keyIds : k.keyId ? [k.keyId] : [], scheme: k.data?.scheme ?? k.scheme, method: k.method, data: k.data, problem: k.problem,
      uri: k.uri, format: k.system ? "" : k.keyFormat,
    })),
    ...r.drm.map((d) => ({ where: d.system, at: file ? "In the media file" : d.format, ids: d.keyIds, scheme: d.scheme, data: d })),
    ...r.tracks.map((t) => ({ where: t.type === "video" ? "Video" : "Audio", at: `${t.format}, in the media file`, ids: t.keyId ? [t.keyId] : [], scheme: t.scheme, track: t })),
  ];
  // What the media needs is right. Without media, what most systems are told.
  const votes = new Map(), needed = r.tracks.map((t) => t.keyId).filter(Boolean);
  for (const id of rows.flatMap((x) => x.ids)) votes.set(id, (votes.get(id) ?? 0) + 1);
  const most = [...votes].sort((a, b) => b[1] - a[1]), right = needed.length ? new Set(needed) : most.length > 1 && most[0][1] > most[1][1] ? new Set([most[0][0]]) : new Set(votes.keys());

  $("say").textContent = r.problem ?? "";
  $("result").hidden = !rows.length;
  if (!rows.length) return;
  const bad = r.findings.length + rows.filter((x) => x.problem && !r.findings.some((f) => f.code === "DRM_DATA_INVALID")).length;
  const systems = [...new Set(rows.filter((x) => !x.track).map((x) => x.where))];
  $("verdict").textContent = bad ? (bad === 1 ? "One thing doesn't fit" : `${bad} things don't fit`) : r.keys.length && r.tracks.length ? "The keys fit the media" : rows.length > 1 && r.keys.length ? "The keys fit together" : "This is what it says";
  $("scope").textContent = r.keys.length && !r.tracks.length ? "Add the init segment to see whether the media needs the same key." : !r.keys.length && r.tracks.length ? "Paste the key tags of the playlist to see whether they fit." : systems.join(", ");
  $("keys").replaceChildren(...rows.map((x) => {
    const tr = el("tr", undefined, x.track ? "media" : undefined), where = el("td"), id = el("td"), how = el("td"), ids = el("span", undefined, "id");
    where.append(el("strong", x.where), el("span", x.at, "note"));
    for (const k of x.ids) ids.append(el("span", k, right.has(k) || x.ids.some((o) => right.has(o)) ? undefined : "other"));
    if (x.ids.length) id.append(ids);
    if (x.problem) id.append(el("span", `The data ${x.problem}.`, "other"));
    else if (!x.ids.length) id.append(x.track ? (x.track.encrypted === false ? "Not encrypted" : x.track.scheme ? "Changes during the stream" : "Not given") : x.uri ? "Only an address:" : "Names no key");
    for (const note of [x.uri, x.data?.contentId && `Content: ${x.data.contentId}`, x.data?.provider && `Provider: ${x.data.provider}`, x.data?.licenseUrl && `License server: ${x.data.licenseUrl}`, x.format]) if (note) id.append(el("span", note, "note"));
    how.append(x.scheme ? (SCHEMES[x.scheme] ? `${x.scheme} (${SCHEMES[x.scheme]})` : x.scheme) : x.method ?? (x.track ? "None" : "Not given"));
    if (x.track?.pattern) how.append(el("span", `Pattern ${x.track.pattern}`, "note")); else if (x.method && x.scheme) how.append(el("span", x.method, "note"));
    tr.append(where, id, how);
    return tr;
  }));
  $("findings").hidden = !r.findings.length;
  $("found").replaceChildren(...r.findings.map((f) => {
    const li = el("li", undefined, f.severity.toLowerCase()), top = el("span", undefined, "f-top"), body = el("div", undefined, "f-in"), about = el("p", undefined, "about"), more = el("a", "About this check");
    top.append(el("b", f.code)); if (f.line) top.append(el("em", `line ${f.line}`));
    body.append(top, el("span", f.message, "f-msg"));
    more.href = `/checks#${f.code}`; about.append(el("span", f.reference ?? ""), more);
    li.append(body, about);
    return li;
  }));
}

async function take(f) {
  if (!f) return;
  if (/\.(m3u8?|txt)$/i.test(f.name)) { $("text").value = (await f.text()).slice(0, MAX); return update(); }
  file = { name: f.name, bytes: new Int8Array(await f.slice(0, MAX).arrayBuffer()) }; // the beginning says it all
  named(); update();
}
function named() {
  $("file-say").textContent = file ? file.name : HINT;
  $("file-say").className = file ? "name" : "";
  $("remove").hidden = !file;
  $("open").textContent = file ? "Open another file" : "Open a file";
}

let timer;
$("text").addEventListener("input", () => { clearTimeout(timer); timer = setTimeout(update, 120); });
$("clear").addEventListener("click", () => { $("text").value = ""; update(); $("text").focus(); });
$("remove").addEventListener("click", () => { file = null; named(); update(); $("open").focus(); });
$("open").addEventListener("click", () => $("file").click());
$("file").addEventListener("change", (e) => { take(e.target.files[0]); e.target.value = ""; });
for (const b of document.querySelectorAll("[data-keys]")) b.addEventListener("click", async () => {
  try {
    const [keys, init] = await Promise.all([b.dataset.keys, "/example/drm-init.mp4"].map(async (u) => { const a = await fetch(u); if (!a.ok) throw new Error(String(a.status)); return a; }));
    $("text").value = await keys.text();
    file = { name: "init.mp4", bytes: new Int8Array(await init.arrayBuffer()) };
    named(); await update();
  } catch { $("say").textContent = "The example didn't load. Try again."; }
});
const hasFiles = (e) => e.dataTransfer?.types.includes("Files");
addEventListener("dragover", (e) => { if (hasFiles(e)) { e.preventDefault(); document.body.classList.add("dropping"); } });
addEventListener("dragleave", (e) => { if (!e.relatedTarget) document.body.classList.remove("dropping"); });
addEventListener("drop", async (e) => {
  if (!hasFiles(e)) return;
  e.preventDefault(); document.body.classList.remove("dropping");
  for (const f of e.dataTransfer.files) await take(f);
});
if ($("text").value) update(); // the browser kept it over a reload
