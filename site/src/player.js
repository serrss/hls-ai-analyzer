// The player page: hls.js plays, this script shows what it does. Everything from the stream is written as text.
import { Recorder } from "/recorder.js";

const $ = (id) => document.getElementById(id);
const { Hls } = window;
const video = $("video");
const SAMPLE_MS = 500;
const SAMPLES = 120; // one minute
const MAX_ROWS = 300;

let hls = null;
let recorder = null;
let about = new Map(); // what hls.js asks a URL for
let buffers = [];
let stalls = 0;
let started = false;

const el = (name, text, className) => {
  const e = document.createElement(name);
  if (text !== undefined) e.textContent = text;
  if (className) e.className = className;
  return e;
};
const svg = (name, attributes) => {
  const e = document.createElementNS("http://www.w3.org/2000/svg", name);
  for (const [k, v] of Object.entries(attributes)) e.setAttribute(k, v);
  return e;
};
const rate = (bits) => bits >= 1e6 ? `${(bits / 1e6).toFixed(1)} Mb/s` : `${Math.round(bits / 1000)} kb/s`;
const size = (bytes) => bytes >= 1e6 ? `${(bytes / 1e6).toFixed(1)} MB` : bytes >= 1000 ? `${Math.round(bytes / 1000)} kB` : `${bytes} B`;
const time = (ms) => ms >= 10000 ? `${(ms / 1000).toFixed(0)} s` : ms >= 1000 ? `${(ms / 1000).toFixed(1)} s` : `${Math.round(ms)} ms`;
const file = (url) => { const u = new URL(url); return u.protocol === "data:" ? "data:" : u.pathname.split("/").at(-1) || u.hostname; };

// ---- problems, in plain words

const WHAT = {
  manifest: "the playlist", level: "the playlist of a quality", audioTrack: "the playlist of an audio track",
  subtitleTrack: "the playlist of a subtitle track", frag: "a segment", key: "an encryption key", assetList: "the list of ads",
};

function unanswered(what, status) {
  if (!status) {
    return [`The browser got no answer for ${what}`, "Either the server can't be reached, or it doesn't allow other websites to read the stream (CORS). In that case it has to send Access-Control-Allow-Origin. The command line doesn't have this limit."];
  }
  const why = status === 401 || status === 403 ? "The server wants a login or a token, or the token has expired."
    : status === 404 || status === 410 ? `It isn't there.${what === WHAT.frag ? " In a live stream, it may have left the server before the player got to it." : ""}`
    : status === 429 ? "The server gets too many requests."
    : status >= 500 ? "The server or the CDN in front of it has a problem." : "";
  return [`The server answered ${status} for ${what}`, why];
}

function explain(d) {
  const load = d.details?.match(/^(\w+?)Load(Error|Time[oO]ut)$/);
  if (load && WHAT[load[1]]) {
    const what = WHAT[load[1]];
    return load[2] === "Error" ? unanswered(what, d.response?.code)
      : [`Waiting for ${what} took too long`, "The player gave up. The connection or the server is too slow for this quality."];
  }
  switch (d.details) {
    case "manifestParsingError": case "levelParsingError":
      return ["This isn't a valid HLS playlist", d.error?.message ?? d.reason ?? ""];
    case "levelEmptyError": return ["A playlist has no segments", ""];
    case "playlistUnchangedError": return ["A live playlist stopped changing", "The player reloads it, but there are no new segments. The encoder or packager may have stopped."];
    case "manifestIncompatibleCodecsError": case "bufferAddCodecError": case "bufferIncompatibleCodecsError":
      return ["This browser can't play the codecs of the stream", "They are in the CODECS attribute of the playlist. Another browser may be able to."];
    case "fragParsingError": return ["A segment isn't media that the player understands", d.reason ?? ""];
    case "fragDecryptError": return ["A segment couldn't be decrypted", "The key or the IV doesn't fit."];
    case "fragGap": return ["The playlist marks a segment as missing", "It has an EXT-X-GAP tag."];
    case "bufferAppendError": case "bufferAppendingError": case "bufferAppendNoProgress":
      return ["The browser refused media", "The segment is damaged, or its codec isn't the one that the playlist names."];
    case "bufferStalledError": return ["Playback stopped to wait for media", "The buffer ran empty: segments come too late, or there is a gap in the media."];
    case "bufferSeekOverHole": case "bufferNudgeOnStall": {
      const [, from, to] = (d.reason ?? "").match(/from ([\d.]+) to ([\d.]+)/) ?? [];
      return ["There is a gap in the media", to ? `The player jumped from ${Number(from).toFixed(2)} s to ${Number(to).toFixed(2)} s, because nothing is there.` : "The player jumped over it."];
    }
    case "bufferFullError": return ["The browser's buffer is full", "The player keeps less media from now on."];
    default:
      return d.details?.startsWith("keySystem") ? ["The stream is protected with DRM", "This page has no license server, so it can't play it. The analyzer still checks the playlists."]
        : [`hls.js reports ${d.details ?? "an error"}`, d.reason ?? d.error?.message ?? ""];
  }
}

const known = new Map();
function problem(level, title, text, where) {
  const key = `${title} ${text}`;
  const seen = known.get(key);
  if (seen) {
    seen.count++;
    seen.times.textContent = `${seen.count} times`;
    if (where) seen.where.textContent = where;
    return;
  }
  const li = el("li", undefined, level);
  const h = el("h3", title);
  const times = h.appendChild(el("span"));
  li.append(h);
  if (text) li.append(el("p", text));
  const place = el("p", where ?? "", "where");
  li.append(place);
  known.set(key, { count: 1, times, where: place });
  $("problems").querySelector(".none")?.remove();
  $("problems").prepend(li);
}

// ---- requests

function row(e) {
  const info = about.get(e.url) ?? {};
  const canceled = e.error === "net::ERR_ABORTED";
  const took = e.end - e.start;
  const share = info.duration && e.status ? took / 1000 / info.duration : null;
  const tr = el("tr");
  if (e.status >= 400 || e.error && !canceled) tr.className = "bad";
  else if (share > 1) tr.className = "slow";
  const name = el("td", file(e.url));
  name.title = e.url;
  const bar = el("td");
  if (share !== null) {
    const s = svg("svg", { class: "p-bar", viewBox: "0 0 110 8", "aria-hidden": "true" });
    s.append(svg("rect", { class: "track", width: 110, height: 8, rx: 4 }), svg("rect", { width: Math.max(4, Math.min(1, share) * 110), height: 8, rx: 4 }));
    bar.append(s, `${share < 0.01 ? "<1" : Math.round(share * 100)}%${share > 1 ? ", too slow" : ""}`);
  }
  tr.append(el("td", info.what ?? "Other"), name, el("td", canceled ? "canceled" : e.error ? "no answer" : String(e.status)),
    el("td", e.size ? size(e.size) : ""), el("td", time(took)), bar);
  const rows = $("requests");
  rows.querySelector(".none")?.remove();
  rows.prepend(tr);
  if (rows.rows.length > MAX_ROWS) rows.lastElementChild.remove();
  $("n-requests").textContent = recorder.entries.length;
  $("save").disabled = false;
  if (recorder.full) $("saved").textContent = "The recording is full. It has the session up to here.";
}

// ---- what plays now

const levelName = (l) => [l.height ? `${l.height}p${l.frameRate > 31 ? Math.round(l.frameRate) : ""}` : "", l.bitrate ? rate(l.bitrate) : ""]
  .filter(Boolean).join(" · ") || "Unnamed";

function choices(select, names, current, choose) {
  select.replaceChildren(...names.map(([value, name]) => { const o = el("option", name); o.value = value; return o; }));
  select.value = current;
  select.parentElement.hidden = names.length < 2;
  select.onchange = () => choose(Number(select.value));
}

function buffered() {
  for (let i = 0; i < video.buffered.length; i++) {
    if (video.buffered.start(i) <= video.currentTime + 0.1 && video.buffered.end(i) >= video.currentTime) {
      return video.buffered.end(i) - video.currentTime;
    }
  }
  return 0;
}

const seconds = (s) => `${s.toFixed(1)} s`;

function sample() {
  if (!hls) return;
  buffers.push(buffered());
  if (buffers.length > SAMPLES) buffers.shift();
  $("f-buffer").textContent = seconds(buffers.at(-1));
  const top = Math.max(10, ...buffers) * 1.08;
  const points = buffers.map((b, i) => `${(300 - (buffers.length - 1 - i) * 300 / (SAMPLES - 1)).toFixed(1)},${(89 - b / top * 88).toFixed(1)}`);
  $("g-line").setAttribute("points", points.join(" "));
  $("g-area").setAttribute("points", `${points[0].split(",")[0]},89 ${points.join(" ")} 300,89`);
  const level = hls.levels[hls.currentLevel];
  if (level) $("f-quality").textContent = levelName(level);
  if (level && hls.bandwidthEstimate) $("f-bandwidth").textContent = rate(hls.bandwidthEstimate);
  if (level?.details?.live) {
    $("l-last").textContent = "Behind live";
    $("f-last").textContent = seconds(hls.latency);
  } else {
    $("l-last").textContent = "Dropped frames";
    $("f-last").textContent = String(video.getVideoPlaybackQuality?.().droppedVideoFrames ?? "–");
  }
}

$("graph").addEventListener("pointermove", (e) => {
  const box = $("graph").getBoundingClientRect();
  const ago = Math.round((1 - (e.clientX - box.left) / box.width) * (SAMPLES - 1));
  const b = buffers.at(-1 - ago);
  if (b === undefined) return;
  const cross = $("g-cross");
  cross.removeAttribute("hidden");
  for (const x of ["x1", "x2"]) cross.setAttribute(x, 300 - ago * 300 / (SAMPLES - 1));
  $("g-read").textContent = `${seconds(b)}, ${Math.round(ago * SAMPLE_MS / 1000)} s ago`;
});
$("graph").addEventListener("pointerleave", () => { $("g-cross").setAttribute("hidden", ""); $("g-read").textContent = "now"; });

video.addEventListener("playing", () => { started = true; });
video.addEventListener("waiting", () => {
  if (started && !video.seeking && hls) $("f-stalls").textContent = String(++stalls);
});

// ---- play and stop

function stop() {
  hls?.destroy();
  hls = null;
  $("screen").classList.add("idle");
  video.removeAttribute("src");
  video.load();
  $("stop").hidden = true;
}

function reset() {
  stop();
  about = new Map();
  buffers = [];
  stalls = 0;
  started = false;
  known.clear();
  $("problems").replaceChildren(el("li", "Nothing so far.", "none"));
  $("requests").replaceChildren();
  $("n-requests").textContent = "0";
  for (const id of ["f-quality", "f-bandwidth", "f-last", "f-buffer"]) $(id).textContent = "–";
  $("f-stalls").textContent = "0";
  $("g-line").removeAttribute("points");
  $("g-area").removeAttribute("points");
  $("choices").hidden = true;
  $("save").disabled = true;
  $("saved").textContent = "";
}

function play(address) {
  reset();
  let url;
  try {
    url = new URL(address.trim());
  } catch {
    problem("error", "This isn't a complete address", "It has to start with https://.");
    return;
  }
  if (url.protocol !== "https:") {
    problem("error", "Only https:// addresses work here", "The browser doesn't let a secure page load a stream without encryption. The command line takes http:// and local files too.");
    return;
  }
  $("to-check").href = `/check#${url.href}`;
  if (!Hls?.isSupported()) {
    if (!video.canPlayType("application/vnd.apple.mpegurl")) {
      problem("error", "This browser can't play HLS", "It has no Media Source Extensions. A recent Chrome, Edge, Firefox or Safari has them.");
      return;
    }
    video.src = url.href;
    $("screen").classList.remove("idle");
    $("stop").hidden = false;
    video.play().catch(() => { });
    problem("info", "This browser plays HLS itself", "It doesn't tell a page about its requests, so nothing can be shown or recorded here. On a computer it works.");
    return;
  }

  $("screen").classList.remove("idle");
  recorder = new Recorder($("media").checked, row);
  hls = new Hls({ workerPath: "/vendor/hls-{{hlsjs}}.worker.js", xhrSetup: recorder.attach });
  const E = Hls.Events;
  const asks = (what) => (_, d) => about.set(new URL(d.url ?? d.uri, url).href, { what });
  hls.on(E.MANIFEST_LOADING, asks("Playlist"));
  hls.on(E.LEVEL_LOADING, (_, d) => about.set(d.url, { what: "Playlist" }));
  hls.on(E.AUDIO_TRACK_LOADING, asks("Audio playlist"));
  hls.on(E.SUBTITLE_TRACK_LOADING, asks("Subtitle playlist"));
  hls.on(E.STEERING_MANIFEST_LOADED, asks("Steering"));
  hls.on(E.KEY_LOADING, (_, d) => { const uri = d.frag?.decryptdata?.uri; if (uri) about.set(new URL(uri, url).href, { what: "Key" }); });
  hls.on(E.FRAG_LOADING, (_, d) => {
    const part = d.part;
    const what = { main: "Segment", audio: "Audio segment", subtitle: "Subtitles" }[d.frag.type] ?? "Segment";
    about.set((part ?? d.frag).url, d.frag.sn === "initSegment" ? { what: "Init section" }
      : { what: part ? `${what} part` : what, duration: (part ?? d.frag).duration });
  });
  hls.on(E.MANIFEST_PARSED, () => {
    const levels = hls.levels.map((l, i) => [i, levelName(l)]);
    choices($("quality"), [[-1, "Automatic"], ...levels.reverse()], -1, (i) => { hls.nextLevel = i; });
    $("quality").parentElement.hidden = levels.length < 2;
    $("choices").hidden = false;
    video.play().catch(() => { });
  });
  hls.on(E.AUDIO_TRACKS_UPDATED, () => choices($("audio"), hls.audioTracks.map((t, i) => [i, t.name || t.lang || `Track ${i + 1}`]),
    hls.audioTrack, (i) => { hls.audioTrack = i; }));
  hls.on(E.AUDIO_TRACK_SWITCHED, () => { $("audio").value = hls.audioTrack; });
  hls.on(E.SUBTITLE_TRACKS_UPDATED, () => choices($("subtitles"), [[-1, "Off"], ...hls.subtitleTracks.map((t, i) =>
    [i, t.name || t.lang || `Track ${i + 1}`])], hls.subtitleTrack, (i) => { hls.subtitleDisplay = true; hls.subtitleTrack = i; }));

  let recovered = 0;
  hls.on(E.ERROR, (_, d) => {
    if (d.details === "aborted") return; // the player changed its mind, for example about the quality
    const where = d.frag?.url ?? d.url ?? d.context?.url;
    if (/Time[oO]ut$/.test(d.details) && where) recorder.timedOut(where);
    const [title, text] = explain(d);
    const recover = d.fatal && d.type === Hls.ErrorTypes.MEDIA_ERROR && recovered++ < 2;
    const stops = d.fatal && !recover;
    problem(d.fatal ? "error" : "warning", title, `${text}${stops ? " The player stopped here." : ""}`.trim(), where ? file(where) : "");
    if (recover) hls.recoverMediaError();
    if (stops) hls.stopLoad();
  });
  hls.loadSource(url.href);
  hls.attachMedia(video);
  $("stop").hidden = false;
}

$("form").addEventListener("submit", (e) => { e.preventDefault(); play($("url").value); });
$("stop").addEventListener("click", stop);
for (const b of document.querySelectorAll(".p-samples button")) {
  b.addEventListener("click", () => { $("url").value = b.dataset.url; play(b.dataset.url); });
}
setInterval(sample, SAMPLE_MS);

$("save").addEventListener("click", async () => {
  const now = new Date();
  const two = (n) => String(n).padStart(2, "0");
  const name = `hls-session-${now.getFullYear()}${two(now.getMonth() + 1)}${two(now.getDate())}-${two(now.getHours())}${two(now.getMinutes())}.har`;
  $("save").disabled = true;
  $("saved").textContent = "Writing the file…";
  try {
    const har = await recorder.har("{{version}}");
    const a = el("a");
    a.href = URL.createObjectURL(har);
    a.download = name;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 60000);
    $("saved").textContent = `Saved ${name}, ${size(har.size)}`;
    $("command").textContent = `java -jar hls-analyzer.jar ${name}`;
  } catch {
    $("saved").textContent = "The browser couldn't write the file. Try it without media.";
  }
  $("save").disabled = false;
});
